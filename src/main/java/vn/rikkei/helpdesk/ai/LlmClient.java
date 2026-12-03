package vn.rikkei.helpdesk.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.rikkei.helpdesk.common.BusinessException;

/**
 * Client gọi API Chat Completions kiểu OpenAI bằng java.net.http.HttpClient.
 * Đọc cấu hình từ application.properties / biến môi trường, không ghi cứng khoá API.
 */
@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    private static final long DEFAULT_RETRY_AFTER_MS = 1000L;
    private static final long MAX_RETRY_AFTER_MS = 3000L;

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final int timeoutSeconds;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public LlmClient(
            @Value("${llm.base-url}") String baseUrl,
            @Value("${llm.api-key:}") String apiKey,
            @Value("${llm.model}") String model,
            @Value("${llm.timeout-seconds:20}") int timeoutSeconds,
            ObjectMapper objectMapper) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        this.apiKey = apiKey == null ? "" : apiKey;
        this.model = model == null ? "" : model.trim();
        this.timeoutSeconds = Math.max(1, timeoutSeconds);
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(this.timeoutSeconds))
                .build();
    }

    public String getModel() {
        return model;
    }

    /**
     * Gửi cặp tin nhắn system + user tới /chat/completions và trả về choices[0].message.content.
     * Nếu gặp HTTP 429 (vượt hạn mức), chờ theo Retry-After (tối đa 3 giây) rồi thử lại đúng 1 lần.
     */
    public String chat(String systemPrompt, String userPrompt) {
        String requestBody = buildRequestBody(systemPrompt, userPrompt);
        URI endpoint = buildEndpointUri();

        HttpResponse<String> response = sendOnce(endpoint, requestBody);
        if (response.statusCode() == 429) {
            long waitMillis = parseRetryAfterMillis(response);
            log.warn("LLM trả về 429, chờ {} ms rồi thử lại một lần (model={})", waitMillis, model);
            sleepQuietly(waitMillis);
            response = sendOnce(endpoint, requestBody);
        }

        int statusCode = response.statusCode();
        if (statusCode < 200 || statusCode >= 300) {
            log.warn("LLM trả mã HTTP lỗi {} (model={})", statusCode, model);
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                    "Dịch vụ AI tạm thời không khả dụng");
        }

        return extractAssistantContent(response.body());
    }

    private URI buildEndpointUri() {
        try {
            return URI.create(baseUrl + "/chat/completions");
        } catch (IllegalArgumentException ex) {
            log.error("Địa chỉ llm.base-url không hợp lệ: {}", baseUrl);
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                    "Cấu hình dịch vụ AI không hợp lệ");
        }
    }

    private String buildRequestBody(String systemPrompt, String userPrompt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("temperature", 0.2);
        payload.put("response_format", Map.of("type", "json_object"));
        payload.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)));
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            log.error("Không thể tuần tự hoá yêu cầu gửi LLM", ex);
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                    "Không thể tạo yêu cầu gửi dịch vụ AI");
        }
    }

    private HttpResponse<String> sendOnce(URI endpoint, String requestBody) {
        try {
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                    .build();
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException ex) {
            log.warn("Hết thời gian chờ LLM sau {} giây (model={})", timeoutSeconds, model);
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                    "Dịch vụ AI phản hồi quá thời gian quy định");
        } catch (IOException | IllegalArgumentException ex) {
            log.warn("Không kết nối được tới LLM (model={}): {}", model, ex.getClass().getSimpleName());
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                    "Dịch vụ AI tạm thời không phản hồi");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                    "Yêu cầu tới dịch vụ AI bị gián đoạn");
        }
    }

    private String extractAssistantContent(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            return contentNode.isTextual() ? contentNode.asText() : "";
        } catch (JsonProcessingException ex) {
            log.warn("Phản hồi HTTP 200 từ LLM không phải JSON hợp lệ");
            return "";
        }
    }

    long parseRetryAfterMillis(HttpResponse<?> response) {
        Optional<String> header = response.headers().firstValue("Retry-After");
        if (header.isEmpty() || header.get().isBlank()) {
            return DEFAULT_RETRY_AFTER_MS;
        }
        String raw = header.get().trim();
        try {
            double seconds = Double.parseDouble(raw);
            long millis = Math.round(seconds * 1000.0);
            return Math.max(0L, Math.min(millis, MAX_RETRY_AFTER_MS));
        } catch (NumberFormatException ignored) {
            // Tiếp tục thử đọc theo định dạng HTTP-date RFC 1123
        }
        try {
            ZonedDateTime retryTime = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME);
            long millis = Duration.between(Instant.now(), retryTime.toInstant()).toMillis();
            return Math.max(0L, Math.min(millis, MAX_RETRY_AFTER_MS));
        } catch (DateTimeParseException ignored) {
            return DEFAULT_RETRY_AFTER_MS;
        }
    }

    private void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                    "Yêu cầu tới dịch vụ AI bị gián đoạn khi chờ thử lại");
        }
    }
}

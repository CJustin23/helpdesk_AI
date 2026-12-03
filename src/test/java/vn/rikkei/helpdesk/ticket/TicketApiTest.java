package vn.rikkei.helpdesk.ticket;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class TicketApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private TicketRepository ticketRepository;

    @Test
    void b1_danhSachYeuCauSapXepMoiNhatTruocVaCungThoiGianThiIdGiamDan() throws Exception {
        // Dữ liệu mẫu: id=4 (-2h), id=2 (-6h), id=1 (-30h), id=3 (-80h)
        mvc.perform(get("/api/tickets?status=&priority=&page=0&size=10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].id", contains(4, 2, 1, 3)));

        // Kiểm tra tiêu chí phụ: cùng createdAt thì id giảm dần
        LocalDateTime sameTime = LocalDateTime.now().plusHours(1).withNano(0);
        Ticket t1 = new Ticket();
        t1.setCustomerEmail("a@example.com");
        t1.setSubject("Cùng giờ 1");
        t1.setBody("Nội dung 1");
        t1.setPriority("LOW");
        t1.setStatus("OPEN");
        t1.setCreatedAt(sameTime);
        t1 = ticketRepository.save(t1);

        Ticket t2 = new Ticket();
        t2.setCustomerEmail("b@example.com");
        t2.setSubject("Cùng giờ 2");
        t2.setBody("Nội dung 2");
        t2.setPriority("LOW");
        t2.setStatus("OPEN");
        t2.setCreatedAt(sameTime);
        t2 = ticketRepository.save(t2);

        mvc.perform(get("/api/tickets?page=0&size=2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(t2.getId()))
                .andExpect(jsonPath("$.content[1].id").value(t1.getId()));
    }

    @Test
    void b2_chanChuyenOpenSangClosedNhungChoPhepBuocHopLe() throws Exception {
        // Ticket 1 đang OPEN -> CLOSED phải bị chặn 409 INVALID_TRANSITION
        mvc.perform(patch("/api/tickets/1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("INVALID_TRANSITION"));

        // OPEN -> IN_PROGRESS hợp lệ
        mvc.perform(patch("/api/tickets/1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));
    }

    @Test
    void b3_chuyenSangResolvedGhiResolvedAtVaMoLaiThiVeNull() throws Exception {
        // Ticket 2 đang IN_PROGRESS -> RESOLVED phải ghi resolvedAt khác null
        mvc.perform(patch("/api/tickets/2/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.resolvedAt", notNullValue()));

        // Mở lại RESOLVED -> IN_PROGRESS thì resolvedAt về null
        mvc.perform(patch("/api/tickets/2/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.resolvedAt", nullValue()));

        // Ticket 3 đang RESOLVED -> CLOSED vẫn giữ nguyên resolvedAt
        mvc.perform(patch("/api/tickets/3/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.resolvedAt", notNullValue()));
    }

    @Test
    void assign_phanCongOpenVaInProgressVaLuuEmailChuThuong() throws Exception {
        // Ticket 1 đang OPEN -> chuyển sang IN_PROGRESS và lưu assignee chữ thường
        mvc.perform(post("/api/tickets/1/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"CS5@HelpDesk.VN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignee").value("cs5@helpdesk.vn"));

        // Đang IN_PROGRESS -> giữ nguyên IN_PROGRESS, đổi người phụ trách
        mvc.perform(post("/api/tickets/1/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"CS9@HelpDesk.VN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignee").value("cs9@helpdesk.vn"));
    }

    @Test
    void assign_loiValidationNotFoundVaInvalidState() throws Exception {
        // Email sai định dạng -> 400 VALIDATION_FAILED
        mvc.perform(post("/api/tickets/1/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"khong-phai-email\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0].field").value("assignee"));

        // Không có ticket -> 404 NOT_FOUND
        mvc.perform(post("/api/tickets/9999/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"cs5@helpdesk.vn\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        // Ticket 3 đang RESOLVED -> 409 INVALID_STATE
        mvc.perform(post("/api/tickets/3/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"cs5@helpdesk.vn\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));

        // Đóng Ticket 3 (CLOSED) -> cũng 409 INVALID_STATE
        mvc.perform(patch("/api/tickets/3/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/tickets/3/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"cs5@helpdesk.vn\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));
    }

    @Test
    void slaBreaches_traDungTapTreThuTuVaTruong() throws Exception {
        // Dữ liệu mẫu:
        // id=1: HIGH (SLA 24), OPEN, -30h => trễ 6h
        // id=2: URGENT (SLA 4), IN_PROGRESS, -6h => trễ 2h
        // id=3: MEDIUM (SLA 72), RESOLVED => bỏ qua
        // id=4: LOW (SLA 168), OPEN, -2h => chưa trễ
        mvc.perform(get("/api/tickets/sla-breaches"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].subject").value("Không đăng nhập được"))
                .andExpect(jsonPath("$[0].priority").value("HIGH"))
                .andExpect(jsonPath("$[0].status").value("OPEN"))
                .andExpect(jsonPath("$[0].createdAt", notNullValue()))
                .andExpect(jsonPath("$[0].hoursOpen").value(30))
                .andExpect(jsonPath("$[0].slaHours").value(24))
                .andExpect(jsonPath("$[1].id").value(2))
                .andExpect(jsonPath("$[1].subject").value("Bị trừ tiền 2 lần"))
                .andExpect(jsonPath("$[1].priority").value("URGENT"))
                .andExpect(jsonPath("$[1].status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$[1].hoursOpen").value(6))
                .andExpect(jsonPath("$[1].slaHours").value(4));

        // Thêm 1 ticket vừa chạm biên hoursOpen == slaHours (không trễ)
        Ticket boundary = new Ticket();
        boundary.setCustomerEmail("bien@example.com");
        boundary.setSubject("Chạm biên SLA");
        boundary.setBody("Nội dung");
        boundary.setPriority("URGENT");
        boundary.setStatus("OPEN");
        boundary.setCreatedAt(LocalDateTime.now().minusHours(4).withNano(0));
        ticketRepository.save(boundary);

        // Thêm 1 ticket trễ đúng 6h như id=1 -> cùng mức trễ thì id tăng dần (1 đứng trước ticket mới)
        Ticket tie = new Ticket();
        tie.setCustomerEmail("tie@example.com");
        tie.setSubject("Trễ 6 giờ cùng mức");
        tie.setBody("Nội dung");
        tie.setPriority("URGENT");
        tie.setStatus("OPEN");
        tie.setCreatedAt(LocalDateTime.now().minusHours(10).minusMinutes(5).withNano(0));
        tie = ticketRepository.save(tie);

        mvc.perform(get("/api/tickets/sla-breaches"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[1].id").value(tie.getId()))
                .andExpect(jsonPath("$[2].id").value(2));
    }

    @Test
    void stats_traDuKhoaKeCaKhiBangKhong() throws Exception {
        mvc.perform(get("/api/tickets/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.byStatus.OPEN").value(2))
                .andExpect(jsonPath("$.byStatus.IN_PROGRESS").value(1))
                .andExpect(jsonPath("$.byStatus.RESOLVED").value(1))
                .andExpect(jsonPath("$.byStatus.CLOSED").value(0))
                .andExpect(jsonPath("$.byPriority.LOW").value(1))
                .andExpect(jsonPath("$.byPriority.MEDIUM").value(1))
                .andExpect(jsonPath("$.byPriority.HIGH").value(1))
                .andExpect(jsonPath("$.byPriority.URGENT").value(1));

        // Xoá hết dữ liệu trong transaction -> vẫn phải có đủ 4 khoá bằng 0
        ticketRepository.deleteAll();
        mvc.perform(get("/api/tickets/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.byStatus.OPEN").value(0))
                .andExpect(jsonPath("$.byStatus.IN_PROGRESS").value(0))
                .andExpect(jsonPath("$.byStatus.RESOLVED").value(0))
                .andExpect(jsonPath("$.byStatus.CLOSED").value(0))
                .andExpect(jsonPath("$.byPriority.LOW").value(0))
                .andExpect(jsonPath("$.byPriority.MEDIUM").value(0))
                .andExpect(jsonPath("$.byPriority.HIGH").value(0))
                .andExpect(jsonPath("$.byPriority.URGENT").value(0));
    }
}

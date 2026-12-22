package com.pcwatch.backend;

import com.pcwatch.backend.audit.AuditIntegrityService;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.auth.Permission;
import com.pcwatch.backend.auth.RoleName;
import com.pcwatch.backend.report.ReportDtos;
import com.pcwatch.backend.report.ReportService;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ReportingAndAuditIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ReportService reportService;

    @Test
    void allReportCategoriesExportsDepartmentIsolationAndAuditViewerWorkEndToEnd() throws Exception {
        verifyPhase13EndToEnd(mockMvc, objectMapper, jdbcTemplate, passwordEncoder, reportService, false);
    }

    static void verifyPhase13EndToEnd(MockMvc mockMvc,
                                      ObjectMapper objectMapper,
                                      JdbcTemplate jdbcTemplate,
                                      PasswordEncoder passwordEncoder,
                                      ReportService reportService,
                                      boolean include2000EndpointBenchmark) throws Exception {
        // 1. Login as SUPER_ADMIN
        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"Admin@123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String adminToken = objectMapper.readTree(loginRes.getResponse().getContentAsString())
                .get("accessToken").asText();

        // 2. Seed two departments, PCs (including formula-injection hostname), uptime, ping, agent, import history
        UUID deptA = UUID.randomUUID();
        UUID deptB = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO pc_department (department_id, code, name) VALUES (?, ?, ?)",
                deptA, "FIN-" + deptA.toString().substring(0, 6), "Finance");
        jdbcTemplate.update("INSERT INTO pc_department (department_id, code, name) VALUES (?, ?, ?)",
                deptB, "OPS-" + deptB.toString().substring(0, 6), "Operations");

        UUID pcA = UUID.randomUUID();
        UUID pcB = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO pc_master (pc_id, hostname, asset_number, os_family, department_id, is_active, registration_source) VALUES (?, ?, 'AST-A1', 'WINDOWS', ?, TRUE, 'MANUAL')",
                pcA, "=CMD|'/C calc'!A0", deptA);
        jdbcTemplate.update(
                "INSERT INTO pc_master (pc_id, hostname, asset_number, os_family, department_id, is_active, registration_source) VALUES (?, 'OPS-WS-01', 'AST-B1', 'LINUX', ?, TRUE, 'MANUAL')",
                pcB, deptB);

        LocalDate today = LocalDate.now();
        jdbcTemplate.update(
                """
                INSERT INTO pc_uptime_daily_agg (
                    pc_id, aggregation_date, online_seconds, offline_seconds, sleeping_seconds,
                    hibernating_seconds, unknown_seconds, after_hours_online_seconds,
                    weekend_online_seconds, holiday_online_seconds, observed_session_seconds,
                    data_coverage_percentage
                ) VALUES (?, ?, 3600, 400, 0, 0, 82400, 600, 0, 0, 500, 100.0)
                """,
                pcA, java.sql.Date.valueOf(today));
        jdbcTemplate.update(
                """
                INSERT INTO pc_ping_daily_agg (
                    pc_id, aggregation_date, total_probes, reachable_probes, timeout_probes,
                    unreachable_probes, probe_error_probes, blocked_probes, avg_rtt_ms
                ) VALUES (?, ?, 10, 9, 1, 0, 0, 0, 4.5)
                """,
                pcA, java.sql.Date.valueOf(today));

        UUID adminUserId = jdbcTemplate.queryForObject(
                "SELECT user_id FROM app_user WHERE username = 'admin'", UUID.class);
        jdbcTemplate.update(
                "INSERT INTO pc_import_history (import_id, file_name, uploaded_by, total_rows, created_count, updated_count, error_count) VALUES (?, 'fleet.xlsx', ?, 2, 2, 0, 0)",
                UUID.randomUUID(), adminUserId);

        // 3. Test all 7 report categories via preview & CSV export
        for (ReportDtos.ReportCategory cat : ReportDtos.ReportCategory.values()) {
            mockMvc.perform(get("/api/v1/admin/reports/preview")
                            .header("Authorization", "Bearer " + adminToken)
                            .param("category", cat.name()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.category").value(cat.name()));
        }

        // 4. Verify CSV formula-injection neutralization & security headers
        MvcResult csvRes = mockMvc.perform(get("/api/v1/admin/reports/export")
                        .header("Authorization", "Bearer " + adminToken)
                        .param("category", "INVENTORY")
                        .param("format", "CSV"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();
        String csvBody = csvRes.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csvBody).contains("'=CMD|'/C calc'!A0");
        assertThat(csvBody).contains("OPS-WS-01");

        // 5. Verify XLSX export opens cleanly via Apache POI
        MvcResult xlsxRes = mockMvc.perform(get("/api/v1/admin/reports/export")
                        .header("Authorization", "Bearer " + adminToken)
                        .param("category", "AVAILABILITY")
                        .param("format", "XLSX"))
                .andExpect(status().isOk())
                .andReturn();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsxRes.getResponse().getContentAsByteArray()))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            assertThat(wb.getSheet("availability").getRow(1).getCell(1).getStringCellValue())
                    .isEqualTo("'=CMD|'/C calc'!A0");
        }

        // 6. Verify DEPARTMENT_ADMIN isolation on reports
        UUID deptAdminId = UUID.randomUUID();
        String finUser = "finadmin_" + deptAdminId.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO app_user (user_id, username, email, password_hash, full_name, department_id, must_change_password, is_active) VALUES (?, ?, ?, ?, 'Fin Admin', ?, FALSE, TRUE)",
                deptAdminId, finUser, finUser + "@pcwatch.local", passwordEncoder.encode("FinAdmin@123"), deptA);
        jdbcTemplate.update(
                "INSERT INTO app_user_role (user_id, role_id) SELECT ?, role_id FROM app_role WHERE role_name = 'DEPARTMENT_ADMIN'",
                deptAdminId);

        MvcResult finLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + finUser + "\",\"password\":\"FinAdmin@123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String finToken = objectMapper.readTree(finLogin.getResponse().getContentAsString()).get("accessToken").asText();

        // Requesting deptB must fail 403
        mockMvc.perform(get("/api/v1/admin/reports/export")
                        .header("Authorization", "Bearer " + finToken)
                        .param("category", "INVENTORY")
                        .param("departmentId", deptB.toString()))
                .andExpect(status().isForbidden());

        // Default inventory export for finadmin must include pcA and NOT pcB
        MvcResult finCsv = mockMvc.perform(get("/api/v1/admin/reports/export")
                        .header("Authorization", "Bearer " + finToken)
                        .param("category", "INVENTORY"))
                .andExpect(status().isOk())
                .andReturn();
        String finCsvBody = finCsv.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(finCsvBody).contains("AST-A1");
        assertThat(finCsvBody).doesNotContain("OPS-WS-01");

        // DEPARTMENT_ADMIN lacks PERM_VIEW_AUDIT_LOGS -> 403
        mockMvc.perform(get("/api/v1/admin/audit/events")
                        .header("Authorization", "Bearer " + finToken))
                .andExpect(status().isForbidden());

        // 7. Audit Viewer & Chain Integrity Verification (APP_AUDIT & COMMAND_AUDIT)
        mockMvc.perform(get("/api/v1/admin/audit/events")
                        .header("Authorization", "Bearer " + adminToken)
                        .param("stream", "APP_AUDIT")
                        .param("action", "REPORT_EXPORTED")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stream").value("APP_AUDIT"))
                .andExpect(jsonPath("$.totalElements").isNumber());

        MvcResult verifyRes = mockMvc.perform(post("/api/v1/admin/audit/verify")
                        .header("Authorization", "Bearer " + adminToken)
                        .param("stream", "ALL"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode verifyArr = objectMapper.readTree(verifyRes.getResponse().getContentAsString());
        assertThat(verifyArr.size()).isEqualTo(2);
        assertThat(verifyArr.get(0).get("state").asText()).isEqualTo(AuditIntegrityService.IntegrityState.VALID.name());
        assertThat(verifyArr.get(1).get("state").asText()).isEqualTo(AuditIntegrityService.IntegrityState.VALID.name());

        // 8. Optional 2,000-endpoint scale export benchmark (PostgreSQL 18.4)
        if (include2000EndpointBenchmark) {
            for (int i = 0; i < 2000; i++) {
                UUID id = UUID.randomUUID();
                jdbcTemplate.update(
                        "INSERT INTO pc_master (pc_id, hostname, asset_number, os_family, department_id, is_active, registration_source) VALUES (?, ?, ?, 'WINDOWS', ?, TRUE, 'MANUAL')",
                        id, "SCALE-PC-" + i, "SCL-" + i, deptA);
            }
            var principal = new PcWatchPrincipal(
                    adminUserId, "admin", null,
                    Set.of(RoleName.SUPER_ADMIN), Set.of(Permission.VIEW_REPORTS), false);
            var filter = new ReportDtos.ReportFilter(
                    ReportDtos.ReportCategory.INVENTORY, null, null, null, null, null,
                    null, null, null, null, null, "UTC");
            long t0 = System.nanoTime();
            ReportService.ExportedReport xlsx2k = reportService.exportReport(
                    principal, filter, ReportDtos.ExportFormat.XLSX, "127.0.0.1");
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
            assertThat(xlsx2k.bytes().length).isGreaterThan(10_000);
            System.out.printf("PHASE13_BENCHMARK_2000_XLSX: rows>=2002, bytes=%d, durationMs=%d%n",
                    xlsx2k.bytes().length, elapsedMs);
        }
    }
}

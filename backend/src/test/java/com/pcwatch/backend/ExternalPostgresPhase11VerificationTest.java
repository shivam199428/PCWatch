package com.pcwatch.backend;

import com.pcwatch.backend.analytics.AnalyticsRepository;
import com.pcwatch.backend.analytics.DailyAggregationService;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "PCWATCH_TEST_DB_URL", matches = ".+")
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ExternalPostgresPhase11VerificationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("PCWATCH_TEST_DB_URL"));
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("PCWATCH_TEST_DB_USER", "pcwatch_migrator"));
        registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("PCWATCH_TEST_DB_PASS", ""));
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DailyAggregationService aggregationService;

    @Autowired
    private AnalyticsRepository analyticsRepository;

    @Test
    @Order(1)
    void flywayV7AndDefaultScheduleExist() {
        Integer v7Count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '7' AND success = true",
                Integer.class);
        assertThat(v7Count).isEqualTo(1);

        Integer schedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pc_office_schedule WHERE is_enabled = TRUE",
                Integer.class);
        assertThat(schedCount).isGreaterThanOrEqualTo(1);
    }

    @Test
    @Order(2)
    void dailyAggregationIdempotencyRetentionGateAndDepartmentIsolationWorkOnPostgres() throws Exception {
        String adminJwt = loginAdmin();

        UUID engDept = UUID.randomUUID();
        UUID finDept = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO pc_department (department_id, code, name) VALUES (?, 'ENG11', 'Eng Phase 11')", engDept);
        jdbcTemplate.update("INSERT INTO pc_department (department_id, code, name) VALUES (?, 'FIN11', 'Fin Phase 11')", finDept);

        UUID finPc = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO pc_master (pc_id, asset_number, hostname, os_family, department_id, registration_source, is_active) VALUES (?, 'AST-P11-FIN', 'P11-FIN-01', 'WINDOWS', ?, 'MANUAL', TRUE)",
                finPc, finDept);

        LocalDate todayUtc = LocalDate.now(ZoneOffset.UTC);
        Instant t1 = todayUtc.atTime(15, 0).toInstant(ZoneOffset.UTC); // 20:30 IST (after-hours!)
        Instant t2 = todayUtc.atTime(15, 30).toInstant(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO pc_session_history (session_id, pc_id, session_state, active_sessions_count, started_at, last_observed_at, source) VALUES (?, ?, 'ACTIVE', 1, ?, ?, 'HEARTBEAT')",
                UUID.randomUUID(), finPc, Timestamp.from(t1), Timestamp.from(t2));

        // Run aggregation twice -> idempotent, job log COMPLETED for both UPTIME_DAILY and PING_DAILY
        aggregationService.runDailyAggregation(todayUtc);
        aggregationService.runDailyAggregation(todayUtc);

        Integer completedJobs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pc_aggregation_job_log WHERE target_date = ? AND status = 'COMPLETED'",
                Integer.class, java.sql.Date.valueOf(todayUtc));
        assertThat(completedJobs).isEqualTo(2);

        // Verify analytics endpoints
        mockMvc.perform(get("/api/v1/admin/analytics/availability")
                        .header("Authorization", "Bearer " + adminJwt)
                        .param("from", todayUtc.toString())
                        .param("to", todayUtc.toString())
                        .param("departmentId", finDept.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onlineSeconds").value(1800))
                .andExpect(jsonPath("$.afterHoursOnlineSeconds").value(1800));

        mockMvc.perform(get("/api/v1/admin/analytics/after-hours")
                        .header("Authorization", "Bearer " + adminJwt)
                        .param("from", todayUtc.toString())
                        .param("to", todayUtc.toString())
                        .param("departmentId", finDept.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalAfterHoursOnlineSeconds").value(1800))
                .andExpect(jsonPath("$.topPcs[0].hostname").value("P11-FIN-01"));

        // Create schedule & holiday via API
        mockMvc.perform(post("/api/v1/admin/schedules")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Fin Shift",
                                  "departmentId": "%s",
                                  "timezone": "Asia/Kolkata",
                                  "workingDays": [1,2,3,4,5],
                                  "startTime": "09:00:00",
                                  "endTime": "18:00:00",
                                  "effectiveFrom": "2026-01-01"
                                }
                                """.formatted(finDept)))
                .andExpect(status().isCreated());

        // Department isolation: ENG11 admin cannot view FIN11 PC uptime or FIN11 availability
        mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "eng11_admin",
                                  "email": "eng11_admin@pcwatch.internal",
                                  "initialPassword": "Pass@1234",
                                  "departmentId": "%s",
                                  "roles": ["DEPARTMENT_ADMIN"]
                                }
                                """.formatted(engDept)))
                .andExpect(status().isCreated());

        MvcResult engLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"eng11_admin\",\"password\":\"Pass@1234\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String engJwt = objectMapper.readTree(engLogin.getResponse().getContentAsString()).get("accessToken").asText();

        mockMvc.perform(get("/api/v1/admin/analytics/pcs/" + finPc + "/uptime")
                        .header("Authorization", "Bearer " + engJwt))
                .andExpect(status().isForbidden());

        // Retention gate test: create an old partition (> 35 days ago) WITHOUT completed aggregation -> MUST NOT drop
        LocalDate oldDate = todayUtc.minusDays(35);
        String oldPart = "pc_heartbeat_" + oldDate.toString().replace("-", "");
        String nextDay = oldDate.plusDays(1).toString();
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + oldPart + " PARTITION OF pc_heartbeat FOR VALUES FROM ('"
                + oldDate + " 00:00:00+00') TO ('" + nextDay + " 00:00:00+00')");

        List<Map<String, Object>> skippedDrop = analyticsRepository.dropExpiredTelemetryPartitions(30);
        assertThat(skippedDrop).anyMatch(r -> oldPart.equals(r.get("table_name")) && Boolean.FALSE.equals(r.get("dropped")));

        // After BOTH UPTIME_DAILY and PING_DAILY complete for oldDate -> partition IS dropped!
        aggregationService.runDailyAggregation(oldDate);
        List<Map<String, Object>> dropped = analyticsRepository.dropExpiredTelemetryPartitions(30);
        assertThat(dropped).anyMatch(r -> oldPart.equals(r.get("table_name")) && Boolean.TRUE.equals(r.get("dropped")));
    }

    private String loginAdmin() throws Exception {
        String password = System.getenv().getOrDefault("PCWATCH_BOOTSTRAP_ADMIN_PASSWORD", "Admin@123");
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "username": "admin", "password": "%s" }
                                """.formatted(password)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(loginResult.getResponse().getContentAsString()).get("accessToken").asText();
    }
}

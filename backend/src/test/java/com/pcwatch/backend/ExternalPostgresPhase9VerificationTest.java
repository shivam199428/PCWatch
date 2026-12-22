package com.pcwatch.backend;

import com.pcwatch.backend.status.HybridStatusService;
import com.pcwatch.backend.status.StatusEnums;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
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
class ExternalPostgresPhase9VerificationTest {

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
    private HybridStatusService hybridStatusService;

    @Test
    @Order(1)
    void flywayV6AndSessionHistoryTableAreReady() {
        Integer v6Count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '6' AND success = true",
                Integer.class);
        assertThat(v6Count).isEqualTo(1);
    }

    @Test
    @Order(2)
    void hybridStatusTransitionsSleeping72hExpirySessionHistoryAndDepartmentIsolationWorkOnPostgres() throws Exception {
        String adminJwt = loginAdmin();

        UUID engDeptId = UUID.randomUUID();
        UUID finDeptId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO pc_department (department_id, code, name) VALUES (?, 'ENG9', 'Eng Phase 9')", engDeptId);
        jdbcTemplate.update("INSERT INTO pc_department (department_id, code, name) VALUES (?, 'FIN9', 'Fin Phase 9')", finDeptId);

        // 1. Create PC in FIN9 and enroll agent directly
        MvcResult pcRes = mockMvc.perform(post("/api/v1/admin/pcs")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "assetNumber": "AST-P9-01",
                                  "hostname": "P9-WIN-01",
                                  "ipAddress": "127.0.0.1",
                                  "osFamily": "WINDOWS",
                                  "departmentId": "%s"
                                }
                                """.formatted(finDeptId)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID pcId = UUID.fromString(objectMapper.readTree(pcRes.getResponse().getContentAsString()).get("pcId").asText());

        MvcResult enrRes = mockMvc.perform(post("/api/v1/admin/enrollments")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "targetPcId": "%s", "label": "P9", "maxUses": 1, "expiresInHours": 24 }
                                """.formatted(pcId)))
                .andExpect(status().isCreated())
                .andReturn();
        String enrollmentToken = objectMapper.readTree(enrRes.getResponse().getContentAsString()).get("enrollmentToken").asText();

        MvcResult agentEnrollRes = mockMvc.perform(post("/api/v1/agent/enroll")
                        .header("Authorization", "Bearer " + enrollmentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "installationId": "%s",
                                  "agentVersion": "0.5.0-phase5",
                                  "osFamily": "WINDOWS",
                                  "hostname": "P9-WIN-01",
                                  "ipAddress": "127.0.0.1"
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isCreated())
                .andReturn();
        String agentToken = objectMapper.readTree(agentEnrollRes.getResponse().getContentAsString()).get("agentToken").asText();

        // 2. Heartbeat with 2 active sessions -> overallStatus = ONLINE, 1 open session in pc_session_history
        UUID hbKey1 = UUID.randomUUID();
        String hb1 = """
                {
                  "heartbeatIdempotencyKey": "%s",
                  "agentTimestamp": "%s",
                  "agentVersion": "0.5.0-phase5",
                  "ipAddress": "127.0.0.1",
                  "bootTime": "2026-12-22T01:00:00Z",
                  "uptimeSec": 3600,
                  "cpuPercent": 10.0,
                  "ramPercent": 40.0,
                  "diskPercent": 30.0,
                  "activeSessionsCount": 2,
                  "powerEvents": []
                }
                """.formatted(hbKey1, Instant.now().toString());
        mockMvc.perform(post("/api/v1/agent/heartbeat")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hb1))
                .andExpect(status().isOk());

        // Replay exact same heartbeat -> session count in pc_session_history stays 1
        mockMvc.perform(post("/api/v1/agent/heartbeat")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hb1))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/admin/pcs/" + pcId + "/status")
                        .header("Authorization", "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overallStatus").value("ONLINE"))
                .andExpect(jsonPath("$.agentStatus").value("HEALTHY"))
                .andExpect(jsonPath("$.powerState").value("ACTIVE"));

        mockMvc.perform(get("/api/v1/admin/pcs/" + pcId + "/sessions")
                        .header("Authorization", "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].activeSessionsCount").value(2))
                .andExpect(jsonPath("$[0].endedAt").isEmpty());

        // 3. Send SLEEP power event -> overallStatus = SLEEPING
        String hbSleep = """
                {
                  "heartbeatIdempotencyKey": "%s",
                  "agentTimestamp": "%s",
                  "agentVersion": "0.5.0-phase5",
                  "ipAddress": "127.0.0.1",
                  "bootTime": "2026-12-22T01:00:00Z",
                  "uptimeSec": 3660,
                  "activeSessionsCount": 2,
                  "powerEvents": [
                    { "eventType": "SLEEP", "confidence": "CONFIRMED", "eventId": 42, "occurredAtUtc": "%s" }
                  ]
                }
                """.formatted(UUID.randomUUID(), Instant.now().toString(), Instant.now().toString());
        mockMvc.perform(post("/api/v1/agent/heartbeat")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hbSleep))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/admin/pcs/" + pcId + "/status")
                        .header("Authorization", "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overallStatus").value("SLEEPING"))
                .andExpect(jsonPath("$.powerState").value("SLEEPING"));

        // 4. Simulate 73 hours elapsed -> reconcileStaleAndSleepingStates() expires SLEEPING to UNKNOWN
        Instant oldSleep = Instant.now().minus(73, ChronoUnit.HOURS);
        jdbcTemplate.update(
                "UPDATE pc_status_current SET sleep_started_at = ?, last_heartbeat_at = ? WHERE pc_id = ?",
                java.sql.Timestamp.from(oldSleep), java.sql.Timestamp.from(oldSleep), pcId);
        hybridStatusService.reconcileStaleAndSleepingStates();

        mockMvc.perform(get("/api/v1/admin/pcs/" + pcId + "/status")
                        .header("Authorization", "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overallStatus").value("UNKNOWN"))
                .andExpect(jsonPath("$.sleepExpiredAt").isNotEmpty())
                .andExpect(jsonPath("$.powerState").value("SLEEPING"));

        // 5. Department isolation: ENG9 DEPARTMENT_ADMIN gets 403 on FIN9 PC status & sessions
        mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "eng9_admin",
                                  "email": "eng9_admin@pcwatch.internal",
                                  "initialPassword": "Pass@1234",
                                  "departmentId": "%s",
                                  "roles": ["DEPARTMENT_ADMIN"]
                                }
                                """.formatted(engDeptId)))
                .andExpect(status().isCreated());
        MvcResult engLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"eng9_admin\",\"password\":\"Pass@1234\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String engJwt = objectMapper.readTree(engLogin.getResponse().getContentAsString()).get("accessToken").asText();

        mockMvc.perform(get("/api/v1/admin/pcs/" + pcId + "/status")
                        .header("Authorization", "Bearer " + engJwt))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/pcs/" + pcId + "/sessions")
                        .header("Authorization", "Bearer " + engJwt))
                .andExpect(status().isForbidden());
    }

    @Test
    @Order(3)
    void benchmark2000PcHybridRecalculationOnPostgres() {
        List<UUID> pcIds = new ArrayList<>(2000);
        for (int i = 0; i < 2000; i++) {
            UUID id = UUID.randomUUID();
            pcIds.add(id);
            jdbcTemplate.update(
                    "INSERT INTO pc_master (pc_id, asset_number, hostname, os_family, registration_source, is_active) VALUES (?, ?, ?, 'WINDOWS', 'MANUAL', TRUE)",
                    id, "P9-PERF-" + i, "P9-HOST-" + i);
            jdbcTemplate.update(
                    "INSERT INTO pc_status_current (pc_id, overall_status, agent_status, network_status, power_state, last_heartbeat_at) VALUES (?, 'UNKNOWN', 'HEALTHY', 'REACHABLE', 'ACTIVE', now())",
                    id);
        }

        long startNs = System.nanoTime();
        hybridStatusService.recalculateForPcs(pcIds);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        System.out.printf("PHASE9_PERF_2000_RECALCULATIONS: count=%d elapsedMs=%d%n", pcIds.size(), elapsedMs);
        assertThat(elapsedMs).isLessThan(15_000L);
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
        JsonNode json = objectMapper.readTree(loginResult.getResponse().getContentAsString());
        return json.get("accessToken").asText();
    }
}

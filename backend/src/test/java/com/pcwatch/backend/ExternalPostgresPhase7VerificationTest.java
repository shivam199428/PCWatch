package com.pcwatch.backend;

import com.pcwatch.backend.audit.AuditService;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "PCWATCH_TEST_DB_URL", matches = ".+")
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ExternalPostgresPhase7VerificationTest {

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
    private AuditService auditService;

    @Test
    @Order(1)
    void flywayV4PartitionsAndSchemaConstraintsAreActive() {
        Integer v4Count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '4' AND success = true",
                Integer.class);
        assertThat(v4Count).isEqualTo(1);

        Integer partitionCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_inherits WHERE inhparent = 'pc_heartbeat'::regclass",
                Integer.class);
        assertThat(partitionCount).isGreaterThanOrEqualTo(15);
    }

    @Test
    @Order(2)
    void fullEnrollmentPendingLinkHeartbeatIdempotencyBackfillRotationAndRevocationFlow() throws Exception {
        String adminJwt = loginBootstrapAdmin();

        // 1. Create a PC inventory record
        String pcPayload = """
                {
                  "assetNumber": "AST-P7-%s",
                  "hostname": "PHASE7-WIN-01",
                  "ipAddress": "10.208.99.10",
                  "osFamily": "WINDOWS"
                }
                """.formatted(UUID.randomUUID().toString().substring(0, 8));
        MvcResult pcRes = mockMvc.perform(post("/api/v1/admin/pcs")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pcPayload))
                .andExpect(status().isCreated())
                .andReturn();
        UUID pcId = UUID.fromString(objectMapper.readTree(pcRes.getResponse().getContentAsString()).get("pcId").asText());

        // 2. Create an unbound enrollment token (triggers PENDING_LINK)
        MvcResult enrRes = mockMvc.perform(post("/api/v1/admin/enrollments")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "label": "Phase 7 Test Batch",
                                  "maxUses": 2,
                                  "expiresInHours": 24
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.enrollmentToken").isNotEmpty())
                .andReturn();
        String enrollmentToken = objectMapper.readTree(enrRes.getResponse().getContentAsString())
                .get("enrollmentToken").asText();

        // 3. Enroll Windows agent -> PENDING_LINK
        UUID installationId = UUID.randomUUID();
        String enrollBody = """
                {
                  "installationId": "%s",
                  "agentVersion": "0.5.0-phase5",
                  "osFamily": "WINDOWS",
                  "hostname": "PHASE7-WIN-01",
                  "ipAddress": "10.208.99.10",
                  "macAddress": "00:11:22:33:44:55",
                  "serialNumber": "SN-P7-%s",
                  "osName": "Microsoft Windows 11 Pro",
                  "osVersion": "10.0.26200",
                  "serviceAccount": "NT AUTHORITY\\\\SYSTEM"
                }
                """.formatted(installationId, installationId.toString().substring(0, 8));

        MvcResult agentEnrollRes = mockMvc.perform(post("/api/v1/agent/enroll")
                        .header("Authorization", "Bearer " + enrollmentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(enrollBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.enrollmentStatus").value("PENDING_LINK"))
                .andExpect(jsonPath("$.pcId").isEmpty())
                .andReturn();
        JsonNode enrollJson = objectMapper.readTree(agentEnrollRes.getResponse().getContentAsString());
        UUID agentId = UUID.fromString(enrollJson.get("agentId").asText());
        String agentToken = enrollJson.get("agentToken").asText();

        // Duplicate enrollment with same installationId must fail with 409
        mockMvc.perform(post("/api/v1/agent/enroll")
                        .header("Authorization", "Bearer " + enrollmentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(enrollBody))
                .andExpect(status().isConflict());

        // 4. Send concurrent duplicate heartbeats while PENDING_LINK
        UUID hbKey = UUID.randomUUID();
        String hbTime = Instant.now().toString();
        String hbBody = """
                {
                  "heartbeatIdempotencyKey": "%s",
                  "agentTimestamp": "%s",
                  "agentVersion": "0.5.0-phase5",
                  "ipAddress": "10.208.99.10",
                  "bootTime": "2026-12-21T01:00:00Z",
                  "uptimeSec": 1200,
                  "cpuPercent": 15.5,
                  "ramPercent": 52.0,
                  "diskPercent": 41.2,
                  "activeSessionsCount": 1,
                  "powerEvents": []
                }
                """.formatted(hbKey, hbTime);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            tasks.add(() -> mockMvc.perform(post("/api/v1/agent/heartbeat")
                            .header("Authorization", "Bearer " + agentToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(hbBody))
                    .andReturn().getResponse().getStatus());
        }
        List<Future<Integer>> futures = pool.invokeAll(tasks);
        pool.shutdown();
        for (Future<Integer> f : futures) {
            assertThat(f.get()).isEqualTo(200);
        }

        Integer hbRowsForKey = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pc_heartbeat WHERE agent_id = ? AND heartbeat_idempotency_key = ?",
                Integer.class, agentId, hbKey);
        assertThat(hbRowsForKey).isEqualTo(1);

        // 5. Same idempotency key with modified payload -> 409 Conflict
        String modifiedHbBody = hbBody.replace("1200", "9999");
        mockMvc.perform(post("/api/v1/agent/heartbeat")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(modifiedHbBody))
                .andExpect(status().isConflict());

        // 6. Verify pending-links lists this agent, then link it to pcId and verify backfill
        mockMvc.perform(get("/api/v1/admin/agents/pending-links")
                        .header("Authorization", "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.agentId=='" + agentId + "')]").exists());

        mockMvc.perform(post("/api/v1/admin/agents/" + agentId + "/link")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "pcId": "%s", "createNewPc": false }
                                """.formatted(pcId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enrollmentStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.pcId").value(pcId.toString()));

        Integer backfilledCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pc_heartbeat WHERE agent_id = ? AND pc_id = ?",
                Integer.class, agentId, pcId);
        assertThat(backfilledCount).isEqualTo(1);

        // 7. Rotate agent token: old token rejected, new token accepted
        MvcResult rotateRes = mockMvc.perform(post("/api/v1/agent/rotate-token")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andReturn();
        String newAgentToken = objectMapper.readTree(rotateRes.getResponse().getContentAsString())
                .get("agentToken").asText();

        mockMvc.perform(get("/api/v1/agent/enroll/status")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/agent/enroll/status")
                        .header("Authorization", "Bearer " + newAgentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enrollmentStatus").value("ACTIVE"));

        // 8. Revoke agent: subsequent heartbeat rejected with 401
        mockMvc.perform(post("/api/v1/admin/agents/" + agentId + "/revoke")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Phase 7 test revocation\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enrollmentStatus").value("REVOKED"));

        mockMvc.perform(post("/api/v1/agent/heartbeat")
                        .header("Authorization", "Bearer " + newAgentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hbBody.replace(hbKey.toString(), UUID.randomUUID().toString())))
                .andExpect(status().isUnauthorized());

        // 9. Verify audit hash chain integrity across all Phase 7 records
        AuditService.ChainVerificationResult chainResult = auditService.verifyChain();
        assertThat(chainResult.valid()).isTrue();
    }

    @Test
    @Order(3)
    void benchmark2000HeartbeatBurstWith64ConcurrentThreads() throws Exception {
        String adminJwt = loginBootstrapAdmin();

        MvcResult enrRes = mockMvc.perform(post("/api/v1/admin/enrollments")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\":\"Perf Burst\",\"maxUses\":20,\"expiresInHours\":24}"))
                .andExpect(status().isCreated())
                .andReturn();
        String enrollmentToken = objectMapper.readTree(enrRes.getResponse().getContentAsString())
                .get("enrollmentToken").asText();

        List<String> agentTokens = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String enrollBody = """
                    {
                      "installationId": "%s",
                      "agentVersion": "0.5.0-phase5",
                      "osFamily": "LINUX",
                      "hostname": "PERF-LINUX-%02d",
                      "ipAddress": "10.208.88.%d"
                    }
                    """.formatted(UUID.randomUUID(), i, 10 + i);
            MvcResult res = mockMvc.perform(post("/api/v1/agent/enroll")
                            .header("Authorization", "Bearer " + enrollmentToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(enrollBody))
                    .andExpect(status().isCreated())
                    .andReturn();
            agentTokens.add(objectMapper.readTree(res.getResponse().getContentAsString()).get("agentToken").asText());
        }

        int totalRequests = 2000;
        ExecutorService pool = Executors.newFixedThreadPool(64);
        long startNs = System.nanoTime();
        List<Callable<Integer>> tasks = new ArrayList<>(totalRequests);
        for (int i = 0; i < totalRequests; i++) {
            final String token = agentTokens.get(i % agentTokens.size());
            final String body = """
                    {
                      "heartbeatIdempotencyKey": "%s",
                      "agentTimestamp": "%s",
                      "agentVersion": "0.5.0-phase5",
                      "ipAddress": "10.208.88.10",
                      "uptimeSec": %d,
                      "cpuPercent": 22.5,
                      "ramPercent": 51.0,
                      "diskPercent": 40.0,
                      "activeSessionsCount": 1,
                      "powerEvents": []
                    }
                    """.formatted(UUID.randomUUID(), Instant.now().toString(), 1000 + i);
            tasks.add(() -> mockMvc.perform(post("/api/v1/agent/heartbeat")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andReturn().getResponse().getStatus());
        }
        List<Future<Integer>> futures = pool.invokeAll(tasks);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000;
        pool.shutdown();

        for (Future<Integer> f : futures) {
            assertThat(f.get()).isEqualTo(200);
        }
        double reqPerSec = (totalRequests * 1000.0) / Math.max(1L, elapsedMs);
        System.out.printf("PHASE7_PERF_2000_HEARTBEATS: total=%d elapsedMs=%d throughput=%.2f req/s%n",
                totalRequests, elapsedMs, reqPerSec);
        assertThat(reqPerSec).isGreaterThan(33.3);
    }

    private String loginBootstrapAdmin() throws Exception {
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

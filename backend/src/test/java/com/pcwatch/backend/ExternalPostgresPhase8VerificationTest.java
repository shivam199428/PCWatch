package com.pcwatch.backend;

import com.pcwatch.backend.ping.NetworkStatus;
import com.pcwatch.backend.ping.PingDtos;
import com.pcwatch.backend.ping.PingMonitoringService;
import com.pcwatch.backend.ping.PingRepository;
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
class ExternalPostgresPhase8VerificationTest {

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
    private PingMonitoringService pingMonitoringService;

    @Autowired
    private PingRepository pingRepository;

    @Test
    @Order(1)
    void flywayV5AndPingPartitionsAreReady() {
        Integer v5Count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '5' AND success = true",
                Integer.class);
        assertThat(v5Count).isEqualTo(1);

        Integer partitionCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_inherits WHERE inhparent = 'pc_ping_history'::regclass",
                Integer.class);
        assertThat(partitionCount).isGreaterThanOrEqualTo(15);
    }

    @Test
    @Order(2)
    void pingCycleExcludesConflictsUpdatesNetworkOnlyAndEnforcesDepartmentIsolation() throws Exception {
        String adminJwt = loginAdmin();

        // Create two departments (ENG8, FIN8)
        UUID engDeptId = UUID.randomUUID();
        UUID finDeptId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO pc_department (department_id, code, name) VALUES (?, 'ENG8', 'Eng Phase 8')", engDeptId);
        jdbcTemplate.update("INSERT INTO pc_department (department_id, code, name) VALUES (?, 'FIN8', 'Fin Phase 8')", finDeptId);

        // Create FIN PC with 127.0.0.1 (live ICMP REACHABLE) and an ip_conflict=true PC (must be excluded)
        MvcResult finPcRes = mockMvc.perform(post("/api/v1/admin/pcs")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "assetNumber": "AST-P8-LOOP",
                                  "hostname": "P8-LOOPBACK",
                                  "ipAddress": "127.0.0.1",
                                  "osFamily": "WINDOWS",
                                  "departmentId": "%s"
                                }
                                """.formatted(finDeptId)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID finPcId = UUID.fromString(objectMapper.readTree(finPcRes.getResponse().getContentAsString()).get("pcId").asText());

        UUID conflictPcId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO pc_master (pc_id, asset_number, hostname, ip_address, os_family, registration_source, ip_conflict, is_active)
                VALUES (?, 'AST-P8-CONF', 'P8-CONFLICT', CAST('127.0.0.1' AS INET), 'LINUX', 'MANUAL', TRUE, TRUE)
                """,
                conflictPcId);

        assertThat(pingRepository.findEligibleTargets())
                .anyMatch(t -> t.pcId().equals(finPcId))
                .noneMatch(t -> t.pcId().equals(conflictPcId));

        // Trigger on-demand live ICMP probe for finPcId
        mockMvc.perform(post("/api/v1/admin/pcs/" + finPcId + "/ping-now")
                        .header("Authorization", "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.networkStatus").value("REACHABLE"))
                .andExpect(jsonPath("$.attemptsMade").value(1));

        // Verify pc_status_current updated ONLY network fields and preserved agent_status/overall_status defaults
        var statusRow = jdbcTemplate.queryForMap(
                "SELECT overall_status, agent_status, network_status, last_ping_rtt_ms FROM pc_status_current WHERE pc_id = ?",
                finPcId);
        assertThat(statusRow.get("network_status")).isEqualTo("REACHABLE");
        assertThat(statusRow.get("agent_status")).isEqualTo("NOT_ENROLLED");
        assertThat(statusRow.get("overall_status")).isEqualTo("UNKNOWN");
        assertThat(statusRow.get("last_ping_rtt_ms")).isNotNull();

        // Verify ping-history returns the persisted observation
        mockMvc.perform(get("/api/v1/admin/pcs/" + finPcId + "/ping-history")
                        .header("Authorization", "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].networkStatus").value("REACHABLE"));

        // Create DEPARTMENT_ADMIN in ENG8 and verify cross-department access to FIN8 PC ping APIs is 403 Forbidden
        mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "eng8_admin",
                                  "email": "eng8_admin@pcwatch.internal",
                                  "initialPassword": "Pass@1234",
                                  "departmentId": "%s",
                                  "roles": ["DEPARTMENT_ADMIN"]
                                }
                                """.formatted(engDeptId)))
                .andExpect(status().isCreated());

        MvcResult engLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"eng8_admin\",\"password\":\"Pass@1234\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String engJwt = objectMapper.readTree(engLogin.getResponse().getContentAsString()).get("accessToken").asText();

        mockMvc.perform(get("/api/v1/admin/pcs/" + finPcId + "/ping-history")
                        .header("Authorization", "Bearer " + engJwt))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/admin/pcs/" + finPcId + "/ping-now")
                        .header("Authorization", "Bearer " + engJwt))
                .andExpect(status().isForbidden());
    }

    @Test
    @Order(3)
    void benchmark2000EndpointCycleWith100BoundedVirtualThreadsAndPostgresPersistence() {
        // Seed 2,000 loopback-targeted test PCs and run full bounded virtual-thread cycle + batch persistence
        for (int i = 0; i < 2000; i++) {
            jdbcTemplate.update(
                    """
                    INSERT INTO pc_master (pc_id, asset_number, hostname, ip_address, os_family, registration_source, ip_conflict, is_active)
                    VALUES (?, ?, ?, CAST('127.0.0.1' AS INET), 'WINDOWS', 'MANUAL', FALSE, TRUE)
                    """,
                    UUID.randomUUID(), "PERF-P8-" + i, "PERF-P8-HOST-" + i);
        }

        PingDtos.PingCycleSummary summary = pingMonitoringService.runCycle();
        System.out.printf("PHASE8_PERF_2000_PROBES: total=%d reachable=%d elapsedMs=%d%n",
                summary.totalTargets(), summary.reachableCount(), summary.elapsedMs());
        assertThat(summary.totalTargets()).isGreaterThanOrEqualTo(2000);
        assertThat(summary.reachableCount()).isGreaterThanOrEqualTo(2000);
        assertThat(summary.elapsedMs()).isLessThan(62_000L);
        assertThat(pingMonitoringService.availablePermits()).isEqualTo(100);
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

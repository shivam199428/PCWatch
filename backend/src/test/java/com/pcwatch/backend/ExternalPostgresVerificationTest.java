package com.pcwatch.backend;

import com.pcwatch.backend.auth.AuthController;
import com.pcwatch.backend.auth.TotpService;
import jakarta.servlet.http.Cookie;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "PCWATCH_TEST_DB_URL", matches = ".+")
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ExternalPostgresVerificationTest {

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
    private TotpService totpService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    @Order(1)
    void phase2FlywayV1ToV3AndRolePrivilegesAreEnforced() throws Exception {
        Integer successCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version IN ('1', '2', '3') AND success = true",
                Integer.class);
        assertThat(successCount).isEqualTo(3);

        Integer chainCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_chain_head WHERE chain_name IN ('APP_AUDIT', 'COMMAND_AUDIT')",
                Integer.class);
        assertThat(chainCount).isEqualTo(2);

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO audit_chain_head (chain_name, last_seq, last_hash) VALUES ('BAD', -1, '0000')"))
                .isInstanceOf(Exception.class);

        // Verify pcwatch_app least-privilege grants inside a single transaction
        transactionTemplate.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute("SET LOCAL ROLE pcwatch_app");
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM audit_chain_head", Integer.class)).isEqualTo(2);
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "UPDATE audit_chain_head SET chain_name = 'TAMPERED' WHERE chain_name = 'APP_AUDIT'"))
                    .isInstanceOf(Exception.class);
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "DELETE FROM audit_chain_head WHERE chain_name = 'APP_AUDIT'"))
                    .isInstanceOf(Exception.class);
            assertThatThrownBy(() -> jdbcTemplate.update(
                    "DELETE FROM app_audit_log"))
                    .isInstanceOf(Exception.class);
        });

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        // Protected operational endpoint requires authentication after Phase 3
        mockMvc.perform(get("/api/v1/system/info"))
                .andExpect(status().isUnauthorized());

        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"Admin@123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String token = objectMapper.readTree(loginRes.getResponse().getContentAsString()).get("accessToken").asText();

        mockMvc.perform(get("/api/v1/system/info")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.application").value("pcwatch-backend"))
                .andExpect(jsonPath("$.configEntriesCount").value(9));
    }

    @Test
    @Order(3)
    void phase3AuthBootstrapRefreshReuseMfaAndAuditVerifyWorkOnPostgres() throws Exception {
        String hash = jdbcTemplate.queryForObject(
                "SELECT password_hash FROM app_user WHERE username = 'admin'", String.class);
        assertThat(hash).startsWith("$argon2id$");

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"unknown\",\"password\":\"Wrong@123\"}"))
                .andExpect(status().isUnauthorized());

        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"Admin@123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.username").value("admin"))
                .andExpect(jsonPath("$.user.mustChangePassword").value(true))
                .andReturn();

        JsonNode loginJson = objectMapper.readTree(loginRes.getResponse().getContentAsString());
        String accessToken = loginJson.get("accessToken").asText();
        Cookie refreshCookie1 = loginRes.getResponse().getCookie(AuthController.REFRESH_COOKIE_NAME);
        assertThat(refreshCookie1).isNotNull();

        MvcResult refreshRes = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie1)
                        .header("X-Requested-With", "XMLHttpRequest"))
                .andExpect(status().isOk())
                .andReturn();
        Cookie refreshCookie2 = refreshRes.getResponse().getCookie(AuthController.REFRESH_COOKIE_NAME);
        assertThat(refreshCookie2).isNotNull();

        // Reuse detection revokes family
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie1)
                        .header("X-Requested-With", "XMLHttpRequest"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie2)
                        .header("X-Requested-With", "XMLHttpRequest"))
                .andExpect(status().isUnauthorized());

        // MFA enroll + activate + step-up reauth
        MvcResult mfaRes = mockMvc.perform(post("/api/v1/auth/mfa/enroll")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andReturn();
        String secret = objectMapper.readTree(mfaRes.getResponse().getContentAsString()).get("secret").asText();
        String totpCode = totpService.generateCurrentCode(secret);

        mockMvc.perform(post("/api/v1/auth/mfa/verify-activate")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"totpCode\":\"" + totpCode + "\"}"))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/auth/reauthenticate")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"Admin@123\",\"totpCode\":\"" + totpCode + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.elevationToken").isNotEmpty());

        mockMvc.perform(get("/api/v1/admin/audit-logs/verify")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true));
    }

    @Test
    @Order(2)
    void phase4InventoryDepartmentIsolationAndCsvImportWorkOnPostgres() throws Exception {
        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"Admin@123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String adminToken = objectMapper.readTree(loginRes.getResponse().getContentAsString()).get("accessToken").asText();

        // Create two departments
        MvcResult d1Res = mockMvc.perform(post("/api/v1/admin/departments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"ENG\",\"name\":\"Engineering\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String deptEngId = objectMapper.readTree(d1Res.getResponse().getContentAsString()).get("departmentId").asText();

        MvcResult d2Res = mockMvc.perform(post("/api/v1/admin/departments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"FIN\",\"name\":\"Finance\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String deptFinId = objectMapper.readTree(d2Res.getResponse().getContentAsString()).get("departmentId").asText();

        // Create a DEPARTMENT_ADMIN for ENG and a MONITORING_OPERATOR
        mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"eng_admin\",\"email\":\"eng@pcwatch.internal\",\"initialPassword\":\"Pass@1234\",\"departmentId\":\"" + deptEngId + "\",\"roles\":[\"DEPARTMENT_ADMIN\"]}"))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"mon_op\",\"email\":\"mon@pcwatch.internal\",\"initialPassword\":\"Pass@1234\",\"roles\":[\"MONITORING_OPERATOR\"]}"))
                .andExpect(status().isCreated());

        // Create PC in FIN
        MvcResult finPcRes = mockMvc.perform(post("/api/v1/admin/pcs")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"hostname\":\"FIN-PC-01\",\"ipAddress\":\"10.208.20.10\",\"osFamily\":\"WINDOWS\",\"assetNumber\":\"AST-FIN-1\",\"departmentId\":\"" + deptFinId + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String finPcId = objectMapper.readTree(finPcRes.getResponse().getContentAsString()).get("pcId").asText();

        // Login as eng_admin and verify cross-department access to FIN-PC-01 is 403 Forbidden
        MvcResult engLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"eng_admin\",\"password\":\"Pass@1234\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String engToken = objectMapper.readTree(engLogin.getResponse().getContentAsString()).get("accessToken").asText();

        mockMvc.perform(get("/api/v1/admin/pcs/" + finPcId)
                        .header("Authorization", "Bearer " + engToken))
                .andExpect(status().isForbidden());

        // Login as mon_op and verify read-only (POST /pcs -> 403, GET /pcs -> 200)
        MvcResult monLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"mon_op\",\"password\":\"Pass@1234\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String monToken = objectMapper.readTree(monLogin.getResponse().getContentAsString()).get("accessToken").asText();

        mockMvc.perform(get("/api/v1/admin/pcs")
                        .header("Authorization", "Bearer " + monToken))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/admin/pcs")
                        .header("Authorization", "Bearer " + monToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"hostname\":\"MON-TRY\",\"ipAddress\":\"10.208.20.99\",\"osFamily\":\"LINUX\"}"))
                .andExpect(status().isForbidden());

        // CSV import preview & commit (SKIP) + duplicate commit rejection (409)
        MockMultipartFile file = new MockMultipartFile(
                "file", "pcs.csv", "text/csv",
                "ip_address,hostname,os,department\n10.208.10.51,ENG-PC-02,LINUX,ENG\n10.208.10.51,ENG-DUP,LINUX,ENG\n".getBytes(StandardCharsets.UTF_8));
        MvcResult previewRes = mockMvc.perform(multipart("/api/v1/admin/pcs/import/preview")
                        .file(file)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.validCount").value(1))
                .andExpect(jsonPath("$.errorCount").value(1))
                .andReturn();
        String previewId = objectMapper.readTree(previewRes.getResponse().getContentAsString()).get("previewId").asText();

        mockMvc.perform(post("/api/v1/admin/pcs/import/commit")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"previewId\":\"" + previewId + "\",\"conflictStrategy\":\"SKIP\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.createdCount").value(1));

        // Second commit on same previewId returns 409 Conflict
        mockMvc.perform(post("/api/v1/admin/pcs/import/commit")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"previewId\":\"" + previewId + "\",\"conflictStrategy\":\"SKIP\"}"))
                .andExpect(status().isConflict());

        // Audit chain remains valid across all persisted Phase 2-4 operations
        mockMvc.perform(get("/api/v1/admin/audit-logs/verify")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true));
    }
}

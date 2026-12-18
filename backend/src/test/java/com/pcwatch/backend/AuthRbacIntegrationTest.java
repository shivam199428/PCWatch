package com.pcwatch.backend;

import com.pcwatch.backend.auth.AuthController;
import com.pcwatch.backend.auth.TotpService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class AuthRbacIntegrationTest {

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
    private TotpService totpService;

    @Test
    void bootstrapAdminExistsWithArgon2HashAndMustChangePassword() {
        String hash = jdbcTemplate.queryForObject(
                "SELECT password_hash FROM app_user WHERE username = 'admin'", String.class);
        assertThat(hash).startsWith("$argon2id$");

        Boolean mustChange = jdbcTemplate.queryForObject(
                "SELECT must_change_password FROM app_user WHERE username = 'admin'", Boolean.class);
        assertThat(mustChange).isTrue();
    }

    @Test
    void loginRefreshRotationReuseDetectionMfaAndAuditVerifyWorkEndToEnd() throws Exception {
        // 1. Invalid credentials return generic 401
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"unknown\",\"password\":\"Wrong@123\"}"))
                .andExpect(status().isUnauthorized());

        // 2. Bootstrap admin login succeeds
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

        // 3. Refresh rotation succeeds
        MvcResult refreshRes = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie1)
                        .header("X-Requested-With", "XMLHttpRequest"))
                .andExpect(status().isOk())
                .andReturn();
        Cookie refreshCookie2 = refreshRes.getResponse().getCookie(AuthController.REFRESH_COOKIE_NAME);
        assertThat(refreshCookie2).isNotNull();

        // 4. Reusing old refreshCookie1 revokes entire family (cookie2 also invalidated)
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie1)
                        .header("X-Requested-With", "XMLHttpRequest"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie2)
                        .header("X-Requested-With", "XMLHttpRequest"))
                .andExpect(status().isUnauthorized());

        // 5. MFA enrollment + activation + step-up reauth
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

        // 6. Audit chain verification passes
        mockMvc.perform(get("/api/v1/admin/audit-logs/verify")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true));
    }
}

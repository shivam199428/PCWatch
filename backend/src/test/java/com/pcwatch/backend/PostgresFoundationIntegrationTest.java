package com.pcwatch.backend;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class PostgresFoundationIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void flywayMigratesAndSeedsFoundationTables() {
        Integer migrationCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '1' AND success = true",
                Integer.class);
        assertThat(migrationCount).isEqualTo(1);

        Integer chainCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_chain_head WHERE chain_name IN ('APP_AUDIT', 'COMMAND_AUDIT')",
                Integer.class);
        assertThat(chainCount).isEqualTo(2);
    }

    @Test
    void constraintsRejectInvalidAuditChainHeadRows() {
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO audit_chain_head (chain_name, last_seq, last_hash) VALUES ('BAD', -1, '0000')"))
                .isInstanceOf(Exception.class);
    }

    @Test
    void pcwatchAppRoleHasLeastPrivilegeColumnGrants() {
        transactionTemplate.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute("SET LOCAL ROLE pcwatch_app");
            Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM audit_chain_head", Integer.class);
            assertThat(count).isEqualTo(2);

            assertThatThrownBy(() -> jdbcTemplate.update(
                    "UPDATE audit_chain_head SET chain_name = 'TAMPERED' WHERE chain_name = 'APP_AUDIT'"))
                    .isInstanceOf(Exception.class);

            assertThatThrownBy(() -> jdbcTemplate.update(
                    "DELETE FROM audit_chain_head WHERE chain_name = 'APP_AUDIT'"))
                    .isInstanceOf(Exception.class);
        });
    }

    @Test
    void actuatorHealthAndSystemInfoReturnOk() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        // Phase 3 SecurityConfig requires authentication on /api/v1/**
        mockMvc.perform(get("/api/v1/system/info"))
                .andExpect(status().isUnauthorized());

        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"Admin@123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String token = new tools.jackson.databind.json.JsonMapper()
                .readTree(loginRes.getResponse().getContentAsString())
                .get("accessToken").asText();

        mockMvc.perform(get("/api/v1/system/info")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.application").value("pcwatch-backend"))
                .andExpect(jsonPath("$.configEntriesCount").value(greaterThanOrEqualTo(7)));
    }
}

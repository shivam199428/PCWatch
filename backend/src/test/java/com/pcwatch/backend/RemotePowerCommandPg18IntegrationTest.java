package com.pcwatch.backend;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.command.CommandService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfSystemProperty(named = "pcwatch.pg18.url", matches = ".+")
@SpringBootTest
@AutoConfigureMockMvc
class RemotePowerCommandPg18IntegrationTest {

    @DynamicPropertySource
    static void pg18Props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getProperty("pcwatch.pg18.url"));
        registry.add("spring.datasource.username", () -> System.getProperty("pcwatch.pg18.user", "postgres"));
        registry.add("spring.datasource.password", () -> System.getProperty("pcwatch.pg18.password", ""));
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AuditService auditService;

    @Autowired
    private CommandService commandService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void runsPhase12SuiteAndVerifiesLeastPrivilegeOnPostgres18() throws Exception {
        String pgVersion = jdbcTemplate.queryForObject("SELECT version()", String.class);
        assertThat(pgVersion).contains("PostgreSQL 18.4");

        Integer flywayCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = TRUE", Integer.class);
        assertThat(flywayCount).isEqualTo(8);

        RemotePowerCommandIntegrationTest.verifyPhase12EndToEnd(
                mockMvc, objectMapper, jdbcTemplate, auditService, commandService, passwordEncoder);

        // Verify pcwatch_app cannot UPDATE or DELETE pc_command_audit
        transactionTemplate.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute("SET LOCAL ROLE pcwatch_app");
            assertThatThrownBy(() -> jdbcTemplate.update("UPDATE pc_command_audit SET message = 'tamper'"))
                    .isInstanceOf(Exception.class);
            assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM pc_command_audit"))
                    .isInstanceOf(Exception.class);
        });
    }
}

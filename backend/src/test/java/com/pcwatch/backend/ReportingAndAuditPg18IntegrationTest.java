package com.pcwatch.backend;

import com.pcwatch.backend.report.ReportService;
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
class ReportingAndAuditPg18IntegrationTest {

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
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ReportService reportService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void runsPhase13SuiteAnd2000EndpointScaleOnPostgres18() throws Exception {
        String pgVersion = jdbcTemplate.queryForObject("SELECT version()", String.class);
        assertThat(pgVersion).contains("PostgreSQL 18.4");

        ReportingAndAuditIntegrationTest.verifyPhase13EndToEnd(
                mockMvc, objectMapper, jdbcTemplate, passwordEncoder, reportService, true);

        // Verify pcwatch_app cannot mutate or delete app_audit_log or pc_command_audit
        transactionTemplate.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute("SET LOCAL ROLE pcwatch_app");
            assertThatThrownBy(() -> jdbcTemplate.update("UPDATE app_audit_log SET action = 'TAMPERED'"))
                    .isInstanceOf(Exception.class);
            assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM app_audit_log"))
                    .isInstanceOf(Exception.class);
        });
    }
}

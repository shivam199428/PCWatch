package com.pcwatch.backend;

import com.pcwatch.backend.agent.AgentTokenUtil;
import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.command.CommandService;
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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class RemotePowerCommandIntegrationTest {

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
    private AuditService auditService;

    @Autowired
    private CommandService commandService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void fullRemotePowerLifecycleImmediateScheduledCancellationAndAuditChain() throws Exception {
        verifyPhase12EndToEnd(mockMvc, objectMapper, jdbcTemplate, auditService, commandService, passwordEncoder);
    }

    static void verifyPhase12EndToEnd(MockMvc mockMvc,
                                      ObjectMapper objectMapper,
                                      JdbcTemplate jdbcTemplate,
                                      AuditService auditService,
                                      CommandService commandService,
                                      PasswordEncoder passwordEncoder) throws Exception {
        // 1. Login as bootstrap admin & obtain elevation token
        String adminPassword = "Admin@123";
        // Reset must_change_password for test convenience or change password first
        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"" + adminPassword + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String accessToken = objectMapper.readTree(loginRes.getResponse().getContentAsString())
                .get("accessToken").asText();

        MvcResult reauthRes = mockMvc.perform(post("/api/v1/auth/reauthenticate")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + adminPassword + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String elevationToken = objectMapper.readTree(reauthRes.getResponse().getContentAsString())
                .get("elevationToken").asText();

        // 2. Seed department, 2 PCs (one normal, one excluded), and an active agent
        UUID deptId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO pc_department (department_id, code, name) VALUES (?, ?, ?)",
                deptId, "ENG-" + deptId.toString().substring(0, 6), "Engineering");

        UUID pcNormal = UUID.randomUUID();
        UUID pcExcluded = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO pc_master (pc_id, hostname, os_family, department_id, is_excluded_from_power_mgmt, is_active, registration_source) VALUES (?, ?, 'WINDOWS', ?, FALSE, TRUE, 'MANUAL')",
                pcNormal, "ENG-WS-01", deptId);
        jdbcTemplate.update(
                "INSERT INTO pc_master (pc_id, hostname, os_family, department_id, is_excluded_from_power_mgmt, is_active, registration_source) VALUES (?, ?, 'LINUX', ?, TRUE, TRUE, 'MANUAL')",
                pcExcluded, "ENG-SRV-EXCL", deptId);

        UUID agentId = UUID.randomUUID();
        String agentToken = AgentTokenUtil.AGENT_PREFIX + UUID.randomUUID();
        String agentTokenHash = AgentTokenUtil.sha256Hex(agentToken);
        jdbcTemplate.update(
                """
                INSERT INTO pc_agent (agent_id, pc_id, installation_id, api_token_hash, agent_version, enrollment_status, enrolled_at)
                VALUES (?, ?, ?, ?, '0.5.0', 'ACTIVE', now())
                """,
                agentId, pcNormal, UUID.randomUUID(), agentTokenHash);

        // 3. Missing X-Elevation-Token must be rejected with 403 MFA_ELEVATION_REQUIRED
        String idempKey = UUID.randomUUID().toString();
        String body = """
                {
                  "pcIds": ["%s", "%s"],
                  "operation": "SHUTDOWN",
                  "gracePeriodSec": 60,
                  "scheduledFor": null,
                  "reason": "Integration test shutdown",
                  "idempotencyKey": "%s"
                }
                """.formatted(pcNormal, pcExcluded, idempKey);

        mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("MFA_ELEVATION_REQUIRED"));

        // 4. Valid X-Elevation-Token creates batch (202 Accepted) and excludes pcExcluded
        MvcResult batchRes = mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("X-Elevation-Token", elevationToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.acceptedCount").value(1))
                .andExpect(jsonPath("$.excludedTargets[0].reason").value("EXCLUDED_FROM_POWER_MGMT"))
                .andReturn();
        JsonNode batchJson = objectMapper.readTree(batchRes.getResponse().getContentAsString());
        String commandId = batchJson.get("commands").get(0).get("commandId").asText();

        // 5. Idempotent replay with same key & payload returns 200 OK; modified payload returns 409 Conflict
        mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("X-Elevation-Token", elevationToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commands[0].commandId").value(commandId));

        String modifiedBody = body.replace("SHUTDOWN", "RESTART");
        mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("X-Elevation-Token", elevationToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(modifiedBody))
                .andExpect(status().isConflict());

        // 6. Agent polls pending -> PENDING transitions to DELIVERED; agent acks -> ACKNOWLEDGED
        mockMvc.perform(get("/api/v1/agent/commands/pending")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pendingCommands[0].commandId").value(commandId))
                .andExpect(jsonPath("$.pendingCommands[0].signature").isNotEmpty());

        mockMvc.perform(post("/api/v1/agent/commands/" + commandId + "/ack")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACKNOWLEDGED"));

        // 7. Immediate execution gate + lost-response retry (even after expires_at passes)
        UUID gateKey = UUID.randomUUID();
        String gateBody = """
                {"status": "EXECUTING", "executionGateIdempotencyKey": "%s"}
                """.formatted(gateKey);
        mockMvc.perform(post("/api/v1/agent/commands/" + commandId + "/result")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(gateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXECUTING"))
                .andExpect(jsonPath("$.idempotentReplay").value(false));

        // Simulate expires_at passing in DB -> lost-response retry still returns 200 OK idempotently!
        jdbcTemplate.update("UPDATE pc_command SET expires_at = now() - interval '5 minutes' WHERE command_id = ?",
                UUID.fromString(commandId));
        mockMvc.perform(post("/api/v1/agent/commands/" + commandId + "/result")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(gateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXECUTING"))
                .andExpect(jsonPath("$.idempotentReplay").value(true));

        // Cannot cancel once EXECUTING -> 409 Conflict
        mockMvc.perform(post("/api/v1/admin/commands/" + commandId + "/cancel")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isConflict());

        // 8. Report OUTCOME_UNKNOWN -> then reconcile on bootTime via CommandService
        mockMvc.perform(post("/api/v1/agent/commands/" + commandId + "/result")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"OUTCOME_UNKNOWN\", \"message\": \"Crash after OS_INVOCATION_STARTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OUTCOME_UNKNOWN"));

        commandService.reconcileOutcomeUnknownOnBoot(
                pcNormal, Instant.now().plusSeconds(120).truncatedTo(ChronoUnit.MICROS), Instant.now().truncatedTo(ChronoUnit.MICROS));
        String finalStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM pc_command WHERE command_id = ?", String.class, UUID.fromString(commandId));
        assertThat(finalStatus).isEqualTo("SUCCESS");

        // 9. Scheduled command: insufficient countdown lifetime -> 410 COMMAND_EXPIRED_INSUFFICIENT_COUNTDOWN_WINDOW
        Instant scheduledFor = Instant.now().plusSeconds(10).truncatedTo(ChronoUnit.MICROS);
        String schedReq = """
                {
                  "pcIds": ["%s"],
                  "operation": "RESTART",
                  "gracePeriodSec": 120,
                  "scheduledFor": "%s",
                  "reason": "Scheduled test",
                  "idempotencyKey": "%s"
                }
                """.formatted(pcNormal, scheduledFor.toString(), UUID.randomUUID());

        MvcResult schedRes = mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("X-Elevation-Token", elevationToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(schedReq))
                .andExpect(status().isAccepted())
                .andReturn();
        String schedCmdId = objectMapper.readTree(schedRes.getResponse().getContentAsString())
                .get("commands").get(0).get("commandId").asText();

        mockMvc.perform(post("/api/v1/agent/commands/" + schedCmdId + "/ack")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk());

        // Shorten expires_at to 45s from now (less than max(90, 120+60)=180s) -> must reject 410 Gone
        jdbcTemplate.update("UPDATE pc_command SET expires_at = now() + interval '45 seconds' WHERE command_id = ?",
                UUID.fromString(schedCmdId));
        mockMvc.perform(post("/api/v1/agent/commands/" + schedCmdId + "/authorize-execution")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.errorCode").value("COMMAND_EXPIRED_INSUFFICIENT_COUNTDOWN_WINDOW"));

        // 10. Wrong agent identity -> 403 Forbidden
        UUID otherAgentId = UUID.randomUUID();
        String otherToken = AgentTokenUtil.AGENT_PREFIX + UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO pc_agent (agent_id, pc_id, installation_id, api_token_hash, agent_version, enrollment_status, enrolled_at) VALUES (?, NULL, ?, ?, '0.5.0', 'ACTIVE', now())",
                otherAgentId, UUID.randomUUID(), AgentTokenUtil.sha256Hex(otherToken));

        mockMvc.perform(post("/api/v1/agent/commands/" + commandId + "/ack")
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isForbidden());

        // 11. Cancellation-versus-execution race & expired immediate command gate
        String raceReq = """
                {"pcIds":["%s"],"operation":"RESTART","gracePeriodSec":60,"scheduledFor":null,"reason":"Race test","idempotencyKey":"%s"}
                """.formatted(pcNormal, UUID.randomUUID());
        MvcResult raceRes = mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("X-Elevation-Token", elevationToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(raceReq))
                .andExpect(status().isAccepted())
                .andReturn();
        String raceCmdId = objectMapper.readTree(raceRes.getResponse().getContentAsString())
                .get("commands").get(0).get("commandId").asText();
        mockMvc.perform(post("/api/v1/agent/commands/" + raceCmdId + "/ack")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/admin/commands/" + raceCmdId + "/cancel")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        mockMvc.perform(post("/api/v1/agent/commands/" + raceCmdId + "/result")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"EXECUTING\",\"executionGateIdempotencyKey\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isConflict());

        // Expired immediate command at execution gate -> 410 COMMAND_EXPIRED
        String expReq = """
                {"pcIds":["%s"],"operation":"RESTART","gracePeriodSec":60,"scheduledFor":null,"reason":"Expiry test","idempotencyKey":"%s"}
                """.formatted(pcNormal, UUID.randomUUID());
        MvcResult expRes = mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("X-Elevation-Token", elevationToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(expReq))
                .andExpect(status().isAccepted())
                .andReturn();
        String expCmdId = objectMapper.readTree(expRes.getResponse().getContentAsString())
                .get("commands").get(0).get("commandId").asText();
        mockMvc.perform(post("/api/v1/agent/commands/" + expCmdId + "/ack")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk());
        jdbcTemplate.update("UPDATE pc_command SET expires_at = now() - interval '10 seconds' WHERE command_id = ?",
                UUID.fromString(expCmdId));
        mockMvc.perform(post("/api/v1/agent/commands/" + expCmdId + "/result")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"EXECUTING\",\"executionGateIdempotencyKey\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.errorCode").value("COMMAND_EXPIRED"));

        // 12. Valid scheduled authorization + idempotent retry + single-use execution gate
        String validSchedReq = """
                {"pcIds":["%s"],"operation":"RESTART","gracePeriodSec":30,"scheduledFor":"%s","reason":"Valid scheduled","idempotencyKey":"%s"}
                """.formatted(pcNormal, Instant.now().plusSeconds(30).truncatedTo(ChronoUnit.MICROS), UUID.randomUUID());
        MvcResult validSchedRes = mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("X-Elevation-Token", elevationToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validSchedReq))
                .andExpect(status().isAccepted())
                .andReturn();
        String validSchedCmdId = objectMapper.readTree(validSchedRes.getResponse().getContentAsString())
                .get("commands").get(0).get("commandId").asText();
        mockMvc.perform(post("/api/v1/agent/commands/" + validSchedCmdId + "/ack")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk());

        MvcResult auth1 = mockMvc.perform(post("/api/v1/agent/commands/" + validSchedCmdId + "/authorize-execution")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.executionAuthNonce").isNotEmpty())
                .andExpect(jsonPath("$.executionAuthSignature").isNotEmpty())
                .andReturn();
        JsonNode auth1Json = objectMapper.readTree(auth1.getResponse().getContentAsString());
        String authNonce = auth1Json.get("executionAuthNonce").asText();
        String authSig = auth1Json.get("executionAuthSignature").asText();

        // Retry returns exact same nonce & signature
        mockMvc.perform(post("/api/v1/agent/commands/" + validSchedCmdId + "/authorize-execution")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.executionAuthNonce").value(authNonce))
                .andExpect(jsonPath("$.executionAuthSignature").value(authSig));

        // Single-use gate transitions AUTHORIZED -> EXECUTING -> SUCCESS; reuse after SUCCESS fails 409
        mockMvc.perform(post("/api/v1/agent/commands/" + validSchedCmdId + "/result")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"EXECUTING\",\"executionAuthNonce\":\"" + authNonce + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXECUTING"));
        mockMvc.perform(post("/api/v1/agent/commands/" + validSchedCmdId + "/result")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"SUCCESS\",\"message\":\"Accepted\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));
        mockMvc.perform(post("/api/v1/agent/commands/" + validSchedCmdId + "/result")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"EXECUTING\",\"executionAuthNonce\":\"" + authNonce + "\"}"))
                .andExpect(status().isConflict());

        // 13. Maintenance-window policy change before scheduled execution -> cancelled at gate
        String mwSchedReq = """
                {"pcIds":["%s"],"operation":"SHUTDOWN","gracePeriodSec":30,"scheduledFor":"%s","reason":"MW test","idempotencyKey":"%s"}
                """.formatted(pcNormal, Instant.now().plusSeconds(30).truncatedTo(ChronoUnit.MICROS), UUID.randomUUID());
        MvcResult mwSchedRes = mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + accessToken)
                        .header("X-Elevation-Token", elevationToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mwSchedReq))
                .andExpect(status().isAccepted())
                .andReturn();
        String mwCmdId = objectMapper.readTree(mwSchedRes.getResponse().getContentAsString())
                .get("commands").get(0).get("commandId").asText();
        mockMvc.perform(post("/api/v1/agent/commands/" + mwCmdId + "/ack")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk());

        jdbcTemplate.update("UPDATE system_config SET config_value = 'true' WHERE config_key = 'command.require_maintenance_window'");
        mockMvc.perform(post("/api/v1/agent/commands/" + mwCmdId + "/authorize-execution")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isConflict());
        jdbcTemplate.update("UPDATE system_config SET config_value = 'false' WHERE config_key = 'command.require_maintenance_window'");

        // 14. Department isolation & RBAC: DEPARTMENT_ADMIN in deptB cannot execute power commands or view deptId command audit
        UUID deptB = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO pc_department (department_id, code, name) VALUES (?, ?, ?)",
                deptB, "HR-" + deptB.toString().substring(0, 6), "HR");
        UUID deptAdminId = UUID.randomUUID();
        String hrUser = "hradmin_" + deptAdminId.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO app_user (user_id, username, email, password_hash, full_name, department_id, must_change_password, is_active) VALUES (?, ?, ?, ?, 'HR Admin', ?, FALSE, TRUE)",
                deptAdminId, hrUser, hrUser + "@pcwatch.local", passwordEncoder.encode("HrAdmin@123"), deptB);
        jdbcTemplate.update(
                "INSERT INTO app_user_role (user_id, role_id) SELECT ?, role_id FROM app_role WHERE role_name = 'DEPARTMENT_ADMIN'",
                deptAdminId);

        MvcResult hrLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + hrUser + "\",\"password\":\"HrAdmin@123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String hrToken = objectMapper.readTree(hrLogin.getResponse().getContentAsString()).get("accessToken").asText();
        MvcResult hrReauth = mockMvc.perform(post("/api/v1/auth/reauthenticate")
                        .header("Authorization", "Bearer " + hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"HrAdmin@123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String hrElev = objectMapper.readTree(hrReauth.getResponse().getContentAsString()).get("elevationToken").asText();

        // DEPARTMENT_ADMIN lacks EXECUTE_SHUTDOWN -> 403
        mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + hrToken)
                        .header("X-Elevation-Token", hrElev)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"pcIds":["%s"],"operation":"SHUTDOWN","gracePeriodSec":60,"idempotencyKey":"%s"}
                                """.formatted(pcNormal, UUID.randomUUID())))
                .andExpect(status().isForbidden());

        // DEPARTMENT_ADMIN cannot inspect command audit for another department -> 403
        mockMvc.perform(get("/api/v1/admin/commands/" + commandId + "/audit")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isForbidden());

        // 15. Rate limiting: set limit to 1/min for a global IT_ADMIN user
        UUID itAdminId = UUID.randomUUID();
        String itUser = "itadmin_" + itAdminId.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO app_user (user_id, username, email, password_hash, full_name, department_id, must_change_password, is_active) VALUES (?, ?, ?, ?, 'IT Admin', NULL, FALSE, TRUE)",
                itAdminId, itUser, itUser + "@pcwatch.local", passwordEncoder.encode("ItAdmin@123"));
        jdbcTemplate.update(
                "INSERT INTO app_user_role (user_id, role_id) SELECT ?, role_id FROM app_role WHERE role_name = 'IT_ADMIN'",
                itAdminId);
        MvcResult itLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + itUser + "\",\"password\":\"ItAdmin@123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String itToken = objectMapper.readTree(itLogin.getResponse().getContentAsString()).get("accessToken").asText();
        MvcResult itReauth = mockMvc.perform(post("/api/v1/auth/reauthenticate")
                        .header("Authorization", "Bearer " + itToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"ItAdmin@123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String itElev = objectMapper.readTree(itReauth.getResponse().getContentAsString()).get("elevationToken").asText();

        jdbcTemplate.update("UPDATE system_config SET config_value = '1' WHERE config_key = 'command.rate_limit_per_minute'");
        mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + itToken)
                        .header("X-Elevation-Token", itElev)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"pcIds":["%s"],"operation":"SHUTDOWN","gracePeriodSec":60,"idempotencyKey":"%s"}
                                """.formatted(pcNormal, UUID.randomUUID())))
                .andExpect(status().isAccepted());
        mockMvc.perform(post("/api/v1/admin/commands/power")
                        .header("Authorization", "Bearer " + itToken)
                        .header("X-Elevation-Token", itElev)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"pcIds":["%s"],"operation":"SHUTDOWN","gracePeriodSec":60,"idempotencyKey":"%s"}
                                """.formatted(pcNormal, UUID.randomUUID())))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));
        jdbcTemplate.update("UPDATE system_config SET config_value = '10' WHERE config_key = 'command.rate_limit_per_minute'");

        // 16. Verify entire COMMAND_AUDIT hash chain is intact
        AuditService.ChainVerificationResult chainResult = auditService.verifyCommandChain();
        assertThat(chainResult.valid()).isTrue();
        assertThat(chainResult.totalRecords()).isGreaterThanOrEqualTo(7);
    }
}

package com.pcwatch.backend;

import com.pcwatch.backend.agent.AgentDtos;
import com.pcwatch.backend.agent.AgentEnrollmentService;
import com.pcwatch.backend.agent.AgentHeartbeatService;
import com.pcwatch.backend.agent.AgentPrincipal;
import com.pcwatch.backend.agent.AgentRepository;
import com.pcwatch.backend.agent.AgentTokenUtil;
import com.pcwatch.backend.agent.AgentVersionUtil;
import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.command.CommandService;
import com.pcwatch.backend.common.exception.ConflictException;
import com.pcwatch.backend.config.PcWatchProperties;
import com.pcwatch.backend.status.HybridStatusService;
import com.pcwatch.backend.status.SessionHistoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentEnrollmentAndHeartbeatUnitTest {

    private AgentRepository agentRepository;
    private AuditService auditService;
    private Clock fixedClock;
    private AgentEnrollmentService enrollmentService;
    private AgentHeartbeatService heartbeatService;

    @BeforeEach
    void setUp() {
        agentRepository = mock(AgentRepository.class);
        auditService = mock(AuditService.class);
        fixedClock = Clock.fixed(Instant.parse("2026-12-21T07:00:00Z"), ZoneOffset.UTC);
        PcWatchProperties props = new PcWatchProperties();
        HybridStatusService hybridStatusService = mock(HybridStatusService.class);
        SessionHistoryService sessionHistoryService = mock(SessionHistoryService.class);
        CommandService commandService = mock(CommandService.class);
        enrollmentService = new AgentEnrollmentService(
                agentRepository, auditService, new DepartmentAccessGuard(), hybridStatusService, props, fixedClock);
        heartbeatService = new AgentHeartbeatService(
                agentRepository, auditService, hybridStatusService, sessionHistoryService, commandService, fixedClock);
    }

    @Test
    void versionComparisonHandlesSemverAndSuffixes() {
        assertThat(AgentVersionUtil.isAtLeast("0.5.0-phase5", "0.5.0")).isTrue();
        assertThat(AgentVersionUtil.isAtLeast("1.0.0", "0.5.0")).isTrue();
        assertThat(AgentVersionUtil.isAtLeast("0.4.9", "0.5.0")).isFalse();
    }

    @Test
    void tokenGenerationAndSha256AreDeterministic() {
        String enr = AgentTokenUtil.generateEnrollmentToken();
        String agt = AgentTokenUtil.generateAgentToken();
        assertThat(enr).startsWith("pcw_enr_");
        assertThat(agt).startsWith("pcw_agt_");
        assertThat(AgentTokenUtil.sha256Hex(agt)).hasSize(64)
                .isEqualTo(AgentTokenUtil.sha256Hex(agt));
    }

    @Test
    void enrollRejectsInvalidExpiredOrRevokedTokensAndDuplicateInstallations() {
        AgentDtos.AgentEnrollRequest req = new AgentDtos.AgentEnrollRequest(
                UUID.randomUUID(), "0.5.0-phase5", "WINDOWS", "HOST1",
                "10.0.0.10", "AA:BB:CC:DD:EE:FF", "SN1", "Win 11", "26200", "LocalSystem");

        when(agentRepository.findEnrollmentForUpdateByHash(anyString())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> enrollmentService.enroll("pcw_enr_bad", req, "127.0.0.1"))
                .isInstanceOf(BadCredentialsException.class);

        UUID enrId = UUID.randomUUID();
        when(agentRepository.findEnrollmentForUpdateByHash(anyString())).thenReturn(Optional.of(
                new AgentRepository.EnrollmentRow(enrId, null, "test", 1, 0,
                        Instant.now(fixedClock).minus(1, ChronoUnit.MINUTES), false)));
        assertThatThrownBy(() -> enrollmentService.enroll("pcw_enr_expired", req, "127.0.0.1"))
                .isInstanceOf(BadCredentialsException.class);

        when(agentRepository.findEnrollmentForUpdateByHash(anyString())).thenReturn(Optional.of(
                new AgentRepository.EnrollmentRow(enrId, null, "test", 1, 0,
                        Instant.now(fixedClock).plus(1, ChronoUnit.HOURS), false)));
        when(agentRepository.getSystemConfig("agent.min_supported_version", "0.5.0")).thenReturn("0.5.0");
        when(agentRepository.findAgentStatusByInstallationId(req.installationId())).thenReturn(Optional.of("ACTIVE"));
        assertThatThrownBy(() -> enrollmentService.enroll("pcw_enr_dup", req, "127.0.0.1"))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void enrollWithoutTargetPcCreatesPendingLinkState() {
        UUID enrId = UUID.randomUUID();
        UUID instId = UUID.randomUUID();
        AgentDtos.AgentEnrollRequest req = new AgentDtos.AgentEnrollRequest(
                instId, "0.5.0-phase5", "LINUX", "linux-pc",
                "10.0.0.20", "11:22:33:44:55:66", "SN2", "Ubuntu 24.04", "24.04", "pcwatch");

        when(agentRepository.findEnrollmentForUpdateByHash(anyString())).thenReturn(Optional.of(
                new AgentRepository.EnrollmentRow(enrId, null, "lab", 5, 0,
                        Instant.now(fixedClock).plus(1, ChronoUnit.HOURS), false)));
        when(agentRepository.getSystemConfig("agent.min_supported_version", "0.5.0")).thenReturn("0.5.0");
        when(agentRepository.findAgentStatusByInstallationId(instId)).thenReturn(Optional.empty());
        when(agentRepository.listTrustedCommandKeys()).thenReturn(List.of());

        AgentDtos.AgentEnrollResponse resp = enrollmentService.enroll("pcw_enr_valid", req, "10.0.0.20");
        assertThat(resp.enrollmentStatus()).isEqualTo("PENDING_LINK");
        assertThat(resp.pcId()).isNull();
        assertThat(resp.agentToken()).startsWith("pcw_agt_");
    }

    @Test
    void heartbeatIdempotencyReplaysSameHashAndRejectsModifiedPayload() {
        UUID agentId = UUID.randomUUID();
        UUID hbKey = UUID.randomUUID();
        AgentPrincipal principal = new AgentPrincipal(
                agentId, null, UUID.randomUUID(), "PENDING_LINK", "0.5.0-phase5",
                Instant.now(fixedClock).plus(30, ChronoUnit.DAYS));

        when(agentRepository.findAgentConfigById(agentId)).thenReturn(Optional.of(
                new AgentRepository.AgentAuthRow(
                        agentId, null, principal.installationId(), "PENDING_LINK", "0.5.0-phase5",
                        principal.tokenExpiresAt(), 60, 15, true)));
        when(agentRepository.getSystemConfig("agent.min_supported_version", "0.5.0")).thenReturn("0.5.0");
        when(agentRepository.getSystemConfig("agent.max_clock_skew_sec", "300")).thenReturn("300");
        when(agentRepository.listTrustedCommandKeys()).thenReturn(List.of());

        AgentDtos.HeartbeatRequest req = new AgentDtos.HeartbeatRequest(
                hbKey, Instant.now(fixedClock).plus(400, ChronoUnit.SECONDS), "0.5.0-phase5",
                "10.0.0.20", Instant.now(fixedClock).minus(1, ChronoUnit.HOURS), 3600L,
                12.5, 45.0, 30.0, 1, List.of());
        String expectedHash = heartbeatService.computeCanonicalHeartbeatHash(req);

        // 1. Duplicate with matching hash -> idempotent 200 OK, no second insertHeartbeat
        when(agentRepository.tryInsertHeartbeatDedup(eq(agentId), eq(hbKey), eq(expectedHash), any()))
                .thenReturn(false);
        when(agentRepository.findHeartbeatDedupHash(agentId, hbKey)).thenReturn(Optional.of(expectedHash));

        AgentDtos.HeartbeatResponse replay = heartbeatService.processHeartbeat(principal, req, "10.0.0.20");
        assertThat(replay.clockSkewWarning()).isTrue();
        assertThat(replay.clockSkewSec()).isEqualTo(400L);
        verify(agentRepository, never()).insertHeartbeat(
                any(), any(), any(), any(), any(), any(), anyLong(), any(), any(), any(), any(), anyInt(), any());

        // 2. Same key with modified payload -> 409 Conflict
        AgentDtos.HeartbeatRequest modified = new AgentDtos.HeartbeatRequest(
                hbKey, req.agentTimestamp(), "0.5.0-phase5",
                "10.0.0.20", req.bootTime(), 9999L,
                99.0, 45.0, 30.0, 1, List.of());
        when(agentRepository.tryInsertHeartbeatDedup(eq(agentId), eq(hbKey), anyString(), any()))
                .thenReturn(false);

        assertThatThrownBy(() -> heartbeatService.processHeartbeat(principal, modified, "10.0.0.20"))
                .isInstanceOf(ConflictException.class);
    }
}

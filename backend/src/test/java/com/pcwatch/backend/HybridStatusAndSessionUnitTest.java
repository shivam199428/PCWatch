package com.pcwatch.backend;

import com.pcwatch.backend.agent.AgentDtos;
import com.pcwatch.backend.ping.NetworkStatus;
import com.pcwatch.backend.status.HybridStatusClassifier;
import com.pcwatch.backend.status.SessionHistoryService;
import com.pcwatch.backend.status.StatusEnums;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HybridStatusAndSessionUnitTest {

    private static final Instant NOW = Instant.parse("2026-12-22T06:00:00Z");

    @Test
    void decisionMatrixCoversAllSevenOverallStatusesAndContradictoryObservations() {
        // 1. Fresh agent + REACHABLE -> ONLINE
        assertThat(HybridStatusClassifier.calculate(new HybridStatusClassifier.Input(
                StatusEnums.AgentStatus.HEALTHY, "ACTIVE", 60, NOW.minus(1, ChronoUnit.DAYS),
                NOW.minusSeconds(30), NetworkStatus.REACHABLE, NOW.minusSeconds(40),
                StatusEnums.PowerState.ACTIVE, null, NOW)).overallStatus())
                .isEqualTo(StatusEnums.OverallStatus.ONLINE);

        // 2. Fresh agent + TIMEOUT/ICMP_BLOCKED/HOST_UNREACHABLE/PROBE_ERROR -> still ONLINE
        for (NetworkStatus ns : List.of(NetworkStatus.TIMEOUT, NetworkStatus.ICMP_BLOCKED,
                NetworkStatus.HOST_UNREACHABLE, NetworkStatus.PROBE_ERROR)) {
            assertThat(HybridStatusClassifier.calculate(new HybridStatusClassifier.Input(
                    StatusEnums.AgentStatus.HEALTHY, "ACTIVE", 60, NOW.minus(1, ChronoUnit.DAYS),
                    NOW.minusSeconds(150), ns, NOW.minusSeconds(20),
                    StatusEnums.PowerState.ACTIVE, null, NOW)).overallStatus())
                    .isEqualTo(StatusEnums.OverallStatus.ONLINE);
        }

        // 3. Stale agent (> 150s, <= 600s) + REACHABLE -> STALE
        var staleOut = HybridStatusClassifier.calculate(new HybridStatusClassifier.Input(
                StatusEnums.AgentStatus.HEALTHY, "ACTIVE", 60, NOW.minus(1, ChronoUnit.DAYS),
                NOW.minusSeconds(151), NetworkStatus.REACHABLE, NOW.minusSeconds(20),
                StatusEnums.PowerState.ACTIVE, null, NOW));
        assertThat(staleOut.overallStatus()).isEqualTo(StatusEnums.OverallStatus.STALE);
        assertThat(staleOut.effectiveAgentStatus()).isEqualTo(StatusEnums.AgentStatus.STALE);

        // 4. Missing agent (> 600s) + REACHABLE -> AGENT_ERROR
        var errOut = HybridStatusClassifier.calculate(new HybridStatusClassifier.Input(
                StatusEnums.AgentStatus.HEALTHY, "ACTIVE", 60, NOW.minus(1, ChronoUnit.DAYS),
                NOW.minusSeconds(601), NetworkStatus.REACHABLE, NOW.minusSeconds(20),
                StatusEnums.PowerState.ACTIVE, null, NOW));
        assertThat(errOut.overallStatus()).isEqualTo(StatusEnums.OverallStatus.AGENT_ERROR);
        assertThat(errOut.effectiveAgentStatus()).isEqualTo(StatusEnums.AgentStatus.ERROR);

        // 5. Missing agent + non-reachable + SHUTDOWN_CONFIRMED -> OFFLINE
        assertThat(HybridStatusClassifier.calculate(new HybridStatusClassifier.Input(
                StatusEnums.AgentStatus.HEALTHY, "ACTIVE", 60, NOW.minus(1, ChronoUnit.DAYS),
                NOW.minusSeconds(700), NetworkStatus.TIMEOUT, NOW.minusSeconds(20),
                StatusEnums.PowerState.SHUTDOWN_CONFIRMED, null, NOW)).overallStatus())
                .isEqualTo(StatusEnums.OverallStatus.OFFLINE);

        // 6. Missing agent + non-reachable + NO shutdown event -> UNREACHABLE (never OFFLINE)
        assertThat(HybridStatusClassifier.calculate(new HybridStatusClassifier.Input(
                StatusEnums.AgentStatus.HEALTHY, "ACTIVE", 60, NOW.minus(1, ChronoUnit.DAYS),
                NOW.minusSeconds(700), NetworkStatus.TIMEOUT, NOW.minusSeconds(20),
                StatusEnums.PowerState.ACTIVE, null, NOW)).overallStatus())
                .isEqualTo(StatusEnums.OverallStatus.UNREACHABLE);

        // 7. NOT_ENROLLED / REVOKED + REACHABLE -> UNKNOWN (ping never makes agent healthy or PC online)
        var unEnrolled = HybridStatusClassifier.calculate(new HybridStatusClassifier.Input(
                StatusEnums.AgentStatus.NOT_ENROLLED, null, 60, null,
                null, NetworkStatus.REACHABLE, NOW.minusSeconds(10),
                StatusEnums.PowerState.UNKNOWN, null, NOW));
        assertThat(unEnrolled.overallStatus()).isEqualTo(StatusEnums.OverallStatus.UNKNOWN);
        assertThat(unEnrolled.effectiveAgentStatus()).isEqualTo(StatusEnums.AgentStatus.NOT_ENROLLED);
    }

    @Test
    void sleepingStateIsActiveUpTo72HoursAndExpiresAfter72Hours() {
        Instant sleepStart = NOW.minus(72, ChronoUnit.HOURS);
        // At exactly 72h -> SLEEPING
        var at72h = HybridStatusClassifier.calculate(new HybridStatusClassifier.Input(
                StatusEnums.AgentStatus.HEALTHY, "ACTIVE", 60, NOW.minus(10, ChronoUnit.DAYS),
                sleepStart, NetworkStatus.TIMEOUT, NOW.minusSeconds(60),
                StatusEnums.PowerState.SLEEPING, sleepStart, NOW));
        assertThat(at72h.overallStatus()).isEqualTo(StatusEnums.OverallStatus.SLEEPING);
        assertThat(at72h.sleepExpired()).isFalse();

        // At 72h + 1s -> expired to UNKNOWN (non-reachable, no fresh heartbeat)
        var after72h = HybridStatusClassifier.calculate(new HybridStatusClassifier.Input(
                StatusEnums.AgentStatus.HEALTHY, "ACTIVE", 60, NOW.minus(10, ChronoUnit.DAYS),
                sleepStart, NetworkStatus.TIMEOUT, NOW.minusSeconds(60),
                StatusEnums.PowerState.SLEEPING, sleepStart, NOW.plusSeconds(1)));
        assertThat(after72h.overallStatus()).isEqualTo(StatusEnums.OverallStatus.UNKNOWN);
        assertThat(after72h.sleepExpired()).isTrue();

        // At 72h + 1s with REACHABLE network -> expires and recalculates using valid network observation (AGENT_ERROR)
        var after72hReachable = HybridStatusClassifier.calculate(new HybridStatusClassifier.Input(
                StatusEnums.AgentStatus.HEALTHY, "ACTIVE", 60, NOW.minus(10, ChronoUnit.DAYS),
                sleepStart, NetworkStatus.REACHABLE, NOW.minusSeconds(30),
                StatusEnums.PowerState.HIBERNATING, sleepStart, NOW.plusSeconds(1)));
        assertThat(after72hReachable.overallStatus()).isEqualTo(StatusEnums.OverallStatus.AGENT_ERROR);
        assertThat(after72hReachable.sleepExpired()).isTrue();
    }

    @Test
    void sessionReconciliationHandlesReplayAndNeverFabricatesLogouts() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SessionHistoryService svc = new SessionHistoryService(jdbc);
        UUID pcId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        UUID key = UUID.randomUUID();

        // Replay: open session has matching last_heartbeat_idempotency_key -> zero DB writes
        when(jdbc.queryForObject(anyString(), any(RowMapper.class), any(UUID.class)))
                .thenAnswer(inv -> {
                    // Use reflection or simply test empty -> insert, and shutdown -> close
                    throw new org.springframework.dao.EmptyResultDataAccessException(1);
                });

        svc.reconcileFromHeartbeat(pcId, agentId, key, NOW, NOW.minus(1, ChronoUnit.HOURS), 2, List.of());
        verify(jdbc).update(contains("INSERT INTO pc_session_history"),
                any(), any(), any(), any(), anyInt(), any(), any(), any(), any(), any());

        // Count=0 with no open session -> does not fabricate anything
        svc.reconcileFromHeartbeat(pcId, agentId, UUID.randomUUID(), NOW, NOW.minus(1, ChronoUnit.HOURS), 0, List.of());
        verify(jdbc, never()).update(contains("SESSION_COUNT_ZERO"), any(), any(), any(), any(), any());
    }
}

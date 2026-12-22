package com.pcwatch.backend.status;

import com.pcwatch.backend.ping.NetworkStatus;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Pure, deterministic Hybrid Status Decision Matrix implementing 02-SYSTEM-ARCHITECTURE.md Section 3.2.
 * Never overwrites independent agent/network/power observations and never fabricates SHUTDOWN.
 */
public final class HybridStatusClassifier {

    public static final long SLEEP_EXPIRY_HOURS = 72L;
    public static final double AGENT_FRESH_MULTIPLIER = 2.5;
    public static final long AGENT_ERROR_THRESHOLD_SEC = 600L;
    public static final long NETWORK_FRESH_THRESHOLD_SEC = 600L;

    public record Input(
            StatusEnums.AgentStatus storedAgentStatus,
            String enrollmentStatus,
            int heartbeatIntervalSec,
            Instant enrolledAt,
            Instant lastHeartbeatAt,
            NetworkStatus networkStatus,
            Instant lastPingAttemptAt,
            StatusEnums.PowerState powerState,
            Instant sleepStartedAt,
            Instant now
    ) {
    }

    public record Output(
            StatusEnums.OverallStatus overallStatus,
            StatusEnums.AgentStatus effectiveAgentStatus,
            boolean sleepExpired
    ) {
    }

    private enum Freshness {
        FRESH,
        STALE,
        MISSING
    }

    private HybridStatusClassifier() {
    }

    public static Output calculate(Input in) {
        Instant now = in.now();
        if (in.storedAgentStatus() == StatusEnums.AgentStatus.NOT_ENROLLED
                || in.storedAgentStatus() == StatusEnums.AgentStatus.REVOKED
                || "REVOKED".equals(in.enrollmentStatus())) {
            StatusEnums.AgentStatus agentStatus = (in.storedAgentStatus() == StatusEnums.AgentStatus.REVOKED
                    || "REVOKED".equals(in.enrollmentStatus()))
                    ? StatusEnums.AgentStatus.REVOKED
                    : StatusEnums.AgentStatus.NOT_ENROLLED;
            return new Output(StatusEnums.OverallStatus.UNKNOWN, agentStatus, false);
        }

        int intervalSec = Math.max(10, in.heartbeatIntervalSec());
        long freshLimitSec = Math.round(intervalSec * AGENT_FRESH_MULTIPLIER);

        Freshness agentFreshness;
        StatusEnums.AgentStatus effectiveAgentStatus;
        if (in.lastHeartbeatAt() != null) {
            long ageSec = Math.max(0L, Duration.between(in.lastHeartbeatAt(), now).getSeconds());
            if (ageSec <= freshLimitSec) {
                agentFreshness = Freshness.FRESH;
                effectiveAgentStatus = StatusEnums.AgentStatus.HEALTHY;
            } else if (ageSec <= AGENT_ERROR_THRESHOLD_SEC) {
                agentFreshness = Freshness.STALE;
                effectiveAgentStatus = StatusEnums.AgentStatus.STALE;
            } else {
                agentFreshness = Freshness.MISSING;
                effectiveAgentStatus = StatusEnums.AgentStatus.ERROR;
            }
        } else {
            long enrolledAgeSec = in.enrolledAt() == null
                    ? AGENT_ERROR_THRESHOLD_SEC + 1
                    : Math.max(0L, Duration.between(in.enrolledAt(), now).getSeconds());
            if (enrolledAgeSec <= AGENT_ERROR_THRESHOLD_SEC) {
                agentFreshness = Freshness.STALE;
                effectiveAgentStatus = StatusEnums.AgentStatus.STALE;
            } else {
                agentFreshness = Freshness.MISSING;
                effectiveAgentStatus = StatusEnums.AgentStatus.ERROR;
            }
        }

        boolean networkReachable = in.networkStatus() == NetworkStatus.REACHABLE
                && in.lastPingAttemptAt() != null
                && Duration.between(in.lastPingAttemptAt(), now).getSeconds() <= NETWORK_FRESH_THRESHOLD_SEC;

        boolean sleepStatePresent = (in.powerState() == StatusEnums.PowerState.SLEEPING
                || in.powerState() == StatusEnums.PowerState.HIBERNATING)
                && in.sleepStartedAt() != null;

        boolean sleepStillActive = sleepStatePresent
                && !now.isAfter(in.sleepStartedAt().plus(SLEEP_EXPIRY_HOURS, ChronoUnit.HOURS))
                && (in.lastHeartbeatAt() == null || !in.lastHeartbeatAt().isAfter(in.sleepStartedAt()));

        if (sleepStillActive) {
            return new Output(StatusEnums.OverallStatus.SLEEPING, effectiveAgentStatus, false);
        }

        boolean sleepExpired = sleepStatePresent
                && now.isAfter(in.sleepStartedAt().plus(SLEEP_EXPIRY_HOURS, ChronoUnit.HOURS))
                && (in.lastHeartbeatAt() == null || !in.lastHeartbeatAt().isAfter(in.sleepStartedAt()));

        if (sleepExpired) {
            if (agentFreshness == Freshness.FRESH) {
                return new Output(StatusEnums.OverallStatus.ONLINE, effectiveAgentStatus, true);
            }
            if (networkReachable) {
                StatusEnums.OverallStatus netOnline = agentFreshness == Freshness.STALE
                        ? StatusEnums.OverallStatus.STALE
                        : StatusEnums.OverallStatus.AGENT_ERROR;
                return new Output(netOnline, effectiveAgentStatus, true);
            }
            return new Output(StatusEnums.OverallStatus.UNKNOWN, effectiveAgentStatus, true);
        }

        if (agentFreshness == Freshness.FRESH) {
            return new Output(StatusEnums.OverallStatus.ONLINE, effectiveAgentStatus, false);
        }

        if (networkReachable && in.powerState() != StatusEnums.PowerState.SHUTDOWN_CONFIRMED) {
            StatusEnums.OverallStatus status = agentFreshness == Freshness.STALE
                    ? StatusEnums.OverallStatus.STALE
                    : StatusEnums.OverallStatus.AGENT_ERROR;
            return new Output(status, effectiveAgentStatus, false);
        }

        if (in.powerState() == StatusEnums.PowerState.SHUTDOWN_CONFIRMED) {
            return new Output(StatusEnums.OverallStatus.OFFLINE, effectiveAgentStatus, false);
        }

        if (in.lastHeartbeatAt() != null || in.lastPingAttemptAt() != null) {
            return new Output(StatusEnums.OverallStatus.UNREACHABLE, effectiveAgentStatus, false);
        }

        return new Output(StatusEnums.OverallStatus.UNKNOWN, effectiveAgentStatus, false);
    }
}

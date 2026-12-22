package com.pcwatch.backend.ping;

import java.time.Instant;
import java.util.UUID;

public final class PingDtos {

    private PingDtos() {
    }

    public record PingTarget(
            UUID pcId,
            UUID departmentId,
            String ipAddress
    ) {
    }

    public record PingObservation(
            UUID pcId,
            String targetIp,
            Instant probedAt,
            NetworkStatus networkStatus,
            Integer rttMs,
            int attemptsMade,
            String diagnosticError
    ) {
    }

    public record PingHistoryEntry(
            long pingId,
            UUID pcId,
            Instant probedAt,
            String targetIp,
            NetworkStatus networkStatus,
            Integer rttMs,
            int attemptsMade,
            String diagnosticError
    ) {
    }

    public record PingCycleSummary(
            int totalTargets,
            int reachableCount,
            int timeoutOrNoReplyCount,
            int unreachableCount,
            int blockedCount,
            int probeErrorCount,
            long elapsedMs
    ) {
    }
}

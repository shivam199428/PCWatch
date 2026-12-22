package com.pcwatch.backend.ping;

public record IcmpProbeResult(
        NetworkStatus status,
        Integer rttMs,
        int attemptsMade,
        String diagnosticError
) {
    public static IcmpProbeResult reachable(int rttMs, int attemptsMade) {
        return new IcmpProbeResult(NetworkStatus.REACHABLE, Math.max(0, rttMs), attemptsMade, null);
    }

    public static IcmpProbeResult of(NetworkStatus status, int attemptsMade, String diagnosticError) {
        String truncated = diagnosticError == null ? null
                : (diagnosticError.length() > 250 ? diagnosticError.substring(0, 250) : diagnosticError);
        return new IcmpProbeResult(status, null, attemptsMade, truncated);
    }
}

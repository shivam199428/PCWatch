package com.pcwatch.backend.ping;

public enum NetworkStatus {
    REACHABLE,
    NO_REPLY,
    TIMEOUT,
    HOST_UNREACHABLE,
    PROBE_ERROR,
    ICMP_BLOCKED,
    UNKNOWN
}

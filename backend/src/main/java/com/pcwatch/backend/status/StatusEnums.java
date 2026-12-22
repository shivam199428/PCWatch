package com.pcwatch.backend.status;

public final class StatusEnums {

    private StatusEnums() {
    }

    public enum OverallStatus {
        ONLINE,
        OFFLINE,
        UNREACHABLE,
        STALE,
        AGENT_ERROR,
        SLEEPING,
        UNKNOWN
    }

    public enum AgentStatus {
        HEALTHY,
        STALE,
        ERROR,
        NOT_ENROLLED,
        REVOKED
    }

    public enum PowerState {
        ACTIVE,
        SLEEPING,
        HIBERNATING,
        SHUTDOWN_CONFIRMED,
        UNKNOWN
    }

    public enum SessionState {
        ACTIVE,
        DISCONNECTED,
        LOCKED,
        UNKNOWN
    }
}

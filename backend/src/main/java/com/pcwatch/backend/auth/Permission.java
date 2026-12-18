package com.pcwatch.backend.auth;

public enum Permission {
    VIEW_PCS,
    REGISTER_PCS,
    MANAGE_AGENTS,
    EXECUTE_SHUTDOWN,
    EXECUTE_RESTART,
    MANAGE_SCHEDULES,
    MANAGE_USERS,
    VIEW_REPORTS,
    VIEW_AUDIT_LOGS;

    public String asAuthority() {
        return "PERM_" + name();
    }
}

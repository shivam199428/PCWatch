package com.pcwatch.backend.auth;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public final class RolePermissionMatrix {

    private static final Map<RoleName, Set<Permission>> MATRIX = Map.of(
            RoleName.SUPER_ADMIN, EnumSet.allOf(Permission.class),
            RoleName.IT_ADMIN, EnumSet.of(
                    Permission.VIEW_PCS,
                    Permission.REGISTER_PCS,
                    Permission.MANAGE_AGENTS,
                    Permission.EXECUTE_SHUTDOWN,
                    Permission.EXECUTE_RESTART,
                    Permission.MANAGE_SCHEDULES,
                    Permission.VIEW_REPORTS
            ),
            RoleName.MONITORING_OPERATOR, EnumSet.of(
                    Permission.VIEW_PCS,
                    Permission.VIEW_REPORTS
            ),
            RoleName.DEPARTMENT_ADMIN, EnumSet.of(
                    Permission.VIEW_PCS,
                    Permission.REGISTER_PCS,
                    Permission.VIEW_REPORTS
            ),
            RoleName.AUDITOR, EnumSet.of(
                    Permission.VIEW_PCS,
                    Permission.VIEW_REPORTS,
                    Permission.VIEW_AUDIT_LOGS
            )
    );

    private RolePermissionMatrix() {
    }

    public static Set<Permission> permissionsFor(Set<RoleName> roles) {
        EnumSet<Permission> result = EnumSet.noneOf(Permission.class);
        for (RoleName role : roles) {
            Set<Permission> perms = MATRIX.get(role);
            if (perms != null) {
                result.addAll(perms);
            }
        }
        return Set.copyOf(result);
    }
}

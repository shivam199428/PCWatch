package com.pcwatch.backend.auth;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;

@Component
public class DepartmentAccessGuard {

    public void assertCanAccessDepartment(PcWatchPrincipal principal, UUID targetDepartmentId) {
        if (principal == null) {
            throw new AccessDeniedException("Authentication required");
        }
        if (!principal.isDepartmentScopedOnly()) {
            return;
        }
        if (principal.departmentId() == null || !Objects.equals(principal.departmentId(), targetDepartmentId)) {
            throw new AccessDeniedException("Cross-department access is forbidden");
        }
    }
}

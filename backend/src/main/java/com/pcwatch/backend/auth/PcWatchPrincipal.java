package com.pcwatch.backend.auth;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public record PcWatchPrincipal(
        UUID userId,
        String username,
        UUID departmentId,
        Set<RoleName> roles,
        Set<Permission> permissions,
        boolean mustChangePassword) {

    public boolean isDepartmentScopedOnly() {
        return roles.contains(RoleName.DEPARTMENT_ADMIN)
                && !roles.contains(RoleName.SUPER_ADMIN)
                && !roles.contains(RoleName.IT_ADMIN)
                && !roles.contains(RoleName.MONITORING_OPERATOR)
                && !roles.contains(RoleName.AUDITOR);
    }

    public Collection<GrantedAuthority> authorities() {
        Set<GrantedAuthority> auths = new HashSet<>();
        for (RoleName role : roles) {
            auths.add(new SimpleGrantedAuthority("ROLE_" + role.name()));
        }
        for (Permission perm : permissions) {
            auths.add(new SimpleGrantedAuthority(perm.asAuthority()));
        }
        return auths;
    }
}

package com.pcwatch.backend.agent;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public record AgentPrincipal(
        UUID agentId,
        UUID pcId,
        UUID installationId,
        String enrollmentStatus,
        String agentVersion,
        Instant tokenExpiresAt
) {
    public Collection<? extends GrantedAuthority> authorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_AGENT"));
    }
}

package com.pcwatch.backend.agent;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;

@Component
public class AgentAuthenticationFilter extends OncePerRequestFilter {

    private static final Set<String> ALLOWED_STATUSES = Set.of("ACTIVE", "PENDING_LINK", "PENDING_ROTATION");

    private final AgentRepository agentRepository;
    private final Clock clock;

    public AgentAuthenticationFilter(AgentRepository agentRepository, Clock clock) {
        this.agentRepository = agentRepository;
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.startsWith("/api/v1/agent/") || path.equals("/api/v1/agent/enroll");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith("Bearer ")) {
            String rawToken = header.substring(7).trim();
            if (rawToken.startsWith(AgentTokenUtil.AGENT_PREFIX)) {
                String tokenHash = AgentTokenUtil.sha256Hex(rawToken);
                agentRepository.findAgentByTokenHash(tokenHash).ifPresent(agent -> {
                    Instant now = Instant.now(clock);
                    boolean statusOk = ALLOWED_STATUSES.contains(agent.enrollmentStatus());
                    boolean notExpired = agent.tokenExpiresAt() == null || agent.tokenExpiresAt().isAfter(now);
                    if (statusOk && notExpired) {
                        AgentPrincipal principal = new AgentPrincipal(
                                agent.agentId(),
                                agent.pcId(),
                                agent.installationId(),
                                agent.enrollmentStatus(),
                                agent.agentVersion(),
                                agent.tokenExpiresAt()
                        );
                        var auth = new UsernamePasswordAuthenticationToken(principal, null, principal.authorities());
                        SecurityContextHolder.getContext().setAuthentication(auth);
                    } else {
                        SecurityContextHolder.clearContext();
                    }
                });
            }
        }
        filterChain.doFilter(request, response);
    }
}

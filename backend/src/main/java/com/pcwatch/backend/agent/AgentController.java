package com.pcwatch.backend.agent;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/agent")
@Tag(name = "Agent", description = "Endpoint agent enrollment, status, token rotation, and heartbeat APIs")
public class AgentController {

    private final AgentEnrollmentService enrollmentService;
    private final AgentHeartbeatService heartbeatService;

    public AgentController(AgentEnrollmentService enrollmentService, AgentHeartbeatService heartbeatService) {
        this.enrollmentService = enrollmentService;
        this.heartbeatService = heartbeatService;
    }

    @PostMapping("/enroll")
    @Operation(summary = "Enroll a Windows or Linux agent using an enrollment bearer token")
    public ResponseEntity<AgentDtos.AgentEnrollResponse> enroll(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @Valid @RequestBody AgentDtos.AgentEnrollRequest request,
            HttpServletRequest httpRequest) {
        String token = extractBearerToken(authorization);
        AgentDtos.AgentEnrollResponse response = enrollmentService.enroll(
                token, request, httpRequest.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/enroll/status")
    @PreAuthorize("hasRole('AGENT')")
    @Operation(summary = "Retrieve current enrollment status and runtime configuration for authenticated agent")
    public ResponseEntity<AgentDtos.AgentEnrollmentStatusResponse> getEnrollmentStatus(
            @AuthenticationPrincipal AgentPrincipal principal) {
        return ResponseEntity.ok(enrollmentService.getEnrollmentStatus(principal));
    }

    @PostMapping("/heartbeat")
    @PreAuthorize("hasRole('AGENT')")
    @Operation(summary = "Submit an idempotent 60-second agent heartbeat")
    public ResponseEntity<AgentDtos.HeartbeatResponse> heartbeat(
            @AuthenticationPrincipal AgentPrincipal principal,
            @Valid @RequestBody AgentDtos.HeartbeatRequest request,
            HttpServletRequest httpRequest) {
        return ResponseEntity.ok(heartbeatService.processHeartbeat(principal, request, httpRequest.getRemoteAddr()));
    }

    @PostMapping("/rotate-token")
    @PreAuthorize("hasRole('AGENT')")
    @Operation(summary = "Rotate the authenticated agent's bearer token")
    public ResponseEntity<AgentDtos.RotateTokenResponse> rotateToken(
            @AuthenticationPrincipal AgentPrincipal principal,
            HttpServletRequest httpRequest) {
        return ResponseEntity.ok(enrollmentService.rotateAgentTokenBySelf(principal, httpRequest.getRemoteAddr()));
    }

    private static String extractBearerToken(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            return null;
        }
        return header.substring(7).trim();
    }
}

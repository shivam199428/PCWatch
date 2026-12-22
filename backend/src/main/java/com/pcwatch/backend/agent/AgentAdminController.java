package com.pcwatch.backend.agent;

import com.pcwatch.backend.auth.PcWatchPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
@Tag(name = "Agent Administration", description = "Enrollment token management, pending-link resolution, and agent lifecycle APIs")
public class AgentAdminController {

    private final AgentEnrollmentService enrollmentService;

    public AgentAdminController(AgentEnrollmentService enrollmentService) {
        this.enrollmentService = enrollmentService;
    }

    @PostMapping("/enrollments")
    @PreAuthorize("hasAuthority('PERM_MANAGE_AGENTS')")
    @Operation(summary = "Generate a short-lived agent enrollment token")
    public ResponseEntity<AgentDtos.CreateEnrollmentResponse> createEnrollment(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @Valid @RequestBody AgentDtos.CreateEnrollmentRequest request,
            HttpServletRequest httpRequest) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(enrollmentService.createEnrollment(principal, request, httpRequest.getRemoteAddr()));
    }

    @GetMapping("/agents")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "List enrolled agents with optional status, OS family, and department filters")
    public ResponseEntity<List<AgentDtos.AgentSummaryDto>> listAgents(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String osFamily,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return ResponseEntity.ok(enrollmentService.listAgents(principal, status, osFamily, departmentId, limit, offset));
    }

    @GetMapping("/agents/pending-links")
    @PreAuthorize("hasAuthority('PERM_MANAGE_AGENTS')")
    @Operation(summary = "List agents awaiting explicit admin linking to a PC inventory record")
    public ResponseEntity<List<AgentDtos.AgentSummaryDto>> listPendingLinks() {
        return ResponseEntity.ok(enrollmentService.listPendingLinks());
    }

    @GetMapping("/agents/{agentId}")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "Get details for a specific enrolled agent")
    public ResponseEntity<AgentDtos.AgentSummaryDto> getAgent(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID agentId) {
        return ResponseEntity.ok(enrollmentService.getAgent(principal, agentId));
    }

    @GetMapping("/agents/{agentId}/heartbeats")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "List recent heartbeat history for an agent")
    public ResponseEntity<List<AgentDtos.HeartbeatHistoryDto>> getAgentHeartbeats(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID agentId,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(enrollmentService.getAgentHeartbeats(principal, agentId, limit));
    }

    @PostMapping("/agents/{agentId}/link")
    @PreAuthorize("hasAuthority('PERM_MANAGE_AGENTS')")
    @Operation(summary = "Explicitly link a PENDING_LINK agent to a PC record and backfill pending heartbeats")
    public ResponseEntity<AgentDtos.AgentSummaryDto> linkAgent(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID agentId,
            @Valid @RequestBody AgentDtos.LinkAgentRequest request,
            HttpServletRequest httpRequest) {
        return ResponseEntity.ok(enrollmentService.linkAgent(principal, agentId, request, httpRequest.getRemoteAddr()));
    }

    @PostMapping("/agents/{agentId}/rotate-token")
    @PreAuthorize("hasAuthority('PERM_MANAGE_AGENTS')")
    @Operation(summary = "Rotate an agent's bearer token")
    public ResponseEntity<AgentDtos.RotateTokenResponse> rotateToken(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID agentId,
            HttpServletRequest httpRequest) {
        return ResponseEntity.ok(enrollmentService.rotateAgentTokenByAdmin(principal, agentId, httpRequest.getRemoteAddr()));
    }

    @PostMapping("/agents/{agentId}/revoke")
    @PreAuthorize("hasAuthority('PERM_MANAGE_AGENTS')")
    @Operation(summary = "Revoke an agent's credentials and stop accepting its heartbeats")
    public ResponseEntity<AgentDtos.AgentSummaryDto> revokeAgent(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID agentId,
            @Valid @RequestBody(required = false) AgentDtos.RevokeAgentRequest request,
            HttpServletRequest httpRequest) {
        String reason = request == null ? null : request.reason();
        return ResponseEntity.ok(enrollmentService.revokeAgent(principal, agentId, reason, httpRequest.getRemoteAddr()));
    }
}

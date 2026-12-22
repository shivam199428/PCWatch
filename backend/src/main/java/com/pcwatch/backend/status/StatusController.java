package com.pcwatch.backend.status;

import com.pcwatch.backend.auth.PcWatchPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/pcs")
@Tag(name = "Hybrid Status & Sessions", description = "Read-only hybrid endpoint status and session history APIs")
public class StatusController {

    private final HybridStatusService hybridStatusService;

    public StatusController(HybridStatusService hybridStatusService) {
        this.hybridStatusService = hybridStatusService;
    }

    @GetMapping("/{pcId}/status")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "Get current hybrid overall status and independent agent/network/power observations for a PC")
    public ResponseEntity<StatusRepository.PcStatusRow> getPcStatus(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID pcId) {
        return ResponseEntity.ok(hybridStatusService.getPcStatus(principal, pcId));
    }

    @GetMapping("/{pcId}/sessions")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "Get observed session history for a PC")
    public ResponseEntity<List<StatusRepository.SessionHistoryRow>> getPcSessions(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID pcId,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(hybridStatusService.getSessionHistory(principal, pcId, limit));
    }

    @GetMapping("/statuses")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "List hybrid PC statuses (department-scoped for DEPARTMENT_ADMIN)")
    public ResponseEntity<List<StatusRepository.PcStatusRow>> listPcStatuses(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) StatusEnums.OverallStatus overallStatus,
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return ResponseEntity.ok(hybridStatusService.listStatuses(principal, departmentId, overallStatus, limit, offset));
    }

    @GetMapping("/statuses/summary")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "Get aggregated fleet status summary counts for dashboard KPIs and charts")
    public ResponseEntity<StatusRepository.FleetStatusSummary> getFleetStatusSummary(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(required = false) UUID departmentId) {
        return ResponseEntity.ok(hybridStatusService.getFleetStatusSummary(principal, departmentId));
    }
}

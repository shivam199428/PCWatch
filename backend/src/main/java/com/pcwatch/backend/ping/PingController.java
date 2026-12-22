package com.pcwatch.backend.ping;

import com.pcwatch.backend.auth.PcWatchPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/pcs")
@Tag(name = "ICMP Ping Monitoring", description = "Read-only ping history and registered-PC on-demand ICMP probe APIs")
public class PingController {

    private final PingMonitoringService pingMonitoringService;

    public PingController(PingMonitoringService pingMonitoringService) {
        this.pingMonitoringService = pingMonitoringService;
    }

    @GetMapping("/{pcId}/ping-history")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "Get recent ICMP ping history for a registered PC")
    public ResponseEntity<List<PingDtos.PingHistoryEntry>> getPingHistory(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID pcId,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(pingMonitoringService.getHistoryForPc(principal, pcId, limit));
    }

    @PostMapping("/{pcId}/ping-now")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "Trigger an immediate bounded ICMP probe against a registered PC's stored IP address")
    public ResponseEntity<PingDtos.PingObservation> pingNow(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID pcId) {
        return ResponseEntity.ok(pingMonitoringService.probeSinglePc(principal, pcId));
    }
}

package com.pcwatch.backend.audit;

import com.pcwatch.backend.auth.PcWatchPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/audit")
@PreAuthorize("hasAuthority('PERM_VIEW_AUDIT_LOGS')")
@Tag(name = "Audit Viewer & Integrity", description = "Server-side filtered/paginated APP_AUDIT & COMMAND_AUDIT viewer and chain integrity verification")
public class AuditQueryController {

    private final AuditQueryService auditQueryService;
    private final AuditIntegrityService auditIntegrityService;

    public AuditQueryController(AuditQueryService auditQueryService,
                                AuditIntegrityService auditIntegrityService) {
        this.auditQueryService = auditQueryService;
        this.auditIntegrityService = auditIntegrityService;
    }

    @GetMapping("/events")
    @Operation(summary = "Query APP_AUDIT or COMMAND_AUDIT events with server-side filtering and pagination")
    public AuditQueryService.AuditPageResponse listEvents(
            @RequestParam(defaultValue = "APP_AUDIT") AuditQueryService.AuditStream stream,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String resourceType,
            @RequestParam(required = false) String resourceId,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) String outcome,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return auditQueryService.queryEvents(
                stream, from, to, actor, action, resourceType, resourceId,
                departmentId, outcome, search, page, size);
    }

    @GetMapping("/events/{stream}/{auditId}")
    @Operation(summary = "Get sanitized detail for a single audit event")
    public AuditQueryService.AuditEventDto getEventDetail(
            @PathVariable AuditQueryService.AuditStream stream,
            @PathVariable long auditId) {
        return auditQueryService.getEventDetail(stream, auditId);
    }

    @PostMapping("/verify")
    @Operation(summary = "Explicitly verify APP_AUDIT and/or COMMAND_AUDIT hash-chain integrity")
    public List<AuditIntegrityService.StreamIntegrityReport> verifyIntegrity(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(defaultValue = "ALL") String stream,
            HttpServletRequest httpRequest) {
        return auditIntegrityService.verifyStreams(principal, stream, resolveClientIp(httpRequest));
    }

    private static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}

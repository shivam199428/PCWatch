package com.pcwatch.backend.audit;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/audit-logs")
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('PERM_VIEW_AUDIT_LOGS')")
    public List<AuditService.AuditLogEntry> listAuditLogs(@RequestParam(defaultValue = "50") int limit) {
        return auditService.listRecent(limit);
    }

    @GetMapping("/verify")
    @PreAuthorize("hasAuthority('PERM_VIEW_AUDIT_LOGS')")
    public AuditService.ChainVerificationResult verifyChain() {
        return auditService.verifyChain();
    }
}

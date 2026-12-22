package com.pcwatch.backend.command;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
@Tag(name = "Remote Power Management", description = "Admin APIs for remote shutdown/restart, cancellation, signing keys, and maintenance windows")
public class AdminCommandController {

    private final CommandService commandService;
    private final CommandRepository commandRepository;
    private final CommandSigningService signingService;
    private final AuditService auditService;
    private final DepartmentAccessGuard departmentAccessGuard;
    private final Clock clock;

    public AdminCommandController(CommandService commandService,
                                  CommandRepository commandRepository,
                                  CommandSigningService signingService,
                                  AuditService auditService,
                                  DepartmentAccessGuard departmentAccessGuard,
                                  Clock clock) {
        this.commandService = commandService;
        this.commandRepository = commandRepository;
        this.signingService = signingService;
        this.auditService = auditService;
        this.departmentAccessGuard = departmentAccessGuard;
        this.clock = clock;
    }

    @PostMapping("/commands/power")
    @PreAuthorize("hasAnyAuthority('PERM_EXECUTE_SHUTDOWN', 'PERM_EXECUTE_RESTART')")
    @Operation(summary = "Issue a single or bulk remote SHUTDOWN/RESTART command batch (requires X-Elevation-Token)")
    public ResponseEntity<CommandDtos.PowerCommandBatchResponse> issuePowerCommand(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestHeader(value = "X-Elevation-Token", required = false) String elevationToken,
            @Valid @RequestBody CommandDtos.PowerCommandRequest request,
            HttpServletRequest httpRequest) {
        CommandService.BatchCreationResult result = commandService.createPowerCommandBatch(
                principal, elevationToken, request, resolveClientIp(httpRequest));
        HttpStatus status = result.created() ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(result.response());
    }

    @PostMapping("/commands/{commandId}/cancel")
    @PreAuthorize("hasAnyAuthority('PERM_EXECUTE_SHUTDOWN', 'PERM_EXECUTE_RESTART')")
    @Operation(summary = "Cancel a pending, delivered, acknowledged, or authorized remote power command")
    public CommandDtos.CancelCommandResponse cancelCommand(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID commandId,
            @RequestBody(required = false) CommandDtos.CancelCommandRequest request,
            HttpServletRequest httpRequest) {
        String reason = request != null ? request.reason() : null;
        return commandService.cancelCommand(principal, commandId, reason, resolveClientIp(httpRequest));
    }

    @PostMapping("/command-batches/{batchId}/cancel")
    @PreAuthorize("hasAnyAuthority('PERM_EXECUTE_SHUTDOWN', 'PERM_EXECUTE_RESTART')")
    @Operation(summary = "Cancel all cancellable commands in a batch")
    public CommandDtos.CancelBatchResponse cancelBatch(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID batchId,
            @RequestBody(required = false) CommandDtos.CancelCommandRequest request,
            HttpServletRequest httpRequest) {
        String reason = request != null ? request.reason() : null;
        return commandService.cancelBatch(principal, batchId, reason, resolveClientIp(httpRequest));
    }

    @GetMapping("/commands")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "List remote power commands with optional filters")
    public List<CommandDtos.CommandSummaryDto> listCommands(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(required = false) UUID pcId,
            @RequestParam(required = false) UUID batchId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        UUID deptScope = principal.isDepartmentScopedOnly() ? principal.departmentId() : null;
        int safeLimit = Math.max(1, Math.min(limit, 200));
        int safeOffset = Math.max(0, offset);
        return commandRepository.listCommands(deptScope, pcId, batchId, status, safeLimit, safeOffset);
    }

    @GetMapping("/command-batches")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "List remote power command batches")
    public List<CommandDtos.CommandBatchSummaryDto> listBatches(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        UUID deptScope = principal.isDepartmentScopedOnly() ? principal.departmentId() : null;
        int safeLimit = Math.max(1, Math.min(limit, 100));
        int safeOffset = Math.max(0, offset);
        return commandRepository.listBatches(deptScope, safeLimit, safeOffset);
    }

    @GetMapping("/commands/{commandId}/audit")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "Get hash-chained COMMAND_AUDIT trail for a specific command")
    public List<AuditService.CommandAuditEntry> getCommandAudit(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID commandId) {
        CommandRepository.CommandRow cmd = commandRepository.findCommandById(commandId)
                .orElseThrow(() -> new ResourceNotFoundException("Command not found"));
        departmentAccessGuard.assertCanAccessDepartment(principal, cmd.departmentId());
        return auditService.listCommandAudit(commandId);
    }

    @GetMapping("/signing-keys")
    @PreAuthorize("hasAuthority('PERM_MANAGE_AGENTS')")
    @Operation(summary = "List public Ed25519 command-signing key metadata")
    public List<CommandDtos.SigningKeyDto> listSigningKeys() {
        return commandRepository.listSigningKeys();
    }

    @PostMapping("/signing-keys/rotate")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Rotate active Ed25519 command-signing key")
    public CommandDtos.SigningKeyDto rotateSigningKey(@AuthenticationPrincipal PcWatchPrincipal principal,
                                                      HttpServletRequest httpRequest) {
        CommandDtos.SigningKeyDto rotated = signingService.rotateKey();
        auditService.record(principal.userId(), principal.username(), "COMMAND_SIGNING_KEY_ROTATED",
                "SIGNING_KEY", rotated.keyId(), resolveClientIp(httpRequest), "SUCCESS",
                Map.of("keyId", rotated.keyId()));
        return rotated;
    }

    @PostMapping("/signing-keys/{keyId}/revoke")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Revoke an Ed25519 command-signing key")
    public ResponseEntity<Void> revokeSigningKey(@AuthenticationPrincipal PcWatchPrincipal principal,
                                                 @PathVariable String keyId,
                                                 HttpServletRequest httpRequest) {
        signingService.revokeKey(keyId);
        auditService.record(principal.userId(), principal.username(), "COMMAND_SIGNING_KEY_REVOKED",
                "SIGNING_KEY", keyId, resolveClientIp(httpRequest), "SUCCESS",
                Map.of("keyId", keyId));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/maintenance-windows")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    @Operation(summary = "List configured power-management maintenance windows")
    public List<CommandDtos.MaintenanceWindowDto> listMaintenanceWindows(
            @AuthenticationPrincipal PcWatchPrincipal principal) {
        UUID deptScope = principal.isDepartmentScopedOnly() ? principal.departmentId() : null;
        return commandRepository.listMaintenanceWindows(deptScope);
    }

    @PostMapping("/maintenance-windows")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SCHEDULES')")
    @Operation(summary = "Create a power-management maintenance window")
    public ResponseEntity<CommandDtos.MaintenanceWindowDto> createMaintenanceWindow(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @Valid @RequestBody CommandDtos.MaintenanceWindowRequest request,
            HttpServletRequest httpRequest) {
        departmentAccessGuard.assertCanAccessDepartment(principal, request.departmentId());
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        UUID windowId = UUID.randomUUID();
        CommandDtos.MaintenanceWindowDto created = commandRepository.insertMaintenanceWindow(
                windowId, request, principal.userId(), now);
        auditService.record(principal.userId(), principal.username(), "MAINTENANCE_WINDOW_CREATED",
                "MAINTENANCE_WINDOW", windowId.toString(), resolveClientIp(httpRequest), "SUCCESS",
                Map.of("name", request.name()));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @DeleteMapping("/maintenance-windows/{windowId}")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SCHEDULES')")
    @Operation(summary = "Delete a power-management maintenance window")
    public ResponseEntity<Void> deleteMaintenanceWindow(@PathVariable UUID windowId) {
        int deleted = commandRepository.deleteMaintenanceWindow(windowId);
        if (deleted == 0) {
            throw new ResourceNotFoundException("Maintenance window not found");
        }
        return ResponseEntity.noContent().build();
    }

    private static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}

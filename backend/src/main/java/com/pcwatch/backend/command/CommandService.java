package com.pcwatch.backend.command;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.JwtService;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.auth.Permission;
import com.pcwatch.backend.common.exception.CommandExpiredException;
import com.pcwatch.backend.common.exception.ConflictException;
import com.pcwatch.backend.common.exception.ElevationRequiredException;
import com.pcwatch.backend.common.exception.RateLimitExceededException;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class CommandService {

    private static final Set<String> CANCELLABLE_STATES = Set.of(
            "CREATED", "PENDING", "DELIVERED", "ACKNOWLEDGED", "AUTHORIZED");

    private final CommandRepository commandRepository;
    private final CommandSigningService signingService;
    private final AuditService auditService;
    private final JwtService jwtService;
    private final DepartmentAccessGuard departmentAccessGuard;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public CommandService(CommandRepository commandRepository,
                          CommandSigningService signingService,
                          AuditService auditService,
                          JwtService jwtService,
                          DepartmentAccessGuard departmentAccessGuard,
                          Clock clock) {
        this.commandRepository = commandRepository;
        this.signingService = signingService;
        this.auditService = auditService;
        this.jwtService = jwtService;
        this.departmentAccessGuard = departmentAccessGuard;
        this.clock = clock;
        this.objectMapper = JsonMapper.builder().build();
    }

    @Transactional
    public BatchCreationResult createPowerCommandBatch(PcWatchPrincipal principal,
                                                       String elevationToken,
                                                       CommandDtos.PowerCommandRequest request,
                                                       String sourceIp) {
        Permission requiredPerm = "SHUTDOWN".equals(request.operation())
                ? Permission.EXECUTE_SHUTDOWN
                : Permission.EXECUTE_RESTART;
        if (!principal.permissions().contains(requiredPerm)) {
            throw new AccessDeniedException("Missing required permission: " + requiredPerm.name());
        }

        validateElevationToken(principal, elevationToken);

        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        int gracePeriodSec = request.gracePeriodSec() != null ? request.gracePeriodSec() : 60;
        Instant scheduledFor = request.scheduledFor() == null
                ? null
                : request.scheduledFor().truncatedTo(ChronoUnit.MICROS);

        List<UUID> uniquePcIds = new ArrayList<>(new LinkedHashSet<>(request.pcIds()));
        String requestHash = computeBatchRequestHash(
                uniquePcIds, request.operation(), gracePeriodSec, scheduledFor, request.reason());

        var existingBatch = commandRepository.findBatchByUserAndIdempotencyKey(
                principal.userId(), request.idempotencyKey());
        if (existingBatch.isPresent()) {
            CommandRepository.BatchRow batch = existingBatch.get();
            if (!batch.requestHash().equals(requestHash)) {
                throw new ConflictException("Idempotency key reused with a modified power command payload");
            }
            List<CommandRepository.CommandRow> cmds = commandRepository.findCommandsByBatchId(batch.batchId());
            List<CommandDtos.BatchCommandItemDto> items = cmds.stream()
                    .map(c -> new CommandDtos.BatchCommandItemDto(c.pcId(), c.hostname(), c.commandId(), c.status()))
                    .toList();
            return new BatchCreationResult(false, new CommandDtos.PowerCommandBatchResponse(
                    batch.batchId(),
                    batch.operation(),
                    batch.totalTargets(),
                    items.size(),
                    batch.excludedTargets(),
                    items));
        }

        int maxBulkTargets = parseIntConfig("command.max_bulk_targets", 250);
        if (uniquePcIds.size() > maxBulkTargets) {
            throw new IllegalArgumentException("Target PC count (" + uniquePcIds.size()
                    + ") exceeds maximum allowed bulk limit of " + maxBulkTargets);
        }

        int rateLimitPerMin = parseIntConfig("command.rate_limit_per_minute", 10);
        int recentCount = commandRepository.countRecentBatchesByUser(principal.userId(), now.minusSeconds(60));
        if (recentCount >= rateLimitPerMin) {
            throw new RateLimitExceededException("Remote power command rate limit exceeded (" + rateLimitPerMin + " batches/minute)");
        }

        if (scheduledFor != null && scheduledFor.isBefore(now.minusSeconds(5))) {
            throw new IllegalArgumentException("scheduledFor cannot be in the past");
        }

        int defaultExpiryMinutes = parseIntConfig("command.default_expiry_minutes", 60);
        int scheduledGraceMinutes = parseIntConfig("command.scheduled_expiry_grace_minutes", 15);
        long minCountdownSec = Math.max(90L, gracePeriodSec + 60L);
        Instant expiresAt = scheduledFor == null
                ? now.plus(defaultExpiryMinutes, ChronoUnit.MINUTES)
                : scheduledFor.plus(scheduledGraceMinutes, ChronoUnit.MINUTES);
        if (scheduledFor != null && expiresAt.isBefore(scheduledFor.plusSeconds(minCountdownSec))) {
            expiresAt = scheduledFor.plusSeconds(minCountdownSec);
        }

        boolean requireMaintenanceWindow = Boolean.parseBoolean(
                commandRepository.getSystemConfig("command.require_maintenance_window", "false"));

        List<CommandDtos.ExcludedTargetDto> excludedTargets = new ArrayList<>();
        List<CommandRepository.PcTargetRow> acceptedTargets = new ArrayList<>();

        for (UUID pcId : uniquePcIds) {
            var optPc = commandRepository.findPcTarget(pcId);
            if (optPc.isEmpty()) {
                excludedTargets.add(new CommandDtos.ExcludedTargetDto(pcId, null, "PC_NOT_FOUND"));
                continue;
            }
            CommandRepository.PcTargetRow pc = optPc.get();
            departmentAccessGuard.assertCanAccessDepartment(principal, pc.departmentId());

            if (!pc.active()) {
                excludedTargets.add(new CommandDtos.ExcludedTargetDto(pc.pcId(), pc.hostname(), "PC_INACTIVE"));
            } else if (pc.excludedFromPowerMgmt()) {
                excludedTargets.add(new CommandDtos.ExcludedTargetDto(pc.pcId(), pc.hostname(), "EXCLUDED_FROM_POWER_MGMT"));
            } else if (pc.activeAgentId() == null) {
                excludedTargets.add(new CommandDtos.ExcludedTargetDto(pc.pcId(), pc.hostname(), "NO_ACTIVE_AGENT"));
            } else if (requireMaintenanceWindow && !isWithinMaintenanceWindow(
                    pc.departmentId(), pc.locationId(), scheduledFor != null ? scheduledFor : now)) {
                excludedTargets.add(new CommandDtos.ExcludedTargetDto(pc.pcId(), pc.hostname(), "OUTSIDE_MAINTENANCE_WINDOW"));
            } else {
                acceptedTargets.add(pc);
            }
        }

        UUID batchId = UUID.randomUUID();
        commandRepository.insertBatch(
                batchId,
                principal.userId(),
                request.idempotencyKey(),
                requestHash,
                request.operation(),
                uniquePcIds.size(),
                excludedTargets,
                request.reason(),
                now);

        String activeKeyId = signingService.getActiveKeyId();
        List<CommandDtos.BatchCommandItemDto> createdCommands = new ArrayList<>();

        for (CommandRepository.PcTargetRow target : acceptedTargets) {
            UUID commandId = UUID.randomUUID();
            String nonce = UUID.randomUUID().toString();
            String signature = signingService.signCommandPayload(
                    commandId, batchId, target.pcId(), target.activeAgentId(),
                    request.operation(), gracePeriodSec, scheduledFor, now, expiresAt, nonce, activeKeyId);

            commandRepository.insertCommand(
                    commandId,
                    batchId,
                    target.pcId(),
                    target.activeAgentId(),
                    request.operation(),
                    "CREATED",
                    gracePeriodSec,
                    scheduledFor,
                    now,
                    expiresAt,
                    nonce,
                    activeKeyId,
                    signature,
                    now);
            auditService.recordCommandAudit(
                    commandId, null, "CREATED", "USER", principal.userId().toString(),
                    "Batch " + batchId + " created (" + request.operation() + ")");

            commandRepository.transitionStatus(commandId, "CREATED", "PENDING", now);
            auditService.recordCommandAudit(
                    commandId, "CREATED", "PENDING", "SYSTEM", "pcwatch-backend",
                    "Command queued for agent delivery");

            createdCommands.add(new CommandDtos.BatchCommandItemDto(
                    target.pcId(), target.hostname(), commandId, "PENDING"));
        }

        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("batchId", batchId.toString());
        auditDetails.put("operation", request.operation());
        auditDetails.put("totalRequested", uniquePcIds.size());
        auditDetails.put("acceptedCount", createdCommands.size());
        auditDetails.put("excludedCount", excludedTargets.size());
        auditDetails.put("scheduledFor", scheduledFor == null ? null : CommandSigningService.formatMicros(scheduledFor));
        auditService.record(principal.userId(), principal.username(), "REMOTE_POWER_BATCH_CREATED",
                "COMMAND_BATCH", batchId.toString(), sourceIp, "SUCCESS", auditDetails);

        return new BatchCreationResult(true, new CommandDtos.PowerCommandBatchResponse(
                batchId,
                request.operation(),
                uniquePcIds.size(),
                createdCommands.size(),
                excludedTargets,
                createdCommands));
    }

    @Transactional
    public List<CommandDtos.PendingCommandPayload> deliverPendingCommandsForAgent(UUID agentId, Instant serverNow) {
        List<CommandRepository.CommandRow> rows = commandRepository.findDeliverableCommandsForAgent(agentId, serverNow);
        List<CommandDtos.PendingCommandPayload> payloads = new ArrayList<>();
        for (CommandRepository.CommandRow row : rows) {
            String effectiveStatus = row.status();
            if ("PENDING".equals(row.status())) {
                if (commandRepository.transitionStatus(row.commandId(), "PENDING", "DELIVERED", serverNow)) {
                    auditService.recordCommandAudit(
                            row.commandId(), "PENDING", "DELIVERED", "SYSTEM", "agent:" + agentId,
                            "Command delivered to agent");
                    effectiveStatus = "DELIVERED";
                }
            }
            payloads.add(new CommandDtos.PendingCommandPayload(
                    row.commandId(),
                    row.batchId(),
                    row.pcId(),
                    row.agentId(),
                    row.operation(),
                    row.gracePeriodSec(),
                    row.scheduledFor(),
                    row.issuedAt(),
                    row.expiresAt(),
                    row.nonce(),
                    row.keyId(),
                    row.payloadSignature(),
                    effectiveStatus));
        }
        return payloads;
    }

    @Transactional(readOnly = true)
    public List<UUID> findRecentlyCancelledCommandIds(UUID agentId, Instant serverNow) {
        return commandRepository.findRecentlyCancelledCommandsForAgent(agentId, serverNow.minus(15, ChronoUnit.MINUTES));
    }

    @Transactional
    public CommandDtos.AckCommandResponse acknowledgeCommand(UUID agentId, UUID commandId) {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        CommandRepository.CommandRow cmd = commandRepository.findCommandForUpdate(commandId)
                .orElseThrow(() -> new ResourceNotFoundException("Command not found"));
        if (!cmd.agentId().equals(agentId)) {
            throw new AccessDeniedException("Command does not belong to authenticated agent");
        }
        if ("CANCELLED".equals(cmd.status())) {
            throw new ConflictException("Command was cancelled");
        }
        if ("EXPIRED".equals(cmd.status())) {
            throw new CommandExpiredException("COMMAND_EXPIRED", "Command has expired");
        }
        if ("ACKNOWLEDGED".equals(cmd.status())) {
            return new CommandDtos.AckCommandResponse(commandId, "ACKNOWLEDGED");
        }
        if ("PENDING".equals(cmd.status()) || "DELIVERED".equals(cmd.status())) {
            if (!cmd.expiresAt().isAfter(now)) {
                commandRepository.transitionStatus(commandId, cmd.status(), "EXPIRED", now);
                auditService.recordCommandAudit(
                        commandId, cmd.status(), "EXPIRED", "SYSTEM", "agent:" + agentId,
                        "Command expired before acknowledgement");
                throw new CommandExpiredException("COMMAND_EXPIRED", "Command has expired");
            }
            commandRepository.transitionStatus(commandId, cmd.status(), "ACKNOWLEDGED", now);
            auditService.recordCommandAudit(
                    commandId, cmd.status(), "ACKNOWLEDGED", "AGENT", agentId.toString(),
                    "Agent acknowledged command");
            return new CommandDtos.AckCommandResponse(commandId, "ACKNOWLEDGED");
        }
        throw new ConflictException("Cannot acknowledge command in status " + cmd.status());
    }

    @Transactional(noRollbackFor = CommandExpiredException.class)
    public CommandDtos.AuthorizeExecutionResponse authorizeScheduledExecution(UUID agentId, UUID commandId) {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        CommandRepository.CommandRow cmd = commandRepository.findCommandForUpdate(commandId)
                .orElseThrow(() -> new ResourceNotFoundException("Command not found"));
        if (!cmd.agentId().equals(agentId)) {
            throw new AccessDeniedException("Command does not belong to authenticated agent");
        }
        if (cmd.scheduledFor() == null) {
            throw new IllegalArgumentException("Execution authorization endpoint applies only to scheduled commands");
        }
        if ("CANCELLED".equals(cmd.status())) {
            throw new ConflictException("Command was cancelled");
        }
        if ("EXPIRED".equals(cmd.status())) {
            throw new CommandExpiredException("COMMAND_EXPIRED", "Command has expired");
        }
        if ("AUTHORIZED".equals(cmd.status())) {
            if (cmd.executionAuthExpiresAt() != null && now.isBefore(cmd.executionAuthExpiresAt())) {
                return new CommandDtos.AuthorizeExecutionResponse(
                        cmd.commandId(),
                        cmd.pcId(),
                        cmd.agentId(),
                        cmd.operation(),
                        cmd.executionAuthNonce(),
                        cmd.executionAuthExpiresAt(),
                        cmd.keyId(),
                        cmd.executionAuthSignature());
            }
            commandRepository.transitionStatus(commandId, "AUTHORIZED", "EXPIRED", now);
            auditService.recordCommandAudit(
                    commandId, "AUTHORIZED", "EXPIRED", "SYSTEM", "agent:" + agentId,
                    "Scheduled execution authorization expired before execution gate");
            throw new CommandExpiredException("COMMAND_EXPIRED", "Scheduled execution authorization expired");
        }
        if (!"ACKNOWLEDGED".equals(cmd.status())) {
            throw new ConflictException("Cannot authorize command in status " + cmd.status());
        }

        var pcOpt = commandRepository.findPcTarget(cmd.pcId());
        if (pcOpt.isPresent() && pcOpt.get().excludedFromPowerMgmt()) {
            commandRepository.transitionStatusWithMessage(
                    commandId, "ACKNOWLEDGED", "CANCELLED", "Target PC excluded from power management", now);
            auditService.recordCommandAudit(
                    commandId, "ACKNOWLEDGED", "CANCELLED", "SYSTEM", "pcwatch-backend",
                    "Cancelled at authorization gate: PC excluded from power management");
            throw new ConflictException("Target PC is excluded from power management");
        }
        boolean requireMaintenanceWindow = Boolean.parseBoolean(
                commandRepository.getSystemConfig("command.require_maintenance_window", "false"));
        if (requireMaintenanceWindow && pcOpt.isPresent()
                && !isWithinMaintenanceWindow(pcOpt.get().departmentId(), pcOpt.get().locationId(), now)) {
            commandRepository.transitionStatusWithMessage(
                    commandId, "ACKNOWLEDGED", "CANCELLED", "Outside allowed maintenance window", now);
            auditService.recordCommandAudit(
                    commandId, "ACKNOWLEDGED", "CANCELLED", "SYSTEM", "pcwatch-backend",
                    "Cancelled at authorization gate: outside allowed maintenance window");
            throw new ConflictException("Target PC is outside allowed maintenance window");
        }

        Duration requiredLifetime = Duration.ofSeconds(Math.max(90L, cmd.gracePeriodSec() + 60L));
        Instant requiredCutoff = now.plus(requiredLifetime);
        if (cmd.expiresAt().isBefore(requiredCutoff)) {
            commandRepository.transitionStatusWithMessage(
                    commandId, "ACKNOWLEDGED", "EXPIRED", "Insufficient command lifetime for countdown", now);
            auditService.recordCommandAudit(
                    commandId, "ACKNOWLEDGED", "EXPIRED", "SYSTEM", "pcwatch-backend",
                    "COMMAND_EXPIRED_INSUFFICIENT_COUNTDOWN_WINDOW");
            throw new CommandExpiredException(
                    "COMMAND_EXPIRED_INSUFFICIENT_COUNTDOWN_WINDOW",
                    "Insufficient command lifetime remaining to complete grace-period countdown");
        }

        String authNonce = UUID.randomUUID().toString();
        Instant authExpiresAt = requiredCutoff;
        String activeKeyId = signingService.getActiveKeyId();
        String authSignature = signingService.signExecutionAuth(
                cmd.commandId(), cmd.pcId(), cmd.agentId(), cmd.operation(),
                authNonce, authExpiresAt, activeKeyId);

        boolean updated = commandRepository.tryAuthorizeScheduled(
                commandId, agentId, authNonce, authExpiresAt, authSignature, now);
        if (!updated) {
            throw new ConflictException("Failed to authorize scheduled command due to concurrent state change");
        }
        auditService.recordCommandAudit(
                commandId, "ACKNOWLEDGED", "AUTHORIZED", "AGENT", agentId.toString(),
                "Fresh scheduled execution authorization issued (expiresAt=" + CommandSigningService.formatMicros(authExpiresAt) + ")");

        return new CommandDtos.AuthorizeExecutionResponse(
                cmd.commandId(),
                cmd.pcId(),
                cmd.agentId(),
                cmd.operation(),
                authNonce,
                authExpiresAt,
                activeKeyId,
                authSignature);
    }

    @Transactional(noRollbackFor = CommandExpiredException.class)
    public CommandDtos.CommandResultResponse reportCommandResult(UUID agentId,
                                                                 UUID commandId,
                                                                 CommandDtos.CommandResultRequest request) {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        CommandRepository.CommandRow cmd = commandRepository.findCommandForUpdate(commandId)
                .orElseThrow(() -> new ResourceNotFoundException("Command not found"));
        if (!cmd.agentId().equals(agentId)) {
            throw new AccessDeniedException("Command does not belong to authenticated agent");
        }

        String targetStatus = request.status();
        if ("EXECUTING".equals(targetStatus)) {
            return handleExecutionGate(agentId, cmd, request, now);
        }

        if (cmd.status().equals(targetStatus)) {
            return new CommandDtos.CommandResultResponse(commandId, targetStatus, true);
        }

        boolean legal = ("EXECUTING".equals(cmd.status())
                && ("SUCCESS".equals(targetStatus) || "FAILED".equals(targetStatus) || "OUTCOME_UNKNOWN".equals(targetStatus)))
                || ("OUTCOME_UNKNOWN".equals(cmd.status())
                && ("SUCCESS".equals(targetStatus) || "FAILED".equals(targetStatus)));
        if (!legal) {
            throw new ConflictException("Illegal command transition from " + cmd.status() + " to " + targetStatus);
        }

        commandRepository.transitionStatusWithMessage(
                commandId, cmd.status(), targetStatus, request.message(), now);
        auditService.recordCommandAudit(
                commandId, cmd.status(), targetStatus, "AGENT", agentId.toString(),
                request.message());
        return new CommandDtos.CommandResultResponse(commandId, targetStatus, false);
    }

    private CommandDtos.CommandResultResponse handleExecutionGate(UUID agentId,
                                                                  CommandRepository.CommandRow cmd,
                                                                  CommandDtos.CommandResultRequest request,
                                                                  Instant now) {
        if (cmd.scheduledFor() != null) {
            if (request.executionAuthNonce() == null || request.executionAuthNonce().isBlank()) {
                throw new IllegalArgumentException("executionAuthNonce is required for scheduled command execution");
            }
            if ("EXECUTING".equals(cmd.status()) && request.executionAuthNonce().equals(cmd.executionAuthNonce())) {
                return new CommandDtos.CommandResultResponse(cmd.commandId(), "EXECUTING", true);
            }
            if ("CANCELLED".equals(cmd.status())) {
                throw new ConflictException("CANCELLED");
            }
            if ("EXPIRED".equals(cmd.status())) {
                throw new CommandExpiredException("COMMAND_EXPIRED", "Command has expired");
            }
            boolean committed = commandRepository.tryAtomicScheduledExecutionGate(
                    cmd.commandId(), agentId, request.executionAuthNonce(), now);
            if (committed) {
                auditService.recordCommandAudit(
                        cmd.commandId(), "AUTHORIZED", "EXECUTING", "AGENT", agentId.toString(),
                        "Scheduled execution gate committed");
                return new CommandDtos.CommandResultResponse(cmd.commandId(), "EXECUTING", false);
            }
            if ("AUTHORIZED".equals(cmd.status())
                    && cmd.executionAuthExpiresAt() != null
                    && !cmd.executionAuthExpiresAt().isAfter(now)) {
                commandRepository.transitionStatus(cmd.commandId(), "AUTHORIZED", "EXPIRED", now);
                auditService.recordCommandAudit(
                        cmd.commandId(), "AUTHORIZED", "EXPIRED", "SYSTEM", "pcwatch-backend",
                        "Scheduled execution authorization expired at execution gate");
                throw new CommandExpiredException("COMMAND_EXPIRED", "Scheduled execution authorization expired");
            }
            throw new ConflictException("Execution gate rejected for scheduled command");
        } else {
            if (request.executionGateIdempotencyKey() == null) {
                throw new IllegalArgumentException("executionGateIdempotencyKey is required for immediate command execution");
            }
            boolean committed = commandRepository.tryAtomicImmediateExecutionGate(
                    cmd.commandId(), agentId, request.executionGateIdempotencyKey(), now);
            if (committed) {
                auditService.recordCommandAudit(
                        cmd.commandId(), "ACKNOWLEDGED", "EXECUTING", "AGENT", agentId.toString(),
                        "Immediate execution gate committed");
                return new CommandDtos.CommandResultResponse(cmd.commandId(), "EXECUTING", false);
            }
            if ("EXECUTING".equals(cmd.status())
                    && request.executionGateIdempotencyKey().equals(cmd.executionGateKey())) {
                return new CommandDtos.CommandResultResponse(cmd.commandId(), "EXECUTING", true);
            }
            if ("CANCELLED".equals(cmd.status())) {
                throw new ConflictException("CANCELLED");
            }
            if ("ACKNOWLEDGED".equals(cmd.status()) && !cmd.expiresAt().isAfter(now)) {
                commandRepository.transitionStatusWithMessage(
                        cmd.commandId(), "ACKNOWLEDGED", "EXPIRED", "Immediate command expired before execution gate", now);
                auditService.recordCommandAudit(
                        cmd.commandId(), "ACKNOWLEDGED", "EXPIRED", "SYSTEM", "pcwatch-backend",
                        "Immediate command expired before execution gate");
                throw new CommandExpiredException("COMMAND_EXPIRED", "Command expired before execution gate");
            }
            if ("EXPIRED".equals(cmd.status())) {
                throw new CommandExpiredException("COMMAND_EXPIRED", "Command has expired");
            }
            throw new ConflictException("Execution gate rejected for immediate command");
        }
    }

    @Transactional
    public CommandDtos.CancelCommandResponse cancelCommand(PcWatchPrincipal principal,
                                                           UUID commandId,
                                                           String reason,
                                                           String sourceIp) {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        CommandRepository.CommandRow cmd = commandRepository.findCommandForUpdate(commandId)
                .orElseThrow(() -> new ResourceNotFoundException("Command not found"));
        departmentAccessGuard.assertCanAccessDepartment(principal, cmd.departmentId());

        if ("CANCELLED".equals(cmd.status())) {
            return new CommandDtos.CancelCommandResponse(commandId, "CANCELLED", true);
        }
        if (!CANCELLABLE_STATES.contains(cmd.status())) {
            throw new ConflictException("Cannot cancel command in status " + cmd.status());
        }

        String message = (reason == null || reason.isBlank()) ? "Cancelled by administrator" : reason.trim();
        commandRepository.transitionStatusWithMessage(commandId, cmd.status(), "CANCELLED", message, now);
        auditService.recordCommandAudit(
                commandId, cmd.status(), "CANCELLED", "USER", principal.userId().toString(), message);
        auditService.record(principal.userId(), principal.username(), "REMOTE_POWER_COMMAND_CANCELLED",
                "COMMAND", commandId.toString(), sourceIp, "SUCCESS", Map.of("reason", message));
        return new CommandDtos.CancelCommandResponse(commandId, "CANCELLED", true);
    }

    @Transactional
    public CommandDtos.CancelBatchResponse cancelBatch(PcWatchPrincipal principal,
                                                       UUID batchId,
                                                       String reason,
                                                       String sourceIp) {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        commandRepository.findBatchById(batchId)
                .orElseThrow(() -> new ResourceNotFoundException("Command batch not found"));
        List<CommandRepository.CommandRow> cmds = commandRepository.findCommandsByBatchIdForUpdate(batchId);

        int cancelled = 0;
        int skipped = 0;
        String message = (reason == null || reason.isBlank()) ? "Batch cancelled by administrator" : reason.trim();
        for (CommandRepository.CommandRow cmd : cmds) {
            departmentAccessGuard.assertCanAccessDepartment(principal, cmd.departmentId());
            if (CANCELLABLE_STATES.contains(cmd.status())) {
                if (commandRepository.transitionStatusWithMessage(cmd.commandId(), cmd.status(), "CANCELLED", message, now)) {
                    auditService.recordCommandAudit(
                            cmd.commandId(), cmd.status(), "CANCELLED", "USER", principal.userId().toString(), message);
                    cancelled++;
                }
            } else {
                skipped++;
            }
        }
        auditService.record(principal.userId(), principal.username(), "REMOTE_POWER_BATCH_CANCELLED",
                "COMMAND_BATCH", batchId.toString(), sourceIp, "SUCCESS",
                Map.of("cancelledCount", cancelled, "skippedCount", skipped));
        return new CommandDtos.CancelBatchResponse(batchId, cancelled, skipped);
    }

    @Transactional
    public int expireOverdueCommands() {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        List<CommandRepository.CommandRow> overdue = commandRepository.findExpiredOpenCommands(now);
        int count = 0;
        for (CommandRepository.CommandRow cmd : overdue) {
            if (commandRepository.transitionStatusWithMessage(
                    cmd.commandId(), cmd.status(), "EXPIRED", "Command expired before execution", now)) {
                auditService.recordCommandAudit(
                        cmd.commandId(), cmd.status(), "EXPIRED", "SYSTEM", "pcwatch-expiry-scheduler",
                        "Expired after passing expiresAt=" + CommandSigningService.formatMicros(cmd.expiresAt()));
                count++;
            }
        }
        return count;
    }

    @Transactional
    public void reconcileOutcomeUnknownOnBoot(UUID pcId, Instant bootTime, Instant serverNow) {
        if (pcId == null || bootTime == null) {
            return;
        }
        List<CommandRepository.CommandRow> unknowns = commandRepository.findOutcomeUnknownForPcBeforeBoot(pcId, bootTime);
        for (CommandRepository.CommandRow cmd : unknowns) {
            String msg = "Reconciled to SUCCESS via post-execution bootTime=" + CommandSigningService.formatMicros(bootTime);
            if (commandRepository.transitionStatusWithMessage(cmd.commandId(), "OUTCOME_UNKNOWN", "SUCCESS", msg, serverNow)) {
                auditService.recordCommandAudit(
                        cmd.commandId(), "OUTCOME_UNKNOWN", "SUCCESS", "SYSTEM", "pcwatch-boot-reconciler", msg);
            }
        }
    }

    private void validateElevationToken(PcWatchPrincipal principal, String elevationToken) {
        if (elevationToken == null || elevationToken.isBlank()) {
            throw new ElevationRequiredException("MFA step-up elevation token (X-Elevation-Token) is required");
        }
        try {
            UUID elevatedUserId = jwtService.parseAndValidateElevationToken(elevationToken.trim());
            if (!principal.userId().equals(elevatedUserId)) {
                throw new ElevationRequiredException("Elevation token does not match authenticated user");
            }
        } catch (JwtService.InvalidJwtException ex) {
            throw new ElevationRequiredException("Invalid or expired MFA elevation token: " + ex.getMessage());
        }
    }

    private boolean isWithinMaintenanceWindow(UUID departmentId, UUID locationId, Instant targetTime) {
        List<CommandDtos.MaintenanceWindowDto> windows =
                commandRepository.findApplicableMaintenanceWindows(departmentId, locationId);
        if (windows.isEmpty()) {
            return false;
        }
        for (CommandDtos.MaintenanceWindowDto w : windows) {
            ZoneId zone = ZoneId.of(w.timezone());
            ZonedDateTime localDt = targetTime.atZone(zone);
            int isoDay = localDt.getDayOfWeek().getValue();
            if (!w.allowedDays().contains(isoDay)) {
                continue;
            }
            LocalTime t = localDt.toLocalTime();
            LocalTime start = LocalTime.parse(w.startTime());
            LocalTime end = LocalTime.parse(w.endTime());
            boolean matches = !start.isAfter(end)
                    ? (!t.isBefore(start) && !t.isAfter(end))
                    : (!t.isBefore(start) || !t.isAfter(end));
            if (matches) {
                return true;
            }
        }
        return false;
    }

    private String computeBatchRequestHash(List<UUID> uniquePcIds,
                                           String operation,
                                           int gracePeriodSec,
                                           Instant scheduledFor,
                                           String reason) {
        List<String> sortedIds = uniquePcIds.stream().map(UUID::toString).sorted().toList();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("gracePeriodSec", gracePeriodSec);
        payload.put("operation", operation);
        payload.put("pcIds", sortedIds);
        payload.put("reason", reason);
        payload.put("scheduledFor", scheduledFor == null ? null : CommandSigningService.formatMicros(scheduledFor));
        String rawJson = objectMapper.writeValueAsString(payload);
        byte[] canonical = AuditService.canonicalizeJsonBytes(rawJson);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(canonical));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private int parseIntConfig(String key, int fallback) {
        try {
            return Integer.parseInt(commandRepository.getSystemConfig(key, String.valueOf(fallback)).trim());
        } catch (Exception ex) {
            return fallback;
        }
    }

    public record BatchCreationResult(boolean created, CommandDtos.PowerCommandBatchResponse response) {
    }
}

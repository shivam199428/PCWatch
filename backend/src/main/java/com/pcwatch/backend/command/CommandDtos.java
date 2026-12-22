package com.pcwatch.backend.command;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class CommandDtos {

    private CommandDtos() {
    }

    public record PowerCommandRequest(
            @NotEmpty List<UUID> pcIds,
            @NotBlank @Pattern(regexp = "SHUTDOWN|RESTART") String operation,
            @Min(0) @Max(3600) Integer gracePeriodSec,
            Instant scheduledFor,
            @Size(max = 255) String reason,
            @NotBlank @Size(max = 64) String idempotencyKey
    ) {
    }

    public record ExcludedTargetDto(
            UUID pcId,
            String hostname,
            String reason
    ) {
    }

    public record BatchCommandItemDto(
            UUID pcId,
            String hostname,
            UUID commandId,
            String status
    ) {
    }

    public record PowerCommandBatchResponse(
            UUID batchId,
            String operation,
            int totalRequested,
            int acceptedCount,
            List<ExcludedTargetDto> excludedTargets,
            List<BatchCommandItemDto> commands
    ) {
    }

    public record CancelCommandRequest(
            @Size(max = 255) String reason
    ) {
    }

    public record CancelCommandResponse(
            UUID commandId,
            String status,
            boolean cancelled
    ) {
    }

    public record CancelBatchResponse(
            UUID batchId,
            int cancelledCount,
            int alreadyTerminalOrExecutingCount
    ) {
    }

    public record PendingCommandPayload(
            UUID commandId,
            UUID batchId,
            UUID pcId,
            UUID agentId,
            String operation,
            int gracePeriodSec,
            Instant scheduledFor,
            Instant issuedAt,
            Instant expiresAt,
            String nonce,
            String keyId,
            String signature,
            String status
    ) {
    }

    public record AckCommandResponse(
            UUID commandId,
            String status
    ) {
    }

    public record AuthorizeExecutionResponse(
            UUID commandId,
            UUID pcId,
            UUID agentId,
            String operation,
            String executionAuthNonce,
            Instant executionAuthExpiresAt,
            String keyId,
            String executionAuthSignature
    ) {
    }

    public record CommandResultRequest(
            @NotBlank @Pattern(regexp = "EXECUTING|SUCCESS|FAILED|OUTCOME_UNKNOWN") String status,
            UUID executionGateIdempotencyKey,
            @Size(max = 64) String executionAuthNonce,
            @Size(max = 500) String message
    ) {
    }

    public record CommandResultResponse(
            UUID commandId,
            String status,
            boolean idempotentReplay
    ) {
    }

    public record CommandSummaryDto(
            UUID commandId,
            UUID batchId,
            UUID pcId,
            String hostname,
            UUID departmentId,
            UUID agentId,
            String operation,
            String status,
            int gracePeriodSec,
            Instant scheduledFor,
            Instant issuedAt,
            Instant expiresAt,
            String keyId,
            String resultMessage,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    public record CommandBatchSummaryDto(
            UUID batchId,
            UUID requestedBy,
            String requestedByUsername,
            String operation,
            int totalTargets,
            List<ExcludedTargetDto> excludedTargets,
            String reason,
            Instant createdAt,
            int totalCommands,
            int pendingCount,
            int executingCount,
            int successCount,
            int failedCount,
            int cancelledCount,
            int expiredCount,
            int outcomeUnknownCount
    ) {
    }

    public record SigningKeyDto(
            String keyId,
            String keyPurpose,
            String publicKeyEd25519,
            String status,
            Instant createdAt,
            Instant rotatedAt
    ) {
    }

    public record MaintenanceWindowRequest(
            @NotBlank @Size(max = 120) String name,
            UUID departmentId,
            UUID locationId,
            @NotBlank @Size(max = 64) String timezone,
            @NotEmpty List<Integer> allowedDays,
            @NotBlank @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d(:[0-5]\\d)?$") String startTime,
            @NotBlank @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d(:[0-5]\\d)?$") String endTime,
            Boolean isEnabled
    ) {
    }

    public record MaintenanceWindowDto(
            UUID windowId,
            String name,
            UUID departmentId,
            UUID locationId,
            String timezone,
            List<Integer> allowedDays,
            String startTime,
            String endTime,
            boolean isEnabled,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}

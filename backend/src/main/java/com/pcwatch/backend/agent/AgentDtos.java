package com.pcwatch.backend.agent;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class AgentDtos {

    private AgentDtos() {
    }

    public record CreateEnrollmentRequest(
            UUID targetPcId,
            @Size(max = 120) String label,
            @Min(1) @Max(1000) Integer maxUses,
            @Min(1) @Max(720) Integer expiresInHours
    ) {
    }

    public record CreateEnrollmentResponse(
            UUID enrollmentId,
            String enrollmentToken,
            UUID targetPcId,
            String label,
            int maxUses,
            Instant expiresAt
    ) {
    }

    public record AgentEnrollRequest(
            @NotNull UUID installationId,
            @NotBlank @Size(max = 32) String agentVersion,
            @NotBlank @Size(max = 20) String osFamily,
            @Size(max = 255) String hostname,
            @Size(max = 64) String ipAddress,
            @Size(max = 32) String macAddress,
            @Size(max = 128) String serialNumber,
            @Size(max = 120) String osName,
            @Size(max = 64) String osVersion,
            @Size(max = 120) String serviceAccount
    ) {
    }

    public record TrustedCommandKeyDto(
            String keyId,
            String keyPurpose,
            String publicKey,
            String status
    ) {
    }

    public record AgentRuntimeConfigDto(
            int heartbeatIntervalSec,
            int fastPollIntervalSec,
            boolean metricsEnabled
    ) {
    }

    public record AgentEnrollResponse(
            UUID pcId,
            UUID agentId,
            String agentToken,
            String enrollmentStatus,
            String minSupportedVersion,
            List<TrustedCommandKeyDto> trustedCommandKeys,
            AgentRuntimeConfigDto config
    ) {
    }

    public record AgentEnrollmentStatusResponse(
            UUID agentId,
            UUID pcId,
            String enrollmentStatus,
            String minSupportedVersion,
            AgentRuntimeConfigDto config
    ) {
    }

    public record PowerEventPayload(
            @NotBlank @Size(max = 40) String eventType,
            @NotBlank @Size(max = 20) String confidence,
            Long eventId,
            @NotNull Instant occurredAtUtc
    ) {
    }

    public record HeartbeatRequest(
            @NotNull UUID heartbeatIdempotencyKey,
            @NotNull Instant agentTimestamp,
            @NotBlank @Size(max = 32) String agentVersion,
            @Size(max = 64) String ipAddress,
            Instant bootTime,
            @Min(0) long uptimeSec,
            @DecimalMin("0.0") @DecimalMax("100.0") Double cpuPercent,
            @DecimalMin("0.0") @DecimalMax("100.0") Double ramPercent,
            @DecimalMin("0.0") @DecimalMax("100.0") Double diskPercent,
            @Min(0) int activeSessionsCount,
            @Valid List<PowerEventPayload> powerEvents
    ) {
    }

    public record HeartbeatResponse(
            Instant serverTime,
            String enrollmentStatus,
            long clockSkewSec,
            boolean clockSkewWarning,
            List<TrustedCommandKeyDto> trustedCommandKeys,
            AgentRuntimeConfigDto config,
            List<Object> pendingCommands,
            List<UUID> cancelledCommandIds
    ) {
    }

    public record LinkAgentRequest(
            UUID pcId,
            boolean createNewPc,
            UUID departmentId,
            UUID locationId
    ) {
    }

    public record RevokeAgentRequest(
            @Size(max = 255) String reason
    ) {
    }

    public record RotateTokenResponse(
            UUID agentId,
            String agentToken,
            Instant tokenExpiresAt
    ) {
    }

    public record AgentSummaryDto(
            UUID agentId,
            UUID pcId,
            UUID departmentId,
            UUID installationId,
            String osFamily,
            String hostname,
            String ipAddress,
            String macAddress,
            String serialNumber,
            String agentVersion,
            String serviceAccount,
            String enrollmentStatus,
            String agentHealthStatus,
            Instant lastHeartbeatAt,
            Instant lastAgentTimestamp,
            Long clockSkewSec,
            int consecutiveErrors,
            String lastError,
            Instant enrolledAt,
            Instant revokedAt,
            Instant tokenExpiresAt
    ) {
    }

    public record HeartbeatHistoryDto(
            long heartbeatId,
            UUID pcId,
            UUID agentId,
            UUID heartbeatIdempotencyKey,
            Instant receivedAt,
            Instant agentTimestamp,
            Instant bootTime,
            long uptimeSec,
            Double cpuPercent,
            Double ramPercent,
            Double diskPercent,
            String ipAddress,
            int activeSessionsCount,
            String agentVersion
    ) {
    }
}

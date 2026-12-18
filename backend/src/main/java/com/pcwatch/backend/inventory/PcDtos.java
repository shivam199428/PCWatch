package com.pcwatch.backend.inventory;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class PcDtos {

    private PcDtos() {
    }

    public record PcSummaryDto(
            UUID pcId,
            String hostname,
            String ipAddress,
            String macAddress,
            String assetNumber,
            String serialNumber,
            OsFamily osFamily,
            String osName,
            UUID departmentId,
            String departmentCode,
            UUID locationId,
            String locationCode,
            String assignedUser,
            RegistrationSource registrationSource,
            boolean ipConflict,
            boolean active,
            Instant updatedAt) {
    }

    public record PcDetailDto(
            UUID pcId,
            String assetNumber,
            String serialNumber,
            String manufacturer,
            String model,
            String hostname,
            String ipAddress,
            String macAddress,
            OsFamily osFamily,
            String osName,
            String osVersion,
            UUID departmentId,
            String departmentCode,
            UUID locationId,
            String locationCode,
            String assignedUser,
            RegistrationSource registrationSource,
            boolean ipConflict,
            boolean excludedFromPowerMgmt,
            String exclusionReason,
            boolean active,
            String remarks,
            UUID createdBy,
            UUID updatedBy,
            Instant createdAt,
            Instant updatedAt) {
    }

    public record CreatePcRequest(
            @Size(max = 255) String hostname,
            @Size(max = 45) String ipAddress,
            @Size(max = 17) String macAddress,
            @Size(max = 64) String assetNumber,
            @Size(max = 128) String serialNumber,
            @Size(max = 120) String manufacturer,
            @Size(max = 120) String model,
            @NotNull OsFamily osFamily,
            @Size(max = 120) String osName,
            @Size(max = 64) String osVersion,
            UUID departmentId,
            UUID locationId,
            @Size(max = 120) String assignedUser,
            Boolean excludedFromPowerMgmt,
            @Size(max = 255) String exclusionReason,
            @Size(max = 1000) String remarks) {
    }

    public record UpdatePcRequest(
            @Size(max = 255) String hostname,
            @Size(max = 45) String ipAddress,
            @Size(max = 17) String macAddress,
            @Size(max = 64) String assetNumber,
            @Size(max = 128) String serialNumber,
            @Size(max = 120) String manufacturer,
            @Size(max = 120) String model,
            OsFamily osFamily,
            @Size(max = 120) String osName,
            @Size(max = 64) String osVersion,
            UUID departmentId,
            UUID locationId,
            @Size(max = 120) String assignedUser,
            Boolean excludedFromPowerMgmt,
            @Size(max = 255) String exclusionReason,
            Boolean active,
            @Size(max = 1000) String remarks) {
    }

    public record PcStatsDto(
            long totalPcs,
            long activePcs,
            long inactivePcs,
            long windowsPcs,
            long linuxPcs,
            long ipConflictPcs) {
    }

    public record PagedResponse<T>(
            List<T> content,
            int page,
            int size,
            long totalElements,
            int totalPages) {
    }

    public record DepartmentDto(UUID departmentId, String code, String name, Instant createdAt) {
    }

    public record CreateDepartmentRequest(
            @NotBlank @Size(max = 32) String code,
            @NotBlank @Size(max = 120) String name) {
    }

    public record LocationDto(UUID locationId, String code, String name, String timezone, Instant createdAt) {
    }

    public record CreateLocationRequest(
            @NotBlank @Size(max = 32) String code,
            @NotBlank @Size(max = 120) String name,
            @Size(max = 64) String timezone) {
    }
}

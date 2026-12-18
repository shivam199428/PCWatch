package com.pcwatch.backend.excelimport;

import com.pcwatch.backend.inventory.OsFamily;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ImportDtos {

    private ImportDtos() {
    }

    public record ImportRowError(
            int rowNumber,
            String field,
            String originalValue,
            String errorCode,
            String reason) {
    }

    public record ParsedPcRow(
            int rowNumber,
            String ipAddress,
            String hostname,
            String macAddress,
            String assetNumber,
            String serialNumber,
            String manufacturer,
            String model,
            OsFamily osFamily,
            String osName,
            String osVersion,
            UUID departmentId,
            String departmentCode,
            UUID locationId,
            String locationCode,
            String assignedUser,
            String remarks,
            boolean ipCollisionWarning) {
    }

    public record ImportPreviewResponse(
            UUID previewId,
            String fileName,
            int totalRows,
            int validCount,
            int errorCount,
            List<ParsedPcRow> validRows,
            List<ImportRowError> errors,
            Instant expiresAt) {
    }

    public enum ConflictStrategy {
        SKIP,
        FAIL_ON_CONFLICT
    }

    public record ImportCommitRequest(
            @NotNull UUID previewId,
            ConflictStrategy conflictStrategy) {
    }

    public record ImportCommitResponse(
            UUID importId,
            String fileName,
            int totalRows,
            int createdCount,
            int updatedCount,
            int errorCount,
            Instant importedAt) {
    }

    public record ImportHistoryDto(
            UUID importId,
            String fileName,
            UUID uploadedBy,
            int totalRows,
            int createdCount,
            int updatedCount,
            int errorCount,
            Instant importedAt) {
    }
}

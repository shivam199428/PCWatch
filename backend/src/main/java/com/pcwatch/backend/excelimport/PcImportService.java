package com.pcwatch.backend.excelimport;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.common.exception.ConflictException;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import com.pcwatch.backend.inventory.InventoryValidation;
import com.pcwatch.backend.inventory.OsFamily;
import com.pcwatch.backend.inventory.PcInventoryRepository;
import com.pcwatch.backend.inventory.RegistrationSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class PcImportService {

    private final ExcelParserService parserService;
    private final PcInventoryRepository inventoryRepository;
    private final JdbcTemplate jdbcTemplate;
    private final AuditService auditService;
    private final Clock clock;
    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    public PcImportService(ExcelParserService parserService,
                           PcInventoryRepository inventoryRepository,
                           JdbcTemplate jdbcTemplate,
                           AuditService auditService,
                           Clock clock) {
        this.parserService = parserService;
        this.inventoryRepository = inventoryRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public ImportDtos.ImportPreviewResponse preview(PcWatchPrincipal principal,
                                                    String fileName,
                                                    byte[] content,
                                                    Map<String, String> columnMapping,
                                                    String sourceIp) {
        List<ExcelParserService.RawRow> rawRows = parserService.parse(fileName, content, columnMapping);

        List<ImportDtos.ParsedPcRow> validRows = new ArrayList<>();
        List<ImportDtos.ImportRowError> errors = new ArrayList<>();

        Set<String> seenIps = new HashSet<>();
        Set<String> seenAssets = new HashSet<>();
        Set<String> seenSerials = new HashSet<>();

        for (ExcelParserService.RawRow raw : rawRows) {
            Map<String, String> f = raw.fields();
            int rowNum = raw.rowNumber();

            String ip = InventoryValidation.trimToNull(f.get("ipAddress"));
            if (ip == null || !InventoryValidation.isValidIpv4(ip)) {
                errors.add(new ImportDtos.ImportRowError(rowNum, "ipAddress", ip, "INVALID_IP", "Missing or invalid IPv4 address"));
                continue;
            }
            if (!seenIps.add(ip)) {
                errors.add(new ImportDtos.ImportRowError(rowNum, "ipAddress", ip, "DUPLICATE_IN_FILE", "Duplicate IP address within uploaded file"));
                continue;
            }

            String rawMac = InventoryValidation.trimToNull(f.get("macAddress"));
            String mac = null;
            if (rawMac != null) {
                if (!InventoryValidation.isValidMac(rawMac)) {
                    errors.add(new ImportDtos.ImportRowError(rowNum, "macAddress", rawMac, "INVALID_MAC", "Invalid MAC address format"));
                    continue;
                }
                mac = InventoryValidation.normalizeMac(rawMac);
            }

            String asset = InventoryValidation.trimToNull(f.get("assetNumber"));
            if (asset != null) {
                if (!seenAssets.add(asset)) {
                    errors.add(new ImportDtos.ImportRowError(rowNum, "assetNumber", asset, "DUPLICATE_IN_FILE", "Duplicate asset number within uploaded file"));
                    continue;
                }
                if (inventoryRepository.existsByAssetNumber(asset, null)) {
                    errors.add(new ImportDtos.ImportRowError(rowNum, "assetNumber", asset, "EXISTING_CONFLICT", "Asset number already exists in inventory"));
                    continue;
                }
            }

            String serial = InventoryValidation.trimToNull(f.get("serialNumber"));
            if (serial != null) {
                if (!seenSerials.add(serial)) {
                    errors.add(new ImportDtos.ImportRowError(rowNum, "serialNumber", serial, "DUPLICATE_IN_FILE", "Duplicate serial number within uploaded file"));
                    continue;
                }
                if (inventoryRepository.existsBySerialNumber(serial, null)) {
                    errors.add(new ImportDtos.ImportRowError(rowNum, "serialNumber", serial, "EXISTING_CONFLICT", "Serial number already exists in inventory"));
                    continue;
                }
            }

            OsFamily osFamily;
            try {
                osFamily = InventoryValidation.parseOsFamily(f.get("osFamily"));
            } catch (IllegalArgumentException ex) {
                errors.add(new ImportDtos.ImportRowError(rowNum, "osFamily", f.get("osFamily"), "INVALID_OS", "Unsupported operating system value"));
                continue;
            }

            String deptCode = InventoryValidation.trimToNull(f.get("departmentCode"));
            UUID deptId = principal.isDepartmentScopedOnly() ? principal.departmentId() : null;
            if (deptCode != null) {
                var resolvedDept = inventoryRepository.findDepartmentIdByCode(deptCode);
                if (resolvedDept.isEmpty()) {
                    errors.add(new ImportDtos.ImportRowError(rowNum, "departmentCode", deptCode, "UNKNOWN_DEPARTMENT", "Unknown department code"));
                    continue;
                }
                if (principal.isDepartmentScopedOnly() && !Objects.equals(resolvedDept.get(), principal.departmentId())) {
                    errors.add(new ImportDtos.ImportRowError(rowNum, "departmentCode", deptCode, "FORBIDDEN_DEPARTMENT", "Department outside administrator scope"));
                    continue;
                }
                deptId = resolvedDept.get();
            }

            String locCode = InventoryValidation.trimToNull(f.get("locationCode"));
            UUID locId = null;
            if (locCode != null) {
                var resolvedLoc = inventoryRepository.findLocationIdByCode(locCode);
                if (resolvedLoc.isEmpty()) {
                    errors.add(new ImportDtos.ImportRowError(rowNum, "locationCode", locCode, "UNKNOWN_LOCATION", "Unknown location code"));
                    continue;
                }
                locId = resolvedLoc.get();
            }

            boolean ipCollision = inventoryRepository.existsActiveIp(ip, null);
            validRows.add(new ImportDtos.ParsedPcRow(
                    rowNum,
                    ip,
                    InventoryValidation.trimToNull(f.get("hostname")),
                    mac,
                    asset,
                    serial,
                    InventoryValidation.trimToNull(f.get("manufacturer")),
                    InventoryValidation.trimToNull(f.get("model")),
                    osFamily,
                    InventoryValidation.trimToNull(f.get("osName")),
                    InventoryValidation.trimToNull(f.get("osVersion")),
                    deptId,
                    deptCode,
                    locId,
                    locCode,
                    InventoryValidation.trimToNull(f.get("assignedUser")),
                    InventoryValidation.trimToNull(f.get("remarks")),
                    ipCollision));
        }

        UUID previewId = UUID.randomUUID();
        Instant now = Instant.now(clock);
        Instant expiresAt = now.plus(1, ChronoUnit.HOURS);

        jdbcTemplate.update(
                """
                INSERT INTO pc_import_preview
                    (preview_id, file_name, uploaded_by, department_id, column_mapping,
                     parsed_rows, error_summary, total_rows, valid_count, error_count, expires_at, created_at)
                VALUES (?, ?, ?, ?, CAST(? AS JSONB), CAST(? AS JSONB), CAST(? AS JSONB), ?, ?, ?, ?, ?)
                """,
                previewId,
                fileName,
                principal.userId(),
                principal.isDepartmentScopedOnly() ? principal.departmentId() : null,
                columnMapping == null ? null : objectMapper.writeValueAsString(columnMapping),
                objectMapper.writeValueAsString(validRows),
                objectMapper.writeValueAsString(errors),
                rawRows.size(),
                validRows.size(),
                errors.size(),
                Timestamp.from(expiresAt),
                Timestamp.from(now));

        auditService.record(principal.userId(), principal.username(), "EXCEL_IMPORT_PREVIEWED",
                "IMPORT_PREVIEW", previewId.toString(), sourceIp, "SUCCESS",
                Map.of("fileName", fileName, "validCount", validRows.size(), "errorCount", errors.size()));

        return new ImportDtos.ImportPreviewResponse(
                previewId, fileName, rawRows.size(), validRows.size(), errors.size(), validRows, errors, expiresAt);
    }

    @Transactional
    public ImportDtos.ImportCommitResponse commit(PcWatchPrincipal principal,
                                                  ImportDtos.ImportCommitRequest request,
                                                  String sourceIp) {
        List<PreviewRow> rows = jdbcTemplate.query(
                """
                SELECT preview_id, file_name, uploaded_by, department_id, column_mapping::text AS col_map,
                       parsed_rows::text AS parsed_json, error_summary::text AS err_json,
                       total_rows, valid_count, error_count, expires_at, committed_at
                FROM pc_import_preview
                WHERE preview_id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new PreviewRow(
                        rs.getObject("preview_id", UUID.class),
                        rs.getString("file_name"),
                        rs.getObject("uploaded_by", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("col_map"),
                        rs.getString("parsed_json"),
                        rs.getString("err_json"),
                        rs.getInt("total_rows"),
                        rs.getInt("error_count"),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getTimestamp("committed_at") != null ? rs.getTimestamp("committed_at").toInstant() : null),
                request.previewId());

        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Import preview not found");
        }
        PreviewRow preview = rows.getFirst();
        if (!Objects.equals(preview.uploadedBy(), principal.userId())) {
            throw new org.springframework.security.access.AccessDeniedException("Preview belongs to another user");
        }
        if (preview.committedAt() != null) {
            throw new ConflictException("Import preview has already been committed");
        }
        Instant now = Instant.now(clock);
        if (!preview.expiresAt().isAfter(now)) {
            throw new ConflictException("Import preview has expired");
        }

        List<ImportDtos.ParsedPcRow> validRows = objectMapper.readValue(preview.parsedJson(), new TypeReference<>() {});
        List<ImportDtos.ImportRowError> errors = new ArrayList<>(
                objectMapper.readValue(preview.errJson(), new TypeReference<List<ImportDtos.ImportRowError>>() {}));

        if (request.conflictStrategy() == ImportDtos.ConflictStrategy.FAIL_ON_CONFLICT && !errors.isEmpty()) {
            throw new ConflictException("Import aborted due to validation/conflict errors");
        }

        int createdCount = 0;
        for (ImportDtos.ParsedPcRow row : validRows) {
            if (inventoryRepository.existsByAssetNumber(row.assetNumber(), null)
                    || inventoryRepository.existsBySerialNumber(row.serialNumber(), null)) {
                errors.add(new ImportDtos.ImportRowError(
                        row.rowNumber(), "assetNumber/serialNumber", row.assetNumber(),
                        "CONCURRENT_CONFLICT", "Conflicting record inserted before commit"));
                continue;
            }
            boolean ipConflict = inventoryRepository.existsActiveIp(row.ipAddress(), null);
            inventoryRepository.insertPc(
                    UUID.randomUUID(),
                    row.assetNumber(),
                    row.serialNumber(),
                    row.manufacturer(),
                    row.model(),
                    row.hostname(),
                    row.ipAddress(),
                    row.macAddress(),
                    row.osFamily(),
                    row.osName(),
                    row.osVersion(),
                    row.departmentId(),
                    row.locationId(),
                    row.assignedUser(),
                    RegistrationSource.EXCEL_IMPORT,
                    ipConflict,
                    false,
                    null,
                    row.remarks(),
                    principal.userId(),
                    now);
            createdCount++;
        }

        jdbcTemplate.update("UPDATE pc_import_preview SET committed_at = ? WHERE preview_id = ?",
                Timestamp.from(now), preview.previewId());

        UUID importId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO pc_import_history
                    (import_id, file_name, uploaded_by, column_mapping, total_rows,
                     created_count, updated_count, error_count, error_summary, imported_at)
                VALUES (?, ?, ?, CAST(? AS JSONB), ?, ?, 0, ?, CAST(? AS JSONB), ?)
                """,
                importId, preview.fileName(), principal.userId(), preview.colMap(),
                preview.totalRows(), createdCount, errors.size(),
                objectMapper.writeValueAsString(errors), Timestamp.from(now));

        auditService.record(principal.userId(), principal.username(), "EXCEL_IMPORT_COMPLETED",
                "IMPORT", importId.toString(), sourceIp, "SUCCESS",
                Map.of("fileName", preview.fileName(), "createdCount", createdCount, "errorCount", errors.size()));

        return new ImportDtos.ImportCommitResponse(
                importId, preview.fileName(), preview.totalRows(), createdCount, 0, errors.size(), now);
    }

    @Transactional(readOnly = true)
    public List<ImportDtos.ImportHistoryDto> listHistory(PcWatchPrincipal principal) {
        if (principal.isDepartmentScopedOnly()) {
            return jdbcTemplate.query(
                    """
                    SELECT import_id, file_name, uploaded_by, total_rows, created_count,
                           updated_count, error_count, imported_at
                    FROM pc_import_history
                    WHERE uploaded_by = ?
                    ORDER BY imported_at DESC
                    LIMIT 50
                    """,
                    (rs, rowNum) -> new ImportDtos.ImportHistoryDto(
                            rs.getObject("import_id", UUID.class),
                            rs.getString("file_name"),
                            rs.getObject("uploaded_by", UUID.class),
                            rs.getInt("total_rows"),
                            rs.getInt("created_count"),
                            rs.getInt("updated_count"),
                            rs.getInt("error_count"),
                            rs.getTimestamp("imported_at").toInstant()),
                    principal.userId());
        }
        return jdbcTemplate.query(
                """
                SELECT import_id, file_name, uploaded_by, total_rows, created_count,
                       updated_count, error_count, imported_at
                FROM pc_import_history
                ORDER BY imported_at DESC
                LIMIT 50
                """,
                (rs, rowNum) -> new ImportDtos.ImportHistoryDto(
                        rs.getObject("import_id", UUID.class),
                        rs.getString("file_name"),
                        rs.getObject("uploaded_by", UUID.class),
                        rs.getInt("total_rows"),
                        rs.getInt("created_count"),
                        rs.getInt("updated_count"),
                        rs.getInt("error_count"),
                        rs.getTimestamp("imported_at").toInstant()));
    }

    private record PreviewRow(
            UUID previewId,
            String fileName,
            UUID uploadedBy,
            UUID departmentId,
            String colMap,
            String parsedJson,
            String errJson,
            int totalRows,
            int errorCount,
            Instant expiresAt,
            Instant committedAt) {
    }
}

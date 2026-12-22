package com.pcwatch.backend.report;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.common.exception.ExportLimitExceededException;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ReportService {

    public static final int MAX_RANGE_DAYS = 366;
    public static final int MAX_EXPORT_ROWS = 50_000;
    public static final int PREVIEW_LIMIT = 100;
    private static final DateTimeFormatter FILE_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss'Z'").withZone(ZoneOffset.UTC);

    private final ReportRepository reportRepository;
    private final CsvExportService csvExportService;
    private final XlsxExportService xlsxExportService;
    private final DepartmentAccessGuard departmentAccessGuard;
    private final AuditService auditService;
    private final Clock clock;

    public ReportService(ReportRepository reportRepository,
                         CsvExportService csvExportService,
                         XlsxExportService xlsxExportService,
                         DepartmentAccessGuard departmentAccessGuard,
                         AuditService auditService,
                         Clock clock) {
        this.reportRepository = reportRepository;
        this.csvExportService = csvExportService;
        this.xlsxExportService = xlsxExportService;
        this.departmentAccessGuard = departmentAccessGuard;
        this.auditService = auditService;
        this.clock = clock;
    }

    public List<ReportDtos.ReportCategoryMeta> listCategories() {
        return Arrays.stream(ReportDtos.ReportCategory.values())
                .map(c -> new ReportDtos.ReportCategoryMeta(
                        c.name(),
                        c.displayName(),
                        c != ReportDtos.ReportCategory.INVENTORY && c != ReportDtos.ReportCategory.AGENT_HEALTH,
                        MAX_EXPORT_ROWS,
                        MAX_RANGE_DAYS))
                .toList();
    }

    public ReportDtos.ReportPreviewResponse previewReport(PcWatchPrincipal principal,
                                                          ReportDtos.ReportFilter rawFilter,
                                                          String sourceIp) {
        ReportDtos.ReportFilter effective = validateAndScopeFilter(principal, rawFilter);
        ReportRepository.ReportDataset dataset = reportRepository.queryReport(effective, PREVIEW_LIMIT);

        List<List<String>> previewRows = dataset.rows().stream()
                .map(row -> row.stream().map(v -> v == null ? "" : v.toString()).toList())
                .toList();

        auditService.record(principal.userId(), principal.username(), "REPORT_PREVIEWED",
                "REPORT", effective.category().name(), sourceIp, "SUCCESS",
                buildAuditDetails(effective, "PREVIEW", previewRows.size()));

        return new ReportDtos.ReportPreviewResponse(
                effective.category().name(),
                effective.category().displayName(),
                effective.timezone(),
                previewRows.size(),
                PREVIEW_LIMIT,
                dataset.exceedsLimit(),
                dataset.columns(),
                previewRows);
    }

    public ExportedReport exportReport(PcWatchPrincipal principal,
                                       ReportDtos.ReportFilter rawFilter,
                                       ReportDtos.ExportFormat format,
                                       String sourceIp) {
        ReportDtos.ReportFilter effective = validateAndScopeFilter(principal, rawFilter);
        ReportRepository.ReportDataset dataset = reportRepository.queryReport(effective, MAX_EXPORT_ROWS);

        if (dataset.exceedsLimit()) {
            auditService.record(principal.userId(), principal.username(), "REPORT_EXPORT_FAILED",
                    "REPORT", effective.category().name(), sourceIp, "FAILURE",
                    buildAuditDetails(effective, format.name(), MAX_EXPORT_ROWS));
            throw new ExportLimitExceededException(
                    "Requested report exceeds the maximum supported export limit of " + MAX_EXPORT_ROWS
                            + " rows. Narrow the date range or filters and retry.");
        }

        Instant now = Instant.now(clock);
        String ext = format == ReportDtos.ExportFormat.CSV ? "csv" : "xlsx";
        String filename = SpreadsheetSanitizer.safeFilename(
                "pcwatch-" + effective.category().fileSlug() + "-" + FILE_TS.format(now) + "." + ext);

        ByteArrayOutputStream baos = new ByteArrayOutputStream(8192);
        try {
            if (format == ReportDtos.ExportFormat.CSV) {
                csvExportService.writeCsv(baos, dataset.columns(), dataset.rows());
            } else {
                xlsxExportService.writeXlsx(baos, effective.category(), effective, now, dataset.columns(), dataset.rows());
            }
        } catch (IOException ex) {
            auditService.record(principal.userId(), principal.username(), "REPORT_EXPORT_FAILED",
                    "REPORT", effective.category().name(), sourceIp, "FAILURE",
                    buildAuditDetails(effective, format.name(), dataset.rows().size()));
            throw new IllegalStateException("Failed to generate " + format + " report", ex);
        }

        auditService.record(principal.userId(), principal.username(), "REPORT_EXPORTED",
                "REPORT", effective.category().name(), sourceIp, "SUCCESS",
                buildAuditDetails(effective, format.name(), dataset.rows().size()));

        return new ExportedReport(
                filename,
                format == ReportDtos.ExportFormat.CSV
                        ? "text/csv; charset=UTF-8"
                        : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                baos.toByteArray());
    }

    ReportDtos.ReportFilter validateAndScopeFilter(PcWatchPrincipal principal, ReportDtos.ReportFilter raw) {
        if (raw.category() == null) {
            throw new IllegalArgumentException("Report category is required");
        }
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        LocalDate from = raw.fromDate() != null ? raw.fromDate() : today.minusDays(7);
        LocalDate to = raw.toDate() != null ? raw.toDate() : today;
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("toDate must be on or after fromDate");
        }
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        if (days > MAX_RANGE_DAYS) {
            throw new IllegalArgumentException("Date range cannot exceed " + MAX_RANGE_DAYS + " days");
        }

        String tz = (raw.timezone() == null || raw.timezone().isBlank()) ? "UTC" : raw.timezone().trim();
        try {
            ZoneId.of(tz);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid IANA timezone: " + tz);
        }

        UUID scopedDept = raw.departmentId();
        if (principal.isDepartmentScopedOnly()) {
            if (raw.departmentId() != null) {
                departmentAccessGuard.assertCanAccessDepartment(principal, raw.departmentId());
            }
            scopedDept = principal.departmentId();
        }

        return new ReportDtos.ReportFilter(
                raw.category(),
                from,
                to,
                scopedDept,
                raw.locationId(),
                raw.pcId(),
                raw.osFamily(),
                raw.agentStatus(),
                raw.networkStatus(),
                raw.overallStatus(),
                raw.commandStatus(),
                tz);
    }

    private static Map<String, Object> buildAuditDetails(ReportDtos.ReportFilter f, String format, int rowCount) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("category", f.category().name());
        d.put("format", format);
        d.put("fromDate", f.fromDate().toString());
        d.put("toDate", f.toDate().toString());
        d.put("departmentId", f.departmentId() != null ? f.departmentId().toString() : null);
        d.put("locationId", f.locationId() != null ? f.locationId().toString() : null);
        d.put("timezone", f.timezone());
        d.put("recordCount", rowCount);
        return d;
    }

    public record ExportedReport(String filename, String contentType, byte[] bytes) {
    }
}

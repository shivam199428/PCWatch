package com.pcwatch.backend.report;

import com.pcwatch.backend.auth.PcWatchPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/reports")
@PreAuthorize("hasAuthority('PERM_VIEW_REPORTS')")
@Tag(name = "Reports", description = "Bounded report previews and secure CSV/XLSX exports")
public class ReportController {

    private final ReportService reportService;

    public ReportController(ReportService reportService) {
        this.reportService = reportService;
    }

    @GetMapping("/metadata")
    @Operation(summary = "List supported report categories, limits, and date-range support")
    public List<ReportDtos.ReportCategoryMeta> metadata() {
        return reportService.listCategories();
    }

    @GetMapping("/preview")
    @Operation(summary = "Preview up to 100 rows of a report category")
    public ReportDtos.ReportPreviewResponse preview(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam ReportDtos.ReportCategory category,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) UUID locationId,
            @RequestParam(required = false) UUID pcId,
            @RequestParam(required = false) String osFamily,
            @RequestParam(required = false) String agentStatus,
            @RequestParam(required = false) String networkStatus,
            @RequestParam(required = false) String overallStatus,
            @RequestParam(required = false) String commandStatus,
            @RequestParam(required = false, defaultValue = "UTC") String timezone,
            HttpServletRequest httpRequest) {
        var filter = new ReportDtos.ReportFilter(
                category, fromDate, toDate, departmentId, locationId, pcId,
                osFamily, agentStatus, networkStatus, overallStatus, commandStatus, timezone);
        return reportService.previewReport(principal, filter, resolveClientIp(httpRequest));
    }

    @GetMapping("/export")
    @Operation(summary = "Export a report as UTF-8 CSV or streaming SXSSF XLSX")
    public ResponseEntity<byte[]> export(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam ReportDtos.ReportCategory category,
            @RequestParam(defaultValue = "CSV") ReportDtos.ExportFormat format,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) UUID locationId,
            @RequestParam(required = false) UUID pcId,
            @RequestParam(required = false) String osFamily,
            @RequestParam(required = false) String agentStatus,
            @RequestParam(required = false) String networkStatus,
            @RequestParam(required = false) String overallStatus,
            @RequestParam(required = false) String commandStatus,
            @RequestParam(required = false, defaultValue = "UTC") String timezone,
            HttpServletRequest httpRequest) {
        var filter = new ReportDtos.ReportFilter(
                category, fromDate, toDate, departmentId, locationId, pcId,
                osFamily, agentStatus, networkStatus, overallStatus, commandStatus, timezone);
        ReportService.ExportedReport exported = reportService.exportReport(
                principal, filter, format, resolveClientIp(httpRequest));

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(exported.contentType()));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(exported.filename(), StandardCharsets.UTF_8)
                .build());
        headers.setCacheControl(CacheControl.noStore().mustRevalidate().cachePrivate());
        headers.setPragma("no-cache");
        headers.set("X-Content-Type-Options", "nosniff");

        return ResponseEntity.ok().headers(headers).body(exported.bytes());
    }

    private static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}

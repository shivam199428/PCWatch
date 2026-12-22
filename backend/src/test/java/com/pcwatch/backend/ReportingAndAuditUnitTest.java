package com.pcwatch.backend;

import com.pcwatch.backend.audit.AuditQueryService;
import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.auth.Permission;
import com.pcwatch.backend.auth.RoleName;
import com.pcwatch.backend.report.CsvExportService;
import com.pcwatch.backend.report.ReportDtos;
import com.pcwatch.backend.report.ReportRepository;
import com.pcwatch.backend.report.ReportService;
import com.pcwatch.backend.report.SpreadsheetSanitizer;
import com.pcwatch.backend.report.XlsxExportService;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class ReportingAndAuditUnitTest {

    @Test
    void csvAndXlsxNeutralizeFormulaInjectionAndParseCleanly() throws Exception {
        CsvExportService csvSvc = new CsvExportService();
        XlsxExportService xlsxSvc = new XlsxExportService();

        List<String> cols = List.of("Hostname", "Notes", "Availability (%)");
        List<List<Object>> rows = List.of(
                List.of("=CMD|'/C calc'!A0", "Comma, \"Quote\"\nNewline", 99.5),
                List.of("+1+1", " @SUM(A1:A2)", "N/A"),
                List.of("-2+3", "\tTAB\rCR", 100L)
        );

        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        csvSvc.writeCsv(csvOut, cols, rows);
        String csv = csvOut.toString(StandardCharsets.UTF_8);

        assertThat(csv).contains("'=CMD|'/C calc'!A0");
        assertThat(csv).contains("'+1+1");
        assertThat(csv).contains("'-2+3");
        assertThat(csv).contains("' @SUM(A1:A2)");
        assertThat(csv).contains("\"'\\tTAB\\rCR\"".replace("\\t", "\t").replace("\\r", "\r"));
        assertThat(csv).contains("\"Comma, \"\"Quote\"\"\nNewline\"");

        ByteArrayOutputStream xlsxOut = new ByteArrayOutputStream();
        var filter = new ReportDtos.ReportFilter(
                ReportDtos.ReportCategory.AVAILABILITY,
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 22),
                null, null, null, null, null, null, null, null, "UTC");
        xlsxSvc.writeXlsx(xlsxOut, ReportDtos.ReportCategory.AVAILABILITY, filter, Instant.now(), cols, rows);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsxOut.toByteArray()))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            assertThat(wb.getSheetName(0)).isEqualTo("Summary");
            assertThat(wb.getSheetName(1)).isEqualTo("availability");

            var sheet = wb.getSheet("availability");
            var cell0 = sheet.getRow(1).getCell(0);
            assertThat(cell0.getCellType()).isEqualTo(CellType.STRING);
            assertThat(cell0.getStringCellValue()).isEqualTo("'=CMD|'/C calc'!A0");

            var pctCell = sheet.getRow(1).getCell(2);
            assertThat(pctCell.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(pctCell.getNumericCellValue()).isEqualTo(99.5);
        }
    }

    @Test
    void filenameSanitizerAndFilterValidationEnforceLimitsAndDepartmentIsolation() {
        assertThat(SpreadsheetSanitizer.safeFilename("../../etc/passwd?a=1")).isEqualTo(".._.._etc_passwd_a_1");

        Clock clock = Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC);
        ReportService service = new ReportService(
                mock(ReportRepository.class),
                new CsvExportService(),
                new XlsxExportService(),
                new DepartmentAccessGuard(),
                mock(com.pcwatch.backend.audit.AuditService.class),
                clock);

        UUID deptA = UUID.randomUUID();
        UUID deptB = UUID.randomUUID();
        var deptAdmin = new PcWatchPrincipal(
                UUID.randomUUID(), "deptadmin", deptA,
                Set.of(RoleName.DEPARTMENT_ADMIN),
                Set.of(Permission.VIEW_REPORTS, Permission.VIEW_PCS),
                false);

        // Cross-department request must fail with AccessDeniedException
        var crossDeptFilter = new ReportDtos.ReportFilter(
                ReportDtos.ReportCategory.INVENTORY, null, null, deptB,
                null, null, null, null, null, null, null, "UTC");
        assertThatThrownBy(() -> service.previewReport(deptAdmin, crossDeptFilter, "127.0.0.1"))
                .isInstanceOf(AccessDeniedException.class);

        // Inverted date range and > 366 days must fail
        var inverted = new ReportDtos.ReportFilter(
                ReportDtos.ReportCategory.AVAILABILITY,
                LocalDate.of(2026, 12, 22), LocalDate.of(2026, 12, 1),
                null, null, null, null, null, null, null, null, "UTC");
        assertThatThrownBy(() -> service.previewReport(deptAdmin, inverted, "127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class);

        var tooLong = new ReportDtos.ReportFilter(
                ReportDtos.ReportCategory.AVAILABILITY,
                LocalDate.of(2025, 1, 1), LocalDate.of(2026, 12, 22),
                null, null, null, null, null, null, null, null, "UTC");
        assertThatThrownBy(() -> service.previewReport(deptAdmin, tooLong, "127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class);

        // Invalid timezone
        var badTz = new ReportDtos.ReportFilter(
                ReportDtos.ReportCategory.INVENTORY,
                null, null, null, null, null, null, null, null, null, null, "Mars/Olympus");
        assertThatThrownBy(() -> service.previewReport(deptAdmin, badTz, "127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void auditQueryServiceRedactsSensitiveFieldsInDetailsJson() {
        AuditQueryService q = new AuditQueryService(mock(JdbcTemplate.class));
        String raw = "{\"username\":\"alice\",\"password\":\"Secret123\",\"refreshToken\":\"tok\",\"nested\":{\"totpSecret\":\"BASE32\"}}";
        String sanitized = q.sanitizeDetailsJson(raw);
        assertThat(sanitized).contains("\"username\":\"alice\"");
        assertThat(sanitized).doesNotContain("Secret123");
        assertThat(sanitized).doesNotContain("tok");
        assertThat(sanitized).doesNotContain("BASE32");
        assertThat(sanitized).contains("[REDACTED]");
    }
}

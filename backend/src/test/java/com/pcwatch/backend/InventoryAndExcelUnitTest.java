package com.pcwatch.backend;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.auth.RoleName;
import com.pcwatch.backend.auth.RolePermissionMatrix;
import com.pcwatch.backend.common.exception.ConflictException;
import com.pcwatch.backend.excelimport.ExcelParserService;
import com.pcwatch.backend.excelimport.ImportDtos;
import com.pcwatch.backend.excelimport.PcImportService;
import com.pcwatch.backend.inventory.InventoryValidation;
import com.pcwatch.backend.inventory.OsFamily;
import com.pcwatch.backend.inventory.PcDtos;
import com.pcwatch.backend.inventory.PcInventoryRepository;
import com.pcwatch.backend.inventory.PcInventoryService;
import com.pcwatch.backend.inventory.RegistrationSource;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryAndExcelUnitTest {

    private static final Instant FIXED_TIME = Instant.parse("2026-12-18T14:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_TIME, ZoneOffset.UTC);

    @Test
    void inventoryValidationHandlesIpv4MacAndOsFamily() {
        assertThat(InventoryValidation.isValidIpv4("10.208.22.23")).isTrue();
        assertThat(InventoryValidation.isValidIpv4("999.1.1.1")).isFalse();
        assertThat(InventoryValidation.isValidMac("00-1A-2B-3C-4D-5E")).isTrue();
        assertThat(InventoryValidation.normalizeMac("00-1A-2B-3C-4D-5E")).isEqualTo("00:1a:2b:3c:4d:5e");
        assertThat(InventoryValidation.isValidMac("invalid-mac")).isFalse();
        assertThat(InventoryValidation.parseOsFamily("Windows 11 Pro")).isEqualTo(OsFamily.WINDOWS);
        assertThat(InventoryValidation.parseOsFamily("Ubuntu 24.04")).isEqualTo(OsFamily.LINUX);
    }

    @Test
    void excelParserValidatesXlsxMappingMagicBytesAndLimits() throws Exception {
        ExcelParserService parser = new ExcelParserService();

        // 1. Valid XLSX with custom column mapping and empty row skipped
        byte[] xlsxBytes = buildWorkbook(List.of(
                List.of("Workstation IP", "PC Host", "Tag", "OS"),
                List.of(" 10.208.10.1 ", "LAB1-PC1", "EGOV-001", "Windows 11"),
                List.of("", "", "", ""),
                List.of("10.208.10.2", "LAB1-PC2", "EGOV-002", "Linux")
        ));

        var parsed = parser.parse("inventory.xlsx", xlsxBytes, Map.of(
                "ipAddress", "Workstation IP",
                "hostname", "PC Host",
                "assetNumber", "Tag"
        ));
        assertThat(parsed).hasSize(2);
        assertThat(parsed.getFirst().rowNumber()).isEqualTo(2);
        assertThat(parsed.getFirst().fields()).containsEntry("ipAddress", "10.208.10.1");
        assertThat(parsed.get(1).rowNumber()).isEqualTo(4);

        // 2. Reject spoofed .xlsx magic bytes
        assertThatThrownBy(() -> parser.parse("fake.xlsx", "not-a-zip".getBytes(StandardCharsets.UTF_8), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("signature");

        // 3. Reject unsupported macro-enabled .xlsm
        assertThatThrownBy(() -> parser.parse("macros.xlsm", xlsxBytes, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported");

        // 4. Reject missing required IP column
        byte[] noIpXlsx = buildWorkbook(List.of(List.of("Hostname", "Asset"), List.of("PC-1", "A-1")));
        assertThatThrownBy(() -> parser.parse("noip.xlsx", noIpXlsx, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ipAddress");
    }

    @Test
    void inventoryServiceEnforcesCollisionsDepartmentIsolationAndAuditing() {
        PcInventoryRepository repo = mock(PcInventoryRepository.class);
        AuditService audit = mock(AuditService.class);
        PcInventoryService service = new PcInventoryService(repo, new DepartmentAccessGuard(), audit, FIXED_CLOCK);

        UUID deptA = UUID.randomUUID();
        UUID deptB = UUID.randomUUID();
        PcWatchPrincipal deptAdminA = new PcWatchPrincipal(
                UUID.randomUUID(), "dept_a", deptA,
                Set.of(RoleName.DEPARTMENT_ADMIN),
                RolePermissionMatrix.permissionsFor(Set.of(RoleName.DEPARTMENT_ADMIN)), false);

        // Cross-department read blocked
        UUID pcInDeptB = UUID.randomUUID();
        when(repo.findById(pcInDeptB)).thenReturn(Optional.of(new PcDtos.PcDetailDto(
                pcInDeptB, "AST-B", null, null, null, "PC-B", "10.0.0.5", null,
                OsFamily.WINDOWS, null, null, deptB, "DEPTB", null, null, null,
                RegistrationSource.MANUAL, false, false, null, true, null, null, null, FIXED_TIME, FIXED_TIME)));

        assertThatThrownBy(() -> service.getPc(deptAdminA, pcInDeptB))
                .isInstanceOf(AccessDeniedException.class);

        // Duplicate asset number rejected with 409 Conflict
        when(repo.departmentExists(deptA)).thenReturn(true);
        when(repo.existsByAssetNumber("AST-DUP", null)).thenReturn(true);
        var dupReq = new PcDtos.CreatePcRequest("PC-1", "10.0.0.10", null, "AST-DUP", null,
                null, null, OsFamily.WINDOWS, null, null, deptA, null, null, false, null, null);
        assertThatThrownBy(() -> service.createPc(deptAdminA, dupReq, "127.0.0.1"))
                .isInstanceOf(ConflictException.class);

        // IP collision flags ipConflict=true and inserts without silent merge
        when(repo.existsByAssetNumber("AST-NEW", null)).thenReturn(false);
        when(repo.existsActiveIp("10.0.0.10", null)).thenReturn(true);
        when(repo.findById(any())).thenAnswer(inv -> Optional.of(new PcDtos.PcDetailDto(
                inv.getArgument(0), "AST-NEW", null, null, null, "PC-1", "10.0.0.10", null,
                OsFamily.WINDOWS, null, null, deptA, "DEPTA", null, null, null,
                RegistrationSource.MANUAL, true, false, null, true, null, null, null, FIXED_TIME, FIXED_TIME)));

        var okReq = new PcDtos.CreatePcRequest("PC-1", "10.0.0.10", null, "AST-NEW", null,
                null, null, OsFamily.WINDOWS, null, null, deptA, null, null, false, null, null);
        PcDtos.PcDetailDto created = service.createPc(deptAdminA, okReq, "127.0.0.1");
        assertThat(created.ipConflict()).isTrue();
        verify(repo).insertPc(any(), eq("AST-NEW"), any(), any(), any(), eq("PC-1"), eq("10.0.0.10"),
                any(), eq(OsFamily.WINDOWS), any(), any(), eq(deptA), any(), any(),
                eq(RegistrationSource.MANUAL), eq(true), anyBoolean(), any(), any(), any(), eq(FIXED_TIME));
        verify(audit).record(any(), eq("dept_a"), eq("PC_CREATED"), eq("PC"), any(), any(), eq("SUCCESS"), any());
    }

    @Test
    void importPreviewDetectsWithinFileDuplicatesInvalidFieldsAndConflicts() {
        ExcelParserService parser = new ExcelParserService();
        PcInventoryRepository repo = mock(PcInventoryRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AuditService audit = mock(AuditService.class);
        PcImportService importService = new PcImportService(parser, repo, jdbc, audit, FIXED_CLOCK);

        UUID deptA = UUID.randomUUID();
        UUID deptB = UUID.randomUUID();
        when(repo.findDepartmentIdByCode("DEPTA")).thenReturn(Optional.of(deptA));
        when(repo.findDepartmentIdByCode("DEPTB")).thenReturn(Optional.of(deptB));
        when(repo.existsByAssetNumber("EXISTING-TAG", null)).thenReturn(true);

        String csv = String.join("\n",
                "ip_address,hostname,mac_address,asset_number,department,os",
                "10.208.1.10,PC-VALID,00:11:22:33:44:55,NEW-TAG,DEPTA,WINDOWS",
                "999.999.1.1,PC-BADIP,,TAG-2,DEPTA,WINDOWS",
                "10.208.1.10,PC-DUPIP,,TAG-3,DEPTA,WINDOWS",
                "10.208.1.11,PC-BADMAC,not-mac,TAG-4,DEPTA,WINDOWS",
                "10.208.1.12,PC-CONFLICT,,EXISTING-TAG,DEPTA,WINDOWS",
                "10.208.1.13,PC-OTHERDEPT,,TAG-6,DEPTB,WINDOWS"
        );

        PcWatchPrincipal deptAdminA = new PcWatchPrincipal(
                UUID.randomUUID(), "dept_a", deptA,
                Set.of(RoleName.DEPARTMENT_ADMIN),
                RolePermissionMatrix.permissionsFor(Set.of(RoleName.DEPARTMENT_ADMIN)), false);

        ImportDtos.ImportPreviewResponse res = importService.preview(
                deptAdminA, "pcs.csv", csv.getBytes(StandardCharsets.UTF_8), null, "127.0.0.1");

        assertThat(res.totalRows()).isEqualTo(6);
        assertThat(res.validCount()).isEqualTo(1);
        assertThat(res.errorCount()).isEqualTo(5);
        assertThat(res.errors()).extracting(ImportDtos.ImportRowError::errorCode)
                .containsExactly("INVALID_IP", "DUPLICATE_IN_FILE", "INVALID_MAC", "EXISTING_CONFLICT", "FORBIDDEN_DEPARTMENT");
    }

    private static byte[] buildWorkbook(List<List<String>> rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet("PCs");
            for (int r = 0; r < rows.size(); r++) {
                XSSFRow row = sheet.createRow(r);
                List<String> cols = rows.get(r);
                for (int c = 0; c < cols.size(); c++) {
                    row.createCell(c).setCellValue(cols.get(c));
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }
}

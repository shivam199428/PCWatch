package com.pcwatch.backend.excelimport;

import com.pcwatch.backend.auth.PcWatchPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin/pcs/import")
public class PcImportController {

    private final PcImportService importService;
    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    public PcImportController(PcImportService importService) {
        this.importService = importService;
    }

    @PostMapping(value = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('PERM_REGISTER_PCS')")
    public ImportDtos.ImportPreviewResponse preview(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "columnMapping", required = false) String columnMappingJson,
            HttpServletRequest httpRequest) throws IOException {
        Map<String, String> columnMapping = (columnMappingJson != null && !columnMappingJson.isBlank())
                ? objectMapper.readValue(columnMappingJson, new TypeReference<>() {})
                : null;
        return importService.preview(
                principal, file.getOriginalFilename(), file.getBytes(), columnMapping, httpRequest.getRemoteAddr());
    }

    @PostMapping("/commit")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PERM_REGISTER_PCS')")
    public ImportDtos.ImportCommitResponse commit(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @Valid @RequestBody ImportDtos.ImportCommitRequest request,
            HttpServletRequest httpRequest) {
        return importService.commit(principal, request, httpRequest.getRemoteAddr());
    }

    @GetMapping("/history")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    public List<ImportDtos.ImportHistoryDto> history(@AuthenticationPrincipal PcWatchPrincipal principal) {
        return importService.listHistory(principal);
    }
}

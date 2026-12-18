package com.pcwatch.backend.inventory;

import com.pcwatch.backend.auth.PcWatchPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
public class PcInventoryController {

    private final PcInventoryService inventoryService;

    public PcInventoryController(PcInventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @GetMapping("/pcs")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    public PcDtos.PagedResponse<PcDtos.PcSummaryDto> listPcs(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) UUID locationId,
            @RequestParam(required = false) OsFamily osFamily,
            @RequestParam(required = false) Boolean active,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "updatedAt") String sortField,
            @RequestParam(defaultValue = "desc") String sortDir) {
        return inventoryService.listPcs(
                principal, search, departmentId, locationId, osFamily, active, page, size, sortField, sortDir);
    }

    @GetMapping("/pcs/{pcId}")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    public PcDtos.PcDetailDto getPc(@AuthenticationPrincipal PcWatchPrincipal principal,
                                    @PathVariable UUID pcId) {
        return inventoryService.getPc(principal, pcId);
    }

    @GetMapping("/pcs/stats")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    public PcDtos.PcStatsDto getStats(@AuthenticationPrincipal PcWatchPrincipal principal,
                                      @RequestParam(required = false) UUID departmentId) {
        return inventoryService.getStats(principal, departmentId);
    }

    @PostMapping("/pcs")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PERM_REGISTER_PCS')")
    public PcDtos.PcDetailDto createPc(@AuthenticationPrincipal PcWatchPrincipal principal,
                                       @Valid @RequestBody PcDtos.CreatePcRequest request,
                                       HttpServletRequest httpRequest) {
        return inventoryService.createPc(principal, request, httpRequest.getRemoteAddr());
    }

    @PatchMapping("/pcs/{pcId}")
    @PreAuthorize("hasAuthority('PERM_REGISTER_PCS')")
    public PcDtos.PcDetailDto updatePc(@AuthenticationPrincipal PcWatchPrincipal principal,
                                       @PathVariable UUID pcId,
                                       @Valid @RequestBody PcDtos.UpdatePcRequest request,
                                       HttpServletRequest httpRequest) {
        return inventoryService.updatePc(principal, pcId, request, httpRequest.getRemoteAddr());
    }

    @GetMapping("/departments")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    public List<PcDtos.DepartmentDto> listDepartments() {
        return inventoryService.listDepartments();
    }

    @PostMapping("/departments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PERM_MANAGE_AGENTS')")
    public PcDtos.DepartmentDto createDepartment(@AuthenticationPrincipal PcWatchPrincipal principal,
                                                 @Valid @RequestBody PcDtos.CreateDepartmentRequest request,
                                                 HttpServletRequest httpRequest) {
        return inventoryService.createDepartment(principal, request, httpRequest.getRemoteAddr());
    }

    @GetMapping("/locations")
    @PreAuthorize("hasAuthority('PERM_VIEW_PCS')")
    public List<PcDtos.LocationDto> listLocations() {
        return inventoryService.listLocations();
    }

    @PostMapping("/locations")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PERM_MANAGE_AGENTS')")
    public PcDtos.LocationDto createLocation(@AuthenticationPrincipal PcWatchPrincipal principal,
                                             @Valid @RequestBody PcDtos.CreateLocationRequest request,
                                             HttpServletRequest httpRequest) {
        return inventoryService.createLocation(principal, request, httpRequest.getRemoteAddr());
    }
}

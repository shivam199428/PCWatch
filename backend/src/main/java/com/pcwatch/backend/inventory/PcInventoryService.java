package com.pcwatch.backend.inventory;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.common.exception.ConflictException;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class PcInventoryService {

    private final PcInventoryRepository repository;
    private final DepartmentAccessGuard departmentAccessGuard;
    private final AuditService auditService;
    private final Clock clock;

    public PcInventoryService(PcInventoryRepository repository,
                              DepartmentAccessGuard departmentAccessGuard,
                              AuditService auditService,
                              Clock clock) {
        this.repository = repository;
        this.departmentAccessGuard = departmentAccessGuard;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PcDtos.PagedResponse<PcDtos.PcSummaryDto> listPcs(PcWatchPrincipal principal,
                                                             String search,
                                                             UUID departmentId,
                                                             UUID locationId,
                                                             OsFamily osFamily,
                                                             Boolean active,
                                                             int page,
                                                             int size,
                                                             String sortField,
                                                             String sortDir) {
        UUID effectiveDept = departmentId;
        if (principal.isDepartmentScopedOnly()) {
            if (departmentId != null && !Objects.equals(departmentId, principal.departmentId())) {
                departmentAccessGuard.assertCanAccessDepartment(principal, departmentId);
            }
            effectiveDept = principal.departmentId();
        }
        return repository.search(search, effectiveDept, locationId, osFamily, active, page, size, sortField, sortDir);
    }

    @Transactional(readOnly = true)
    public PcDtos.PcDetailDto getPc(PcWatchPrincipal principal, UUID pcId) {
        PcDtos.PcDetailDto pc = repository.findById(pcId)
                .orElseThrow(() -> new ResourceNotFoundException("PC not found"));
        departmentAccessGuard.assertCanAccessDepartment(principal, pc.departmentId());
        return pc;
    }

    @Transactional(readOnly = true)
    public PcDtos.PcStatsDto getStats(PcWatchPrincipal principal, UUID departmentId) {
        UUID effectiveDept = departmentId;
        if (principal.isDepartmentScopedOnly()) {
            if (departmentId != null && !Objects.equals(departmentId, principal.departmentId())) {
                departmentAccessGuard.assertCanAccessDepartment(principal, departmentId);
            }
            effectiveDept = principal.departmentId();
        }
        return repository.getStats(effectiveDept);
    }

    @Transactional
    public PcDtos.PcDetailDto createPc(PcWatchPrincipal principal,
                                       PcDtos.CreatePcRequest request,
                                       String sourceIp) {
        UUID targetDept = principal.isDepartmentScopedOnly()
                ? principal.departmentId()
                : request.departmentId();
        if (principal.isDepartmentScopedOnly() && request.departmentId() != null
                && !Objects.equals(request.departmentId(), principal.departmentId())) {
            departmentAccessGuard.assertCanAccessDepartment(principal, request.departmentId());
        }

        String hostname = InventoryValidation.trimToNull(request.hostname());
        String ipAddress = InventoryValidation.trimToNull(request.ipAddress());
        String macAddress = InventoryValidation.normalizeMac(request.macAddress());
        String assetNumber = InventoryValidation.trimToNull(request.assetNumber());
        String serialNumber = InventoryValidation.trimToNull(request.serialNumber());

        if (hostname == null && ipAddress == null && assetNumber == null) {
            throw new IllegalArgumentException("At least one of hostname, ipAddress, or assetNumber is required");
        }
        if (ipAddress != null && !InventoryValidation.isValidIpv4(ipAddress)) {
            throw new IllegalArgumentException("ipAddress must be a valid IPv4 address");
        }
        if (request.macAddress() != null && !request.macAddress().isBlank()
                && !InventoryValidation.isValidMac(request.macAddress())) {
            throw new IllegalArgumentException("macAddress must be a valid MAC address");
        }
        if (targetDept != null && !repository.departmentExists(targetDept)) {
            throw new IllegalArgumentException("Department does not exist");
        }
        if (request.locationId() != null && !repository.locationExists(request.locationId())) {
            throw new IllegalArgumentException("Location does not exist");
        }
        if (repository.existsByAssetNumber(assetNumber, null)) {
            throw new ConflictException("Asset number already exists");
        }
        if (repository.existsBySerialNumber(serialNumber, null)) {
            throw new ConflictException("Serial number already exists");
        }

        boolean ipConflict = ipAddress != null && repository.existsActiveIp(ipAddress, null);
        UUID pcId = UUID.randomUUID();
        Instant now = Instant.now(clock);

        repository.insertPc(
                pcId,
                assetNumber,
                serialNumber,
                InventoryValidation.trimToNull(request.manufacturer()),
                InventoryValidation.trimToNull(request.model()),
                hostname,
                ipAddress,
                macAddress,
                request.osFamily(),
                InventoryValidation.trimToNull(request.osName()),
                InventoryValidation.trimToNull(request.osVersion()),
                targetDept,
                request.locationId(),
                InventoryValidation.trimToNull(request.assignedUser()),
                RegistrationSource.MANUAL,
                ipConflict,
                Boolean.TRUE.equals(request.excludedFromPowerMgmt()),
                InventoryValidation.trimToNull(request.exclusionReason()),
                InventoryValidation.trimToNull(request.remarks()),
                principal.userId(),
                now);

        auditService.record(principal.userId(), principal.username(), "PC_CREATED", "PC", pcId.toString(),
                sourceIp, "SUCCESS", Map.of("hostname", String.valueOf(hostname), "ipConflict", ipConflict));

        return repository.findById(pcId).orElseThrow();
    }

    @Transactional
    public PcDtos.PcDetailDto updatePc(PcWatchPrincipal principal,
                                       UUID pcId,
                                       PcDtos.UpdatePcRequest request,
                                       String sourceIp) {
        PcDtos.PcDetailDto existing = repository.findById(pcId)
                .orElseThrow(() -> new ResourceNotFoundException("PC not found"));
        departmentAccessGuard.assertCanAccessDepartment(principal, existing.departmentId());

        UUID newDept = request.departmentId() != null ? request.departmentId() : existing.departmentId();
        if (principal.isDepartmentScopedOnly() && !Objects.equals(newDept, principal.departmentId())) {
            departmentAccessGuard.assertCanAccessDepartment(principal, newDept);
        }
        if (newDept != null && !repository.departmentExists(newDept)) {
            throw new IllegalArgumentException("Department does not exist");
        }

        UUID newLoc = request.locationId() != null ? request.locationId() : existing.locationId();
        if (newLoc != null && !repository.locationExists(newLoc)) {
            throw new IllegalArgumentException("Location does not exist");
        }

        String assetNumber = request.assetNumber() != null ? InventoryValidation.trimToNull(request.assetNumber()) : existing.assetNumber();
        String serialNumber = request.serialNumber() != null ? InventoryValidation.trimToNull(request.serialNumber()) : existing.serialNumber();
        String ipAddress = request.ipAddress() != null ? InventoryValidation.trimToNull(request.ipAddress()) : existing.ipAddress();
        String macAddress = request.macAddress() != null ? InventoryValidation.normalizeMac(request.macAddress()) : existing.macAddress();

        if (ipAddress != null && !InventoryValidation.isValidIpv4(ipAddress)) {
            throw new IllegalArgumentException("ipAddress must be a valid IPv4 address");
        }
        if (request.macAddress() != null && !request.macAddress().isBlank()
                && !InventoryValidation.isValidMac(request.macAddress())) {
            throw new IllegalArgumentException("macAddress must be a valid MAC address");
        }
        if (repository.existsByAssetNumber(assetNumber, pcId)) {
            throw new ConflictException("Asset number already exists");
        }
        if (repository.existsBySerialNumber(serialNumber, pcId)) {
            throw new ConflictException("Serial number already exists");
        }

        boolean newActive = request.active() != null ? request.active() : existing.active();
        boolean ipConflict = newActive && ipAddress != null && repository.existsActiveIp(ipAddress, pcId);
        Instant now = Instant.now(clock);

        repository.updatePc(
                pcId,
                assetNumber,
                serialNumber,
                request.manufacturer() != null ? InventoryValidation.trimToNull(request.manufacturer()) : existing.manufacturer(),
                request.model() != null ? InventoryValidation.trimToNull(request.model()) : existing.model(),
                request.hostname() != null ? InventoryValidation.trimToNull(request.hostname()) : existing.hostname(),
                ipAddress,
                macAddress,
                request.osFamily() != null ? request.osFamily() : existing.osFamily(),
                request.osName() != null ? InventoryValidation.trimToNull(request.osName()) : existing.osName(),
                request.osVersion() != null ? InventoryValidation.trimToNull(request.osVersion()) : existing.osVersion(),
                newDept,
                newLoc,
                request.assignedUser() != null ? InventoryValidation.trimToNull(request.assignedUser()) : existing.assignedUser(),
                ipConflict,
                request.excludedFromPowerMgmt() != null ? request.excludedFromPowerMgmt() : existing.excludedFromPowerMgmt(),
                request.exclusionReason() != null ? InventoryValidation.trimToNull(request.exclusionReason()) : existing.exclusionReason(),
                newActive,
                request.remarks() != null ? InventoryValidation.trimToNull(request.remarks()) : existing.remarks(),
                principal.userId(),
                now);

        if (!Objects.equals(existing.departmentId(), newDept)) {
            auditService.record(principal.userId(), principal.username(), "PC_DEPARTMENT_CHANGED", "PC", pcId.toString(),
                    sourceIp, "SUCCESS", Map.of("newDepartmentId", String.valueOf(newDept)));
        }
        if (existing.active() != newActive) {
            auditService.record(principal.userId(), principal.username(),
                    newActive ? "PC_REACTIVATED" : "PC_DEACTIVATED", "PC", pcId.toString(),
                    sourceIp, "SUCCESS", null);
        } else {
            auditService.record(principal.userId(), principal.username(), "PC_UPDATED", "PC", pcId.toString(),
                    sourceIp, "SUCCESS", null);
        }

        return repository.findById(pcId).orElseThrow();
    }

    @Transactional(readOnly = true)
    public List<PcDtos.DepartmentDto> listDepartments() {
        return repository.listDepartments();
    }

    @Transactional
    public PcDtos.DepartmentDto createDepartment(PcWatchPrincipal principal,
                                                 PcDtos.CreateDepartmentRequest req,
                                                 String sourceIp) {
        String code = req.code().trim().toUpperCase();
        if (repository.findDepartmentIdByCode(code).isPresent()) {
            throw new ConflictException("Department code already exists");
        }
        UUID id = UUID.randomUUID();
        Instant now = Instant.now(clock);
        repository.insertDepartment(id, code, req.name().trim(), now);
        auditService.record(principal.userId(), principal.username(), "DEPARTMENT_CREATED", "DEPARTMENT", id.toString(),
                sourceIp, "SUCCESS", Map.of("code", code));
        return new PcDtos.DepartmentDto(id, code, req.name().trim(), now);
    }

    @Transactional(readOnly = true)
    public List<PcDtos.LocationDto> listLocations() {
        return repository.listLocations();
    }

    @Transactional
    public PcDtos.LocationDto createLocation(PcWatchPrincipal principal,
                                             PcDtos.CreateLocationRequest req,
                                             String sourceIp) {
        String code = req.code().trim().toUpperCase();
        if (repository.findLocationIdByCode(code).isPresent()) {
            throw new ConflictException("Location code already exists");
        }
        UUID id = UUID.randomUUID();
        Instant now = Instant.now(clock);
        String tz = req.timezone() != null && !req.timezone().isBlank() ? req.timezone().trim() : "Asia/Kolkata";
        repository.insertLocation(id, code, req.name().trim(), tz, now);
        auditService.record(principal.userId(), principal.username(), "LOCATION_CREATED", "LOCATION", id.toString(),
                sourceIp, "SUCCESS", Map.of("code", code));
        return new PcDtos.LocationDto(id, code, req.name().trim(), tz, now);
    }
}

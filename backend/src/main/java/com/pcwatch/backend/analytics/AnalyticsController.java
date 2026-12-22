package com.pcwatch.backend.analytics;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import com.pcwatch.backend.inventory.PcInventoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
@Tag(name = "Uptime & After-Hours Analytics", description = "Working schedules, holidays, daily aggregates, and after-hours analytics APIs")
public class AnalyticsController {

    private final AnalyticsRepository analyticsRepository;
    private final DailyAggregationService aggregationService;
    private final DepartmentAccessGuard departmentAccessGuard;
    private final PcInventoryService inventoryService;
    private final AuditService auditService;
    private final Clock clock;

    public AnalyticsController(AnalyticsRepository analyticsRepository,
                               DailyAggregationService aggregationService,
                               DepartmentAccessGuard departmentAccessGuard,
                               PcInventoryService inventoryService,
                               AuditService auditService,
                               Clock clock) {
        this.analyticsRepository = analyticsRepository;
        this.aggregationService = aggregationService;
        this.departmentAccessGuard = departmentAccessGuard;
        this.inventoryService = inventoryService;
        this.auditService = auditService;
        this.clock = clock;
    }

    // ---- Working Schedules ----

    @GetMapping("/schedules")
    @PreAuthorize("hasAuthority('PERM_VIEW_REPORTS')")
    @Operation(summary = "List configured working schedules")
    public List<AnalyticsDtos.OfficeScheduleDto> listSchedules() {
        return analyticsRepository.listSchedules();
    }

    @PostMapping("/schedules")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SCHEDULES')")
    @Operation(summary = "Create a working schedule with IANA timezone and department/location scope")
    public ResponseEntity<Map<String, UUID>> createSchedule(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @Valid @RequestBody AnalyticsDtos.CreateScheduleRequest request,
            HttpServletRequest httpRequest) {
        try {
            ZoneId.of(request.timezone().trim());
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid IANA timezone: " + request.timezone());
        }
        if (request.effectiveTo() != null && request.effectiveTo().isBefore(request.effectiveFrom())) {
            throw new IllegalArgumentException("effectiveTo must not precede effectiveFrom");
        }
        UUID id = analyticsRepository.insertSchedule(request, principal.userId());
        auditService.record(principal.userId(), principal.username(), "SCHEDULE_CREATED",
                "OFFICE_SCHEDULE", id.toString(), httpRequest.getRemoteAddr(), "SUCCESS",
                Map.of("name", request.name(), "timezone", request.timezone()));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("scheduleId", id));
    }

    @DeleteMapping("/schedules/{scheduleId}")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SCHEDULES')")
    public ResponseEntity<Void> deleteSchedule(@PathVariable UUID scheduleId) {
        if (analyticsRepository.deleteSchedule(scheduleId) == 0) {
            throw new ResourceNotFoundException("Schedule not found: " + scheduleId);
        }
        return ResponseEntity.noContent().build();
    }

    // ---- Holidays ----

    @GetMapping("/holidays")
    @PreAuthorize("hasAuthority('PERM_VIEW_REPORTS')")
    @Operation(summary = "List configured holidays")
    public List<AnalyticsDtos.HolidayDto> listHolidays() {
        return analyticsRepository.listHolidays();
    }

    @PostMapping("/holidays")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SCHEDULES')")
    @Operation(summary = "Create a holiday entry")
    public ResponseEntity<Map<String, UUID>> createHoliday(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @Valid @RequestBody AnalyticsDtos.CreateHolidayRequest request,
            HttpServletRequest httpRequest) {
        UUID id = analyticsRepository.insertHoliday(request, principal.userId());
        auditService.record(principal.userId(), principal.username(), "HOLIDAY_CREATED",
                "HOLIDAY", id.toString(), httpRequest.getRemoteAddr(), "SUCCESS",
                Map.of("name", request.name(), "holidayDate", request.holidayDate().toString()));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("holidayId", id));
    }

    @DeleteMapping("/holidays/{holidayId}")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SCHEDULES')")
    public ResponseEntity<Void> deleteHoliday(@PathVariable UUID holidayId) {
        if (analyticsRepository.deleteHoliday(holidayId) == 0) {
            throw new ResourceNotFoundException("Holiday not found: " + holidayId);
        }
        return ResponseEntity.noContent().build();
    }

    // ---- Analytics Queries ----

    @GetMapping("/analytics/availability")
    @PreAuthorize("hasAuthority('PERM_VIEW_REPORTS')")
    @Operation(summary = "Get duration-weighted fleet availability summary over a date range")
    public AnalyticsDtos.AvailabilitySummaryDto getAvailabilitySummary(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) UUID locationId) {
        LocalDate[] range = resolveAndValidateRange(from, to);
        UUID effectiveDept = resolveScopedDepartment(principal, departmentId);
        return analyticsRepository.queryAvailabilitySummary(range[0], range[1], effectiveDept, locationId);
    }

    @GetMapping("/analytics/trends")
    @PreAuthorize("hasAuthority('PERM_VIEW_REPORTS')")
    @Operation(summary = "Get daily availability and duration trends over a date range")
    public List<AnalyticsDtos.DailyTrendPoint> getDailyTrends(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) UUID locationId) {
        LocalDate[] range = resolveAndValidateRange(from, to);
        UUID effectiveDept = resolveScopedDepartment(principal, departmentId);
        return analyticsRepository.queryDailyTrends(range[0], range[1], effectiveDept, locationId);
    }

    @GetMapping("/analytics/departments")
    @PreAuthorize("hasAuthority('PERM_VIEW_REPORTS')")
    @Operation(summary = "Get department-wise duration-weighted availability and after-hours activity")
    public List<AnalyticsDtos.GroupAvailabilityDto> getDepartmentAnalytics(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        LocalDate[] range = resolveAndValidateRange(from, to);
        UUID scopedDept = principal.isDepartmentScopedOnly() ? principal.departmentId() : null;
        return analyticsRepository.queryGroupAvailability(true, range[0], range[1], scopedDept);
    }

    @GetMapping("/analytics/locations")
    @PreAuthorize("hasAuthority('PERM_VIEW_REPORTS')")
    @Operation(summary = "Get location-wise duration-weighted availability and after-hours activity")
    public List<AnalyticsDtos.GroupAvailabilityDto> getLocationAnalytics(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        LocalDate[] range = resolveAndValidateRange(from, to);
        UUID scopedDept = principal.isDepartmentScopedOnly() ? principal.departmentId() : null;
        return analyticsRepository.queryGroupAvailability(false, range[0], range[1], scopedDept);
    }

    @GetMapping("/analytics/after-hours")
    @PreAuthorize("hasAuthority('PERM_VIEW_REPORTS')")
    @Operation(summary = "Get after-hours PC activity summary, daily trends, and top after-hours endpoints")
    public AnalyticsDtos.AfterHoursSummaryDto getAfterHoursSummary(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) UUID locationId,
            @RequestParam(defaultValue = "20") int limit) {
        LocalDate[] range = resolveAndValidateRange(from, to);
        UUID effectiveDept = resolveScopedDepartment(principal, departmentId);
        var summary = analyticsRepository.queryAvailabilitySummary(range[0], range[1], effectiveDept, locationId);
        var trends = analyticsRepository.queryDailyTrends(range[0], range[1], effectiveDept, locationId);
        var topPcs = analyticsRepository.queryTopAfterHoursPcs(range[0], range[1], effectiveDept, locationId, limit);
        return new AnalyticsDtos.AfterHoursSummaryDto(
                range[0],
                range[1],
                topPcs.size(),
                summary.afterHoursOnlineSeconds(),
                summary.weekendOnlineSeconds(),
                summary.holidayOnlineSeconds(),
                summary.observedSessionSeconds(),
                trends,
                topPcs
        );
    }

    @GetMapping("/analytics/pcs/{pcId}/uptime")
    @PreAuthorize("hasAuthority('PERM_VIEW_REPORTS')")
    @Operation(summary = "Get daily uptime aggregate history for a single PC")
    public List<AnalyticsDtos.DailyUptimeAggregate> getPcDailyUptime(
            @AuthenticationPrincipal PcWatchPrincipal principal,
            @PathVariable UUID pcId,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        LocalDate[] range = resolveAndValidateRange(from, to);
        inventoryService.getPc(principal, pcId);
        return analyticsRepository.queryPcDailyUptime(pcId, range[0], range[1]);
    }

    @GetMapping("/analytics/jobs")
    @PreAuthorize("hasAuthority('PERM_VIEW_REPORTS')")
    @Operation(summary = "Get recent daily aggregation job logs")
    public List<AnalyticsDtos.AggregationJobLogDto> listAggregationJobs(
            @RequestParam(defaultValue = "30") int limit) {
        return analyticsRepository.listJobLogs(limit);
    }

    @PostMapping("/analytics/aggregate")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SCHEDULES')")
    @Operation(summary = "Trigger idempotent daily aggregation for a specific UTC date")
    public ResponseEntity<Map<String, String>> triggerAggregation(
            @RequestParam(required = false) LocalDate date) {
        LocalDate target = date != null ? date : LocalDate.now(clock.withZone(ZoneOffset.UTC)).minusDays(1);
        aggregationService.runDailyAggregation(target);
        return ResponseEntity.ok(Map.of("status", "COMPLETED", "targetDate", target.toString()));
    }

    private LocalDate[] resolveAndValidateRange(LocalDate from, LocalDate to) {
        LocalDate todayUtc = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        LocalDate end = to != null ? to : todayUtc;
        LocalDate start = from != null ? from : end.minusDays(29);
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("to date must not precede from date");
        }
        if (ChronoUnit.DAYS.between(start, end) > 366) {
            throw new IllegalArgumentException("Date range must not exceed 366 days");
        }
        return new LocalDate[]{start, end};
    }

    private UUID resolveScopedDepartment(PcWatchPrincipal principal, UUID requestedDeptId) {
        if (principal.isDepartmentScopedOnly()) {
            departmentAccessGuard.assertCanAccessDepartment(principal, principal.departmentId());
            return principal.departmentId();
        }
        return requestedDeptId;
    }
}

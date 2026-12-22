package com.pcwatch.backend.analytics;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

public final class AnalyticsDtos {

    private AnalyticsDtos() {
    }

    public record OfficeScheduleDto(
            UUID scheduleId,
            String name,
            UUID departmentId,
            String departmentCode,
            UUID locationId,
            String locationCode,
            String timezone,
            List<Integer> workingDays,
            LocalTime startTime,
            LocalTime endTime,
            int breakMinutes,
            LocalDate effectiveFrom,
            LocalDate effectiveTo,
            boolean enabled
    ) {
    }

    public record CreateScheduleRequest(
            @NotBlank @Size(max = 120) String name,
            UUID departmentId,
            UUID locationId,
            @NotBlank @Size(max = 64) String timezone,
            @NotEmpty List<@Min(1) @Max(7) Integer> workingDays,
            @NotNull LocalTime startTime,
            @NotNull LocalTime endTime,
            @Min(0) @Max(719) Integer breakMinutes,
            @NotNull LocalDate effectiveFrom,
            LocalDate effectiveTo,
            Boolean enabled
    ) {
    }

    public record HolidayDto(
            UUID holidayId,
            String name,
            LocalDate holidayDate,
            UUID departmentId,
            String departmentCode,
            UUID locationId,
            String locationCode,
            String description,
            boolean enabled
    ) {
    }

    public record CreateHolidayRequest(
            @NotBlank @Size(max = 120) String name,
            @NotNull LocalDate holidayDate,
            UUID departmentId,
            UUID locationId,
            @Size(max = 255) String description,
            Boolean enabled
    ) {
    }

    public record DailyUptimeAggregate(
            UUID pcId,
            LocalDate aggregationDate,
            int onlineSeconds,
            int offlineSeconds,
            int sleepingSeconds,
            int hibernatingSeconds,
            int unknownSeconds,
            int afterHoursOnlineSeconds,
            int weekendOnlineSeconds,
            int holidayOnlineSeconds,
            int observedSessionSeconds,
            Double availabilityPercentage,
            double dataCoveragePercentage,
            UUID scheduleId
    ) {
    }

    public record AvailabilitySummaryDto(
            LocalDate fromDate,
            LocalDate toDate,
            long totalPcs,
            long onlineSeconds,
            long offlineSeconds,
            long sleepingSeconds,
            long hibernatingSeconds,
            long unknownSeconds,
            long afterHoursOnlineSeconds,
            long weekendOnlineSeconds,
            long holidayOnlineSeconds,
            long observedSessionSeconds,
            Double availabilityPercentage,
            double dataCoveragePercentage
    ) {
    }

    public record DailyTrendPoint(
            LocalDate date,
            long onlineSeconds,
            long offlineSeconds,
            long sleepingSeconds,
            long hibernatingSeconds,
            long unknownSeconds,
            long afterHoursOnlineSeconds,
            Double availabilityPercentage,
            double dataCoveragePercentage
    ) {
    }

    public record GroupAvailabilityDto(
            UUID groupId,
            String groupCode,
            String groupName,
            long pcCount,
            long onlineSeconds,
            long offlineSeconds,
            long sleepingSeconds,
            long unknownSeconds,
            long afterHoursOnlineSeconds,
            Double availabilityPercentage,
            double dataCoveragePercentage
    ) {
    }

    public record AfterHoursPcRankDto(
            UUID pcId,
            String hostname,
            String assetNumber,
            String departmentCode,
            String locationCode,
            long afterHoursOnlineSeconds,
            long weekendOnlineSeconds,
            long holidayOnlineSeconds,
            long observedSessionSeconds
    ) {
    }

    public record AfterHoursSummaryDto(
            LocalDate fromDate,
            LocalDate toDate,
            long pcsObservedAfterHours,
            long totalAfterHoursOnlineSeconds,
            long weekendOnlineSeconds,
            long holidayOnlineSeconds,
            long observedSessionSeconds,
            List<DailyTrendPoint> dailyTrends,
            List<AfterHoursPcRankDto> topPcs
    ) {
    }

    public record AggregationJobLogDto(
            UUID jobLogId,
            String jobType,
            LocalDate targetDate,
            String status,
            int pcsProcessed,
            int recordsProcessed,
            int failuresCount,
            long durationMs,
            String message,
            Instant startedAt,
            Instant completedAt
    ) {
    }
}

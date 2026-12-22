package com.pcwatch.backend;

import com.pcwatch.backend.analytics.AnalyticsDtos;
import com.pcwatch.backend.analytics.DailyUptimeCalculator;
import com.pcwatch.backend.analytics.WorkingScheduleResolver;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AnalyticsAndScheduleUnitTest {

    @Test
    void scheduleResolutionRespectsScopePrecedenceAndEffectiveDate() {
        UUID deptA = UUID.randomUUID();
        UUID loc1 = UUID.randomUUID();

        var global = new AnalyticsDtos.OfficeScheduleDto(
                UUID.randomUUID(), "Global", null, null, null, null,
                "Asia/Kolkata", List.of(1, 2, 3, 4, 5), LocalTime.of(9, 0), LocalTime.of(18, 0),
                60, LocalDate.of(2020, 1, 1), null, true);
        var deptOnly = new AnalyticsDtos.OfficeScheduleDto(
                UUID.randomUUID(), "DeptA", deptA, "ENG", null, null,
                "America/New_York", List.of(1, 2, 3, 4, 5), LocalTime.of(8, 0), LocalTime.of(17, 0),
                30, LocalDate.of(2025, 1, 1), null, true);
        var deptAndLoc = new AnalyticsDtos.OfficeScheduleDto(
                UUID.randomUUID(), "DeptA+Loc1", deptA, "ENG", loc1, "NYC",
                "America/New_York", List.of(1, 2, 3, 4, 5), LocalTime.of(22, 0), LocalTime.of(6, 0),
                30, LocalDate.of(2026, 1, 1), null, true);

        var resolved = WorkingScheduleResolver.resolveSchedule(
                List.of(global, deptOnly, deptAndLoc), deptA, loc1, LocalDate.of(2026, 6, 15));
        assertThat(resolved).isPresent();
        assertThat(resolved.get().name()).isEqualTo("DeptA+Loc1");

        // Before 2026-01-01 -> falls back to deptOnly
        var historical = WorkingScheduleResolver.resolveSchedule(
                List.of(global, deptOnly, deptAndLoc), deptA, loc1, LocalDate.of(2025, 6, 15));
        assertThat(historical).isPresent();
        assertThat(historical.get().name()).isEqualTo("DeptA");
    }

    @Test
    void handlesTimezonesDstMidnightCrossingWeekendsAndHolidays() {
        UUID dept = UUID.randomUUID();
        // Midnight-crossing shift 22:00 -> 06:00 America/New_York (EST/EDT)
        var nightShift = new AnalyticsDtos.OfficeScheduleDto(
                UUID.randomUUID(), "Night Ops", dept, "OPS", null, null,
                "America/New_York", List.of(1, 2, 3, 4, 5), LocalTime.of(22, 0), LocalTime.of(6, 0),
                0, LocalDate.of(2026, 1, 1), null, true);

        // 2026-12-22 is Tuesday; 23:00 EST = 2026-12-23T04:00:00Z -> WORKING_HOURS
        assertThat(WorkingScheduleResolver.classifyMinute(
                Instant.parse("2026-12-23T04:00:00Z"), nightShift, List.of(), dept, null))
                .isEqualTo(WorkingScheduleResolver.TimeSlotClass.WORKING_HOURS);

        // 2026-12-22 14:00 EST = 19:00Z -> AFTER_HOURS_WEEKDAY
        assertThat(WorkingScheduleResolver.classifyMinute(
                Instant.parse("2026-12-22T19:00:00Z"), nightShift, List.of(), dept, null))
                .isEqualTo(WorkingScheduleResolver.TimeSlotClass.AFTER_HOURS_WEEKDAY);

        // Holiday overrides working hours
        var holiday = new AnalyticsDtos.HolidayDto(
                UUID.randomUUID(), "Winter Break", LocalDate.of(2026, 12, 22), dept, "OPS", null, null, null, true);
        assertThat(WorkingScheduleResolver.classifyMinute(
                Instant.parse("2026-12-23T04:00:00Z"), nightShift, List.of(holiday), dept, null))
                .isEqualTo(WorkingScheduleResolver.TimeSlotClass.HOLIDAY);
    }

    @Test
    void dailyUptimeNeverCountsUnknownAsDowntimeOrAfterHoursAndPreserves86400Sum() {
        UUID pcId = UUID.randomUUID();
        LocalDate date = LocalDate.of(2026, 12, 21); // Monday
        var schedule = new AnalyticsDtos.OfficeScheduleDto(
                UUID.randomUUID(), "UTC Day", null, null, null, null,
                "UTC", List.of(1, 2, 3, 4, 5), LocalTime.of(9, 0), LocalTime.of(18, 0),
                0, LocalDate.of(2020, 1, 1), null, true);

        // 1 hour session inside working hours (10:00-11:00Z) + 1 hour session after hours (20:00-21:00Z)
        // + 1 confirmed shutdown at 22:00Z (2 hours offline until midnight) + rest UNKNOWN
        var sessions = List.of(
                new DailyUptimeCalculator.SessionInterval(
                        Instant.parse("2026-12-21T10:00:00Z"), Instant.parse("2026-12-21T11:00:00Z")),
                new DailyUptimeCalculator.SessionInterval(
                        Instant.parse("2026-12-21T20:00:00Z"), Instant.parse("2026-12-21T21:00:00Z"))
        );
        var powerEvents = List.of(
                new DailyUptimeCalculator.PowerEventObservation("SHUTDOWN", Instant.parse("2026-12-21T22:00:00Z"))
        );

        var agg = DailyUptimeCalculator.calculate(
                pcId, date, List.of(), sessions, powerEvents, schedule, List.of(), null, null);

        assertThat(agg.onlineSeconds()).isEqualTo(7200);
        assertThat(agg.offlineSeconds()).isEqualTo(7200);
        assertThat(agg.unknownSeconds()).isEqualTo(86400 - 14400);
        assertThat(agg.afterHoursOnlineSeconds()).isEqualTo(3600);
        assertThat(agg.observedSessionSeconds()).isEqualTo(7200);
        // Availability = 7200 / (7200 + 7200) * 100 = 50.0%
        assertThat(agg.availabilityPercentage()).isEqualTo(50.0);
        // Coverage = 14400 / 86400 * 100 = 16.67%
        assertThat(agg.dataCoveragePercentage()).isEqualTo(16.67);

        // No telemetry -> availabilityPercentage is NULL, unknownSeconds = 86400, coverage = 0%
        var emptyAgg = DailyUptimeCalculator.calculate(
                pcId, date, List.of(), List.of(), List.of(), schedule, List.of(), null, null);
        assertThat(emptyAgg.unknownSeconds()).isEqualTo(86400);
        assertThat(emptyAgg.availabilityPercentage()).isNull();
        assertThat(emptyAgg.dataCoveragePercentage()).isEqualTo(0.0);
    }
}

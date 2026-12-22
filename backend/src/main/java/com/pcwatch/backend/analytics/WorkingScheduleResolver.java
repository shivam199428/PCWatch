package com.pcwatch.backend.analytics;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class WorkingScheduleResolver {

    public enum TimeSlotClass {
        WORKING_HOURS,
        AFTER_HOURS_WEEKDAY,
        WEEKEND,
        HOLIDAY
    }

    private WorkingScheduleResolver() {
    }

    /**
     * Resolves the highest-precedence enabled schedule effective on targetDate:
     * 1. Dept + Location
     * 2. Dept only
     * 3. Location only
     * 4. Global default
     * Within the same tier, most recent effectiveFrom wins.
     */
    public static Optional<AnalyticsDtos.OfficeScheduleDto> resolveSchedule(
            List<AnalyticsDtos.OfficeScheduleDto> schedules,
            UUID departmentId,
            UUID locationId,
            LocalDate targetDate) {
        if (schedules == null || schedules.isEmpty()) {
            return Optional.empty();
        }
        return schedules.stream()
                .filter(AnalyticsDtos.OfficeScheduleDto::enabled)
                .filter(s -> !s.effectiveFrom().isAfter(targetDate)
                        && (s.effectiveTo() == null || !s.effectiveTo().isBefore(targetDate)))
                .filter(s -> matchesScope(s, departmentId, locationId))
                .max(Comparator
                        .comparingInt((AnalyticsDtos.OfficeScheduleDto s) -> scopeRank(s, departmentId, locationId))
                        .thenComparing(AnalyticsDtos.OfficeScheduleDto::effectiveFrom)
                        .thenComparing(s -> s.scheduleId().toString()));
    }

    public static TimeSlotClass classifyMinute(Instant minuteUtc,
                                               AnalyticsDtos.OfficeScheduleDto schedule,
                                               List<AnalyticsDtos.HolidayDto> holidays,
                                               UUID departmentId,
                                               UUID locationId) {
        if (schedule == null) {
            return TimeSlotClass.WORKING_HOURS;
        }
        ZoneId zone = ZoneId.of(schedule.timezone());
        ZonedDateTime local = minuteUtc.atZone(zone);
        LocalDate localDate = local.toLocalDate();
        LocalTime localTime = local.toLocalTime();

        if (isHoliday(localDate, holidays, departmentId, locationId)) {
            return TimeSlotClass.HOLIDAY;
        }

        int dow = local.getDayOfWeek().getValue(); // 1=Mon .. 7=Sun
        List<Integer> workingDays = schedule.workingDays();
        LocalTime start = schedule.startTime();
        LocalTime end = schedule.endTime();

        boolean midnightCrossing = end.isBefore(start);
        if (!midnightCrossing) {
            if (!workingDays.contains(dow)) {
                return TimeSlotClass.WEEKEND;
            }
            if (!localTime.isBefore(start) && localTime.isBefore(end)) {
                return TimeSlotClass.WORKING_HOURS;
            }
            return TimeSlotClass.AFTER_HOURS_WEEKDAY;
        }

        // Midnight-crossing shift (e.g. 22:00 -> 06:00)
        int prevDow = local.minusDays(1).getDayOfWeek().getValue();
        boolean inEveningPart = workingDays.contains(dow) && !localTime.isBefore(start);
        boolean inMorningPart = workingDays.contains(prevDow) && localTime.isBefore(end);
        if (inEveningPart || inMorningPart) {
            return TimeSlotClass.WORKING_HOURS;
        }
        if (!workingDays.contains(dow) && !workingDays.contains(prevDow)) {
            return TimeSlotClass.WEEKEND;
        }
        return TimeSlotClass.AFTER_HOURS_WEEKDAY;
    }

    private static boolean isHoliday(LocalDate localDate,
                                     List<AnalyticsDtos.HolidayDto> holidays,
                                     UUID departmentId,
                                     UUID locationId) {
        if (holidays == null || holidays.isEmpty()) {
            return false;
        }
        for (AnalyticsDtos.HolidayDto h : holidays) {
            if (!h.enabled() || !h.holidayDate().equals(localDate)) {
                continue;
            }
            if (matchesScope(h.departmentId(), h.locationId(), departmentId, locationId)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesScope(AnalyticsDtos.OfficeScheduleDto s, UUID deptId, UUID locId) {
        return matchesScope(s.departmentId(), s.locationId(), deptId, locId);
    }

    private static boolean matchesScope(UUID scopeDept, UUID scopeLoc, UUID targetDept, UUID targetLoc) {
        boolean deptOk = scopeDept == null || Objects.equals(scopeDept, targetDept);
        boolean locOk = scopeLoc == null || Objects.equals(scopeLoc, targetLoc);
        return deptOk && locOk;
    }

    private static int scopeRank(AnalyticsDtos.OfficeScheduleDto s, UUID deptId, UUID locId) {
        boolean d = s.departmentId() != null && Objects.equals(s.departmentId(), deptId);
        boolean l = s.locationId() != null && Objects.equals(s.locationId(), locId);
        if (d && l) return 4;
        if (d) return 3;
        if (l) return 2;
        return 1;
    }
}

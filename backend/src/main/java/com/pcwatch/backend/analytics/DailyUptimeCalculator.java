package com.pcwatch.backend.analytics;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Deterministic 1,440-minute-bucket UTC daily uptime and after-hours calculator.
 * Guarantees zero double-counting: online + offline + sleeping + hibernating + unknown == 86,400s.
 */
public final class DailyUptimeCalculator {

    public static final int MINUTES_PER_DAY = 1440;
    public static final int SECONDS_PER_DAY = 86400;
    private static final long HEARTBEAT_FRESH_SEC = 150L;
    private static final long SLEEP_MAX_HOURS = 72L;

    public enum BucketState {
        UNKNOWN,
        ONLINE,
        OFFLINE,
        SLEEPING,
        HIBERNATING
    }

    public record SessionInterval(
            Instant startedAt,
            Instant endedOrObservedAt
    ) {
    }

    public record PowerEventObservation(
            String eventType,
            Instant occurredAt
    ) {
    }

    private DailyUptimeCalculator() {
    }

    public static AnalyticsDtos.DailyUptimeAggregate calculate(
            UUID pcId,
            LocalDate utcDate,
            List<Instant> heartbeats,
            List<SessionInterval> sessions,
            List<PowerEventObservation> powerEvents,
            AnalyticsDtos.OfficeScheduleDto schedule,
            List<AnalyticsDtos.HolidayDto> holidays,
            UUID departmentId,
            UUID locationId) {

        Instant dayStart = utcDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant dayEnd = dayStart.plus(1, ChronoUnit.DAYS);

        BucketState[] buckets = new BucketState[MINUTES_PER_DAY];
        Arrays.fill(buckets, BucketState.UNKNOWN);
        boolean[] sessionCovered = new boolean[MINUTES_PER_DAY];

        // 1. Apply power events (chronologically) so confirmed SHUTDOWN/SLEEP/HIBERNATE fill until next wake/boot/dayEnd
        if (powerEvents != null && !powerEvents.isEmpty()) {
            List<PowerEventObservation> sorted = powerEvents.stream()
                    .sorted((a, b) -> a.occurredAt().compareTo(b.occurredAt()))
                    .toList();
            for (int i = 0; i < sorted.size(); i++) {
                PowerEventObservation ev = sorted.get(i);
                String type = ev.eventType() == null ? "" : ev.eventType().trim().toUpperCase();
                BucketState state = null;
                Instant maxEnd = dayEnd;
                if (type.contains("SHUTDOWN") || type.contains("POWER_OFF")) {
                    state = BucketState.OFFLINE;
                } else if (type.contains("HIBERNATE")) {
                    state = BucketState.HIBERNATING;
                    maxEnd = ev.occurredAt().plus(SLEEP_MAX_HOURS, ChronoUnit.HOURS);
                } else if (type.contains("SLEEP") || type.contains("SUSPEND")) {
                    state = BucketState.SLEEPING;
                    maxEnd = ev.occurredAt().plus(SLEEP_MAX_HOURS, ChronoUnit.HOURS);
                }
                if (state == null) {
                    continue;
                }
                Instant nextEv = (i + 1 < sorted.size()) ? sorted.get(i + 1).occurredAt() : dayEnd;
                Instant spanEnd = minInstant(dayEnd, minInstant(maxEnd, nextEv));
                fillRange(buckets, dayStart, ev.occurredAt(), spanEnd, state);
            }
        }

        // 2. Apply fresh heartbeat windows ([hb, hb + 150s)) as confirmed ONLINE evidence
        if (heartbeats != null) {
            for (Instant hb : heartbeats) {
                if (hb == null) continue;
                fillRange(buckets, dayStart, hb, hb.plusSeconds(HEARTBEAT_FRESH_SEC), BucketState.ONLINE);
            }
        }

        // 3. Apply observed active session intervals
        if (sessions != null) {
            for (SessionInterval s : sessions) {
                if (s == null || s.startedAt() == null || s.endedOrObservedAt() == null) continue;
                fillRange(buckets, dayStart, s.startedAt(), s.endedOrObservedAt(), BucketState.ONLINE);
                markBoolRange(sessionCovered, dayStart, s.startedAt(), s.endedOrObservedAt());
            }
        }

        int online = 0, offline = 0, sleeping = 0, hibernating = 0, unknown = 0;
        int afterHours = 0, weekend = 0, holiday = 0, sessionSec = 0;

        for (int m = 0; m < MINUTES_PER_DAY; m++) {
            if (sessionCovered[m]) {
                sessionSec += 60;
            }
            switch (buckets[m]) {
                case ONLINE -> {
                    online += 60;
                    Instant minuteUtc = dayStart.plus(m, ChronoUnit.MINUTES);
                    WorkingScheduleResolver.TimeSlotClass slot = WorkingScheduleResolver.classifyMinute(
                            minuteUtc, schedule, holidays, departmentId, locationId);
                    switch (slot) {
                        case AFTER_HOURS_WEEKDAY -> afterHours += 60;
                        case WEEKEND -> {
                            afterHours += 60;
                            weekend += 60;
                        }
                        case HOLIDAY -> {
                            afterHours += 60;
                            holiday += 60;
                        }
                        case WORKING_HOURS -> {
                        }
                    }
                }
                case OFFLINE -> offline += 60;
                case SLEEPING -> sleeping += 60;
                case HIBERNATING -> hibernating += 60;
                case UNKNOWN -> unknown += 60;
            }
        }

        long availDenom = (long) online + offline;
        Double availabilityPct = availDenom > 0 ? round2((online * 100.0) / availDenom) : null;
        double coveragePct = round2(((SECONDS_PER_DAY - unknown) * 100.0) / SECONDS_PER_DAY);

        return new AnalyticsDtos.DailyUptimeAggregate(
                pcId,
                utcDate,
                online,
                offline,
                sleeping,
                hibernating,
                unknown,
                afterHours,
                weekend,
                holiday,
                sessionSec,
                availabilityPct,
                coveragePct,
                schedule == null ? null : schedule.scheduleId()
        );
    }

    private static void fillRange(BucketState[] buckets,
                                  Instant dayStart,
                                  Instant from,
                                  Instant to,
                                  BucketState state) {
        if (!to.isAfter(from)) return;
        int startMin = (int) Math.max(0, Math.floor(ChronoUnit.SECONDS.between(dayStart, from) / 60.0));
        int endMin = (int) Math.min(MINUTES_PER_DAY, Math.ceil(ChronoUnit.SECONDS.between(dayStart, to) / 60.0));
        for (int m = startMin; m < endMin; m++) {
            buckets[m] = state;
        }
    }

    private static void markBoolRange(boolean[] flags, Instant dayStart, Instant from, Instant to) {
        if (!to.isAfter(from)) return;
        int startMin = (int) Math.max(0, Math.floor(ChronoUnit.SECONDS.between(dayStart, from) / 60.0));
        int endMin = (int) Math.min(MINUTES_PER_DAY, Math.ceil(ChronoUnit.SECONDS.between(dayStart, to) / 60.0));
        for (int m = startMin; m < endMin; m++) {
            flags[m] = true;
        }
    }

    private static Instant minInstant(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    private static double round2(double val) {
        return Math.round(val * 100.0) / 100.0;
    }
}

package com.pcwatch.backend.analytics;

import com.pcwatch.backend.config.PcWatchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class DailyAggregationService {

    private static final Logger log = LoggerFactory.getLogger(DailyAggregationService.class);
    private static final int BATCH_SIZE = 200;

    private final AnalyticsRepository analyticsRepository;
    private final PcWatchProperties properties;
    private final Clock clock;

    public DailyAggregationService(AnalyticsRepository analyticsRepository,
                                   PcWatchProperties properties,
                                   Clock clock) {
        this.analyticsRepository = analyticsRepository;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "0 15 0 * * *", zone = "UTC")
    public void runYesterdayAggregation() {
        LocalDate yesterdayUtc = LocalDate.now(clock.withZone(ZoneOffset.UTC)).minusDays(1);
        runDailyAggregation(yesterdayUtc);
    }

    @Scheduled(cron = "0 0 1 * * *", zone = "UTC")
    public void runRetentionCleanup() {
        int retentionDays = properties.getRetention().getRawTelemetryDays();
        var results = analyticsRepository.dropExpiredTelemetryPartitions(retentionDays);
        for (Map<String, Object> row : results) {
            log.info("Telemetry partition retention: table={} date={} dropped={} reason={}",
                    row.get("table_name"), row.get("partition_date"), row.get("dropped"), row.get("reason"));
        }
    }

    public void runDailyAggregation(LocalDate utcDate) {
        runUptimeAggregation(utcDate);
        runPingAggregation(utcDate);
    }

    public void runUptimeAggregation(LocalDate utcDate) {
        if (!analyticsRepository.tryStartJob("UPTIME_DAILY", utcDate)) {
            log.warn("UPTIME_DAILY aggregation already running for {}", utcDate);
            return;
        }
        long startNs = System.nanoTime();
        int pcsProcessed = 0;
        int recordsProcessed = 0;
        int failures = 0;
        try {
            List<AnalyticsDtos.OfficeScheduleDto> schedules = analyticsRepository.listSchedules();
            List<AnalyticsDtos.HolidayDto> holidays = analyticsRepository.listHolidays();

            int offset = 0;
            while (true) {
                List<AnalyticsRepository.PcScopeRow> batch = analyticsRepository.listActivePcsPaged(BATCH_SIZE, offset);
                if (batch.isEmpty()) {
                    break;
                }
                List<UUID> pcIds = batch.stream().map(AnalyticsRepository.PcScopeRow::pcId).toList();
                var hbMap = analyticsRepository.loadHeartbeatsForDate(pcIds, utcDate);
                var sessMap = analyticsRepository.loadSessionsForDate(pcIds, utcDate);
                var pwrMap = analyticsRepository.loadPowerEventsForDate(pcIds, utcDate);

                List<AnalyticsDtos.DailyUptimeAggregate> aggs = new ArrayList<>(batch.size());
                for (AnalyticsRepository.PcScopeRow pc : batch) {
                    try {
                        var schedule = WorkingScheduleResolver.resolveSchedule(
                                schedules, pc.departmentId(), pc.locationId(), utcDate).orElse(null);
                        var hbs = hbMap.getOrDefault(pc.pcId(), List.of());
                        var sess = sessMap.getOrDefault(pc.pcId(), List.of());
                        var pwrs = pwrMap.getOrDefault(pc.pcId(), List.of());
                        recordsProcessed += hbs.size() + sess.size() + pwrs.size();

                        aggs.add(DailyUptimeCalculator.calculate(
                                pc.pcId(), utcDate, hbs, sess, pwrs, schedule, holidays,
                                pc.departmentId(), pc.locationId()));
                        pcsProcessed++;
                    } catch (Exception ex) {
                        failures++;
                        log.warn("Failed uptime aggregation for pcId={} date={}", pc.pcId(), utcDate, ex);
                    }
                }
                analyticsRepository.upsertDailyUptimeBatch(aggs);
                offset += batch.size();
            }

            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            String finalStatus = failures > 0 && pcsProcessed == 0 ? "FAILED" : "COMPLETED";
            analyticsRepository.finishJob("UPTIME_DAILY", utcDate, finalStatus, pcsProcessed,
                    recordsProcessed, failures, elapsedMs, "Aggregated UTC day " + utcDate);
            log.info("UPTIME_DAILY completed for {}: pcs={} records={} failures={} elapsedMs={}",
                    utcDate, pcsProcessed, recordsProcessed, failures, elapsedMs);
        } catch (Exception ex) {
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            analyticsRepository.finishJob("UPTIME_DAILY", utcDate, "FAILED", pcsProcessed,
                    recordsProcessed, failures + 1, elapsedMs, ex.getMessage());
            log.error("UPTIME_DAILY failed for {}", utcDate, ex);
        }
    }

    public void runPingAggregation(LocalDate utcDate) {
        if (!analyticsRepository.tryStartJob("PING_DAILY", utcDate)) {
            log.warn("PING_DAILY aggregation already running for {}", utcDate);
            return;
        }
        long startNs = System.nanoTime();
        try {
            int pcsProcessed = analyticsRepository.aggregatePingDailySql(utcDate);
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            analyticsRepository.finishJob("PING_DAILY", utcDate, "COMPLETED", pcsProcessed,
                    pcsProcessed, 0, elapsedMs, "Aggregated ICMP probes for " + utcDate);
        } catch (Exception ex) {
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            analyticsRepository.finishJob("PING_DAILY", utcDate, "FAILED", 0, 0, 1, elapsedMs, ex.getMessage());
            log.error("PING_DAILY failed for {}", utcDate, ex);
        }
    }
}

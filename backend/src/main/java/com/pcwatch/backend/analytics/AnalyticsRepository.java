package com.pcwatch.backend.analytics;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Array;
import java.sql.Connection;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
public class AnalyticsRepository {

    private final JdbcTemplate jdbcTemplate;

    public AnalyticsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record PcScopeRow(UUID pcId, UUID departmentId, UUID locationId) {
    }

    public List<AnalyticsDtos.OfficeScheduleDto> listSchedules() {
        return jdbcTemplate.query(
                """
                SELECT s.schedule_id, s.name, s.department_id, d.code AS dept_code,
                       s.location_id, l.code AS loc_code, s.timezone, s.working_days,
                       s.start_time, s.end_time, s.break_minutes, s.effective_from,
                       s.effective_to, s.is_enabled
                FROM pc_office_schedule s
                LEFT JOIN pc_department d ON d.department_id = s.department_id
                LEFT JOIN pc_location l ON l.location_id = s.location_id
                ORDER BY s.is_enabled DESC, s.effective_from DESC, s.name ASC
                """,
                (rs, rowNum) -> {
                    Array arr = rs.getArray("working_days");
                    Short[] rawDays = arr == null ? new Short[0] : (Short[]) arr.getArray();
                    List<Integer> days = Arrays.stream(rawDays).map(Short::intValue).toList();
                    Date effTo = rs.getDate("effective_to");
                    return new AnalyticsDtos.OfficeScheduleDto(
                            rs.getObject("schedule_id", UUID.class),
                            rs.getString("name"),
                            rs.getObject("department_id", UUID.class),
                            rs.getString("dept_code"),
                            rs.getObject("location_id", UUID.class),
                            rs.getString("loc_code"),
                            rs.getString("timezone"),
                            days,
                            rs.getTime("start_time").toLocalTime(),
                            rs.getTime("end_time").toLocalTime(),
                            rs.getInt("break_minutes"),
                            rs.getDate("effective_from").toLocalDate(),
                            effTo == null ? null : effTo.toLocalDate(),
                            rs.getBoolean("is_enabled")
                    );
                });
    }

    public UUID insertSchedule(AnalyticsDtos.CreateScheduleRequest req, UUID createdBy) {
        UUID id = UUID.randomUUID();
        Short[] days = req.workingDays().stream().map(Integer::shortValue).toArray(Short[]::new);
        jdbcTemplate.update((Connection con) -> {
            var ps = con.prepareStatement(
                    """
                    INSERT INTO pc_office_schedule (
                        schedule_id, name, department_id, location_id, timezone, working_days,
                        start_time, end_time, break_minutes, effective_from, effective_to, is_enabled, created_by
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """);
            ps.setObject(1, id);
            ps.setString(2, req.name().trim());
            ps.setObject(3, req.departmentId());
            ps.setObject(4, req.locationId());
            ps.setString(5, req.timezone().trim());
            ps.setArray(6, con.createArrayOf("smallint", days));
            ps.setTime(7, Time.valueOf(req.startTime()));
            ps.setTime(8, Time.valueOf(req.endTime()));
            ps.setInt(9, req.breakMinutes() == null ? 0 : req.breakMinutes());
            ps.setDate(10, Date.valueOf(req.effectiveFrom()));
            if (req.effectiveTo() != null) ps.setDate(11, Date.valueOf(req.effectiveTo()));
            else ps.setNull(11, Types.DATE);
            ps.setBoolean(12, req.enabled() == null || req.enabled());
            ps.setObject(13, createdBy);
            return ps;
        });
        return id;
    }

    public int deleteSchedule(UUID scheduleId) {
        return jdbcTemplate.update("DELETE FROM pc_office_schedule WHERE schedule_id = ?", scheduleId);
    }

    public List<AnalyticsDtos.HolidayDto> listHolidays() {
        return jdbcTemplate.query(
                """
                SELECT h.holiday_id, h.name, h.holiday_date, h.department_id, d.code AS dept_code,
                       h.location_id, l.code AS loc_code, h.description, h.is_enabled
                FROM pc_holiday h
                LEFT JOIN pc_department d ON d.department_id = h.department_id
                LEFT JOIN pc_location l ON l.location_id = h.location_id
                ORDER BY h.holiday_date DESC, h.name ASC
                """,
                (rs, rowNum) -> new AnalyticsDtos.HolidayDto(
                        rs.getObject("holiday_id", UUID.class),
                        rs.getString("name"),
                        rs.getDate("holiday_date").toLocalDate(),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("dept_code"),
                        rs.getObject("location_id", UUID.class),
                        rs.getString("loc_code"),
                        rs.getString("description"),
                        rs.getBoolean("is_enabled")
                ));
    }

    public UUID insertHoliday(AnalyticsDtos.CreateHolidayRequest req, UUID createdBy) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO pc_holiday (holiday_id, name, holiday_date, department_id, location_id, description, is_enabled, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id, req.name().trim(), Date.valueOf(req.holidayDate()), req.departmentId(), req.locationId(),
                req.description(), req.enabled() == null || req.enabled(), createdBy);
        return id;
    }

    public int deleteHoliday(UUID holidayId) {
        return jdbcTemplate.update("DELETE FROM pc_holiday WHERE holiday_id = ?", holidayId);
    }

    public List<PcScopeRow> listActivePcsPaged(int limit, int offset) {
        return jdbcTemplate.query(
                "SELECT pc_id, department_id, location_id FROM pc_master WHERE is_active = TRUE ORDER BY pc_id LIMIT ? OFFSET ?",
                (rs, rowNum) -> new PcScopeRow(
                        rs.getObject("pc_id", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        rs.getObject("location_id", UUID.class)
                ),
                limit, offset);
    }

    public Map<UUID, List<Instant>> loadHeartbeatsForDate(List<UUID> pcIds, LocalDate utcDate) {
        if (pcIds.isEmpty()) return Map.of();
        Instant start = utcDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = start.plus(1, ChronoUnit.DAYS);
        Map<UUID, List<Instant>> map = new HashMap<>();
        jdbcTemplate.query(con -> {
            var ps = con.prepareStatement(
                    "SELECT pc_id, received_at FROM pc_heartbeat WHERE pc_id = ANY(?) AND received_at >= ? AND received_at < ? ORDER BY received_at ASC");
            ps.setArray(1, con.createArrayOf("uuid", pcIds.toArray(UUID[]::new)));
            ps.setTimestamp(2, Timestamp.from(start));
            ps.setTimestamp(3, Timestamp.from(end));
            return ps;
        }, rs -> {
            UUID pcId = rs.getObject("pc_id", UUID.class);
            map.computeIfAbsent(pcId, k -> new ArrayList<>()).add(rs.getTimestamp("received_at").toInstant());
        });
        return map;
    }

    public Map<UUID, List<DailyUptimeCalculator.SessionInterval>> loadSessionsForDate(List<UUID> pcIds, LocalDate utcDate) {
        if (pcIds.isEmpty()) return Map.of();
        Instant start = utcDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = start.plus(1, ChronoUnit.DAYS);
        Map<UUID, List<DailyUptimeCalculator.SessionInterval>> map = new HashMap<>();
        jdbcTemplate.query(con -> {
            var ps = con.prepareStatement(
                    """
                    SELECT pc_id, started_at, COALESCE(ended_at, last_observed_at) AS end_ts
                    FROM pc_session_history
                    WHERE pc_id = ANY(?)
                      AND started_at < ?
                      AND COALESCE(ended_at, last_observed_at) > ?
                    """);
            ps.setArray(1, con.createArrayOf("uuid", pcIds.toArray(UUID[]::new)));
            ps.setTimestamp(2, Timestamp.from(end));
            ps.setTimestamp(3, Timestamp.from(start));
            return ps;
        }, rs -> {
            UUID pcId = rs.getObject("pc_id", UUID.class);
            map.computeIfAbsent(pcId, k -> new ArrayList<>()).add(
                    new DailyUptimeCalculator.SessionInterval(
                            rs.getTimestamp("started_at").toInstant(),
                            rs.getTimestamp("end_ts").toInstant()));
        });
        return map;
    }

    public Map<UUID, List<DailyUptimeCalculator.PowerEventObservation>> loadPowerEventsForDate(List<UUID> pcIds, LocalDate utcDate) {
        if (pcIds.isEmpty()) return Map.of();
        Instant lookbackStart = utcDate.minusDays(3).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant dayEnd = utcDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Map<UUID, List<DailyUptimeCalculator.PowerEventObservation>> map = new HashMap<>();
        jdbcTemplate.query(con -> {
            var ps = con.prepareStatement(
                    "SELECT pc_id, event_type, occurred_at FROM pc_power_events WHERE pc_id = ANY(?) AND occurred_at >= ? AND occurred_at < ? ORDER BY occurred_at ASC");
            ps.setArray(1, con.createArrayOf("uuid", pcIds.toArray(UUID[]::new)));
            ps.setTimestamp(2, Timestamp.from(lookbackStart));
            ps.setTimestamp(3, Timestamp.from(dayEnd));
            return ps;
        }, rs -> {
            UUID pcId = rs.getObject("pc_id", UUID.class);
            map.computeIfAbsent(pcId, k -> new ArrayList<>()).add(
                    new DailyUptimeCalculator.PowerEventObservation(
                            rs.getString("event_type"),
                            rs.getTimestamp("occurred_at").toInstant()));
        });
        return map;
    }

    @Transactional
    public void upsertDailyUptimeBatch(List<AnalyticsDtos.DailyUptimeAggregate> aggs) {
        if (aggs.isEmpty()) return;
        jdbcTemplate.batchUpdate(
                """
                INSERT INTO pc_uptime_daily_agg (
                    pc_id, aggregation_date, online_seconds, offline_seconds, sleeping_seconds,
                    hibernating_seconds, unknown_seconds, after_hours_online_seconds,
                    weekend_online_seconds, holiday_online_seconds, observed_session_seconds,
                    availability_percentage, data_coverage_percentage, schedule_id, calculated_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now())
                ON CONFLICT (pc_id, aggregation_date) DO UPDATE SET
                    online_seconds = EXCLUDED.online_seconds,
                    offline_seconds = EXCLUDED.offline_seconds,
                    sleeping_seconds = EXCLUDED.sleeping_seconds,
                    hibernating_seconds = EXCLUDED.hibernating_seconds,
                    unknown_seconds = EXCLUDED.unknown_seconds,
                    after_hours_online_seconds = EXCLUDED.after_hours_online_seconds,
                    weekend_online_seconds = EXCLUDED.weekend_online_seconds,
                    holiday_online_seconds = EXCLUDED.holiday_online_seconds,
                    observed_session_seconds = EXCLUDED.observed_session_seconds,
                    availability_percentage = EXCLUDED.availability_percentage,
                    data_coverage_percentage = EXCLUDED.data_coverage_percentage,
                    schedule_id = EXCLUDED.schedule_id,
                    updated_at = now()
                """,
                aggs,
                aggs.size(),
                (ps, a) -> {
                    ps.setObject(1, a.pcId());
                    ps.setDate(2, Date.valueOf(a.aggregationDate()));
                    ps.setInt(3, a.onlineSeconds());
                    ps.setInt(4, a.offlineSeconds());
                    ps.setInt(5, a.sleepingSeconds());
                    ps.setInt(6, a.hibernatingSeconds());
                    ps.setInt(7, a.unknownSeconds());
                    ps.setInt(8, a.afterHoursOnlineSeconds());
                    ps.setInt(9, a.weekendOnlineSeconds());
                    ps.setInt(10, a.holidayOnlineSeconds());
                    ps.setInt(11, a.observedSessionSeconds());
                    if (a.availabilityPercentage() != null) ps.setDouble(12, a.availabilityPercentage());
                    else ps.setNull(12, Types.NUMERIC);
                    ps.setDouble(13, a.dataCoveragePercentage());
                    ps.setObject(14, a.scheduleId());
                });
    }

    @Transactional
    public int aggregatePingDailySql(LocalDate utcDate) {
        Instant start = utcDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = start.plus(1, ChronoUnit.DAYS);
        return jdbcTemplate.update(
                """
                INSERT INTO pc_ping_daily_agg (
                    pc_id, aggregation_date, total_probes, reachable_probes, timeout_probes,
                    unreachable_probes, blocked_probes, probe_error_probes, avg_rtt_ms, calculated_at
                )
                SELECT pc_id,
                       ? AS aggregation_date,
                       COUNT(*) AS total_probes,
                       COUNT(*) FILTER (WHERE network_status = 'REACHABLE') AS reachable_probes,
                       COUNT(*) FILTER (WHERE network_status IN ('TIMEOUT', 'NO_REPLY')) AS timeout_probes,
                       COUNT(*) FILTER (WHERE network_status = 'HOST_UNREACHABLE') AS unreachable_probes,
                       COUNT(*) FILTER (WHERE network_status = 'ICMP_BLOCKED') AS blocked_probes,
                       COUNT(*) FILTER (WHERE network_status = 'PROBE_ERROR') AS probe_error_probes,
                       AVG(rtt_ms) FILTER (WHERE network_status = 'REACHABLE') AS avg_rtt_ms,
                       now()
                FROM pc_ping_history
                WHERE probed_at >= ? AND probed_at < ?
                GROUP BY pc_id
                ON CONFLICT (pc_id, aggregation_date) DO UPDATE SET
                    total_probes = EXCLUDED.total_probes,
                    reachable_probes = EXCLUDED.reachable_probes,
                    timeout_probes = EXCLUDED.timeout_probes,
                    unreachable_probes = EXCLUDED.unreachable_probes,
                    blocked_probes = EXCLUDED.blocked_probes,
                    probe_error_probes = EXCLUDED.probe_error_probes,
                    avg_rtt_ms = EXCLUDED.avg_rtt_ms,
                    calculated_at = now()
                """,
                Date.valueOf(utcDate), Timestamp.from(start), Timestamp.from(end));
    }

    @Transactional
    public boolean tryStartJob(String jobType, LocalDate targetDate) {
        int inserted = jdbcTemplate.update(
                """
                INSERT INTO pc_aggregation_job_log (job_log_id, job_type, target_date, status, started_at)
                VALUES (?, ?, ?, 'RUNNING', now())
                ON CONFLICT (job_type, target_date) DO NOTHING
                """,
                UUID.randomUUID(), jobType, Date.valueOf(targetDate));
        if (inserted == 1) return true;

        try {
            String status = jdbcTemplate.queryForObject(
                    "SELECT status FROM pc_aggregation_job_log WHERE job_type = ? AND target_date = ? FOR UPDATE",
                    String.class,
                    jobType, Date.valueOf(targetDate));
            if ("RUNNING".equals(status)) {
                return false;
            }
            jdbcTemplate.update(
                    """
                    UPDATE pc_aggregation_job_log
                    SET status = 'RUNNING', started_at = now(), completed_at = NULL, message = NULL
                    WHERE job_type = ? AND target_date = ?
                    """,
                    jobType, Date.valueOf(targetDate));
            return true;
        } catch (EmptyResultDataAccessException ex) {
            return false;
        }
    }

    public void finishJob(String jobType,
                          LocalDate targetDate,
                          String status,
                          int pcsProcessed,
                          int recordsProcessed,
                          int failuresCount,
                          long durationMs,
                          String message) {
        jdbcTemplate.update(
                """
                UPDATE pc_aggregation_job_log
                SET status = ?, pcs_processed = ?, records_processed = ?, failures_count = ?,
                    duration_ms = ?, message = ?, completed_at = now()
                WHERE job_type = ? AND target_date = ?
                """,
                status, pcsProcessed, recordsProcessed, failuresCount, durationMs, message,
                jobType, Date.valueOf(targetDate));
    }

    public List<Map<String, Object>> dropExpiredTelemetryPartitions(int retentionDays) {
        return jdbcTemplate.queryForList("SELECT * FROM drop_expired_telemetry_partitions(?)", retentionDays);
    }

    public List<AnalyticsDtos.AggregationJobLogDto> listJobLogs(int limit) {
        return jdbcTemplate.query(
                """
                SELECT job_log_id, job_type, target_date, status, pcs_processed, records_processed,
                       failures_count, duration_ms, message, started_at, completed_at
                FROM pc_aggregation_job_log
                ORDER BY target_date DESC, started_at DESC
                LIMIT ?
                """,
                (rs, rowNum) -> {
                    Timestamp comp = rs.getTimestamp("completed_at");
                    return new AnalyticsDtos.AggregationJobLogDto(
                            rs.getObject("job_log_id", UUID.class),
                            rs.getString("job_type"),
                            rs.getDate("target_date").toLocalDate(),
                            rs.getString("status"),
                            rs.getInt("pcs_processed"),
                            rs.getInt("records_processed"),
                            rs.getInt("failures_count"),
                            rs.getLong("duration_ms"),
                            rs.getString("message"),
                            rs.getTimestamp("started_at").toInstant(),
                            comp == null ? null : comp.toInstant()
                    );
                },
                Math.max(1, Math.min(limit, 100)));
    }

    public AnalyticsDtos.AvailabilitySummaryDto queryAvailabilitySummary(
            LocalDate from, LocalDate to, UUID departmentId, UUID locationId) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT COUNT(DISTINCT a.pc_id) AS pc_cnt,
                       COALESCE(SUM(a.online_seconds), 0) AS on_s,
                       COALESCE(SUM(a.offline_seconds), 0) AS off_s,
                       COALESCE(SUM(a.sleeping_seconds), 0) AS slp_s,
                       COALESCE(SUM(a.hibernating_seconds), 0) AS hib_s,
                       COALESCE(SUM(a.unknown_seconds), 0) AS unk_s,
                       COALESCE(SUM(a.after_hours_online_seconds), 0) AS ah_s,
                       COALESCE(SUM(a.weekend_online_seconds), 0) AS wk_s,
                       COALESCE(SUM(a.holiday_online_seconds), 0) AS hol_s,
                       COALESCE(SUM(a.observed_session_seconds), 0) AS ses_s
                FROM pc_uptime_daily_agg a
                JOIN pc_master m ON m.pc_id = a.pc_id
                WHERE m.is_active = TRUE AND a.aggregation_date >= ? AND a.aggregation_date <= ?
                """);
        List<Object> params = new ArrayList<>(List.of(Date.valueOf(from), Date.valueOf(to)));
        if (departmentId != null) {
            sql.append(" AND m.department_id = ?");
            params.add(departmentId);
        }
        if (locationId != null) {
            sql.append(" AND m.location_id = ?");
            params.add(locationId);
        }
        return jdbcTemplate.queryForObject(sql.toString(), (rs, rowNum) -> {
            long on = rs.getLong("on_s");
            long off = rs.getLong("off_s");
            long unk = rs.getLong("unk_s");
            long total = on + off + rs.getLong("slp_s") + rs.getLong("hib_s") + unk;
            Double avail = (on + off) > 0 ? round2((on * 100.0) / (on + off)) : null;
            double cov = total > 0 ? round2(((total - unk) * 100.0) / total) : 0.0;
            return new AnalyticsDtos.AvailabilitySummaryDto(
                    from, to, rs.getLong("pc_cnt"), on, off, rs.getLong("slp_s"), rs.getLong("hib_s"),
                    unk, rs.getLong("ah_s"), rs.getLong("wk_s"), rs.getLong("hol_s"), rs.getLong("ses_s"),
                    avail, cov);
        }, params.toArray());
    }

    public List<AnalyticsDtos.DailyTrendPoint> queryDailyTrends(
            LocalDate from, LocalDate to, UUID departmentId, UUID locationId) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT a.aggregation_date,
                       COALESCE(SUM(a.online_seconds), 0) AS on_s,
                       COALESCE(SUM(a.offline_seconds), 0) AS off_s,
                       COALESCE(SUM(a.sleeping_seconds), 0) AS slp_s,
                       COALESCE(SUM(a.hibernating_seconds), 0) AS hib_s,
                       COALESCE(SUM(a.unknown_seconds), 0) AS unk_s,
                       COALESCE(SUM(a.after_hours_online_seconds), 0) AS ah_s
                FROM pc_uptime_daily_agg a
                JOIN pc_master m ON m.pc_id = a.pc_id
                WHERE m.is_active = TRUE AND a.aggregation_date >= ? AND a.aggregation_date <= ?
                """);
        List<Object> params = new ArrayList<>(List.of(Date.valueOf(from), Date.valueOf(to)));
        if (departmentId != null) {
            sql.append(" AND m.department_id = ?");
            params.add(departmentId);
        }
        if (locationId != null) {
            sql.append(" AND m.location_id = ?");
            params.add(locationId);
        }
        sql.append(" GROUP BY a.aggregation_date ORDER BY a.aggregation_date ASC");
        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> {
            long on = rs.getLong("on_s");
            long off = rs.getLong("off_s");
            long slp = rs.getLong("slp_s");
            long hib = rs.getLong("hib_s");
            long unk = rs.getLong("unk_s");
            long total = on + off + slp + hib + unk;
            Double avail = (on + off) > 0 ? round2((on * 100.0) / (on + off)) : null;
            double cov = total > 0 ? round2(((total - unk) * 100.0) / total) : 0.0;
            return new AnalyticsDtos.DailyTrendPoint(
                    rs.getDate("aggregation_date").toLocalDate(),
                    on, off, slp, hib, unk, rs.getLong("ah_s"), avail, cov);
        }, params.toArray());
    }

    public List<AnalyticsDtos.GroupAvailabilityDto> queryGroupAvailability(
            boolean byDepartment, LocalDate from, LocalDate to, UUID scopedDeptId) {
        String joinCol = byDepartment ? "department_id" : "location_id";
        String refTable = byDepartment ? "pc_department" : "pc_location";
        StringBuilder sql = new StringBuilder(
                """
                SELECT r.%s AS grp_id, r.code AS grp_code, r.name AS grp_name,
                       COUNT(DISTINCT a.pc_id) AS pc_cnt,
                       COALESCE(SUM(a.online_seconds), 0) AS on_s,
                       COALESCE(SUM(a.offline_seconds), 0) AS off_s,
                       COALESCE(SUM(a.sleeping_seconds), 0) AS slp_s,
                       COALESCE(SUM(a.hibernating_seconds), 0) AS hib_s,
                       COALESCE(SUM(a.unknown_seconds), 0) AS unk_s,
                       COALESCE(SUM(a.after_hours_online_seconds), 0) AS ah_s
                FROM %s r
                JOIN pc_master m ON m.%s = r.%s AND m.is_active = TRUE
                LEFT JOIN pc_uptime_daily_agg a ON a.pc_id = m.pc_id AND a.aggregation_date >= ? AND a.aggregation_date <= ?
                WHERE 1=1
                """.formatted(joinCol, refTable, joinCol, joinCol));
        List<Object> params = new ArrayList<>(List.of(Date.valueOf(from), Date.valueOf(to)));
        if (scopedDeptId != null) {
            sql.append(" AND m.department_id = ?");
            params.add(scopedDeptId);
        }
        sql.append(" GROUP BY r.%s, r.code, r.name ORDER BY r.code ASC".formatted(joinCol));
        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> {
            long on = rs.getLong("on_s");
            long off = rs.getLong("off_s");
            long slp = rs.getLong("slp_s");
            long hib = rs.getLong("hib_s");
            long unk = rs.getLong("unk_s");
            long total = on + off + slp + hib + unk;
            Double avail = (on + off) > 0 ? round2((on * 100.0) / (on + off)) : null;
            double cov = total > 0 ? round2(((total - unk) * 100.0) / total) : 0.0;
            return new AnalyticsDtos.GroupAvailabilityDto(
                    rs.getObject("grp_id", UUID.class),
                    rs.getString("grp_code"),
                    rs.getString("grp_name"),
                    rs.getLong("pc_cnt"),
                    on, off, slp, unk, rs.getLong("ah_s"), avail, cov);
        }, params.toArray());
    }

    public List<AnalyticsDtos.AfterHoursPcRankDto> queryTopAfterHoursPcs(
            LocalDate from, LocalDate to, UUID departmentId, UUID locationId, int limit) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT m.pc_id, m.hostname, m.asset_number, d.code AS dept_code, l.code AS loc_code,
                       SUM(a.after_hours_online_seconds) AS ah_s,
                       SUM(a.weekend_online_seconds) AS wk_s,
                       SUM(a.holiday_online_seconds) AS hol_s,
                       SUM(a.observed_session_seconds) AS ses_s
                FROM pc_uptime_daily_agg a
                JOIN pc_master m ON m.pc_id = a.pc_id
                LEFT JOIN pc_department d ON d.department_id = m.department_id
                LEFT JOIN pc_location l ON l.location_id = m.location_id
                WHERE m.is_active = TRUE AND a.aggregation_date >= ? AND a.aggregation_date <= ?
                """);
        List<Object> params = new ArrayList<>(List.of(Date.valueOf(from), Date.valueOf(to)));
        if (departmentId != null) {
            sql.append(" AND m.department_id = ?");
            params.add(departmentId);
        }
        if (locationId != null) {
            sql.append(" AND m.location_id = ?");
            params.add(locationId);
        }
        sql.append(" GROUP BY m.pc_id, m.hostname, m.asset_number, d.code, l.code HAVING SUM(a.after_hours_online_seconds) > 0 ORDER BY ah_s DESC LIMIT ?");
        params.add(Math.max(1, Math.min(limit, 100)));
        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> new AnalyticsDtos.AfterHoursPcRankDto(
                rs.getObject("pc_id", UUID.class),
                rs.getString("hostname"),
                rs.getString("asset_number"),
                rs.getString("dept_code"),
                rs.getString("loc_code"),
                rs.getLong("ah_s"),
                rs.getLong("wk_s"),
                rs.getLong("hol_s"),
                rs.getLong("ses_s")
        ), params.toArray());
    }

    public List<AnalyticsDtos.DailyUptimeAggregate> queryPcDailyUptime(UUID pcId, LocalDate from, LocalDate to) {
        return jdbcTemplate.query(
                """
                SELECT pc_id, aggregation_date, online_seconds, offline_seconds, sleeping_seconds,
                       hibernating_seconds, unknown_seconds, after_hours_online_seconds,
                       weekend_online_seconds, holiday_online_seconds, observed_session_seconds,
                       availability_percentage, data_coverage_percentage, schedule_id
                FROM pc_uptime_daily_agg
                WHERE pc_id = ? AND aggregation_date >= ? AND aggregation_date <= ?
                ORDER BY aggregation_date ASC
                """,
                (rs, rowNum) -> {
                    Object availObj = rs.getObject("availability_percentage");
                    return new AnalyticsDtos.DailyUptimeAggregate(
                            rs.getObject("pc_id", UUID.class),
                            rs.getDate("aggregation_date").toLocalDate(),
                            rs.getInt("online_seconds"),
                            rs.getInt("offline_seconds"),
                            rs.getInt("sleeping_seconds"),
                            rs.getInt("hibernating_seconds"),
                            rs.getInt("unknown_seconds"),
                            rs.getInt("after_hours_online_seconds"),
                            rs.getInt("weekend_online_seconds"),
                            rs.getInt("holiday_online_seconds"),
                            rs.getInt("observed_session_seconds"),
                            availObj == null ? null : ((Number) availObj).doubleValue(),
                            rs.getDouble("data_coverage_percentage"),
                            rs.getObject("schedule_id", UUID.class)
                    );
                },
                pcId, Date.valueOf(from), Date.valueOf(to));
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}

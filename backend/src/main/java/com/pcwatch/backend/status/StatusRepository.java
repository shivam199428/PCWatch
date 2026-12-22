package com.pcwatch.backend.status;

import com.pcwatch.backend.ping.NetworkStatus;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class StatusRepository {

    private final JdbcTemplate jdbcTemplate;

    public StatusRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record PcStatusRow(
            UUID pcId,
            UUID departmentId,
            StatusEnums.OverallStatus overallStatus,
            StatusEnums.AgentStatus agentStatus,
            NetworkStatus networkStatus,
            StatusEnums.PowerState powerState,
            Instant lastHeartbeatAt,
            Instant lastPingAttemptAt,
            Instant lastPingSuccessAt,
            Integer lastPingRttMs,
            Instant lastBootTime,
            Long lastUptimeSec,
            Double cpuPercent,
            Double ramPercent,
            Double diskPercent,
            Instant sleepStartedAt,
            Instant sleepExpiredAt,
            Instant lastPowerEventAt,
            Instant statusCalculatedAt,
            Instant updatedAt,
            String enrollmentStatus,
            Integer heartbeatIntervalSec,
            Instant enrolledAt
    ) {
    }

    public record SessionHistoryRow(
            UUID sessionId,
            UUID pcId,
            UUID agentId,
            Instant bootTime,
            StatusEnums.SessionState sessionState,
            int activeSessionsCount,
            Instant startedAt,
            Instant lastObservedAt,
            Instant endedAt,
            String endReason,
            String source
    ) {
    }

    @Transactional
    public Optional<PcStatusRow> findForUpdateWithAgent(UUID pcId) {
        try {
            PcStatusRow row = jdbcTemplate.queryForObject(
                    """
                    SELECT s.pc_id, m.department_id, s.overall_status, s.agent_status, s.network_status, s.power_state,
                           s.last_heartbeat_at, s.last_ping_attempt_at, s.last_ping_success_at, s.last_ping_rtt_ms,
                           s.last_boot_time, s.last_uptime_sec, s.cpu_percent, s.ram_percent, s.disk_percent,
                           s.sleep_started_at, s.sleep_expired_at, s.last_power_event_at, s.status_calculated_at, s.updated_at,
                           a.enrollment_status, a.heartbeat_interval_sec, a.enrolled_at
                    FROM pc_status_current s
                    JOIN pc_master m ON m.pc_id = s.pc_id
                    LEFT JOIN pc_agent a ON a.pc_id = s.pc_id AND a.enrollment_status IN ('ACTIVE', 'PENDING_ROTATION', 'REVOKED')
                    WHERE s.pc_id = ?
                    ORDER BY CASE WHEN a.enrollment_status = 'ACTIVE' THEN 0 ELSE 1 END
                    LIMIT 1
                    FOR UPDATE OF s
                    """,
                    STATUS_ROW_MAPPER,
                    pcId);
            return Optional.ofNullable(row);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    public Optional<PcStatusRow> findByPcId(UUID pcId) {
        try {
            PcStatusRow row = jdbcTemplate.queryForObject(
                    """
                    SELECT s.pc_id, m.department_id, s.overall_status, s.agent_status, s.network_status, s.power_state,
                           s.last_heartbeat_at, s.last_ping_attempt_at, s.last_ping_success_at, s.last_ping_rtt_ms,
                           s.last_boot_time, s.last_uptime_sec, s.cpu_percent, s.ram_percent, s.disk_percent,
                           s.sleep_started_at, s.sleep_expired_at, s.last_power_event_at, s.status_calculated_at, s.updated_at,
                           a.enrollment_status, a.heartbeat_interval_sec, a.enrolled_at
                    FROM pc_status_current s
                    JOIN pc_master m ON m.pc_id = s.pc_id
                    LEFT JOIN pc_agent a ON a.pc_id = s.pc_id AND a.enrollment_status IN ('ACTIVE', 'PENDING_ROTATION', 'REVOKED')
                    WHERE s.pc_id = ?
                    ORDER BY CASE WHEN a.enrollment_status = 'ACTIVE' THEN 0 ELSE 1 END
                    LIMIT 1
                    """,
                    STATUS_ROW_MAPPER,
                    pcId);
            return Optional.ofNullable(row);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    public List<PcStatusRow> listStatuses(UUID departmentId, StatusEnums.OverallStatus overallFilter, int limit, int offset) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT s.pc_id, m.department_id, s.overall_status, s.agent_status, s.network_status, s.power_state,
                       s.last_heartbeat_at, s.last_ping_attempt_at, s.last_ping_success_at, s.last_ping_rtt_ms,
                       s.last_boot_time, s.last_uptime_sec, s.cpu_percent, s.ram_percent, s.disk_percent,
                       s.sleep_started_at, s.sleep_expired_at, s.last_power_event_at, s.status_calculated_at, s.updated_at,
                       NULL::varchar AS enrollment_status, 60 AS heartbeat_interval_sec, NULL::timestamptz AS enrolled_at
                FROM pc_status_current s
                JOIN pc_master m ON m.pc_id = s.pc_id
                WHERE m.is_active = TRUE
                """);
        List<Object> params = new ArrayList<>();
        if (departmentId != null) {
            sql.append(" AND m.department_id = ?");
            params.add(departmentId);
        }
        if (overallFilter != null) {
            sql.append(" AND s.overall_status = ?");
            params.add(overallFilter.name());
        }
        sql.append(" ORDER BY s.updated_at DESC LIMIT ? OFFSET ?");
        params.add(Math.max(1, Math.min(limit, 500)));
        params.add(Math.max(0, offset));
        return jdbcTemplate.query(sql.toString(), STATUS_ROW_MAPPER, params.toArray());
    }

    public void updateCalculatedStatus(UUID pcId,
                                       StatusEnums.OverallStatus overallStatus,
                                       StatusEnums.AgentStatus agentStatus,
                                       Instant sleepExpiredAt,
                                       Instant calculatedAt) {
        jdbcTemplate.update(
                """
                UPDATE pc_status_current
                SET overall_status = ?,
                    agent_status = ?,
                    sleep_expired_at = COALESCE(?, sleep_expired_at),
                    status_calculated_at = ?,
                    updated_at = ?
                WHERE pc_id = ?
                """,
                overallStatus.name(),
                agentStatus.name(),
                sleepExpiredAt == null ? null : Timestamp.from(sleepExpiredAt),
                Timestamp.from(calculatedAt),
                Timestamp.from(calculatedAt),
                pcId);
    }

    public void updatePowerObservation(UUID pcId,
                                       StatusEnums.PowerState powerState,
                                       Instant powerEventAt,
                                       Instant sleepStartedAt,
                                       boolean clearSleep,
                                       Instant now) {
        if (clearSleep) {
            jdbcTemplate.update(
                    """
                    UPDATE pc_status_current
                    SET power_state = ?,
                        last_power_event_at = COALESCE(?, last_power_event_at),
                        sleep_started_at = NULL,
                        sleep_expired_at = NULL,
                        updated_at = ?
                    WHERE pc_id = ?
                    """,
                    powerState.name(),
                    powerEventAt == null ? null : Timestamp.from(powerEventAt),
                    Timestamp.from(now),
                    pcId);
        } else {
            jdbcTemplate.update(
                    """
                    UPDATE pc_status_current
                    SET power_state = ?,
                        last_power_event_at = COALESCE(?, last_power_event_at),
                        sleep_started_at = COALESCE(?, sleep_started_at),
                        sleep_expired_at = NULL,
                        updated_at = ?
                    WHERE pc_id = ?
                    """,
                    powerState.name(),
                    powerEventAt == null ? null : Timestamp.from(powerEventAt),
                    sleepStartedAt == null ? null : Timestamp.from(sleepStartedAt),
                    Timestamp.from(now),
                    pcId);
        }
    }

    public List<UUID> findPcIdsNeedingReconciliation(Instant staleHeartbeatCutoff, Instant sleepExpiryCutoff) {
        return jdbcTemplate.queryForList(
                """
                SELECT pc_id
                FROM pc_status_current
                WHERE (overall_status IN ('ONLINE', 'STALE') AND last_heartbeat_at < ?)
                   OR (overall_status = 'SLEEPING' AND sleep_started_at < ?)
                """,
                UUID.class,
                Timestamp.from(staleHeartbeatCutoff),
                Timestamp.from(sleepExpiryCutoff));
    }

    public List<SessionHistoryRow> listSessionsForPc(UUID pcId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return jdbcTemplate.query(
                """
                SELECT session_id, pc_id, agent_id, boot_time, session_state, active_sessions_count,
                       started_at, last_observed_at, ended_at, end_reason, source
                FROM pc_session_history
                WHERE pc_id = ?
                ORDER BY started_at DESC
                LIMIT ?
                """,
                (rs, rowNum) -> {
                    Timestamp bt = rs.getTimestamp("boot_time");
                    Timestamp end = rs.getTimestamp("ended_at");
                    return new SessionHistoryRow(
                            rs.getObject("session_id", UUID.class),
                            rs.getObject("pc_id", UUID.class),
                            rs.getObject("agent_id", UUID.class),
                            bt == null ? null : bt.toInstant(),
                            StatusEnums.SessionState.valueOf(rs.getString("session_state")),
                            rs.getInt("active_sessions_count"),
                            rs.getTimestamp("started_at").toInstant(),
                            rs.getTimestamp("last_observed_at").toInstant(),
                            end == null ? null : end.toInstant(),
                            rs.getString("end_reason"),
                            rs.getString("source")
                    );
                },
                pcId, safeLimit);
    }

    public record FleetStatusSummary(
            long totalPcs,
            Map<String, Long> overallCounts,
            Map<String, Long> agentCounts,
            Map<String, Long> networkCounts,
            Map<String, Long> powerCounts,
            Instant latestHeartbeatAt,
            Instant latestPingAttemptAt,
            Instant latestStatusCalculatedAt
    ) {
    }

    public FleetStatusSummary getFleetStatusSummary(UUID departmentId) {
        String deptFilter = departmentId != null ? " AND m.department_id = ?" : "";
        Object[] args = departmentId != null ? new Object[]{departmentId} : new Object[]{};

        Long totalPcs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pc_master m WHERE m.is_active = TRUE" + deptFilter,
                Long.class, args);

        Map<String, Long> overallCounts = queryCountMap(
                "SELECT COALESCE(s.overall_status, 'UNKNOWN') AS k, COUNT(*) AS c FROM pc_master m LEFT JOIN pc_status_current s ON s.pc_id = m.pc_id WHERE m.is_active = TRUE" + deptFilter + " GROUP BY k",
                args);
        Map<String, Long> agentCounts = queryCountMap(
                "SELECT COALESCE(s.agent_status, 'NOT_ENROLLED') AS k, COUNT(*) AS c FROM pc_master m LEFT JOIN pc_status_current s ON s.pc_id = m.pc_id WHERE m.is_active = TRUE" + deptFilter + " GROUP BY k",
                args);
        Map<String, Long> networkCounts = queryCountMap(
                "SELECT COALESCE(s.network_status, 'UNKNOWN') AS k, COUNT(*) AS c FROM pc_master m LEFT JOIN pc_status_current s ON s.pc_id = m.pc_id WHERE m.is_active = TRUE" + deptFilter + " GROUP BY k",
                args);
        Map<String, Long> powerCounts = queryCountMap(
                "SELECT COALESCE(s.power_state, 'UNKNOWN') AS k, COUNT(*) AS c FROM pc_master m LEFT JOIN pc_status_current s ON s.pc_id = m.pc_id WHERE m.is_active = TRUE" + deptFilter + " GROUP BY k",
                args);

        var latest = jdbcTemplate.queryForMap(
                "SELECT MAX(s.last_heartbeat_at) AS hb, MAX(s.last_ping_attempt_at) AS ping, MAX(s.status_calculated_at) AS calc FROM pc_status_current s JOIN pc_master m ON m.pc_id = s.pc_id WHERE m.is_active = TRUE" + deptFilter,
                args);

        return new FleetStatusSummary(
                totalPcs == null ? 0L : totalPcs,
                overallCounts,
                agentCounts,
                networkCounts,
                powerCounts,
                toInstantObj(latest.get("hb")),
                toInstantObj(latest.get("ping")),
                toInstantObj(latest.get("calc"))
        );
    }

    private Map<String, Long> queryCountMap(String sql, Object[] args) {
        Map<String, Long> result = new java.util.LinkedHashMap<>();
        jdbcTemplate.query(sql, rs -> {
            result.put(rs.getString("k"), rs.getLong("c"));
        }, args);
        return result;
    }

    private static Instant toInstantObj(Object o) {
        if (o instanceof Timestamp ts) {
            return ts.toInstant();
        }
        return null;
    }

    private static Instant toInstant(ResultSet rs, String col) throws SQLException {
        Timestamp ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }

    private static Double toDouble(ResultSet rs, String col) throws SQLException {
        Object o = rs.getObject(col);
        return o == null ? null : ((Number) o).doubleValue();
    }

    private static final RowMapper<PcStatusRow> STATUS_ROW_MAPPER = (rs, rowNum) -> {
        Object rttObj = rs.getObject("last_ping_rtt_ms");
        Object uptimeObj = rs.getObject("last_uptime_sec");
        Object hbIntObj = rs.getObject("heartbeat_interval_sec");
        return new PcStatusRow(
                rs.getObject("pc_id", UUID.class),
                rs.getObject("department_id", UUID.class),
                StatusEnums.OverallStatus.valueOf(rs.getString("overall_status")),
                StatusEnums.AgentStatus.valueOf(rs.getString("agent_status")),
                NetworkStatus.valueOf(rs.getString("network_status")),
                StatusEnums.PowerState.valueOf(rs.getString("power_state")),
                toInstant(rs, "last_heartbeat_at"),
                toInstant(rs, "last_ping_attempt_at"),
                toInstant(rs, "last_ping_success_at"),
                rttObj == null ? null : ((Number) rttObj).intValue(),
                toInstant(rs, "last_boot_time"),
                uptimeObj == null ? null : ((Number) uptimeObj).longValue(),
                toDouble(rs, "cpu_percent"),
                toDouble(rs, "ram_percent"),
                toDouble(rs, "disk_percent"),
                toInstant(rs, "sleep_started_at"),
                toInstant(rs, "sleep_expired_at"),
                toInstant(rs, "last_power_event_at"),
                toInstant(rs, "status_calculated_at"),
                toInstant(rs, "updated_at"),
                rs.getString("enrollment_status"),
                hbIntObj == null ? 60 : ((Number) hbIntObj).intValue(),
                toInstant(rs, "enrolled_at")
        );
    };
}

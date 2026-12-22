package com.pcwatch.backend.report;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Repository
public class ReportRepository {

    private static final DateTimeFormatter UTC_ISO = DateTimeFormatter.ISO_INSTANT;
    private final JdbcTemplate jdbcTemplate;

    public ReportRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record ReportDataset(
            List<String> columns,
            List<List<Object>> rows,
            boolean exceedsLimit
    ) {
    }

    public ReportDataset queryReport(ReportDtos.ReportFilter filter, int maxRows) {
        return switch (filter.category()) {
            case INVENTORY -> queryInventory(filter, maxRows);
            case AVAILABILITY -> queryAvailability(filter, maxRows);
            case AFTER_HOURS -> queryAfterHours(filter, maxRows);
            case NETWORK -> queryNetwork(filter, maxRows);
            case AGENT_HEALTH -> queryAgentHealth(filter, maxRows);
            case REMOTE_POWER -> queryRemotePower(filter, maxRows);
            case IMPORT_HISTORY -> queryImportHistory(filter, maxRows);
        };
    }

    private ReportDataset queryInventory(ReportDtos.ReportFilter f, int maxRows) {
        List<String> cols = List.of(
                "PC ID", "Asset Number", "Serial Number", "Hostname", "IP Address", "MAC Address",
                "OS Family", "OS Name", "Department", "Location", "Enrollment Status", "Agent Version",
                "Network Status", "Agent Status", "Overall Status", "Last Heartbeat (UTC)", "Last Observed (UTC)"
        );
        StringBuilder sql = new StringBuilder(
                """
                SELECT p.pc_id, p.asset_number, p.serial_number, p.hostname,
                       HOST(p.ip_address) AS ip_address, p.mac_address, p.os_family, p.os_name,
                       d.code AS dept_code, l.code AS loc_code,
                       COALESCE(a.enrollment_status, 'NOT_ENROLLED') AS enrollment_status,
                       a.agent_version,
                       COALESCE(s.network_status, 'UNKNOWN') AS network_status,
                       COALESCE(s.agent_status, 'NOT_ENROLLED') AS agent_status,
                       COALESCE(s.overall_status, 'UNKNOWN') AS overall_status,
                       s.last_heartbeat_at,
                       GREATEST(s.last_heartbeat_at, s.last_ping_success_at, s.updated_at) AS last_observed_at
                FROM pc_master p
                LEFT JOIN pc_department d ON d.department_id = p.department_id
                LEFT JOIN pc_location l ON l.location_id = p.location_id
                LEFT JOIN pc_agent a ON a.pc_id = p.pc_id AND a.enrollment_status IN ('ACTIVE', 'PENDING_ROTATION')
                LEFT JOIN pc_status_current s ON s.pc_id = p.pc_id
                WHERE p.is_active = TRUE
                """);
        List<Object> params = new ArrayList<>();
        appendPcFilters(sql, params, f, "p", "s");
        sql.append(" ORDER BY p.hostname ASC NULLS LAST, p.pc_id ASC LIMIT ?");
        params.add(maxRows + 1);

        return executeBounded(cols, sql.toString(), params, maxRows, rs -> List.of(
                str(rs.getObject("pc_id")),
                str(rs.getString("asset_number")),
                str(rs.getString("serial_number")),
                str(rs.getString("hostname")),
                str(rs.getString("ip_address")),
                str(rs.getString("mac_address")),
                str(rs.getString("os_family")),
                str(rs.getString("os_name")),
                str(rs.getString("dept_code")),
                str(rs.getString("loc_code")),
                str(rs.getString("enrollment_status")),
                str(rs.getString("agent_version")),
                str(rs.getString("network_status")),
                str(rs.getString("agent_status")),
                str(rs.getString("overall_status")),
                ts(rs, "last_heartbeat_at"),
                ts(rs, "last_observed_at")
        ));
    }

    private ReportDataset queryAvailability(ReportDtos.ReportFilter f, int maxRows) {
        List<String> cols = List.of(
                "PC ID", "Hostname", "Asset Number", "Department", "Location", "Reporting Date (UTC)",
                "Online (sec)", "Confirmed Offline (sec)", "Sleeping (sec)", "Hibernating (sec)",
                "Unknown (sec)", "Availability (%)", "Data Coverage (%)"
        );
        StringBuilder sql = new StringBuilder(
                """
                SELECT u.pc_id, p.hostname, p.asset_number, d.code AS dept_code, l.code AS loc_code,
                       u.aggregation_date, u.online_seconds, u.offline_seconds, u.sleeping_seconds,
                       u.hibernating_seconds, u.unknown_seconds,
                       CASE WHEN (u.online_seconds + u.offline_seconds) > 0
                            THEN ROUND((u.online_seconds::numeric / (u.online_seconds + u.offline_seconds)) * 100.0, 2)
                            ELSE NULL END AS availability_pct,
                       u.data_coverage_percentage
                FROM pc_uptime_daily_agg u
                JOIN pc_master p ON p.pc_id = u.pc_id
                LEFT JOIN pc_department d ON d.department_id = p.department_id
                LEFT JOIN pc_location l ON l.location_id = p.location_id
                LEFT JOIN pc_status_current s ON s.pc_id = p.pc_id
                WHERE u.aggregation_date >= ? AND u.aggregation_date <= ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(Date.valueOf(f.fromDate()));
        params.add(Date.valueOf(f.toDate()));
        appendPcFilters(sql, params, f, "p", "s");
        sql.append(" ORDER BY u.aggregation_date DESC, p.hostname ASC NULLS LAST LIMIT ?");
        params.add(maxRows + 1);

        return executeBounded(cols, sql.toString(), params, maxRows, rs -> {
            Double avail = rs.getObject("availability_pct") == null ? null : rs.getDouble("availability_pct");
            Double cov = rs.getObject("data_coverage_percentage") == null ? null : rs.getDouble("data_coverage_percentage");
            return List.of(
                    str(rs.getObject("pc_id")),
                    str(rs.getString("hostname")),
                    str(rs.getString("asset_number")),
                    str(rs.getString("dept_code")),
                    str(rs.getString("loc_code")),
                    rs.getDate("aggregation_date").toLocalDate().toString(),
                    rs.getLong("online_seconds"),
                    rs.getLong("offline_seconds"),
                    rs.getLong("sleeping_seconds"),
                    rs.getLong("hibernating_seconds"),
                    rs.getLong("unknown_seconds"),
                    avail != null ? avail : "N/A",
                    cov != null ? cov : "N/A"
            );
        });
    }

    private ReportDataset queryAfterHours(ReportDtos.ReportFilter f, int maxRows) {
        List<String> cols = List.of(
                "PC ID", "Hostname", "Department", "Location", "Reporting Date (UTC)",
                "After-Hours Online (sec)", "Weekend Online (sec)", "Holiday Online (sec)",
                "Observed User Session (sec)"
        );
        StringBuilder sql = new StringBuilder(
                """
                SELECT u.pc_id, p.hostname, d.code AS dept_code, l.code AS loc_code, u.aggregation_date,
                       u.after_hours_online_seconds, u.weekend_online_seconds, u.holiday_online_seconds,
                       u.observed_session_seconds
                FROM pc_uptime_daily_agg u
                JOIN pc_master p ON p.pc_id = u.pc_id
                LEFT JOIN pc_department d ON d.department_id = p.department_id
                LEFT JOIN pc_location l ON l.location_id = p.location_id
                LEFT JOIN pc_status_current s ON s.pc_id = p.pc_id
                WHERE u.aggregation_date >= ? AND u.aggregation_date <= ?
                  AND (u.after_hours_online_seconds > 0 OR u.weekend_online_seconds > 0 OR u.holiday_online_seconds > 0 OR u.observed_session_seconds > 0)
                """);
        List<Object> params = new ArrayList<>();
        params.add(Date.valueOf(f.fromDate()));
        params.add(Date.valueOf(f.toDate()));
        appendPcFilters(sql, params, f, "p", "s");
        sql.append(" ORDER BY u.aggregation_date DESC, u.after_hours_online_seconds DESC LIMIT ?");
        params.add(maxRows + 1);

        return executeBounded(cols, sql.toString(), params, maxRows, rs -> List.of(
                str(rs.getObject("pc_id")),
                str(rs.getString("hostname")),
                str(rs.getString("dept_code")),
                str(rs.getString("loc_code")),
                rs.getDate("aggregation_date").toLocalDate().toString(),
                rs.getLong("after_hours_online_seconds"),
                rs.getLong("weekend_online_seconds"),
                rs.getLong("holiday_online_seconds"),
                rs.getLong("observed_session_seconds")
        ));
    }

    private ReportDataset queryNetwork(ReportDtos.ReportFilter f, int maxRows) {
        List<String> cols = List.of(
                "PC ID", "Hostname", "Department", "Location", "Probe Date (UTC)",
                "Total Probes", "Reachable Probes", "Timeout / No-Reply Probes", "Host Unreachable Probes",
                "Probe Errors", "ICMP Blocked Probes", "Avg RTT (ms)", "Probe Coverage (%)"
        );
        StringBuilder sql = new StringBuilder(
                """
                SELECT g.pc_id, p.hostname, d.code AS dept_code, l.code AS loc_code, g.aggregation_date,
                       g.total_probes, g.reachable_probes, g.timeout_probes, g.unreachable_probes,
                       g.probe_error_probes, g.blocked_probes, g.avg_rtt_ms,
                       CASE WHEN g.total_probes > 0
                            THEN ROUND((g.reachable_probes::numeric / g.total_probes) * 100.0, 2)
                            ELSE NULL END AS coverage_pct
                FROM pc_ping_daily_agg g
                JOIN pc_master p ON p.pc_id = g.pc_id
                LEFT JOIN pc_department d ON d.department_id = p.department_id
                LEFT JOIN pc_location l ON l.location_id = p.location_id
                LEFT JOIN pc_status_current s ON s.pc_id = p.pc_id
                WHERE g.aggregation_date >= ? AND g.aggregation_date <= ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(Date.valueOf(f.fromDate()));
        params.add(Date.valueOf(f.toDate()));
        appendPcFilters(sql, params, f, "p", "s");
        sql.append(" ORDER BY g.aggregation_date DESC, p.hostname ASC NULLS LAST LIMIT ?");
        params.add(maxRows + 1);

        return executeBounded(cols, sql.toString(), params, maxRows, rs -> List.of(
                str(rs.getObject("pc_id")),
                str(rs.getString("hostname")),
                str(rs.getString("dept_code")),
                str(rs.getString("loc_code")),
                rs.getDate("aggregation_date").toLocalDate().toString(),
                rs.getInt("total_probes"),
                rs.getInt("reachable_probes"),
                rs.getInt("timeout_probes"),
                rs.getInt("unreachable_probes"),
                rs.getInt("probe_error_probes"),
                rs.getInt("blocked_probes"),
                rs.getObject("avg_rtt_ms") != null ? rs.getDouble("avg_rtt_ms") : "N/A",
                rs.getObject("coverage_pct") != null ? rs.getDouble("coverage_pct") : "N/A"
        ));
    }

    private ReportDataset queryAgentHealth(ReportDtos.ReportFilter f, int maxRows) {
        List<String> cols = List.of(
                "Agent ID", "PC ID", "Hostname", "Department", "Location", "Installation ID",
                "Enrollment Status", "Agent Version", "Min Supported Version", "Version Compliant",
                "Last Heartbeat (UTC)", "Token Expires (UTC)", "Consecutive Errors", "Revoked At (UTC)"
        );
        String minVer = jdbcTemplate.query(
                "SELECT config_value FROM system_config WHERE config_key = 'agent.min_supported_version'",
                (rs, rowNum) -> rs.getString("config_value")).stream().findFirst().orElse("0.5.0");

        StringBuilder sql = new StringBuilder(
                """
                SELECT a.agent_id, a.pc_id, p.hostname, d.code AS dept_code, l.code AS loc_code,
                       a.installation_id, a.enrollment_status, a.agent_version,
                       a.last_heartbeat_at, a.token_expires_at, a.consecutive_errors, a.revoked_at
                FROM pc_agent a
                LEFT JOIN pc_master p ON p.pc_id = a.pc_id
                LEFT JOIN pc_department d ON d.department_id = p.department_id
                LEFT JOIN pc_location l ON l.location_id = p.location_id
                LEFT JOIN pc_status_current s ON s.pc_id = p.pc_id
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        if (f.departmentId() != null) {
            sql.append(" AND p.department_id = ?");
            params.add(f.departmentId());
        }
        if (f.locationId() != null) {
            sql.append(" AND p.location_id = ?");
            params.add(f.locationId());
        }
        if (f.pcId() != null) {
            sql.append(" AND a.pc_id = ?");
            params.add(f.pcId());
        }
        if (f.agentStatus() != null && !f.agentStatus().isBlank()) {
            sql.append(" AND a.enrollment_status = ?");
            params.add(f.agentStatus().trim().toUpperCase());
        }
        sql.append(" ORDER BY a.enrolled_at DESC LIMIT ?");
        params.add(maxRows + 1);

        return executeBounded(cols, sql.toString(), params, maxRows, rs -> {
            String ver = rs.getString("agent_version");
            boolean compliant = ver != null && ver.compareTo(minVer) >= 0;
            return List.of(
                    str(rs.getObject("agent_id")),
                    str(rs.getObject("pc_id")),
                    str(rs.getString("hostname")),
                    str(rs.getString("dept_code")),
                    str(rs.getString("loc_code")),
                    str(rs.getObject("installation_id")),
                    str(rs.getString("enrollment_status")),
                    str(ver),
                    minVer,
                    compliant ? "YES" : "NO",
                    ts(rs, "last_heartbeat_at"),
                    ts(rs, "token_expires_at"),
                    rs.getInt("consecutive_errors"),
                    ts(rs, "revoked_at")
            );
        });
    }

    private ReportDataset queryRemotePower(ReportDtos.ReportFilter f, int maxRows) {
        List<String> cols = List.of(
                "Command ID", "Batch ID", "Operation", "Requester", "PC ID", "Hostname",
                "Department", "Location", "Created At (UTC)", "Scheduled For (UTC)",
                "Execution Gate At (UTC)", "Final State", "Result Message", "Latest Audit Seq"
        );
        Instant fromTs = f.fromDate().atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant toTs = f.toDate().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        StringBuilder sql = new StringBuilder(
                """
                SELECT c.command_id, c.batch_id, c.operation, u.username AS requester,
                       c.pc_id, p.hostname, d.code AS dept_code, l.code AS loc_code,
                       c.created_at, c.scheduled_for, c.execution_auth_consumed_at,
                       c.status, c.result_message,
                       (SELECT MAX(ca.chain_seq) FROM pc_command_audit ca WHERE ca.command_id = c.command_id) AS latest_audit_seq
                FROM pc_command c
                JOIN pc_command_batch b ON b.batch_id = c.batch_id
                JOIN app_user u ON u.user_id = b.requested_by
                JOIN pc_master p ON p.pc_id = c.pc_id
                LEFT JOIN pc_department d ON d.department_id = p.department_id
                LEFT JOIN pc_location l ON l.location_id = p.location_id
                LEFT JOIN pc_status_current s ON s.pc_id = p.pc_id
                WHERE c.created_at >= ? AND c.created_at < ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(Timestamp.from(fromTs));
        params.add(Timestamp.from(toTs));
        appendPcFilters(sql, params, f, "p", "s");
        if (f.commandStatus() != null && !f.commandStatus().isBlank()) {
            sql.append(" AND c.status = ?");
            params.add(f.commandStatus().trim().toUpperCase());
        }
        sql.append(" ORDER BY c.created_at DESC LIMIT ?");
        params.add(maxRows + 1);

        return executeBounded(cols, sql.toString(), params, maxRows, rs -> List.of(
                str(rs.getObject("command_id")),
                str(rs.getObject("batch_id")),
                str(rs.getString("operation")),
                str(rs.getString("requester")),
                str(rs.getObject("pc_id")),
                str(rs.getString("hostname")),
                str(rs.getString("dept_code")),
                str(rs.getString("loc_code")),
                ts(rs, "created_at"),
                ts(rs, "scheduled_for"),
                ts(rs, "execution_auth_consumed_at"),
                str(rs.getString("status")),
                str(rs.getString("result_message")),
                rs.getObject("latest_audit_seq") != null ? rs.getLong("latest_audit_seq") : ""
        ));
    }

    private ReportDataset queryImportHistory(ReportDtos.ReportFilter f, int maxRows) {
        List<String> cols = List.of(
                "Import ID", "Requester", "Source Filename", "Imported At (UTC)",
                "Total Rows", "Created Rows", "Updated Rows", "Failed Rows", "Import Status"
        );
        Instant fromTs = f.fromDate().atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant toTs = f.toDate().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        StringBuilder sql = new StringBuilder(
                """
                SELECT h.import_id, u.username AS requester, h.file_name, h.imported_at,
                       h.total_rows, h.created_count, h.updated_count, h.error_count
                FROM pc_import_history h
                JOIN app_user u ON u.user_id = h.uploaded_by
                WHERE h.imported_at >= ? AND h.imported_at < ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(Timestamp.from(fromTs));
        params.add(Timestamp.from(toTs));
        if (f.departmentId() != null) {
            sql.append(" AND u.department_id = ?");
            params.add(f.departmentId());
        }
        sql.append(" ORDER BY h.imported_at DESC LIMIT ?");
        params.add(maxRows + 1);

        return executeBounded(cols, sql.toString(), params, maxRows, rs -> {
            int total = rs.getInt("total_rows");
            int errors = rs.getInt("error_count");
            String status = errors == 0 ? "COMPLETED" : (errors < total ? "PARTIAL" : "FAILED");
            return List.of(
                    str(rs.getObject("import_id")),
                    str(rs.getString("requester")),
                    str(rs.getString("file_name")),
                    ts(rs, "imported_at"),
                    total,
                    rs.getInt("created_count"),
                    rs.getInt("updated_count"),
                    errors,
                    status
            );
        });
    }

    private void appendPcFilters(StringBuilder sql,
                                 List<Object> params,
                                 ReportDtos.ReportFilter f,
                                 String pcAlias,
                                 String statusAlias) {
        if (f.departmentId() != null) {
            sql.append(" AND ").append(pcAlias).append(".department_id = ?");
            params.add(f.departmentId());
        }
        if (f.locationId() != null) {
            sql.append(" AND ").append(pcAlias).append(".location_id = ?");
            params.add(f.locationId());
        }
        if (f.pcId() != null) {
            sql.append(" AND ").append(pcAlias).append(".pc_id = ?");
            params.add(f.pcId());
        }
        if (f.osFamily() != null && !f.osFamily().isBlank()) {
            sql.append(" AND ").append(pcAlias).append(".os_family = ?");
            params.add(f.osFamily().trim().toUpperCase());
        }
        if (f.agentStatus() != null && !f.agentStatus().isBlank()) {
            sql.append(" AND ").append(statusAlias).append(".agent_status = ?");
            params.add(f.agentStatus().trim().toUpperCase());
        }
        if (f.networkStatus() != null && !f.networkStatus().isBlank()) {
            sql.append(" AND ").append(statusAlias).append(".network_status = ?");
            params.add(f.networkStatus().trim().toUpperCase());
        }
        if (f.overallStatus() != null && !f.overallStatus().isBlank()) {
            sql.append(" AND ").append(statusAlias).append(".overall_status = ?");
            params.add(f.overallStatus().trim().toUpperCase());
        }
    }

    @FunctionalInterface
    private interface RowMapperFn {
        List<Object> map(ResultSet rs) throws SQLException;
    }

    private ReportDataset executeBounded(List<String> cols,
                                         String sql,
                                         List<Object> params,
                                         int maxRows,
                                         RowMapperFn mapper) {
        List<List<Object>> rows = new ArrayList<>();
        jdbcTemplate.query(con -> {
            var ps = con.prepareStatement(sql);
            ps.setFetchSize(500);
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            return ps;
        }, rs -> {
            if (rows.size() <= maxRows) {
                rows.add(mapper.map(rs));
            }
        });
        boolean exceeds = rows.size() > maxRows;
        if (exceeds) {
            return new ReportDataset(cols, rows.subList(0, maxRows), true);
        }
        return new ReportDataset(cols, rows, false);
    }

    private static String str(Object v) {
        return v == null ? "" : v.toString();
    }

    private static String ts(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? "" : UTC_ISO.format(t.toInstant());
    }
}

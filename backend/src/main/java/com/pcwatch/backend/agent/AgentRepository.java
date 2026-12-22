package com.pcwatch.backend.agent;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class AgentRepository {

    private final JdbcTemplate jdbcTemplate;

    public AgentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public record EnrollmentRow(
            UUID enrollmentId,
            UUID targetPcId,
            String label,
            int maxUses,
            int usedCount,
            Instant expiresAt,
            boolean isRevoked
    ) {
    }

    public record AgentAuthRow(
            UUID agentId,
            UUID pcId,
            UUID installationId,
            String enrollmentStatus,
            String agentVersion,
            Instant tokenExpiresAt,
            int heartbeatIntervalSec,
            int fastPollIntervalSec,
            boolean metricsEnabled
    ) {
    }

    public void insertEnrollment(UUID enrollmentId,
                                 String tokenHash,
                                 UUID targetPcId,
                                 String label,
                                 int maxUses,
                                 Instant expiresAt,
                                 UUID createdBy) {
        jdbcTemplate.update(
                """
                INSERT INTO pc_agent_enrollment
                    (enrollment_id, token_hash, target_pc_id, label, max_uses, used_count, expires_at, created_by)
                VALUES (?, ?, ?, ?, ?, 0, ?, ?)
                """,
                enrollmentId, tokenHash, targetPcId, label, maxUses, Timestamp.from(expiresAt), createdBy);
    }

    public Optional<EnrollmentRow> findEnrollmentForUpdateByHash(String tokenHash) {
        try {
            EnrollmentRow row = jdbcTemplate.queryForObject(
                    """
                    SELECT enrollment_id, target_pc_id, label, max_uses, used_count, expires_at, is_revoked
                    FROM pc_agent_enrollment
                    WHERE token_hash = ?
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> new EnrollmentRow(
                            rs.getObject("enrollment_id", UUID.class),
                            rs.getObject("target_pc_id", UUID.class),
                            rs.getString("label"),
                            rs.getInt("max_uses"),
                            rs.getInt("used_count"),
                            rs.getTimestamp("expires_at").toInstant(),
                            rs.getBoolean("is_revoked")
                    ),
                    tokenHash);
            return Optional.ofNullable(row);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    public void incrementEnrollmentUsage(UUID enrollmentId) {
        jdbcTemplate.update(
                "UPDATE pc_agent_enrollment SET used_count = used_count + 1 WHERE enrollment_id = ?",
                enrollmentId);
    }

    public boolean activePcExists(UUID pcId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pc_master WHERE pc_id = ? AND is_active = TRUE",
                Integer.class,
                pcId);
        return count != null && count > 0;
    }

    public Optional<String> findAgentStatusByInstallationId(UUID installationId) {
        try {
            String status = jdbcTemplate.queryForObject(
                    "SELECT enrollment_status FROM pc_agent WHERE installation_id = ?",
                    String.class,
                    installationId);
            return Optional.ofNullable(status);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    public int markPriorActiveAgentsReplaced(UUID pcId) {
        return jdbcTemplate.update(
                """
                UPDATE pc_agent
                SET enrollment_status = 'REPLACED', updated_at = now()
                WHERE pc_id = ? AND enrollment_status IN ('ACTIVE', 'PENDING_ROTATION')
                """,
                pcId);
    }

    public void insertAgent(UUID agentId,
                            UUID pcId,
                            UUID enrollmentId,
                            UUID installationId,
                            String apiTokenHash,
                            String osFamily,
                            String hostname,
                            String ipAddress,
                            String macAddress,
                            String serialNumber,
                            String osName,
                            String osVersion,
                            String agentVersion,
                            String serviceAccount,
                            int heartbeatIntervalSec,
                            int fastPollIntervalSec,
                            boolean metricsEnabled,
                            String enrollmentStatus,
                            Instant tokenExpiresAt,
                            Instant enrolledAt) {
        jdbcTemplate.update(
                """
                INSERT INTO pc_agent (
                    agent_id, pc_id, enrollment_id, installation_id, api_token_hash,
                    os_family, hostname, ip_address, mac_address, serial_number,
                    os_name, os_version, agent_version, service_account,
                    heartbeat_interval_sec, fast_poll_interval_sec, metrics_enabled,
                    enrollment_status, token_expires_at, agent_health_status, enrolled_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, ?,
                    ?, ?, CAST(? AS INET), CAST(? AS MACADDR), ?,
                    ?, ?, ?, ?,
                    ?, ?, ?,
                    ?, ?, 'HEALTHY', ?, ?
                )
                """,
                agentId, pcId, enrollmentId, installationId, apiTokenHash,
                osFamily, hostname, blankToNull(ipAddress), blankToNull(macAddress), blankToNull(serialNumber),
                blankToNull(osName), blankToNull(osVersion), agentVersion, blankToNull(serviceAccount),
                heartbeatIntervalSec, fastPollIntervalSec, metricsEnabled,
                enrollmentStatus, Timestamp.from(tokenExpiresAt), Timestamp.from(enrolledAt), Timestamp.from(enrolledAt));
    }

    public Optional<AgentAuthRow> findAgentByTokenHash(String apiTokenHash) {
        try {
            AgentAuthRow row = jdbcTemplate.queryForObject(
                    """
                    SELECT agent_id, pc_id, installation_id, enrollment_status, agent_version,
                           token_expires_at, heartbeat_interval_sec, fast_poll_interval_sec, metrics_enabled
                    FROM pc_agent
                    WHERE api_token_hash = ?
                    """,
                    (rs, rowNum) -> {
                        Timestamp exp = rs.getTimestamp("token_expires_at");
                        return new AgentAuthRow(
                                rs.getObject("agent_id", UUID.class),
                                rs.getObject("pc_id", UUID.class),
                                rs.getObject("installation_id", UUID.class),
                                rs.getString("enrollment_status"),
                                rs.getString("agent_version"),
                                exp == null ? null : exp.toInstant(),
                                rs.getInt("heartbeat_interval_sec"),
                                rs.getInt("fast_poll_interval_sec"),
                                rs.getBoolean("metrics_enabled")
                        );
                    },
                    apiTokenHash);
            return Optional.ofNullable(row);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    public Optional<AgentAuthRow> findAgentConfigById(UUID agentId) {
        try {
            AgentAuthRow row = jdbcTemplate.queryForObject(
                    """
                    SELECT agent_id, pc_id, installation_id, enrollment_status, agent_version,
                           token_expires_at, heartbeat_interval_sec, fast_poll_interval_sec, metrics_enabled
                    FROM pc_agent
                    WHERE agent_id = ?
                    """,
                    (rs, rowNum) -> {
                        Timestamp exp = rs.getTimestamp("token_expires_at");
                        return new AgentAuthRow(
                                rs.getObject("agent_id", UUID.class),
                                rs.getObject("pc_id", UUID.class),
                                rs.getObject("installation_id", UUID.class),
                                rs.getString("enrollment_status"),
                                rs.getString("agent_version"),
                                exp == null ? null : exp.toInstant(),
                                rs.getInt("heartbeat_interval_sec"),
                                rs.getInt("fast_poll_interval_sec"),
                                rs.getBoolean("metrics_enabled")
                        );
                    },
                    agentId);
            return Optional.ofNullable(row);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    public String getSystemConfig(String key, String defaultValue) {
        try {
            String val = jdbcTemplate.queryForObject(
                    "SELECT config_value FROM system_config WHERE config_key = ?",
                    String.class,
                    key);
            return val != null ? val : defaultValue;
        } catch (EmptyResultDataAccessException ex) {
            return defaultValue;
        }
    }

    public List<AgentDtos.TrustedCommandKeyDto> listTrustedCommandKeys() {
        return jdbcTemplate.query(
                """
                SELECT key_id, key_purpose, public_key_ed25519, status
                FROM pc_signing_key_metadata
                WHERE key_purpose = 'COMMAND_SIGNING' AND status IN ('ACTIVE', 'VERIFY_ONLY', 'REVOKED')
                ORDER BY created_at DESC
                """,
                (rs, rowNum) -> new AgentDtos.TrustedCommandKeyDto(
                        rs.getString("key_id"),
                        rs.getString("key_purpose"),
                        rs.getString("public_key_ed25519"),
                        rs.getString("status")
                ));
    }

    public boolean tryInsertHeartbeatDedup(UUID agentId, UUID idempotencyKey, String requestHash, Instant receivedAt) {
        int inserted = jdbcTemplate.update(
                """
                INSERT INTO pc_heartbeat_dedup (agent_id, heartbeat_idempotency_key, request_hash, received_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (agent_id, heartbeat_idempotency_key) DO NOTHING
                """,
                agentId, idempotencyKey, requestHash, Timestamp.from(receivedAt));
        return inserted == 1;
    }

    public Optional<String> findHeartbeatDedupHash(UUID agentId, UUID idempotencyKey) {
        try {
            return Optional.ofNullable(jdbcTemplate.queryForObject(
                    "SELECT request_hash FROM pc_heartbeat_dedup WHERE agent_id = ? AND heartbeat_idempotency_key = ?",
                    String.class,
                    agentId, idempotencyKey));
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    public void insertHeartbeat(UUID pcId,
                                UUID agentId,
                                UUID idempotencyKey,
                                Instant receivedAt,
                                Instant agentTimestamp,
                                Instant bootTime,
                                long uptimeSec,
                                Double cpuPercent,
                                Double ramPercent,
                                Double diskPercent,
                                String ipAddress,
                                int activeSessionsCount,
                                String agentVersion) {
        jdbcTemplate.update(
                """
                INSERT INTO pc_heartbeat (
                    pc_id, agent_id, heartbeat_idempotency_key, received_at, agent_timestamp,
                    boot_time, uptime_sec, cpu_percent, ram_percent, disk_percent,
                    ip_address, active_sessions_count, agent_version
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS INET), ?, ?)
                """,
                pcId, agentId, idempotencyKey, Timestamp.from(receivedAt), Timestamp.from(agentTimestamp),
                bootTime == null ? null : Timestamp.from(bootTime), uptimeSec, cpuPercent, ramPercent, diskPercent,
                blankToNull(ipAddress), activeSessionsCount, agentVersion);
    }

    public void insertPowerEventIdempotent(UUID pcId,
                                           UUID agentId,
                                           AgentDtos.PowerEventPayload event,
                                           Instant receivedAt) {
        if (pcId != null) {
            jdbcTemplate.update(
                    """
                    INSERT INTO pc_power_events (pc_id, agent_id, event_type, confidence, os_event_id, occurred_at, received_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (pc_id, event_type, occurred_at) WHERE pc_id IS NOT NULL DO NOTHING
                    """,
                    pcId, agentId, event.eventType(), event.confidence(), event.eventId(),
                    Timestamp.from(event.occurredAtUtc()), Timestamp.from(receivedAt));
        } else {
            jdbcTemplate.update(
                    """
                    INSERT INTO pc_power_events (pc_id, agent_id, event_type, confidence, os_event_id, occurred_at, received_at)
                    VALUES (NULL, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (agent_id, event_type, occurred_at) WHERE pc_id IS NULL DO NOTHING
                    """,
                    agentId, event.eventType(), event.confidence(), event.eventId(),
                    Timestamp.from(event.occurredAtUtc()), Timestamp.from(receivedAt));
        }
    }

    public void updateAgentOnHeartbeat(UUID agentId,
                                       Instant receivedAt,
                                       Instant agentTimestamp,
                                       long clockSkewSec,
                                       String agentVersion,
                                       String ipAddress) {
        jdbcTemplate.update(
                """
                UPDATE pc_agent
                SET last_heartbeat_at = ?,
                    last_agent_timestamp = ?,
                    clock_skew_sec = ?,
                    agent_version = ?,
                    ip_address = COALESCE(CAST(? AS INET), ip_address),
                    agent_health_status = 'HEALTHY',
                    consecutive_errors = 0,
                    last_error = NULL,
                    updated_at = ?
                WHERE agent_id = ?
                """,
                Timestamp.from(receivedAt),
                Timestamp.from(agentTimestamp),
                clockSkewSec,
                agentVersion,
                blankToNull(ipAddress),
                Timestamp.from(receivedAt),
                agentId);
    }

    public void upsertPcStatusOnHeartbeat(UUID pcId,
                                          Instant receivedAt,
                                          Instant bootTime,
                                          long uptimeSec,
                                          Double cpuPercent,
                                          Double ramPercent,
                                          Double diskPercent) {
        jdbcTemplate.update(
                """
                INSERT INTO pc_status_current (
                    pc_id, agent_status, last_heartbeat_at, last_boot_time, last_uptime_sec,
                    cpu_percent, ram_percent, disk_percent, updated_at
                ) VALUES (?, 'HEALTHY', ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (pc_id) DO UPDATE SET
                    agent_status = 'HEALTHY',
                    last_heartbeat_at = EXCLUDED.last_heartbeat_at,
                    last_boot_time = COALESCE(EXCLUDED.last_boot_time, pc_status_current.last_boot_time),
                    last_uptime_sec = EXCLUDED.last_uptime_sec,
                    cpu_percent = COALESCE(EXCLUDED.cpu_percent, pc_status_current.cpu_percent),
                    ram_percent = COALESCE(EXCLUDED.ram_percent, pc_status_current.ram_percent),
                    disk_percent = COALESCE(EXCLUDED.disk_percent, pc_status_current.disk_percent),
                    updated_at = EXCLUDED.updated_at
                """,
                pcId,
                Timestamp.from(receivedAt),
                bootTime == null ? null : Timestamp.from(bootTime),
                uptimeSec,
                cpuPercent,
                ramPercent,
                diskPercent,
                Timestamp.from(receivedAt));
    }

    public void upsertPcStatusAgentState(UUID pcId, String agentStatus, Instant now) {
        jdbcTemplate.update(
                """
                INSERT INTO pc_status_current (pc_id, agent_status, updated_at)
                VALUES (?, ?, ?)
                ON CONFLICT (pc_id) DO UPDATE SET
                    agent_status = EXCLUDED.agent_status,
                    updated_at = EXCLUDED.updated_at
                """,
                pcId, agentStatus, Timestamp.from(now));
    }

    public Optional<AgentDtos.AgentSummaryDto> findAgentForUpdate(UUID agentId) {
        try {
            AgentDtos.AgentSummaryDto dto = jdbcTemplate.queryForObject(
                    """
                    SELECT a.agent_id, a.pc_id, p.department_id, a.installation_id, a.os_family,
                           a.hostname, HOST(a.ip_address) AS ip_address, a.mac_address::text AS mac_address,
                           a.serial_number, a.agent_version, a.service_account,
                           a.enrollment_status, a.agent_health_status,
                           a.last_heartbeat_at, a.last_agent_timestamp, a.clock_skew_sec,
                           a.consecutive_errors, a.last_error, a.enrolled_at, a.revoked_at, a.token_expires_at
                    FROM pc_agent a
                    LEFT JOIN pc_master p ON p.pc_id = a.pc_id
                    WHERE a.agent_id = ?
                    FOR UPDATE OF a
                    """,
                    AGENT_SUMMARY_MAPPER,
                    agentId);
            return Optional.ofNullable(dto);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    public Optional<AgentDtos.AgentSummaryDto> findAgentById(UUID agentId) {
        try {
            AgentDtos.AgentSummaryDto dto = jdbcTemplate.queryForObject(
                    """
                    SELECT a.agent_id, a.pc_id, p.department_id, a.installation_id, a.os_family,
                           a.hostname, HOST(a.ip_address) AS ip_address, a.mac_address::text AS mac_address,
                           a.serial_number, a.agent_version, a.service_account,
                           a.enrollment_status, a.agent_health_status,
                           a.last_heartbeat_at, a.last_agent_timestamp, a.clock_skew_sec,
                           a.consecutive_errors, a.last_error, a.enrolled_at, a.revoked_at, a.token_expires_at
                    FROM pc_agent a
                    LEFT JOIN pc_master p ON p.pc_id = a.pc_id
                    WHERE a.agent_id = ?
                    """,
                    AGENT_SUMMARY_MAPPER,
                    agentId);
            return Optional.ofNullable(dto);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    public List<AgentDtos.AgentSummaryDto> listAgents(String status, String osFamily, UUID departmentId, int limit, int offset) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT a.agent_id, a.pc_id, p.department_id, a.installation_id, a.os_family,
                       a.hostname, HOST(a.ip_address) AS ip_address, a.mac_address::text AS mac_address,
                       a.serial_number, a.agent_version, a.service_account,
                       a.enrollment_status, a.agent_health_status,
                       a.last_heartbeat_at, a.last_agent_timestamp, a.clock_skew_sec,
                       a.consecutive_errors, a.last_error, a.enrolled_at, a.revoked_at, a.token_expires_at
                FROM pc_agent a
                LEFT JOIN pc_master p ON p.pc_id = a.pc_id
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            sql.append(" AND a.enrollment_status = ?");
            params.add(status.trim().toUpperCase());
        }
        if (osFamily != null && !osFamily.isBlank()) {
            sql.append(" AND a.os_family = ?");
            params.add(osFamily.trim().toUpperCase());
        }
        if (departmentId != null) {
            sql.append(" AND p.department_id = ?");
            params.add(departmentId);
        }
        sql.append(" ORDER BY a.enrolled_at DESC LIMIT ? OFFSET ?");
        params.add(Math.max(1, Math.min(limit, 500)));
        params.add(Math.max(0, offset));
        return jdbcTemplate.query(sql.toString(), AGENT_SUMMARY_MAPPER, params.toArray());
    }

    public void createPcFromAgent(UUID pcId,
                                  AgentDtos.AgentSummaryDto agent,
                                  UUID departmentId,
                                  UUID locationId,
                                  UUID createdBy) {
        jdbcTemplate.update(
                """
                INSERT INTO pc_master (
                    pc_id, hostname, ip_address, mac_address, serial_number,
                    os_family, department_id, location_id, registration_source,
                    is_active, created_by, updated_by
                ) VALUES (
                    ?, ?, CAST(? AS INET), CAST(? AS MACADDR), ?,
                    ?, ?, ?, 'AGENT_AUTO',
                    TRUE, ?, ?
                )
                """,
                pcId,
                blankToNull(agent.hostname()),
                blankToNull(agent.ipAddress()),
                blankToNull(agent.macAddress()),
                blankToNull(agent.serialNumber()),
                agent.osFamily(),
                departmentId,
                locationId,
                createdBy,
                createdBy);
    }

    public void linkAgentToPc(UUID agentId, UUID pcId, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE pc_agent
                SET pc_id = ?, enrollment_status = 'ACTIVE', updated_at = ?
                WHERE agent_id = ?
                """,
                pcId, Timestamp.from(now), agentId);
    }

    public int backfillHeartbeatsForAgent(UUID agentId, UUID pcId) {
        return jdbcTemplate.update(
                "UPDATE pc_heartbeat SET pc_id = ? WHERE agent_id = ? AND pc_id IS NULL",
                pcId, agentId);
    }

    public int backfillPowerEventsForAgent(UUID agentId, UUID pcId) {
        return jdbcTemplate.update(
                "UPDATE pc_power_events SET pc_id = ? WHERE agent_id = ? AND pc_id IS NULL",
                pcId, agentId);
    }

    public void rotateAgentToken(UUID agentId, String newTokenHash, Instant newExpiresAt, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE pc_agent
                SET api_token_hash = ?,
                    token_expires_at = ?,
                    enrollment_status = CASE WHEN enrollment_status = 'PENDING_ROTATION' THEN 'ACTIVE' ELSE enrollment_status END,
                    updated_at = ?
                WHERE agent_id = ?
                """,
                newTokenHash, Timestamp.from(newExpiresAt), Timestamp.from(now), agentId);
    }

    public void revokeAgent(UUID agentId, Instant revokedAt, String reason) {
        jdbcTemplate.update(
                """
                UPDATE pc_agent
                SET enrollment_status = 'REVOKED',
                    agent_health_status = 'REVOKED',
                    revoked_at = ?,
                    last_error = COALESCE(?, last_error),
                    updated_at = ?
                WHERE agent_id = ?
                """,
                Timestamp.from(revokedAt), blankToNull(reason), Timestamp.from(revokedAt), agentId);
    }

    public List<AgentDtos.HeartbeatHistoryDto> listHeartbeatsForAgent(UUID agentId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return jdbcTemplate.query(
                """
                SELECT heartbeat_id, pc_id, agent_id, heartbeat_idempotency_key,
                       received_at, agent_timestamp, boot_time, uptime_sec,
                       cpu_percent, ram_percent, disk_percent, HOST(ip_address) AS ip_address,
                       active_sessions_count, agent_version
                FROM pc_heartbeat
                WHERE agent_id = ?
                ORDER BY received_at DESC
                LIMIT ?
                """,
                (rs, rowNum) -> {
                    Timestamp bt = rs.getTimestamp("boot_time");
                    return new AgentDtos.HeartbeatHistoryDto(
                            rs.getLong("heartbeat_id"),
                            rs.getObject("pc_id", UUID.class),
                            rs.getObject("agent_id", UUID.class),
                            rs.getObject("heartbeat_idempotency_key", UUID.class),
                            rs.getTimestamp("received_at").toInstant(),
                            rs.getTimestamp("agent_timestamp").toInstant(),
                            bt == null ? null : bt.toInstant(),
                            rs.getLong("uptime_sec"),
                            getNullableDouble(rs, "cpu_percent"),
                            getNullableDouble(rs, "ram_percent"),
                            getNullableDouble(rs, "disk_percent"),
                            rs.getString("ip_address"),
                            rs.getInt("active_sessions_count"),
                            rs.getString("agent_version")
                    );
                },
                agentId, safeLimit);
    }

    public int ensureHeartbeatPartitions(int daysBack, int daysAhead) {
        Integer created = jdbcTemplate.queryForObject(
                "SELECT ensure_heartbeat_partitions(?, ?)",
                Integer.class,
                daysBack, daysAhead);
        return created == null ? 0 : created;
    }

    public int pruneExpiredHeartbeatDedup(Instant cutoff) {
        return jdbcTemplate.update(
                "DELETE FROM pc_heartbeat_dedup WHERE received_at < ?",
                Timestamp.from(cutoff));
    }

    private static Double getNullableDouble(ResultSet rs, String col) throws SQLException {
        Object v = rs.getObject(col);
        return v == null ? null : ((Number) v).doubleValue();
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private static final RowMapper<AgentDtos.AgentSummaryDto> AGENT_SUMMARY_MAPPER = (rs, rowNum) -> {
        Timestamp lhb = rs.getTimestamp("last_heartbeat_at");
        Timestamp lat = rs.getTimestamp("last_agent_timestamp");
        Timestamp rev = rs.getTimestamp("revoked_at");
        Timestamp exp = rs.getTimestamp("token_expires_at");
        Object skew = rs.getObject("clock_skew_sec");
        return new AgentDtos.AgentSummaryDto(
                rs.getObject("agent_id", UUID.class),
                rs.getObject("pc_id", UUID.class),
                rs.getObject("department_id", UUID.class),
                rs.getObject("installation_id", UUID.class),
                rs.getString("os_family"),
                rs.getString("hostname"),
                rs.getString("ip_address"),
                rs.getString("mac_address"),
                rs.getString("serial_number"),
                rs.getString("agent_version"),
                rs.getString("service_account"),
                rs.getString("enrollment_status"),
                rs.getString("agent_health_status"),
                lhb == null ? null : lhb.toInstant(),
                lat == null ? null : lat.toInstant(),
                skew == null ? null : ((Number) skew).longValue(),
                rs.getInt("consecutive_errors"),
                rs.getString("last_error"),
                rs.getTimestamp("enrolled_at").toInstant(),
                rev == null ? null : rev.toInstant(),
                exp == null ? null : exp.toInstant()
        );
    };
}

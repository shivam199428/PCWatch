package com.pcwatch.backend.ping;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PingRepository {

    private static final int BATCH_CHUNK_SIZE = 500;

    private final JdbcTemplate jdbcTemplate;

    public PingRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<PingDtos.PingTarget> findEligibleTargets() {
        return jdbcTemplate.query(
                """
                SELECT pc_id, department_id, HOST(ip_address) AS target_ip
                FROM pc_master
                WHERE is_active = TRUE
                  AND ip_address IS NOT NULL
                  AND ip_conflict = FALSE
                ORDER BY pc_id
                """,
                (rs, rowNum) -> new PingDtos.PingTarget(
                        rs.getObject("pc_id", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("target_ip")
                ));
    }

    public Optional<PingDtos.PingTarget> findTargetByPcId(UUID pcId) {
        try {
            PingDtos.PingTarget target = jdbcTemplate.queryForObject(
                    """
                    SELECT pc_id, department_id, HOST(ip_address) AS target_ip
                    FROM pc_master
                    WHERE pc_id = ? AND is_active = TRUE
                    """,
                    (rs, rowNum) -> new PingDtos.PingTarget(
                            rs.getObject("pc_id", UUID.class),
                            rs.getObject("department_id", UUID.class),
                            rs.getString("target_ip")
                    ),
                    pcId);
            return Optional.ofNullable(target);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    @Transactional
    public void persistObservations(List<PingDtos.PingObservation> observations) {
        if (observations == null || observations.isEmpty()) {
            return;
        }
        for (int i = 0; i < observations.size(); i += BATCH_CHUNK_SIZE) {
            List<PingDtos.PingObservation> chunk = observations.subList(
                    i, Math.min(i + BATCH_CHUNK_SIZE, observations.size()));
            batchInsertHistoryChunk(chunk);
            batchUpsertCurrentStatusChunk(chunk);
        }
    }

    private void batchInsertHistoryChunk(List<PingDtos.PingObservation> chunk) {
        jdbcTemplate.batchUpdate(
                """
                INSERT INTO pc_ping_history
                    (pc_id, probed_at, target_ip, network_status, rtt_ms, attempts_made, diagnostic_error)
                VALUES (?, ?, CAST(? AS INET), ?, ?, ?, ?)
                """,
                chunk,
                chunk.size(),
                (ps, obs) -> {
                    ps.setObject(1, obs.pcId());
                    ps.setTimestamp(2, Timestamp.from(obs.probedAt()));
                    ps.setString(3, obs.targetIp());
                    ps.setString(4, obs.networkStatus().name());
                    if (obs.rttMs() != null) {
                        ps.setInt(5, obs.rttMs());
                    } else {
                        ps.setNull(5, Types.INTEGER);
                    }
                    ps.setShort(6, (short) Math.max(1, obs.attemptsMade()));
                    ps.setString(7, obs.diagnosticError());
                });
    }

    private void batchUpsertCurrentStatusChunk(List<PingDtos.PingObservation> chunk) {
        jdbcTemplate.batchUpdate(
                """
                INSERT INTO pc_status_current (
                    pc_id, network_status, last_ping_attempt_at, last_ping_success_at,
                    last_ping_rtt_ms, last_ping_attempts, last_ping_error, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (pc_id) DO UPDATE SET
                    network_status = EXCLUDED.network_status,
                    last_ping_attempt_at = EXCLUDED.last_ping_attempt_at,
                    last_ping_success_at = CASE
                        WHEN EXCLUDED.network_status = 'REACHABLE' THEN EXCLUDED.last_ping_attempt_at
                        ELSE pc_status_current.last_ping_success_at
                    END,
                    last_ping_rtt_ms = CASE
                        WHEN EXCLUDED.network_status = 'REACHABLE' THEN EXCLUDED.last_ping_rtt_ms
                        ELSE pc_status_current.last_ping_rtt_ms
                    END,
                    last_ping_attempts = EXCLUDED.last_ping_attempts,
                    last_ping_error = EXCLUDED.last_ping_error,
                    updated_at = EXCLUDED.updated_at
                """,
                chunk,
                chunk.size(),
                (ps, obs) -> {
                    Timestamp probedTs = Timestamp.from(obs.probedAt());
                    ps.setObject(1, obs.pcId());
                    ps.setString(2, obs.networkStatus().name());
                    ps.setTimestamp(3, probedTs);
                    if (obs.networkStatus() == NetworkStatus.REACHABLE) {
                        ps.setTimestamp(4, probedTs);
                    } else {
                        ps.setNull(4, Types.TIMESTAMP_WITH_TIMEZONE);
                    }
                    if (obs.rttMs() != null) {
                        ps.setInt(5, obs.rttMs());
                    } else {
                        ps.setNull(5, Types.INTEGER);
                    }
                    ps.setShort(6, (short) Math.max(1, obs.attemptsMade()));
                    ps.setString(7, obs.diagnosticError());
                    ps.setTimestamp(8, probedTs);
                });
    }

    public List<PingDtos.PingHistoryEntry> listHistoryForPc(UUID pcId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return jdbcTemplate.query(
                """
                SELECT ping_id, pc_id, probed_at, HOST(target_ip) AS target_ip,
                       network_status, rtt_ms, attempts_made, diagnostic_error
                FROM pc_ping_history
                WHERE pc_id = ?
                ORDER BY probed_at DESC
                LIMIT ?
                """,
                (rs, rowNum) -> {
                    Object rttObj = rs.getObject("rtt_ms");
                    return new PingDtos.PingHistoryEntry(
                            rs.getLong("ping_id"),
                            rs.getObject("pc_id", UUID.class),
                            rs.getTimestamp("probed_at").toInstant(),
                            rs.getString("target_ip"),
                            NetworkStatus.valueOf(rs.getString("network_status")),
                            rttObj == null ? null : ((Number) rttObj).intValue(),
                            rs.getShort("attempts_made"),
                            rs.getString("diagnostic_error")
                    );
                },
                pcId, safeLimit);
    }

    public int ensurePingPartitions(int daysBack, int daysAhead) {
        Integer created = jdbcTemplate.queryForObject(
                "SELECT ensure_ping_partitions(?, ?)",
                Integer.class,
                daysBack, daysAhead);
        return created == null ? 0 : created;
    }
}

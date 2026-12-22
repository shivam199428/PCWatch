package com.pcwatch.backend.status;

import com.pcwatch.backend.agent.AgentDtos;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class SessionHistoryService {

    private final JdbcTemplate jdbcTemplate;

    public SessionHistoryService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private record OpenSession(
            UUID sessionId,
            Instant bootTime,
            int activeSessionsCount,
            UUID lastIdempotencyKey
    ) {
    }

    @Transactional
    public void reconcileFromHeartbeat(UUID pcId,
                                       UUID agentId,
                                       UUID idempotencyKey,
                                       Instant observedAt,
                                       Instant bootTime,
                                       int activeSessionsCount,
                                       List<AgentDtos.PowerEventPayload> powerEvents) {
        if (pcId == null) {
            return;
        }

        OpenSession open = findOpenSessionForUpdate(pcId);
        if (open != null && Objects.equals(open.lastIdempotencyKey(), idempotencyKey)) {
            return;
        }

        boolean shutdownObserved = powerEvents != null && powerEvents.stream()
                .anyMatch(ev -> "SHUTDOWN".equalsIgnoreCase(ev.eventType()) || "POWER_OFF".equalsIgnoreCase(ev.eventType()));

        if (shutdownObserved) {
            if (open != null) {
                closeSession(open.sessionId(), observedAt, "CONFIRMED_SHUTDOWN", idempotencyKey, observedAt);
            }
            return;
        }

        if (activeSessionsCount > 0) {
            if (open == null) {
                insertOpenSession(pcId, agentId, bootTime, activeSessionsCount, observedAt, idempotencyKey);
            } else if (bootTime != null && open.bootTime() != null
                    && !open.bootTime().equals(bootTime)) {
                closeSession(open.sessionId(), observedAt, "NEW_BOOT_OBSERVED", idempotencyKey, observedAt);
                insertOpenSession(pcId, agentId, bootTime, activeSessionsCount, observedAt, idempotencyKey);
            } else {
                jdbcTemplate.update(
                        """
                        UPDATE pc_session_history
                        SET active_sessions_count = ?,
                            last_observed_at = ?,
                            last_heartbeat_idempotency_key = ?,
                            updated_at = ?
                        WHERE session_id = ?
                        """,
                        activeSessionsCount, Timestamp.from(observedAt), idempotencyKey, Timestamp.from(observedAt),
                        open.sessionId());
            }
        } else if (open != null) {
            closeSession(open.sessionId(), observedAt, "SESSION_COUNT_ZERO", idempotencyKey, observedAt);
        }
    }

    private OpenSession findOpenSessionForUpdate(UUID pcId) {
        try {
            return jdbcTemplate.queryForObject(
                    """
                    SELECT session_id, boot_time, active_sessions_count, last_heartbeat_idempotency_key
                    FROM pc_session_history
                    WHERE pc_id = ? AND ended_at IS NULL
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> {
                        Timestamp bt = rs.getTimestamp("boot_time");
                        return new OpenSession(
                                rs.getObject("session_id", UUID.class),
                                bt == null ? null : bt.toInstant(),
                                rs.getInt("active_sessions_count"),
                                rs.getObject("last_heartbeat_idempotency_key", UUID.class)
                        );
                    },
                    pcId);
        } catch (EmptyResultDataAccessException ex) {
            return null;
        }
    }

    private void insertOpenSession(UUID pcId,
                                   UUID agentId,
                                   Instant bootTime,
                                   int activeSessionsCount,
                                   Instant observedAt,
                                   UUID idempotencyKey) {
        jdbcTemplate.update(
                """
                INSERT INTO pc_session_history (
                    session_id, pc_id, agent_id, boot_time, session_state, active_sessions_count,
                    started_at, last_observed_at, source, last_heartbeat_idempotency_key, created_at, updated_at
                ) VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?, ?, 'HEARTBEAT', ?, ?, ?)
                """,
                UUID.randomUUID(),
                pcId,
                agentId,
                bootTime == null ? null : Timestamp.from(bootTime),
                activeSessionsCount,
                Timestamp.from(observedAt),
                Timestamp.from(observedAt),
                idempotencyKey,
                Timestamp.from(observedAt),
                Timestamp.from(observedAt));
    }

    private void closeSession(UUID sessionId,
                              Instant endedAt,
                              String reason,
                              UUID idempotencyKey,
                              Instant now) {
        jdbcTemplate.update(
                """
                UPDATE pc_session_history
                SET ended_at = ?,
                    end_reason = ?,
                    last_heartbeat_idempotency_key = ?,
                    updated_at = ?
                WHERE session_id = ?
                """,
                Timestamp.from(endedAt), reason, idempotencyKey, Timestamp.from(now), sessionId);
    }
}

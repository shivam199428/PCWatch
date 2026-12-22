package com.pcwatch.backend.command;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class CommandRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public CommandRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = JsonMapper.builder().build();
    }

    public String getSystemConfig(String key, String defaultValue) {
        List<String> rows = jdbcTemplate.query(
                "SELECT config_value FROM system_config WHERE config_key = ?",
                (rs, rowNum) -> rs.getString("config_value"),
                key);
        return rows.isEmpty() ? defaultValue : rows.getFirst();
    }

    public Optional<PcTargetRow> findPcTarget(UUID pcId) {
        List<PcTargetRow> rows = jdbcTemplate.query(
                """
                SELECT p.pc_id, p.hostname, p.department_id, p.location_id,
                       p.is_excluded_from_power_mgmt, p.is_active,
                       a.agent_id
                FROM pc_master p
                LEFT JOIN pc_agent a
                  ON a.pc_id = p.pc_id AND a.enrollment_status = 'ACTIVE'
                WHERE p.pc_id = ?
                """,
                (rs, rowNum) -> new PcTargetRow(
                        rs.getObject("pc_id", UUID.class),
                        rs.getString("hostname"),
                        rs.getObject("department_id", UUID.class),
                        rs.getObject("location_id", UUID.class),
                        rs.getBoolean("is_excluded_from_power_mgmt"),
                        rs.getBoolean("is_active"),
                        rs.getObject("agent_id", UUID.class)),
                pcId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public int countRecentBatchesByUser(UUID requestedBy, Instant since) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pc_command_batch WHERE requested_by = ? AND created_at >= ?",
                Integer.class,
                requestedBy,
                Timestamp.from(since));
        return count == null ? 0 : count;
    }

    public Optional<BatchRow> findBatchByUserAndIdempotencyKey(UUID requestedBy, String idempotencyKey) {
        List<BatchRow> rows = jdbcTemplate.query(
                """
                SELECT batch_id, requested_by, idempotency_key, request_hash, operation,
                       total_targets, excluded_targets::text AS excluded_targets_json, reason, created_at
                FROM pc_command_batch
                WHERE requested_by = ? AND idempotency_key = ?
                """,
                this::mapBatchRow,
                requestedBy,
                idempotencyKey);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public Optional<BatchRow> findBatchById(UUID batchId) {
        List<BatchRow> rows = jdbcTemplate.query(
                """
                SELECT batch_id, requested_by, idempotency_key, request_hash, operation,
                       total_targets, excluded_targets::text AS excluded_targets_json, reason, created_at
                FROM pc_command_batch
                WHERE batch_id = ?
                """,
                this::mapBatchRow,
                batchId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public void insertBatch(UUID batchId,
                            UUID requestedBy,
                            String idempotencyKey,
                            String requestHash,
                            String operation,
                            int totalTargets,
                            List<CommandDtos.ExcludedTargetDto> excludedTargets,
                            String reason,
                            Instant createdAt) {
        String excludedJson = objectMapper.writeValueAsString(excludedTargets);
        jdbcTemplate.update(
                """
                INSERT INTO pc_command_batch (
                    batch_id, requested_by, idempotency_key, request_hash, operation,
                    total_targets, excluded_targets, reason, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)
                """,
                batchId,
                requestedBy,
                idempotencyKey,
                requestHash,
                operation,
                totalTargets,
                excludedJson,
                reason,
                Timestamp.from(createdAt));
    }

    public void insertCommand(UUID commandId,
                              UUID batchId,
                              UUID pcId,
                              UUID agentId,
                              String operation,
                              String status,
                              int gracePeriodSec,
                              Instant scheduledFor,
                              Instant issuedAt,
                              Instant expiresAt,
                              String nonce,
                              String keyId,
                              String payloadSignature,
                              Instant now) {
        jdbcTemplate.update(
                """
                INSERT INTO pc_command (
                    command_id, batch_id, pc_id, agent_id, operation, status,
                    grace_period_sec, scheduled_for, issued_at, expires_at,
                    nonce, key_id, payload_signature, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                commandId,
                batchId,
                pcId,
                agentId,
                operation,
                status,
                gracePeriodSec,
                scheduledFor == null ? null : Timestamp.from(scheduledFor),
                Timestamp.from(issuedAt),
                Timestamp.from(expiresAt),
                nonce,
                keyId,
                payloadSignature,
                Timestamp.from(now),
                Timestamp.from(now));
    }

    public boolean transitionStatus(UUID commandId, String fromStatus, String toStatus, Instant now) {
        int updated = jdbcTemplate.update(
                "UPDATE pc_command SET status = ?, updated_at = ? WHERE command_id = ? AND status = ?",
                toStatus,
                Timestamp.from(now),
                commandId,
                fromStatus);
        return updated == 1;
    }

    public boolean transitionStatusWithMessage(UUID commandId, String fromStatus, String toStatus, String message, Instant now) {
        int updated = jdbcTemplate.update(
                "UPDATE pc_command SET status = ?, result_message = ?, updated_at = ? WHERE command_id = ? AND status = ?",
                toStatus,
                message,
                Timestamp.from(now),
                commandId,
                fromStatus);
        return updated == 1;
    }

    public List<CommandRow> findDeliverableCommandsForAgent(UUID agentId, Instant now) {
        return jdbcTemplate.query(
                """
                SELECT c.*, p.hostname, p.department_id
                FROM pc_command c
                JOIN pc_master p ON p.pc_id = c.pc_id
                WHERE c.agent_id = ?
                  AND c.status IN ('PENDING', 'DELIVERED')
                  AND c.expires_at > ?
                ORDER BY c.created_at ASC
                """,
                this::mapCommandRow,
                agentId,
                Timestamp.from(now));
    }

    public List<UUID> findRecentlyCancelledCommandsForAgent(UUID agentId, Instant since) {
        return jdbcTemplate.query(
                """
                SELECT command_id
                FROM pc_command
                WHERE agent_id = ?
                  AND status = 'CANCELLED'
                  AND updated_at >= ?
                ORDER BY updated_at DESC
                """,
                (rs, rowNum) -> rs.getObject("command_id", UUID.class),
                agentId,
                Timestamp.from(since));
    }

    public Optional<CommandRow> findCommandForUpdate(UUID commandId) {
        List<CommandRow> rows = jdbcTemplate.query(
                """
                SELECT c.*, p.hostname, p.department_id
                FROM pc_command c
                JOIN pc_master p ON p.pc_id = c.pc_id
                WHERE c.command_id = ?
                FOR UPDATE OF c
                """,
                this::mapCommandRow,
                commandId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public Optional<CommandRow> findCommandById(UUID commandId) {
        List<CommandRow> rows = jdbcTemplate.query(
                """
                SELECT c.*, p.hostname, p.department_id
                FROM pc_command c
                JOIN pc_master p ON p.pc_id = c.pc_id
                WHERE c.command_id = ?
                """,
                this::mapCommandRow,
                commandId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public List<CommandRow> findCommandsByBatchId(UUID batchId) {
        return jdbcTemplate.query(
                """
                SELECT c.*, p.hostname, p.department_id
                FROM pc_command c
                JOIN pc_master p ON p.pc_id = c.pc_id
                WHERE c.batch_id = ?
                ORDER BY c.created_at ASC
                """,
                this::mapCommandRow,
                batchId);
    }

    public List<CommandRow> findCommandsByBatchIdForUpdate(UUID batchId) {
        return jdbcTemplate.query(
                """
                SELECT c.*, p.hostname, p.department_id
                FROM pc_command c
                JOIN pc_master p ON p.pc_id = c.pc_id
                WHERE c.batch_id = ?
                ORDER BY c.created_at ASC
                FOR UPDATE OF c
                """,
                this::mapCommandRow,
                batchId);
    }

    public boolean tryAuthorizeScheduled(UUID commandId,
                                         UUID agentId,
                                         String authNonce,
                                         Instant authExpiresAt,
                                         String authSignature,
                                         Instant now) {
        int updated = jdbcTemplate.update(
                """
                UPDATE pc_command
                SET status = 'AUTHORIZED',
                    execution_auth_nonce = ?,
                    execution_auth_expires_at = ?,
                    execution_auth_signature = ?,
                    execution_authorized_at = ?,
                    updated_at = ?
                WHERE command_id = ?
                  AND agent_id = ?
                  AND status = 'ACKNOWLEDGED'
                """,
                authNonce,
                Timestamp.from(authExpiresAt),
                authSignature,
                Timestamp.from(now),
                Timestamp.from(now),
                commandId,
                agentId);
        return updated == 1;
    }

    public boolean tryAtomicScheduledExecutionGate(UUID commandId,
                                                   UUID agentId,
                                                   String executionAuthNonce,
                                                   Instant now) {
        int updated = jdbcTemplate.update(
                """
                UPDATE pc_command
                SET status = 'EXECUTING',
                    execution_auth_consumed_at = ?,
                    updated_at = ?
                WHERE command_id = ?
                  AND agent_id = ?
                  AND status = 'AUTHORIZED'
                  AND execution_auth_nonce = ?
                  AND execution_auth_expires_at > ?
                """,
                Timestamp.from(now),
                Timestamp.from(now),
                commandId,
                agentId,
                executionAuthNonce,
                Timestamp.from(now));
        return updated == 1;
    }

    public boolean tryAtomicImmediateExecutionGate(UUID commandId,
                                                   UUID agentId,
                                                   UUID executionGateKey,
                                                   Instant now) {
        int updated = jdbcTemplate.update(
                """
                UPDATE pc_command
                SET status = 'EXECUTING',
                    execution_gate_key = ?,
                    execution_auth_consumed_at = ?,
                    updated_at = ?
                WHERE command_id = ?
                  AND agent_id = ?
                  AND status = 'ACKNOWLEDGED'
                  AND execution_gate_key IS NULL
                  AND expires_at > ?
                """,
                executionGateKey,
                Timestamp.from(now),
                Timestamp.from(now),
                commandId,
                agentId,
                Timestamp.from(now));
        return updated == 1;
    }

    public List<CommandRow> findExpiredOpenCommands(Instant now) {
        return jdbcTemplate.query(
                """
                SELECT c.*, p.hostname, p.department_id
                FROM pc_command c
                JOIN pc_master p ON p.pc_id = c.pc_id
                WHERE c.status IN ('PENDING', 'DELIVERED', 'ACKNOWLEDGED', 'AUTHORIZED')
                  AND c.expires_at <= ?
                """,
                this::mapCommandRow,
                Timestamp.from(now));
    }

    public List<CommandRow> findOutcomeUnknownForPcBeforeBoot(UUID pcId, Instant bootTime) {
        return jdbcTemplate.query(
                """
                SELECT c.*, p.hostname, p.department_id
                FROM pc_command c
                JOIN pc_master p ON p.pc_id = c.pc_id
                WHERE c.pc_id = ?
                  AND c.status = 'OUTCOME_UNKNOWN'
                  AND COALESCE(c.execution_auth_consumed_at, c.updated_at) < ?
                """,
                this::mapCommandRow,
                pcId,
                Timestamp.from(bootTime));
    }

    public List<CommandDtos.CommandSummaryDto> listCommands(UUID departmentScope,
                                                            UUID pcId,
                                                            UUID batchId,
                                                            String status,
                                                            int limit,
                                                            int offset) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT c.command_id, c.batch_id, c.pc_id, p.hostname, p.department_id, c.agent_id,
                       c.operation, c.status, c.grace_period_sec, c.scheduled_for, c.issued_at,
                       c.expires_at, c.key_id, c.result_message, c.created_at, c.updated_at
                FROM pc_command c
                JOIN pc_master p ON p.pc_id = c.pc_id
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        if (departmentScope != null) {
            sql.append(" AND p.department_id = ?");
            params.add(departmentScope);
        }
        if (pcId != null) {
            sql.append(" AND c.pc_id = ?");
            params.add(pcId);
        }
        if (batchId != null) {
            sql.append(" AND c.batch_id = ?");
            params.add(batchId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND c.status = ?");
            params.add(status.trim().toUpperCase());
        }
        sql.append(" ORDER BY c.created_at DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);

        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> new CommandDtos.CommandSummaryDto(
                rs.getObject("command_id", UUID.class),
                rs.getObject("batch_id", UUID.class),
                rs.getObject("pc_id", UUID.class),
                rs.getString("hostname"),
                rs.getObject("department_id", UUID.class),
                rs.getObject("agent_id", UUID.class),
                rs.getString("operation"),
                rs.getString("status"),
                rs.getInt("grace_period_sec"),
                toInstant(rs.getObject("scheduled_for", OffsetDateTime.class)),
                toInstant(rs.getObject("issued_at", OffsetDateTime.class)),
                toInstant(rs.getObject("expires_at", OffsetDateTime.class)),
                rs.getString("key_id"),
                rs.getString("result_message"),
                toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                toInstant(rs.getObject("updated_at", OffsetDateTime.class))),
                params.toArray());
    }

    public List<CommandDtos.CommandBatchSummaryDto> listBatches(UUID departmentScope, int limit, int offset) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT b.batch_id, b.requested_by, u.username AS requested_by_username,
                       b.operation, b.total_targets, b.excluded_targets::text AS excluded_targets_json,
                       b.reason, b.created_at,
                       COUNT(c.command_id) AS total_commands,
                       COUNT(*) FILTER (WHERE c.status IN ('CREATED', 'PENDING', 'DELIVERED', 'ACKNOWLEDGED', 'AUTHORIZED')) AS pending_count,
                       COUNT(*) FILTER (WHERE c.status = 'EXECUTING') AS executing_count,
                       COUNT(*) FILTER (WHERE c.status = 'SUCCESS') AS success_count,
                       COUNT(*) FILTER (WHERE c.status = 'FAILED') AS failed_count,
                       COUNT(*) FILTER (WHERE c.status = 'CANCELLED') AS cancelled_count,
                       COUNT(*) FILTER (WHERE c.status = 'EXPIRED') AS expired_count,
                       COUNT(*) FILTER (WHERE c.status = 'OUTCOME_UNKNOWN') AS outcome_unknown_count
                FROM pc_command_batch b
                JOIN app_user u ON u.user_id = b.requested_by
                LEFT JOIN pc_command c ON c.batch_id = b.batch_id
                LEFT JOIN pc_master p ON p.pc_id = c.pc_id
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        if (departmentScope != null) {
            sql.append(" AND (b.requested_by IN (SELECT user_id FROM app_user WHERE department_id = ?) OR p.department_id = ?)");
            params.add(departmentScope);
            params.add(departmentScope);
        }
        sql.append(" GROUP BY b.batch_id, u.username ORDER BY b.created_at DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);

        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> {
            List<CommandDtos.ExcludedTargetDto> excluded = parseExcluded(rs.getString("excluded_targets_json"));
            return new CommandDtos.CommandBatchSummaryDto(
                    rs.getObject("batch_id", UUID.class),
                    rs.getObject("requested_by", UUID.class),
                    rs.getString("requested_by_username"),
                    rs.getString("operation"),
                    rs.getInt("total_targets"),
                    excluded,
                    rs.getString("reason"),
                    toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                    rs.getInt("total_commands"),
                    rs.getInt("pending_count"),
                    rs.getInt("executing_count"),
                    rs.getInt("success_count"),
                    rs.getInt("failed_count"),
                    rs.getInt("cancelled_count"),
                    rs.getInt("expired_count"),
                    rs.getInt("outcome_unknown_count"));
        }, params.toArray());
    }

    public List<CommandDtos.SigningKeyDto> listSigningKeys() {
        return jdbcTemplate.query(
                """
                SELECT key_id, key_purpose, public_key_ed25519, status, created_at, rotated_at
                FROM pc_signing_key_metadata
                ORDER BY created_at DESC
                """,
                (rs, rowNum) -> new CommandDtos.SigningKeyDto(
                        rs.getString("key_id"),
                        rs.getString("key_purpose"),
                        rs.getString("public_key_ed25519"),
                        rs.getString("status"),
                        toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                        toInstant(rs.getObject("rotated_at", OffsetDateTime.class))));
    }

    public List<CommandDtos.MaintenanceWindowDto> listMaintenanceWindows(UUID departmentScope) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT window_id, name, department_id, location_id, timezone,
                       allowed_days, start_time, end_time, is_enabled, created_at, updated_at
                FROM pc_maintenance_window
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        if (departmentScope != null) {
            sql.append(" AND (department_id IS NULL OR department_id = ?)");
            params.add(departmentScope);
        }
        sql.append(" ORDER BY name ASC");
        return jdbcTemplate.query(sql.toString(), this::mapMaintenanceWindow, params.toArray());
    }

    public List<CommandDtos.MaintenanceWindowDto> findApplicableMaintenanceWindows(UUID departmentId, UUID locationId) {
        return jdbcTemplate.query(
                """
                SELECT window_id, name, department_id, location_id, timezone,
                       allowed_days, start_time, end_time, is_enabled, created_at, updated_at
                FROM pc_maintenance_window
                WHERE is_enabled = TRUE
                  AND (department_id IS NULL OR department_id = ?)
                  AND (location_id IS NULL OR location_id = ?)
                """,
                this::mapMaintenanceWindow,
                departmentId,
                locationId);
    }

    public CommandDtos.MaintenanceWindowDto insertMaintenanceWindow(UUID windowId,
                                                                      CommandDtos.MaintenanceWindowRequest req,
                                                                      UUID createdBy,
                                                                      Instant now) {
        boolean enabled = req.isEnabled() == null || req.isEnabled();
        Short[] days = req.allowedDays().stream().map(Integer::shortValue).toArray(Short[]::new);
        jdbcTemplate.update((Connection con) -> {
            var ps = con.prepareStatement(
                    """
                    INSERT INTO pc_maintenance_window (
                        window_id, name, department_id, location_id, timezone,
                        allowed_days, start_time, end_time, is_enabled, created_by, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """);
            ps.setObject(1, windowId);
            ps.setString(2, req.name());
            ps.setObject(3, req.departmentId());
            ps.setObject(4, req.locationId());
            ps.setString(5, req.timezone());
            Array arr = con.createArrayOf("smallint", days);
            ps.setArray(6, arr);
            ps.setTime(7, Time.valueOf(LocalTime.parse(normalizeTime(req.startTime()))));
            ps.setTime(8, Time.valueOf(LocalTime.parse(normalizeTime(req.endTime()))));
            ps.setBoolean(9, enabled);
            ps.setObject(10, createdBy);
            ps.setTimestamp(11, Timestamp.from(now));
            ps.setTimestamp(12, Timestamp.from(now));
            return ps;
        });
        return new CommandDtos.MaintenanceWindowDto(
                windowId, req.name(), req.departmentId(), req.locationId(), req.timezone(),
                req.allowedDays(), normalizeTime(req.startTime()), normalizeTime(req.endTime()),
                enabled, now, now);
    }

    public int deleteMaintenanceWindow(UUID windowId) {
        return jdbcTemplate.update("DELETE FROM pc_maintenance_window WHERE window_id = ?", windowId);
    }

    private BatchRow mapBatchRow(ResultSet rs, int rowNum) throws SQLException {
        return new BatchRow(
                rs.getObject("batch_id", UUID.class),
                rs.getObject("requested_by", UUID.class),
                rs.getString("idempotency_key"),
                rs.getString("request_hash"),
                rs.getString("operation"),
                rs.getInt("total_targets"),
                parseExcluded(rs.getString("excluded_targets_json")),
                rs.getString("reason"),
                toInstant(rs.getObject("created_at", OffsetDateTime.class)));
    }

    private CommandRow mapCommandRow(ResultSet rs, int rowNum) throws SQLException {
        return new CommandRow(
                rs.getObject("command_id", UUID.class),
                rs.getObject("batch_id", UUID.class),
                rs.getObject("pc_id", UUID.class),
                rs.getString("hostname"),
                rs.getObject("department_id", UUID.class),
                rs.getObject("agent_id", UUID.class),
                rs.getString("operation"),
                rs.getString("status"),
                rs.getInt("grace_period_sec"),
                toInstant(rs.getObject("scheduled_for", OffsetDateTime.class)),
                toInstant(rs.getObject("issued_at", OffsetDateTime.class)),
                toInstant(rs.getObject("expires_at", OffsetDateTime.class)),
                rs.getString("nonce"),
                rs.getString("key_id"),
                rs.getString("payload_signature"),
                rs.getObject("execution_gate_key", UUID.class),
                rs.getString("execution_auth_nonce"),
                toInstant(rs.getObject("execution_auth_expires_at", OffsetDateTime.class)),
                rs.getString("execution_auth_signature"),
                toInstant(rs.getObject("execution_authorized_at", OffsetDateTime.class)),
                toInstant(rs.getObject("execution_auth_consumed_at", OffsetDateTime.class)),
                rs.getString("result_message"),
                toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    private CommandDtos.MaintenanceWindowDto mapMaintenanceWindow(ResultSet rs, int rowNum) throws SQLException {
        Array arr = rs.getArray("allowed_days");
        List<Integer> days = new ArrayList<>();
        if (arr != null) {
            Object raw = arr.getArray();
            if (raw instanceof Short[] shorts) {
                Arrays.stream(shorts).map(Short::intValue).forEach(days::add);
            } else if (raw instanceof Object[] objs) {
                Arrays.stream(objs).map(o -> ((Number) o).intValue()).forEach(days::add);
            }
        }
        return new CommandDtos.MaintenanceWindowDto(
                rs.getObject("window_id", UUID.class),
                rs.getString("name"),
                rs.getObject("department_id", UUID.class),
                rs.getObject("location_id", UUID.class),
                rs.getString("timezone"),
                days,
                rs.getTime("start_time").toLocalTime().toString(),
                rs.getTime("end_time").toLocalTime().toString(),
                rs.getBoolean("is_enabled"),
                toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    private List<CommandDtos.ExcludedTargetDto> parseExcluded(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return objectMapper.readValue(json, new TypeReference<>() {});
    }

    private static String normalizeTime(String t) {
        return t.length() == 5 ? t + ":00" : t;
    }

    private static Instant toInstant(OffsetDateTime odt) {
        return odt == null ? null : odt.toInstant();
    }

    public record PcTargetRow(
            UUID pcId,
            String hostname,
            UUID departmentId,
            UUID locationId,
            boolean excludedFromPowerMgmt,
            boolean active,
            UUID activeAgentId) {
    }

    public record BatchRow(
            UUID batchId,
            UUID requestedBy,
            String idempotencyKey,
            String requestHash,
            String operation,
            int totalTargets,
            List<CommandDtos.ExcludedTargetDto> excludedTargets,
            String reason,
            Instant createdAt) {
    }

    public record CommandRow(
            UUID commandId,
            UUID batchId,
            UUID pcId,
            String hostname,
            UUID departmentId,
            UUID agentId,
            String operation,
            String status,
            int gracePeriodSec,
            Instant scheduledFor,
            Instant issuedAt,
            Instant expiresAt,
            String nonce,
            String keyId,
            String payloadSignature,
            UUID executionGateKey,
            String executionAuthNonce,
            Instant executionAuthExpiresAt,
            String executionAuthSignature,
            Instant executionAuthorizedAt,
            Instant executionAuthConsumedAt,
            String resultMessage,
            Instant createdAt,
            Instant updatedAt) {
    }
}

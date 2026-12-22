package com.pcwatch.backend.audit;

import com.pcwatch.backend.common.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class AuditQueryService {

    public static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "passwordhash", "token", "accesstoken", "refreshtoken",
            "elevationtoken", "secret", "totpsecret", "privatekey", "credential", "authorization"
    );

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AuditQueryService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = JsonMapper.builder().build();
    }

    public enum AuditStream {
        APP_AUDIT,
        COMMAND_AUDIT
    }

    public record AuditEventDto(
            long auditId,
            long chainSeq,
            String stream,
            Instant occurredAt,
            String actorType,
            String actorId,
            String actorName,
            String action,
            String resourceType,
            String resourceId,
            UUID departmentId,
            String outcome,
            String sourceIp,
            String description,
            String detailsJson,
            String prevHash,
            String recordHash
    ) {
    }

    public record AuditPageResponse(
            String stream,
            List<AuditEventDto> items,
            int page,
            int size,
            long totalElements,
            int totalPages
    ) {
    }

    @Transactional(readOnly = true)
    public AuditPageResponse queryEvents(AuditStream stream,
                                         Instant from,
                                         Instant to,
                                         String actor,
                                         String action,
                                         String resourceType,
                                         String resourceId,
                                         UUID departmentId,
                                         String outcome,
                                         String search,
                                         int page,
                                         int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        int offset = safePage * safeSize;

        if (stream == AuditStream.COMMAND_AUDIT) {
            return queryCommandAudit(from, to, actor, action, resourceId, departmentId, outcome, search, safePage, safeSize, offset);
        }
        return queryAppAudit(from, to, actor, action, resourceType, resourceId, departmentId, outcome, search, safePage, safeSize, offset);
    }

    @Transactional(readOnly = true)
    public AuditEventDto getEventDetail(AuditStream stream, long auditId) {
        if (stream == AuditStream.COMMAND_AUDIT) {
            List<AuditEventDto> rows = jdbcTemplate.query(
                    """
                    SELECT ca.audit_id, ca.chain_seq, ca.occurred_at, ca.actor_type, ca.actor_id,
                           ca.from_status, ca.to_status, ca.command_id, ca.message,
                           ca.prev_hash, ca.record_hash, p.department_id
                    FROM pc_command_audit ca
                    LEFT JOIN pc_command c ON c.command_id = ca.command_id
                    LEFT JOIN pc_master p ON p.pc_id = c.pc_id
                    WHERE ca.audit_id = ?
                    """,
                    (rs, rowNum) -> mapCommandAuditRow(rs),
                    auditId);
            if (rows.isEmpty()) {
                throw new ResourceNotFoundException("Command audit event not found");
            }
            return rows.getFirst();
        }
        List<AuditEventDto> rows = jdbcTemplate.query(
                """
                SELECT a.audit_id, a.chain_seq, a.occurred_at, a.actor_user_id, a.actor_username,
                       a.action, a.target_type, a.target_id, HOST(a.source_ip) AS source_ip,
                       a.outcome, a.details::text AS details_json, a.prev_hash, a.record_hash,
                       u.department_id
                FROM app_audit_log a
                LEFT JOIN app_user u ON u.user_id = a.actor_user_id
                WHERE a.audit_id = ?
                """,
                (rs, rowNum) -> mapAppAuditRow(rs),
                auditId);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Application audit event not found");
        }
        return rows.getFirst();
    }

    private AuditPageResponse queryAppAudit(Instant from, Instant to, String actor, String action,
                                            String resourceType, String resourceId, UUID departmentId,
                                            String outcome, String search, int page, int size, int offset) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();

        if (from != null) {
            where.append(" AND a.occurred_at >= ?");
            params.add(Timestamp.from(from));
        }
        if (to != null) {
            where.append(" AND a.occurred_at <= ?");
            params.add(Timestamp.from(to));
        }
        if (actor != null && !actor.isBlank()) {
            where.append(" AND LOWER(a.actor_username) LIKE ?");
            params.add("%" + actor.trim().toLowerCase(Locale.ROOT) + "%");
        }
        if (action != null && !action.isBlank()) {
            where.append(" AND LOWER(a.action) LIKE ?");
            params.add("%" + action.trim().toLowerCase(Locale.ROOT) + "%");
        }
        if (resourceType != null && !resourceType.isBlank()) {
            where.append(" AND UPPER(a.target_type) = ?");
            params.add(resourceType.trim().toUpperCase(Locale.ROOT));
        }
        if (resourceId != null && !resourceId.isBlank()) {
            where.append(" AND a.target_id = ?");
            params.add(resourceId.trim());
        }
        if (departmentId != null) {
            where.append(" AND u.department_id = ?");
            params.add(departmentId);
        }
        if (outcome != null && !outcome.isBlank()) {
            where.append(" AND UPPER(a.outcome) = ?");
            params.add(outcome.trim().toUpperCase(Locale.ROOT));
        }
        if (search != null && !search.isBlank()) {
            String pat = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
            where.append(" AND (LOWER(a.actor_username) LIKE ? OR LOWER(a.action) LIKE ? OR LOWER(COALESCE(a.target_id, '')) LIKE ?)");
            params.add(pat);
            params.add(pat);
            params.add(pat);
        }

        Long totalObj = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM app_audit_log a LEFT JOIN app_user u ON u.user_id = a.actor_user_id" + where,
                Long.class,
                params.toArray());
        long total = totalObj == null ? 0L : totalObj;

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(size);
        pageParams.add(offset);

        List<AuditEventDto> items = jdbcTemplate.query(
                """
                SELECT a.audit_id, a.chain_seq, a.occurred_at, a.actor_user_id, a.actor_username,
                       a.action, a.target_type, a.target_id, HOST(a.source_ip) AS source_ip,
                       a.outcome, a.details::text AS details_json, a.prev_hash, a.record_hash,
                       u.department_id
                FROM app_audit_log a
                LEFT JOIN app_user u ON u.user_id = a.actor_user_id
                """ + where + " ORDER BY a.chain_seq DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapAppAuditRow(rs),
                pageParams.toArray());

        int totalPages = (int) Math.ceil((double) total / size);
        return new AuditPageResponse(AuditStream.APP_AUDIT.name(), items, page, size, total, totalPages);
    }

    private AuditPageResponse queryCommandAudit(Instant from, Instant to, String actor, String action,
                                                String resourceId, UUID departmentId, String outcome,
                                                String search, int page, int size, int offset) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();

        if (from != null) {
            where.append(" AND ca.occurred_at >= ?");
            params.add(Timestamp.from(from));
        }
        if (to != null) {
            where.append(" AND ca.occurred_at <= ?");
            params.add(Timestamp.from(to));
        }
        if (actor != null && !actor.isBlank()) {
            where.append(" AND LOWER(ca.actor_id) LIKE ?");
            params.add("%" + actor.trim().toLowerCase(Locale.ROOT) + "%");
        }
        if (action != null && !action.isBlank()) {
            where.append(" AND UPPER(ca.to_status) LIKE ?");
            params.add("%" + action.trim().toUpperCase(Locale.ROOT) + "%");
        }
        if (resourceId != null && !resourceId.isBlank()) {
            where.append(" AND ca.command_id::text = ?");
            params.add(resourceId.trim());
        }
        if (departmentId != null) {
            where.append(" AND p.department_id = ?");
            params.add(departmentId);
        }
        if (outcome != null && !outcome.isBlank()) {
            where.append(" AND UPPER(ca.to_status) = ?");
            params.add(outcome.trim().toUpperCase(Locale.ROOT));
        }
        if (search != null && !search.isBlank()) {
            String pat = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
            where.append(" AND (LOWER(ca.actor_id) LIKE ? OR LOWER(ca.to_status) LIKE ? OR LOWER(COALESCE(ca.message, '')) LIKE ? OR ca.command_id::text LIKE ?)");
            params.add(pat);
            params.add(pat);
            params.add(pat);
            params.add(pat);
        }

        Long totalObj = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM pc_command_audit ca
                LEFT JOIN pc_command c ON c.command_id = ca.command_id
                LEFT JOIN pc_master p ON p.pc_id = c.pc_id
                """ + where,
                Long.class,
                params.toArray());
        long total = totalObj == null ? 0L : totalObj;

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(size);
        pageParams.add(offset);

        List<AuditEventDto> items = jdbcTemplate.query(
                """
                SELECT ca.audit_id, ca.chain_seq, ca.occurred_at, ca.actor_type, ca.actor_id,
                       ca.from_status, ca.to_status, ca.command_id, ca.message,
                       ca.prev_hash, ca.record_hash, p.department_id
                FROM pc_command_audit ca
                LEFT JOIN pc_command c ON c.command_id = ca.command_id
                LEFT JOIN pc_master p ON p.pc_id = c.pc_id
                """ + where + " ORDER BY ca.chain_seq DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapCommandAuditRow(rs),
                pageParams.toArray());

        int totalPages = (int) Math.ceil((double) total / size);
        return new AuditPageResponse(AuditStream.COMMAND_AUDIT.name(), items, page, size, total, totalPages);
    }

    private AuditEventDto mapAppAuditRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        String rawDetails = rs.getString("details_json");
        String sanitizedDetails = sanitizeDetailsJson(rawDetails);
        UUID actorUserId = rs.getObject("actor_user_id", UUID.class);
        String username = rs.getString("actor_username");
        String action = rs.getString("action");
        String targetType = rs.getString("target_type");
        String targetId = rs.getString("target_id");
        String outcome = rs.getString("outcome");

        return new AuditEventDto(
                rs.getLong("audit_id"),
                rs.getLong("chain_seq"),
                AuditStream.APP_AUDIT.name(),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                actorUserId != null ? "USER" : "SYSTEM",
                actorUserId != null ? actorUserId.toString() : username,
                username,
                action,
                targetType,
                targetId,
                rs.getObject("department_id", UUID.class),
                outcome,
                rs.getString("source_ip"),
                action + (targetType != null ? " on " + targetType : "") + " (" + outcome + ")",
                sanitizedDetails,
                rs.getString("prev_hash"),
                rs.getString("record_hash")
        );
    }

    private AuditEventDto mapCommandAuditRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        String fromStatus = rs.getString("from_status");
        String toStatus = rs.getString("to_status");
        String message = rs.getString("message");
        UUID commandId = rs.getObject("command_id", UUID.class);
        String desc = (fromStatus != null ? fromStatus : "INIT") + " -> " + toStatus
                + (message != null && !message.isBlank() ? ": " + message : "");
        return new AuditEventDto(
                rs.getLong("audit_id"),
                rs.getLong("chain_seq"),
                AuditStream.COMMAND_AUDIT.name(),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                rs.getString("actor_type"),
                rs.getString("actor_id"),
                rs.getString("actor_id"),
                "COMMAND_" + toStatus,
                "COMMAND",
                commandId.toString(),
                rs.getObject("department_id", UUID.class),
                toStatus,
                null,
                desc,
                null,
                rs.getString("prev_hash"),
                rs.getString("record_hash")
        );
    }

    public String sanitizeDetailsJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return rawJson;
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(rawJson, new TypeReference<>() {});
            Map<String, Object> sanitized = sanitizeMap(parsed);
            return objectMapper.writeValueAsString(sanitized);
        } catch (Exception ex) {
            return rawJson;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> sanitizeMap(Map<String, Object> input) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            String keyLower = entry.getKey().toLowerCase(Locale.ROOT).replace("_", "");
            boolean sensitive = SENSITIVE_KEYS.stream().anyMatch(keyLower::contains);
            if (sensitive) {
                out.put(entry.getKey(), "[REDACTED]");
            } else if (entry.getValue() instanceof Map<?, ?> nested) {
                out.put(entry.getKey(), sanitizeMap((Map<String, Object>) nested));
            } else {
                out.put(entry.getKey(), entry.getValue());
            }
        }
        return out;
    }
}

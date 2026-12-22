package com.pcwatch.backend.audit;

import org.erdtman.jcs.JsonCanonicalizer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AuditService {

    public static final String APP_CHAIN = "APP_AUDIT";
    public static final String COMMAND_CHAIN = "COMMAND_AUDIT";
    public static final String GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000";
    private static final DateTimeFormatter UTC_MICRO_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public AuditService(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.objectMapper = JsonMapper.builder().build();
    }

    @Transactional
    public void record(UUID actorUserId,
                       String actorUsername,
                       String action,
                       String targetType,
                       String targetId,
                       String sourceIp,
                       String outcome,
                       Map<String, Object> details) {

        Map<String, Object> head = jdbcTemplate.queryForMap(
                "SELECT last_seq, last_hash FROM audit_chain_head WHERE chain_name = ? FOR UPDATE",
                APP_CHAIN);

        long prevSeq = ((Number) head.get("last_seq")).longValue();
        String prevHash = (String) head.get("last_hash");
        long nextSeq = prevSeq + 1;
        Instant occurredAt = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);

        String detailsJson = details == null ? null : canonicalizeJson(objectMapper.writeValueAsString(details));

        String recordHash = computeAppAuditHash(
                nextSeq, prevHash, occurredAt, actorUserId, actorUsername,
                action, targetType, targetId, sourceIp, outcome, details);

        jdbcTemplate.update(
                """
                INSERT INTO app_audit_log
                    (chain_seq, actor_user_id, actor_username, action, target_type, target_id,
                     source_ip, outcome, details, prev_hash, record_hash, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS INET), ?, CAST(? AS JSONB), ?, ?, ?)
                """,
                nextSeq,
                actorUserId,
                actorUsername,
                action,
                targetType,
                targetId,
                sourceIp,
                outcome,
                detailsJson,
                prevHash,
                recordHash,
                Timestamp.from(occurredAt));

        jdbcTemplate.update(
                "UPDATE audit_chain_head SET last_seq = ?, last_hash = ?, updated_at = ? WHERE chain_name = ?",
                nextSeq, recordHash, Timestamp.from(occurredAt), APP_CHAIN);
    }

    @Transactional
    public void recordCommandAudit(UUID commandId,
                                   String fromStatus,
                                   String toStatus,
                                   String actorType,
                                   String actorId,
                                   String message) {
        Map<String, Object> head = jdbcTemplate.queryForMap(
                "SELECT last_seq, last_hash FROM audit_chain_head WHERE chain_name = ? FOR UPDATE",
                COMMAND_CHAIN);
        long prevSeq = ((Number) head.get("last_seq")).longValue();
        String prevHash = (String) head.get("last_hash");
        long nextSeq = prevSeq + 1;
        Instant occurredAt = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);

        String recordHash = computeCommandAuditHash(
                nextSeq, prevHash, occurredAt, commandId, fromStatus, toStatus, actorType, actorId, message);

        jdbcTemplate.update(
                """
                INSERT INTO pc_command_audit (
                    chain_seq, command_id, from_status, to_status, actor_type, actor_id,
                    message, prev_hash, record_hash, occurred_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                nextSeq,
                commandId,
                fromStatus,
                toStatus,
                actorType,
                actorId,
                message,
                prevHash,
                recordHash,
                Timestamp.from(occurredAt));

        jdbcTemplate.update(
                "UPDATE audit_chain_head SET last_seq = ?, last_hash = ?, updated_at = ? WHERE chain_name = ?",
                nextSeq, recordHash, Timestamp.from(occurredAt), COMMAND_CHAIN);
    }

    @Transactional(readOnly = true)
    public List<CommandAuditEntry> listCommandAudit(UUID commandId) {
        return jdbcTemplate.query(
                """
                SELECT audit_id, chain_seq, command_id, from_status, to_status, actor_type, actor_id,
                       message, prev_hash, record_hash, occurred_at
                FROM pc_command_audit
                WHERE command_id = ?
                ORDER BY chain_seq ASC
                """,
                (rs, rowNum) -> mapCommandRow(rs),
                commandId);
    }

    @Transactional(readOnly = true)
    public ChainVerificationResult verifyCommandChain() {
        List<CommandAuditEntry> entries = jdbcTemplate.query(
                """
                SELECT audit_id, chain_seq, command_id, from_status, to_status, actor_type, actor_id,
                       message, prev_hash, record_hash, occurred_at
                FROM pc_command_audit
                ORDER BY chain_seq ASC
                """,
                (rs, rowNum) -> mapCommandRow(rs));
        String expectedPrev = GENESIS_HASH;
        long expectedSeq = 1;
        for (CommandAuditEntry e : entries) {
            if (e.chainSeq() != expectedSeq || !expectedPrev.equals(e.prevHash())) {
                return new ChainVerificationResult(false, entries.size(), e.chainSeq(), "Command audit sequence or prev_hash mismatch");
            }
            String recomputed = computeCommandAuditHash(
                    e.chainSeq(), e.prevHash(), e.occurredAt(), e.commandId(),
                    e.fromStatus(), e.toStatus(), e.actorType(), e.actorId(), e.message());
            if (!recomputed.equals(e.recordHash())) {
                return new ChainVerificationResult(false, entries.size(), e.chainSeq(), "Command audit record hash mismatch");
            }
            expectedPrev = e.recordHash();
            expectedSeq++;
        }
        return new ChainVerificationResult(true, entries.size(), null, "Command audit chain verified");
    }

    public String computeCommandAuditHash(long chainSeq,
                                          String prevHash,
                                          Instant occurredAt,
                                          UUID commandId,
                                          String fromStatus,
                                          String toStatus,
                                          String actorType,
                                          String actorId,
                                          String message) {
        Map<String, Object> logicalRecord = new LinkedHashMap<>();
        logicalRecord.put("actorId", actorId);
        logicalRecord.put("actorType", actorType);
        logicalRecord.put("chainName", COMMAND_CHAIN);
        logicalRecord.put("chainSeq", chainSeq);
        logicalRecord.put("commandId", commandId.toString());
        logicalRecord.put("fromStatus", fromStatus);
        logicalRecord.put("message", message);
        logicalRecord.put("occurredAt", UTC_MICRO_FORMATTER.format(occurredAt.truncatedTo(ChronoUnit.MICROS)));
        logicalRecord.put("prevHash", prevHash);
        logicalRecord.put("toStatus", toStatus);
        String rawJson = objectMapper.writeValueAsString(logicalRecord);
        return sha256Hex(canonicalizeJsonBytes(rawJson));
    }

    @Transactional(readOnly = true)
    public List<AuditLogEntry> listRecent(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return jdbcTemplate.query(
                """
                SELECT audit_id, chain_seq, actor_user_id, actor_username, action, target_type,
                       target_id, HOST(source_ip) AS source_ip, outcome, details::text AS details_json,
                       prev_hash, record_hash, occurred_at
                FROM app_audit_log
                ORDER BY chain_seq DESC
                LIMIT ?
                """,
                (rs, rowNum) -> mapRow(rs),
                safeLimit);
    }

    @Transactional(readOnly = true)
    public ChainVerificationResult verifyChain() {
        List<AuditLogEntry> entries = jdbcTemplate.query(
                """
                SELECT audit_id, chain_seq, actor_user_id, actor_username, action, target_type,
                       target_id, HOST(source_ip) AS source_ip, outcome, details::text AS details_json,
                       prev_hash, record_hash, occurred_at
                FROM app_audit_log
                ORDER BY chain_seq ASC
                """,
                (rs, rowNum) -> mapRow(rs));
        return verifyEntries(entries);
    }

    public ChainVerificationResult verifyEntries(List<AuditLogEntry> entries) {
        String expectedPrev = GENESIS_HASH;
        long expectedSeq = 1;
        for (AuditLogEntry e : entries) {
            if (e.chainSeq() != expectedSeq || !expectedPrev.equals(e.prevHash())) {
                return new ChainVerificationResult(false, entries.size(), e.chainSeq(), "Sequence or prev_hash mismatch");
            }
            Map<String, Object> details = e.detailsJson() == null
                    ? null
                    : objectMapper.readValue(e.detailsJson(), new TypeReference<>() {});
            String recomputed = computeAppAuditHash(
                    e.chainSeq(), e.prevHash(), e.occurredAt(), e.actorUserId(), e.actorUsername(),
                    e.action(), e.targetType(), e.targetId(), e.sourceIp(), e.outcome(), details);
            if (!recomputed.equals(e.recordHash())) {
                return new ChainVerificationResult(false, entries.size(), e.chainSeq(), "Record hash mismatch");
            }
            expectedPrev = e.recordHash();
            expectedSeq++;
        }
        return new ChainVerificationResult(true, entries.size(), null, "Chain verified");
    }

    public String computeAppAuditHash(long chainSeq,
                                      String prevHash,
                                      Instant occurredAt,
                                      UUID actorUserId,
                                      String actorUsername,
                                      String action,
                                      String targetType,
                                      String targetId,
                                      String sourceIp,
                                      String outcome,
                                      Map<String, Object> details) {
        byte[] canonicalBytes = canonicalizeAppAuditBytes(
                chainSeq, prevHash, occurredAt, actorUserId, actorUsername,
                action, targetType, targetId, sourceIp, outcome, details);
        return sha256Hex(canonicalBytes);
    }

    public byte[] canonicalizeAppAuditBytes(long chainSeq,
                                            String prevHash,
                                            Instant occurredAt,
                                            UUID actorUserId,
                                            String actorUsername,
                                            String action,
                                            String targetType,
                                            String targetId,
                                            String sourceIp,
                                            String outcome,
                                            Map<String, Object> details) {
        Map<String, Object> logicalRecord = new LinkedHashMap<>();
        logicalRecord.put("action", action);
        logicalRecord.put("actorUserId", actorUserId != null ? actorUserId.toString() : null);
        logicalRecord.put("actorUsername", actorUsername);
        logicalRecord.put("chainName", APP_CHAIN);
        logicalRecord.put("chainSeq", chainSeq);
        logicalRecord.put("details", details);
        logicalRecord.put("occurredAt", UTC_MICRO_FORMATTER.format(occurredAt.truncatedTo(ChronoUnit.MICROS)));
        logicalRecord.put("outcome", outcome);
        logicalRecord.put("prevHash", prevHash);
        logicalRecord.put("sourceIp", sourceIp);
        logicalRecord.put("targetId", targetId);
        logicalRecord.put("targetType", targetType);

        String rawJson = objectMapper.writeValueAsString(logicalRecord);
        return canonicalizeJsonBytes(rawJson);
    }

    public static String canonicalizeJson(String rawJson) {
        try {
            return new JsonCanonicalizer(rawJson).getEncodedString();
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to canonicalize JSON per RFC 8785", ex);
        }
    }

    public static byte[] canonicalizeJsonBytes(String rawJson) {
        try {
            return new JsonCanonicalizer(rawJson).getEncodedUTF8();
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to canonicalize JSON per RFC 8785", ex);
        }
    }

    private static AuditLogEntry mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new AuditLogEntry(
                rs.getLong("audit_id"),
                rs.getLong("chain_seq"),
                rs.getObject("actor_user_id", UUID.class),
                rs.getString("actor_username"),
                rs.getString("action"),
                rs.getString("target_type"),
                rs.getString("target_id"),
                rs.getString("source_ip"),
                rs.getString("outcome"),
                rs.getString("details_json"),
                rs.getString("prev_hash"),
                rs.getString("record_hash"),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant());
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static CommandAuditEntry mapCommandRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new CommandAuditEntry(
                rs.getLong("audit_id"),
                rs.getLong("chain_seq"),
                rs.getObject("command_id", UUID.class),
                rs.getString("from_status"),
                rs.getString("to_status"),
                rs.getString("actor_type"),
                rs.getString("actor_id"),
                rs.getString("message"),
                rs.getString("prev_hash"),
                rs.getString("record_hash"),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant());
    }

    public record AuditLogEntry(
            long auditId,
            long chainSeq,
            UUID actorUserId,
            String actorUsername,
            String action,
            String targetType,
            String targetId,
            String sourceIp,
            String outcome,
            String detailsJson,
            String prevHash,
            String recordHash,
            Instant occurredAt) {
    }

    public record CommandAuditEntry(
            long auditId,
            long chainSeq,
            UUID commandId,
            String fromStatus,
            String toStatus,
            String actorType,
            String actorId,
            String message,
            String prevHash,
            String recordHash,
            Instant occurredAt) {
    }

    public record ChainVerificationResult(boolean valid, int totalRecords, Long failedAtSeq, String message) {
    }
}

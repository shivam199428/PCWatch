package com.pcwatch.backend.auth;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.config.PcWatchProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class RefreshTokenService {

    private final JdbcTemplate jdbcTemplate;
    private final PcWatchProperties properties;
    private final AuditService auditService;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    public RefreshTokenService(JdbcTemplate jdbcTemplate,
                               PcWatchProperties properties,
                               AuditService auditService,
                               Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public String createNewFamilyToken(UUID userId) {
        UUID familyId = UUID.randomUUID();
        return insertToken(userId, familyId);
    }

    @Transactional(noRollbackFor = RefreshReuseException.class)
    public RotationResult rotateToken(String rawToken, String sourceIp) {
        String tokenHash = sha256Hex(rawToken);
        List<TokenRow> rows = jdbcTemplate.query(
                """
                SELECT token_id, user_id, family_id, expires_at, revoked_at, replaced_by_token_id
                FROM app_refresh_token
                WHERE token_hash = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new TokenRow(
                        rs.getObject("token_id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("family_id", UUID.class),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getTimestamp("revoked_at") != null ? rs.getTimestamp("revoked_at").toInstant() : null,
                        rs.getObject("replaced_by_token_id", UUID.class)),
                tokenHash);

        if (rows.isEmpty()) {
            throw new InvalidRefreshTokenException("Invalid refresh token");
        }

        TokenRow current = rows.getFirst();
        Instant now = Instant.now(clock);

        // Reuse detection: if token was already replaced or revoked, revoke entire family!
        if (current.replacedByTokenId() != null || current.revokedAt() != null) {
            revokeFamily(current.familyId(), now);
            auditService.record(
                    current.userId(), null, "REFRESH_TOKEN_REUSE_DETECTED",
                    "REFRESH_FAMILY", current.familyId().toString(),
                    sourceIp, "DENIED", Map.of("tokenId", current.tokenId().toString()));
            throw new RefreshReuseException("Refresh token reuse detected; session family revoked");
        }

        if (!current.expiresAt().isAfter(now)) {
            revokeFamily(current.familyId(), now);
            throw new InvalidRefreshTokenException("Refresh token expired");
        }

        UUID newTokenId = UUID.randomUUID();
        String newRawToken = generateOpaqueToken();
        String newHash = sha256Hex(newRawToken);
        Instant newExpiresAt = now.plus(properties.getSecurity().getJwt().getRefreshTokenTtlDays(), ChronoUnit.DAYS);

        jdbcTemplate.update(
                """
                INSERT INTO app_refresh_token (token_id, user_id, family_id, token_hash, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                newTokenId, current.userId(), current.familyId(), newHash,
                Timestamp.from(newExpiresAt), Timestamp.from(now));

        jdbcTemplate.update(
                "UPDATE app_refresh_token SET revoked_at = ?, replaced_by_token_id = ? WHERE token_id = ?",
                Timestamp.from(now), newTokenId, current.tokenId());

        return new RotationResult(current.userId(), newRawToken);
    }

    @Transactional
    public void revokeByRawToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        String hash = sha256Hex(rawToken);
        List<UUID> families = jdbcTemplate.queryForList(
                "SELECT family_id FROM app_refresh_token WHERE token_hash = ?",
                UUID.class, hash);
        Instant now = Instant.now(clock);
        for (UUID familyId : families) {
            revokeFamily(familyId, now);
        }
    }

    @Transactional
    public void revokeAllForUser(UUID userId) {
        Instant now = Instant.now(clock);
        jdbcTemplate.update(
                "UPDATE app_refresh_token SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL",
                Timestamp.from(now), userId);
    }

    private void revokeFamily(UUID familyId, Instant now) {
        jdbcTemplate.update(
                "UPDATE app_refresh_token SET revoked_at = ? WHERE family_id = ? AND revoked_at IS NULL",
                Timestamp.from(now), familyId);
    }

    private String insertToken(UUID userId, UUID familyId) {
        Instant now = Instant.now(clock);
        Instant expiresAt = now.plus(properties.getSecurity().getJwt().getRefreshTokenTtlDays(), ChronoUnit.DAYS);
        String raw = generateOpaqueToken();
        jdbcTemplate.update(
                """
                INSERT INTO app_refresh_token (token_id, user_id, family_id, token_hash, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                UUID.randomUUID(), userId, familyId, sha256Hex(raw),
                Timestamp.from(expiresAt), Timestamp.from(now));
        return raw;
    }

    private String generateOpaqueToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return "pcw_rt_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256Hex(String token) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private record TokenRow(
            UUID tokenId,
            UUID userId,
            UUID familyId,
            Instant expiresAt,
            Instant revokedAt,
            UUID replacedByTokenId) {
    }

    public record RotationResult(UUID userId, String newRefreshToken) {
    }

    public static class InvalidRefreshTokenException extends RuntimeException {
        public InvalidRefreshTokenException(String message) {
            super(message);
        }
    }

    public static class RefreshReuseException extends InvalidRefreshTokenException {
        public RefreshReuseException(String message) {
            super(message);
        }
    }
}

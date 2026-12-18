package com.pcwatch.backend.user;

import com.pcwatch.backend.auth.RoleName;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
public class UserRepository {

    private final JdbcTemplate jdbcTemplate;

    public UserRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<UserRecord> findByUsernameOrEmail(String login) {
        List<UserRecord> list = jdbcTemplate.query(
                """
                SELECT user_id, username, email, password_hash, full_name, department_id,
                       is_active, must_change_password, mfa_enabled, totp_secret_encrypted,
                       failed_login_attempts, locked_until, last_login_at
                FROM app_user
                WHERE LOWER(username) = LOWER(?) OR LOWER(email) = LOWER(?)
                """,
                (rs, rowNum) -> {
                    UUID userId = rs.getObject("user_id", UUID.class);
                    Timestamp locked = rs.getTimestamp("locked_until");
                    Timestamp lastLogin = rs.getTimestamp("last_login_at");
                    return new UserRecord(
                            userId,
                            rs.getString("username"),
                            rs.getString("email"),
                            rs.getString("password_hash"),
                            rs.getString("full_name"),
                            rs.getObject("department_id", UUID.class),
                            rs.getBoolean("is_active"),
                            rs.getBoolean("must_change_password"),
                            rs.getBoolean("mfa_enabled"),
                            rs.getString("totp_secret_encrypted"),
                            rs.getInt("failed_login_attempts"),
                            locked != null ? locked.toInstant() : null,
                            lastLogin != null ? lastLogin.toInstant() : null,
                            findRolesByUserId(userId));
                },
                login, login);
        return list.stream().findFirst();
    }

    public Optional<UserRecord> findById(UUID userId) {
        List<UserRecord> list = jdbcTemplate.query(
                """
                SELECT user_id, username, email, password_hash, full_name, department_id,
                       is_active, must_change_password, mfa_enabled, totp_secret_encrypted,
                       failed_login_attempts, locked_until, last_login_at
                FROM app_user
                WHERE user_id = ?
                """,
                (rs, rowNum) -> {
                    Timestamp locked = rs.getTimestamp("locked_until");
                    Timestamp lastLogin = rs.getTimestamp("last_login_at");
                    return new UserRecord(
                            userId,
                            rs.getString("username"),
                            rs.getString("email"),
                            rs.getString("password_hash"),
                            rs.getString("full_name"),
                            rs.getObject("department_id", UUID.class),
                            rs.getBoolean("is_active"),
                            rs.getBoolean("must_change_password"),
                            rs.getBoolean("mfa_enabled"),
                            rs.getString("totp_secret_encrypted"),
                            rs.getInt("failed_login_attempts"),
                            locked != null ? locked.toInstant() : null,
                            lastLogin != null ? lastLogin.toInstant() : null,
                            findRolesByUserId(userId));
                },
                userId);
        return list.stream().findFirst();
    }

    public Set<RoleName> findRolesByUserId(UUID userId) {
        List<String> roleNames = jdbcTemplate.queryForList(
                """
                SELECT r.role_name
                FROM app_role r
                JOIN app_user_role ur ON ur.role_id = r.role_id
                WHERE ur.user_id = ?
                """,
                String.class,
                userId);
        EnumSet<RoleName> roles = EnumSet.noneOf(RoleName.class);
        for (String name : roleNames) {
            roles.add(RoleName.valueOf(name));
        }
        return Set.copyOf(roles);
    }

    public boolean existsAnySuperAdmin() {
        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM app_user u
                JOIN app_user_role ur ON ur.user_id = u.user_id
                JOIN app_role r ON r.role_id = ur.role_id
                WHERE r.role_name = 'SUPER_ADMIN'
                """,
                Integer.class);
        return count != null && count > 0;
    }

    public void insertUser(UUID userId,
                           String username,
                           String email,
                           String passwordHash,
                           String fullName,
                           UUID departmentId,
                           boolean mustChangePassword,
                           Instant now) {
        jdbcTemplate.update(
                """
                INSERT INTO app_user
                    (user_id, username, email, password_hash, full_name, department_id,
                     is_active, must_change_password, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, TRUE, ?, ?, ?)
                """,
                userId, username, email, passwordHash, fullName, departmentId,
                mustChangePassword, Timestamp.from(now), Timestamp.from(now));
    }

    public void replaceRoles(UUID userId, Set<RoleName> roles) {
        jdbcTemplate.update("DELETE FROM app_user_role WHERE user_id = ?", userId);
        for (RoleName role : roles) {
            jdbcTemplate.update(
                    """
                    INSERT INTO app_user_role (user_id, role_id)
                    SELECT ?, role_id FROM app_role WHERE role_name = ?
                    """,
                    userId, role.name());
        }
    }

    public void recordFailedLogin(UUID userId, int newCount, Instant lockedUntil, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE app_user
                SET failed_login_attempts = ?, locked_until = ?, updated_at = ?
                WHERE user_id = ?
                """,
                newCount,
                lockedUntil != null ? Timestamp.from(lockedUntil) : null,
                Timestamp.from(now),
                userId);
    }

    public void recordSuccessfulLogin(UUID userId, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE app_user
                SET failed_login_attempts = 0, locked_until = NULL, last_login_at = ?, updated_at = ?
                WHERE user_id = ?
                """,
                Timestamp.from(now), Timestamp.from(now), userId);
    }

    public void updatePasswordHash(UUID userId, String newHash, boolean mustChangePassword, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE app_user
                SET password_hash = ?, must_change_password = ?, updated_at = ?
                WHERE user_id = ?
                """,
                newHash, mustChangePassword, Timestamp.from(now), userId);
    }

    public void savePendingTotpSecret(UUID userId, String encryptedSecret, Instant now) {
        jdbcTemplate.update(
                "UPDATE app_user SET totp_secret_encrypted = ?, updated_at = ? WHERE user_id = ?",
                encryptedSecret, Timestamp.from(now), userId);
    }

    public void setMfaEnabled(UUID userId, boolean enabled, boolean clearSecret, Instant now) {
        if (clearSecret) {
            jdbcTemplate.update(
                    "UPDATE app_user SET mfa_enabled = ?, totp_secret_encrypted = NULL, updated_at = ? WHERE user_id = ?",
                    enabled, Timestamp.from(now), userId);
        } else {
            jdbcTemplate.update(
                    "UPDATE app_user SET mfa_enabled = ?, updated_at = ? WHERE user_id = ?",
                    enabled, Timestamp.from(now), userId);
        }
    }

    public void setActive(UUID userId, boolean active, Instant now) {
        jdbcTemplate.update(
                "UPDATE app_user SET is_active = ?, updated_at = ? WHERE user_id = ?",
                active, Timestamp.from(now), userId);
    }

    public List<UserSummary> listAllUsers() {
        return jdbcTemplate.query(
                """
                SELECT user_id, username, email, full_name, department_id, is_active,
                       must_change_password, mfa_enabled, last_login_at, created_at
                FROM app_user
                ORDER BY username ASC
                """,
                (rs, rowNum) -> {
                    UUID uid = rs.getObject("user_id", UUID.class);
                    Timestamp lastLogin = rs.getTimestamp("last_login_at");
                    return new UserSummary(
                            uid,
                            rs.getString("username"),
                            rs.getString("email"),
                            rs.getString("full_name"),
                            rs.getObject("department_id", UUID.class),
                            rs.getBoolean("is_active"),
                            rs.getBoolean("must_change_password"),
                            rs.getBoolean("mfa_enabled"),
                            findRolesByUserId(uid),
                            lastLogin != null ? lastLogin.toInstant() : null,
                            rs.getTimestamp("created_at").toInstant());
                });
    }

    public record UserSummary(
            UUID userId,
            String username,
            String email,
            String fullName,
            UUID departmentId,
            boolean active,
            boolean mustChangePassword,
            boolean mfaEnabled,
            Set<RoleName> roles,
            Instant lastLoginAt,
            Instant createdAt) {
    }
}

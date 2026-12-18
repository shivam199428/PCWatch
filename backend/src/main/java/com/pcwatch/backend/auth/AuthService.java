package com.pcwatch.backend.auth;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.config.PcWatchProperties;
import com.pcwatch.backend.user.UserRecord;
import com.pcwatch.backend.user.UserRepository;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final RefreshTokenService refreshTokenService;
    private final TotpService totpService;
    private final AuditService auditService;
    private final PcWatchProperties properties;
    private final Clock clock;

    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       JwtService jwtService,
                       RefreshTokenService refreshTokenService,
                       TotpService totpService,
                       AuditService auditService,
                       PcWatchProperties properties,
                       Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.refreshTokenService = refreshTokenService;
        this.totpService = totpService;
        this.auditService = auditService;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional(noRollbackFor = {BadCredentialsException.class, LockedException.class})
    public LoginResult login(String usernameOrEmail, String password, String totpCode, String sourceIp) {
        UserRecord user = userRepository.findByUsernameOrEmail(usernameOrEmail)
                .orElseThrow(() -> {
                    auditService.record(null, usernameOrEmail, "USER_LOGIN", "USER", usernameOrEmail,
                            sourceIp, "DENIED", Map.of("reason", "INVALID_CREDENTIALS"));
                    return new BadCredentialsException("Invalid username or password");
                });

        Instant now = Instant.now(clock);
        if (!user.active()) {
            auditService.record(user.userId(), user.username(), "USER_LOGIN", "USER", user.userId().toString(),
                    sourceIp, "DENIED", Map.of("reason", "ACCOUNT_DISABLED"));
            throw new BadCredentialsException("Invalid username or password");
        }

        if (user.lockedUntil() != null && user.lockedUntil().isAfter(now)) {
            auditService.record(user.userId(), user.username(), "USER_LOGIN", "USER", user.userId().toString(),
                    sourceIp, "DENIED", Map.of("reason", "ACCOUNT_LOCKED"));
            throw new LockedException("Account temporarily locked due to repeated failed login attempts");
        }

        if (!passwordEncoder.matches(password, user.passwordHash())) {
            int nextAttempts = user.failedLoginAttempts() + 1;
            Instant lockUntil = nextAttempts >= properties.getSecurity().getMaxFailedLoginAttempts()
                    ? now.plus(properties.getSecurity().getLockoutMinutes(), ChronoUnit.MINUTES)
                    : null;
            userRepository.recordFailedLogin(user.userId(), nextAttempts, lockUntil, now);
            auditService.record(user.userId(), user.username(), "USER_LOGIN", "USER", user.userId().toString(),
                    sourceIp, "DENIED", Map.of("reason", "INVALID_CREDENTIALS", "failedAttempts", nextAttempts));
            throw new BadCredentialsException("Invalid username or password");
        }

        if (user.mfaEnabled()) {
            if (totpCode == null || totpCode.isBlank()
                    || user.totpSecretEncrypted() == null
                    || !totpService.verifyCode(totpService.decryptSecret(user.totpSecretEncrypted()), totpCode)) {
                auditService.record(user.userId(), user.username(), "USER_LOGIN", "USER", user.userId().toString(),
                        sourceIp, "DENIED", Map.of("reason", "INVALID_TOTP"));
                throw new BadCredentialsException("Invalid credentials or MFA code");
            }
        }

        userRepository.recordSuccessfulLogin(user.userId(), now);
        PcWatchPrincipal principal = toPrincipal(user);
        String accessToken = jwtService.issueAccessToken(principal);
        String refreshToken = refreshTokenService.createNewFamilyToken(user.userId());

        auditService.record(user.userId(), user.username(), "USER_LOGIN", "USER", user.userId().toString(),
                sourceIp, "SUCCESS", Map.of("mustChangePassword", user.mustChangePassword()));

        return new LoginResult(accessToken, refreshToken,
                properties.getSecurity().getJwt().getAccessTokenTtlSec(), principal);
    }

    @Transactional(noRollbackFor = RefreshTokenService.InvalidRefreshTokenException.class)
    public RefreshResult refresh(String rawRefreshToken, String sourceIp) {
        RefreshTokenService.RotationResult rotated = refreshTokenService.rotateToken(rawRefreshToken, sourceIp);
        UserRecord user = userRepository.findById(rotated.userId())
                .filter(UserRecord::active)
                .orElseThrow(() -> new BadCredentialsException("User inactive or missing"));

        PcWatchPrincipal principal = toPrincipal(user);
        String accessToken = jwtService.issueAccessToken(principal);
        return new RefreshResult(accessToken, rotated.newRefreshToken(),
                properties.getSecurity().getJwt().getAccessTokenTtlSec(), principal);
    }

    @Transactional
    public void logout(UUID userId, String username, String rawRefreshToken, String sourceIp) {
        refreshTokenService.revokeByRawToken(rawRefreshToken);
        auditService.record(userId, username, "USER_LOGOUT", "USER",
                userId != null ? userId.toString() : null, sourceIp, "SUCCESS", null);
    }

    @Transactional
    public void changePassword(UUID userId, String currentPassword, String newPassword, String sourceIp) {
        UserRecord user = userRepository.findById(userId)
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        if (!passwordEncoder.matches(currentPassword, user.passwordHash())) {
            auditService.record(user.userId(), user.username(), "PASSWORD_CHANGE", "USER", user.userId().toString(),
                    sourceIp, "DENIED", Map.of("reason", "CURRENT_PASSWORD_MISMATCH"));
            throw new BadCredentialsException("Current password is incorrect");
        }
        String newHash = passwordEncoder.encode(newPassword);
        userRepository.updatePasswordHash(userId, newHash, false, Instant.now(clock));
        refreshTokenService.revokeAllForUser(userId);
        auditService.record(user.userId(), user.username(), "PASSWORD_CHANGE", "USER", user.userId().toString(),
                sourceIp, "SUCCESS", null);
    }

    @Transactional
    public MfaEnrollmentResult enrollMfa(UUID userId, String sourceIp) {
        UserRecord user = userRepository.findById(userId)
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        String secret = totpService.generateBase32Secret();
        String encrypted = totpService.encryptSecret(secret);
        userRepository.savePendingTotpSecret(userId, encrypted, Instant.now(clock));
        String otpAuthUri = totpService.buildOtpAuthUri(user.username(), secret);
        auditService.record(user.userId(), user.username(), "MFA_ENROLL_INITIATED", "USER", user.userId().toString(),
                sourceIp, "SUCCESS", null);
        return new MfaEnrollmentResult(secret, otpAuthUri);
    }

    @Transactional
    public void verifyAndActivateMfa(UUID userId, String totpCode, String sourceIp) {
        UserRecord user = userRepository.findById(userId)
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        if (user.totpSecretEncrypted() == null) {
            throw new IllegalStateException("MFA enrollment has not been initiated");
        }
        String secret = totpService.decryptSecret(user.totpSecretEncrypted());
        if (!totpService.verifyCode(secret, totpCode)) {
            auditService.record(user.userId(), user.username(), "MFA_ACTIVATE", "USER", user.userId().toString(),
                    sourceIp, "DENIED", Map.of("reason", "INVALID_TOTP"));
            throw new BadCredentialsException("Invalid TOTP verification code");
        }
        userRepository.setMfaEnabled(userId, true, false, Instant.now(clock));
        auditService.record(user.userId(), user.username(), "MFA_ACTIVATE", "USER", user.userId().toString(),
                sourceIp, "SUCCESS", null);
    }

    @Transactional
    public void deactivateMfa(UUID userId, String password, String totpCode, String sourceIp) {
        UserRecord user = userRepository.findById(userId)
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        if (!passwordEncoder.matches(password, user.passwordHash())) {
            throw new BadCredentialsException("Invalid password");
        }
        if (user.mfaEnabled() && (user.totpSecretEncrypted() == null
                || !totpService.verifyCode(totpService.decryptSecret(user.totpSecretEncrypted()), totpCode))) {
            throw new BadCredentialsException("Invalid TOTP code");
        }
        userRepository.setMfaEnabled(userId, false, true, Instant.now(clock));
        auditService.record(user.userId(), user.username(), "MFA_DEACTIVATE", "USER", user.userId().toString(),
                sourceIp, "SUCCESS", null);
    }

    @Transactional
    public ElevationResult reauthenticate(UUID userId, String password, String totpCode, String sourceIp) {
        UserRecord user = userRepository.findById(userId)
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        if (!user.active() || !passwordEncoder.matches(password, user.passwordHash())) {
            auditService.record(user.userId(), user.username(), "STEP_UP_REAUTH", "USER", user.userId().toString(),
                    sourceIp, "DENIED", Map.of("reason", "INVALID_PASSWORD"));
            throw new BadCredentialsException("Re-authentication failed");
        }
        if (user.mfaEnabled()) {
            if (totpCode == null || user.totpSecretEncrypted() == null
                    || !totpService.verifyCode(totpService.decryptSecret(user.totpSecretEncrypted()), totpCode)) {
                auditService.record(user.userId(), user.username(), "STEP_UP_REAUTH", "USER", user.userId().toString(),
                        sourceIp, "DENIED", Map.of("reason", "INVALID_TOTP"));
                throw new BadCredentialsException("Re-authentication failed");
            }
        }
        String elevationToken = jwtService.issueElevationToken(user.userId(), user.username());
        auditService.record(user.userId(), user.username(), "STEP_UP_REAUTH", "USER", user.userId().toString(),
                sourceIp, "SUCCESS", null);
        return new ElevationResult(elevationToken, properties.getSecurity().getJwt().getElevationTokenTtlSec());
    }

    private static PcWatchPrincipal toPrincipal(UserRecord user) {
        return new PcWatchPrincipal(
                user.userId(),
                user.username(),
                user.departmentId(),
                user.roles(),
                RolePermissionMatrix.permissionsFor(user.roles()),
                user.mustChangePassword());
    }

    public record LoginResult(String accessToken, String refreshToken, long expiresInSeconds, PcWatchPrincipal principal) {
    }

    public record RefreshResult(String accessToken, String refreshToken, long expiresInSeconds, PcWatchPrincipal principal) {
    }

    public record MfaEnrollmentResult(String secret, String otpAuthUri) {
    }

    public record ElevationResult(String elevationToken, long validForSeconds) {
    }
}

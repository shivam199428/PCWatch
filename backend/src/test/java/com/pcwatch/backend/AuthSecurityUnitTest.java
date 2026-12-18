package com.pcwatch.backend;

import com.pcwatch.backend.auth.DepartmentAccessGuard;
import com.pcwatch.backend.auth.JwtService;
import com.pcwatch.backend.auth.PcWatchPrincipal;
import com.pcwatch.backend.auth.Permission;
import com.pcwatch.backend.auth.RoleName;
import com.pcwatch.backend.auth.RolePermissionMatrix;
import com.pcwatch.backend.auth.TotpService;
import com.pcwatch.backend.config.PcWatchProperties;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthSecurityUnitTest {

    @Test
    void rolePermissionMatrixMatchesApprovedSecuritySpec() {
        assertThat(RolePermissionMatrix.permissionsFor(Set.of(RoleName.SUPER_ADMIN)))
                .containsAll(Set.of(Permission.values()));

        assertThat(RolePermissionMatrix.permissionsFor(Set.of(RoleName.IT_ADMIN)))
                .contains(Permission.EXECUTE_SHUTDOWN, Permission.MANAGE_AGENTS)
                .doesNotContain(Permission.MANAGE_USERS, Permission.VIEW_AUDIT_LOGS);

        assertThat(RolePermissionMatrix.permissionsFor(Set.of(RoleName.MONITORING_OPERATOR)))
                .containsExactlyInAnyOrder(Permission.VIEW_PCS, Permission.VIEW_REPORTS);

        assertThat(RolePermissionMatrix.permissionsFor(Set.of(RoleName.DEPARTMENT_ADMIN)))
                .containsExactlyInAnyOrder(Permission.VIEW_PCS, Permission.REGISTER_PCS, Permission.VIEW_REPORTS);

        assertThat(RolePermissionMatrix.permissionsFor(Set.of(RoleName.AUDITOR)))
                .containsExactlyInAnyOrder(Permission.VIEW_PCS, Permission.VIEW_REPORTS, Permission.VIEW_AUDIT_LOGS);
    }

    @Test
    void departmentAccessGuardEnforcesDepartmentIsolation() {
        DepartmentAccessGuard guard = new DepartmentAccessGuard();
        UUID deptA = UUID.randomUUID();
        UUID deptB = UUID.randomUUID();

        PcWatchPrincipal deptAdmin = new PcWatchPrincipal(
                UUID.randomUUID(), "dept_a_admin", deptA,
                Set.of(RoleName.DEPARTMENT_ADMIN),
                RolePermissionMatrix.permissionsFor(Set.of(RoleName.DEPARTMENT_ADMIN)),
                false);

        guard.assertCanAccessDepartment(deptAdmin, deptA);
        assertThatThrownBy(() -> guard.assertCanAccessDepartment(deptAdmin, deptB))
                .isInstanceOf(AccessDeniedException.class);

        PcWatchPrincipal superAdmin = new PcWatchPrincipal(
                UUID.randomUUID(), "admin", null,
                Set.of(RoleName.SUPER_ADMIN),
                RolePermissionMatrix.permissionsFor(Set.of(RoleName.SUPER_ADMIN)),
                false);
        guard.assertCanAccessDepartment(superAdmin, deptB);
    }

    @Test
    void jwtServiceValidatesClaimsSignatureExpiryAndTokenType() {
        PcWatchProperties props = new PcWatchProperties();
        props.getSecurity().getJwt().setHmacSecretBase64(
                Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes()));
        props.getSecurity().getJwt().setAccessTokenTtlSec(60);

        Instant t0 = Instant.parse("2026-12-18T12:00:00Z");
        JwtService jwtT0 = new JwtService(props, Clock.fixed(t0, ZoneOffset.UTC));

        UUID uid = UUID.randomUUID();
        PcWatchPrincipal principal = new PcWatchPrincipal(
                uid, "admin", null, Set.of(RoleName.SUPER_ADMIN),
                RolePermissionMatrix.permissionsFor(Set.of(RoleName.SUPER_ADMIN)), false);

        String accessToken = jwtT0.issueAccessToken(principal);
        PcWatchPrincipal parsed = jwtT0.parseAndValidateAccessToken(accessToken);
        assertThat(parsed.userId()).isEqualTo(uid);
        assertThat(parsed.username()).isEqualTo("admin");
        assertThat(parsed.roles()).containsExactly(RoleName.SUPER_ADMIN);

        // Tampered signature rejected
        String tampered = accessToken.substring(0, accessToken.length() - 3) + "xxx";
        assertThatThrownBy(() -> jwtT0.parseAndValidateAccessToken(tampered))
                .isInstanceOf(JwtService.InvalidJwtException.class);

        // Expired token rejected
        JwtService jwtExpired = new JwtService(props, Clock.fixed(t0.plusSeconds(120), ZoneOffset.UTC));
        assertThatThrownBy(() -> jwtExpired.parseAndValidateAccessToken(accessToken))
                .isInstanceOf(JwtService.InvalidJwtException.class);

        // Elevation token cannot be used as access token
        String elev = jwtT0.issueElevationToken(uid, "admin");
        assertThatThrownBy(() -> jwtT0.parseAndValidateAccessToken(elev))
                .isInstanceOf(JwtService.InvalidJwtException.class);
        assertThat(jwtT0.parseAndValidateElevationToken(elev)).isEqualTo(uid);
    }

    @Test
    void totpServiceEncryptsSecretsAndValidatesWindow() {
        PcWatchProperties props = new PcWatchProperties();
        props.getSecurity().setTotpEncryptionKeyBase64(
                Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes()));

        Instant t0 = Instant.parse("2026-12-18T12:00:00Z");
        TotpService totpT0 = new TotpService(props, Clock.fixed(t0, ZoneOffset.UTC));
        String secret = totpT0.generateBase32Secret();
        String encrypted = totpT0.encryptSecret(secret);
        assertThat(encrypted).isNotEqualTo(secret);
        assertThat(totpT0.decryptSecret(encrypted)).isEqualTo(secret);
        assertThat(totpT0.buildOtpAuthUri("admin", secret)).startsWith("otpauth://totp/");

        String code = totpT0.generateCurrentCode(secret);
        assertThat(totpT0.verifyCode(secret, code)).isTrue();
        assertThat(totpT0.verifyCode(secret, "000000")).isFalse();

        // Out-of-window (120 seconds later) rejected
        TotpService totpLater = new TotpService(props, Clock.fixed(t0.plusSeconds(120), ZoneOffset.UTC));
        assertThat(totpLater.verifyCode(secret, code)).isFalse();
    }
}

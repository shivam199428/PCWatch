package com.pcwatch.backend;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.auth.JwtService;
import com.pcwatch.backend.auth.RoleName;
import com.pcwatch.backend.auth.TotpService;
import com.pcwatch.backend.config.PcWatchProperties;
import com.pcwatch.backend.user.SuperAdminBootstrap;
import com.pcwatch.backend.user.UserRecord;
import com.pcwatch.backend.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuditAndBootstrapSecurityUnitTest {

    private static final Instant FIXED_TIME = Instant.parse("2026-12-18T12:00:00.123456Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_TIME, ZoneOffset.UTC);

    @Test
    void rfc8785CanonicalizationMatchesStandardVectors() {
        // RFC 8785 number, string escaping, unicode, boolean, null, nested array/object rules
        String inputA = "{\"b\":1.0,\"a\":-0.0,\"u\":\"caf\\u00e9/\\n\",\"arr\":[{\"z\":true,\"a\":null},false]}";
        String inputB = "{\"arr\":[{\"a\":null,\"z\":true},false],\"u\":\"café/\\n\",\"a\":0,\"b\":1}";

        String canonA = AuditService.canonicalizeJson(inputA);
        String canonB = AuditService.canonicalizeJson(inputB);

        assertThat(canonA).isEqualTo(canonB);
        assertThat(canonA).isEqualTo("{\"a\":0,\"arr\":[{\"a\":null,\"z\":true},false],\"b\":1,\"u\":\"café/\\n\"}");
        assertThat(AuditService.canonicalizeJsonBytes(inputA))
                .isEqualTo(canonA.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void auditChainVerificationDetectsTamperingMissingAndReorderedRecords() {
        AuditService auditService = new AuditService(null, FIXED_CLOCK);
        UUID uid = UUID.fromString("11111111-1111-1111-1111-111111111111");

        Map<String, Object> details1 = new LinkedHashMap<>();
        details1.put("z", 1.0);
        details1.put("a", "ok");

        String hash1 = auditService.computeAppAuditHash(
                1L, AuditService.GENESIS_HASH, FIXED_TIME, uid, "admin",
                "USER_LOGIN", "USER", uid.toString(), "127.0.0.1", "SUCCESS", details1);

        // Equivalent details with reversed key order produces identical hash
        Map<String, Object> details1Reordered = new LinkedHashMap<>();
        details1Reordered.put("a", "ok");
        details1Reordered.put("z", 1);
        assertThat(auditService.computeAppAuditHash(
                1L, AuditService.GENESIS_HASH, FIXED_TIME, uid, "admin",
                "USER_LOGIN", "USER", uid.toString(), "127.0.0.1", "SUCCESS", details1Reordered))
                .isEqualTo(hash1);

        String hash2 = auditService.computeAppAuditHash(
                2L, hash1, FIXED_TIME.plusSeconds(5), uid, "admin",
                "USER_LOGOUT", "USER", uid.toString(), "127.0.0.1", "SUCCESS", null);

        var e1 = new AuditService.AuditLogEntry(1L, 1L, uid, "admin", "USER_LOGIN", "USER",
                uid.toString(), "127.0.0.1", "SUCCESS", "{\"a\":\"ok\",\"z\":1}",
                AuditService.GENESIS_HASH, hash1, FIXED_TIME);
        var e2 = new AuditService.AuditLogEntry(2L, 2L, uid, "admin", "USER_LOGOUT", "USER",
                uid.toString(), "127.0.0.1", "SUCCESS", null,
                hash1, hash2, FIXED_TIME.plusSeconds(5));

        // Valid chain
        assertThat(auditService.verifyEntries(List.of(e1, e2)).valid()).isTrue();

        // Modified record detected
        var e2Tampered = new AuditService.AuditLogEntry(2L, 2L, uid, "admin", "USER_LOGOUT", "USER",
                uid.toString(), "127.0.0.1", "DENIED", null,
                hash1, hash2, FIXED_TIME.plusSeconds(5));
        assertThat(auditService.verifyEntries(List.of(e1, e2Tampered)).valid()).isFalse();

        // Missing record (seq 1 missing) detected
        assertThat(auditService.verifyEntries(List.of(e2)).valid()).isFalse();

        // Reordered records detected
        assertThat(auditService.verifyEntries(List.of(e2, e1)).valid()).isFalse();
    }

    @Test
    void timestampPrecisionAndDbRoundTripReproducibilityHold() {
        Instant nanoTime = Instant.parse("2026-12-18T12:00:00.123456789Z");
        Instant microTime = Instant.parse("2026-12-18T12:00:00.123456Z");
        Instant zeroMicroTime = Instant.parse("2026-12-18T12:00:00Z");

        AuditService auditService = new AuditService(null, FIXED_CLOCK);
        UUID uid = UUID.fromString("22222222-2222-2222-2222-222222222222");

        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("b", 1.0);
        nested.put("a", -0.0);
        nested.put("flag", true);
        nested.put("empty", null);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("nested", nested);
        details.put("label", "café");

        // 1. Nanosecond input normalizes identically to microsecond-aligned input
        String hashNano = auditService.computeAppAuditHash(
                1L, AuditService.GENESIS_HASH, nanoTime, uid, "admin",
                "USER_LOGIN", "USER", uid.toString(), "10.208.1.5", "SUCCESS", details);
        String hashMicro = auditService.computeAppAuditHash(
                1L, AuditService.GENESIS_HASH, microTime, uid, "admin",
                "USER_LOGIN", "USER", uid.toString(), "10.208.1.5", "SUCCESS", details);
        assertThat(hashNano).isEqualTo(hashMicro);

        // 2. Zero-microsecond boundary formats deterministically
        String hashZero = auditService.computeAppAuditHash(
                1L, AuditService.GENESIS_HASH, zeroMicroTime, uid, "admin",
                "USER_LOGIN", "USER", uid.toString(), "10.208.1.5", "SUCCESS", null);
        assertThat(hashZero).hasSize(64);

        // 3. Reconstruct from simulated PostgreSQL persisted TIMESTAMPTZ (micros) + JSONB (reordered keys/spaces)
        String pgJsonbText = "{\"label\": \"café\", \"nested\": {\"empty\": null, \"flag\": true, \"a\": 0, \"b\": 1.0}}";
        var persisted = new AuditService.AuditLogEntry(
                10L, 1L, uid, "admin", "USER_LOGIN", "USER", uid.toString(),
                "10.208.1.5", "SUCCESS", pgJsonbText,
                AuditService.GENESIS_HASH, hashNano, microTime);
        assertThat(auditService.verifyEntries(List.of(persisted)).valid()).isTrue();

        // 4. Modifying persisted timestamp by 1 microsecond fails verification
        var modifiedTime = new AuditService.AuditLogEntry(
                10L, 1L, uid, "admin", "USER_LOGIN", "USER", uid.toString(),
                "10.208.1.5", "SUCCESS", pgJsonbText,
                AuditService.GENESIS_HASH, hashNano, microTime.plusNanos(1000));
        assertThat(auditService.verifyEntries(List.of(modifiedTime)).valid()).isFalse();

        // 5. Modifying nested JSON fails verification
        String tamperedJsonb = "{\"label\": \"café\", \"nested\": {\"empty\": null, \"flag\": false, \"a\": 0, \"b\": 1.0}}";
        var modifiedJson = new AuditService.AuditLogEntry(
                10L, 1L, uid, "admin", "USER_LOGIN", "USER", uid.toString(),
                "10.208.1.5", "SUCCESS", tamperedJsonb,
                AuditService.GENESIS_HASH, hashNano, microTime);
        assertThat(auditService.verifyEntries(List.of(modifiedJson)).valid()).isFalse();

        // 6. Modifying prevHash fails verification
        var modifiedPrev = new AuditService.AuditLogEntry(
                10L, 1L, uid, "admin", "USER_LOGIN", "USER", uid.toString(),
                "10.208.1.5", "SUCCESS", pgJsonbText,
                "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", hashNano, microTime);
        assertThat(auditService.verifyEntries(List.of(modifiedPrev)).valid()).isFalse();
    }

    @Test
    void jwtAndTotpFailClosedInProductionWithoutKeysAndRejectTampering() {
        PcWatchProperties prodProps = new PcWatchProperties();
        prodProps.setEnvironment("prod");

        assertThatThrownBy(() -> new JwtService(prodProps, FIXED_CLOCK))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PCWATCH_JWT_SIGNING_SECRET");

        assertThatThrownBy(() -> new TotpService(prodProps, FIXED_CLOCK))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PCWATCH_TOTP_ENC_KEY");

        // Weak JWT secret (< 32 bytes) rejected
        prodProps.getSecurity().getJwt().setHmacSecretBase64(Base64.getEncoder().encodeToString("short".getBytes()));
        assertThatThrownBy(() -> new JwtService(prodProps, FIXED_CLOCK))
                .isInstanceOf(IllegalStateException.class);

        // TOTP GCM authentication tag fails closed on tampering and uses unique IVs
        PcWatchProperties devProps = new PcWatchProperties();
        devProps.getSecurity().setTotpEncryptionKeyBase64(
                Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes()));
        TotpService totp = new TotpService(devProps, FIXED_CLOCK);
        String enc1 = totp.encryptSecret("JBSWY3DPEHPK3PXP");
        String enc2 = totp.encryptSecret("JBSWY3DPEHPK3PXP");
        assertThat(enc1).isNotEqualTo(enc2);

        byte[] tamperedBytes = Base64.getDecoder().decode(enc1);
        tamperedBytes[tamperedBytes.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(tamperedBytes);
        assertThatThrownBy(() -> totp.decryptSecret(tampered))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void superAdminBootstrapRespectsDevProdAndIdempotencyRules() {
        PasswordEncoder encoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();

        // 1. Dev seeds admin / Admin@123 with Argon2id, mustChangePassword=true, SUPER_ADMIN, and audits
        UserRepository repoDev = mock(UserRepository.class);
        AuditService auditDev = mock(AuditService.class);
        when(repoDev.existsAnySuperAdmin()).thenReturn(false);
        when(repoDev.findByUsernameOrEmail("admin")).thenReturn(Optional.empty());

        PcWatchProperties devProps = new PcWatchProperties();
        devProps.setEnvironment("dev");

        new SuperAdminBootstrap(repoDev, encoder, auditDev, devProps, FIXED_CLOCK)
                .run(new DefaultApplicationArguments());

        ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
        verify(repoDev).insertUser(any(), eq("admin"), eq("admin@pcwatch.internal"),
                hashCaptor.capture(), any(), eq(null), eq(true), eq(FIXED_TIME));
        assertThat(encoder.matches("Admin@123", hashCaptor.getValue())).isTrue();
        verify(repoDev).replaceRoles(any(), eq(Set.of(RoleName.SUPER_ADMIN)));
        verify(auditDev).record(any(), eq("admin"), eq("BOOTSTRAP_ADMIN_CREATED"), eq("USER"), any(), any(), eq("SUCCESS"), any());

        // 2. Idempotent: existing SUPER_ADMIN skips creation
        UserRepository repoExisting = mock(UserRepository.class);
        AuditService auditExisting = mock(AuditService.class);
        when(repoExisting.existsAnySuperAdmin()).thenReturn(true);
        new SuperAdminBootstrap(repoExisting, encoder, auditExisting, devProps, FIXED_CLOCK)
                .run(new DefaultApplicationArguments());
        verify(repoExisting, never()).insertUser(any(), any(), any(), any(), any(), any(), eq(true), any());

        // 3. Prod without PCWATCH_BOOTSTRAP_ADMIN_PASSWORD never seeds Admin@123
        UserRepository repoProdEmpty = mock(UserRepository.class);
        AuditService auditProdEmpty = mock(AuditService.class);
        when(repoProdEmpty.existsAnySuperAdmin()).thenReturn(false);
        when(repoProdEmpty.findByUsernameOrEmail("admin")).thenReturn(Optional.empty());
        PcWatchProperties prodProps = new PcWatchProperties();
        prodProps.setEnvironment("prod");
        new SuperAdminBootstrap(repoProdEmpty, encoder, auditProdEmpty, prodProps, FIXED_CLOCK)
                .run(new DefaultApplicationArguments());
        verify(repoProdEmpty, never()).insertUser(any(), any(), any(), any(), any(), any(), eq(true), any());

        // 4. Prod with explicit PCWATCH_BOOTSTRAP_ADMIN_PASSWORD uses that password
        prodProps.getSecurity().setBootstrapAdminPassword("UltraSecureProd!2026");
        UserRepository repoProdSet = mock(UserRepository.class);
        AuditService auditProdSet = mock(AuditService.class);
        when(repoProdSet.existsAnySuperAdmin()).thenReturn(false);
        when(repoProdSet.findByUsernameOrEmail("admin")).thenReturn(Optional.empty());
        new SuperAdminBootstrap(repoProdSet, encoder, auditProdSet, prodProps, FIXED_CLOCK)
                .run(new DefaultApplicationArguments());
        ArgumentCaptor<String> prodHash = ArgumentCaptor.forClass(String.class);
        verify(repoProdSet).insertUser(any(), eq("admin"), any(), prodHash.capture(), any(), eq(null), eq(true), any());
        assertThat(encoder.matches("UltraSecureProd!2026", prodHash.getValue())).isTrue();
        assertThat(encoder.matches("Admin@123", prodHash.getValue())).isFalse();
    }
}

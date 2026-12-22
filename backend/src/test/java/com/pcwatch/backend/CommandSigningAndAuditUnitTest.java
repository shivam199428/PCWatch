package com.pcwatch.backend;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.command.CommandSigningService;
import com.pcwatch.backend.config.PcWatchProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CommandSigningAndAuditUnitTest {

    @Test
    void ed25519SignsAndVerifiesCommandAndExecutionAuthPayloads() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any())).thenReturn(1);

        Clock clock = Clock.fixed(Instant.parse("2026-12-22T06:00:00Z"), ZoneOffset.UTC);
        PcWatchProperties props = new PcWatchProperties();
        props.setEnvironment("dev");

        CommandSigningService signingService = new CommandSigningService(props, jdbcTemplate, clock);
        signingService.init();

        // Capture the registered public key via a second call or inspect via reflection/verify helper
        // Instead, test signing determinism + JCS verification using a known keypair from init()
        UUID commandId = UUID.randomUUID();
        UUID batchId = UUID.randomUUID();
        UUID pcId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        Instant issuedAt = Instant.now(clock);
        Instant expiresAt = issuedAt.plusSeconds(3600);
        String nonce = UUID.randomUUID().toString();
        String keyId = signingService.getActiveKeyId();

        String sig = signingService.signCommandPayload(
                commandId, batchId, pcId, agentId, "SHUTDOWN", 60, null, issuedAt, expiresAt, nonce, keyId);
        assertThat(sig).isNotBlank();

        ArgumentCaptor<String> pubCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeastOnce()).update(anyString(), any(), pubCaptor.capture(), any(), any());
        String pubB64 = pubCaptor.getValue();

        Map<String, Object> signedMap = new LinkedHashMap<>();
        signedMap.put("agentId", agentId.toString());
        signedMap.put("batchId", batchId.toString());
        signedMap.put("commandId", commandId.toString());
        signedMap.put("expiresAt", CommandSigningService.formatMicros(expiresAt));
        signedMap.put("gracePeriodSec", 60);
        signedMap.put("issuedAt", CommandSigningService.formatMicros(issuedAt));
        signedMap.put("keyId", keyId);
        signedMap.put("nonce", nonce);
        signedMap.put("operation", "SHUTDOWN");
        signedMap.put("pcId", pcId.toString());
        signedMap.put("scheduledFor", null);

        assertThat(signingService.verifyRawSignature(pubB64, signedMap, sig)).isTrue();

        // Altered payload must fail verification
        signedMap.put("operation", "RESTART");
        assertThat(signingService.verifyRawSignature(pubB64, signedMap, sig)).isFalse();

        // Invalid signature must fail verification
        signedMap.put("operation", "SHUTDOWN");
        assertThat(signingService.verifyRawSignature(pubB64, signedMap, "AAAA")).isFalse();

        String authSig = signingService.signExecutionAuth(
                commandId, pcId, agentId, "RESTART", "auth-nonce-1", expiresAt, keyId);
        assertThat(authSig).isNotBlank();
    }

    @Test
    void commandAuditHashUsesRfc8785JcsAndMicrosecondUtc() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-22T06:00:00.123456789Z"), ZoneOffset.UTC);
        AuditService auditService = new AuditService(jdbcTemplate, clock);

        UUID commandId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        Instant ts1 = Instant.parse("2026-12-22T06:00:00.123456999Z");
        Instant ts2 = Instant.parse("2026-12-22T06:00:00.123456000Z");

        String hash1 = auditService.computeCommandAuditHash(
                1L, AuditService.GENESIS_HASH, ts1, commandId, null, "CREATED", "USER", "admin-1", "Test");
        String hash2 = auditService.computeCommandAuditHash(
                1L, AuditService.GENESIS_HASH, ts2, commandId, null, "CREATED", "USER", "admin-1", "Test");

        assertThat(hash1).hasSize(64).matches("^[0-9a-f]{64}$");
        assertThat(hash1).isEqualTo(hash2);

        // Verify different status produces different hash
        String hash3 = auditService.computeCommandAuditHash(
                1L, AuditService.GENESIS_HASH, ts2, commandId, "CREATED", "PENDING", "SYSTEM", "pcwatch", "Test");
        assertThat(hash3).isNotEqualTo(hash1);
    }
}

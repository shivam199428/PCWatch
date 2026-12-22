package com.pcwatch.backend.command;

import com.pcwatch.backend.audit.AuditService;
import com.pcwatch.backend.config.PcWatchProperties;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class CommandSigningService {

    private static final Logger log = LoggerFactory.getLogger(CommandSigningService.class);
    private static final byte[] ED25519_X509_PREFIX = new byte[]{
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };
    private static final DateTimeFormatter UTC_MICRO_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

    private final PcWatchProperties properties;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    private volatile String activeKeyId;
    private volatile PrivateKey activePrivateKey;
    private volatile String activePublicKeyBase64;

    public CommandSigningService(PcWatchProperties properties, JdbcTemplate jdbcTemplate, Clock clock) {
        this.properties = properties;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.objectMapper = JsonMapper.builder().build();
    }

    @PostConstruct
    public synchronized void init() {
        String keystorePath = properties.getCommand().getSigningKeystorePath();
        if (keystorePath != null && !keystorePath.isBlank()) {
            loadFromPkcs12(keystorePath.trim());
        } else if ("prod".equalsIgnoreCase(properties.getEnvironment())) {
            throw new IllegalStateException(
                    "pcwatch.command.signing-keystore-path must be configured in production (private keys cannot be generated ephemerally)");
        } else {
            generateAndRegisterEphemeralKey(properties.getCommand().getSigningKeyId());
            log.warn("Using ephemeral Ed25519 command-signing key '{}' for non-production environment '{}'",
                    activeKeyId, properties.getEnvironment());
        }
    }

    private void loadFromPkcs12(String keystorePath) {
        try {
            char[] pass = properties.getCommand().getSigningKeystorePassword() == null
                    ? new char[0]
                    : properties.getCommand().getSigningKeystorePassword().toCharArray();
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream is = Files.newInputStream(Path.of(keystorePath))) {
                ks.load(is, pass);
            }
            String alias = properties.getCommand().getSigningKeyAlias();
            PrivateKey priv = (PrivateKey) ks.getKey(alias, pass);
            if (priv == null) {
                throw new IllegalStateException("No private key found under alias '" + alias + "' in " + keystorePath);
            }
            PublicKey pub = ks.getCertificate(alias).getPublicKey();
            String pubB64 = encodeRawEd25519PublicKey(pub);
            String keyId = properties.getCommand().getSigningKeyId();
            upsertPublicKeyMetadata(keyId, pubB64, "ACTIVE");
            this.activeKeyId = keyId;
            this.activePrivateKey = priv;
            this.activePublicKeyBase64 = pubB64;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to load Ed25519 PKCS#12 keystore from " + keystorePath, ex);
        }
    }

    private void generateAndRegisterEphemeralKey(String keyId) {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
            KeyPair kp = kpg.generateKeyPair();
            String pubB64 = encodeRawEd25519PublicKey(kp.getPublic());
            upsertPublicKeyMetadata(keyId, pubB64, "ACTIVE");
            this.activeKeyId = keyId;
            this.activePrivateKey = kp.getPrivate();
            this.activePublicKeyBase64 = pubB64;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to generate Ed25519 command-signing keypair", ex);
        }
    }

    @Transactional
    public synchronized CommandDtos.SigningKeyDto rotateKey() {
        String previousKeyId = this.activeKeyId;
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        if (previousKeyId != null) {
            jdbcTemplate.update(
                    "UPDATE pc_signing_key_metadata SET status = 'VERIFY_ONLY', rotated_at = ? WHERE key_id = ? AND status = 'ACTIVE'",
                    Timestamp.from(now), previousKeyId);
        }
        String newKeyId = "cmd-" + UUID.randomUUID().toString().substring(0, 12);
        generateAndRegisterEphemeralKey(newKeyId);
        return new CommandDtos.SigningKeyDto(newKeyId, "COMMAND_SIGNING", this.activePublicKeyBase64, "ACTIVE", now, null);
    }

    @Transactional
    public synchronized void revokeKey(String keyId) {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        jdbcTemplate.update(
                "UPDATE pc_signing_key_metadata SET status = 'REVOKED', rotated_at = COALESCE(rotated_at, ?) WHERE key_id = ?",
                Timestamp.from(now), keyId);
        if (keyId.equals(this.activeKeyId)) {
            String replacementId = "cmd-" + UUID.randomUUID().toString().substring(0, 12);
            generateAndRegisterEphemeralKey(replacementId);
        }
    }

    private void upsertPublicKeyMetadata(String keyId, String publicKeyBase64, String status) {
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
        jdbcTemplate.update(
                """
                INSERT INTO pc_signing_key_metadata (key_id, key_purpose, public_key_ed25519, status, created_at)
                VALUES (?, 'COMMAND_SIGNING', ?, ?, ?)
                ON CONFLICT (key_id) DO UPDATE
                    SET public_key_ed25519 = EXCLUDED.public_key_ed25519,
                        status = EXCLUDED.status
                """,
                keyId, publicKeyBase64, status, Timestamp.from(now));
    }

    public String getActiveKeyId() {
        return activeKeyId;
    }

    public String signCommandPayload(UUID commandId,
                                     UUID batchId,
                                     UUID pcId,
                                     UUID agentId,
                                     String operation,
                                     int gracePeriodSec,
                                     Instant scheduledFor,
                                     Instant issuedAt,
                                     Instant expiresAt,
                                     String nonce,
                                     String keyId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentId.toString());
        payload.put("batchId", batchId.toString());
        payload.put("commandId", commandId.toString());
        payload.put("expiresAt", formatMicros(expiresAt));
        payload.put("gracePeriodSec", gracePeriodSec);
        payload.put("issuedAt", formatMicros(issuedAt));
        payload.put("keyId", keyId);
        payload.put("nonce", nonce);
        payload.put("operation", operation);
        payload.put("pcId", pcId.toString());
        payload.put("scheduledFor", scheduledFor == null ? null : formatMicros(scheduledFor));
        return signCanonicalMap(payload);
    }

    public String signExecutionAuth(UUID commandId,
                                    UUID pcId,
                                    UUID agentId,
                                    String operation,
                                    String executionAuthNonce,
                                    Instant executionAuthExpiresAt,
                                    String keyId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentId.toString());
        payload.put("commandId", commandId.toString());
        payload.put("executionAuthExpiresAt", formatMicros(executionAuthExpiresAt));
        payload.put("executionAuthNonce", executionAuthNonce);
        payload.put("keyId", keyId);
        payload.put("operation", operation);
        payload.put("pcId", pcId.toString());
        return signCanonicalMap(payload);
    }

    public boolean verifyRawSignature(String publicKeyBase64, Map<String, Object> payload, String signatureBase64) {
        try {
            byte[] rawPub = Base64.getDecoder().decode(publicKeyBase64);
            byte[] x509 = new byte[ED25519_X509_PREFIX.length + rawPub.length];
            System.arraycopy(ED25519_X509_PREFIX, 0, x509, 0, ED25519_X509_PREFIX.length);
            System.arraycopy(rawPub, 0, x509, ED25519_X509_PREFIX.length, rawPub.length);
            PublicKey pub = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(x509));

            String rawJson = objectMapper.writeValueAsString(payload);
            byte[] canonical = AuditService.canonicalizeJsonBytes(rawJson);

            Signature sig = Signature.getInstance("Ed25519");
            sig.initVerify(pub);
            sig.update(canonical);
            return sig.verify(Base64.getDecoder().decode(signatureBase64));
        } catch (Exception ex) {
            return false;
        }
    }

    private String signCanonicalMap(Map<String, Object> payload) {
        PrivateKey priv = this.activePrivateKey;
        if (priv == null) {
            throw new IllegalStateException("Ed25519 command-signing private key is not initialized");
        }
        try {
            String rawJson = objectMapper.writeValueAsString(payload);
            byte[] canonical = AuditService.canonicalizeJsonBytes(rawJson);
            Signature sig = Signature.getInstance("Ed25519");
            sig.initSign(priv);
            sig.update(canonical);
            return Base64.getEncoder().encodeToString(sig.sign());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign canonical command payload", ex);
        }
    }

    private static String encodeRawEd25519PublicKey(PublicKey publicKey) {
        byte[] encoded = publicKey.getEncoded();
        if (encoded.length < 32) {
            throw new IllegalStateException("Unexpected Ed25519 public key encoding length: " + encoded.length);
        }
        byte[] raw = Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length);
        return Base64.getEncoder().encodeToString(raw);
    }

    public static String formatMicros(Instant instant) {
        return UTC_MICRO_FORMATTER.format(instant.truncatedTo(ChronoUnit.MICROS));
    }

    public static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}

package com.pcwatch.backend.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.pcwatch.backend.config.PcWatchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);
    public static final String TOKEN_TYPE_ACCESS = "access";
    public static final String TOKEN_TYPE_ELEVATION = "elevation";

    private final PcWatchProperties properties;
    private final Clock clock;
    private final byte[] hmacSecret;

    public JwtService(PcWatchProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
        String configured = properties.getSecurity().getJwt().getHmacSecretBase64();
        if (configured != null && !configured.isBlank()) {
            byte[] decoded = Base64.getDecoder().decode(configured.trim());
            if (decoded.length < 32) {
                throw new IllegalStateException("pcwatch.security.jwt.hmac-secret-base64 must decode to at least 32 bytes");
            }
            this.hmacSecret = decoded;
        } else if ("prod".equalsIgnoreCase(properties.getEnvironment())) {
            throw new IllegalStateException("PCWATCH_JWT_SIGNING_SECRET must be configured in production");
        } else {
            byte[] ephemeral = new byte[32];
            new SecureRandom().nextBytes(ephemeral);
            this.hmacSecret = ephemeral;
            log.warn("Using ephemeral JWT HMAC signing key for non-production environment '{}'", properties.getEnvironment());
        }
    }

    public String issueAccessToken(PcWatchPrincipal principal) {
        Instant now = Instant.now(clock);
        Instant exp = now.plusSeconds(properties.getSecurity().getJwt().getAccessTokenTtlSec());

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(principal.userId().toString())
                .issuer(properties.getSecurity().getJwt().getIssuer())
                .audience(properties.getSecurity().getJwt().getAudience())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(exp))
                .jwtID(UUID.randomUUID().toString())
                .claim("typ", TOKEN_TYPE_ACCESS)
                .claim("username", principal.username())
                .claim("departmentId", principal.departmentId() != null ? principal.departmentId().toString() : null)
                .claim("mustChangePassword", principal.mustChangePassword())
                .claim("roles", principal.roles().stream().map(Enum::name).toList())
                .build();

        return sign(claims);
    }

    public String issueElevationToken(UUID userId, String username) {
        Instant now = Instant.now(clock);
        Instant exp = now.plusSeconds(properties.getSecurity().getJwt().getElevationTokenTtlSec());

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(userId.toString())
                .issuer(properties.getSecurity().getJwt().getIssuer())
                .audience(properties.getSecurity().getJwt().getAudience())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(exp))
                .jwtID(UUID.randomUUID().toString())
                .claim("typ", TOKEN_TYPE_ELEVATION)
                .claim("username", username)
                .build();

        return sign(claims);
    }

    public PcWatchPrincipal parseAndValidateAccessToken(String token) {
        JWTClaimsSet claims = parseAndVerify(token, TOKEN_TYPE_ACCESS);
        try {
            UUID userId = UUID.fromString(claims.getSubject());
            String username = claims.getStringClaim("username");
            String deptStr = claims.getStringClaim("departmentId");
            UUID departmentId = deptStr != null ? UUID.fromString(deptStr) : null;
            boolean mustChange = Boolean.TRUE.equals(claims.getBooleanClaim("mustChangePassword"));
            List<String> roleNames = claims.getStringListClaim("roles");
            EnumSet<RoleName> roles = EnumSet.noneOf(RoleName.class);
            if (roleNames != null) {
                for (String r : roleNames) {
                    roles.add(RoleName.valueOf(r));
                }
            }
            Set<Permission> permissions = RolePermissionMatrix.permissionsFor(roles);
            return new PcWatchPrincipal(userId, username, departmentId, Set.copyOf(roles), permissions, mustChange);
        } catch (ParseException | IllegalArgumentException ex) {
            throw new InvalidJwtException("Malformed JWT claims", ex);
        }
    }

    public UUID parseAndValidateElevationToken(String token) {
        JWTClaimsSet claims = parseAndVerify(token, TOKEN_TYPE_ELEVATION);
        return UUID.fromString(claims.getSubject());
    }

    private JWTClaimsSet parseAndVerify(String token, String expectedType) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            JWSVerifier verifier = new MACVerifier(hmacSecret);
            if (!jwt.verify(verifier)) {
                throw new InvalidJwtException("Invalid JWT signature");
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Instant now = Instant.now(clock);
            Date exp = claims.getExpirationTime();
            if (exp == null || !exp.toInstant().isAfter(now)) {
                throw new InvalidJwtException("JWT token expired");
            }
            if (!properties.getSecurity().getJwt().getIssuer().equals(claims.getIssuer())) {
                throw new InvalidJwtException("Invalid JWT issuer");
            }
            if (claims.getAudience() == null || !claims.getAudience().contains(properties.getSecurity().getJwt().getAudience())) {
                throw new InvalidJwtException("Invalid JWT audience");
            }
            String typ = claims.getStringClaim("typ");
            if (!expectedType.equals(typ)) {
                throw new InvalidJwtException("Invalid JWT token type");
            }
            return claims;
        } catch (ParseException | JOSEException ex) {
            throw new InvalidJwtException("Invalid JWT token", ex);
        }
    }

    private String sign(JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            JWSSigner signer = new MACSigner(hmacSecret);
            jwt.sign(signer);
            return jwt.serialize();
        } catch (JOSEException ex) {
            throw new IllegalStateException("Failed to sign JWT", ex);
        }
    }

    public static class InvalidJwtException extends RuntimeException {
        public InvalidJwtException(String message) {
            super(message);
        }

        public InvalidJwtException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

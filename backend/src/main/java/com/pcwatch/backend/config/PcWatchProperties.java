package com.pcwatch.backend.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "pcwatch")
public class PcWatchProperties {

    @NotBlank
    private String environment = "dev";

    @Valid
    private Security security = new Security();

    @Valid
    private Monitoring monitoring = new Monitoring();

    @Valid
    private Retention retention = new Retention();

    @Valid
    private Command command = new Command();

    public String getEnvironment() {
        return environment;
    }

    public void setEnvironment(String environment) {
        this.environment = environment;
    }

    public Security getSecurity() {
        return security;
    }

    public void setSecurity(Security security) {
        this.security = security;
    }

    public Monitoring getMonitoring() {
        return monitoring;
    }

    public void setMonitoring(Monitoring monitoring) {
        this.monitoring = monitoring;
    }

    public Retention getRetention() {
        return retention;
    }

    public void setRetention(Retention retention) {
        this.retention = retention;
    }

    public static class Security {
        @Valid
        private Jwt jwt = new Jwt();

        private String totpEncryptionKeyBase64 = "";
        private boolean cookieSecure = true;

        @Min(3)
        @Max(20)
        private int maxFailedLoginAttempts = 5;

        @Min(1)
        @Max(1440)
        private int lockoutMinutes = 15;

        private String bootstrapAdminPassword = "";

        public Jwt getJwt() {
            return jwt;
        }

        public void setJwt(Jwt jwt) {
            this.jwt = jwt;
        }

        public String getTotpEncryptionKeyBase64() {
            return totpEncryptionKeyBase64;
        }

        public void setTotpEncryptionKeyBase64(String totpEncryptionKeyBase64) {
            this.totpEncryptionKeyBase64 = totpEncryptionKeyBase64;
        }

        public boolean isCookieSecure() {
            return cookieSecure;
        }

        public void setCookieSecure(boolean cookieSecure) {
            this.cookieSecure = cookieSecure;
        }

        public int getMaxFailedLoginAttempts() {
            return maxFailedLoginAttempts;
        }

        public void setMaxFailedLoginAttempts(int maxFailedLoginAttempts) {
            this.maxFailedLoginAttempts = maxFailedLoginAttempts;
        }

        public int getLockoutMinutes() {
            return lockoutMinutes;
        }

        public void setLockoutMinutes(int lockoutMinutes) {
            this.lockoutMinutes = lockoutMinutes;
        }

        public String getBootstrapAdminPassword() {
            return bootstrapAdminPassword;
        }

        public void setBootstrapAdminPassword(String bootstrapAdminPassword) {
            this.bootstrapAdminPassword = bootstrapAdminPassword;
        }

        public static class Jwt {
            @NotBlank
            private String issuer = "https://pcwatch.internal";

            @NotBlank
            private String audience = "pcwatch-ui";

            @Min(60)
            @Max(3600)
            private long accessTokenTtlSec = 900;

            @Min(1)
            @Max(30)
            private long refreshTokenTtlDays = 7;

            @Min(60)
            @Max(900)
            private long elevationTokenTtlSec = 300;

            private String hmacSecretBase64 = "";

            public String getIssuer() {
                return issuer;
            }

            public void setIssuer(String issuer) {
                this.issuer = issuer;
            }

            public String getAudience() {
                return audience;
            }

            public void setAudience(String audience) {
                this.audience = audience;
            }

            public long getAccessTokenTtlSec() {
                return accessTokenTtlSec;
            }

            public void setAccessTokenTtlSec(long accessTokenTtlSec) {
                this.accessTokenTtlSec = accessTokenTtlSec;
            }

            public long getRefreshTokenTtlDays() {
                return refreshTokenTtlDays;
            }

            public void setRefreshTokenTtlDays(long refreshTokenTtlDays) {
                this.refreshTokenTtlDays = refreshTokenTtlDays;
            }

            public long getElevationTokenTtlSec() {
                return elevationTokenTtlSec;
            }

            public void setElevationTokenTtlSec(long elevationTokenTtlSec) {
                this.elevationTokenTtlSec = elevationTokenTtlSec;
            }

            public String getHmacSecretBase64() {
                return hmacSecretBase64;
            }

            public void setHmacSecretBase64(String hmacSecretBase64) {
                this.hmacSecretBase64 = hmacSecretBase64;
            }
        }
    }

    public static class Monitoring {
        @Min(10)
        @Max(3600)
        private int heartbeatIntervalSec = 60;

        private boolean pingEnabled = true;

        @Min(30)
        @Max(3600)
        private int pingIntervalSec = 120;

        @Min(200)
        @Max(10000)
        private int pingTimeoutMs = 1500;

        @Min(0)
        @Max(3)
        private int pingRetries = 1;

        @Min(1)
        @Max(500)
        private int pingMaxConcurrency = 100;

        public int getHeartbeatIntervalSec() {
            return heartbeatIntervalSec;
        }

        public void setHeartbeatIntervalSec(int heartbeatIntervalSec) {
            this.heartbeatIntervalSec = heartbeatIntervalSec;
        }

        public boolean isPingEnabled() {
            return pingEnabled;
        }

        public void setPingEnabled(boolean pingEnabled) {
            this.pingEnabled = pingEnabled;
        }

        public int getPingIntervalSec() {
            return pingIntervalSec;
        }

        public void setPingIntervalSec(int pingIntervalSec) {
            this.pingIntervalSec = pingIntervalSec;
        }

        public int getPingTimeoutMs() {
            return pingTimeoutMs;
        }

        public void setPingTimeoutMs(int pingTimeoutMs) {
            this.pingTimeoutMs = pingTimeoutMs;
        }

        public int getPingRetries() {
            return pingRetries;
        }

        public void setPingRetries(int pingRetries) {
            this.pingRetries = pingRetries;
        }

        public int getPingMaxConcurrency() {
            return pingMaxConcurrency;
        }

        public void setPingMaxConcurrency(int pingMaxConcurrency) {
            this.pingMaxConcurrency = pingMaxConcurrency;
        }
    }

    public static class Retention {
        @Min(7)
        private int rawTelemetryDays = 30;

        @Min(24)
        private int heartbeatDedupHours = 48;

        public int getRawTelemetryDays() {
            return rawTelemetryDays;
        }

        public void setRawTelemetryDays(int rawTelemetryDays) {
            this.rawTelemetryDays = rawTelemetryDays;
        }

        public int getHeartbeatDedupHours() {
            return heartbeatDedupHours;
        }

        public void setHeartbeatDedupHours(int heartbeatDedupHours) {
            this.heartbeatDedupHours = heartbeatDedupHours;
        }
    }

    public Command getCommand() {
        return command;
    }

    public void setCommand(Command command) {
        this.command = command;
    }

    public static class Command {
        private String signingKeystorePath = "";
        private String signingKeystorePassword = "";
        private String signingKeyAlias = "pcwatch-cmd-signing";
        private String signingKeyId = "cmd-key-01";

        public String getSigningKeystorePath() {
            return signingKeystorePath;
        }

        public void setSigningKeystorePath(String signingKeystorePath) {
            this.signingKeystorePath = signingKeystorePath;
        }

        public String getSigningKeystorePassword() {
            return signingKeystorePassword;
        }

        public void setSigningKeystorePassword(String signingKeystorePassword) {
            this.signingKeystorePassword = signingKeystorePassword;
        }

        public String getSigningKeyAlias() {
            return signingKeyAlias;
        }

        public void setSigningKeyAlias(String signingKeyAlias) {
            this.signingKeyAlias = signingKeyAlias;
        }

        public String getSigningKeyId() {
            return signingKeyId;
        }

        public void setSigningKeyId(String signingKeyId) {
            this.signingKeyId = signingKeyId;
        }
    }
}

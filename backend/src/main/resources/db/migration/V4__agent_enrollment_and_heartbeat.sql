-- PCWatch Phase 7 Agent Enrollment, Credential Lifecycle, Heartbeat & Partitioning Schema

-- 1. System configuration defaults for Phase 7
INSERT INTO system_config (config_key, config_value, description) VALUES
    ('agent.min_supported_version', '0.5.0', 'Minimum supported agent version (rollback protection)'),
    ('agent.max_clock_skew_sec', '300', 'Threshold in seconds for flagging suspicious agent clock skew')
ON CONFLICT (config_key) DO NOTHING;

-- 2. Supported agent versions & release metadata
CREATE TABLE pc_agent_version (
    version_id            UUID        PRIMARY KEY,
    os_family             VARCHAR(20) NOT NULL CHECK (os_family IN ('WINDOWS', 'LINUX')),
    version               VARCHAR(32) NOT NULL,
    sha256_checksum       CHAR(64)    NOT NULL CHECK (sha256_checksum ~ '^[0-9a-f]{64}$'),
    manifest_signature    TEXT        NOT NULL,
    release_key_id        VARCHAR(32) NOT NULL,
    min_supported_version VARCHAR(32) NOT NULL,
    is_supported          BOOLEAN     NOT NULL DEFAULT TRUE,
    released_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (os_family, version)
);

-- 3. Public signing key metadata (public keys only; private keys never stored in DB)
CREATE TABLE pc_signing_key_metadata (
    key_id            VARCHAR(32) PRIMARY KEY,
    key_purpose       VARCHAR(24) NOT NULL CHECK (key_purpose IN ('COMMAND_SIGNING', 'RELEASE_SIGNING')),
    public_key_ed25519 TEXT       NOT NULL,
    status            VARCHAR(20) NOT NULL CHECK (status IN ('ACTIVE', 'VERIFY_ONLY', 'REVOKED')),
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    rotated_at        TIMESTAMPTZ NULL
);

-- 4. Enrollment tokens (stored as SHA-256 hash only)
CREATE TABLE pc_agent_enrollment (
    enrollment_id UUID         PRIMARY KEY,
    token_hash    CHAR(64)     NOT NULL UNIQUE CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    target_pc_id  UUID         NULL REFERENCES pc_master(pc_id),
    label         VARCHAR(120) NULL,
    max_uses      INT          NOT NULL DEFAULT 1 CHECK (max_uses >= 1),
    used_count    INT          NOT NULL DEFAULT 0 CHECK (used_count >= 0),
    expires_at    TIMESTAMPTZ  NOT NULL,
    created_by    UUID         NULL REFERENCES app_user(user_id),
    is_revoked    BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_enrollment_expires ON pc_agent_enrollment (expires_at);
CREATE INDEX idx_enrollment_target_pc ON pc_agent_enrollment (target_pc_id);

-- 5. Enrolled agents & credential lifecycle
CREATE TABLE pc_agent (
    agent_id               UUID         PRIMARY KEY,
    pc_id                  UUID         NULL REFERENCES pc_master(pc_id),
    enrollment_id          UUID         NULL REFERENCES pc_agent_enrollment(enrollment_id),
    installation_id        UUID         NOT NULL UNIQUE,
    api_token_hash         CHAR(64)     NOT NULL UNIQUE CHECK (api_token_hash ~ '^[0-9a-f]{64}$'),
    os_family              VARCHAR(20)  NOT NULL DEFAULT 'UNKNOWN' CHECK (os_family IN ('WINDOWS', 'LINUX', 'UNKNOWN')),
    hostname               VARCHAR(255) NULL,
    ip_address             INET         NULL,
    mac_address            MACADDR      NULL,
    serial_number          VARCHAR(128) NULL,
    os_name                VARCHAR(120) NULL,
    os_version             VARCHAR(64)  NULL,
    agent_version          VARCHAR(32)  NOT NULL,
    service_account        VARCHAR(120) NULL,
    heartbeat_interval_sec INT          NOT NULL DEFAULT 60 CHECK (heartbeat_interval_sec BETWEEN 10 AND 3600),
    fast_poll_interval_sec INT          NOT NULL DEFAULT 15 CHECK (fast_poll_interval_sec BETWEEN 5 AND 600),
    metrics_enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
    enrollment_status      VARCHAR(24)  NOT NULL
        CHECK (enrollment_status IN ('ACTIVE', 'PENDING_LINK', 'PENDING_ROTATION', 'REVOKED', 'REPLACED')),
    token_expires_at       TIMESTAMPTZ  NULL,
    last_heartbeat_at      TIMESTAMPTZ  NULL,
    last_agent_timestamp   TIMESTAMPTZ  NULL,
    clock_skew_sec         BIGINT       NULL,
    agent_health_status    VARCHAR(24)  NOT NULL DEFAULT 'HEALTHY'
        CHECK (agent_health_status IN ('HEALTHY', 'STALE', 'ERROR', 'REVOKED')),
    consecutive_errors     INT          NOT NULL DEFAULT 0 CHECK (consecutive_errors >= 0),
    last_error             TEXT         NULL,
    enrolled_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    revoked_at             TIMESTAMPTZ  NULL,
    updated_at             TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Enforce at most one active or pending-rotation agent per PC
CREATE UNIQUE INDEX uq_pc_agent_active_pc
    ON pc_agent (pc_id)
    WHERE pc_id IS NOT NULL AND enrollment_status IN ('ACTIVE', 'PENDING_ROTATION');

CREATE INDEX idx_pc_agent_status ON pc_agent (enrollment_status);
CREATE INDEX idx_pc_agent_last_hb ON pc_agent (last_heartbeat_at DESC);

-- 6. Current PC status snapshot (updated on heartbeat when linked; Phase 8/9 add ping & overall status engine)
CREATE TABLE pc_status_current (
    pc_id               UUID        PRIMARY KEY REFERENCES pc_master(pc_id) ON DELETE CASCADE,
    overall_status      VARCHAR(24) NOT NULL DEFAULT 'UNKNOWN'
        CHECK (overall_status IN ('ONLINE', 'OFFLINE', 'UNREACHABLE', 'STALE', 'AGENT_ERROR', 'SLEEPING', 'UNKNOWN')),
    agent_status        VARCHAR(24) NOT NULL DEFAULT 'NOT_ENROLLED'
        CHECK (agent_status IN ('HEALTHY', 'STALE', 'ERROR', 'NOT_ENROLLED', 'REVOKED')),
    network_status      VARCHAR(24) NOT NULL DEFAULT 'UNKNOWN'
        CHECK (network_status IN ('REACHABLE', 'TIMEOUT', 'HOST_UNREACHABLE', 'PROBE_ERROR', 'ICMP_BLOCKED', 'UNKNOWN')),
    power_state         VARCHAR(24) NOT NULL DEFAULT 'UNKNOWN'
        CHECK (power_state IN ('ACTIVE', 'SLEEPING', 'HIBERNATING', 'SHUTDOWN_CONFIRMED', 'UNKNOWN')),
    last_heartbeat_at   TIMESTAMPTZ NULL,
    last_ping_attempt_at TIMESTAMPTZ NULL,
    last_ping_success_at TIMESTAMPTZ NULL,
    last_ping_rtt_ms    INT         NULL,
    last_boot_time      TIMESTAMPTZ NULL,
    last_uptime_sec     BIGINT      NULL,
    cpu_percent         NUMERIC(5,2) NULL,
    ram_percent         NUMERIC(5,2) NULL,
    disk_percent        NUMERIC(5,2) NULL,
    active_user_session VARCHAR(120) NULL,
    is_after_hours      BOOLEAN     NOT NULL DEFAULT FALSE,
    sleep_started_at    TIMESTAMPTZ NULL,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 7. Heartbeat idempotency deduplication table (unpartitioned, 48h rolling retention)
CREATE TABLE pc_heartbeat_dedup (
    agent_id                  UUID        NOT NULL REFERENCES pc_agent(agent_id),
    heartbeat_idempotency_key UUID        NOT NULL,
    request_hash              CHAR(64)    NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    received_at               TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (agent_id, heartbeat_idempotency_key)
);

CREATE INDEX idx_heartbeat_dedup_received ON pc_heartbeat_dedup (received_at);

-- 8. Heartbeat telemetry table (Daily UTC RANGE partitioned on received_at)
CREATE TABLE pc_heartbeat (
    heartbeat_id              BIGINT       GENERATED ALWAYS AS IDENTITY,
    pc_id                     UUID         NULL REFERENCES pc_master(pc_id),
    agent_id                  UUID         NOT NULL REFERENCES pc_agent(agent_id),
    heartbeat_idempotency_key UUID         NOT NULL,
    received_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),
    agent_timestamp           TIMESTAMPTZ  NOT NULL,
    boot_time                 TIMESTAMPTZ  NULL,
    uptime_sec                BIGINT       NOT NULL CHECK (uptime_sec >= 0),
    cpu_percent               NUMERIC(5,2) NULL,
    ram_percent               NUMERIC(5,2) NULL,
    disk_percent              NUMERIC(5,2) NULL,
    ip_address                INET         NULL,
    active_sessions_count     INT          NOT NULL DEFAULT 0 CHECK (active_sessions_count >= 0),
    agent_version             VARCHAR(32)  NOT NULL,
    PRIMARY KEY (heartbeat_id, received_at)
) PARTITION BY RANGE (received_at);

CREATE INDEX idx_pc_heartbeat_pc_received ON pc_heartbeat (pc_id, received_at DESC);
CREATE INDEX idx_pc_heartbeat_agent_received ON pc_heartbeat (agent_id, received_at DESC);

-- 9. Power events reported by agents
CREATE TABLE pc_power_events (
    power_event_id BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    pc_id          UUID        NULL REFERENCES pc_master(pc_id),
    agent_id       UUID        NOT NULL REFERENCES pc_agent(agent_id),
    event_type     VARCHAR(40) NOT NULL,
    confidence     VARCHAR(20) NOT NULL,
    os_event_id    BIGINT      NULL,
    occurred_at    TIMESTAMPTZ NOT NULL,
    received_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_power_event_pc
    ON pc_power_events (pc_id, event_type, occurred_at)
    WHERE pc_id IS NOT NULL;

CREATE UNIQUE INDEX uq_power_event_agent_pending
    ON pc_power_events (agent_id, event_type, occurred_at)
    WHERE pc_id IS NULL;

-- 10. Partition management helper (SECURITY DEFINER so pcwatch_app never needs CREATE on schema)
CREATE OR REPLACE FUNCTION ensure_heartbeat_partitions(days_back INT DEFAULT 1, days_ahead INT DEFAULT 14)
RETURNS INT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    base_day DATE := (now() AT TIME ZONE 'UTC')::DATE;
    d        DATE;
    part_name TEXT;
    start_ts TIMESTAMPTZ;
    end_ts   TIMESTAMPTZ;
    created  INT := 0;
BEGIN
    FOR i IN (-GREATEST(days_back, 0))..GREATEST(days_ahead, 0) LOOP
        d := base_day + i;
        part_name := 'pc_heartbeat_' || to_char(d, 'YYYYMMDD');
        IF to_regclass('public.' || part_name) IS NULL THEN
            start_ts := (d::TIMESTAMP AT TIME ZONE 'UTC');
            end_ts := ((d + 1)::TIMESTAMP AT TIME ZONE 'UTC');
            EXECUTE format(
                'CREATE TABLE IF NOT EXISTS %I PARTITION OF pc_heartbeat FOR VALUES FROM (%L) TO (%L)',
                part_name, start_ts, end_ts
            );
            IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
                EXECUTE format('GRANT SELECT, INSERT, UPDATE ON %I TO pcwatch_app', part_name);
            END IF;
            created := created + 1;
        END IF;
    END LOOP;
    RETURN created;
END;
$$;

-- Pre-create partitions: yesterday, today, and 14 days ahead
SELECT ensure_heartbeat_partitions(1, 14);

-- 11. Least-privilege grants for pcwatch_app
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
        GRANT SELECT, INSERT, UPDATE ON pc_agent_version, pc_signing_key_metadata, pc_agent_enrollment, pc_agent, pc_status_current, pc_heartbeat, pc_power_events TO pcwatch_app;
        GRANT SELECT, INSERT, DELETE ON pc_heartbeat_dedup TO pcwatch_app;
        GRANT USAGE, SELECT ON SEQUENCE pc_heartbeat_heartbeat_id_seq TO pcwatch_app;
        GRANT USAGE, SELECT ON SEQUENCE pc_power_events_power_event_id_seq TO pcwatch_app;
        GRANT EXECUTE ON FUNCTION ensure_heartbeat_partitions(INT, INT) TO pcwatch_app;
    END IF;
END
$$;

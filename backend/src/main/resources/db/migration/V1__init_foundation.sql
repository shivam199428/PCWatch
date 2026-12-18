-- PCWatch Phase 2 Initial Foundation Migration
-- Establishes database roles, system configuration, and audit chain-head foundation.

-- 1. Create restricted application role if running with role-creation privileges
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
        CREATE ROLE pcwatch_app NOLOGIN;
    END IF;
EXCEPTION
    WHEN insufficient_privilege THEN
        RAISE NOTICE 'Insufficient privilege to create role pcwatch_app; ensure DBA pre-provisions pcwatch_app.';
END
$$;

-- 2. System configuration foundation
CREATE TABLE system_config (
    config_key   VARCHAR(64) PRIMARY KEY,
    config_value TEXT        NOT NULL,
    description  TEXT        NULL,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO system_config (config_key, config_value, description) VALUES
    ('monitoring.heartbeat_interval_sec', '60', 'Default agent heartbeat interval in seconds'),
    ('monitoring.ping_interval_sec', '120', 'Default ICMP ping probe interval in seconds'),
    ('monitoring.ping_timeout_ms', '1500', 'ICMP ping probe timeout in milliseconds'),
    ('monitoring.ping_retries', '1', 'ICMP ping retry count per probe'),
    ('monitoring.ping_max_concurrency', '100', 'Maximum simultaneous ICMP ping probes'),
    ('retention.raw_telemetry_days', '30', 'Minimum complete UTC calendar days for raw telemetry partitions'),
    ('retention.heartbeat_dedup_hours', '48', 'Deduplication retention horizon in hours');

-- 3. Audit chain-head foundation (serialized row-locked hash chain anchors)
CREATE TABLE audit_chain_head (
    chain_name VARCHAR(32) PRIMARY KEY,
    last_seq   BIGINT      NOT NULL DEFAULT 0 CHECK (last_seq >= 0),
    last_hash  CHAR(64)    NOT NULL CHECK (last_hash ~ '^[0-9a-f]{64}$'),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO audit_chain_head (chain_name, last_seq, last_hash) VALUES
    ('APP_AUDIT', 0, '0000000000000000000000000000000000000000000000000000000000000000'),
    ('COMMAND_AUDIT', 0, '0000000000000000000000000000000000000000000000000000000000000000');

-- 4. Least-privilege grants for pcwatch_app
-- Application role can read system_config and only SELECT + column-level UPDATE on audit_chain_head.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
        GRANT USAGE ON SCHEMA public TO pcwatch_app;
        GRANT SELECT ON system_config TO pcwatch_app;
        GRANT SELECT ON audit_chain_head TO pcwatch_app;
        GRANT UPDATE (last_seq, last_hash, updated_at) ON audit_chain_head TO pcwatch_app;
    END IF;
END
$$;

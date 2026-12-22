-- Phase 12: Remote Shutdown & Restart command batches, commands, hash-chained command audit, and maintenance windows

-- 1. Remote power command batches (user-scoped idempotency + payload hash verification)
CREATE TABLE pc_command_batch (
    batch_id         UUID         PRIMARY KEY,
    requested_by     UUID         NOT NULL REFERENCES app_user(user_id),
    idempotency_key  VARCHAR(64)  NOT NULL,
    request_hash     CHAR(64)     NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    operation        VARCHAR(16)  NOT NULL CHECK (operation IN ('SHUTDOWN', 'RESTART')),
    total_targets    INT          NOT NULL CHECK (total_targets >= 0),
    excluded_targets JSONB        NOT NULL DEFAULT '[]'::jsonb,
    reason           VARCHAR(255) NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (requested_by, idempotency_key)
);

CREATE INDEX idx_pc_command_batch_user_created ON pc_command_batch (requested_by, created_at DESC);

-- 2. Remote power commands (Ed25519 signed payload + single-use execution gate / scheduled authorization)
CREATE TABLE pc_command (
    command_id                 UUID        PRIMARY KEY,
    batch_id                   UUID        NOT NULL REFERENCES pc_command_batch(batch_id) ON DELETE CASCADE,
    pc_id                      UUID        NOT NULL REFERENCES pc_master(pc_id) ON DELETE CASCADE,
    agent_id                   UUID        NOT NULL REFERENCES pc_agent(agent_id) ON DELETE CASCADE,
    operation                  VARCHAR(16) NOT NULL CHECK (operation IN ('SHUTDOWN', 'RESTART')),
    status                     VARCHAR(24) NOT NULL CHECK (status IN (
        'CREATED', 'PENDING', 'DELIVERED', 'ACKNOWLEDGED', 'AUTHORIZED',
        'EXECUTING', 'SUCCESS', 'FAILED', 'EXPIRED', 'CANCELLED', 'OUTCOME_UNKNOWN'
    )),
    grace_period_sec           INT         NOT NULL DEFAULT 60 CHECK (grace_period_sec >= 0 AND grace_period_sec <= 3600),
    scheduled_for              TIMESTAMPTZ NULL,
    issued_at                  TIMESTAMPTZ NOT NULL,
    expires_at                 TIMESTAMPTZ NOT NULL,
    nonce                      VARCHAR(64) NOT NULL UNIQUE,
    key_id                     VARCHAR(32) NOT NULL REFERENCES pc_signing_key_metadata(key_id),
    payload_signature          TEXT        NOT NULL,
    execution_gate_key         UUID        NULL UNIQUE,
    execution_auth_nonce       VARCHAR(64) NULL UNIQUE,
    execution_auth_expires_at  TIMESTAMPTZ NULL,
    execution_auth_signature   TEXT        NULL,
    execution_authorized_at    TIMESTAMPTZ NULL,
    execution_auth_consumed_at TIMESTAMPTZ NULL,
    result_message             TEXT        NULL,
    created_at                 TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                 TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_pc_command_agent_active ON pc_command (agent_id, status, scheduled_for, created_at);
CREATE INDEX idx_pc_command_batch_id ON pc_command (batch_id);
CREATE INDEX idx_pc_command_pc_created ON pc_command (pc_id, created_at DESC);
CREATE INDEX idx_pc_command_expiry ON pc_command (expires_at)
    WHERE status IN ('PENDING', 'DELIVERED', 'ACKNOWLEDGED', 'AUTHORIZED');

-- 3. Hash-chained remote power command audit log (INSERT + SELECT only for pcwatch_app)
CREATE TABLE pc_command_audit (
    audit_id    BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    chain_seq   BIGINT      NOT NULL UNIQUE,
    command_id  UUID        NOT NULL REFERENCES pc_command(command_id) ON DELETE CASCADE,
    from_status VARCHAR(24) NULL,
    to_status   VARCHAR(24) NOT NULL,
    actor_type  VARCHAR(24) NOT NULL CHECK (actor_type IN ('USER', 'AGENT', 'SYSTEM')),
    actor_id    VARCHAR(128) NOT NULL,
    message     TEXT        NULL,
    prev_hash   CHAR(64)    NOT NULL CHECK (prev_hash ~ '^[0-9a-f]{64}$'),
    record_hash CHAR(64)    NOT NULL CHECK (record_hash ~ '^[0-9a-f]{64}$'),
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_pc_command_audit_command_seq ON pc_command_audit (command_id, chain_seq);

-- 4. Optional maintenance windows for scheduled/remote power policy enforcement
CREATE TABLE pc_maintenance_window (
    window_id     UUID         PRIMARY KEY,
    name          VARCHAR(120) NOT NULL,
    department_id UUID         NULL REFERENCES pc_department(department_id) ON DELETE CASCADE,
    location_id   UUID         NULL REFERENCES pc_location(location_id) ON DELETE CASCADE,
    timezone      VARCHAR(64)  NOT NULL DEFAULT 'Asia/Kolkata',
    allowed_days  SMALLINT[]   NOT NULL DEFAULT '{1,2,3,4,5,6,7}',
    start_time    TIME         NOT NULL,
    end_time      TIME         NOT NULL,
    is_enabled    BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by    UUID         NULL REFERENCES app_user(user_id),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_pc_maintenance_window_scope ON pc_maintenance_window (department_id, location_id, is_enabled);

-- 5. Default Phase 12 system_config entries
INSERT INTO system_config (config_key, config_value, description)
VALUES
    ('command.max_bulk_targets', '250', 'Maximum number of target PCs per remote power command batch'),
    ('command.rate_limit_per_minute', '10', 'Maximum remote power command batches per user per minute'),
    ('command.default_expiry_minutes', '60', 'Default expiration window for immediate commands in minutes'),
    ('command.scheduled_expiry_grace_minutes', '15', 'Default expiration window after scheduled_for in minutes'),
    ('command.require_maintenance_window', 'false', 'When true, remote power commands are allowed only inside enabled maintenance windows')
ON CONFLICT (config_key) DO NOTHING;

-- 6. Least-privilege grants for pcwatch_app
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
        GRANT SELECT, INSERT ON pc_command_batch TO pcwatch_app;
        GRANT SELECT, INSERT, UPDATE ON pc_command TO pcwatch_app;
        GRANT SELECT, INSERT ON pc_command_audit TO pcwatch_app;
        GRANT USAGE, SELECT ON SEQUENCE pc_command_audit_audit_id_seq TO pcwatch_app;
        GRANT SELECT, INSERT, UPDATE, DELETE ON pc_maintenance_window TO pcwatch_app;
    END IF;
END $$;

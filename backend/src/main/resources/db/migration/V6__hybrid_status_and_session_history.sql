-- PCWatch Phase 9 Hybrid Status Calculation & Session History Schema

-- 1. Extend pc_status_current with power-event & calculation metadata (preserving all existing columns)
ALTER TABLE pc_status_current
    ADD COLUMN IF NOT EXISTS last_power_event_at  TIMESTAMPTZ NULL,
    ADD COLUMN IF NOT EXISTS sleep_expired_at     TIMESTAMPTZ NULL,
    ADD COLUMN IF NOT EXISTS status_calculated_at TIMESTAMPTZ NULL;

CREATE INDEX IF NOT EXISTS idx_pc_status_overall ON pc_status_current (overall_status);
CREATE INDEX IF NOT EXISTS idx_pc_status_sleep_expiry
    ON pc_status_current (sleep_started_at)
    WHERE sleep_started_at IS NOT NULL AND sleep_expired_at IS NULL;

-- 2. PC session history table (idempotent observation-based session tracking; never fabricates logouts)
CREATE TABLE pc_session_history (
    session_id                    UUID         PRIMARY KEY,
    pc_id                         UUID         NOT NULL REFERENCES pc_master(pc_id) ON DELETE CASCADE,
    agent_id                      UUID         NULL REFERENCES pc_agent(agent_id),
    boot_time                     TIMESTAMPTZ  NULL,
    session_state                 VARCHAR(24)  NOT NULL
        CHECK (session_state IN ('ACTIVE', 'DISCONNECTED', 'LOCKED', 'UNKNOWN')),
    active_sessions_count         INT          NOT NULL DEFAULT 0 CHECK (active_sessions_count >= 0),
    started_at                    TIMESTAMPTZ  NOT NULL,
    last_observed_at              TIMESTAMPTZ  NOT NULL,
    ended_at                      TIMESTAMPTZ  NULL,
    end_reason                    VARCHAR(40)  NULL,
    source                        VARCHAR(30)  NOT NULL DEFAULT 'HEARTBEAT',
    last_heartbeat_idempotency_key UUID        NULL,
    created_at                    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at                    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_pc_session_history_pc_started ON pc_session_history (pc_id, started_at DESC);
CREATE UNIQUE INDEX uq_pc_session_open ON pc_session_history (pc_id) WHERE ended_at IS NULL;

-- 3. Least-privilege grants for pcwatch_app
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
        GRANT SELECT, INSERT, UPDATE ON pc_session_history TO pcwatch_app;
    END IF;
END
$$;

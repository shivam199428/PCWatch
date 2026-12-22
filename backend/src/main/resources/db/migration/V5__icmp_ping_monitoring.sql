-- PCWatch Phase 8 ICMP Ping Monitoring Schema

-- 1. Extend pc_status_current.network_status check constraint to include NO_REPLY and diagnostic fields
ALTER TABLE pc_status_current
    DROP CONSTRAINT IF EXISTS pc_status_current_network_status_check;

ALTER TABLE pc_status_current
    ADD CONSTRAINT pc_status_current_network_status_check
        CHECK (network_status IN ('REACHABLE', 'NO_REPLY', 'TIMEOUT', 'HOST_UNREACHABLE', 'PROBE_ERROR', 'ICMP_BLOCKED', 'UNKNOWN'));

ALTER TABLE pc_status_current
    ADD COLUMN IF NOT EXISTS last_ping_attempts SMALLINT NULL CHECK (last_ping_attempts >= 1),
    ADD COLUMN IF NOT EXISTS last_ping_error    VARCHAR(255) NULL;

-- 2. Daily UTC RANGE partitioned ICMP ping history table
CREATE TABLE pc_ping_history (
    ping_id          BIGINT       GENERATED ALWAYS AS IDENTITY,
    pc_id            UUID         NOT NULL REFERENCES pc_master(pc_id) ON DELETE CASCADE,
    probed_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    target_ip        INET         NOT NULL,
    network_status   VARCHAR(24)  NOT NULL
        CHECK (network_status IN ('REACHABLE', 'NO_REPLY', 'TIMEOUT', 'HOST_UNREACHABLE', 'PROBE_ERROR', 'ICMP_BLOCKED', 'UNKNOWN')),
    rtt_ms           INT          NULL CHECK (rtt_ms >= 0),
    attempts_made    SMALLINT     NOT NULL DEFAULT 1 CHECK (attempts_made >= 1),
    diagnostic_error VARCHAR(255) NULL,
    PRIMARY KEY (ping_id, probed_at)
) PARTITION BY RANGE (probed_at);

CREATE INDEX idx_pc_ping_history_pc_probed ON pc_ping_history (pc_id, probed_at DESC);
CREATE INDEX idx_pc_ping_history_probed ON pc_ping_history (probed_at DESC);

-- 3. Partition management helper (SECURITY DEFINER so pcwatch_app never needs CREATE on schema)
CREATE OR REPLACE FUNCTION ensure_ping_partitions(days_back INT DEFAULT 1, days_ahead INT DEFAULT 14)
RETURNS INT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    base_day  DATE := (now() AT TIME ZONE 'UTC')::DATE;
    d         DATE;
    part_name TEXT;
    start_ts  TIMESTAMPTZ;
    end_ts    TIMESTAMPTZ;
    created   INT := 0;
BEGIN
    FOR i IN (-GREATEST(days_back, 0))..GREATEST(days_ahead, 0) LOOP
        d := base_day + i;
        part_name := 'pc_ping_history_' || to_char(d, 'YYYYMMDD');
        IF to_regclass('public.' || part_name) IS NULL THEN
            start_ts := (d::TIMESTAMP AT TIME ZONE 'UTC');
            end_ts := ((d + 1)::TIMESTAMP AT TIME ZONE 'UTC');
            EXECUTE format(
                'CREATE TABLE IF NOT EXISTS %I PARTITION OF pc_ping_history FOR VALUES FROM (%L) TO (%L)',
                part_name, start_ts, end_ts
            );
            IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
                EXECUTE format('GRANT SELECT, INSERT ON %I TO pcwatch_app', part_name);
            END IF;
            created := created + 1;
        END IF;
    END LOOP;
    RETURN created;
END;
$$;

-- Pre-create partitions: yesterday, today, and 14 days ahead
SELECT ensure_ping_partitions(1, 14);

-- 4. Least-privilege grants for pcwatch_app
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
        GRANT SELECT, INSERT ON pc_ping_history TO pcwatch_app;
        GRANT USAGE, SELECT ON SEQUENCE pc_ping_history_ping_id_seq TO pcwatch_app;
        GRANT EXECUTE ON FUNCTION ensure_ping_partitions(INT, INT) TO pcwatch_app;
    END IF;
END
$$;

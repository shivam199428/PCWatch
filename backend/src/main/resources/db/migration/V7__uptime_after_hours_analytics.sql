-- PCWatch Phase 11 Uptime & After-Hours Analytics Schema

-- 1. Configurable working schedules (supports IANA timezones, DST, midnight-crossing shifts, dept/location precedence)
CREATE TABLE pc_office_schedule (
    schedule_id    UUID         PRIMARY KEY,
    name           VARCHAR(120) NOT NULL,
    department_id  UUID         NULL REFERENCES pc_department(department_id) ON DELETE CASCADE,
    location_id    UUID         NULL REFERENCES pc_location(location_id) ON DELETE CASCADE,
    timezone       VARCHAR(64)  NOT NULL DEFAULT 'Asia/Kolkata',
    working_days   SMALLINT[]   NOT NULL DEFAULT '{1,2,3,4,5}',
    start_time     TIME         NOT NULL DEFAULT '09:00:00',
    end_time       TIME         NOT NULL DEFAULT '18:00:00',
    break_minutes  INT          NOT NULL DEFAULT 0 CHECK (break_minutes >= 0 AND break_minutes < 720),
    effective_from DATE         NOT NULL DEFAULT CURRENT_DATE,
    effective_to   DATE         NULL,
    is_enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by     UUID         NULL REFERENCES app_user(user_id),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK (effective_to IS NULL OR effective_to >= effective_from)
);

CREATE INDEX idx_office_schedule_scope ON pc_office_schedule (department_id, location_id, is_enabled, effective_from DESC);

INSERT INTO pc_office_schedule (schedule_id, name, department_id, location_id, timezone, working_days, start_time, end_time, break_minutes, effective_from, is_enabled)
VALUES ('20000000-0000-0000-0000-000000000001', 'Standard Organization Hours', NULL, NULL, 'Asia/Kolkata', '{1,2,3,4,5}', '09:00:00', '18:00:00', 60, '2020-01-01', TRUE)
ON CONFLICT (schedule_id) DO NOTHING;

-- 2. Holiday calendar (global or scoped to department/location)
CREATE TABLE pc_holiday (
    holiday_id    UUID         PRIMARY KEY,
    name          VARCHAR(120) NOT NULL,
    holiday_date  DATE         NOT NULL,
    department_id UUID         NULL REFERENCES pc_department(department_id) ON DELETE CASCADE,
    location_id   UUID         NULL REFERENCES pc_location(location_id) ON DELETE CASCADE,
    description   VARCHAR(255) NULL,
    is_enabled    BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by    UUID         NULL REFERENCES app_user(user_id),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_holiday_date_enabled ON pc_holiday (holiday_date, is_enabled);

-- 3. Daily UTC uptime & after-hours aggregate table
CREATE TABLE pc_uptime_daily_agg (
    pc_id                      UUID          NOT NULL REFERENCES pc_master(pc_id) ON DELETE CASCADE,
    aggregation_date           DATE          NOT NULL,
    online_seconds             INT           NOT NULL DEFAULT 0 CHECK (online_seconds >= 0 AND online_seconds <= 86400),
    offline_seconds            INT           NOT NULL DEFAULT 0 CHECK (offline_seconds >= 0 AND offline_seconds <= 86400),
    sleeping_seconds           INT           NOT NULL DEFAULT 0 CHECK (sleeping_seconds >= 0 AND sleeping_seconds <= 86400),
    hibernating_seconds        INT           NOT NULL DEFAULT 0 CHECK (hibernating_seconds >= 0 AND hibernating_seconds <= 86400),
    unknown_seconds            INT           NOT NULL DEFAULT 86400 CHECK (unknown_seconds >= 0 AND unknown_seconds <= 86400),
    after_hours_online_seconds INT           NOT NULL DEFAULT 0 CHECK (after_hours_online_seconds >= 0 AND after_hours_online_seconds <= 86400),
    weekend_online_seconds     INT           NOT NULL DEFAULT 0 CHECK (weekend_online_seconds >= 0 AND weekend_online_seconds <= 86400),
    holiday_online_seconds     INT           NOT NULL DEFAULT 0 CHECK (holiday_online_seconds >= 0 AND holiday_online_seconds <= 86400),
    observed_session_seconds   INT           NOT NULL DEFAULT 0 CHECK (observed_session_seconds >= 0 AND observed_session_seconds <= 86400),
    availability_percentage    NUMERIC(6,2)  NULL,
    data_coverage_percentage   NUMERIC(6,2)  NOT NULL DEFAULT 0,
    calculation_version        VARCHAR(16)   NOT NULL DEFAULT '1.0',
    schedule_id                UUID          NULL REFERENCES pc_office_schedule(schedule_id) ON DELETE SET NULL,
    calculated_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at                 TIMESTAMPTZ   NOT NULL DEFAULT now(),
    PRIMARY KEY (pc_id, aggregation_date),
    CHECK (online_seconds + offline_seconds + sleeping_seconds + hibernating_seconds + unknown_seconds = 86400)
);

CREATE INDEX idx_uptime_daily_agg_date ON pc_uptime_daily_agg (aggregation_date DESC, pc_id);

-- 4. Daily UTC ICMP ping aggregate table
CREATE TABLE pc_ping_daily_agg (
    pc_id              UUID         NOT NULL REFERENCES pc_master(pc_id) ON DELETE CASCADE,
    aggregation_date   DATE         NOT NULL,
    total_probes       INT          NOT NULL DEFAULT 0 CHECK (total_probes >= 0),
    reachable_probes   INT          NOT NULL DEFAULT 0 CHECK (reachable_probes >= 0),
    timeout_probes     INT          NOT NULL DEFAULT 0 CHECK (timeout_probes >= 0),
    unreachable_probes INT          NOT NULL DEFAULT 0 CHECK (unreachable_probes >= 0),
    blocked_probes     INT          NOT NULL DEFAULT 0 CHECK (blocked_probes >= 0),
    probe_error_probes INT          NOT NULL DEFAULT 0 CHECK (probe_error_probes >= 0),
    avg_rtt_ms         NUMERIC(8,2) NULL,
    calculated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (pc_id, aggregation_date)
);

CREATE INDEX idx_ping_daily_agg_date ON pc_ping_daily_agg (aggregation_date DESC, pc_id);

-- 5. Aggregation job execution & retention-gate log
CREATE TABLE pc_aggregation_job_log (
    job_log_id        UUID        PRIMARY KEY,
    job_type          VARCHAR(32) NOT NULL CHECK (job_type IN ('UPTIME_DAILY', 'PING_DAILY', 'RETENTION_CLEANUP')),
    target_date       DATE        NOT NULL,
    status            VARCHAR(24) NOT NULL CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED', 'SKIPPED')),
    pcs_processed     INT         NOT NULL DEFAULT 0 CHECK (pcs_processed >= 0),
    records_processed INT         NOT NULL DEFAULT 0 CHECK (records_processed >= 0),
    failures_count    INT         NOT NULL DEFAULT 0 CHECK (failures_count >= 0),
    duration_ms       BIGINT      NOT NULL DEFAULT 0 CHECK (duration_ms >= 0),
    message           TEXT        NULL,
    started_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at      TIMESTAMPTZ NULL,
    UNIQUE (job_type, target_date)
);

-- 6. Verified retention gate (drops partitions ONLY when > retention_days old AND BOTH UPTIME_DAILY and PING_DAILY are COMPLETED)
CREATE OR REPLACE FUNCTION drop_expired_telemetry_partitions(retention_days INT DEFAULT 30)
RETURNS TABLE(table_name TEXT, partition_date DATE, dropped BOOLEAN, reason TEXT)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    cutoff_date DATE := (now() AT TIME ZONE 'UTC')::DATE - GREATEST(retention_days, 30);
    rec         RECORD;
    part_date   DATE;
    uptime_ok   BOOLEAN;
    ping_ok     BOOLEAN;
BEGIN
    FOR rec IN
        SELECT c.relname AS part_name
        FROM pg_inherits i
        JOIN pg_class c ON c.oid = i.inhrelid
        JOIN pg_class p ON p.oid = i.inhparent
        WHERE p.relname IN ('pc_heartbeat', 'pc_ping_history')
          AND c.relname ~ '_(19|20)[0-9]{6}$'
    LOOP
        part_date := to_date(right(rec.part_name, 8), 'YYYYMMDD');
        IF part_date < cutoff_date THEN
            SELECT EXISTS(
                SELECT 1 FROM pc_aggregation_job_log
                WHERE job_type = 'UPTIME_DAILY' AND target_date = part_date AND status = 'COMPLETED'
            ) INTO uptime_ok;

            SELECT EXISTS(
                SELECT 1 FROM pc_aggregation_job_log
                WHERE job_type = 'PING_DAILY' AND target_date = part_date AND status = 'COMPLETED'
            ) INTO ping_ok;

            IF uptime_ok AND ping_ok THEN
                EXECUTE format('DROP TABLE IF EXISTS %I', rec.part_name);
                table_name := rec.part_name;
                partition_date := part_date;
                dropped := TRUE;
                reason := 'Dropped after verified UPTIME_DAILY and PING_DAILY completion';
                RETURN NEXT;
            ELSE
                table_name := rec.part_name;
                partition_date := part_date;
                dropped := FALSE;
                reason := format('Skipped: uptime_ok=%s, ping_ok=%s', uptime_ok, ping_ok);
                RETURN NEXT;
            END IF;
        END IF;
    END LOOP;
END;
$$;

-- 7. Least-privilege grants for pcwatch_app
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON pc_office_schedule, pc_holiday TO pcwatch_app;
        GRANT SELECT, INSERT, UPDATE ON pc_uptime_daily_agg, pc_ping_daily_agg, pc_aggregation_job_log TO pcwatch_app;
        GRANT EXECUTE ON FUNCTION drop_expired_telemetry_partitions(INT) TO pcwatch_app;
    END IF;
END
$$;

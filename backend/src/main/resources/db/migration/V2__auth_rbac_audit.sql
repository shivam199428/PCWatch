-- PCWatch Phase 3 Authentication, RBAC & Audit Log Schema

-- 1. Department reference table (needed for DEPARTMENT_ADMIN isolation and app_user FK)
CREATE TABLE pc_department (
    department_id UUID         PRIMARY KEY,
    code          VARCHAR(32)  NOT NULL UNIQUE,
    name          VARCHAR(120) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- 2. Application users
CREATE TABLE app_user (
    user_id               UUID         PRIMARY KEY,
    username              VARCHAR(64)  NOT NULL UNIQUE,
    email                 VARCHAR(255) NOT NULL UNIQUE,
    password_hash         VARCHAR(255) NOT NULL,
    full_name             VARCHAR(120) NULL,
    department_id         UUID         NULL REFERENCES pc_department(department_id),
    is_active             BOOLEAN      NOT NULL DEFAULT TRUE,
    must_change_password  BOOLEAN      NOT NULL DEFAULT FALSE,
    mfa_enabled           BOOLEAN      NOT NULL DEFAULT FALSE,
    totp_secret_encrypted TEXT         NULL,
    failed_login_attempts INT          NOT NULL DEFAULT 0 CHECK (failed_login_attempts >= 0),
    locked_until          TIMESTAMPTZ  NULL,
    last_login_at         TIMESTAMPTZ  NULL,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_app_user_dept ON app_user (department_id);

-- 3. Roles & assignments
CREATE TABLE app_role (
    role_id     UUID        PRIMARY KEY,
    role_name   VARCHAR(40) NOT NULL UNIQUE,
    description TEXT        NULL
);

INSERT INTO app_role (role_id, role_name, description) VALUES
    ('10000000-0000-0000-0000-000000000001', 'SUPER_ADMIN', 'Unrestricted system-wide administrative access'),
    ('10000000-0000-0000-0000-000000000002', 'IT_ADMIN', 'IT operations, inventory, agents, schedules, and authorized power management'),
    ('10000000-0000-0000-0000-000000000003', 'MONITORING_OPERATOR', 'Read-only monitoring, telemetry, and report viewing'),
    ('10000000-0000-0000-0000-000000000004', 'DEPARTMENT_ADMIN', 'Department-scoped PC inventory, monitoring, and reports'),
    ('10000000-0000-0000-0000-000000000005', 'AUDITOR', 'Read-only access to monitoring, reports, and tamper-evident audit logs');

CREATE TABLE app_user_role (
    user_id UUID NOT NULL REFERENCES app_user(user_id) ON DELETE CASCADE,
    role_id UUID NOT NULL REFERENCES app_role(role_id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, role_id)
);

-- 4. Refresh token families (rotation & reuse detection)
CREATE TABLE app_refresh_token (
    token_id             UUID        PRIMARY KEY,
    user_id              UUID        NOT NULL REFERENCES app_user(user_id) ON DELETE CASCADE,
    family_id            UUID        NOT NULL,
    token_hash           CHAR(64)    NOT NULL UNIQUE,
    expires_at           TIMESTAMPTZ NOT NULL,
    revoked_at           TIMESTAMPTZ NULL,
    replaced_by_token_id UUID        NULL,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_refresh_family ON app_refresh_token (family_id);
CREATE INDEX idx_refresh_user ON app_refresh_token (user_id);

-- 5. Hash-chained application audit log (INSERT + SELECT only for pcwatch_app)
CREATE TABLE app_audit_log (
    audit_id       BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    chain_seq      BIGINT      NOT NULL UNIQUE CHECK (chain_seq >= 1),
    actor_user_id  UUID        NULL REFERENCES app_user(user_id),
    actor_username VARCHAR(64) NULL,
    action         VARCHAR(64) NOT NULL,
    target_type    VARCHAR(40) NULL,
    target_id      VARCHAR(64) NULL,
    source_ip      INET        NULL,
    outcome        VARCHAR(20) NOT NULL,
    details        JSONB       NULL,
    prev_hash      CHAR(64)    NOT NULL CHECK (prev_hash ~ '^[0-9a-f]{64}$'),
    record_hash    CHAR(64)    NOT NULL CHECK (record_hash ~ '^[0-9a-f]{64}$'),
    occurred_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_audit_occurred ON app_audit_log (occurred_at DESC);
CREATE INDEX idx_audit_actor ON app_audit_log (actor_user_id, occurred_at DESC);

-- 6. Least-privilege grants for pcwatch_app
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
        GRANT SELECT ON pc_department, app_role TO pcwatch_app;
        GRANT SELECT, INSERT, UPDATE ON app_user, app_refresh_token TO pcwatch_app;
        GRANT SELECT, INSERT, DELETE ON app_user_role TO pcwatch_app;
        GRANT SELECT, INSERT ON app_audit_log TO pcwatch_app;
        GRANT USAGE, SELECT ON SEQUENCE app_audit_log_audit_id_seq TO pcwatch_app;
    END IF;
END
$$;

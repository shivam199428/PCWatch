-- PCWatch Phase 4 PC Inventory & Excel Import Schema

-- 1. Physical locations
CREATE TABLE pc_location (
    location_id UUID         PRIMARY KEY,
    code        VARCHAR(32)  NOT NULL UNIQUE,
    name        VARCHAR(120) NOT NULL,
    timezone    VARCHAR(64)  NOT NULL DEFAULT 'Asia/Kolkata',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- 2. Canonical PC inventory table (identity is pc_id UUID, never IP/hostname/MAC)
CREATE TABLE pc_master (
    pc_id                        UUID         PRIMARY KEY,
    asset_number                 VARCHAR(64)  NULL UNIQUE,
    serial_number                VARCHAR(128) NULL UNIQUE,
    manufacturer                 VARCHAR(120) NULL,
    model                        VARCHAR(120) NULL,
    hostname                     VARCHAR(255) NULL,
    ip_address                   INET         NULL,
    mac_address                  MACADDR      NULL,
    os_family                    VARCHAR(20)  NOT NULL DEFAULT 'UNKNOWN'
        CHECK (os_family IN ('WINDOWS', 'LINUX', 'UNKNOWN')),
    os_name                      VARCHAR(120) NULL,
    os_version                   VARCHAR(64)  NULL,
    department_id                UUID         NULL REFERENCES pc_department(department_id),
    location_id                  UUID         NULL REFERENCES pc_location(location_id),
    assigned_user                VARCHAR(120) NULL,
    registration_source          VARCHAR(30)  NOT NULL
        CHECK (registration_source IN ('EXCEL_IMPORT', 'MANUAL', 'AGENT_AUTO')),
    ip_conflict                  BOOLEAN      NOT NULL DEFAULT FALSE,
    is_excluded_from_power_mgmt  BOOLEAN      NOT NULL DEFAULT FALSE,
    exclusion_reason             VARCHAR(255) NULL,
    is_active                    BOOLEAN      NOT NULL DEFAULT TRUE,
    remarks                      TEXT         NULL,
    created_by                   UUID         NULL REFERENCES app_user(user_id),
    updated_by                   UUID         NULL REFERENCES app_user(user_id),
    created_at                   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at                   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_pc_master_hostname ON pc_master (LOWER(hostname));
CREATE INDEX idx_pc_master_ip ON pc_master (ip_address);
CREATE INDEX idx_pc_master_mac ON pc_master (mac_address);
CREATE INDEX idx_pc_master_dept ON pc_master (department_id);
CREATE INDEX idx_pc_master_loc ON pc_master (location_id);
CREATE INDEX idx_pc_master_active ON pc_master (is_active);

-- 3. Staged Excel/CSV import previews
CREATE TABLE pc_import_preview (
    preview_id    UUID         PRIMARY KEY,
    file_name     VARCHAR(255) NOT NULL,
    uploaded_by   UUID         NOT NULL REFERENCES app_user(user_id),
    department_id UUID         NULL REFERENCES pc_department(department_id),
    column_mapping JSONB       NULL,
    parsed_rows   JSONB        NOT NULL,
    error_summary JSONB        NOT NULL,
    total_rows    INT          NOT NULL CHECK (total_rows >= 0),
    valid_count   INT          NOT NULL CHECK (valid_count >= 0),
    error_count   INT          NOT NULL CHECK (error_count >= 0),
    expires_at    TIMESTAMPTZ  NOT NULL,
    committed_at  TIMESTAMPTZ  NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- 4. Committed Excel/CSV import history
CREATE TABLE pc_import_history (
    import_id     UUID         PRIMARY KEY,
    file_name     VARCHAR(255) NOT NULL,
    uploaded_by   UUID         NOT NULL REFERENCES app_user(user_id),
    column_mapping JSONB       NULL,
    total_rows    INT          NOT NULL CHECK (total_rows >= 0),
    created_count INT          NOT NULL CHECK (created_count >= 0),
    updated_count INT          NOT NULL CHECK (updated_count >= 0),
    error_count   INT          NOT NULL CHECK (error_count >= 0),
    error_summary JSONB        NULL,
    imported_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- 5. Least-privilege grants for pcwatch_app
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'pcwatch_app') THEN
        GRANT SELECT, INSERT, UPDATE ON pc_location, pc_master, pc_import_preview TO pcwatch_app;
        GRANT SELECT, INSERT ON pc_import_history TO pcwatch_app;
        GRANT INSERT ON pc_department TO pcwatch_app;
    END IF;
END
$$;

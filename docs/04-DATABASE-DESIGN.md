# 04 — PostgreSQL Database Design

## 1. Design Principles

1. **Current State vs. Historical Telemetry**: Dashboard queries read from `pc_status_current` (2,000 rows) rather than scanning historical partitions.
2. **Daily UTC `RANGE` Partitioning**: High-volume tables (`pc_heartbeat`, `pc_ping_history`) use **daily UTC** `RANGE` partitions (`[YYYY-MM-DD 00:00:00Z, YYYY-MM-(DD+1) 00:00:00Z)`) for predictable retention cleanup and small hot indexes.
3. **Verified Aggregation Gate**: Raw telemetry partitions are **never** dropped until `pc_aggregation_job_log` confirms `status = 'COMPLETED'` for both `UPTIME_DAILY` and `PING_DAILY` on that UTC date.
4. **Tamper-Evident Audit Permissions & Serialized Hash Chain**: The application DB role (`pcwatch_app`) has `INSERT, SELECT` only on `app_audit_log` and `pc_command_audit` (no `UPDATE`/`DELETE`), and **`SELECT` + column-level `UPDATE (last_seq, last_hash, updated_at)` only** on `audit_chain_head` (no `UPDATE` on `chain_name`, no `INSERT`/`DELETE`), reinforced by an atomic, row-locked deterministic SHA-256 hash chain.
5. **Immutable Device Identity**: `pc_master.pc_id` (UUID) is the canonical device identity—never IP, hostname, or MAC.

---

## 2. Entity-Relationship Diagram

```mermaid
erDiagram
    PC_DEPARTMENT ||--o{ PC_MASTER : contains
    PC_LOCATION ||--o{ PC_MASTER : houses
    PC_MASTER ||--o{ PC_AGENT : "monitored by (1 active, N historical)"
    PC_MASTER ||--|| PC_STATUS_CURRENT : "has current"
    PC_MASTER ||--o{ PC_HEARTBEAT : "reports (nullable while PENDING_LINK)"
    PC_AGENT ||--|| PC_HEARTBEAT_DEDUP : "deduplicates"
    PC_MASTER ||--o{ PC_PING_HISTORY : "probed"
    PC_MASTER ||--o{ PC_SESSION_HISTORY : "runs"
    PC_MASTER ||--o{ PC_POWER_EVENTS : "emits"
    PC_COMMAND_BATCH ||--o{ PC_COMMAND : "groups"
    PC_MASTER ||--o{ PC_COMMAND : "receives"

    PC_AGENT_VERSION ||--o{ PC_AGENT : "runs version"
    PC_AGENT_ENROLLMENT ||--o{ PC_AGENT : "enrolls"

    PC_COMMAND ||--o{ PC_COMMAND_AUDIT : "logs"
    APP_USER ||--o{ PC_COMMAND_BATCH : "issues"
    APP_USER ||--o{ APP_REFRESH_TOKEN : "holds"
    APP_USER ||--o{ APP_USER_ROLE : "assigned"
    APP_ROLE ||--o{ APP_USER_ROLE : "granted"
    APP_USER ||--o{ APP_AUDIT_LOG : "performs"
```

---

## 3. Daily Partitioning, Retention Semantics & Storage Sizing

### 3.1 Daily UTC Partitioning & Retention Policy
- **Partition Boundaries**: Daily partitions on `received_at` (`pc_heartbeat`) and `probed_at` (`pc_ping_history`) aligned to UTC calendar days: `[YYYY-MM-DD 00:00:00Z, YYYY-MM-(DD+1) 00:00:00Z)`.
- **Retention Guarantee**: Retain **at least 30 complete UTC calendar days** of raw telemetry (up to 30 full UTC days plus the partial current UTC day—not an arbitrary rolling 30×24h cutoff).
- **Eligibility Cutoff**: On UTC day `D`, only partitions with `partition_date < D - 30 days` are eligible for removal.
- **Pre-Creation**: An idempotent job (`CREATE TABLE IF NOT EXISTS ...`) runs at backend startup and daily at `00:05 UTC` to pre-create partitions **14 days ahead**.
- **Verified Retention Gate**:
  1. Never drop current, future, or incomplete partitions.
  2. Before dropping `YYYYMMDD`, verify `pc_aggregation_job_log` has `status = 'COMPLETED'` for **both** `UPTIME_DAILY` and `PING_DAILY` on `YYYY-MM-DD`.
  3. If aggregation failed/delayed or the backend was offline, the retention job skips that partition, logs a warning, and retries on the next run.
  4. Retention runs are idempotent (`DROP TABLE IF EXISTS`) and recorded in `pc_aggregation_job_log` / system logs.

### 3.2 Storage Sizing (2,000 Endpoints)

| Storage Category | Calculation Basis | Estimated Size |
|---|---|---|
| **Raw `pc_heartbeat` (30+ UTC days)** | ~86.4M–89.3M rows * (~110 B tuple + ~80 B indexes) | ~16.5 – 20.5 GB |
| **Raw `pc_ping_history` (30+ UTC days)** | ~43.2M–44.6M rows * (~85 B tuple + ~70 B indexes) | ~6.7 – 9.2 GB |
| **`pc_heartbeat_dedup` (48h rolling)** | ~5.76M rows | ~0.5 GB |
| **Aggregates (3+ years)** | `pc_uptime_daily_agg` + `pc_ping_daily_agg` (~4.4M rows) | ~1.0 – 1.5 GB |
| **Sessions, Power Events, Commands, Audit (3+ yrs)** | ~5M–10M rows + JSONB + indexes | ~3.0 – 5.0 GB |
| **PostgreSQL WAL & Temp Overhead** | `pg_wal` (4–8 GB) + sort/vacuum temp space | ~12.0 – 16.0 GB |
| **OS, App Binaries, App Logs, Nginx** | OS + Spring Boot + 30d rotated JSON logs | ~15.0 – 20.0 GB |
| **Total Primary Server Storage** | **~55 – 73 GB active footprint -> 250 GB NVMe/SSD** | **250 GB SSD** (>3x headroom) |
| **Off-Server Backup Storage (NAS)** | 30-day daily `pg_basebackup`/WAL + 3-yr audit/agg archives | **500 GB+ Off-Server** |

---

## 4. Table Specifications

### 4.1 Organization & Inventory Tables

- **`pc_department`**: `department_id` (`UUID PK`), `code` (`VARCHAR(32) UNIQUE NOT NULL`), `name` (`VARCHAR(120) NOT NULL`), `created_at` (`TIMESTAMPTZ`).
- **`pc_location`**: `location_id` (`UUID PK`), `code` (`VARCHAR(32) UNIQUE NOT NULL`), `name` (`VARCHAR(120) NOT NULL`), `timezone` (`VARCHAR(64) NOT NULL DEFAULT 'Asia/Kolkata'`), `created_at` (`TIMESTAMPTZ`).
- **`pc_master`**: `pc_id` (`UUID PK`), `asset_number` (`VARCHAR(64) UNIQUE NULL`), `hostname` (`VARCHAR(255) NULL`), `ip_address` (`INET NULL`), `mac_address` (`MACADDR NULL`), `os_family` (`VARCHAR(20) NOT NULL DEFAULT 'UNKNOWN'`), `os_name` (`VARCHAR(120) NULL`), `os_version` (`VARCHAR(64) NULL`), `department_id` (`UUID FK NULL`), `location_id` (`UUID FK NULL`), `assigned_user` (`VARCHAR(120) NULL`), `registration_source` (`VARCHAR(30) NOT NULL`: `EXCEL_IMPORT`, `MANUAL`, `AGENT_AUTO`), `ip_conflict` (`BOOLEAN NOT NULL DEFAULT FALSE`), `is_excluded_from_power_mgmt` (`BOOLEAN NOT NULL DEFAULT FALSE`), `exclusion_reason` (`VARCHAR(255) NULL`), `is_active` (`BOOLEAN NOT NULL DEFAULT TRUE`), `remarks` (`TEXT NULL`), `created_at`, `updated_at`.
- **`pc_import_history`**: `import_id` (`UUID PK`), `file_name`, `uploaded_by` (`UUID FK`), `column_mapping` (`JSONB`), `total_rows`, `created_count`, `updated_count`, `error_count`, `error_summary` (`JSONB`), `imported_at`.

### 4.2 Agent, Enrollment & Signing Key Metadata

- **`pc_agent_version`**: `version_id` (`UUID PK`), `os_family`, `version`, `sha256_checksum` (`CHAR(64)`), `manifest_signature` (`TEXT NOT NULL`), `release_key_id` (`VARCHAR(32) NOT NULL`), `min_supported_version` (`VARCHAR(32) NOT NULL`), `is_supported`, `released_at`.
- **`pc_agent_enrollment`**: `enrollment_id` (`UUID PK`), `token_hash` (`CHAR(64) UNIQUE NOT NULL`), `target_pc_id` (`UUID FK -> pc_master NULL`), `label`, `max_uses` (`INT DEFAULT 1`), `used_count` (`INT DEFAULT 0`), `expires_at` (`TIMESTAMPTZ NOT NULL`), `created_by` (`UUID FK`), `is_revoked` (`BOOLEAN DEFAULT FALSE`), `created_at`.
- **`pc_agent`**: `agent_id` (`UUID PK`), `pc_id` (`UUID FK -> pc_master NULL` — nullable while `PENDING_LINK`), `enrollment_id` (`UUID FK -> pc_agent_enrollment NULL`), `api_token_hash` (`CHAR(64) UNIQUE NOT NULL`), `agent_version` (`VARCHAR(32)`), `service_account` (`VARCHAR(120)`), `heartbeat_interval_sec` (`INT DEFAULT 60`), `fast_poll_interval_sec` (`INT DEFAULT 15`), `metrics_enabled` (`BOOLEAN DEFAULT TRUE`), `enrollment_status` (`VARCHAR(24) NOT NULL`: `ACTIVE`, `PENDING_LINK`, `PENDING_ROTATION`, `REVOKED`, `REPLACED`), `enrolled_at`, `revoked_at` (`TIMESTAMPTZ NULL`).
  - **Partial Unique Index**: `CREATE UNIQUE INDEX uq_pc_agent_active_pc ON pc_agent (pc_id) WHERE pc_id IS NOT NULL AND enrollment_status IN ('ACTIVE', 'PENDING_ROTATION');`.
- **`pc_signing_key_metadata`**: Stores **public keys only** (`key_id` `VARCHAR(32) PK`, `key_purpose` `VARCHAR(24) NOT NULL` (`COMMAND_SIGNING`, `RELEASE_SIGNING`), `public_key_ed25519` `TEXT NOT NULL`, `status` `VARCHAR(20) NOT NULL`: `ACTIVE`, `VERIFY_ONLY`, `REVOKED`, `created_at`, `rotated_at`). Private keys are **never** stored in PostgreSQL.

### 4.3 Monitoring, Status, Telemetry & Deduplication Tables

- **`pc_status_current`**: `pc_id` (`UUID PK, FK`), `overall_status` (`ONLINE`, `OFFLINE`, `UNREACHABLE`, `STALE`, `AGENT_ERROR`, `SLEEPING`, `UNKNOWN`), `agent_status` (`HEALTHY`, `STALE`, `ERROR`, `NOT_ENROLLED`, `REVOKED`), `network_status` (`REACHABLE`, `TIMEOUT`, `HOST_UNREACHABLE`, `PROBE_ERROR`, `ICMP_BLOCKED`, `UNKNOWN`), `power_state` (`ACTIVE`, `SLEEPING`, `HIBERNATING`, `SHUTDOWN_CONFIRMED`, `UNKNOWN`), `last_heartbeat_at`, `last_ping_attempt_at`, `last_ping_success_at`, `last_ping_rtt_ms`, `last_boot_time`, `last_uptime_sec`, `cpu_percent`, `ram_percent`, `disk_percent`, `active_user_session`, `is_after_hours`, `sleep_started_at`, `updated_at`.
- **`pc_heartbeat_dedup`** *(Unpartitioned)*:
  - Columns: `agent_id` (`UUID NOT NULL`), `heartbeat_idempotency_key` (`UUID NOT NULL`), `request_hash` (`CHAR(64) NOT NULL` — SHA-256 over canonical JCS heartbeat payload), `received_at` (`TIMESTAMPTZ NOT NULL DEFAULT now()`).
  - **Primary Key**: `PRIMARY KEY (agent_id, heartbeat_idempotency_key)`.
  - *Purpose & Retention*: Enforces cross-restart, concurrent-safe idempotency and payload consistency (`200 OK` if `request_hash` matches; `409 Conflict` if mismatched). Inserted via `INSERT ... ON CONFLICT (agent_id, heartbeat_idempotency_key) DO NOTHING` (blocking concurrent duplicates until commit/rollback) within the same transaction as `pc_heartbeat`, `pc_power_events`, and `pc_status_current` so a failed transaction rolls back cleanly. Rows older than **48 hours** are pruned by a scheduled cleanup job (safely exceeding the agent's 24-hour maximum retry horizon).
- **`pc_heartbeat`** *(Daily UTC `RANGE` Partitioned on `received_at`)*: `heartbeat_id` (`BIGINT IDENTITY`), `pc_id` (`UUID NULL` — nullable while agent is `PENDING_LINK`), `agent_id` (`UUID NOT NULL`), `heartbeat_idempotency_key` (`UUID NOT NULL`), `received_at` (`TIMESTAMPTZ`), `agent_timestamp`, `uptime_sec`, `cpu_percent`, `ram_percent`, `disk_percent`, `ip_address`, `active_sessions_count`.
  - **Index**: `(pc_id, received_at DESC)`, `(agent_id, received_at DESC)`.
- **`pc_ping_history`** *(Daily UTC `RANGE` Partitioned on `probed_at`)*: `ping_id` (`BIGINT IDENTITY`), `pc_id`, `probed_at`, `target_ip`, `network_status` (`VARCHAR(24)`), `rtt_ms` (`INT NULL`), `attempts_made` (`SMALLINT`).
- **`pc_session_history`**, **`pc_power_events`** (`UNIQUE (pc_id, event_type, occurred_at)`), **`pc_uptime_daily_agg`**, **`pc_ping_daily_agg`**, **`pc_aggregation_job_log`**.

### 4.4 Remote Power Command Tables

- **`pc_command_batch`**:
  - Columns: `batch_id` (`UUID PK`), `requested_by` (`UUID FK -> app_user NOT NULL`), `idempotency_key` (`VARCHAR(64) NOT NULL`), `request_hash` (`CHAR(64) NOT NULL`), `operation` (`SHUTDOWN`, `RESTART`), `total_targets` (`INT NOT NULL`), `excluded_targets` (`JSONB NOT NULL DEFAULT '[]'`), `reason` (`VARCHAR(255)`), `created_at` (`TIMESTAMPTZ NOT NULL DEFAULT now()`).
  - **Unique Constraint**: `UNIQUE (requested_by, idempotency_key)` — user-scoped idempotency with payload hash verification (`409 Conflict` if hash mismatches).
- **`pc_command`**:
  - Columns: `command_id` (`UUID PK`), `batch_id` (`UUID FK -> pc_command_batch NOT NULL`), `pc_id` (`UUID FK`), `agent_id` (`UUID FK`), `operation` (`SHUTDOWN`, `RESTART`), `status` (`CREATED`, `PENDING`, `DELIVERED`, `ACKNOWLEDGED`, `AUTHORIZED`, `EXECUTING`, `SUCCESS`, `FAILED`, `EXPIRED`, `CANCELLED`, `OUTCOME_UNKNOWN`), `grace_period_sec` (`INT DEFAULT 60`), `scheduled_for` (`TIMESTAMPTZ NULL`), `issued_at`, `expires_at`, `nonce` (`VARCHAR(64) UNIQUE NOT NULL`), `key_id` (`VARCHAR(32) NOT NULL`), `payload_signature` (`TEXT NOT NULL`), `execution_gate_key` (`UUID UNIQUE NULL` — agent-persisted idempotency key for immediate commands), `execution_auth_nonce` (`VARCHAR(64) UNIQUE NULL` — server-issued single-use nonce for scheduled commands), `execution_auth_expires_at` (`TIMESTAMPTZ NULL`), `execution_auth_signature` (`TEXT NULL`), `execution_authorized_at` (`TIMESTAMPTZ NULL`), `execution_auth_consumed_at` (`TIMESTAMPTZ NULL`), `result_message` (`TEXT NULL`), `created_at`, `updated_at`.

### 4.5 Audit Chain Tables & Concurrency Control

- **`audit_chain_head`**:
  - Columns: `chain_name` (`VARCHAR(32) PK` — `'APP_AUDIT'` and `'COMMAND_AUDIT'`), `last_seq` (`BIGINT NOT NULL DEFAULT 0`), `last_hash` (`CHAR(64) NOT NULL`), `updated_at` (`TIMESTAMPTZ NOT NULL DEFAULT now()`).
  - *Genesis Row*: `pcwatch_migrator` seeds each chain with `last_seq = 0` and `last_hash = '0000000000000000000000000000000000000000000000000000000000000000'` (64 hex zeros). The first audit row (`chain_seq = 1`) uses this 64-zero string as `prev_hash`.
  - *Permissions (Restricted Column-Level Chain-Head Update)*: `pcwatch_migrator` owns the schema and seeds the genesis rows. `pcwatch_app` is granted **`SELECT` and column-level `UPDATE (last_seq, last_hash, updated_at)` only** on `audit_chain_head` (no `UPDATE` on `chain_name`, no `INSERT`/`DELETE`), and **`SELECT, INSERT` only** on `app_audit_log` and `pc_command_audit` (no `UPDATE`/`DELETE`).
  - *Concurrency & Deterministic Hash*: Every audit insert locks the target row via `SELECT last_seq, last_hash FROM audit_chain_head WHERE chain_name = ? FOR UPDATE`, computes `chain_seq = last_seq + 1` and `record_hash` using **lowercase 64-char hex SHA-256 over UTF-8 RFC 8785 (JCS) canonical JSON** (with UTC microsecond timestamps `YYYY-MM-DDTHH:MM:SS.ffffffZ`, literal `null`, normalized `JSONB` `details`, and excluding DB-generated `audit_id`), inserts the audit record, and updates `audit_chain_head` atomically in the same transaction.
- **`app_audit_log`**: `audit_id` (`BIGINT PK IDENTITY`), `chain_seq` (`BIGINT UNIQUE NOT NULL`), `actor_user_id`, `actor_username`, `action`, `target_type`, `target_id`, `source_ip`, `outcome`, `details` (`JSONB`), `prev_hash` (`CHAR(64) NOT NULL`), `record_hash` (`CHAR(64) NOT NULL`), `occurred_at`.
- **`pc_command_audit`**: `audit_id` (`BIGINT PK IDENTITY`), `chain_seq` (`BIGINT UNIQUE NOT NULL`), `command_id` (`UUID FK`), `from_status`, `to_status`, `actor_type`, `actor_id`, `message`, `prev_hash` (`CHAR(64) NOT NULL`), `record_hash` (`CHAR(64) NOT NULL`), `occurred_at`.

### 4.6 Schedules, Users & Refresh Tokens
- **`pc_office_schedule`**, **`pc_holiday`**, **`pc_maintenance_window`**, **`app_user`**, **`app_role`**, **`app_user_role`**, **`app_refresh_token`** (`family_id`, `token_hash`, `replaced_by_token_id`).

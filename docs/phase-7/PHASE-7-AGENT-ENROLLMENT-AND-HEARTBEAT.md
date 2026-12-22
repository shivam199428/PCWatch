# Phase 7 — Agent Enrollment & Heartbeat Processing Report

## 1. Executive Summary
Phase 7 (**Secure Agent Enrollment & Heartbeat Processing**) has been implemented and verified across the Spring Boot 4.2.1 backend, PostgreSQL 18.4 database (`V4__agent_enrollment_and_heartbeat.sql`), and both Windows and Linux Go 1.27.5 endpoint agents.

- **Backend**: Implemented enrollment token issuance, zero-trust agent enrollment (`ACTIVE` and `PENDING_LINK`), SHA-256 bearer token authentication, token rotation, agent revocation, RFC 8785 JCS + SHA-256 idempotent 60-second heartbeat processing, clock-skew detection, daily UTC `pc_heartbeat` partitioning, `PENDING_LINK` heartbeat backfill, and hash-chained audit events.
- **Endpoint Agents (Windows & Linux)**: Implemented outbound-only HTTPS client (`TLS 1.2+` with optional internal CA PEM), `enroll` CLI flow, DPAPI-encrypted (Windows) / `0600` restricted (Linux) credential persistence (`credentials.dat`), bounded atomically persisted heartbeat retry queue (`pending-heartbeats.json`) with 24h retry horizon, exponential backoff with jitter, and immediate stop on `401` revocation.
- **Monitoring-Only Boundary**: No remote shutdown, restart, arbitrary command execution, ICMP probing, or Phase 8+ features were enabled.

---

## 2. Architecture and Implementation Overview
- **Modular Monolith Preserved**: Added `com.pcwatch.backend.agent` (`AgentPrincipal`, `AgentDtos`, `AgentVersionUtil`, `AgentTokenUtil`, `AgentRepository`, `AgentAuthenticationFilter`, `AgentEnrollmentService`, `AgentHeartbeatService`, `AgentController`, `AgentAdminController`, `HeartbeatPartitionScheduler`) without introducing microservices, Redis, Kafka, or RabbitMQ.
- **Security Separation**: `JwtAuthenticationFilter` skips `pcw_enr_` and `pcw_agt_` bearer tokens; `AgentAuthenticationFilter` authenticates `/api/v1/agent/**` (except `/api/v1/agent/enroll`) with `ROLE_AGENT` strictly from the SHA-256 hash of `pcw_agt_` in `pc_agent`.

---

## 3. Enrollment Workflow
1. Authorized administrator (`PERM_MANAGE_AGENTS`: `SUPER_ADMIN` or `IT_ADMIN`) calls `POST /api/v1/admin/enrollments` to generate a short-lived `pcw_enr_` token (stored as SHA-256 `token_hash` in `pc_agent_enrollment`, with `max_uses`, `expires_at`, and optional `target_pc_id`).
2. Agent runs `pcwatch-agent enroll --server https://... --token pcw_enr_...` (with optional `--ca-cert`), submitting its persistent UUIDv4 `installationId`, `agentVersion`, `osFamily`, and inventory snapshot to `POST /api/v1/agent/enroll`.
3. Backend locks `pc_agent_enrollment` (`FOR UPDATE`), validates token hash/revocation/expiry/usage count, enforces `agent.min_supported_version`, checks `installation_id` uniqueness (`REVOKED` -> `401`, existing `ACTIVE`/`PENDING_LINK` -> `409 Conflict`), and issues a `pcw_agt_` credential (`90`-day expiry).

---

## 4. Agent Identity and Credential Lifecycle
- **Installation Identity**: UUIDv4 `installationId` persisted in `agent-state.json` across restarts; never derived from hostname, MAC, or IP.
- **Token Protection**: Both `pcw_enr_` and `pcw_agt_` are stored in PostgreSQL exclusively as 64-character lowercase SHA-256 hex digests (`token_hash`, `api_token_hash`) and never written to logs.
- **Rotation & Revocation**: `POST /api/v1/agent/rotate-token` and `POST /api/v1/admin/agents/{agentId}/rotate-token` issue a new `pcw_agt_` token and immediately invalidate the previous token hash. `POST /api/v1/admin/agents/{agentId}/revoke` sets `enrollment_status = 'REVOKED'`, `agent_health_status = 'REVOKED'`, updates `pc_status_current`, and causes `AgentAuthenticationFilter` to reject all subsequent requests with `401 Unauthorized`.

---

## 5. Pending-Link Workflow
- When an enrollment token has `target_pc_id = NULL`, enrollment **always** creates `pc_agent` with `enrollment_status = 'PENDING_LINK'` and `pc_id = NULL` (never silently matching or creating `pc_master` by hostname/MAC/IP/serial).
- `PENDING_LINK` agents send authenticated heartbeats stored in `pc_heartbeat` and `pc_power_events` with `pc_id = NULL`.
- `POST /api/v1/admin/agents/{agentId}/link` (protected by `PERM_MANAGE_AGENTS`) locks `pc_agent` (`FOR UPDATE`), links to an existing active `pc_master` record (or creates one only when explicitly requested via `createNewPc = true`), marks any prior active agent on that `pc_id` as `REPLACED` (respecting partial unique index `uq_pc_agent_active_pc`), and atomically backfills `pc_heartbeat.pc_id` and `pc_power_events.pc_id`.

---

## 6. Heartbeat Processing
- **Interval**: 60-second collection and heartbeat cycle (`pcwatch.monitoring.heartbeat-interval-sec: 60`).
- **Server Clock Authority**: `received_at` (UTC microseconds) is authoritative for ordering and partitioning; `agentTimestamp` is preserved for diagnostics. `clockSkewSec = Duration.between(serverNow, agentTimestamp)` is recorded on `pc_agent` and flagged (`clockSkewWarning = true` + warning log) when `|clockSkewSec| > 300s` without discarding valid heartbeats.
- **State Updates**: Atomically inserts `pc_heartbeat`, inserts `pc_power_events` (`ON CONFLICT DO NOTHING`), updates `pc_agent` health/last-seen fields, and upserts `pc_status_current` when `pc_id != NULL`.

---

## 7. Idempotency Implementation
- **Agent**: Generates a UUIDv4 `heartbeatIdempotencyKey` once per logical heartbeat, persists it in `pending-heartbeats.json` via atomic write, and reuses the exact key and payload across retries up to a 24-hour horizon (`DefaultRetryHorizon`) and 1,440-entry cap (`DefaultMaxPendingEntries`).
- **Backend**: Computes `SHA-256(UTF-8(JCS({ agentTimestamp, agentVersion, ipAddress, bootTime, uptimeSec, cpuPercent, ramPercent, diskPercent, activeSessionsCount, powerEvents })))` using `org.erdtman.jcs.JsonCanonicalizer` with UTC microsecond timestamp normalization. Executes `INSERT INTO pc_heartbeat_dedup ... ON CONFLICT (agent_id, heartbeat_idempotency_key) DO NOTHING` inside the heartbeat transaction:
  - New key -> inserts telemetry and returns `200 OK`.
  - Duplicate key with matching `request_hash` -> returns `200 OK` idempotently without duplicate rows.
  - Duplicate key with mismatched `request_hash` -> returns `409 Conflict` (RFC 9457 `ProblemDetail`).
- **Cleanup**: `HeartbeatPartitionScheduler` prunes `pc_heartbeat_dedup` rows older than 48 hours (`00:15 UTC` hourly schedule).

---

## 8. PostgreSQL Schema and Migrations
- Added [V4__agent_enrollment_and_heartbeat.sql](file:///d:/StatusMonitor/backend/src/main/resources/db/migration/V4__agent_enrollment_and_heartbeat.sql) (never modifying `V1`–`V3`):
  - `system_config` defaults: `agent.min_supported_version = '0.5.0'`, `agent.max_clock_skew_sec = '300'`.
  - `pc_agent_version`, `pc_signing_key_metadata`, `pc_agent_enrollment`, `pc_agent` (with `uq_pc_agent_active_pc` partial unique index), `pc_status_current`, `pc_heartbeat_dedup` (`PRIMARY KEY (agent_id, heartbeat_idempotency_key)`), `pc_heartbeat` (`PARTITION BY RANGE (received_at)`), `pc_power_events`.
  - `ensure_heartbeat_partitions(days_back, days_ahead)` `SECURITY DEFINER` function so `pcwatch_app` pre-creates daily UTC partitions 14 days ahead without requiring `CREATE` privilege on `public`.
  - Least-privilege grants for `pcwatch_app` across all Phase 7 tables and sequences.

---

## 9. API Specification
- **Agent Endpoints (`/api/v1/agent/*`)**:
  - `POST /api/v1/agent/enroll` (`Bearer pcw_enr_...`) -> `201 Created`
  - `GET /api/v1/agent/enroll/status` (`Bearer pcw_agt_...`, `ROLE_AGENT`) -> `200 OK`
  - `POST /api/v1/agent/heartbeat` (`Bearer pcw_agt_...`, `ROLE_AGENT`) -> `200 OK` / `409 Conflict` / `401 Unauthorized`
  - `POST /api/v1/agent/rotate-token` (`Bearer pcw_agt_...`, `ROLE_AGENT`) -> `200 OK`
- **Admin Endpoints (`/api/v1/admin/*`)**:
  - `POST /api/v1/admin/enrollments` (`PERM_MANAGE_AGENTS`) -> `201 Created`
  - `GET /api/v1/admin/agents` (`PERM_VIEW_PCS`, department-scoped for `DEPARTMENT_ADMIN`) -> `200 OK`
  - `GET /api/v1/admin/agents/pending-links` (`PERM_MANAGE_AGENTS`) -> `200 OK`
  - `GET /api/v1/admin/agents/{agentId}` (`PERM_VIEW_PCS`, department-scoped) -> `200 OK`
  - `GET /api/v1/admin/agents/{agentId}/heartbeats` (`PERM_VIEW_PCS`, department-scoped) -> `200 OK`
  - `POST /api/v1/admin/agents/{agentId}/link` (`PERM_MANAGE_AGENTS`) -> `200 OK`
  - `POST /api/v1/admin/agents/{agentId}/rotate-token` (`PERM_MANAGE_AGENTS`) -> `200 OK`
  - `POST /api/v1/admin/agents/{agentId}/revoke` (`PERM_MANAGE_AGENTS`) -> `200 OK`

---

## 10. Windows Agent Integration
- `internal/persistence/credential_windows.go` protects `credentials.dat` via Windows DPAPI (`CryptProtectData` / `CryptUnprotectData` with `CRYPTPROTECT_LOCAL_MACHINE`), written atomically via `FlushFileBuffers` + `MoveFileExW`.
- Preserved Windows Service (`PCWatchAgent`), `LocalSystem` compatibility, DPAPI, collectors, and NTFS ACLs; zero PowerShell/WMIC or inbound listeners.

---

## 11. Linux Agent Integration
- `internal/persistence/credential_linux.go` stores `credentials.dat` inside `StateDir` with `0700` dir / `0600` file permissions owned by `pcwatch:pcwatch`, written atomically via temp file + `fsync` + rename + directory `fsync`.
- Preserved `systemd` `Type=notify`, `User=pcwatch`, `NoNewPrivileges=yes`, and `/proc` + `journald` collectors.

---

## 12. Security Implementation
- Outbound-only HTTPS (`tls.VersionTLS12` minimum, optional `caCertPath`, zero `InsecureSkipVerify`).
- Zero trust on endpoint-submitted identifiers (`agentId`/`pcId` resolved strictly from `api_token_hash`).
- Rollback protection via `agent.min_supported_version` check on both `/enroll` and `/heartbeat`.
- No plaintext tokens in `pcwatch_agent` DB rows, API responses, or logs.

---

## 13. Audit Events
Recorded in `APP_AUDIT` (`app_audit_log`) using `SELECT ... FOR UPDATE` on `audit_chain_head` and RFC 8785 JCS + SHA-256 chaining:
- `AGENT_ENROLLMENT_REQUESTED`, `AGENT_ENROLLED`, `AGENT_PENDING_LINK`, `AGENT_LINKED`, `AGENT_CREDENTIAL_ROTATED`, `AGENT_REVOKED`, `AGENT_HEARTBEAT_ACCEPTED`, `AGENT_HEARTBEAT_REPLAYED`, `AGENT_HEARTBEAT_REJECTED`, `AGENT_IDENTITY_CONFLICT`.

---

## 14. Testing and Verification
- **Backend Unit Tests (`AgentEnrollmentAndHeartbeatUnitTest` + existing unit suites)**: **20/20 PASS** (`0` failures, `0` errors).
- **PostgreSQL 18.4 Integration & E2E (`mvn clean test` on isolated `127.0.0.1:5433/pcwatch_test`)**:
  - **26 Passed** (`AgentEnrollmentAndHeartbeatUnitTest`: 5, `AuditAndBootstrapSecurityUnitTest`: 5, `AuthSecurityUnitTest`: 4, `FoundationUnitTest`: 2, `InventoryAndExcelUnitTest`: 4, `ExternalPostgresPhase7VerificationTest`: 3, `ExternalPostgresVerificationTest`: 3), **0 Failures**, **0 Errors**.
  - **7 Skipped** (Docker-only `@Testcontainers(disabledWithoutDocker = true)` wrappers: `PostgresFoundationIntegrationTest`: 4, `AuthRbacIntegrationTest`: 2, `InventoryIntegrationTest`: 1 — Docker Desktop daemon is not running on the host).
- **Windows Go Agent (`go1.27.5 windows/amd64`)**: `go vet ./...` PASS, `go test -v ./...` **10/10 PASS** (including `TestPhase7EnrollmentRetryIdempotencyAndRevocationOverTLS`).
- **Linux Go Agent (`Ubuntu-24.04-PCWatch` WSL2, `go1.27.5 linux/amd64`)**: `go vet ./...` PASS, `go test -v ./...` **5/5 PASS**.
- **Cross-Compilation**: `windows/amd64`, `linux/amd64`, `linux/arm64` builds all **PASS**.

---

## 15. End-to-End Test Evidence
- `ExternalPostgresPhase7VerificationTest.fullEnrollmentPendingLinkHeartbeatIdempotencyBackfillRotationAndRevocationFlow` verified end-to-end against PostgreSQL 18.4:
  - PC creation -> enrollment token issuance -> agent enrollment (`PENDING_LINK`, `pcId = null`) -> duplicate `installationId` `409 Conflict` -> concurrent 2-thread duplicate heartbeat submission (`200 OK`, single `pc_heartbeat` row) -> modified payload with same key (`409 Conflict`) -> `/admin/agents/pending-links` -> explicit `/admin/agents/{id}/link` + atomic `pc_heartbeat.pc_id` backfill -> `/agent/rotate-token` (old token `401`, new token `200`) -> `/admin/agents/{id}/revoke` (subsequent heartbeat `401`) -> `AuditService.verifyChain().valid() == true`.
- `TestPhase7EnrollmentRetryIdempotencyAndRevocationOverTLS` verified the Go agent over real `httptest.NewTLSServer` HTTPS with PEM CA pinning, DPAPI/`0600` credential reload, persisted `HeartbeatQueue` reload, and backoff with jitter.

---

## 16. Performance Measurements
- `ExternalPostgresPhase7VerificationTest.benchmark2000HeartbeatBurstWith64ConcurrentThreads` against real PostgreSQL 18.4:
  - **2,000 authenticated heartbeats** across **64 concurrent threads** (including `pc_heartbeat_dedup`, partitioned `pc_heartbeat` insert, `pc_agent` update, and `app_audit_log` hash-chain insert):
  - **Elapsed**: `2,198 ms` (`2.198 s`)
  - **Measured Throughput**: **`909.92 req/s`** (exceeding the `33.3 req/s` average target for 2,000 endpoints at 60s intervals by **>27x**).

---

## 17. Known Limitations
- Docker Desktop daemon was not running on the Windows host (`npipe:////./pipe/dockerDesktopLinuxEngine` unavailable), so the 7 Testcontainers wrapper tests remain skipped; all equivalent PostgreSQL 18.4 scenarios were executed and passed via `ExternalPostgresVerificationTest` and `ExternalPostgresPhase7VerificationTest`.

---

## 18. Deviations from Approved Architecture
- None. All Phase 1 architecture, security, database, API, and monitoring-only roadmap boundaries were preserved.

---

## 19. Final Disposition
**PASS WITH QUALIFICATIONS** (all Phase 7 backend, PostgreSQL 18.4, Windows Go agent, Linux Go agent, E2E, and 2,000-heartbeat burst tests passed; qualified solely by the 7 skipped Docker-only Testcontainers wrappers when Docker Desktop is stopped).

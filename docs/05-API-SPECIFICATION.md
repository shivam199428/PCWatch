# 05 — REST API Specification

## 1. API Design Conventions

- **Base URL**: `https://<pcwatch-host>/api/v1`
- **API Separation**:
  - **Admin & UI APIs**: `/api/v1/admin/*`, `/api/v1/auth/*` (JWT Access Token + HttpOnly `SameSite=Strict` Refresh Cookie + RBAC + Department-level scoping).
  - **Agent APIs**: `/api/v1/agent/*` (Enrollment Token for `/enroll`; Agent Bearer Token for operational calls—**backend resolves `agentId` and `pcId` strictly from the authenticated token hash, never trusting `X-Agent-Id` independently**).
- **Error Format**: **RFC 9457** `ProblemDetail` (native in Spring Boot 4.x / Spring Framework 7.1).

---

## 2. Authentication, Refresh Rotation & User APIs

| Method & Endpoint | Auth | Purpose |
|---|---|---|
| `POST /api/v1/auth/login` | Public (Rate-limited) | Authenticates user, returns JWT `accessToken` (15m) + sets `HttpOnly; Secure; SameSite=Strict` refresh cookie. |
| `POST /api/v1/auth/refresh` | Refresh Cookie + CSRF Header | Rotates refresh token; if a rotated/revoked token is reused, **revokes the entire `family_id`** and returns `401`. |
| `POST /api/v1/auth/logout` | Authenticated | Revokes current refresh token family. |
| `POST /api/v1/auth/reauthenticate` | Authenticated | Step-up MFA (**password + TOTP**) returning a 5-minute `X-Elevation-Token` for remote power commands. |
| `GET/POST/PATCH /api/v1/admin/users` | `SUPER_ADMIN` | User & role CRUD (`SUPER_ADMIN`, `IT_ADMIN`, `MONITORING_OPERATOR`, `DEPARTMENT_ADMIN`, `AUDITOR`). |

---

## 3. PC Inventory & Excel Import APIs

- `GET /api/v1/admin/pcs`: Paginated inventory + live status (`pc_status_current`). `DEPARTMENT_ADMIN` queries are automatically scoped by `user.departmentId`.
- `POST /api/v1/admin/pcs` & `PATCH /api/v1/admin/pcs/{pcId}`: Manual registration and editing.
- `POST /api/v1/admin/pcs/import/preview`: Accepts `.xlsx`/`.csv` + optional `columnMapping` JSON; validates IPv4 syntax, detects duplicate IPs/hostnames, returns preview without committing.
- `POST /api/v1/admin/pcs/import/commit`: Commits previewed import (`SKIP` or `UPDATE_METADATA`), recording `pc_import_history`.

---

## 4. Agent Enrollment, `PENDING_LINK` & Management (Admin APIs)

- `POST /api/v1/admin/enrollments`: Generates short-lived enrollment token (`targetPcId` optional for strict 1:1 PC binding, `maxUses`, `expiresInHours`).
- `GET /api/v1/admin/agents/pending-links`: Lists `PENDING_LINK` agents (ambiguous hostname/MAC matches) for explicit admin linking.
- `POST /api/v1/admin/agents/{agentId}/link`: Links a `PENDING_LINK` agent to a specific `pcId` (or approves creating a new `pc_master` record) and atomically backfills `pc_heartbeat.pc_id` for that `agent_id`.
- `POST /api/v1/admin/agents/{agentId}/rotate-token` & `POST /api/v1/admin/agents/{agentId}/revoke`: Rotates or revokes agent credentials.

---

## 5. Agent-Facing APIs (`/api/v1/agent/*`)

### `POST /api/v1/agent/enroll`
- **Auth**: Enrollment Token (`Authorization: Bearer pcw_enr_...`)
- **Behavior**:
  - If token has `targetPcId`, binds directly to that PC (marking any prior active agent on that PC as `REPLACED`).
  - If hostname/MAC collides with an unlinked `pc_master` record, sets `enrollment_status = 'PENDING_LINK'` (`pcId = null`) until admin links it.
- **Response (201 — Linked `ACTIVE` Agent)**:
```json
{
  "pcId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
  "agentId": "3f2504e0-4f89-11d3-9a0c-0305e82c3301",
  "agentToken": "pcw_agt_...",
  "enrollmentStatus": "ACTIVE",
  "minSupportedVersion": "1.0.0",
  "trustedCommandKeys": [
    { "keyId": "k-2026-01", "keyPurpose": "COMMAND_SIGNING", "publicKey": "base64-ed25519-pub", "status": "ACTIVE" }
  ],
  "config": { "heartbeatIntervalSec": 60, "fastPollIntervalSec": 15, "metricsEnabled": true }
}
```
- **Response (201 — Unresolved `PENDING_LINK` Agent)**:
```json
{
  "pcId": null,
  "agentId": "9a7b3c10-1122-4455-8899-aabbccddeeff",
  "agentToken": "pcw_agt_...",
  "enrollmentStatus": "PENDING_LINK",
  "minSupportedVersion": "1.0.0",
  "trustedCommandKeys": [
    { "keyId": "k-2026-01", "keyPurpose": "COMMAND_SIGNING", "publicKey": "base64-ed25519-pub", "status": "ACTIVE" }
  ],
  "config": { "heartbeatIntervalSec": 60, "fastPollIntervalSec": 15, "metricsEnabled": true }
}
```

### `POST /api/v1/agent/heartbeat`
- **Auth**: Agent Bearer Token (`pcw_agt_...`). Allowed for both `ACTIVE` and `PENDING_LINK` agents (`PENDING_LINK` telemetry is stored with `agent_id` and `pc_id = null`, and receives no power commands).
- **Request**:
```json
{
  "heartbeatIdempotencyKey": "550e8400-e29b-41d4-a716-446655440000",
  "agentTimestamp": "2026-12-18T10:35:00Z",
  "agentVersion": "1.0.0",
  "ipAddress": "10.208.45.42",
  "bootTime": "2026-12-18T08:45:12Z",
  "uptimeSec": 6588,
  "cpuPercent": 14.2,
  "ramPercent": 58.6,
  "diskPercent": 41.0,
  "activeSessionsCount": 1,
  "powerEvents": []
}
```
- **Idempotency & Conflict-Resolution Algorithm**:
  1. Compute `incomingHash = SHA-256(UTF-8(JCS({ agentTimestamp, agentVersion, ipAddress, bootTime, uptimeSec, cpuPercent, ramPercent, diskPercent, activeSessionsCount, powerEvents })))` (excluding transport headers/retry metadata).
  2. Within a single DB transaction, execute `INSERT INTO pc_heartbeat_dedup (agent_id, heartbeat_idempotency_key, request_hash) VALUES (?, ?, ?) ON CONFLICT (agent_id, heartbeat_idempotency_key) DO NOTHING` (PostgreSQL blocks concurrent same-key transactions until the first commits or rolls back).
  3. If 1 row inserted: insert `pc_heartbeat`, process `pc_power_events` (`ON CONFLICT DO NOTHING`), update `pc_status_current`, commit, and return `200 OK`.
  4. If 0 rows inserted (conflict): `SELECT request_hash FROM pc_heartbeat_dedup WHERE agent_id = ? AND heartbeat_idempotency_key = ?`.
     - **Stored hash == `incomingHash`**: Return `200 OK` idempotently (with current config, `trustedCommandKeys`, `pendingCommands`, `cancelledCommandIds`) without inserting duplicate telemetry or power events.
     - **Stored hash != `incomingHash`**: Return **`409 Conflict`** (RFC 9457 ProblemDetail).
  5. **Rollback safety**: Any failure in step 3 rolls back `pc_heartbeat_dedup`, permitting a legitimate retry.
- **Response (200)**: Includes `serverTime`, `trustedCommandKeys`, `config`, `pendingCommands`, `cancelledCommandIds`.

### `POST /api/v1/agent/commands/{commandId}/ack`
- **Auth**: Agent Bearer Token
- **Behavior**: Atomically transitions `DELIVERED` -> `ACKNOWLEDGED` (or `PENDING` -> `ACKNOWLEDGED` if delivered via fast-poll race). If already `ACKNOWLEDGED` (duplicate ACK), returns `200 OK` idempotently. If `CANCELLED` or `EXPIRED`, returns `409 Conflict` with `{ "status": "CANCELLED" }`.

### `POST /api/v1/agent/commands/{commandId}/authorize-execution`
- **Auth**: Agent Bearer Token
- **Purpose**: **Mandatory for scheduled commands (`scheduledFor != null`)** immediately prior to entering the grace-period countdown (within `[scheduledFor - 30s, expiresAt]`).
- **Sufficient Countdown Lifetime Check, Atomic Issuance & Idempotent Retry**:
  - Let `requiredLifetime = max(90s, gracePeriodSec + 60s)` using UTC server time (`now()`).
  - Verifies command is `ACKNOWLEDGED` (not `CANCELLED` or `EXPIRED`), target PC is not excluded, and **sufficient command lifetime remains**: `now() + requiredLifetime <= command.expiresAt` (inclusive boundary).
  - **Insufficient Lifetime**: If `command.expiresAt < now() + requiredLifetime`, the backend **rejects authorization without transitioning to `AUTHORIZED`**, atomically transitions `ACKNOWLEDGED -> EXPIRED` (`WHERE status = 'ACKNOWLEDGED'`), appends `pc_command_audit`, and returns **`410 Gone`** (`COMMAND_EXPIRED_INSUFFICIENT_COUNTDOWN_WINDOW`).
  - **Sufficient Lifetime**: Sets `executionAuthExpiresAt = now() + requiredLifetime` (guaranteed `<= command.expiresAt` and `>= gracePeriodSec + 60s`), transitions `ACKNOWLEDGED -> AUTHORIZED` atomically, and signs the RFC 8785 JCS canonical JSON of `{ agentId, commandId, executionAuthExpiresAt, executionAuthNonce, keyId, operation, pcId }` with Ed25519.
  - **Idempotent Retry (Lost Response)**: If `status == 'AUTHORIZED'` and `now() < execution_auth_expires_at`, returns the **exact same** `executionAuthNonce`, `executionAuthExpiresAt`, and `executionAuthSignature`—never silently extending expiration or minting a second authorization.
  - If `CANCELLED`, `EXPIRED`, or past `execution_auth_expires_at`, returns `410 Gone` / `409 Conflict` and the agent aborts.

### `POST /api/v1/agent/commands/{commandId}/result`
- **Auth**: Agent Bearer Token
- **Atomic Execution Gate & Lost-Response Retry (Two Distinct Paths)**:
  - **Path 1 — Scheduled Commands (`AUTHORIZED -> EXECUTING`)**: Request includes `executionAuthNonce`. Backend atomically updates `WHERE command_id = ? AND agent_id = ? AND status = 'AUTHORIZED' AND execution_auth_nonce = ? AND execution_auth_expires_at > now()`, setting `status = 'EXECUTING'` and `execution_auth_consumed_at = now()`.
    - *Lost-Response Retry*: If `status == 'EXECUTING'` and `execution_auth_nonce` matches for the same authenticated `agentId` and `commandId`, returns **`200 OK`** idempotently without consuming another authorization. Mismatched agent/command/nonce is rejected (`403`/`409`). If `CANCELLED` committed first, returns **`409 Conflict` (`CANCELLED`)**.
  - **Path 2 — Immediate Commands (`ACKNOWLEDGED -> EXECUTING`)**: Request includes `executionGateIdempotencyKey` (UUIDv4 generated and persisted locally by the agent before calling `/result`). Backend atomically updates `WHERE command_id = ? AND agent_id = ? AND status = 'ACKNOWLEDGED' AND execution_gate_key IS NULL AND expires_at > now()` (using authoritative DB/server UTC clock), setting `status = 'EXECUTING'` and `execution_gate_key = ?`.
    - *If 0 rows updated, inspect current state atomically*:
      - *Lost-Response Retry*: If `status == 'EXECUTING'` and `execution_gate_key` matches for the same authenticated `agentId` and `commandId`, returns **`200 OK`** idempotently (even if `expires_at` has subsequently passed).
      - *Cancellation Race*: If `status == 'CANCELLED'`, returns **`409 Conflict` (`CANCELLED`)**—a concurrent cancellation is never overwritten by `EXPIRED` or `EXECUTING`.
      - *Expired Command*: If `status == 'ACKNOWLEDGED'` and `expires_at <= now()`, atomically transitions `ACKNOWLEDGED -> EXPIRED` (`WHERE command_id = ? AND status = 'ACKNOWLEDGED' AND expires_at <= now()`), appends `pc_command_audit`, and returns **`410 Gone` (`COMMAND_EXPIRED`)** without entering `EXECUTING`.
      - *Mismatched Gate Key / Already Expired*: Mismatched `execution_gate_key` returns **`409 Conflict`**; already `EXPIRED` returns **`410 Gone`**.
  - **Other Accepted Transitions**: `EXECUTING -> SUCCESS | FAILED | OUTCOME_UNKNOWN`; `ACKNOWLEDGED | AUTHORIZED -> CANCELLED | EXPIRED`. Duplicate identical terminal results return `200 OK` idempotently; invalid out-of-order transitions return `409 Conflict`.

---

## 6. Remote Power Management APIs (Admin)

### `POST /api/v1/admin/commands/power`
- **Auth**: `EXECUTE_SHUTDOWN` / `EXECUTE_RESTART` (`SUPER_ADMIN`, `IT_ADMIN`) + `X-Elevation-Token` (Password + TOTP)
- **Request**:
```json
{
  "pcIds": ["uuid-1", "uuid-2"],
  "operation": "SHUTDOWN",
  "gracePeriodSec": 60,
  "scheduledFor": null,
  "reason": "End-of-day energy saving",
  "idempotencyKey": "client-batch-uuid-v4"
}
```
- **User-Scoped Idempotency & Hash Validation**:
  - `requestHash = SHA256(canonical(sorted pcIds, operation, gracePeriodSec, scheduledFor, reason))`.
  - Unique key `(requestedBy, idempotencyKey)` in `pc_command_batch`:
    - **Same user + same key + same `requestHash`**: Returns `200 OK` reconstructing the exact original `batchId`, `excludedTargets`, and `commands`.
    - **Same user + same key + different `requestHash`**: Returns **`409 Conflict`** (RFC 9457 ProblemDetail).
- **Response (202 Accepted on first creation)**:
```json
{
  "batchId": "uuid",
  "totalRequested": 2,
  "acceptedCount": 1,
  "excludedTargets": [
    { "pcId": "uuid-2", "hostname": "SRV-PRINT-01", "reason": "EXCLUDED_FROM_POWER_MGMT" }
  ],
  "commands": [
    { "pcId": "uuid-1", "commandId": "cmd-uuid", "status": "PENDING" }
  ]
}
```

### `POST /api/v1/admin/commands/{commandId}/cancel` & `POST /api/v1/admin/command-batches/{batchId}/cancel`
- Atomically cancels `CREATED`, `PENDING`, `DELIVERED`, `ACKNOWLEDGED`, or `AUTHORIZED` commands (including commands currently in grace-period countdown). Commands already `EXECUTING` or terminal return `409 Conflict`.

---

## 7. Dashboard, Ping, Analytics, Reports & Audit APIs

| Method & Endpoint | Auth | Purpose |
|---|---|---|
| `GET /api/v1/admin/dashboard/summary` | `VIEW_MONITORING` | 9 KPI summary cards (dept-scoped for `DEPARTMENT_ADMIN`). |
| `GET /api/v1/admin/pcs/{pcId}/telemetry` | `VIEW_MONITORING` | Time-series metrics & ping `network_status` history. |
| `POST /api/v1/admin/pcs/{pcId}/ping-now` | `VIEW_MONITORING` | Triggers immediate async ICMP probe. |
| `GET/POST/PUT /api/v1/admin/schedules` | `MANAGE_SCHEDULES` | Office hours, holidays, maintenance windows. |
| `GET /api/v1/admin/reports/after-hours` | `VIEW_REPORTS` | Overnight, weekend, holiday duration (`JSON|CSV|XLSX`). |
| `GET /api/v1/admin/reports/availability` | `VIEW_REPORTS` | Uptime, agent availability, ping reachability. |
| `GET /api/v1/admin/audit-logs` | `VIEW_AUDIT_LOGS` | Filterable hash-chained audit logs + chain integrity verification status. |

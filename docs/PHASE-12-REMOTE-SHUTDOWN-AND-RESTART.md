# PCWatch — Phase 12: Remote Shutdown & Restart Implementation Report

**Disposition:** PASS  
**Date:** 2026-12-22  
**Scope:** Phase 12 (Remote Shutdown & Restart — Backend, Database `V8`, Windows & Linux Go Agents, React UI)

---

## 1. Executive Summary

Phase 12 implements end-to-end, security-hardened remote `SHUTDOWN` and `RESTART` capabilities across the PCWatch PostgreSQL database (`V8__remote_power_commands.sql`), Spring Boot 4.2.1 backend (`com.pcwatch.backend.command`), Go 1.27.5 Windows and Linux endpoint agents (`pcwatch-agent` + `pcwatch-notifier`), and React 19 frontend. All Phase 12 unit, integration, cross-platform build, and UI verification suites pass without any destructive operations on the development host.

---

## 2. Database Migration (`V8__remote_power_commands.sql`)

- **`pc_command_batch`**: Tracks bulk/single power command batches with `UNIQUE (requested_by, idempotency_key)`, SHA-256 `request_hash`, `excluded_targets` JSONB, and `operation IN ('SHUTDOWN', 'RESTART')`.
- **`pc_command`**: Stores Ed25519-signed command payloads, `grace_period_sec`, `scheduled_for`, `expires_at`, `nonce`, `key_id`, `execution_gate_key` (`UUID UNIQUE`), `execution_auth_nonce` (`VARCHAR(64) UNIQUE`), `execution_auth_expires_at`, `execution_auth_signature`, and lifecycle status (`CREATED`, `PENDING`, `DELIVERED`, `ACKNOWLEDGED`, `AUTHORIZED`, `EXECUTING`, `SUCCESS`, `FAILED`, `EXPIRED`, `CANCELLED`, `OUTCOME_UNKNOWN`).
- **`pc_command_audit`**: Append-only hash-chained audit table (`SELECT, INSERT` only for `pcwatch_app`; no `UPDATE`/`DELETE`) linked to `audit_chain_head` (`'COMMAND_AUDIT'`).
- **`pc_maintenance_window`**: Optional department/location/global maintenance windows for power-management enforcement.
- **`system_config` defaults**: `command.max_bulk_targets` (`250`), `command.rate_limit_per_minute` (`10`), `command.default_expiry_minutes` (`60`), `command.scheduled_expiry_grace_minutes` (`15`), `command.require_maintenance_window` (`false`).

---

## 3. Backend Implementation (`com.pcwatch.backend.command` & `AuditService`)

- **Ed25519 Signing & Key Management** ([CommandSigningService.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/command/CommandSigningService.java)):
  - Loads Ed25519 private keys from a PKCS#12 keystore (`pcwatch.command.signing-keystore-path` / `signing-keystore-password`) in production (failing closed if absent in `prod`), or generates an ephemeral in-memory keypair in non-prod environments. Private keys are never stored in PostgreSQL, config files, source control, or frontend bundles.
  - Registers only raw 32-byte Base64 Ed25519 public keys in `pc_signing_key_metadata` (`ACTIVE`, `VERIFY_ONLY`, `REVOKED`). Supports key rotation and revocation via `AdminCommandController`.
  - Signs command payloads and scheduled execution authorizations over RFC 8785 JCS canonical JSON.
- **MFA Step-Up, RBAC, Rate Limits & Exclusions** ([CommandService.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/command/CommandService.java)):
  - Enforces `PERM_EXECUTE_SHUTDOWN` / `PERM_EXECUTE_RESTART`, department isolation (`DepartmentAccessGuard`), and `X-Elevation-Token` validation (`JwtService.parseAndValidateElevationToken`, returning `403 MFA_ELEVATION_REQUIRED` when missing/invalid).
  - Enforces bulk target cap (`250` default), per-user rate limit (`10` batches/min, returning `429 RATE_LIMIT_EXCEEDED`), user-scoped idempotency (`200 OK` on identical replay, `409 Conflict` on `request_hash` mismatch), `is_excluded_from_power_mgmt`, active agent presence, and optional maintenance windows.
- **Execution Gates, Cancellation & Expiry** ([AgentCommandController.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/command/AgentCommandController.java), [CommandExpiryScheduler.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/command/CommandExpiryScheduler.java)):
  - `POST /api/v1/agent/commands/{commandId}/ack` transitions `PENDING`/`DELIVERED` → `ACKNOWLEDGED` idempotently.
  - `POST /api/v1/agent/commands/{commandId}/authorize-execution` verifies `now() + max(90s, gracePeriodSec + 60s) <= command.expiresAt` (inclusive), returning `410 COMMAND_EXPIRED_INSUFFICIENT_COUNTDOWN_WINDOW` if insufficient, or issuing an Ed25519-signed single-use authorization (`AUTHORIZED`) with idempotent retry while unexpired.
  - `POST /api/v1/agent/commands/{commandId}/result` enforces atomic `EXECUTING` gates for both scheduled (`executionAuthNonce`) and immediate (`executionGateIdempotencyKey` + `expires_at > now()`) commands, preserving lost-response `200 OK` retries and `409 CANCELLED` race safety.
  - `AgentHeartbeatService` delivers `pendingCommands` & `cancelledCommandIds` and reconciles `OUTCOME_UNKNOWN` commands when subsequent `bootTime` advances past execution.
- **Hash-Chained `COMMAND_AUDIT`** ([AuditService.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/audit/AuditService.java)):
  - Records every transition to `pc_command_audit` using RFC 8785 JCS canonical JSON + SHA-256 over UTC microsecond timestamps and verifies integrity via `verifyCommandChain()`.

---

## 4. Go Endpoint Agents (Windows & Linux)

- **Ed25519 + RFC 8785 JCS Verification & Replay Cache** ([jcs.go](file:///D:/StatusMonitor/pcwatch-agent/internal/crypto/jcs.go), [ed25519.go](file:///D:/StatusMonitor/pcwatch-agent/internal/crypto/ed25519.go)):
  - Verifies `keyId` (`ACTIVE` or `VERIFY_ONLY`; `REVOKED` rejected), Ed25519 signatures, `agentId`/`pcId` bindings, expiry, and persisted `ReplayCache` for both command payloads and scheduled execution authorizations.
- **Durable Two-Stage OS Invocation & Crash Recovery** ([manager.go](file:///D:/StatusMonitor/pcwatch-agent/internal/commands/manager.go)):
  - Persists `executionGateIdempotencyKey` / `executionAuthNonce` before requesting `EXECUTING` and waits for HTTP `200 OK`.
  - Persists `OS_INVOCATION_STARTED` (via `FlushFileBuffers` + `MoveFileExW` on Windows; `fsync` + atomic rename + dir `fsync` on Linux) before invoking `PowerExecutor`, then `OS_INVOKED` on success.
  - On startup after crash/restart (`ReconcileOnStartup`), **never** blindly re-invokes OS shutdown/restart; reconciles via `bootTime` comparison to `SUCCESS` or `OUTCOME_UNKNOWN`.
- **Native Platform Executors & Session-0 / Linux Notifications**:
  - Windows ([power_windows.go](file:///D:/StatusMonitor/pcwatch-agent/internal/executor/power_windows.go), [notify_windows.go](file:///D:/StatusMonitor/pcwatch-agent/internal/notify/notify_windows.go), [pcwatch-notifier](file:///D:/StatusMonitor/pcwatch-agent/cmd/pcwatch-notifier/main.go)): Dynamic `SeShutdownPrivilege` + `InitiateSystemShutdownExW`; Session-0 named pipe `\\.\pipe\PCWatchNotify-<SessionId>` with explicit DACL + `WTSQueryUserToken` + `CreateProcessAsUserW` launching `pcwatch-notifier.exe` (which verifies pipe server SID is `NT AUTHORITY\SYSTEM`), with non-blocking `WTSSendMessageW` fallback.
  - Linux ([power_linux.go](file:///D:/StatusMonitor/pcwatch-agent/internal/executor/power_linux.go), [notify_linux.go](file:///D:/StatusMonitor/pcwatch-agent/internal/notify/notify_linux.go), [50-pcwatch.rules](file:///D:/StatusMonitor/pcwatch-agent/deploy/linux/50-pcwatch.rules)): `systemctl poweroff/reboot --no-wall` over D-Bus authorized by `polkit` (`subject.user === "pcwatch"`), plus `wall`/`notify-send`.

---

## 5. React 19 Frontend

- **[PowerActionModal.tsx](file:///D:/StatusMonitor/frontend/src/components/power/PowerActionModal.tsx)**: Confirmation modal for single & bulk `SHUTDOWN`/`RESTART` with immediate vs scheduled mode, grace period, exclusion warnings, confirmation checkbox, and MFA step-up (`api.reauthenticate` → `X-Elevation-Token`).
- **[PowerCommandsPage.tsx](file:///D:/StatusMonitor/frontend/src/pages/PowerCommandsPage.tsx)**: Batch progress view, per-PC command status table with `OUTCOME_UNKNOWN` presentation, cancellation actions, `COMMAND_AUDIT` chain viewer, signing key metadata/rotation, and maintenance windows.
- **Integration**: Wired into [AppShell.tsx](file:///D:/StatusMonitor/frontend/src/components/layout/AppShell.tsx), [App.tsx](file:///D:/StatusMonitor/frontend/src/App.tsx), [PcDetailsDrawer.tsx](file:///D:/StatusMonitor/frontend/src/components/pc/PcDetailsDrawer.tsx) (single-PC Shutdown/Restart), and [EndpointsPage.tsx](file:///D:/StatusMonitor/frontend/src/pages/EndpointsPage.tsx) (bulk selection toolbar).

---

## 6. Verification Results

| Component | Command | Observed Result |
|---|---|---|
| Backend Unit & PG Integration | `mvn test "-Dtest=CommandSigningAndAuditUnitTest,RemotePowerCommandIntegrationTest"` | **3 run, 0 failed, 0 errors, 0 skipped** (Testcontainers `postgres:16-alpine`, Flyway `V1`–`V8` applied) |
| Windows Go Agent Tests | `go test -v ./...` (`go1.27.5 windows/amd64`) | **13/13 passed** (mocked `PowerExecutor`, crash recovery, replay & signature checks) |
| Linux Go Agent Tests (WSL2 `Ubuntu-24.04-PCWatch`) | `/usr/local/go/bin/go test -v ./tests` (`go1.27.5 linux/amd64`) | **8/8 passed** |
| Go Cross-Builds | `windows/amd64` (`pcwatch-agent.exe`, `pcwatch-notifier.exe`), `linux/amd64`, `linux/arm64` | **4/4 binaries built cleanly** |
| Frontend Tests, Typecheck & Build | `npx vitest run ; npx tsc -b ; npm run build` | **7/7 Vitest passed, `tsc -b` 0 errors, `vite build` succeeded** |

---

## 7. Corrective Verification & Acceptance Pass

### 7.1 Issues Investigated & Corrections Made

1. **`PostgresFoundationIntegrationTest.actuatorHealthAndSystemInfoReturnOk` Failure**:
   - **Root Cause**: Pre-existing Phase 2 test asserted unauthenticated `200 OK` and `configEntriesCount == 7` on `GET /api/v1/system/info`. Phase 3 (`SecurityConfig`) intentionally secured `/api/v1/**` (returning `401 Unauthorized` without a Bearer token), and later migrations (`V4`, `V7`, `V8`) seeded additional `system_config` rows. Because Docker was unavailable during Phases 3–11, the `@Testcontainers(disabledWithoutDocker = true)` test was skipped until Docker was enabled.
   - **Correction**: Kept authentication strict (`401` when unauthenticated) and updated `PostgresFoundationIntegrationTest` to assert `/actuator/health` (`200 UP`), unauthenticated `/api/v1/system/info` (`401`), and authenticated `/api/v1/system/info` (`200`, `configEntriesCount >= 7`).
2. **Maintenance-Window Revalidation & Frontend Notice**:
   - **Backend**: Updated `CommandService.authorizeScheduledExecution(...)` to revalidate `command.require_maintenance_window` at the scheduled execution authorization gate, cancelling commands (`ACKNOWLEDGED -> CANCELLED`) if a maintenance-window policy change made them ineligible before execution.
   - **Frontend**: Updated `PowerActionModal.tsx` to query `api.listMaintenanceWindows()` and display an explicit warning banner when the target execution time falls outside configured enabled maintenance windows.
   - **Default Policy (`command.require_maintenance_window = false`)**: Intentional configurable default allowing authorized `SUPER_ADMIN`/`IT_ADMIN` operations at any time unless explicitly enabled (`true`) in `system_config`. Endpoint exclusions (`is_excluded_from_power_mgmt`) are never bypassed regardless of this setting.
3. **OS API Acceptance vs. Shutdown Completion Semantics**:
   - Updated `pcwatch-agent/internal/commands/manager.go` post-`OS_INVOKED` result message to `"OS <OP> API accepted (OS_INVOKED); awaiting OS completion"` so OS API success is not misinterpreted as proof that shutdown/reboot has already completed.

### 7.2 Complete Command Lifecycle & Transition Matrix

| From State | To State | Actor / Trigger | Notes |
|---|---|---|---|
| *(New)* | `CREATED` | `USER` (`CommandService.createPowerCommandBatch`) | Ed25519 signed over RFC 8785 JCS |
| `CREATED` | `PENDING` | `SYSTEM` | Queued for agent delivery |
| `PENDING` | `DELIVERED` | `SYSTEM` | Delivered via heartbeat or `/pending` |
| `PENDING` / `DELIVERED` | `ACKNOWLEDGED` | `AGENT` (`/ack`) | Idempotent on duplicate ACK |
| `ACKNOWLEDGED` | `AUTHORIZED` | `AGENT` (`/authorize-execution`) | Scheduled only; checks `now() + max(90s, gracePeriodSec + 60s) <= expiresAt`, exclusions, maintenance window |
| `ACKNOWLEDGED` | `EXECUTING` | `AGENT` (`/result`) | Immediate execution gate (`executionGateIdempotencyKey` + `expires_at > now()`) |
| `AUTHORIZED` | `EXECUTING` | `AGENT` (`/result`) | Scheduled single-use execution gate (`executionAuthNonce` + `execution_auth_expires_at > now()`) |
| `EXECUTING` | `SUCCESS` / `FAILED` / `OUTCOME_UNKNOWN` | `AGENT` (`/result`) | `EXECUTING` cannot be cancelled; `OS_INVOCATION_STARTED` → OS API → `OS_INVOKED` |
| `OUTCOME_UNKNOWN` | `SUCCESS` / `FAILED` | `AGENT` / `SYSTEM` | Reconciled on next boot via `bootTime` |
| `PENDING` / `DELIVERED` / `ACKNOWLEDGED` / `AUTHORIZED` | `CANCELLED` | `USER` / `SYSTEM` | Atomic cancel; wins race before `EXECUTING` |
| `PENDING` / `DELIVERED` / `ACKNOWLEDGED` / `AUTHORIZED` | `EXPIRED` | `SYSTEM` | `CommandExpiryScheduler` or gate expiry check |

### 7.3 Final Regression & PostgreSQL 18.4 Evidence

| Suite / Check | Exact Command | Exact Observed Result |
|---|---|---|
| **PostgreSQL 18.4 Fresh V1–V8 & Phase 12 IT** | `pg_ctl -D <scratch>/pg18_p12 -o "-p 5433" start` + `mvn test "-Dtest=RemotePowerCommandPg18IntegrationTest" "-Dpcwatch.pg18.url=jdbc:postgresql://127.0.0.1:5433/pcwatch_p12" ...` | **1 run, 0 failed, 0 errors, 0 skipped** (PostgreSQL **18.4**; Flyway V1–V8 applied cleanly; `pcwatch_app` `UPDATE`/`DELETE` on `pc_command_audit` denied) |
| **Full Backend Regression** | `mvn test` (Docker Testcontainers `postgres:16-alpine`) | **55 run, 0 failed, 0 errors, 15 skipped** (opt-in `LocalPostgresIntegrationTest` / `RemotePowerCommandPg18IntegrationTest`) |
| **Windows Go Agent Tests** | `go test -v ./...` (`go1.27.5 windows/amd64`) | **13/13 passed** (mocked `PowerExecutor`) |
| **Linux Go Agent Tests (WSL2)** | `wsl -d Ubuntu-24.04-PCWatch -- bash -lc "cd /mnt/d/StatusMonitor/pcwatch-agent && /usr/local/go/bin/go test -v ./tests"` | **8/8 passed** (`go1.27.5 linux/amd64`) |
| **Go Cross-Builds** | `go build -trimpath -ldflags="-s -w"` for `windows/amd64` (`pcwatch-agent.exe`, `pcwatch-notifier.exe`), `linux/amd64`, `linux/arm64` | **4/4 binaries built cleanly** |
| **Frontend Vitest, Typecheck & Build** | `npx vitest run ; npx tsc -b ; npm run build` | **7/7 Vitest passed, `tsc -b` 0 errors, `vite build` succeeded** |

### 7.4 Mocked Tests vs. Manual Disposable VM Verification Procedures

- **Automated Tests (Non-Destructive)**: All unit and integration tests inject `mockPowerExecutor` so the development host, Windows workstation, and WSL2 environment are never shut down or rebooted.
- **Disposable Windows VM Manual Verification**:
  1. Install `pcwatch-agent.exe` and `pcwatch-notifier.exe` into `C:\ProgramData\PCWatch\` and register `PCWatchAgent` under `LocalSystem` (`sc.exe create PCWatchAgent ... obj= LocalSystem`).
  2. Verify `SeShutdownPrivilege` acquisition and `InitiateSystemShutdownExW` execution via an enrolled test command (confirming VM reboots/shuts down and reconciles on boot).
  3. Verify `\\.\pipe\PCWatchNotify-<SessionId>` DACL (`icacls` / Process Explorer) grants `GENERIC_READ` only to the active session user SID and `GENERIC_ALL` to `SYSTEM`, and `pcwatch-notifier.exe` verifies pipe server SID == `NT AUTHORITY\SYSTEM`.
  4. Test with no logged-in user (service proceeds after grace period without blocking) and with multiple active sessions (each session receives its own scoped pipe/notifier or `WTSSendMessageW` fallback).
  5. Test native error handling (e.g., invalid/denied privilege under a restricted custom account reports `FAILED` without crashing).
- **Disposable Linux VM Manual Verification**:
  1. Install `pcwatch-agent` binary, create restricted `pcwatch` system user (`--system --no-create-home --shell /usr/sbin/nologin`), install `/etc/polkit-1/rules.d/50-pcwatch.rules`, and start `pcwatch-agent.service` (`User=pcwatch`, `NoNewPrivileges=yes`).
  2. Verify `systemctl status pcwatch-agent` shows `pcwatch` user.
  3. Verify `sudo -u pcwatch systemctl poweroff` / `reboot` (or D-Bus call) is authorized by `polkit`, while unrelated privileged actions (e.g., `systemctl stop ssh`, `cat /etc/shadow`, `pkexec`) remain denied.
  4. Trigger an enrolled test restart command and confirm clean reboot and post-boot heartbeat reconciliation.

### 7.5 Remaining Limitations

- Live destructive OS shutdown/reboot (`InitiateSystemShutdownExW` / `systemctl poweroff`) and Session-0 `pcwatch-notifier.exe` desktop rendering are verified via code inspection and mocked executors on the development host; end-to-end physical/VM reboot verification awaits execution on disposable Windows and Linux VMs using the procedures in Section 7.4.


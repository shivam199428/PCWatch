# 11 — Testing Strategy

## 1. Testing Pyramid & Environments

- **Unit Tests**: JUnit 5 + Mockito (Java 21 / Spring Boot 4.x GA), Go `testing` (Agents), Vitest + React Testing Library (React 19).
- **Integration Tests**: `@SpringBootTest` + **Testcontainers 2.x** (`testcontainers-postgresql`, `testcontainers-junit-jupiter`) with `@ServiceConnection` and Flyway auto-migrations.
- **System / E2E Tests**: Designated Windows 10/11 and Linux test VMs (never run destructive power tests on production PCs).
- **Load & Chaos Testing**: 2,000-agent Go simulator.

---

## 2. Functional & Security Test Matrix

| Test Area | Key Scenarios Verified |
|---|---|
| **Backend & DB** | Flyway migrations under `pcwatch_migrator`; `pcwatch_app` denied `UPDATE`/`DELETE` on `app_audit_log` & `pc_command_audit`; daily UTC partition pre-creation (14d ahead) & aggregation-gated retention (never drops incomplete/unaggregated/future partitions). |
| **Audit Hash Chain** | Concurrent multi-threaded audit inserts serialize cleanly via `audit_chain_head FOR UPDATE`; `pcwatch_app` cannot `UPDATE` `chain_name` or `INSERT`/`DELETE` `audit_chain_head`; rollback leaves zero sequence gaps; integrity verifier detects modified, missing, or reordered rows using identical RFC 8785 JCS + SHA-256 canonicalization. |
| **Auth & RBAC** | Refresh token rotation & reuse detection (revokes family); `DEPARTMENT_ADMIN` cross-dept `403` isolation; TOTP step-up MFA required for power commands. |
| **Inventory & Enrollment** | Configurable Excel mapping; duplicate-IP conflict flagging; `PENDING_LINK` preserves heartbeats & backfills `pc_id` on admin link; `X-Agent-Id` spoofed header ignored. |
| **Heartbeat Idempotency** | Concurrent/retried heartbeats with identical `heartbeatIdempotencyKey` and `request_hash` return `200 OK` with 1 `pc_heartbeat` row; mismatched `request_hash` returns `409 Conflict`; failed DB transaction rolls back `pc_heartbeat_dedup`; 48h pruning respects 24h retry horizon. |
| **ICMP Ping & Status** | 2,000-endpoint cycle under 100% timeout (~62s at concurrency 100); `TIMEOUT` vs `HOST_UNREACHABLE` vs `PROBE_ERROR` vs `ICMP_BLOCKED` (explicit evidence only—repeated `TIMEOUT` + healthy agent stays `TIMEOUT` + `ONLINE`); stale `SLEEPING` 72h expiry. |
| **Remote Power & Edge Cases** | `pc_command_batch` user-scoped idempotency (`200` on matching `request_hash`, `409 Conflict` on mismatched payload); Ed25519 signature, `keyId` rotation/revocation, expiry, and nonce replay rejection; **scheduled command cancelled while offline is blocked by `authorize-execution`**; insufficient countdown lifetime (`command.expiresAt < now() + max(90s, gracePeriodSec + 60s)`) rejects with `410` -> `EXPIRED` without entering `AUTHORIZED`; `AUTHORIZED` retry returns identical nonce/sig/expiry; **immediate command valid at gate time (`expires_at > now()`) enters `EXECUTING`; immediate command expired before gate time (`expires_at <= now()`) rejects with `410` -> `EXPIRED`; cancellation racing with expiry never overwrites `CANCELLED`; lost HTTP response on `EXECUTING` gate retries idempotently for both scheduled (`executionAuthNonce`) and immediate (`executionGateIdempotencyKey`, persisted across restart) commands even after `expires_at` passes**; **backend `EXECUTING` commitment before OS invocation; crash tests across all boundaries (after `EXECUTING` before `OS_INVOCATION_STARTED`, after `OS_INVOCATION_STARTED` before OS invocation, after OS invocation before `OS_INVOKED`, and after `OS_INVOKED`) never blindly re-invoke OS power API and reconcile via boot telemetry or `OUTCOME_UNKNOWN`; interrupted local state writes preserve previous valid state; platform-specific durable persistence verified on Windows (`FlushFileBuffers` + `MoveFileExW` write-through) and Linux (`fsync` file + atomic `rename` + `fsync` parent dir)**; cancel during grace-period countdown vs `EXECUTING` atomic race. |
| **Windows Notifier & Linux `polkit`** | Windows `LocalSystem` Session 0 `pcwatch-notifier.exe` read-only named pipe DACL & `NT AUTHORITY\SYSTEM` server verification (pipe spoofing rejected); **Custom Service Account** uses non-blocking `WTSSendMessageW` warning fallback without `SeTcbPrivilege` and continues cancellation polling; Linux `polkit` authorizes only `pcwatch` for poweroff/reboot with `NoNewPrivileges=yes` across target distros. |
| **Installers & Updates** | Signed release manifest + `minSupportedVersion` rollback protection; Windows MSI UAC, `LocalSystem` vs custom account, upgrade, uninstall; Linux `install.sh` + `systemd` hardening. |

---

## 3. Performance & Load Testing (2,000-Agent Simulation)

- **Target Profile**: 2,000 simulated Go agents sending 60s heartbeats (~33.3 req/s sustained + 200-agent burst) alongside 2,000 target endpoints probed every 120s with a **maximum of 100 simultaneous ICMP probes**.
- **Pass Criteria**:
  - P95 Heartbeat API latency < 50 ms.
  - Worst-case 2,000-IP ping cycle completes in < 70s (within 120s interval).
  - Dashboard summary & paginated table load in < 300 ms.
  - Central server CPU < 50%, stable JVM heap, zero HikariCP pool exhaustion.

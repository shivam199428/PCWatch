# Phase 9 — Hybrid Status Calculation Implementation Report

## 1. Implementation Summary
Phase 9 (**Hybrid Status Calculation**) has been implemented in the PCWatch modular monolith backend (`D:\StatusMonitor\backend\`) with Flyway migration `V6__hybrid_status_and_session_history.sql`, a pure deterministic `HybridStatusClassifier`, transactional `HybridStatusService` with `FOR UPDATE` row-level locking, 72-hour sleeping-state expiry (`StatusReconciliationScheduler`), observation-based `SessionHistoryService`, and read-only status/session APIs (`StatusController`).

- **Strict Phase Boundary**: No Phase 10 dashboard/frontend changes, no analytics, no remote power management, and no modifications to the Go endpoint agents.

---

## 2. Existing Observation Model
- **`pc_agent`**: Authoritative source for `enrollment_status` (`ACTIVE`, `PENDING_LINK`, `PENDING_ROTATION`, `REVOKED`, `REPLACED`), `heartbeat_interval_sec` (default `60`), `enrolled_at`, and `last_heartbeat_at`.
- **`pc_heartbeat` & `pc_power_events`**: Raw heartbeat metrics, `active_sessions_count`, `boot_time`, and confirmed OS power events (`SLEEP`, `HIBERNATE`, `SHUTDOWN`, `WAKE`, `BOOT`).
- **`pc_ping_history`**: Authoritative central-server ICMP observations (`network_status`, `rtt_ms`, `probed_at`).
- **`pc_status_current`**: Fast read model storing independent `agent_status`, `network_status`, `power_state`, and calculated `overall_status`, plus timestamps (`last_heartbeat_at`, `last_ping_attempt_at`, `last_ping_success_at`, `sleep_started_at`, `sleep_expired_at`, `last_power_event_at`, `status_calculated_at`).

---

## 3. Approved Overall-Status Decision Matrix
Implemented verbatim in `HybridStatusClassifier` from `02-SYSTEM-ARCHITECTURE.md` Section 3.2:

| Agent Heartbeat State | Network Status | Power Event Context | Resulting `overall_status` |
|---|---|---|---|
| Not enrolled / Revoked | Any | N/A | `UNKNOWN` |
| Fresh (`<= 2.5x` interval = `150s`) | `REACHABLE` | Active | `ONLINE` |
| Fresh (`<= 2.5x` interval = `150s`) | `TIMEOUT` / `HOST_UNREACHABLE` / `ICMP_BLOCKED` / `PROBE_ERROR` / `NO_REPLY` / `UNKNOWN` | Active | `ONLINE` |
| Fresh / Last-known (no newer heartbeat) | Any | Confirmed `SLEEP` / `HIBERNATE` (`<= 72h`) | `SLEEPING` |
| Expired `SLEEP` / `HIBERNATE` (`> 72h`) | Non-reachable (no fresh heartbeat) | Preserved `SLEEPING` / `HIBERNATING` | `UNKNOWN` |
| Expired `SLEEP` / `HIBERNATE` (`> 72h`) | `REACHABLE` | Preserved `SLEEPING` / `HIBERNATING` | `STALE` or `AGENT_ERROR` |
| Stale (`> 150s` and `<= 600s`) | `REACHABLE` | No shutdown event | `STALE` |
| Missing (`> 600s`) | `REACHABLE` | No shutdown event | `AGENT_ERROR` |
| Missing / Stale (`> 150s`) | Non-reachable | Confirmed `SHUTDOWN` | `OFFLINE` |
| Missing / Stale (`> 150s`) | Non-reachable | No shutdown event | `UNREACHABLE` |

---

## 4. Status Calculation Rules
- Independent observations are never overwritten (`ping` never sets `agent_status = HEALTHY`; missing heartbeat never fabricates `SHUTDOWN_CONFIRMED`).
- `HybridStatusService.recalculateForPc(pcId)` is triggered automatically on:
  - Agent heartbeat (`AgentHeartbeatService`)
  - Agent enrollment, explicit linking, and revocation (`AgentEnrollmentService`)
  - ICMP ping cycle completion and `ping-now` (`PingMonitoringService`)
  - Scheduled stale/sleeping reconciliation (`StatusReconciliationScheduler`, every `60s`, max expected delay `<= 60s`).

---

## 5. Observation Freshness Rules
- **Agent Freshness**: `<= 2.5 * heartbeatIntervalSec` (`150s`) = `HEALTHY` (`FRESH`); `> 150s` and `<= 600s` = `STALE`; `> 600s` = `ERROR` (`MISSING`).
- **Network Freshness**: `network_status == REACHABLE` is treated as currently reachable when `last_ping_attempt_at` is within `600s` (`5 * 120s`).
- All calculations use the injected UTC `Clock`.

---

## 6. Sleeping-State Lifecycle and 72-Hour Expiry
- `SLEEP` / `HIBERNATE` power events set `power_state` (`SLEEPING` / `HIBERNATING`) and `sleep_started_at = serverNow` (authoritative server UTC clock, never endpoint clock).
- Up to and including `72 hours` (`!now.isAfter(sleepStartedAt.plus(72, HOURS))`), `overall_status = SLEEPING` (unless a newer heartbeat arrives after `sleepStartedAt`).
- After `72 hours`, `StatusReconciliationScheduler` expires the sleeping state, records `sleep_expired_at = now` while **preserving** the original `sleep_started_at` and `power_state` for auditability, and recalculates `overall_status` (`UNKNOWN` when no fresh agent or reachable network exists).

---

## 7. Session-History Architecture
- `SessionHistoryService.reconcileFromHeartbeat` tracks observed active user sessions in `pc_session_history`:
  - Opens an `ACTIVE` session row when `active_sessions_count > 0` and no open session exists.
  - Updates `last_observed_at` and `active_sessions_count` on repeated observations without creating duplicate rows.
  - Closes prior open session with `NEW_BOOT_OBSERVED` if `boot_time` changes, `CONFIRMED_SHUTDOWN` on `SHUTDOWN` power event, or `SESSION_COUNT_ZERO` when `active_sessions_count == 0`.
  - **Idempotency**: Guards on `last_heartbeat_idempotency_key` so replayed heartbeats produce zero duplicate transitions.
  - **No Fabricated Logouts**: Missing heartbeats never close open sessions.

---

## 8. Database Migration Details
- Added [V6__hybrid_status_and_session_history.sql](file:///d:/StatusMonitor/backend/src/main/resources/db/migration/V6__hybrid_status_and_session_history.sql):
  - Extended `pc_status_current` with `last_power_event_at`, `sleep_expired_at`, `status_calculated_at`, and indexes `idx_pc_status_overall` and `idx_pc_status_sleep_expiry`.
  - Created `pc_session_history` with `idx_pc_session_history_pc_started`, partial unique index `uq_pc_session_open` (`WHERE ended_at IS NULL`), and `SELECT, INSERT, UPDATE` grants for `pcwatch_app`.

---

## 9. Transaction and Concurrency Design
- `HybridStatusService.recalculateForPc` executes inside `@Transactional` and acquires a row-level lock (`SELECT ... FROM pc_status_current ... FOR UPDATE OF s`), reading the latest agent, network, and power-state observations atomically before writing.
- Unchanged results skip `UPDATE` to avoid unnecessary write amplification.

---

## 10. APIs Implemented
Read-only endpoints in `StatusController` (no manual overall-status override endpoints):
- `GET /api/v1/admin/pcs/{pcId}/status` (`PERM_VIEW_PCS`, dept-scoped)
- `GET /api/v1/admin/pcs/{pcId}/sessions` (`PERM_VIEW_PCS`, dept-scoped)
- `GET /api/v1/admin/pcs/statuses` (`PERM_VIEW_PCS`, dept-scoped)

---

## 11. Security and Department-Isolation Evidence
- Verified `DEPARTMENT_ADMIN` in `ENG9` receives `403 Forbidden` on `GET /api/v1/admin/pcs/{finPcId}/status` and `GET /api/v1/admin/pcs/{finPcId}/sessions` for a PC in `FIN9`.

---

## 12. Unit-Test Results
`HybridStatusAndSessionUnitTest`: **3/3 PASS** (`0` failures, `0` errors):
1. `decisionMatrixCoversAllSevenOverallStatusesAndContradictoryObservations` — PASS
2. `sleepingStateIsActiveUpTo72HoursAndExpiresAfter72Hours` — PASS
3. `sessionReconciliationHandlesReplayAndNeverFabricatesLogouts` — PASS

---

## 13. PostgreSQL Integration-Test Results
`ExternalPostgresPhase9VerificationTest` against **PostgreSQL 18.4** (`127.0.0.1:5433/pcwatch_test`): **3/3 PASS**:
1. `flywayV6AndSessionHistoryTableAreReady` — PASS
2. `hybridStatusTransitionsSleeping72hExpirySessionHistoryAndDepartmentIsolationWorkOnPostgres` — PASS
3. `benchmark2000PcHybridRecalculationOnPostgres` — PASS

---

## 14. Regression-Test Results
Full `mvn clean test` against **PostgreSQL 18.4** (`21.857 s`, **BUILD SUCCESS**):
- **Total Tests**: 46
- **Passed**: **39** (`AgentEnrollmentAndHeartbeatUnitTest`: 5, `AuditAndBootstrapSecurityUnitTest`: 5, `AuthSecurityUnitTest`: 4, `ExternalPostgresPhase7VerificationTest`: 3, `ExternalPostgresPhase8VerificationTest`: 3, `ExternalPostgresPhase9VerificationTest`: 3, `ExternalPostgresVerificationTest`: 3, `FoundationUnitTest`: 2, `HybridStatusAndSessionUnitTest`: 3, `IcmpMonitoringUnitTest`: 4, `InventoryAndExcelUnitTest`: 4)
- **Failures / Errors**: **0**
- **Skipped**: **7** (Docker-only `@Testcontainers(disabledWithoutDocker = true)` wrappers: `AuthRbacIntegrationTest`: 2, `InventoryIntegrationTest`: 1, `PostgresFoundationIntegrationTest`: 4).

---

## 15. Performance Measurements
- `ExternalPostgresPhase9VerificationTest.benchmark2000PcHybridRecalculationOnPostgres` on **PostgreSQL 18.4**:
  - `PHASE9_PERF_2000_RECALCULATIONS: count=2000 elapsedMs=849`
  - **2,000** row-locked transactional hybrid status recalculations completed in **849 ms**.

---

## 16. Known Limitations
- Docker Desktop daemon is not running on the Windows host, so the 7 Testcontainers wrapper classes remain skipped.
- Session history tracks observed `active_sessions_count` and `boot_time` from the existing Phase 5/6/7 agent telemetry payload; per-username OS session rows are deferred until/unless agent telemetry is extended in a later phase.

---

## 17. Deferred Work
- Phase 10: Live Monitoring Dashboard (React 19 + TypeScript + Vite + shadcn/ui + Apache ECharts).

---

## 18. Final Disposition
**PASS WITH QUALIFICATIONS** (all Phase 9 unit, session, 72h sleeping expiry, PostgreSQL 18.4 integration, 2,000-PC recalculation benchmark, and Phase 2–8 regression tests passed with 0 failures; qualified solely by the 7 skipped Docker-only Testcontainers wrappers while Docker Desktop is stopped).

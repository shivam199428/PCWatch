# Phase 8 — ICMP Monitoring Implementation Report

## 1. Implementation Summary
Phase 8 (**ICMP Ping Monitoring**) has been implemented in the PCWatch modular monolith backend (`D:\StatusMonitor\backend\`) with Flyway migration `V5__icmp_ping_monitoring.sql`, genuine OS-native ICMP Echo Request/Reply probing via JNA (`net.java.dev.jna:jna:5.16.0`), Java 21 virtual-thread bounded concurrency (`Semaphore(100)`), 120-second scheduling, 1-retry semantics, strict 7-state `NetworkStatus` classification, and read-only/registered-PC administrative endpoints.

- **Strict Phase Boundary**: No Phase 9 hybrid status calculation, no dashboard/frontend changes, no analytics, no remote power management, and no ICMP additions to the Windows/Linux Go agents.

---

## 2. Architecture and Component Design
Package `com.pcwatch.backend.ping`:
- `NetworkStatus` — 7-state enum (`REACHABLE`, `NO_REPLY`, `TIMEOUT`, `HOST_UNREACHABLE`, `PROBE_ERROR`, `ICMP_BLOCKED`, `UNKNOWN`).
- `IcmpProbeResult` — immutable result record (`status`, `rttMs`, `attemptsMade`, `diagnosticError`).
- `IcmpProbe` — probe interface (`probeOnce(InetAddress, int timeoutMs)`).
- `IcmpStatusClassifier` — OS/protocol-specific classifier for Windows `IP_STATUS`, Linux ICMPv4 `(type, code)`, Linux ICMPv6 `(type, code)`, and 2-attempt retry combination.
- `NativeIcmpProbe` — genuine OS-native ICMP implementation via JNA.
- `PingRepository` — eligible target query (`is_active = TRUE AND ip_address IS NOT NULL AND ip_conflict = FALSE`), 500-row chunked batch inserts into `pc_ping_history`, network-only batch upserts into `pc_status_current`, and `ensure_ping_partitions(days_back, days_ahead)`.
- `PingMonitoringService` — bounded `Semaphore(100)` + Java 21 `Executors.newVirtualThreadPerTaskExecutor()`, `AtomicBoolean cycleRunning` overlap prevention, 1-retry execution, per-probe exception isolation, and `probeSinglePc`.
- `PingScheduler` — 14-day partition pre-creation on startup & daily at `00:05 UTC`, plus 120-second `scheduledPingCycle`.
- `PingController` — `GET /api/v1/admin/pcs/{pcId}/ping-history` and `POST /api/v1/admin/pcs/{pcId}/ping-now`.

---

## 3. ICMP Implementation Mechanism
- **Selected Implementation**: JNA (`net.java.dev.jna:jna:5.16.0`) calling native OS ICMP APIs directly in-process:
  - **Windows**: `Iphlpapi.dll` (`IcmpCreateFile`, `IcmpSendEcho`, `IcmpCloseHandle` for IPv4; `Icmp6CreateFile`, `Icmp6SendEcho2` for IPv6).
  - **Linux**: `libc` `socket(AF_INET/AF_INET6, SOCK_DGRAM, IPPROTO_ICMP/IPPROTO_ICMPV6)` with `SOCK_RAW` fallback, `SO_RCVTIMEO`, `sendto`, `recvfrom`, `close`.
- **Why Appropriate**:
  - Genuine ICMP Echo Request/Reply with real RTT in milliseconds and exact ICMP error codes.
  - Zero external `ping`/`ping.exe` child processes and zero shell execution.
  - Zero TCP/HTTP fallback (unlike `InetAddress.isReachable()`).
  - Thread-safe per-probe handles/sockets closed in `finally`.

---

## 4. Supported Operating Systems and Permissions
- **Windows Server / Windows 10/11**: Works **unprivileged** via `Iphlpapi.dll` (`IcmpSendEcho` / `Icmp6SendEcho2`). No Administrator elevation required.
- **Linux (RHEL/AlmaLinux/Ubuntu/Debian)**: Requires either `net.ipv4.ping_group_range` sysctl covering the service GID (for unprivileged `SOCK_DGRAM` `IPPROTO_ICMP`) or `CAP_NET_RAW` on the JVM binary (`setcap cap_net_raw+ep`) for `SOCK_RAW`. If neither is granted, `NativeIcmpProbe` returns `PROBE_ERROR` without falling back to TCP.
- **Other OS**: Returns `PROBE_ERROR` cleanly.

---

## 5. Probe Scheduling and Concurrency
- **Configuration (`PcWatchProperties.Monitoring`)**:
  - `pingEnabled = true`
  - `pingIntervalSec = 120` (`@Min(30) @Max(3600)`)
  - `pingTimeoutMs = 1500` (`@Min(200) @Max(10000)`)
  - `pingRetries = 1` (`@Min(0) @Max(3)`)
  - `pingMaxConcurrency = 100` (`@Min(1) @Max(500)`)
- **Concurrency & Overlap Control**:
  - Java 21 virtual threads (`Executors.newVirtualThreadPerTaskExecutor()`), bounded by `new Semaphore(pingMaxConcurrency, true)` (`100` permits).
  - `try { semaphore.acquire(); ... } finally { semaphore.release(); }` guarantees no permit leaks on probe exceptions or timeouts.
  - `AtomicBoolean cycleRunning` skips overlapping cycles if a previous cycle is still running.
  - `@PreDestroy` shuts down the virtual-thread executor cleanly.

---

## 6. Classification Rules
- `REACHABLE`: Valid ICMP Echo Reply (`IP_SUCCESS` on Windows; ICMPv4 `type=0, code=0`; ICMPv6 `type=129, code=0`) with `rttMs >= 0`.
- `TIMEOUT`: Configured timeout expired (`IP_REQ_TIMED_OUT` `11010` on Windows; `EAGAIN` on Linux `SO_RCVTIMEO`).
- `HOST_UNREACHABLE`: Explicit host unreachable (`11003` on Windows; ICMPv4 `type=3, code=1`; ICMPv6 `type=1, code=3`).
- `ICMP_BLOCKED`: Explicit administrative prohibition only (ICMPv4 `type=3, code=13`; ICMPv6 `type=1, code=1`). Repeated timeouts never auto-classify as `ICMP_BLOCKED`.
- `NO_REPLY`: Other explicit non-reply ICMP errors (`11002`, `11004`, `11005`, `11013` on Windows; other ICMPv4 `type=3` / ICMPv6 `type=1` codes).
- `PROBE_ERROR`: Socket/permission/OS/invalid-IP errors.
- `UNKNOWN`: No valid probe result or PC has no IP address.

---

## 7. Retry Semantics
- First attempt executes with `pingTimeoutMs` (`1500 ms`).
- If first attempt is `REACHABLE`, returns immediately (`attemptsMade = 1`).
- Otherwise (if `pingRetries > 0`), executes one retry with `pingTimeoutMs` under the same concurrency permit:
  - Retry succeeds -> `REACHABLE` with retry `rttMs`, `attemptsMade = 2`.
  - Retry fails -> preserves explicit `ICMP_BLOCKED` / `HOST_UNREACHABLE` if observed on either attempt, else returns retry status with `attemptsMade = 2`.
- Only **one** final observation row is persisted per PC per cycle (no duplicate history rows for retries).

---

## 8. Database Migration Details
- Added [V5__icmp_ping_monitoring.sql](file:///d:/StatusMonitor/backend/src/main/resources/db/migration/V5__icmp_ping_monitoring.sql):
  - Updated `pc_status_current.network_status` `CHECK` constraint to include `NO_REPLY`, and added `last_ping_attempts` and `last_ping_error`.
  - Created `pc_ping_history` (`PARTITION BY RANGE (probed_at)`), indexes `(pc_id, probed_at DESC)` and `(probed_at DESC)`.
  - Created `ensure_ping_partitions(days_back INT, days_ahead INT)` `SECURITY DEFINER` function and pre-created 16 daily UTC partitions (yesterday, today, +14 days).
  - Granted `SELECT, INSERT` on `pc_ping_history` and `EXECUTE` on `ensure_ping_partitions` to `pcwatch_app`.

---

## 9. APIs Implemented
- `GET /api/v1/admin/pcs/{pcId}/ping-history?limit=50`: Requires `PERM_VIEW_PCS` and enforces `DepartmentAccessGuard`.
- `POST /api/v1/admin/pcs/{pcId}/ping-now`: Requires `PERM_VIEW_PCS` and `DepartmentAccessGuard`; probes only the registered PC's stored `ip_address` (never arbitrary user-supplied IPs).

---

## 10. Security Considerations
- **No arbitrary IP probing**: Targets are loaded strictly from `pc_master` (`is_active = TRUE AND ip_address IS NOT NULL AND ip_conflict = FALSE`) using `InetAddress.getByAddress(...)` (numeric literal only, no DNS resolution of untrusted hostnames).
- **Department isolation**: `DEPARTMENT_ADMIN` cross-department `ping-history` and `ping-now` requests return `403 Forbidden`.
- **Agent isolation**: `pc_status_current` updates touch only `network_status`, `last_ping_attempt_at`, `last_ping_success_at`, `last_ping_rtt_ms`, `last_ping_attempts`, `last_ping_error`, and `updated_at`; `agent_status` and `overall_status` remain untouched.

---

## 11. Unit-Test Results
`IcmpMonitoringUnitTest`: **4/4 PASS** (`0` failures, `0` errors):
1. `classificationCoversAllSevenStatusesAcrossWindowsIcmpV4AndIcmpV6` — PASS
2. `retrySucceedsAfterFirstFailureAndHandlesInvalidIp` — PASS
3. `enforcesConcurrencyLimitIsolatesExceptionsReleasesPermitsAndPreventsOverlap` — PASS (`maxActive <= 20` across 120 targets, 40 simulated exceptions isolated as `PROBE_ERROR`, 20/20 permits released, overlapping cycle skipped)
4. `nativeIcmpProbeReachesLoopbackAndTimesOutTestNet` — PASS (`127.0.0.1` -> `REACHABLE`, `192.0.2.1` -> non-reachable timeout/unreachable)

---

## 12. Integration-Test Results
`ExternalPostgresPhase8VerificationTest` against **PostgreSQL 18.4** (`127.0.0.1:5433/pcwatch_test`): **3/3 PASS**:
1. `flywayV5AndPingPartitionsAreReady` — PASS (`V5` applied, `>= 15` `pc_ping_history` partitions verified).
2. `pingCycleExcludesConflictsUpdatesNetworkOnlyAndEnforcesDepartmentIsolation` — PASS (excluded `ip_conflict = true` PC, `ping-now` returned `REACHABLE`, `pc_status_current.network_status = 'REACHABLE'` while `agent_status = 'NOT_ENROLLED'` and `overall_status = 'UNKNOWN'`, `DEPARTMENT_ADMIN` cross-dept `403 Forbidden`).
3. `benchmark2000EndpointCycleWith100BoundedVirtualThreadsAndPostgresPersistence` — PASS.

---

## 13. Actual ICMP Verification Evidence
- Executed live `NativeIcmpProbe` (`IcmpSendEcho` via `Iphlpapi.dll` on Windows 11):
  - `127.0.0.1`: `REACHABLE` with `rttMs >= 0`.
  - `192.0.2.1` (RFC 5737 TEST-NET-1): `TIMEOUT` / `NO_REPLY` / `HOST_UNREACHABLE`.
  - `POST /api/v1/admin/pcs/{pcId}/ping-now` against `127.0.0.1`: HTTP `200 OK`, `networkStatus = REACHABLE`, `attemptsMade = 1`.

---

## 14. Performance Measurements
- `ExternalPostgresPhase8VerificationTest.benchmark2000EndpointCycleWith100BoundedVirtualThreadsAndPostgresPersistence` on **PostgreSQL 18.4**:
  - `ICMP ping cycle completed: targets=2002 reachable=2001 timeout/noReply=1 unreachable=0 blocked=0 probeError=0 elapsedMs=228`
  - **2,002 live native ICMP probes** (bounded by `Semaphore(100)` on Java 21 virtual threads) + 500-row chunked batch inserts into `pc_ping_history` and batch upserts into `pc_status_current` completed in **228 ms** (well within the 62-second worst-case budget).

---

## 15. Regression-Test Results
Full `mvn clean test` against **PostgreSQL 18.4** (`18.091 s`, **BUILD SUCCESS**):
- **Total Tests**: 40
- **Passed**: **33** (`AgentEnrollmentAndHeartbeatUnitTest`: 5, `AuditAndBootstrapSecurityUnitTest`: 5, `AuthSecurityUnitTest`: 4, `ExternalPostgresPhase7VerificationTest`: 3, `ExternalPostgresPhase8VerificationTest`: 3, `ExternalPostgresVerificationTest`: 3, `FoundationUnitTest`: 2, `IcmpMonitoringUnitTest`: 4, `InventoryAndExcelUnitTest`: 4)
- **Failures / Errors**: **0**
- **Skipped**: **7** (Docker-only `@Testcontainers(disabledWithoutDocker = true)` wrappers: `AuthRbacIntegrationTest`: 2, `InventoryIntegrationTest`: 1, `PostgresFoundationIntegrationTest`: 4).

---

## 16. Known Limitations
- Docker Desktop daemon is not running on the Windows host, so the 7 Testcontainers wrapper classes remain skipped.
- Linux `NativeIcmpProbe` (`libc` `SOCK_DGRAM`/`SOCK_RAW` `IPPROTO_ICMP`) was compiled on Java 21 and verified structurally, while live execution in this run occurred on the Windows 11 host (`Iphlpapi.dll`); live Linux ICMP socket verification requires running the backend on a Linux host with `ping_group_range` or `CAP_NET_RAW`.

---

## 17. Deferred Work
- Phase 9: Hybrid status calculation engine (`overall_status` synthesis from `agent_status` + `network_status` + `power_state`), `SLEEPING` 72h expiry, and `pc_session_history`.

---

## 18. Final Disposition
**PASS WITH QUALIFICATIONS** (all Phase 8 unit, concurrency, live Windows ICMP, PostgreSQL 18.4 integration, 2,002-endpoint cycle benchmark, and Phase 2–7 regression tests passed with 0 failures; qualified by 7 skipped Docker-only Testcontainers wrappers and unexecuted live Linux host `IPPROTO_ICMP` socket test).

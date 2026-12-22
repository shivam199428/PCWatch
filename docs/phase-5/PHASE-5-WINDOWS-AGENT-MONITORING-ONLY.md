# Phase 5 — Windows Agent (Monitoring Only) Report

## 1. Approved Documents & Architecture Reused
- Reviewed all 12 approved Phase 1 documents (`01`–`12`, especially `03`, `06`, `07`, `09`, `10`, `11`) and Phase 2–4 reports.
- Preserved: Go native Windows Service (`PCWatchAgent`), `LocalSystem` default (custom account compatible), immutable UUID `installationId` (never hostname/IP/MAC), zero remote power execution in Phase 5, and zero enrollment/heartbeat implementation prior to Phase 7.

---

## 2. Selected Go Version & Compatibility
- **Go Version**: **`go1.27.5` (`windows/amd64`)**, latest stable GA release verified from `go.dev/dl/?mode=json` (SHA-256 `d32fac0b088b92c35df5c230fd5e8a71f3b68c5196c5c53dd349cbcb989e1847`).
- **Dependencies**: `golang.org/x/sys v0.30.0` (Windows Service `svc`, Registry, Win32 APIs), `github.com/google/uuid v1.6.0`.

---

## 3. Agent Architecture & Package Structure (`d:\StatusMonitor\pcwatch-agent\`)
- `cmd/pcwatch-agent/main.go` — Service host (`svc.IsWindowsService()`) + safe diagnostic CLI (`version`, `validate-config`, `collect-once`).
- `internal/config/config.go` — Validated JSON configuration (`AgentVersion`, `StateDir`, `LogDir`, `ServerURL` HTTPS-only if set, `CollectionInterval`, `CollectionTimeout`, `MetricsEnabled`, log rotation bounds).
- `internal/logging/logger.go` — `log/slog` structured JSON logger with `RotatingFileWriter` (size-bounded rotation).
- `internal/identity/identity.go` — Immutable UUIDv4 `InstallationID` + `UNENROLLED` placeholder.
- `internal/persistence/` — `atomic.go`, `atomic_windows.go` (`FlushFileBuffers` + `MoveFileExW` `MOVEFILE_REPLACE_EXISTING|MOVEFILE_WRITE_THROUGH` + protected NTFS DACL `SYSTEM`, `Administrators`, and current service user SID), `dpapi_windows.go` (`CryptProtectData` / `CryptUnprotectData` with `CRYPTPROTECT_LOCAL_MACHINE`).
- `internal/collectors/` — `types.go`, `collector_windows.go` (pure Win32 + Registry + SMBIOS `GetSystemFirmwareTable('RSMB')` — zero PowerShell or `wmic.exe` spawns).
- `internal/integration/interfaces.go` — Typed `EnrollmentClient` and `HeartbeatClient` interfaces (deferred to Phase 7).
- `internal/agent/agent.go` — Bounded single-flight collection loop, context timeouts, health tracking, and crash-safe state persistence.
- `internal/service/service_windows.go` — Native `svc.Handler` (`PCWatchAgent`, `AcceptStop | AcceptShutdown | AcceptPauseAndContinue`, graceful shutdown, Windows Event Log integration).

---

## 4. Windows Service, Collectors & Security Boundaries
- **Service & Account**: Native `PCWatchAgent` service compatible with `LocalSystem` (default) or custom service accounts without AD/GPO/Domain Admin.
- **Collectors Implemented**:
  - Hostname (`os.Hostname`), OS (`RtlGetVersion` + `CurrentVersion` registry), Hardware & SMBIOS Serial (`BIOS` registry + `GetSystemFirmwareTable('RSMB')`), Network Interfaces (`net.Interfaces`), Boot Time & Uptime (`GetTickCount64`), Metrics (`GetSystemTimes`, `GlobalMemoryStatusEx`, `GetDiskFreeSpaceExW`), Session 0 read-only discovery (`WTSEnumerateSessionsW` skipping Session 0).
- **Strict Exclusions**: Zero remote shutdown/restart/logoff/sleep, zero arbitrary shell/PowerShell execution, zero inbound HTTP listeners, and zero Phase 7 enrollment/heartbeat calls.

---

## 5. Build, Tests & Resource Measurements (Windows 11 `amd64`)
Executed on `2026-12-21` on `egovhpd10` (Windows 11 Professional 25H2, Build 26200):
- **`go vet ./...`**: **PASS** (0 issues).
- **`go test -v ./...`**: **6/6 PASS** (`1.468s`):
  1. `TestConfigValidation` — PASS
  2. `TestAtomicPersistenceAndCorruptionRecovery` — PASS
  3. `TestDpapiLocalMachineRoundTripAndTamperRejection` — PASS
  4. `TestAgentLifecycleTimeoutAndErrorTracking` — PASS
  5. `TestLogRotationBoundsFileGrowth` — PASS
  6. `TestWindowsCollectorLiveAndResourceFootprint` — PASS (5 consecutive live collections, `partialErrors=0`)
- **`go build -trimpath -ldflags="-s -w" -o build\windows\pcwatch-agent.exe ./cmd/pcwatch-agent`**: **PASS** (`3,555,328` bytes / ~3.4 MB).
- **Live Diagnostic Run (`pcwatch-agent.exe collect-once`)**: **PASS** (`186 ms` initial collection, `24–28 ms` subsequent collections, `partialErrors=0`).
- **Measured Resource Footprint**: `HeapAlloc = 0.47 MB`, `Sys = 12.71 MB`, `Goroutines = 2 -> 2` (zero leaks).

---

## 6. Known Limitations & Deferred Work
- **SCM Service Registration Test**: Installing and starting `PCWatchAgent` in the Windows Service Control Manager (`sc create` / `svc/mgr`) was not executed in this non-elevated session to avoid modifying the host's live service registry without UAC elevation; `svc.Handler` and `IsWindowsService()` code compiles and is ready for Phase 14 MSI packaging.
- **Deferred**: Linux agent (Phase 6), enrollment & heartbeat HTTPS integration (Phase 7), and remote power management (Phase 12).

**Final Disposition: PASS WITH QUALIFICATIONS** *(all Go unit, DPAPI, atomic persistence, live Win32 collector, `go vet`, and `go build` checks passed on Windows 11; live SCM service registration deferred to elevated test/Phase 14 MSI).*

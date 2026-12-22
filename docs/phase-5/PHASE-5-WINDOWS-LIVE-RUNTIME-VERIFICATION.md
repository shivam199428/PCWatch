# Phase 5 — Windows Agent Live Runtime Verification Report

## 1. Actual Windows Environment
Verified on the actual Windows 11 workstation (`egovhpd10`) on `2026-12-21`:
- **OS**: `Microsoft Windows 11 Pro`, Version `10.0.26200`, Build `26200`, `64-bit` (`amd64`)
- **PowerShell**: `5.1.26100.7462`
- **Session Elevation**: **`Elevated: False`** (non-elevated user session `EGOV\tshivam`)
- **Go Toolchain**: `go version go1.27.5 windows/amd64` (`GOOS=windows`, `GOARCH=amd64`)
- **Agent Version**: `0.5.0-phase5` (`d:\StatusMonitor\pcwatch-agent\build\windows\pcwatch-agent.exe`, `3,555,328` bytes)
- **Existing Service / Installation**: Initially absent (`sc.exe qc PCWatchAgent` -> `[SC] OpenService FAILED 1060`). During elevated SCM verification, staged at `C:\ProgramData\PCWatch\pcwatch-agent.exe` and registered as `PCWatchAgent` (`LocalSystem`, `AUTO_START`).

---

## 2. Build & Unit Test Results (`windows/amd64`)
- **`go vet ./...`**: **PASS** (0 issues)
- **`go test -v ./...`**: **9/9 PASS** (`6` Windows/shared tests + `3` Linux parser/contract tests):
  - `TestConfigValidation` — **PASS**
  - `TestAtomicPersistenceAndCorruptionRecovery` — **PASS**
  - `TestDpapiLocalMachineRoundTripAndTamperRejection` — **PASS**
  - `TestAgentLifecycleTimeoutAndErrorTracking` — **PASS**
  - `TestLogRotationBoundsFileGrowth` — **PASS**
  - `TestWindowsCollectorLiveAndResourceFootprint` — **PASS** (`HeapAlloc=0.47 MB`, `Sys=12.96 MB`, `Goroutines=2->2`, `partialErrors=0`)
- **Live Diagnostic CLI (`validate-config`, `collect-once`)**: **PASS** (`179 ms`, `partialErrors=0`, structured JSON log written to `pcwatch-agent.log`).

---

## 3. Windows Service Registration, Account & SCM Lifecycle
Executed in an **Administrator PowerShell** session by the user and verified via read-only `Get-Service`, `sc.exe`, and `Get-WinEvent`:
- **Service Registration (`PCWatchAgent`)**: **PASS**
  - `sc.exe create PCWatchAgent binPath= "\"C:\ProgramData\PCWatch\pcwatch-agent.exe\"" start= auto obj= LocalSystem DisplayName= "PCWatch Monitoring Agent"` -> `[SC] CreateService SUCCESS`
  - `sc.exe description PCWatchAgent` -> `[SC] ChangeServiceConfig2 SUCCESS`
  - `sc.exe failure PCWatchAgent reset= 86400 actions= restart/60000/restart/300000/restart/900000` -> `[SC] ChangeServiceConfig2 SUCCESS`
  - `sc.exe qc PCWatchAgent` confirmed `TYPE: 10 WIN32_OWN_PROCESS`, `START_TYPE: 2 AUTO_START`, `BINARY_PATH_NAME: C:\ProgramData\PCWatch\pcwatch-agent.exe`, `DISPLAY_NAME: PCWatch Monitoring Agent`, `SERVICE_START_NAME: LocalSystem`.
- **Service Account (`LocalSystem`) Verification**: **PASS**
  - `Get-CimInstance Win32_Process` `GetOwner` confirmed `4220 NT AUTHORITY\SYSTEM C:\ProgramData\PCWatch\pcwatch-agent.exe` (and `13776 NT AUTHORITY\SYSTEM` after recovery/restart).
- **SCM Lifecycle (`Start`, `Running`, `State`)**: **PASS**
  - `sc.exe start PCWatchAgent` transitioned from `2 START_PENDING` (`PID 4220`) to `4 RUNNING (STOPPABLE, PAUSABLE, ACCEPTS_SHUTDOWN)`.
  - `C:\ProgramData\PCWatch\logs\pcwatch-agent.log` recorded startup at `12:24:46.937` and `collection cycle completed` (`193 ms`, `partialErrors=0`).
  - Note: At the end of the elevated script, `sc.exe stop PCWatchAgent` returned `FAILED 1062` because the second `Stop-Process` had already terminated the process (`Stopped`, `WIN32_EXIT_CODE: 1067 (0x42b)`).
- **Unexpected Termination & Recovery (`sc.exe failure` restart)**: **PASS**
  - After controlled `Stop-Process -Force` termination, SCM automatically restarted `pcwatch-agent.exe` after the configured `60000 ms` delay (`12:24:52` termination -> `12:25:52.270` restart in `pcwatch-agent.log`), preserving `installationId="a30e837c-d58e-47f2-b145-6961b4851cf0"` and completing collection (`194 ms`, `partialErrors=0`).
- **Windows Event Log (`Service Control Manager` System Log)**: **PASS**
  - `Get-WinEvent -FilterHashtable @{LogName='System'; ProviderName='Service Control Manager'}` confirmed:
    - `12:24:46 PM` Event ID `7045`: Service `PCWatch Monitoring Agent` installed (`C:\ProgramData\PCWatch\pcwatch-agent.exe`, `auto start`, `LocalSystem`).
    - `12:24:52 PM` Event ID `7031`: `The PCWatch Monitoring Agent service terminated unexpectedly. It has done this 1 time(s). The following corrective action will be taken in 60000 milliseconds: Restart the service.`
    - `12:26:22 PM` Event ID `7031`: `The PCWatch Monitoring Agent service terminated unexpectedly. It has done this 2 time(s). The following corrective action will be taken in 300000 milliseconds: Restart the service.`
- **Reboot Persistence**: **NOT RUN** (workstation reboot not performed; `START_TYPE: 2 AUTO_START` verified via `sc.exe qc PCWatchAgent`).
- **Temporary Service Cleanup Status**: `PCWatchAgent` is currently `Stopped` (`STATE: 1 STOPPED`) and still registered in SCM; run `sc.exe delete PCWatchAgent` in Administrator PowerShell to remove the temporary test service registration while preserving `C:\ProgramData\PCWatch\`.

---

## 4. DPAPI, Persistence & NTFS ACL Verification
- **DPAPI (`CryptProtectData` / `CryptUnprotectData` with `CRYPTPROTECT_LOCAL_MACHINE`)**: **PASS** (verified ciphertext != plaintext, clean round-trip, and tampered ciphertext rejection).
- **Atomic Persistence (`FlushFileBuffers` + `MoveFileExW` `MOVEFILE_REPLACE_EXISTING|MOVEFILE_WRITE_THROUGH`)**: **PASS** (verified state creation, valid reload, and safe recovery from corrupted JSON).
- **NTFS DACLs (`icacls` on `C:\ProgramData\PCWatch\state\agent-state.json`)**: **PASS** — `NT AUTHORITY\SYSTEM:(I)(F)` and `BUILTIN\Administrators:(I)(F)` (no `Users` or `Everyone` access).

---

## 5. Session 0 & Security Review
- **`WTSEnumerateSessionsW`**: **PASS** (skipping Session 0; reported `activeCount=1, totalSessions=2` on live host without interactive desktop assumptions).
- **Notifier Isolation**: `pcwatch-notifier.exe` remains deferred to Phase 12; zero `CreateProcessAsUserW` or desktop-interaction privileges exist in Phase 5.
- **Monitoring-Only Security Boundary**: Confirmed zero shutdown/restart/logoff, zero arbitrary shell/PowerShell execution, zero inbound listeners, and zero Phase 7 enrollment/heartbeat calls.

---

## 6. Remaining Limitations & Final Disposition
- Workstation reboot persistence was not executed (`START_TYPE: 2 AUTO_START` verified via `sc.exe qc`).
- `sc.exe delete PCWatchAgent` remains to be executed in Administrator PowerShell to remove the temporary test service registration while preserving `C:\ProgramData\PCWatch\`.

**Final Disposition: PASS WITH QUALIFICATIONS** (all live SCM, `LocalSystem`, 60s recovery, NTFS ACL, and Event Log checks passed; only workstation reboot and final `sc.exe delete` cleanup remain)

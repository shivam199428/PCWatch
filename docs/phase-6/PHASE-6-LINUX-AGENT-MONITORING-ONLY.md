# Phase 6 — Linux Agent (Monitoring Only) Report

## 1. Approved Documents & Phase 5 Components Reused
- Reviewed all 12 approved Phase 1 documents (`01`–`12`, especially `03`, `06`, `07`, `09`, `10`, `11`) and Phase 2–5 reports.
- Reused shared Go agent core in `d:\StatusMonitor\pcwatch-agent\`: `internal/agent`, `internal/config`, `internal/identity`, `internal/logging`, `internal/integration`, `internal/collectors/types.go`, and `internal/persistence/atomic.go`.

---

## 2. Go Version & Target Linux Distribution Matrix
- **Go Version**: **`go1.27.5`** (`golang.org/x/sys v0.30.0`, `github.com/google/uuid v1.6.0`).
- **Target Distribution Matrix**:
  - **Ubuntu 22.04 / 24.04 LTS**, **AlmaLinux 9 / 10 (RHEL-compatible)**, **Debian 12+**: `/etc/os-release` parsing unit-tested; `linux/amd64` and `linux/arm64` binaries compiled; **live Linux runtime / `systemd` execution is `BLOCKED` on this Windows 11 host (no WSL/Docker/Linux VM available)** and must be verified on target Linux hosts before claiming production certification.

---

## 3. Architecture, systemd Service & Restricted Account Design
- **Shared Entrypoint**: `cmd/pcwatch-agent/main.go` + `internal/config/defaults_{windows,linux}.go`, `internal/collectors/platform_{windows,linux}.go`, `internal/service/platform_{windows,linux}.go`.
- **systemd Service (`deployments/systemd/pcwatch-agent.service`)**:
  - `Type=simple`, `User=pcwatch`, `Group=pcwatch`, `Restart=on-failure`, `RestartSec=10s`, `KillSignal=SIGTERM`, `StandardOutput=journal`, `StandardError=journal`.
  - Hardening: `NoNewPrivileges=true`, `PrivateTmp=true`, `ProtectSystem=strict`, `ProtectHome=true`, `ProtectControlGroups=true`, `ProtectKernelModules=true`, `ProtectKernelLogs=true`, `LockPersonality=true`, `RestrictSUIDSGID=true`, `ReadWritePaths=/var/lib/pcwatch /var/log/pcwatch`, `RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX`.
  - `internal/service/service_linux.go` sends `sd_notify` (`READY=1`, `STOPPING=1`) over `NOTIFY_SOCKET` when running under systemd.
- **Explicit Phase 6 Exclusions**: Zero `polkit` poweroff/reboot rules, zero remote shutdown/reboot, zero arbitrary shell execution, and zero Phase 7 enrollment/heartbeat calls.

---

## 4. Linux Collectors & Cross-Platform Data Compatibility
- `internal/collectors/linux_parsers.go` (unit-tested) + `internal/collectors/collector_linux.go` (`//go:build linux`):
  - **OS**: `/etc/os-release` + `unix.Uname` (`Family = "LINUX"`).
  - **Hardware**: Read-only `/sys/class/dmi/id/{sys_vendor,product_name,product_serial,bios_vendor,bios_version}` (inaccessible fields like `product_serial` for non-root gracefully remain empty without failing collection).
  - **Uptime & Boot Time**: `/proc/uptime` (UTC `bootTimeUtc`, `uptimeSec`).
  - **CPU & RAM**: `/proc/stat` delta (`ComputeLinuxCPUPercent`) and `/proc/meminfo` (`MemTotal` / `MemAvailable`).
  - **Disk**: `/proc/mounts` filtered via `FilterRealLinuxMounts` (excluding `proc`, `sysfs`, `tmpfs`, `devtmpfs`, `cgroup`, `cgroup2`, `overlay`, `squashfs`, etc.) + `unix.Statfs`.
  - **Network & Sessions**: `net.Interfaces()` (IPv4/IPv6/MAC) and read-only `/run/systemd/sessions` summary.
- **Cross-Platform Contract**: Produces the exact same `collectors.Snapshot` JSON schema as Windows.

---

## 5. Linux Crash-Safe Local Persistence (`internal/persistence/atomic_linux.go`)
- Creates temp file in `/var/lib/pcwatch/` (`0600`), writes content, calls `tmpFile.Sync()` (`fsync`), atomically renames via `os.Rename`, and calls `dirHandle.Sync()` (`fsync` parent directory) with `0700` directory permissions.

---

## 6. Build, Tests & Verification Results
Executed on `2026-12-21` on Windows 11 `amd64`:
- **`go vet ./...`** (Windows) and **`GOOS=linux GOARCH=amd64 go vet ./...`**: **PASS** (0 issues).
- **`go test -v ./...`**: **9/9 PASS** (`1.460s`):
  - 6 shared/Windows tests (`TestConfigValidation`, `TestAtomicPersistenceAndCorruptionRecovery`, `TestDpapiLocalMachineRoundTripAndTamperRejection`, `TestAgentLifecycleTimeoutAndErrorTracking`, `TestLogRotationBoundsFileGrowth`, `TestWindowsCollectorLiveAndResourceFootprint`)
  - 3 new Linux parser & contract tests (`TestLinuxOsReleaseParsingForSupportedDistros`, `TestLinuxProcParsersAndPseudoFsFiltering`, `TestCrossPlatformSnapshotContractCompatibility`)
- **Cross-Compilation**:
  - `build/linux/pcwatch-agent-linux-amd64`: **PASS** (`3,690,656` bytes / ~3.5 MB)
  - `build/linux/pcwatch-agent-linux-arm64`: **PASS** (`3,539,104` bytes / ~3.4 MB)
- **Live Linux Runtime / `systemd` / Restricted `pcwatch` User Execution (`tests/linux_runtime_test.go`)**: **BLOCKED** on this Windows 11 host (no WSL, Docker, or Linux VM installed).

---

## 7. Phase 7 Prerequisites & Final Disposition
- **Phase 7 Prerequisites**: Run `go test -v ./...` and `systemd` service verification on a target Linux VM (Ubuntu/AlmaLinux/Debian) under the `pcwatch` user; then proceed with Phase 7 HTTPS enrollment & heartbeat integration.

**Final Disposition: PASS WITH QUALIFICATIONS** *(all Go unit, parser, cross-platform contract, `go vet`, and `linux/amd64` + `linux/arm64` cross-builds passed; live Linux `systemd` and restricted-user execution remain `BLOCKED` on this Windows-only host).*

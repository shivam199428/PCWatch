# Phase 6 — Linux Agent Live Runtime Verification Report

## 1. WSL2 & Docker Environment
- **Standalone WSL2 Distribution (`Ubuntu-24.04-PCWatch`)**: Installed `Ubuntu 24.04.5 LTS (Noble Numbat)` alongside `docker-desktop` (`docker-desktop` left completely untouched).
- **WSL2 Kernel & systemd**: `Linux egovhpd10 6.18.58.1-microsoft-standard-WSL2 #1 SMP PREEMPT_DYNAMIC`, **`PID 1: systemd`**, **`systemd 255 (255.4-1ubuntu8.17)`**, `systemctl is-system-running -> running` (via `/etc/wsl.conf` `[boot] systemd=true`).
- **Supplementary Docker Environment**: Docker Engine `29.10.2` (`desktop-linux`) used previously for `Debian 13`, `Debian 12`, and `AlmaLinux 10.3` container verification.
- **Go Toolchain**: `go1.27.5 linux/amd64` (native inside `Ubuntu-24.04-PCWatch`) and `go1.27.5 windows/amd64` (host).

---

## 2. Linux-Native Build & Unit/Runtime Tests (`Ubuntu-24.04-PCWatch`)
- **`go vet ./...`**: **PASS** (0 issues)
- **`go test -v ./...`**: **4/4 PASS** (`0.207s`):
  - `TestLinuxOsReleaseParsingForSupportedDistros` — **PASS**
  - `TestLinuxProcParsersAndPseudoFsFiltering` — **PASS**
  - `TestCrossPlatformSnapshotContractCompatibility` — **PASS**
  - `TestLinuxCollectorLiveAndAtomicPersistence` — **PASS** (`os=Ubuntu 24.04.5 LTS`, `durationMs=150`, `partialErrors=0`, `0600` state file permissions, corrupted state recovery, read-only dir failure preserving original state).
- **Native Binary**: `/usr/local/bin/pcwatch-agent` (`ELF 64-bit LSB executable, x86-64, statically linked, stripped`).

---

## 3. Restricted-User & Collector Verification
Executed `collect-once` as restricted non-root `pcwatch` (`uid=999(pcwatch) gid=989(pcwatch)`):
- **Ubuntu 24.04.5 LTS (WSL2)**: **PASS** (`150 ms`, `partialErrors=0`, `ram=7.5%`, `disk=100%` WSL2 mount, `sessions.activeCount=1`, `drwx------` state dir, `-rw-------` `agent-state.json`).
- **Previously Verified in Docker Containers**: `Debian 13` (`153 ms`, `partialErrors=0`), `Debian 12` (`154 ms`, `partialErrors=0`), `AlmaLinux 10.3` (`151 ms`, `partialErrors=0`).

---

## 4. `systemd` PID 1 Lifecycle & `Type=notify` Verification (`Ubuntu-24.04-PCWatch`)
- **`systemd-analyze verify /etc/systemd/system/pcwatch-agent.service`**: **PASS** (zero errors).
- **Startup & `Type=notify` Readiness**:
  - `systemctl start pcwatch-agent` -> `ActiveState=active`, `SubState=running`, `Type=notify`, `NotifyAccess=main`, `MainPID=11010`, `User=pcwatch`, `Group=pcwatch`, `Memory: 3.4M`, `CPU: 10ms`.
- **Graceful Shutdown (`SIGTERM` / `STOPPING=1`)**:
  - `systemctl stop pcwatch-agent` -> `Active: inactive (dead)`, `Deactivated successfully`, `Stopped pcwatch-agent.service`, zero orphan processes.
- **Restart & Controlled Failure Recovery (`Restart=on-failure`, `RestartSec=10s`)**:
  - `systemctl restart pcwatch-agent` -> `MainPID=11030`.
  - `kill -9 11030` -> `systemd[1]: Main process exited, code=killed, status=9/KILL` -> `Scheduled restart job, restart counter is at 1` -> restarted cleanly as `MainPID=11043` under `pcwatch:pcwatch` (`Memory: 2.9M`), with `/var/lib/pcwatch/state/agent-state.json` intact (`-rw------- 1 pcwatch pcwatch`).

---

## 5. Linux Distribution Support Matrix

| Distribution | Cross-Compile | Parser Tests | Live Container (`pcwatch`) | PID 1 `systemd` Lifecycle |
|---|---|---|---|---|
| **Ubuntu 24.04 LTS** | PASS | PASS | PASS | **PASS** (`Ubuntu-24.04-PCWatch` WSL2) |
| **Debian 12 (`bookworm`)** | PASS | PASS | PASS | NOT RUN (no systemd PID 1) |
| **Debian 13 (`trixie`)** | PASS | PASS | PASS | NOT RUN (no systemd PID 1) |
| **AlmaLinux 10.3** | PASS | PASS | PASS | NOT RUN (no systemd PID 1) |
| **Ubuntu 22.04 / AlmaLinux 9** | PASS | PASS | NOT RUN | NOT RUN |

---

## 6. Cross-Platform Regression & WSL2 Limitations
- Windows `go vet ./...`: **PASS** | `go test -v ./...`: **9/9 PASS** | `GOOS=windows GOARCH=amd64`, `GOOS=linux GOARCH=amd64`, `GOOS=linux GOARCH=arm64` builds: **ALL PASS**.
- **WSL2 Limitations**: WSL2 shares the Windows host kernel/network (`eth0` NAT/WSL bridge) and mounts Windows drives; production bare-metal/VM reboot & hardware DMI (`/sys/class/dmi/id/*`) behavior should still be spot-checked on a physical/VM Linux endpoint during Phase 14.

**Final Disposition: PASS WITH QUALIFICATIONS** *(full PID 1 `systemd` `Type=notify`, `SIGTERM`, `Restart=on-failure`, `journalctl`, and restricted `pcwatch` execution verified on `Ubuntu 24.04.5 LTS` WSL2; non-Ubuntu systemd VMs not yet booted).*

# PCWatch — Phase 14.1: Outstanding Deployment Verification & Closure

**Final Closure Disposition:** PASS WITH QUALIFICATIONS  
**Date:** 2026-12-22  
**Scope:** Phase 14.1 Verification, Hardening & Closure (Pre-Phase 15)

---

## 1. Executive Summary
Phase 14.1 closed the major staging, packaging, role-separation, and token-exposure gaps identified in the Phase 14 review:
- Built a versioned, non-SNAPSHOT staging release artifact: `pcwatch-backend-0.1.0.jar` (Java 21 LTS, Spring Boot 4.2.1 GA).
- Hardened enrollment token provisioning (`-token-file` in `pcwatch-agent` + `Read-Host -AsSecureString` & ACL-restricted temporary file in `install-windows-agent.ps1`).
- Executed a full live Linux staging deployment in WSL2 `Ubuntu-24.04-PCWatch` (`systemd 255` + `Java 21.0.13.1` + `Nginx 1.24.0` HTTPS + PostgreSQL `18.7` + React SPA + `.deb` agent enrollment + `kill -9` crash recovery + end-to-end smoke test).
- Verified `pcwatch-agent-0.5.0-1.x86_64.rpm` metadata, install, user/permissions, and removal in `almalinux:9`.
- **Remaining Unexecuted Items**: Live Windows 11 VM MSI (`msiexec /i`/`/fa`/`/x`), AlmaLinux 10 systemd VM, ARM64 VM runtime, and destructive Phase 12 OS reboot/shutdown tests remain `NOT EXECUTED` because no disposable Windows 11, AlmaLinux 10, or ARM64 VMs exist on this development host.

---

## 2. Original Phase 14 Qualifications
1. Live Windows MSI lifecycle (`msiexec /i`, `/fa`, `/x`, upgrade) on a disposable Windows VM.
2. Live RPM lifecycle on a RHEL-family VM.
3. Live Nginx HTTPS reverse-proxy + backend `systemd` staging smoke test.
4. Non-SNAPSHOT versioned release JAR.
5. Enrollment token CLI exposure in `install-windows-agent.ps1`.
6. Phase 12 deferred destructive OS power-operation verification on disposable VMs.

---

## 3. Verification Matrix

| Verification | Environment | Status | Evidence |
|---|---|---|---|
| MSI fresh install | Windows 11 disposable VM | NOT EXECUTED | No disposable Windows 11 VM available on host; WiX build + `msiexec /a` extraction verified |
| MSI upgrade | Windows 11 disposable VM | NOT EXECUTED | No disposable Windows 11 VM available on host |
| MSI repair | Windows 11 disposable VM | NOT EXECUTED | No disposable Windows 11 VM available on host |
| MSI uninstall | Windows 11 disposable VM | NOT EXECUTED | No disposable Windows 11 VM available on host |
| MSI silent install | Windows 11 disposable VM | NOT EXECUTED | No disposable Windows 11 VM available on host |
| DEB lifecycle | Ubuntu 24.04 (`Ubuntu-24.04-PCWatch`) | PASS | `dpkg -i`, `active` as `pcwatch`, `0700`/`0600` perms, `kill -9` recovery, upgrade/remove/reinstall state preservation |
| RPM lifecycle | `almalinux:9` container (no AlmaLinux 10 systemd VM) | PASS (Container) / NOT EXECUTED (AlmaLinux 10 VM) | `rpm -qip`, `rpm -Uvh`, `configuration valid`, `pcwatch` user/groups, `0700` dir, `rpm -e` passed in `almalinux:9`; systemd PID 1 on AlmaLinux 10 VM not executed |
| ARM64 package | Static verification (no ARM64 VM) | PASS (Static) / NOT EXECUTED (Runtime) | `pcwatch-agent_0.5.0-1_arm64.deb` & `pcwatch-agent-0.5.0-1.aarch64.rpm` built & checksummed; live ARM64 runtime not executed |
| Backend full Maven tests | Windows host + Docker Testcontainers | PASS | `mvn clean test`: **60 run, 0 failed, 0 errors, 16 skipped** (opt-in PG18 property tests run separately) |
| Versioned release JAR | Java 21 (`21.0.13.1`) & Maven | PASS | `pcwatch-backend-0.1.0.jar` built, started under Java 21, fail-closed prod verified (`FAIL_CLOSED_EXIT=1`) |
| Flyway V1–V8 | PostgreSQL 18.4 & 18.7 | PASS | Applied cleanly from empty DB as `pcwatch_migrator` (`FLYWAY_MIGRATIONS_APPLIED=8`) |
| Runtime role separation | PostgreSQL 18.4 & 18.7 | PASS | `pcwatch_migrator` migrates; `pcwatch_app` runs backend with `PCWATCH_FLYWAY_ENABLED=false`; `UPDATE`/`DELETE` on audit denied |
| Backup and restore | Disposable PostgreSQL 18.4 | PASS | `pg_dump -Fc` + `pg_restore` into `pcwatch_p14_restored` verified `restored_pcs = 2002` |
| Backend systemd | Ubuntu 24.04 (`Ubuntu-24.04-PCWatch`) | PASS | `pcwatch-server.service` `active` as `pcwatchsrv`, `127.0.0.1:8080`, `kill -9` recovered |
| Nginx HTTPS | Ubuntu 24.04 (`Ubuntu-24.04-PCWatch`) | PASS | `nginx -t`, `301` HTTP→HTTPS, HTTP/2 `200`, HSTS & security headers, `/api/` & `/actuator/health` proxied |
| Full application smoke test | Ubuntu 24.04 + PG 18.7 | PASS | `FULL_STAGING_SMOKE_TEST_PASSED=true` (HTTPS login, PC create, token, `-token-file` enroll, status, CSV report, `VALID` audit verify, health) |
| Windows remote power | Disposable Windows VM | NOT EXECUTED | Mocked `PowerExecutor` tests pass (13/13); no disposable Windows VM available for destructive OS reboot |
| Linux remote power | Disposable Linux VM | NOT EXECUTED | Mocked `PowerExecutor` tests pass (8/8); WSL2 host not rebooted |
| Enrollment token exposure review | Source/script review & test | PASS | Added `-token-file` in `main.go` and `Read-Host -AsSecureString` + ACL temp file cleanup in `install-windows-agent.ps1` |

---

## 4. VM Environment Details
- **Available**: WSL2 `Ubuntu-24.04-PCWatch` (`systemd 255`, `Java 21.0.13.1`, `Nginx 1.24.0`), Docker Desktop (`postgres:18-alpine` PG 18.7, `almalinux:9`), Host PostgreSQL `18.4` (`pg18_p14` disposable instance).
- **Unavailable**: Hyper-V (`Get-VM` absent), disposable Windows 11 VM, disposable AlmaLinux 10 VM, ARM64 VM.

## 5. Windows MSI Lifecycle Results
- Rebuilt `PCWatch-Agent-Setup-0.5.0.msi` (SHA-256: `11319F007CEBEEF2545FE7D4C0A68BB25EE550CC90C24F71CBE20BF3C333B06F`).
- Live `msiexec /i`, `/fa`, `/x`, and upgrade tests remain **NOT EXECUTED** (no disposable Windows 11 VM).

## 6. Linux DEB Lifecycle Results
- **PASS** in `Ubuntu-24.04-PCWatch`: fresh `dpkg -i`, `active` (`Type=notify`) under `pcwatch`, `700`/`600` permissions, `kill -9` automatic recovery (`Restart=on-failure`), HTTPS enrollment via `-token-file`, and `installationId` preservation across upgrade/remove/reinstall.

## 7. Linux RPM Lifecycle Results
- **PASS (Container)** in `almalinux:9`: `rpm -qip`, `rpm -qlp`, `rpm -Uvh`, `configuration valid`, `uid=998(pcwatch)` + `adm,systemd-journal` groups, `700 pcwatch:pcwatch /var/lib/pcwatch`, `rpm -e`. Full `systemd` PID 1 on AlmaLinux 10 VM remains **NOT EXECUTED**.

## 8. Backend Full Regression Results
- `mvn clean test`: **60 run, 0 failed, 0 errors, 16 skipped** (all 16 skipped are opt-in `-Dpcwatch.pg.url` / `-Dpcwatch.pg18.url` tests, which passed separately on PostgreSQL 18.4).

## 9. Release Artifact Version & Checksum
- Updated `backend/pom.xml` to `<version>0.1.0</version>` (non-SNAPSHOT staging release).
- **Artifact**: `D:\StatusMonitor\backend\target\pcwatch-backend-0.1.0.jar`
- **SHA-256**: `F6D6314BF5DE1828AB2262563CE213F84EC89DC97D0EB795E38B26341045DE1F`

## 10. Flyway Migration Identity Verification
- Verified `pcwatch_migrator` applies V1–V8 (`FLYWAY_MIGRATIONS_APPLIED=8`) and `pcwatch_app` runs `pcwatch-backend-0.1.0.jar` with `PCWATCH_FLYWAY_ENABLED=false` under `pcwatch-server.service`.

## 11. PostgreSQL Backup & Restore Results
- Verified `pg_dump -Fc` + `pg_restore` into `pcwatch_p14_restored` on PostgreSQL 18.4: `restored_pcs = 2002`, `BACKUP_RESTORE_VERIFIED=true`.

## 12. Nginx HTTPS & 13. Staging Smoke-Test Results
- Verified in `Ubuntu-24.04-PCWatch`: `HTTP_REDIRECT_CODE=301`, `NGINX_HTTPS_SPA_VERIFIED=true` (`HTTP/2 200`), `HTTPS_LOGIN_OK=true`, `HTTPS_PC_CREATED`, `-token-file` HTTPS enrollment, `DEB_AGENT_CRASH_RECOVERED=true`, `FULL_STAGING_SMOKE_TEST_PASSED=true`.

## 14. Phase 12 Deferred VM Verification
- **NOT EXECUTED** for destructive OS reboot/shutdown (no disposable Windows 11 / Linux VM provisioned for power-off). Automated mocked tests pass (Windows 13/13, Linux 8/8).

## 15. Enrollment Token Exposure Review & 16. Corrective Changes
- **Finding**: Passing `-EnrollmentToken` on the CLI exposes tokens in PowerShell history and process command lines.
- **Correction**:
  1. Added `-token-file` support in [main.go](file:///D:/StatusMonitor/pcwatch-agent/cmd/pcwatch-agent/main.go).
  2. Updated [install-windows-agent.ps1](file:///D:/StatusMonitor/pcwatch-agent/deploy/windows/install-windows-agent.ps1) to prefer `-InteractiveEnroll` (`Read-Host -AsSecureString`) or `-TokenFile`, writing to an ACL-restricted temporary file and deleting it in `finally`.
  3. Removed `-SNAPSHOT` from [pom.xml](file:///D:/StatusMonitor/backend/pom.xml) (`0.1.0`).

## 17. Artifact Inventory & Checksums

| Artifact | Arch | SHA-256 |
|---|---|---|
| `D:\StatusMonitor\backend\target\pcwatch-backend-0.1.0.jar` | JVM (Java 21) | `F6D6314BF5DE1828AB2262563CE213F84EC89DC97D0EB795E38B26341045DE1F` |
| `D:\StatusMonitor\pcwatch-agent\build\windows\PCWatch-Agent-Setup-0.5.0.msi` | `x64` | `11319F007CEBEEF2545FE7D4C0A68BB25EE550CC90C24F71CBE20BF3C333B06F` |
| `D:\StatusMonitor\pcwatch-agent\build\linux-packages\pcwatch-agent_0.5.0-1_amd64.deb` | `amd64` | `e311a20288ae8ecee0d928b07ae4cabc2e07124564beff00a67eefd457086970` |
| `D:\StatusMonitor\pcwatch-agent\build\linux-packages\pcwatch-agent_0.5.0-1_arm64.deb` | `arm64` | `94ab4ef6a99154a0380b41584969f929ab1f9ebb0a20daca3e6ab480e85a7593` |
| `D:\StatusMonitor\pcwatch-agent\build\linux-packages\pcwatch-agent-0.5.0-1.x86_64.rpm` | `x86_64` | `766732c6edf9d9bdbbcc6a86248546d004b86313e7068d1c998ea9acfcd3d3f8` |
| `D:\StatusMonitor\pcwatch-agent\build\linux-packages\pcwatch-agent-0.5.0-1.aarch64.rpm` | `aarch64` | `1b95beb7f0b05ec64e6f54c53611a2afa7e428ab1e0976017948aaaacadef262` |

## 18. Exact Commands & 19. Evidence
- Staging end-to-end: `stage_verify.sh` in `Ubuntu-24.04-PCWatch` + `postgres:18-alpine` → `FULL_STAGING_SMOKE_TEST_PASSED=true`
- RPM check: `docker run --rm ... almalinux:9 ... rpm -Uvh ...` → exit `0`
- Backend regression: `mvn clean test` → `Tests run: 60, Failures: 0, Errors: 0, Skipped: 16`

## 20. Remaining Limitations & 21. Production Readiness
- Disposable Windows 11 VM (MSI install/repair/upgrade/uninstall + destructive reboot), AlmaLinux 10 systemd VM, and ARM64 VM runtime remain `NOT EXECUTED` until those VMs are provisioned.
- Staging architecture, security controls, role separation, Nginx HTTPS, and Linux DEB/systemd lifecycle are verified ready.

## 22. Final Phase 14 Closure Recommendation
**PASS WITH QUALIFICATIONS** — Core staging deployment, Nginx HTTPS, backend systemd (`Java 21`), Flyway role separation (`PG 18.x`), DEB lifecycle, RPM container install, token hardening, and full backend regression are verified; disposable Windows 11, AlmaLinux 10, and ARM64 VM runtime checks remain explicitly deferred.

# PCWatch — Phase 14: Installers & Deployment Report

**Disposition:** PASS WITH QUALIFICATIONS  
**Date:** 2026-12-22  
**Scope:** Phase 14 (Windows MSI, Linux DEB/RPM, Production Backend JAR & systemd, PostgreSQL 18.4 Initialization/Backup/Restore, Nginx + React SPA, Deployment Automation)

---

## 1. Executive Summary
Phase 14 delivers production-ready installers, packaging, configuration templates, database lifecycle scripts, and deployment automation for PCWatch:
- **Windows MSI**: `PCWatch-Agent-Setup-0.5.0.msi` built with WiX Toolset v7.0.1 (`WixToolset.Util.wixext`), registering `PCWatchAgent` (`LocalSystem`, `Automatic`, 60s SCM restart recovery), installing `pcwatch-notifier.exe`, and preserving `C:\ProgramData\PCWatch\` across upgrades and uninstalls.
- **Linux DEB & RPM**: `pcwatch-agent_0.5.0-1_amd64.deb`, `pcwatch-agent_0.5.0-1_arm64.deb`, `pcwatch-agent-0.5.0-1.x86_64.rpm`, and `pcwatch-agent-0.5.0-1.aarch64.rpm` built with `nfpm` v2.49.2, bundling `pcwatch-agent`, `pcwatch-agent.service` (`Type=notify`, `User=pcwatch`, `NoNewPrivileges=yes`), `50-pcwatch.rules` (`polkit`), and `config|noreplace` `/etc/pcwatch/agent-config.json`.
- **Backend, PostgreSQL 18.4 & Nginx**: Reproducible Spring Boot 4.2.1 executable JAR, `pcwatch-server.service`, `application-prod.yml`, `init-roles.sql` (`pcwatch_migrator` + `pcwatch_app`), `backup-pcwatch.sh` / `restore-pcwatch.sh`, `pcwatch.conf` (TLS 1.2/1.3, SPA fallback, `/api/` reverse proxy), and `deploy-pcwatch.sh`.

**Qualification**: End-to-end Linux `.deb` install/systemd/upgrade/remove was live-verified in WSL2 `Ubuntu-24.04-PCWatch`, and PostgreSQL 18.4 role separation, Flyway V1–V8, fail-closed prod JAR, and `pg_dump`/`pg_restore` were live-verified on an isolated PostgreSQL 18.4 instance. Live Windows MSI installation (`msiexec /i`), RPM installation on AlmaLinux 10, and destructive OS reboot/shutdown on disposable Windows/Linux VMs remain **NOT EXECUTED** on the development host and are documented in Section 21.

---

## 2. Pre-Implementation Findings
- `pcwatch-agent/cmd/pcwatch-agent/main.go` already supports `version`, `validate-config`, `enroll`, and `run` subcommands (`-config`, `-base-dir`, `-server`, `-token`, `-ca-cert`).
- `backend/src/main/resources/application.yml` externalizes all secrets (`PCWATCH_JWT_SIGNING_SECRET`, `PCWATCH_TOTP_ENC_KEY`, `PCWATCH_DB_PASSWORD`) and fails closed when `PCWATCH_ENV=prod`.
- `dpkg-deb` and `systemd 255` were available in WSL2 `Ubuntu-24.04-PCWatch`; `nfpm` v2.49.2 (for DEB + RPM) and `WiXToolset.WiXCLI` v7.0.1.0 (for Windows MSI) were installed cleanly.

---

## 3. Final Deployment Architecture
- **Edge Endpoints**: Windows (`PCWatch-Agent-Setup-0.5.0.msi`, `LocalSystem` service + `pcwatch-notifier.exe`) & Linux (`.deb`/`.rpm`, `pcwatch` user, `systemd Type=notify`, `polkit`) initiate **outbound-only HTTPS** (`:443`) to Nginx. Zero inbound agent ports.
- **Central Server**: Nginx (`:443` TLS 1.2/1.3 + `:80 -> :443` redirect) serves React `dist/` and proxies `/api/` and `/actuator/health` to Spring Boot (`127.0.0.1:8080`, `pcwatchsrv` user, `CAP_NET_RAW` for ICMP).
- **Database**: PostgreSQL 18.x (`127.0.0.1:5432`, `pcwatch_migrator` for Flyway, `pcwatch_app` for runtime).

---

## 4. Windows MSI Design
- **Files**: [PCWatchAgent.wxs](file:///D:/StatusMonitor/pcwatch-agent/deploy/windows/PCWatchAgent.wxs), [build-msi.ps1](file:///D:/StatusMonitor/pcwatch-agent/deploy/windows/build-msi.ps1), [agent-config.default.json](file:///D:/StatusMonitor/pcwatch-agent/deploy/windows/agent-config.default.json), [install-windows-agent.ps1](file:///D:/StatusMonitor/pcwatch-agent/deploy/windows/install-windows-agent.ps1), [uninstall-windows-agent.ps1](file:///D:/StatusMonitor/pcwatch-agent/deploy/windows/uninstall-windows-agent.ps1).
- **Artifact**: `D:\StatusMonitor\pcwatch-agent\build\windows\PCWatch-Agent-Setup-0.5.0.msi` (SHA-256: `6299189556C438A7532B2DF20A5EC63CB516449FA77D553E4370F897D5F77EF6`).
- **Upgrades & Data Preservation**: `MajorUpgrade` prevents downgrades; `CmpDefaultConfig`, `CmpStateDir`, and `CmpLogsDir` are marked `Permanent="yes"` (`NeverOverwrite="yes"`), preserving `agent-state.json`, DPAPI credentials, `pending-heartbeats.json`, `command-state.json`, and `agent-config.json` across upgrades and uninstalls. Explicit purge requires `-PurgeData` + typing `PURGE`.

---

## 5. Linux DEB & RPM Design
- **Files**: [nfpm.yaml](file:///D:/StatusMonitor/pcwatch-agent/deploy/linux/nfpm.yaml), [build-linux-packages.sh](file:///D:/StatusMonitor/pcwatch-agent/deploy/linux/build-linux-packages.sh), [pcwatch-agent.service](file:///D:/StatusMonitor/pcwatch-agent/deploy/linux/pcwatch-agent.service), [50-pcwatch.rules](file:///D:/StatusMonitor/pcwatch-agent/deploy/linux/50-pcwatch.rules), [agent-config.default.json](file:///D:/StatusMonitor/pcwatch-agent/deploy/linux/agent-config.default.json), and `scripts/{preinstall,postinstall,preremove,postremove}.sh`.
- **Artifacts** (`D:\StatusMonitor\pcwatch-agent\build\linux-packages\`):
  - `pcwatch-agent_0.5.0-1_amd64.deb` (SHA-256: `dfb90574d3d8fd2174db5342837f88acce7c223d6cfd0cde440f90957f494fbe`)
  - `pcwatch-agent_0.5.0-1_arm64.deb` (SHA-256: `3df0ccab13160f998bd33472458116a91d4ee00e832fd58e09203c4c84d56aaa`)
  - `pcwatch-agent-0.5.0-1.x86_64.rpm` (SHA-256: `f8a2bff4c51f40ebf835b24973d90b68c171632f3a67ccff00171f1c2a85db6f`)
  - `pcwatch-agent-0.5.0-1.aarch64.rpm` (SHA-256: `6ec0ac5a3275d4dacc2ae0a8e5176774b51721a67056b03db6454219d543ca6e`)

---

## 6. Backend Deployment Design
- **Artifact**: `D:\StatusMonitor\backend\target\pcwatch-backend-0.1.0-SNAPSHOT.jar` (SHA-256: `C82A71F43F86BA3791F821368E79847CE97D26C3A1887C485113F95D4676C147`).
- **Config & Service**: [application-prod.yml](file:///D:/StatusMonitor/deploy/backend/application-prod.yml), [pcwatch-server.env.example](file:///D:/StatusMonitor/deploy/backend/pcwatch-server.env.example), [pcwatch-server.service](file:///D:/StatusMonitor/deploy/backend/pcwatch-server.service). Binds strictly to `127.0.0.1:8080`, disables Swagger in prod (`PCWATCH_SWAGGER_ENABLED=false`), and runs under unprivileged `pcwatchsrv` with `CAP_NET_RAW`.

---

## 7. PostgreSQL Production Initialization
- [init-roles.sql](file:///D:/StatusMonitor/deploy/postgres/init-roles.sql): Creates `pcwatch_migrator` (schema owner, runs Flyway V1–V8) and `pcwatch_app` (least-privilege runtime role; cannot `UPDATE`/`DELETE` audit logs).

---

## 8. Nginx & Frontend Deployment
- [pcwatch.conf](file:///D:/StatusMonitor/deploy/nginx/pcwatch.conf): Serves `D:\StatusMonitor\frontend\dist` at `/var/www/pcwatch/dist`, proxies `/api/` (`300s` read timeout, `15m` max body for Excel imports) and `/actuator/health` to `127.0.0.1:8080`, and applies HSTS, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, and `Referrer-Policy`.

---

## 9. TLS & Certificate Provisioning
- Supports publicly trusted or internal enterprise CA certificates (`/etc/pki/tls/certs/pcwatch.crt`, `/etc/pki/tls/private/pcwatch.key` `0600`).
- Agents trust internal CAs via `-ca-cert` / `caCertPath` in `agent-config.json` (never disabling TLS verification).

---

## 10. Firewall & Network Requirements

| Direction | Source | Destination | Port / Protocol | Purpose |
|---|---|---|---|---|
| Inbound | Admin Browsers / Endpoints | Central Nginx | `443/TCP` (HTTPS) | Web UI & Agent REST (`enroll`, `heartbeat`, `commands`) |
| Inbound | Admin Browsers | Central Nginx | `80/TCP` (HTTP) | Redirects `301` to `443/TCP` |
| Outbound | Central Backend (`pcwatchsrv`) | Managed Endpoints | `ICMP` (Echo) | Independent central reachability probing |
| Localhost | Nginx | Spring Boot Backend | `127.0.0.1:8080/TCP` | Reverse proxy (not exposed externally) |
| Localhost | Spring Boot Backend | PostgreSQL 18.x | `127.0.0.1:5432/TCP` | Database access (not exposed externally) |

---

## 11. Secret Provisioning
- All secrets (`PCWATCH_DB_PASSWORD`, `PCWATCH_JWT_SIGNING_SECRET`, `PCWATCH_TOTP_ENC_KEY`, `PCWATCH_COMMAND_SIGNING_KEYSTORE_PASSWORD`) live exclusively in `/etc/pcwatch-server/pcwatch-server.env` (`0600`, `pcwatchsrv:pcwatchsrv`) and `/etc/pcwatch-server/command-signing.p12` (`0400`). Verified that missing secrets in `prod` cause immediate startup failure (`FAIL_CLOSED_EXIT=1`).

---

## 12. Installation Instructions (Copy-Paste Ready)

**Central Server (Linux)**:
```bash
sudo -u postgres psql -f deploy/postgres/init-roles.sql
sudo -u postgres createdb -O pcwatch_migrator pcwatch
sudo cp deploy/backend/application-prod.yml /etc/pcwatch-server/
sudo cp deploy/backend/pcwatch-server.env.example /etc/pcwatch-server/pcwatch-server.env
sudo chmod 0600 /etc/pcwatch-server/pcwatch-server.env
sudo cp deploy/backend/pcwatch-server.service /etc/systemd/system/
sudo cp deploy/nginx/pcwatch.conf /etc/nginx/conf.d/pcwatch.conf
sudo BACKEND_JAR_SRC=/tmp/pcwatch-backend-0.1.0-SNAPSHOT.jar FRONTEND_DIST_SRC=/tmp/dist PCWATCH_MIGRATOR_PASSWORD='<pw>' bash deploy/scripts/deploy-pcwatch.sh
```

**Windows Agent (Elevated PowerShell)**:
```powershell
.\install-windows-agent.ps1 -MsiPath .\PCWatch-Agent-Setup-0.5.0.msi -ServerUrl "https://pcwatch.egov.cdac.in" -EnrollmentToken "pcw_enr_..."
```

**Linux Agent (Debian/Ubuntu or RHEL/AlmaLinux)**:
```bash
sudo dpkg -i pcwatch-agent_0.5.0-1_amd64.deb   # or: sudo rpm -Uvh pcwatch-agent-0.5.0-1.x86_64.rpm
sudo /usr/local/bin/pcwatch-agent -config /etc/pcwatch/agent-config.json -server https://pcwatch.egov.cdac.in -token pcw_enr_... enroll
sudo systemctl restart pcwatch-agent.service
```

---

## 13. Upgrade Instructions
- **Backend/Frontend**: Run [deploy-pcwatch.sh](file:///D:/StatusMonitor/deploy/scripts/deploy-pcwatch.sh) (takes pre-upgrade backup, runs Flyway as `pcwatch_migrator`, swaps JAR, syncs `dist/`, reloads Nginx, restarts `pcwatch-server.service`, polls `/actuator/health`).
- **Windows Agent**: Run `msiexec /i PCWatch-Agent-Setup-<new>.msi /qn /norestart /l*v upgrade.log` (or `install-windows-agent.ps1`). Existing state, DPAPI credentials, and `installationId` are preserved.
- **Linux Agent**: Run `sudo dpkg -i pcwatch-agent_<new>_amd64.deb` or `sudo rpm -Uvh pcwatch-agent-<new>.x86_64.rpm`. `/var/lib/pcwatch` and `/etc/pcwatch/agent-config.json` are preserved.

---

## 14. Rollback & Recovery Procedures
- **Application Rollback**: Restore prior `pcwatch-backend.jar` + `dist/` and restart `pcwatch-server.service`.
- **Database Rollback**: Flyway down-migrations are prohibited. Restore the pre-upgrade `pg_dump -Fc` archive via [restore-pcwatch.sh](file:///D:/StatusMonitor/deploy/postgres/restore-pcwatch.sh) or apply a forward-fix migration.

---

## 15. Backup & Restore Procedures
- [backup-pcwatch.sh](file:///D:/StatusMonitor/deploy/postgres/backup-pcwatch.sh) writes `pg_dump -Fc` + `.sha256` and validates readability with `pg_restore --list`.
- [restore-pcwatch.sh](file:///D:/StatusMonitor/deploy/postgres/restore-pcwatch.sh) verifies `.sha256` and executes `pg_restore --clean --if-exists --no-owner`.

---

## 16. Test Environment Details
- **Host**: Windows 11/10 (`go1.27.5 windows/amd64`, WiX Toolset `7.0.1.0`, Java 25/21 target, Maven, Node/Vite).
- **Linux Verification**: WSL2 `Ubuntu-24.04-PCWatch` (`systemd 255`, `dpkg`, `nfpm` v2.49.2, `go1.27.5 linux/amd64`).
- **Database**: Isolated disposable PostgreSQL `18.4` (`127.0.0.1:5433`, stopped and removed after tests) + Docker Testcontainers `postgres:16-alpine`.

---

## 17. Exact Commands Executed & 18. Test Results

| Check | Exact Command | Observed Result |
|---|---|---|
| **Windows MSI Build & Extract** | `build-msi.ps1 -Version "0.5.0"` + `msiexec /a ... TARGETDIR=...` | **PASS** — `PCWatch-Agent-Setup-0.5.0.msi` built & extracted (`pcwatch-agent.exe`, `pcwatch-notifier.exe`, `agent-config.json`) |
| **Linux DEB/RPM Build** | `bash build-linux-packages.sh` (`nfpm` v2.49.2) | **PASS** — 4 packages (`amd64`/`arm64` `.deb` & `.rpm`) + `SHA256SUMS` |
| **Linux DEB Live Lifecycle (WSL2)** | `bash verify_deb.sh` in `Ubuntu-24.04-PCWatch` | **PASS** — `active` under `pcwatch`, `700`/`600` perms, `installationId` preserved across upgrade, remove, and reinstall |
| **Backend Production JAR** | `mvn clean package -DskipTests` | **PASS** — executable JAR built (`SHA256: C82A71F4...4676C147`) |
| **Prod Fail-Closed Check** | `java -jar pcwatch-backend-0.1.0-SNAPSHOT.jar --pcwatch.environment=prod ...` | **PASS** — `FAIL_CLOSED_EXIT=1` (rejected missing prod secrets) |
| **PG 18.4 Roles + Backup/Restore** | `pcwatch_migrator` V1–V8 + `pcwatch_app` `ReportingAndAuditPg18IntegrationTest` + `pg_dump`/`pg_restore` | **PASS** — **1/1 test passed**, `restored_pcs = 2002`, `BACKUP_RESTORE_VERIFIED=true` |
| **Go Vet & Tests (Win & Linux)** | `go vet ./... ; go test -v ./...` (Win + WSL2) | **PASS** — Win **13/13**, Linux **8/8** |
| **Frontend Checks** | `npx vitest run ; npx tsc -b ; npm run build` | **PASS** — **8/8 Vitest**, `tsc -b` 0 errors, `vite build` succeeded |

---

## 19. Logs & Artifacts
- Windows MSI: `D:\StatusMonitor\pcwatch-agent\build\windows\PCWatch-Agent-Setup-0.5.0.msi`
- Linux Packages: `D:\StatusMonitor\pcwatch-agent\build\linux-packages\` (`*.deb`, `*.rpm`, `SHA256SUMS`)
- Backend JAR: `D:\StatusMonitor\backend\target\pcwatch-backend-0.1.0-SNAPSHOT.jar`
- Frontend Bundle: `D:\StatusMonitor\frontend\dist\`
- Deployment Templates & Scripts: `D:\StatusMonitor\deploy\{backend,nginx,postgres,scripts}\`

---

## 20. Known Limitations & 21. Deferred Verification
- **NOT EXECUTED on Development Host**:
  - Live `msiexec /i` / `msiexec /fa` / `msiexec /x` service registration, SCM recovery, and upgrade on a disposable Windows 10/11 VM (verified via WiX build + `msiexec /a` extraction only to protect the host).
  - Live `rpm -Uvh` installation on AlmaLinux 10 / RHEL and Debian 12/13 VMs.
  - Live Nginx HTTPS reverse-proxy smoke test and destructive OS shutdown/restart on disposable Windows and Linux VMs (Phase 12 deferred VM verification).

---

## 22. Security Observations & 23. Production Readiness Assessment
- No secrets exist in JARs, `dist/`, MSIs, DEBs, RPMs, or Git-tracked templates.
- `pcwatch_app` is strictly least-privilege; `pcwatch-agent.service` runs unprivileged (`pcwatch`) with `NoNewPrivileges=yes` and narrow `polkit` rules.
- Ready for staging/disposable-VM validation using the copy-paste procedures in Section 12.

---

## 24. Final Disposition
**PASS WITH QUALIFICATIONS** — All Windows MSI, Linux DEB/RPM, backend production JAR, PostgreSQL 18.4 role separation + backup/restore, Nginx/systemd/automation artifacts, and WSL2 `.deb` live lifecycle checks passed; disposable Windows/AlmaLinux VM MSI/RPM installs and live VM power-off tests remain deferred until disposable VMs are provisioned.

> **Phase 14.1 Closure Update (2026-12-22):** See [PHASE-14.1-VERIFICATION-AND-CLOSURE.md](file:///D:/StatusMonitor/docs/PHASE-14.1-VERIFICATION-AND-CLOSURE.md) for the subsequent staging Nginx HTTPS, `pcwatch-server.service` systemd, `almalinux:9` RPM, `-token-file` hardening, and `0.1.0` release JAR verification (**Final Closure Disposition: PASS WITH QUALIFICATIONS**).

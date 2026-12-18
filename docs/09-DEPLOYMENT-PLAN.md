# 09 — Deployment Plan

## 1. Central Server Deployment Architecture

For ~2,000 endpoints, a **single well-sized central server** running the **Spring Boot 4.x GA (4.2.x+ evaluated, Java 21 LTS)** modular monolith, **Nginx**, and **PostgreSQL** is sufficient, reliable, and easy to operate.

```mermaid
flowchart TB
    subgraph CentralVM["Central PCWatch Server (Enterprise Linux)"]
        NGINX["Nginx :443 (TLS 1.2/1.3)<br/>Serves React 19 Dist + Proxies /api"]
        APP["Spring Boot 4.x GA (Java 21 LTS) :8080<br/>systemd: pcwatch-server.service<br/>Ed25519 Keystore (LoadCredentialEncrypted)"]
        PG["PostgreSQL :5432<br/>Daily UTC Partitioned Telemetry + State"]
    end

    BACKUP["Off-Server Backup Storage (NAS, 500 GB+)<br/>pg_basebackup / WAL + WORM Audit Exports"]
    DNS["Internal DNS: pcwatch.egov.cdac.in"]

    DNS --> NGINX
    NGINX --> APP
    APP --> PG
    PG --> BACKUP
```

### 1.1 Central Server & Backup Sizing (2,000 Endpoints)

| Storage / Compute Tier | Recommended Spec | Basis & Assumptions |
|---|---|---|
| **vCPU** | **8 vCPU** | ~33.3 heartbeats/sec + ~16.7 ICMP probes/sec (100 bounded concurrency) + reporting + PG workers. |
| **RAM** | **16 GB** | JVM Heap: 4 GB, PostgreSQL `shared_buffers`: 4 GB, OS/Page Cache: 6 GB, Nginx/OS: 2 GB. |
| **Primary Server Storage** | **250 GB NVMe/SSD** | ~23–30 GB raw 30+ UTC day partitions (`pc_heartbeat` + `pc_ping_history`) + ~0.5 GB dedup + ~6 GB aggregates/audit/sessions + ~16 GB WAL/temp + ~20 GB OS/app logs (~65–73 GB active, >3x headroom). |
| **Off-Server Backup Storage** | **500 GB+ NAS / Backup** | Separate off-server storage for daily PostgreSQL backups, WAL archives, and hash-chained audit exports with closing `(chain_seq, record_hash)` checkpoints. |

---

## 2. Central Server Operations & Partition Retention

- **DB Roles**: `pcwatch_migrator` runs Flyway migrations and seeds `audit_chain_head`; `pcwatch_app` runs the Spring Boot service with `SELECT, INSERT` only on audit tables and `SELECT` + column-level `UPDATE (last_seq, last_hash, updated_at)` only on `audit_chain_head`.
- **Signing Key Protection**: Ed25519 command-signing PKCS#12 keystore stored with `0400` permissions and decrypted at boot via `systemd` `LoadCredentialEncrypted` (or on-prem Vault).
- **Daily Partition & Retention Jobs**:
  - **Pre-Creation**: Idempotent job (`CREATE TABLE IF NOT EXISTS`) runs on backend startup and daily at `00:05 UTC` to pre-create partitions **14 days ahead** (`[YYYY-MM-DD 00:00:00Z, YYYY-MM-(DD+1) 00:00:00Z)`).
  - **Retention**: Retains **at least 30 complete UTC calendar days** of raw telemetry. On UTC day `D`, only partitions with `partition_date < D - 30 days` are eligible for `DROP TABLE IF EXISTS`, and **only after** `pc_aggregation_job_log` confirms `status = 'COMPLETED'` for both `UPTIME_DAILY` and `PING_DAILY` on that date.
  - **Outage/Failure Recovery**: If the backend is offline or aggregation fails, retention skips ineligible partitions and catches up idempotently on the next successful run.

---

## 3. Manual Agent Deployment (Mandatory Primary Method)

### 3.1 Windows Manual Installation (`PCWatch-Agent-Setup.msi`)
1. Copy `PCWatch-Agent-Setup.msi` (and internal CA cert if needed) to target Windows 10/11 PC.
2. Double-click MSI (standard **UAC elevation** prompt).
3. **MSI Wizard**:
   - **Service Account**: `LocalSystem` (recommended default — full `pcwatch-notifier.exe` Session-0 countdown UI) or `Custom Service Account` (credentials passed directly to Windows SCM, never plaintext; uses non-blocking `WTSSendMessageW` message fallback—not equivalent to the interactive countdown UI—without requiring `SeTcbPrivilege`).
   - **Server URL & Enrollment Token**: Enter `https://pcwatch.egov.cdac.in` and enrollment token.
   - **Connectivity Test & Registration**: Runs `pcwatch-agent.exe enroll --test` to verify TLS trust and enroll.
   - **Service Verification**: Installs `PCWatchAgent` (`Automatic`), starts it, and installs `pcwatch-notifier.exe` for Session-0-safe read-only named-pipe user notifications.

### 3.2 Linux Manual Installation
1. Copy release tarball/package (with Ed25519-signed manifest) to target Linux PC and run:
   ```bash
   sudo ./install.sh --server-url https://pcwatch.egov.cdac.in --token pcw_enr_...
   ```
2. **Installer Actions**:
   - Verifies binary SHA-256 and `minSupportedVersion` against the Ed25519-signed release manifest.
   - Creates `pcwatch` system user (`--system --no-create-home --shell /usr/sbin/nologin`) and adds to `systemd-journal` / `adm`.
   - Installs `/usr/local/bin/pcwatch-agent` and `/etc/polkit-1/rules.d/50-pcwatch.rules` (validated against target distro `polkit` version in Phase 6/14).
   - Enrolls and writes `/etc/pcwatch/credentials.json` (`0600`, `pcwatch:pcwatch`).
   - Enables `/etc/systemd/system/pcwatch-agent.service` with `NoNewPrivileges=yes`, `ProtectSystem=strict`, `ProtectHome=yes`, `PrivateTmp=yes`, and `RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX`.
3. **Verification**: `systemctl status pcwatch-agent` and `journalctl -u pcwatch-agent -n 50`.

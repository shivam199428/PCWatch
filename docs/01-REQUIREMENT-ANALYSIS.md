# 01 — Requirement Analysis

## 1. Purpose & Scope

**PCWatch** is an enterprise-grade, on-premises PC monitoring, uptime analytics, and authorized remote power-management platform. It is designed to centrally monitor approximately **2,000 Windows (10/11) and Linux** computers within an organization's private network, with architectural headroom to scale to 5,000+ endpoints.

### Core Capabilities
1. **PC Inventory Management**: Maintain a central registry of organizational PCs via Excel import, manual registration, bulk registration, and agent-assisted enrollment—without requiring Active Directory administration.
2. **Hybrid Monitoring**: Combine lightweight endpoint agents (primary source of system/OS telemetry) with independent central ICMP Ping probing (supplementary network reachability check).
3. **Uptime & Session Analytics**: Track boot times, operating sessions, CPU/RAM/disk utilization (where enabled), and power events with explicit confidence classification.
4. **Office Hours & After-Hours Analytics**: Identify PCs running outside configured office hours, overnight, on weekends, and during public holidays, distinguishing confirmed operating time from telemetry gaps.
5. **Authorized Remote Power Management**: Execute and schedule remote shutdown and restart operations (single or bulk) with strict RBAC, step-up MFA, Ed25519 cryptographic command verification, fresh pre-execution authorization for scheduled commands, confirmation workflows, Session-0-safe active-user notification, and tamper-evident hash-chained audit trails.
6. **Agent Lifecycle Management**: Support manual installation (`PCWatch-Agent-Setup.msi` on Windows; package/script on Linux), health monitoring, configuration updates, signed release upgrades with rollback protection, credential rotation, and revocation.

---

## 2. Organizational & Environmental Constraints

| Constraint / Fact | Detail | Architectural Impact |
|---|---|---|
| **Network** | Private on-premises organizational network (`10.x.x.x` space) | All communication stays on-prem; internal CA TLS certificates supported. |
| **Active Directory** | Domain `EGOV` (`egov.cdac.in`), DC `EGOV-DC` (`10.208.22.23`) | AD exists, **but** developer has no AD admin, no Domain Admin, no GPO, no LDAP service account, and no IT deployment tools. |
| **Deployment Mandate** | Manual installation using local administrator credentials | **Zero core dependency on AD, GPO, or IT-managed deployment.** AD/LDAP integration is strictly an optional future enhancement. |
| **Firewall / ICMP Policy** | Organizational firewalls may block ICMP on some or all subnets | Agent monitoring must function independently if ICMP is blocked. Repeated ICMP timeouts with a healthy agent must **not** be falsely classified as `ICMP_BLOCKED` without explicit evidence. |
| **Existing Inventory** | An Excel file containing PC IP addresses is available | Excel import must support configurable column mapping, IP validation, duplicate-IP detection, and clear separation from agent enrollment status. |

---

## 3. Functional Requirements

### 3.1 Inventory & Discovery (FR-INV)
- **FR-INV-01**: Import PC records from `.xlsx`/`.csv` files with configurable column mapping, preview, row-level validation (IPv4 format, duplicate IPs, required fields), and import history tracking.
- **FR-INV-02**: Support manual single-PC registration and editing (hostname, IP, OS, department, location, asset number, assigned user, remarks).
- **FR-INV-03**: Support explicit agent enrollment and linking—never auto-linking solely by mutable hostname or MAC address; ambiguous matches enter an admin review queue (`PENDING_LINK`) while preserving telemetry.
- **FR-INV-04**: Explicitly separate **Inventory Registration Status**, **Agent Enrollment Status**, and **Live Monitoring Status** (an imported IP does not imply an installed agent or online PC).
- **FR-INV-05**: Never use IP address, hostname, or MAC address as the primary unique device identity (use immutable `pc_id` UUID + `agent_id` UUID). Support changing IPs and duplicate-IP conflict handling.

### 3.2 Hybrid Monitoring & Status Calculation (FR-MON)
- **FR-MON-01**: Agents send idempotent HTTPS heartbeats every **60 seconds** (configurable) containing a stable `heartbeatIdempotencyKey`, uptime, boot time, OS info, IP/MAC, agent version/health, and optional CPU/RAM/disk metrics.
- **FR-MON-02**: Backend executes asynchronous, concurrency-controlled ICMP Ping probes every **120 seconds** (2 minutes, configurable) with configurable timeout and retry count.
- **FR-MON-03**: Maintain independent fields for `agent_status`, `network_status` (`REACHABLE`, `TIMEOUT`, `HOST_UNREACHABLE`, `PROBE_ERROR`, `ICMP_BLOCKED`, `UNKNOWN`), `power_state`, and `overall_status` (`ONLINE`, `OFFLINE`, `UNREACHABLE`, `STALE`, `AGENT_ERROR`, `SLEEPING`, `UNKNOWN`).
- **FR-MON-04**: Never fabricate `SHUTDOWN` events from missing heartbeats or failed pings; distinguish confirmed OS power events from inferred/unknown states and expire stale `SLEEPING` states after a configurable threshold (72h).
- **FR-MON-05**: Track Windows power events (startup, shutdown, restart, sleep, resume, hibernate) and Linux systemd/logind power events with confidence levels.

### 3.3 Office Hours & After-Hours Analytics (FR-ANA)
- **FR-ANA-01**: Configure global, department-specific, and location-specific office schedules (working days, open/close times, time zone), public holidays, and maintenance windows.
- **FR-ANA-02**: Detect PCs actively running outside office hours, overnight, on weekends, and on holidays.
- **FR-ANA-03**: Generate reports for after-hours operating duration, unnecessary operating hours, unusually high uptime, frequent unavailability, agent availability, and network reachability.
- **FR-ANA-04**: Distinguish confirmed operating duration (backed by heartbeats/sessions) from estimated/gap duration.

### 3.4 Remote Power Management (FR-PWR)
- **FR-PWR-01**: Support immediate remote shutdown, immediate remote restart, scheduled shutdown, scheduled restart, bulk shutdown/restart (with user-scoped request-hash batch idempotency), and cancellation of pending/delivered commands.
- **FR-PWR-02**: Enforce explicit target confirmation UI (showing excluded targets and reasons), RBAC authorization, step-up MFA (password + TOTP), maintenance-window validation, and exclusion-list protection.
- **FR-PWR-03**: Track command lifecycle states: `CREATED`, `PENDING`, `DELIVERED`, `ACKNOWLEDGED`, `AUTHORIZED`, `EXECUTING`, `SUCCESS`, `FAILED`, `EXPIRED`, `CANCELLED`, and `OUTCOME_UNKNOWN`.
- **FR-PWR-04**: Agents must verify Ed25519 signature (with `keyId`), target `pcId`/`agentId`, expiry timestamp, and non-replay nonce before executing **only** allowlisted shutdown/restart operations. Scheduled commands require **fresh server authorization** immediately prior to execution.
- **FR-PWR-05**: Detect active logged-in user sessions (handling Session 0 isolation on Windows via a restricted non-elevated notifier), warn administrators, and apply a configurable 60-second grace period with admin cancellation support.

### 3.5 User Management, RBAC & Auditing (FR-SEC)
- **FR-SEC-01**: Application-level authentication and RBAC with 5 core roles: `SUPER_ADMIN`, `IT_ADMIN`, `MONITORING_OPERATOR`, `DEPARTMENT_ADMIN` (with department-level data isolation), and `AUDITOR`.
- **FR-SEC-02**: Tamper-evident, serialized hash-chained audit logs (`app_audit_log`, `pc_command_audit`) with separated DB permissions (no `UPDATE`/`DELETE` for application role) and off-server archival.

---

## 4. Non-Functional Requirements

| Category | Requirement | Target / Metric |
|---|---|---|
| **Scale** | Concurrent managed endpoints | 2,000 initial; 5,000+ headroom |
| **Throughput** | Heartbeat ingestion | ~33.3 req/s avg (2,000 / 60s), burst-tolerant to 150+ req/s |
| **Throughput** | ICMP Ping probing | 2,000 endpoints / 120s cycle (~16.7 probes/s avg), **maximum 100 simultaneous probes** |
| **Agent Footprint** | Endpoint CPU & Memory | < 1% CPU avg, < 30 MB RAM RSS |
| **Security** | Transport & Auth | TLS 1.2/1.3 everywhere; no plaintext credentials; Ed25519 signed commands |
| **Availability** | Central Server | Graceful recovery on restart; agent exponential backoff + jitter |
| **Data Retention** | Raw vs Aggregated | At least 30 complete UTC calendar days of raw daily partitions (dropped only after verified aggregation); aggregates & audit logs retained 3+ years |
| **Maintainability** | Architecture | Java 21 LTS + Spring Boot 4.x GA (4.2.x+ evaluated) modular monolith; React 19 (TypeScript + Vite) SPA; Flyway migrations; Go (latest stable GA) agents |

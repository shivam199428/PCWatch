# 07 — Security and Network Requirements

## 1. Security Architecture Principles

1. **Zero Trust on Endpoint Identity**: Backend resolves `agentId` + `pcId` strictly from the authenticated `agentToken` SHA-256 hash. **`X-Agent-Id` is never trusted independently.**
2. **Ed25519 Signed Power Commands & Fresh Scheduled Authorization**: Commands are signed by an isolated backend private key (`keyId`) and scheduled commands require fresh server authorization immediately before execution.
3. **Least Privilege & Zero Shell Execution**: No AD/Domain Admin, no GPO, `LocalSystem` or restricted custom account on Windows, `pcwatch` + `polkit` + `NoNewPrivileges=yes` on Linux, Session-0-safe read-only named pipe for Windows notifier, and zero shell/PowerShell execution paths.
4. **Tamper-Evident Serialized Auditing**: Separated DB roles + locked-head SHA-256 hash chaining + off-server archival.

---

## 2. Network Communication Matrix

| Source | Destination | Protocol / Port | Direction | Purpose | Notes |
|---|---|---|---|---|---|
| **PCWatch Agent (Win/Linux)** | **Nginx Reverse Proxy** | HTTPS (TCP `443`) | Outbound from PC | Enrollment, Heartbeats, Fast-Poll, `authorize-execution`, Results | **Mandatory**. No inbound ports opened on PCs. |
| **Admin Browser** | **Nginx Reverse Proxy** | HTTPS (TCP `443`) | Inbound to Server | React 19 SPA & Admin REST APIs | Restricted to admin VLANs if desired. |
| **Nginx Reverse Proxy** | **Spring Boot Backend** | HTTP (`127.0.0.1:8080`) | Loopback | Proxied API traffic | Never exposed externally. |
| **Spring Boot Backend** | **PostgreSQL** | TCP (`127.0.0.1:5432`) | Internal | Persistence & queries | SCRAM-SHA-256 auth; TLS if remote DB. |
| **Spring Boot Backend** | **Managed Endpoints** | ICMP Echo | Outbound from Server | 120s reachability probe | **Optional**. Failure does not break agent monitoring. |

---

## 3. Signing Key Management & Revocation (Ed25519)

- **Private Key Storage**: **Never** stored in ordinary PostgreSQL tables or plaintext `application.yml`. Stored in a **PKCS#12 keystore** protected by `systemd` `LoadCredentialEncrypted` (or an on-prem secrets manager like HashiCorp Vault).
- **Public Key Distribution**: `pc_signing_key_metadata` stores public keys (`keyId`, `keyPurpose`: `COMMAND_SIGNING` | `RELEASE_SIGNING`, `status`: `ACTIVE` | `VERIFY_ONLY` | `REVOKED`), distributed on `/enroll` and refreshed on every `/heartbeat`.
- **Key Rotation & Compromised-Key Revocation**:
  - New `ACTIVE` key is added while old key becomes `VERIFY_ONLY` for in-flight commands.
  - If a key is compromised, it is marked `REVOKED`. Online agents receive the update on their next heartbeat and immediately reject commands signed by the `REVOKED` key.
  - **Extended Offline Agents**: An agent offline during revocation receives the updated `trustedCommandKeys` on its first reconnect heartbeat; furthermore, scheduled commands require fresh online `authorize-execution`, preventing an offline agent with a stale trust store from executing a cancelled or revoked-key scheduled command.

---

## 4. Authentication, RBAC & Refresh Token Security

### 4.1 RBAC & Department-Level Data Isolation

| Permission | `SUPER_ADMIN` | `IT_ADMIN` | `MONITORING_OPERATOR` | `DEPARTMENT_ADMIN` | `AUDITOR` |
|---|---|---|---|---|---|
| View PCs & Live Status | All | All | All | **Own Dept Only** | All |
| Register / Edit PCs & Excel Import | All | All | No | **Own Dept Only** | No |
| Manage Agents & Enrollment Tokens | Yes | Yes | No | No | No |
| Execute / Schedule Shutdown & Restart | Yes | Yes | No | No | No |
| Manage Office Schedules & Holidays | Yes | Yes | No | No | No |
| Manage Users & Roles | Yes | No | No | No | No |
| View Reports | All | All | All | **Own Dept Only** | All |
| View & Verify Audit Logs | Yes | No | No | No | Yes |

### 4.2 Refresh Token Rotation, Reuse Detection & CSRF
- Short-lived JWT Access Token (15m) + `HttpOnly; Secure; SameSite=Strict` Refresh Cookie backed by `app_refresh_token` (`family_id`, `token_hash`).
- Rotation on every `/auth/refresh`; reuse of a rotated/revoked token revokes the entire `family_id` and logs a security alert.
- `/auth/refresh` and `/auth/logout` require an anti-CSRF header (`X-Requested-With: XMLHttpRequest`) alongside `SameSite=Strict`.

### 4.3 Step-Up MFA & Execution-Gate Security
- Remote power commands require `X-Elevation-Token` (Password + TOTP).
- **Scheduled Authorization Lifetime**: `authorize-execution` verifies `now() + max(90s, gracePeriodSec + 60s) <= command.expiresAt` (inclusive) before issuing `AUTHORIZED` (rejecting with `410 Gone` -> `EXPIRED` if insufficient lifetime remains).
- **Execution-Gate Idempotency**: Scheduled commands bind retries to `(agentId, commandId, executionAuthNonce)`; immediate commands bind retries to `(agentId, commandId, executionGateIdempotencyKey)` persisted locally across agent restarts. Neither path allows OS shutdown/restart before receiving HTTP `200 OK` gate confirmation.
- **Cancellation Guarantees**:
  - *Not yet delivered (`CREATED`/`PENDING`)*: **Guaranteed** by server-side cancellation.
  - *Delivered / Acknowledged / Authorized (during grace-period countdown, before `EXECUTING`)*: **Best-effort** via `cancelledCommandIds` + **atomic `EXECUTING` gate** (`409 Conflict` if `CANCELLED` committed first); for scheduled commands, **guaranteed blocked** before `authorize-execution`.
  - *Execution already started (`EXECUTING`)*: **Cannot guarantee cancellation**.
  - *Outcome uncertain*: Transitions to `OUTCOME_UNKNOWN` for reconciliation.

---

## 5. Audit Hash-Chain Concurrency & Tamper-Evidence

Ordinary PostgreSQL permissions alone do not make records absolutely immutable against a privileged DBA/superuser. PCWatch implements layered tamper-evidence:
1. **Separate Chains**: `app_audit_log` (`APP_AUDIT`) and `pc_command_audit` (`COMMAND_AUDIT`) each maintain an independent hash chain.
2. **Atomic Row-Locked Serialization & Deterministic Canonical Hashing**: Every audit insert executes within a database transaction:
   - Acquires an exclusive row lock: `SELECT last_seq, last_hash FROM audit_chain_head WHERE chain_name = ? FOR UPDATE`.
   - Computes `chain_seq = last_seq + 1` and `record_hash` = lowercase 64-char hex **SHA-256(UTF-8(RFC 8785 JCS Canonical JSON))**:
     - **Serialization Rules**: Lexicographic key order, no whitespace, literal JSON `null`, UTC microsecond timestamps (`YYYY-MM-DDTHH:MM:SS.ffffffZ`), minimal canonical JSON numbers, `JSONB` `details` normalized via JCS, and DB-generated `audit_id` excluded.
     - **Genesis Row**: `pcwatch_migrator` seeds `last_seq = 0`, `last_hash = '0000000000000000000000000000000000000000000000000000000000000000'` (64 hex zeros), used as `prevHash` for `chainSeq = 1`.
     - **Exact `APP_AUDIT` JSON Object**: `{ "action", "actorUserId", "actorUsername", "chainName": "APP_AUDIT", "chainSeq", "details", "occurredAt", "outcome", "prevHash", "sourceIp", "targetId", "targetType" }`.
     - **Exact `COMMAND_AUDIT` JSON Object**: `{ "actorId", "actorType", "chainName": "COMMAND_AUDIT", "chainSeq", "commandId", "fromStatus", "message", "occurredAt", "prevHash", "toStatus" }`.
   - Inserts the audit row (`UNIQUE (chain_seq)`) and updates `audit_chain_head` atomically.
   - **Rollback**: If the transaction rolls back, both the insert and the `audit_chain_head` lock/update roll back cleanly—preventing sequence gaps or forked chains.
3. **Separated DB Roles (Column-Level Chain-Head Update)**:
   - `pcwatch_migrator` owns the schema and seeds the 2 genesis rows in `audit_chain_head`.
   - `pcwatch_app` has **`SELECT, INSERT` only** on `app_audit_log` and `pc_command_audit` (`UPDATE`/`DELETE` revoked), and **`SELECT` + column-level `UPDATE (last_seq, last_hash, updated_at)` only** on `audit_chain_head` (no `UPDATE` on `chain_name`, no `INSERT`/`DELETE`).
4. **Integrity Verifier & Off-Server Archival**: The verifier, audit export, and off-server checkpoint generator all use the **exact same** logical JSON objects and RFC 8785 JCS + SHA-256 canonicalization. The verifier scans `chain_seq` `1..N` sequentially to detect missing, modified, reordered, or forked records, and off-server WORM exports include closing `(chain_seq, record_hash)` checkpoints.

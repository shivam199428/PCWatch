# 06 — Agent Design (Windows & Linux)

## 1. Overview & Toolchain Policy

Both the Windows and Linux agents are compiled from a single **Go (latest stable supported GA release available when agent development begins; e.g., Go 1.27.x as of Dec 2026)** codebase using OS-specific build tags (`_windows.go`, `_linux.go`). Each agent runs as a native background OS service, initiates **outbound-only HTTPS** connections, and executes **only** Ed25519-signed, allowlisted power commands.

- **Build Reproducibility & Integrity**: Built with `-trimpath -ldflags="-s -w"`, dependency-pinned via `go.mod` + `go.sum`.

```
pcwatch-agent/
├── cmd/
│   ├── pcwatch-agent/main.go       # Service + CLI enroll/diagnostics
│   └── pcwatch-notifier/main.go    # Restricted non-elevated Windows user-session countdown UI
├── internal/
│   ├── config/                     # DPAPI (Win) / 0600 (Linux) config & trusted key store
│   ├── client/                     # HTTPS client, internal CA TLS, backoff+jitter, idempotent HB
│   ├── collector/
│   │   ├── metrics_windows.go      # Win32/PDH CPU, RAM, Disk, Uptime, WTSEnumerateSessions
│   │   ├── metrics_linux.go        # /proc, statvfs, loginctl sessions
│   │   ├── powerevents_windows.go  # Event Log System channel + confidence classification
│   │   └── powerevents_linux.go    # systemd-logind / journald + confidence classification
│   ├── executor/
│   │   ├── power_windows.go        # InitiateSystemShutdownExW + SeShutdownPrivilege
│   │   └── power_linux.go          # systemctl poweroff/reboot via polkit D-Bus
│   ├── crypto/                     # JCS canonicalization, Ed25519 verification, nonce/replay DB
│   └── service/
│       ├── svc_windows.go          # golang.org/x/sys/windows/svc
│       └── svc_linux.go            # systemd sd_notify & signal handling
```

---

## 2. Agent Enrollment, `PENDING_LINK` & Heartbeat Idempotency

```mermaid
sequenceDiagram
    participant Admin as Local Admin (Manual Install)
    participant Agent as PCWatch Agent
    participant Server as PCWatch Backend

    Admin->>Agent: Provide Server URL + Enrollment Token (MSI Wizard / CLI)
    Agent->>Server: POST /api/v1/agent/enroll (Bearer: enrollmentToken)
    Server->>Server: Validate token (hash, expiry, max_uses, not revoked)
    alt Token bound to target_pc_id OR unambiguous new PC
        Server->>Server: Bind agentId -> pcId (ACTIVE), mark prior agent REPLACED
        Server-->>Agent: 201 Created (pcId, agentId, agentToken, trustedCommandKeys)
    else Hostname/MAC collides with unlinked pc_master
        Server->>Server: Create pc_agent in PENDING_LINK state (pc_id = NULL)
        Server-->>Agent: 201 Created (enrollmentStatus=PENDING_LINK)
    end
    Agent->>Agent: Store agentToken & trustedCommandKeys securely
    Agent->>Agent: Start Heartbeat Loop (60s + jitter, stable heartbeatIdempotencyKey)
```

- **`PENDING_LINK` Telemetry**: A `PENDING_LINK` agent **continues sending heartbeats** (stored in `pc_heartbeat` with `agent_id` and `pc_id = NULL`), but **cannot** receive power commands. When an admin resolves the link, `pc_agent.pc_id` is set and existing `pc_heartbeat` rows for that `agent_id` are backfilled to `pc_id` in the same transaction.
- **Heartbeat Idempotency**: The agent generates a UUID `heartbeatIdempotencyKey` once per heartbeat cycle, computes the payload, and reuses the **exact same** key and payload across HTTP retries up to a **24-hour maximum retry horizon** (persisted locally across restarts; dropped after 24h). A heartbeat is permanently acknowledged upon HTTP `200 OK`.

---

## 3. Windows Agent Design

### 3.1 Windows Service & Account Model
- **Service Name**: `PCWatchAgent` | **Startup**: `Automatic` with SCM recovery (`Restart` at 1m, 5m, 15m).
- **Selectable Service Accounts in `PCWatch-Agent-Setup.msi`**:
  1. **`LocalSystem` (Recommended Default)**: Has built-in `SeShutdownPrivilege` (enabled dynamically via `AdjustTokenPrivileges` only during approved command execution), plus `SeTcbPrivilege`, `SeAssignPrimaryTokenPrivilege`, and `SeIncreaseQuotaPrivilege` required for full Session-0 `pcwatch-notifier.exe` launch, Event Log & PDH access, and no password expiry.
  2. **Custom Service Account (Optional)**: Passed directly to Windows SCM (`ChangeServiceConfig`)—never stored in plaintext. Requires `SeServiceLogonRight`, `SeShutdownPrivilege`, `Event Log Readers`, and `Performance Monitor Users`. **Privilege Limitation**: A custom account does **not** possess `SeTcbPrivilege` (required by `WTSQueryUserToken`) or `SeAssignPrimaryTokenPrivilege` + `SeIncreaseQuotaPrivilege` (required by `CreateProcessAsUserW`), and PCWatch **never** grants those excessive privileges to a custom account. Therefore, custom-account mode uses **`WTSSendMessageW`** (a simple message/warning fallback—**not** equivalent to the separate interactive `pcwatch-notifier.exe` countdown UI).

### 3.2 Session 0 Isolation & Windows Notifier Security
Because Windows services run in **Session 0**, `PCWatchAgent` cannot directly render UI on user desktops:
- **Session Detection**: Uses `WTSEnumerateSessionsW` + `WTSQuerySessionInformationW` to distinguish Active interactive sessions, Locked sessions (`WTS_SESSIONSTATE_LOCK`), Disconnected sessions, Logged-out state, and Multiple simultaneous sessions.
- **Named Pipe & Process Isolation (`LocalSystem` mode)**:
  - For active sessions during a grace period (`> 0s`), `PCWatchAgent` creates a session-scoped read-only named pipe `\\.\pipe\PCWatchNotify-<SessionId>` with an explicit **DACL** granting `GENERIC_READ` **only** to the target user's SID (and `GENERIC_ALL` to `NT AUTHORITY\SYSTEM`), rejecting any client write attempts.
  - `PCWatchAgent` launches `pcwatch-notifier.exe` into the target user's session via `WTSQueryUserToken` + `CreateProcessAsUserW` using the **user's restricted non-elevated token**.
  - `pcwatch-notifier.exe` verifies that the pipe server process SID is `NT AUTHORITY\SYSTEM` (preventing pipe spoofing/impersonation), displays the countdown, and exits immediately if the admin cancels.
  - **Security Invariant**: `pcwatch-notifier.exe` has **zero** command-execution or privilege-escalation paths.
- **Custom Account, Fallback & Non-Blocking Cancellation**: Under a custom service account (or if `CreateProcessAsUserW` fails), `PCWatchAgent` invokes `WTSSendMessageW` **asynchronously in a non-blocking goroutine** as a simple warning fallback (never equivalent to the interactive `pcwatch-notifier.exe` countdown UI). Notification display or failure **never** blocks command cancellation polling and **never** grants execution authorization—cancellation remains enforced via backend `CANCELLED` state and the atomic `EXECUTING` gate. Locked/disconnected sessions proceed after the grace period per policy.

### 3.3 Windows Power Events & Confidence
- `6005`/`12` (Startup), `6006`/`1074` (Graceful Shutdown/Restart), `42` (Sleep/Hibernate), `1` (Resume) -> `HIGH_CONFIDENCE_OS_EVENT`.
- `6008` (Unexpected Shutdown detected on next boot) -> `INFERRED_BOOT_RECOVERY`.
- Service start/stop -> `AGENT_LIFECYCLE`.

---

## 4. Linux Agent Design & Finalized `polkit` Privilege Model

- **Dedicated User**: `pcwatch` (`--system --no-create-home --shell /usr/sbin/nologin`), added to `systemd-journal` / `adm` for read-only power-event inspection.
- **Finalized `polkit` Policy** (`/etc/polkit-1/rules.d/50-pcwatch.rules`):
  - Authorizes **only** `subject.user == "pcwatch"` for **only** the explicit `systemd-logind` power-off and reboot actions (`org.freedesktop.login1.power-off`, `org.freedesktop.login1.power-off-multiple-sessions`, `org.freedesktop.login1.reboot`, `org.freedesktop.login1.reboot-multiple-sessions`)—never broader system administration.
  - *Distribution Validation Note*: Exact `polkit` rule syntax (JavaScript `.rules` vs legacy `.pkla`) and action IDs must be validated against target distributions (Ubuntu 22.04/24.04, RHEL 8/9, Debian 12+) during **Phase 6 and Phase 14**.
- **`systemd` Hardening Directives**:
  - `User=pcwatch`
  - `NoNewPrivileges=yes` *(Works seamlessly with `polkit` over D-Bus because `systemctl poweroff`/`reboot` communicates with `systemd-logind` via D-Bus without setuid `sudo`.)*
  - `ProtectSystem=strict`, `ProtectHome=yes`, `PrivateTmp=yes`, `ReadWritePaths=/var/lib/pcwatch /var/log/pcwatch`, `RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX`.
- **Linux Active-User Notification**: Queries `loginctl list-sessions` / `org.freedesktop.login1` D-Bus; sends desktop notifications via `notify-send` / D-Bus `org.freedesktop.Notifications` in active graphical sessions and `wall` for TTY sessions.

---

## 5. Command Verification, Scheduled Authorization & State Transitions

### 5.1 Canonical Payload & Verification
Canonical JSON (RFC 8785) covers: `agentId`, `batchId`, `commandId`, `expiresAt`, `gracePeriodSec`, `issuedAt`, `keyId`, `nonce`, `operation`, `pcId`, `scheduledFor`.
Agent verifies: `keyId` is `ACTIVE` (or `VERIFY_ONLY` for in-flight; `REVOKED` rejected), Ed25519 signature, `agentId`/`pcId` match, `serverAdjustedNow < expiresAt`, `nonce`/`commandId` not in persisted replay cache, and `operation` in `{"SHUTDOWN", "RESTART"}`.

### 5.2 Scheduled Command Fresh Authorization, Verification & Execution Gate
**Scheduled power commands (`scheduledFor != null`) MUST NOT execute autonomously offline.**
1. When `scheduledFor` arrives, the agent calls `POST /api/v1/agent/commands/{commandId}/authorize-execution`.
2. Backend checks that sufficient command lifetime remains (`now() + max(90s, gracePeriodSec + 60s) <= command.expiresAt`, inclusive). If insufficient lifetime remains, it rejects with `410 Gone` and transitions `ACKNOWLEDGED -> EXPIRED` without entering `AUTHORIZED`. Otherwise, it transitions `ACKNOWLEDGED -> AUTHORIZED` with `executionAuthExpiresAt = now() + max(90s, gracePeriodSec + 60s)` and returns an Ed25519-signed authorization over the RFC 8785 JCS canonical JSON of `{ agentId, commandId, executionAuthExpiresAt, executionAuthNonce, keyId, operation, pcId }`. Retries while `AUTHORIZED` and unexpired return the **same** nonce, signature, and expiry (never extending expiry).
3. **Agent Verification**: Agent verifies Ed25519 signature against `keyId` (rejecting `REVOKED` keys), checks `commandId`/`pcId`/`agentId`/`operation` bindings, verifies `serverAdjustedNow < executionAuthExpiresAt`, checks `executionAuthNonce` against its persisted replay cache, and persists `executionAuthNonce` + state across restarts.
4. **Grace-Period Countdown**: Runs while in `AUTHORIZED` (scheduled) or `ACKNOWLEDGED` (immediate), remaining cancellable. If a scheduled agent restarts after `AUTHORIZED` or `executionAuthExpiresAt` lapses before `EXECUTING`, it aborts safely and reports `EXPIRED`.
5. **Atomic Execution Gate & Lost-Response Safety (Both Command Types)**:
   - **Scheduled**: Immediately before invoking OS shutdown/reboot, the agent submits `POST /api/v1/agent/commands/{commandId}/result` (`status = EXECUTING`, `executionAuthNonce`).
   - **Immediate**: When entering the grace-period countdown, the agent generates and **persists locally** a UUIDv4 `executionGateIdempotencyKey` alongside `commandId` before calling `POST /commands/{id}/result` (`status = EXECUTING`, `executionGateIdempotencyKey`).
   - **Confirmation Required**: For **both** paths, the agent **MUST NOT** invoke the OS shutdown/reboot API until HTTP `200 OK` is received. If the HTTP response is lost, the agent reloads its persisted `executionAuthNonce` or `executionGateIdempotencyKey` (surviving restarts) and retries identically (`200 OK` if `EXECUTING` committed; `409` if `CANCELLED`; `410` if `EXPIRED`). If the gate result cannot be confirmed, the agent fails safely without executing.
   - **Durable Two-Stage OS Invocation, Cross-Platform Persistence & Crash Recovery (Practical At-Most-Once Safety)**:
     - **Exact Execution Sequence**:
       1. Backend atomically commits `EXECUTING` after validating the execution gate.
       2. Agent receives HTTP `200 OK` confirmation.
       3. Agent durably persists local `OS_INVOCATION_STARTED` (recording `commandId`, `operation`, `invokedAt`, and pre-invocation `bootTime`).
       4. Agent invokes the allowlisted OS shutdown/restart API.
       5. If the OS API returns success, agent durably persists `OS_INVOKED`.
       6. Agent reports the result (`SUCCESS`) when connectivity permits.
     - **Cross-Platform Durable Local Persistence**:
       - **Linux**: Write temp file in `/var/lib/pcwatch/`, `fsync` the temp file, perform atomic `rename` on the same filesystem, and `fsync` the parent directory descriptor (`dirFd.Sync()`) for durable rename semantics; state file protected with `0600` (`pcwatch:pcwatch`).
       - **Windows**: Write temp file in `C:\ProgramData\PCWatch\`, flush file buffers (`FlushFileBuffers`), and perform atomic replacement (`MoveFileExW` with `MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH` or `ReplaceFileW`); protected by NTFS ACLs (`SYSTEM` / service account + `Administrators` only).
       - **Write-Failure Invariant**: If any write, flush, or replacement fails, the previous valid state file is preserved intact.
     - **Error & Crash / Restart Reconciliation**:
       - If the OS API returns a clear pre-initiation error (e.g., transient OS busy before shutdown started), report `FAILED` (without blind retries if ambiguous); any ambiguous error is reported as `OUTCOME_UNKNOWN`.
       - On restart after any crash (after backend `EXECUTING` commitment before `OS_INVOCATION_STARTED`, after `OS_INVOCATION_STARTED` before/during OS invocation, or after `OS_INVOKED`), the agent **never** blindly re-invokes the destructive OS operation. It compares current `bootTime` and OS power events against `invokedAt` / pre-invocation `bootTime`: if reboot/shutdown is confirmed, it reports `SUCCESS`; otherwise it reports **`OUTCOME_UNKNOWN`**. *(Local persistence + an external OS call cannot provide a mathematical exactly-once guarantee across a crash; this provides practical at-most-once safety.)*

### 5.3 Legal Command State Transitions

| From State | Legal Next States | Actor / Notes |
|---|---|---|
| `CREATED` | `PENDING`, `CANCELLED` | Backend (batch transaction) |
| `PENDING` | `DELIVERED`, `CANCELLED`, `EXPIRED` | Backend (heartbeat delivery / cancel / expiry sweep) |
| `DELIVERED` | `ACKNOWLEDGED`, `CANCELLED`, `EXPIRED` | Agent (`ack`) / Backend (best-effort cancel via `cancelledCommandIds`) |
| `ACKNOWLEDGED` | `AUTHORIZED` (scheduled), `EXECUTING` (immediate), `CANCELLED`, `EXPIRED` | Immediate commands run grace countdown here and use persisted `executionGateIdempotencyKey` for `EXECUTING`; cancellable |
| `AUTHORIZED` | `EXECUTING`, `CANCELLED`, `EXPIRED` | Scheduled commands only; single-use execution auth with dynamic expiry (`max(90s, gracePeriodSec + 60s) <= command.expiresAt`); aborts safely if expired; cancellable |
| `EXECUTING` | `SUCCESS`, `FAILED`, `OUTCOME_UNKNOWN` | Committed atomically by backend execution gate before OS invocation (means execution authorization is committed, not that OS shutdown has already started); **cannot be cancelled**; agent then persists `OS_INVOCATION_STARTED` -> invokes OS API -> persists `OS_INVOKED` -> reports result |
| `OUTCOME_UNKNOWN` | `SUCCESS`, `FAILED` (post-boot reconciliation) | Reconciled if next-boot telemetry proves reboot/shutdown occurred after `EXECUTING` |
| `SUCCESS`, `FAILED`, `EXPIRED`, `CANCELLED` | *(Terminal)* | Duplicate identical reports return `200 OK`; conflicting transitions return `409 Conflict` |

---

## 6. Signed Agent Updates & Rollback Protection

- **Signed Release Manifest**: Upgrades require an Ed25519-signed manifest (`version`, `osFamily`, `sha256_checksum`, `minSupportedVersion`, `releaseKeyId`) verified against trusted `RELEASE_SIGNING` keys.
- **Rollback Protection**: Agent rejects any package with `version < minSupportedVersion` (preventing downgrade attacks to vulnerable versions).
- **Atomic Swap & Recovery**: Agent verifies binary SHA-256 before replacing the executable; if the upgraded service fails its post-restart self-check, a watchdog/installer restores the prior binary (unless blocked by `minSupportedVersion` security floor).

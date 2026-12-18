# 02 — System Architecture

## 1. Architectural Style

PCWatch uses a **Modular Monolith** backend (**Java 21 LTS + Spring Boot 4.x GA**) paired with a Single-Page Application frontend (**React 19 + TypeScript + Vite**), a partitioned **PostgreSQL** database, **Nginx** reverse proxy, and lightweight native endpoint agents (**Go**, latest stable GA) on Windows and Linux.

---

## 2. High-Level System Architecture

```mermaid
flowchart TB
    subgraph Endpoints["Organizational Endpoints (~2,000 PCs)"]
        WIN["Windows 10/11 PCs<br/>PCWatch Agent (Windows Service)"]
        LIN["Linux PCs<br/>PCWatch Agent (systemd Service)"]
    end

    subgraph AdminClient["Admin Workstation"]
        BROWSER["Web Browser<br/>React 19 SPA"]
    end

    subgraph CentralServer["Central PCWatch Server (Private Network)"]
        NGINX["Nginx Reverse Proxy<br/>TLS Termination / Static UI / Rate Limit"]

        subgraph SpringBoot["PCWatch Backend (Java 21 / Spring Boot 4.x GA Modular Monolith)"]
            API_ADMIN["Admin REST API"]
            API_AGENT["Agent REST API"]
            SEC["Auth & RBAC Module"]
            INV["Inventory & Excel Import"]
            HB["Heartbeat & Telemetry Processor"]
            PING["Async ICMP Ping Scheduler"]
            STATUS["Hybrid Status & Uptime Engine"]
            ANA["Office Hours & After-Hours Analytics"]
            CMD["Remote Power Command Manager"]
            AUDIT["Audit & Reporting Module"]
        end

        PG[("PostgreSQL<br/>Daily Partitioned Telemetry + State")]
    end

    BROWSER -->|"HTTPS (443)"| NGINX
    WIN -->|"Outbound HTTPS (443)<br/>Heartbeat + Command Poll"| NGINX
    LIN -->|"Outbound HTTPS (443)<br/>Heartbeat + Command Poll"| NGINX

    NGINX -->|"Static Assets"| BROWSER
    NGINX -->|"/api/v1/admin/*"| API_ADMIN
    NGINX -->|"/api/v1/agent/*"| API_AGENT

    PING -.->|"ICMP Echo (Optional/Async)"| WIN
    PING -.->|"ICMP Echo (Optional/Async)"| LIN

    SpringBoot -->|"JDBC / HikariCP"| PG
```

---

## 3. Hybrid Monitoring Architecture

PCWatch strictly separates **Agent Telemetry** from **Network Reachability (ICMP Ping)** and synthesizes them in the **Hybrid Status Engine**.

```mermaid
flowchart LR
    HB_IN["Agent Heartbeat (60s)<br/>Idempotency Key, Uptime, Power Events, Metrics"] --> HB_PROC["Heartbeat Processor"]
    PING_IN["ICMP Ping Probe (120s)<br/>RTT, Timeout, Host Unreachable"] --> PING_PROC["Ping Scheduler"]

    HB_PROC -->|"Updates last_heartbeat,<br/>agent_status, power_state"| ENGINE["Hybrid Status<br/>Calculation Engine"]
    PING_PROC -->|"Updates last_ping_ok,<br/>network_status"| ENGINE

    ENGINE -->|"Writes"| CURR["pc_status_current<br/>(Fast Dashboard Read Model)"]
    HB_PROC -->|"Dedup + Append"| HB_HIST["pc_heartbeat (Daily UTC Partitioned)"]
    PING_PROC -->|"Appends"| PING_HIST["pc_ping_history (Daily UTC Partitioned)"]
```

### 3.1 Network Status Semantics
ICMP probe outcomes are classified strictly by observed network evidence. **A healthy agent combined with repeated ICMP timeouts must NOT automatically produce `ICMP_BLOCKED`** (the failure could be local firewall policy, asymmetric routing, or transient packet loss):

| Evidence | `network_status` Classification |
|---|---|
| ICMP Echo Reply received within timeout | `REACHABLE` |
| No reply after configured attempts (1,500 ms + retries) | `TIMEOUT` |
| Explicit ICMP Destination/Host Unreachable response | `HOST_UNREACHABLE` |
| Local socket, OS, permission, or routing failure on central server | `PROBE_ERROR` |
| Explicit administrative prohibition evidence (e.g., ICMP Type 3 Code 13) | `ICMP_BLOCKED` |
| No valid probe result yet or no valid IP | `UNKNOWN` |

### 3.2 Overall Status Calculation Rules

| Agent Heartbeat State | Network Status | Power Event Context | Resulting `overall_status` | Diagnostic Interpretation |
|---|---|---|---|---|
| Fresh (`<= 2.5x` interval) | `REACHABLE` | Active | `ONLINE` | Normal healthy operation (agent + ICMP reachable) |
| Fresh (`<= 2.5x` interval) | `TIMEOUT` / `HOST_UNREACHABLE` / `ICMP_BLOCKED` / `PROBE_ERROR` | Active | `ONLINE` | **Agent-reachable**; ICMP reachability unconfirmed or blocked (preserved separately in `network_status`) |
| Fresh / Last-known | Any | Confirmed `SLEEP` / `HIBERNATE` (`<= 72h`) | `SLEEPING` | OS reported sleep/hibernate; expires to `UNKNOWN` if stale `> 72h` |
| Stale (`> 2.5x` and `<= 10m`) | `REACHABLE` | No shutdown event | `STALE` | PC is on network, but agent missed recent heartbeats |
| Missing (`> 10m`) | `REACHABLE` | No shutdown event | `AGENT_ERROR` | Agent service likely crashed/stopped while PC is powered on |
| Missing (`> 2.5x`) | Non-reachable | Confirmed `SHUTDOWN` event | `OFFLINE` | Confirmed graceful shutdown |
| Missing (`> 2.5x`) | Non-reachable | No shutdown event | `UNREACHABLE` | Powered off without event, unplugged, sleeping without event, or network down |
| Not enrolled / Revoked | Any | N/A | `UNKNOWN` | No active agent enrolled |

**Critical Invariant**: A missing heartbeat + failed ping **never** generates a synthetic `SHUTDOWN` event.

---

## 4. ICMP Ping Monitoring Flow & Concurrency Calculations

```mermaid
sequenceDiagram
    participant Sched as Ping Scheduler (Java 21 Virtual Threads)
    participant DB as PostgreSQL (pc_master / pc_status_current)
    participant Net as Endpoint IP

    Sched->>DB: Fetch active PCs with valid IP due for ping
    loop Bounded Semaphore (100 concurrent probes)
        Sched->>Net: ICMP Echo Request (timeout=1500ms, retries=1)
        alt Echo Reply Received
            Net-->>Sched: RTT (ms)
            Sched->>Sched: Classify REACHABLE
        else Timeout / Error
            Net-->>Sched: Timeout or ICMP Error
            Sched->>Sched: Retry up to configured count
            Sched->>Sched: Classify TIMEOUT / HOST_UNREACHABLE / ICMP_BLOCKED / PROBE_ERROR
        end
    end
    Sched->>DB: Batch INSERT into pc_ping_history (chunks of 500)
    Sched->>DB: Batch UPDATE pc_status_current & trigger Status Engine
```

### Realistic Concurrency & Cycle Duration Calculations
Baseline: **2,000 target endpoints per monitoring cycle**, **120s probe interval**, **1,500 ms (1.5s) timeout**, **1 retry (max 2 attempts = 3.0s worst-case per PC)**, **maximum 100 simultaneous probes** (`Semaphore(100)` on Java 21 Virtual Threads):

| Scenario | Total Probe Attempts | Worst-Case / Expected Cycle Duration | DB Write Volume |
|---|---|---|---|
| **1. All 2,000 respond immediately (~20 ms RTT)** | 2,000 | `(2,000 * 0.02s) / 100 = 0.4s` + ~1.5s DB/sched = **~2s** | 2,000 rows (~16.7/s avg) |
| **2. All 2,000 time out (1 retry = 3.0s/PC)** | 4,000 | `(2,000 * 3.0s) / 100 = 60.0s` + ~2s DB = **~62s** (58s headroom in 120s) | 2,000 rows |
| **3. Mixed (1,500 online @ 20 ms, 500 timeout @ 3.0s)** | 2,500 | `((1,500 * 0.02s) + (500 * 3.0s)) / 100 = 15.3s` + ~1.5s = **~17s** | 2,000 rows |
| **4. Network degradation (50% loss/high latency ~1.5s avg)** | ~3,000 | `(2,000 * 1.5s) / 100 = 30.0s` + ~1.5s = **~32s** | 2,000 rows |
| **5. ICMP-blocked subnet (400 blocked @ 3.0s, 1,600 online @ 20 ms)** | 2,400 | `((1,600 * 0.02s) + (400 * 3.0s)) / 100 = 12.3s` + ~1.5s = **~14s** | 2,000 rows |

*Note*: Bounded concurrency of **100** (configurable up to 150) guarantees even 100% timeout completes in ~62s without overlapping the next 120s cycle or blocking Tomcat HTTP request threads.

---

## 5. Backend Module Architecture (Spring Boot 4.x GA Modular Monolith)

```
com.pcwatch.backend
├── config/                 # Security, Jackson 3, OpenAPI (springdoc 3.x), VirtualThreads
├── auth/                   # JWT + Refresh token rotation, RBAC, TOTP step-up MFA
├── user/                   # AppUser, AppRole, department-scoped authorization
├── inventory/              # PC_MASTER, Department, Location, duplicate/changing-IP rules
├── excelimport/            # Apache POI parser, configurable column mapping, preview
├── agent/                  # Enrollment tokens, PENDING_LINK queue, credential rotation/revocation
├── telemetry/              # Idempotent heartbeat ingestion (dedup table), power events, metrics
├── ping/                   # Virtual-thread ICMP ping engine & daily aggregation
├── status/                 # Hybrid status calculation, sleep expiry, session tracking
├── schedule/               # Office schedules, holidays, maintenance windows
├── analytics/              # After-hours detection, uptime & availability calculations
├── command/                # User-scoped batch idempotency, Ed25519 signing, fresh scheduled auth
├── reporting/              # Dashboard summaries, CSV/Excel report exports
└── audit/                  # Locked-head hash-chained APP_AUDIT_LOG & PC_COMMAND_AUDIT
```

---

## 6. Agent Communication & Command Execution Sequence

```mermaid
sequenceDiagram
    participant Admin as Admin UI (React 19)
    participant API as Backend Command Module
    participant DB as PostgreSQL
    participant Agent as PCWatch Agent (Win/Linux)

    Admin->>API: POST /api/v1/admin/commands/power (user-scoped idempotencyKey, targets)
    API->>API: Validate RBAC, Step-Up MFA, Exclusions, Maintenance Window
    API->>DB: Insert PC_COMMAND_BATCH (request_hash) + PC_COMMANDs (PENDING, Ed25519 signed)
    API->>DB: Append PC_COMMAND_AUDIT & APP_AUDIT_LOG (serialized hash chain)
    API-->>Admin: 202 Accepted (batchId, excludedTargets, commands)

    Note over Agent: Next Heartbeat (with heartbeatIdempotencyKey)
    Agent->>API: POST /api/v1/agent/heartbeat
    API->>DB: Deduplicate via pc_heartbeat_dedup; mark command DELIVERED
    API-->>Agent: 200 OK { pendingCommands: [canonicalSignedPayload], cancelledCommandIds }

    Agent->>Agent: Verify Ed25519 signature (keyId), pcId, agentId, expiresAt, nonce
    Agent->>API: POST /api/v1/agent/commands/{id}/ack (ACKNOWLEDGED)

    alt Scheduled Command (scheduledFor != null)
        Note over Agent: At scheduledFor window, request fresh single-use execution authorization
        Agent->>API: POST /api/v1/agent/commands/{id}/authorize-execution
        API-->>Agent: 200 OK (AUTHORIZED + executionAuthNonce) or 410/409 (CANCELLED/EXPIRED)
    end

    Note over Agent: Grace-period countdown in ACKNOWLEDGED/AUTHORIZED (cancellable)
    Agent->>Agent: Detect active sessions; notify user (Session-0-safe) if grace > 0
    Agent->>API: POST /api/v1/agent/commands/{id}/result (EXECUTING — atomic gate)
    Agent->>Agent: Execute allowlisted OS shutdown/restart API
    Agent->>API: POST /api/v1/agent/commands/{id}/result (SUCCESS or OUTCOME_UNKNOWN on next boot)
```

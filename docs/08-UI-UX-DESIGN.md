# 08 — UI/UX Design (React 19)

## 1. Design Philosophy

The PCWatch frontend is built with **React 19 (TypeScript + Vite)**, **Tailwind CSS / shadcn/ui**, and **Apache ECharts (`echarts-for-react`)**.
- **Diagnostic Transparency**: Separate badges for **Agent Status**, **Ping Status** (`REACHABLE`, `TIMEOUT`, `HOST_UNREACHABLE`, `PROBE_ERROR`, `ICMP_BLOCKED`, `UNKNOWN`), and **Overall Status** (`ONLINE`, `OFFLINE`, `UNREACHABLE`, `STALE`, `AGENT_ERROR`, `SLEEPING`, `UNKNOWN`). The UI never labels unconfirmed timeouts as confirmed `ICMP_BLOCKED`.
- **Department-Scoped Views**: `DEPARTMENT_ADMIN` users automatically see only their assigned department's PCs and reports.
- **Explicit Safety**: Bulk power dialogs clearly list excluded targets and exclusion reasons.

---

## 2. Navigation & Information Architecture

```
PCWatch UI
├── /dashboard              # 9 KPI Summary Cards + After-Hours Alerts
├── /pcs                    # Inventory & Live Monitoring Table (Search, Filter, Bulk Actions)
│   ├── /pcs/:pcId          # PC Details (Status Breakdown, Charts, Power Events, Commands)
│   └── /pcs/import         # Excel/CSV Import Wizard (Column Mapping -> Preview -> Commit)
├── /commands               # Command Batches, Individual Command States (incl. OUTCOME_UNKNOWN) & Cancel
├── /analytics/after-hours  # Overnight, Weekend, Holiday & High-Uptime Reports
├── /schedules              # Office Hours, Holidays & Maintenance Windows
├── /agents                 # Enrollment Tokens, Pending Links Queue, Agent Versions & Health
├── /admin/users            # User & RBAC Role Management (SUPER_ADMIN)
└── /admin/audit-logs       # Hash-Chained Audit Trail & Integrity Status (SUPER_ADMIN, AUDITOR)
```

---

## 3. Key Views

### 3.1 Dashboard (`/dashboard`) & Inventory Table (`/pcs`)
- **9 Summary Cards**: Total PCs, Online, Offline/Unreachable, Stale Agents, Agent Errors, Unknown, Running After Hours, Pending Commands, Failed/Unknown-Outcome Commands.
- **Inventory Table**: Hostname, IP (with conflict badge if duplicate IP), OS, Department, Location, Agent Status, Ping Status, Overall Status, Last Heartbeat, Last Successful Ping, Uptime, Last Boot Time, Agent Version, Actions.
- **Pending Agent Links Queue (`/agents`)**: Allows admins to review `PENDING_LINK` agents (ambiguous hostname/MAC) and explicitly link them to a `pc_master` record or approve creating a new record without losing collected telemetry.

### 3.2 PC Details Page (`/pcs/:pcId`)
- **Status Diagnostic Panel**: Explains `overall_status` accurately from its inputs—for example:
  > `Agent: HEALTHY (14s ago) | Network: TIMEOUT (3 cycles) -> Overall: ONLINE (Agent-reachable; ICMP reachability unconfirmed — firewall or network policy may be dropping probes)`
- **Tabs**: Overview & ECharts (CPU/RAM/Disk/RTT), Power Events & Sessions (with confidence badges), After-Hours Breakdown, and Command History.

---

## 4. Safe Remote Power Confirmation Workflow

1. Admin selects 1 or N PCs and clicks **Shutdown** or **Restart**.
2. **Pre-flight Check Modal** displays:
   - **Eligible Targets**: Exact hostnames, IPs, and active user session warnings (`active_user_session = true`).
   - **Excluded Targets Panel**: Explicitly lists any selected PCs that were automatically excluded (e.g., `EXCLUDED_FROM_POWER_MGMT`, `NO_ACTIVE_AGENT`) along with the exact exclusion reason.
   - **Options**: Immediate vs. Scheduled Date/Time, Grace Period (default `60s`), and mandatory Reason.
3. **Step-Up MFA**: Admin enters **Password + TOTP** to obtain an `X-Elevation-Token`.
4. **Batch Progress Drawer**: Tracks the `pc_command_batch` aggregate status and per-PC transitions (`PENDING` -> `DELIVERED` -> `ACKNOWLEDGED` -> `AUTHORIZED` -> `EXECUTING` -> `SUCCESS` / `FAILED` / `CANCELLED` / `EXPIRED` / `OUTCOME_UNKNOWN`), with a **Cancel** button for `PENDING`/`DELIVERED`/`ACKNOWLEDGED`/`AUTHORIZED` commands (including during the grace-period countdown).

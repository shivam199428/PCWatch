# 12 — Assumptions and Open Questions

## 1. Architectural & Operational Assumptions

1. **Outbound HTTPS Reachability**: All ~2,000 endpoints can reach the central PCWatch server on TCP port `443` inside the private network.
2. **Local Admin Access for Manual Install**: Administrators installing the agent have local administrator (`sudo`/UAC) privileges on each endpoint.
3. **No AD/GPO Dependency**: All inventory, authentication, and agent deployment work 100% independently of Active Directory (`egov.cdac.in`).
4. **Clock Synchronization**: Endpoints and the central server are reasonably time-synced (within +/- 2 minutes); command expiry checks account for minor skew using `serverTime` from heartbeat responses.
5. **ICMP Policy Variability**: Some subnets or host firewalls may block ICMP; PCWatch treats ICMP as supplementary and never requires it for `ONLINE` status.

---

## 2. Finalized Architectural Decisions vs. Organizational Confirmations

### A. Finalized Architectural Decisions (Ready for Implementation)
These decisions are technically finalized in the architecture and **do not block Phase 2**:
- **OQ-1 (Agent Language)**: **Go (latest stable supported GA release)** for both Windows and Linux agents.
- **OQ-2 (Command Delivery)**: **HTTPS polling** piggybacked on the 60s heartbeat with configurable fast-poll (15s), plus fresh pre-execution authorization (`authorize-execution`) for scheduled commands.
- **OQ-3 (Shutdown Grace Period)**: **60-second default grace period** with Session-0-safe named-pipe user notification on Windows, desktop/TTY notification on Linux, and administrator-controlled cancellation.
- **OQ-5 (Raw Telemetry Retention)**: **At least 30 complete UTC calendar days** of raw daily partitions (`pc_heartbeat`, `pc_ping_history`), dropped only after verified daily aggregation; **3+ years** for daily aggregates and hash-chained audit logs.
- **OQ-6 (Excel Inventory Format)**: **Configurable column mapping** in the Phase 4 import wizard; the actual Excel file can be supplied later without blocking design.
- **OQ-7 (MFA for Power Operations)**: **Password + TOTP** step-up re-authentication required for all remote shutdown/restart commands.

### B. Decisions Requiring Organizational Confirmation (Non-Blocking for Phase 2)
These depend on organizational IT/infrastructure availability and are **not** assumed as confirmed:
- **OQ-4 (TLS Certificate Source)**: Organizational internal CA certificate (preferred for `pcwatch.egov.cdac.in`) vs. dedicated PCWatch Internal Root CA bundled into the MSI/Linux installers. *Does not block Phase 2 backend/DB work; required before Phase 14 production deployment.*
- **OQ-8 (Central Server OS)**: Enterprise-supported Linux distribution (e.g., Ubuntu 24.04 LTS or RHEL 9), subject to organizational infrastructure availability. *Does not block Phase 2 development.*
- **OQ-9 (Retention Compliance Confirmation)**: Confirm whether retaining 30+ complete UTC days of raw telemetry + 3+ years of aggregates and audit logs satisfies internal organizational audit/compliance policies.

# PCWatch — Phase 13: Reporting & Audit Implementation Report

**Disposition:** PASS  
**Date:** 2026-12-22  
**Scope:** Phase 13 (CSV/XLSX Report Exports, Server-Side Audit Viewer, APP_AUDIT & COMMAND_AUDIT Integrity Verification)

---

## 1. Executive Summary
Phase 13 delivers secure, RBAC- and department-scoped CSV and streaming XLSX reporting across 7 enterprise report categories, alongside a read-only administrative audit viewer and explicit RFC 8785 JCS + SHA-256 chain-integrity verification UI for both `APP_AUDIT` and `COMMAND_AUDIT`. All backend unit tests, PostgreSQL 18.4 integration tests (including a 2,000-endpoint XLSX scale benchmark), Testcontainers full-suite regression tests, and React/TypeScript/Vitest checks passed with zero failures.

## 2. Scope
Implemented strictly within Phase 13 boundaries:
- 7 report categories with bounded previews (`100` rows) and bounded exports (`50,000` rows max, `366`-day max range).
- Formula-injection-safe UTF-8 CSV and Apache POI `SXSSFWorkbook` streaming XLSX exports.
- Server-side filtered, paginated audit viewer (`APP_AUDIT` and `COMMAND_AUDIT` kept strictly separate).
- Explicit integrity verification (`VALID`, `INVALID`, `INCOMPLETE`, `VERIFICATION_ERROR`) with sensitive-field redaction.
- No Phase 14 deployment/installer work, no new infrastructure, and no mutations to existing audit storage.

## 3. Existing Components Reused
- `AuditService` (`APP_AUDIT` & `COMMAND_AUDIT` RFC 8785 JCS + SHA-256 verification and append-only insertion)
- `DepartmentAccessGuard` & `PcWatchPrincipal` (`PERM_VIEW_REPORTS`, `PERM_VIEW_AUDIT_LOGS`, `DEPARTMENT_ADMIN` scoping)
- Existing PostgreSQL tables (`pc_master`, `pc_department`, `pc_location`, `pc_agent`, `pc_status_current`, `pc_uptime_daily_agg`, `pc_ping_daily_agg`, `pc_command`, `pc_command_batch`, `pc_command_audit`, `pc_import_history`, `app_audit_log`, `audit_chain_head`)
- Existing Apache POI `5.5.1` (`poi-ooxml`) dependency in `backend/pom.xml`

## 4. Report Categories
1. `INVENTORY`: Endpoint inventory + live status (`pc_master`, `pc_status_current`, `pc_agent`).
2. `AVAILABILITY`: Daily uptime & availability (`Online / (Online + Confirmed Offline) * 100`, `N/A` when denominator is 0).
3. `AFTER_HOURS`: After-hours, weekend, holiday online durations + observed user session duration (`pc_uptime_daily_agg`).
4. `NETWORK`: Daily ICMP monitoring counts (`total_probes`, `reachable_probes`, `timeout_probes`, `unreachable_probes`, `probe_error_probes`, `blocked_probes`, `avg_rtt_ms`, coverage %).
5. `AGENT_HEALTH`: Agent enrollment, version compliance, heartbeat & token expiry timestamps (never exports token hashes or secrets).
6. `REMOTE_POWER`: Remote shutdown/restart commands, requester, scheduled/execution timestamps, final state (preserving `OUTCOME_UNKNOWN`), and latest `pc_command_audit` sequence.
7. `IMPORT_HISTORY`: Bulk import summary (`pc_import_history`, never exports raw uploaded `parsed_rows`).

## 5. CSV Export Implementation
- Implemented in [CsvExportService.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/report/CsvExportService.java): UTF-8 encoding, `\r\n` line endings, RFC 4180 quoting for commas/quotes/newlines, UTC ISO timestamps, empty string for nulls, and `Content-Disposition: attachment` + `Cache-Control: no-store` + `X-Content-Type-Options: nosniff`.

## 6. XLSX Export Implementation
- Implemented in [XlsxExportService.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/report/XlsxExportService.java) using Apache POI `SXSSFWorkbook(100)` (`setCompressTempFiles(true)`):
  - `Summary` metadata sheet (title, category, generated UTC timestamp, reporting period, reporting timezone, total rows).
  - Data sheet with bold header, frozen header row (`createFreezePane(0, 1)`), auto-filter, integer/decimal/percentage formatting, and bounded column widths.

## 7. Formula-Injection Protection
- Implemented in [SpreadsheetSanitizer.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/report/SpreadsheetSanitizer.java): any string cell starting with `=`, `+`, `-`, `@`, `\t`, or `\r` (including after leading whitespace) is prefixed with `'` in both CSV and XLSX. Untrusted text is never passed to `setCellFormula`.

## 8. Large-Export Handling
- `ReportRepository` uses `fetchSize = 500` and `LIMIT (maxRows + 1)` (`50,001`). Exceeding `50,000` rows throws `ExportLimitExceededException` (`413 Payload Too Large` RFC 9457 ProblemDetail) rather than silently truncating.
- `SXSSFWorkbook(100)` keeps at most 100 rows in memory and always executes `wb.dispose()` and `wb.close()` in `finally` to clean up temporary files.

## 9. Report Filters
- Validated in [ReportService.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/report/ReportService.java): `fromDate <= toDate`, max range `366` days, valid IANA `ZoneId`, department/location/PC/OS/status filters.

## 10. Department Isolation
- `DEPARTMENT_ADMIN` users are restricted to `principal.departmentId()` in `ReportService.validateAndScopeFilter(...)`; requesting another department returns `403 Forbidden`.

## 11. Audit Viewer Architecture
- Implemented in [AuditQueryService.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/audit/AuditQueryService.java) and [AuditQueryController.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/audit/AuditQueryController.java) (`PERM_VIEW_AUDIT_LOGS`).
- Server-side filtering (`stream`, `from`, `to`, `actor`, `action`, `resourceType`, `resourceId`, `departmentId`, `outcome`, `search`) and bounded pagination (`size <= 100`, ordered by `chain_seq DESC`).
- Recursive sensitive-key redaction (`password`, `token`, `secret`, `privateKey`, `totpSecret`, etc. → `"[REDACTED]"`).

## 12. `APP_AUDIT` Handling
- Queries `app_audit_log` joined with `app_user` for department filtering; read-only (`SELECT` only).

## 13. `COMMAND_AUDIT` Handling
- Queries `pc_command_audit` joined with `pc_command` and `pc_master` for department filtering; kept separate from `APP_AUDIT`; read-only.

## 14. Audit-Chain Verification
- Implemented in [AuditIntegrityService.java](file:///D:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/audit/AuditIntegrityService.java): compares `audit_chain_head` (`last_seq`, `last_hash`) against full RFC 8785 JCS + SHA-256 chain recomputation, returning `VALID`, `INVALID`, `INCOMPLETE`, or `VERIFICATION_ERROR`. Every verification run is recorded as `AUDIT_CHAIN_VERIFIED` in `APP_AUDIT`.

## 15. APIs
- `GET /api/v1/admin/reports/metadata`
- `GET /api/v1/admin/reports/preview`
- `GET /api/v1/admin/reports/export`
- `GET /api/v1/admin/audit/events`
- `GET /api/v1/admin/audit/events/{stream}/{auditId}`
- `POST /api/v1/admin/audit/verify`
- *(Existing `/api/v1/admin/audit-logs` and `/api/v1/admin/audit-logs/verify` preserved unchanged.)*

## 16. Frontend Implementation
- [ReportsPage.tsx](file:///D:/StatusMonitor/frontend/src/pages/ReportsPage.tsx): Category, department, location, date range, timezone, CSV/XLSX toggle, top-100 preview, and duplicate-safe export download.
- [AuditViewerPage.tsx](file:///D:/StatusMonitor/frontend/src/pages/AuditViewerPage.tsx): Separate `APP_AUDIT`/`COMMAND_AUDIT` tabs, server-side filters, pagination, read-only detail modal, and explicit chain-integrity verification panel.
- Integrated into [AppShell.tsx](file:///D:/StatusMonitor/frontend/src/components/layout/AppShell.tsx) and [App.tsx](file:///D:/StatusMonitor/frontend/src/App.tsx).

## 17. Database Changes
- None required (`V1`–`V8` reused as-is).

## 18. Security & Privacy Controls
- Server-side RBAC (`PERM_VIEW_REPORTS`, `PERM_VIEW_AUDIT_LOGS`) and `DepartmentAccessGuard`.
- CSV/XLSX formula-injection neutralization (`SpreadsheetSanitizer`).
- Safe filenames (`[A-Za-z0-9._-]`), `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`.
- Zero export of credentials, token hashes, or signing keys; sensitive JSON audit details redacted.
- Every preview, export, and integrity verification logged to `APP_AUDIT`.

## 19. Unit-Test Results
- `ReportingAndAuditUnitTest`: **3/3 passed** (CSV/XLSX formula-injection neutralization & POI workbook parsing, filename & filter validation + department isolation, audit JSON redaction).

## 20. PostgreSQL 18.4 Integration Results
- `ReportingAndAuditPg18IntegrationTest` on fresh disposable PostgreSQL 18.4 (`127.0.0.1:5433/pcwatch_p13`): **1 run, 0 failed, 0 errors, 0 skipped** (all 7 report categories, CSV/XLSX verification, `DEPARTMENT_ADMIN` isolation, audit viewer, `APP_AUDIT` & `COMMAND_AUDIT` `VALID` verification, `pcwatch_app` `UPDATE`/`DELETE` denial on `app_audit_log`).

## 21. Export-File Verification Results
- Verified actual generated CSV (UTF-8, RFC 4180 quoting, `'=CMD|'/C calc'!A0`) and XLSX (parsed via `XSSFWorkbook`: 2 sheets `Summary` & `availability`, `CellType.STRING` for sanitized text, `CellType.NUMERIC` for numeric/percentage cells).

## 22. Frontend Test / Build Results
- `npx vitest run`: **8/8 passed**
- `npx tsc -b`: **0 errors**
- `npm run build`: **vite build succeeded**

## 23. Regression-Test Results
- Full backend `mvn test` (Docker Testcontainers `postgres:16-alpine`): **60 run, 0 failed, 0 errors, 16 skipped** (opt-in `LocalPostgresIntegrationTest`, `RemotePowerCommandPg18IntegrationTest`, `ReportingAndAuditPg18IntegrationTest` — the latter two executed directly against PostgreSQL 18.4).

## 24. Performance Measurements
- **2,000-Endpoint Scale Benchmark (PostgreSQL 18.4)**: `PHASE13_BENCHMARK_2000_XLSX: rows>=2002, bytes=181271, durationMs=946` (streaming `SXSSFWorkbook(100)` generated a 181 KB XLSX for 2,002 endpoints in **946 ms**).

## 25. Known Limitations
- Previews are bounded to `100` rows; exports are bounded to `50,000` rows (`413` if exceeded).
- `APP_AUDIT` and `COMMAND_AUDIT` chain verification loads ordered records for full hash recomputation (appropriate for enterprise audit verification, run explicitly on demand).

## 26. Deferred Features
- Phase 14: Windows MSI / Linux `.deb`/`.rpm` packaging, production Nginx deployment, and systemd/service installer automation.

## 27. Final Disposition
**PASS** — All Phase 13 implementation, security, export-file, PostgreSQL 18.4, 2,000-endpoint scale, frontend, and Phases 2–12 regression criteria are met.

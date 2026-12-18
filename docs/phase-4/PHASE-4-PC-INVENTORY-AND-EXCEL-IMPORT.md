# Phase 4 — PC Inventory Management & Excel Import Report

## 1. Approved Documents & Prior Phase Components Reused
- Reviewed all 12 approved Phase 1 documents (`04`, `05`, `07`, `10`, `11`, `12`) plus Phase 2 and Phase 3 reports.
- Reused: `PcWatchProperties`, `ClockConfig` (UTC), `GlobalExceptionHandler` (RFC 9457 `ProblemDetail`), `DepartmentAccessGuard`, `AuditService` (RFC 8785 JCS + SHA-256), `Permission`/`RolePermissionMatrix`, and `pc_department` from `V2`.

---

## 2. Database Migrations & Schema (`V3__pc_inventory_and_import.sql`)
Added `src/main/resources/db/migration/V3__pc_inventory_and_import.sql` (without modifying `V1` or `V2`):
- `pc_location`: Physical sites (`location_id PK`, `code UNIQUE`, `name`, `timezone`).
- `pc_master`: Canonical inventory (`pc_id UUID PK` independent of mutable IP/hostname/MAC; nullable `UNIQUE` `asset_number` and `serial_number`; non-unique `hostname`, `ip_address INET`, `mac_address MACADDR`; `os_family` check constraint; `registration_source` check constraint; `ip_conflict`, `is_excluded_from_power_mgmt`, `is_active`, `created_by`/`updated_by` FKs; indexes on hostname, IP, MAC, department, location, active).
- `pc_import_preview`: Staged preview storage (`preview_id PK`, `uploaded_by`, `department_id`, `parsed_rows JSONB`, `error_summary JSONB`, `expires_at`, `committed_at`).
- `pc_import_history`: Committed import audit summary (`import_id PK`, `total_rows`, `created_count`, `updated_count`, `error_count`, `error_summary JSONB`).
- **Least-Privilege Grants**: `pcwatch_app` receives `SELECT, INSERT, UPDATE` on `pc_location`, `pc_master`, `pc_import_preview`; `SELECT, INSERT` on `pc_import_history`; and `INSERT` on `pc_department`.

---

## 3. Inventory APIs Implemented
- `GET /api/v1/admin/pcs` (`PERM_VIEW_PCS`): Paginated search (`search`, `departmentId`, `locationId`, `osFamily`, `active`, `sortField`, `sortDir`). Automatically scoped to `principal.departmentId()` for `DEPARTMENT_ADMIN`.
- `GET /api/v1/admin/pcs/{pcId}` (`PERM_VIEW_PCS`): Detail view enforcing `DepartmentAccessGuard` (`403` on cross-department IDOR).
- `GET /api/v1/admin/pcs/stats` (`PERM_VIEW_PCS`): Department-scoped inventory counts.
- `POST /api/v1/admin/pcs` (`PERM_REGISTER_PCS`): Manual registration (`MANUAL`), IPv4/MAC validation, duplicate `assetNumber`/`serialNumber` `409 Conflict`, IP collision flagging (`ipConflict = true`) without silent merge.
- `PATCH /api/v1/admin/pcs/{pcId}` (`PERM_REGISTER_PCS`): Updates attributes, department, exclusion flags, or `active` status (reactivate/deactivate).
- `GET/POST /api/v1/admin/departments` & `/api/v1/admin/locations`.

---

## 4. Excel / CSV Import Architecture & Security
- **Apache POI `5.5.1`**: `ExcelParserService` supports `.xlsx` and `.csv`, enforcing 10 MB max file size, 10,000 max rows, 50 max columns, `.xlsx` ZIP magic-byte verification (`PK\x03\x04`), `ZipSecureFile.setMinInflateRatio(0.01)` zip-bomb protection, and rejecting `.xlsm`/macros.
- **Configurable Column Mapping**: Supports custom JSON `columnMapping` or standard header aliases (`ip`, `ip_address`, `hostname`, `asset_tag`, `serial_number`, `department`, `location`, `os`, etc.).
- **Preview & Commit (`PcImportService`)**:
  - `POST /api/v1/admin/pcs/import/preview`: Validates IPv4/MAC/OS/dept/location, detects within-file duplicates and existing-DB conflicts, enforces `DEPARTMENT_ADMIN` department scope, and returns row-level errors (`rowNumber`, `field`, `originalValue`, `errorCode`, `reason`).
  - `POST /api/v1/admin/pcs/import/commit`: Commits valid rows atomically (`SKIP` or `FAIL_ON_CONFLICT`), prevents double-commit via `FOR UPDATE`, records `pc_import_history`, and audits via `AuditService`.
  - `GET /api/v1/admin/pcs/import/history`: Lists recent imports (scoped by `uploaded_by` for `DEPARTMENT_ADMIN`).

---

## 5. RBAC, Department Isolation & Audit Events
- Reused all 5 roles (`SUPER_ADMIN`, `IT_ADMIN`, `MONITORING_OPERATOR`, `DEPARTMENT_ADMIN`, `AUDITOR`).
- `AuditService` records `PC_CREATED`, `PC_UPDATED`, `PC_DEPARTMENT_CHANGED`, `PC_DEACTIVATED`, `PC_REACTIVATED`, `DEPARTMENT_CREATED`, `LOCATION_CREATED`, `EXCEL_IMPORT_PREVIEWED`, and `EXCEL_IMPORT_COMPLETED`.

---

## 6. Build, Test Results & Disposition
- **`mvn clean test`**: **BUILD SUCCESS** (7.325s; 38 main + 7 test Java files compiled to Java 21 bytecode).
  - **Unit Tests**: **15 run, 0 failures, 0 errors, 0 skipped**:
    - `InventoryAndExcelUnitTest`: **4/4 passed** (IPv4/MAC/OS validation, `.xlsx` custom mapping + magic-byte/macro rejection + missing IP column, `DEPARTMENT_ADMIN` cross-dept `AccessDeniedException` + duplicate asset `409` + IP collision flagging + audit recording, CSV import preview error detection).
    - `AuditAndBootstrapSecurityUnitTest`: **5/5 passed**.
    - `AuthSecurityUnitTest`: **4/4 passed**.
    - `FoundationUnitTest`: **2/2 passed**.
  - **PostgreSQL Testcontainers Integration Tests**: **7 skipped (`BLOCKED`)** (`InventoryIntegrationTest` 1, `AuthRbacIntegrationTest` 2, `PostgresFoundationIntegrationTest` 4) — Docker is unavailable on the host; local `postgresql-x64-18` was left untouched per operational guardrails.
- **Phase 5 Prerequisites**: Go toolchain (latest stable supported GA, e.g., Go 1.27.x) for implementing the monitoring-only Windows agent (`PCWatchAgent`).

**Final Disposition: PASS WITH QUALIFICATIONS**

# Phase 2 to 4 — PostgreSQL Integration Verification Report

## 1. Objective & Scope
Execute real PostgreSQL integration verification across Phases 2, 3, and 4 (`V1`–`V3` Flyway migrations, `pcwatch_app` least-privilege roles, Auth/JWT/Refresh/MFA/RBAC, RFC 8785 audit hash chain, PC inventory, department isolation, and CSV/Excel import), identify and fix genuine defects, and report actual results.

---

## 2. Environment & Disposable PostgreSQL 18.4 Setup
- **Docker**: Not installed on the Windows host (`docker` and `wsl` unavailable); therefore `@Testcontainers(disabledWithoutDocker = true)` classes remain skipped when Docker is absent.
- **Disposable PostgreSQL 18.4 Instance**: Initialized an isolated, disposable PostgreSQL 18.4 cluster in scratch storage on `127.0.0.1:5433` (`pcwatch_test`, owner `pcwatch_migrator`) without touching the existing `postgresql-x64-18` service on port `5432`, executed the full integration suite (`ExternalPostgresVerificationTest`), and stopped the disposable instance afterward.

---

## 3. Flyway `V1`–`V3` & PostgreSQL Schema Verification
- Executed against a fresh empty `pcwatch_test` database:
  - `V1__init_foundation.sql` (`init foundation`): **SUCCESS**
  - `V2__auth_rbac_audit.sql` (`auth rbac audit`): **SUCCESS**
  - `V3__pc_inventory_and_import.sql` (`pc inventory and import`): **SUCCESS**
- Verified `flyway_schema_history` records all 3 migrations with `success = true`, `audit_chain_head` genesis rows exist, `CHECK` constraints reject invalid rows, and `pcwatch_app` is restricted via `SET LOCAL ROLE pcwatch_app` (cannot `UPDATE chain_name`, cannot `DELETE` from `audit_chain_head` or `app_audit_log`).

---

## 4. Phase 2–4 Integration Results (`ExternalPostgresVerificationTest`)
All **3 comprehensive integration suites** passed against **PostgreSQL 18.4**:
1. **`phase2FlywayV1ToV3AndRolePrivilegesAreEnforced`**: Verified Flyway `V1`–`V3`, `audit_chain_head` constraints, `pcwatch_app` column-level grants, `/actuator/health` (`200 UP`), and `/api/v1/system/info` (`401` unauthenticated, `200` authenticated).
2. **`phase4InventoryDepartmentIsolationAndCsvImportWorkOnPostgres`**: Verified department creation (`ENG`, `FIN`), `DEPARTMENT_ADMIN` cross-department `403 Forbidden`, `MONITORING_OPERATOR` read-only `403` on `POST /pcs`, manual `PC_CREATED`, CSV import preview + commit (`SKIP`, `createdCount = 1`), duplicate commit `409 Conflict`, and RFC 8785 audit chain verification (`valid = true`).
3. **`phase3AuthBootstrapRefreshReuseMfaAndAuditVerifyWorkOnPostgres`**: Verified `admin` / `Admin@123` Argon2id bootstrap (`must_change_password = true`), invalid login `401`, refresh rotation, refresh-token reuse detection revoking the entire family, TOTP MFA enrollment & activation, step-up `/reauthenticate` `elevationToken`, and `/api/v1/admin/audit-logs/verify` (`valid = true`).

---

## 5. Defects Identified & Fixed
1. **Jackson 3 Primitive `boolean` Null-Mapping Defect (`PcDtos.CreatePcRequest` & `GlobalExceptionHandler`)**:
   - *Symptom*: Omitting optional `excludedFromPowerMgmt` in JSON `POST /api/v1/admin/pcs` threw `HttpMessageNotReadableException` (`500 Internal Server Error`) because Jackson 3 defaults `FAIL_ON_NULL_FOR_PRIMITIVES` to `true`.
   - *Fix*: Changed `CreatePcRequest.excludedFromPowerMgmt` from `boolean` to `Boolean` (defaulting to `false` in `PcInventoryService.createPc`), and added `@ExceptionHandler(HttpMessageNotReadableException.class)` in `GlobalExceptionHandler` to return `400 Bad Request` (RFC 9457 `ProblemDetail`) on malformed JSON.
2. **Test Transaction Scope Defect (`PostgresFoundationIntegrationTest`)**:
   - *Symptom*: `SET LOCAL ROLE pcwatch_app` in auto-commit mode reverted immediately before the subsequent `UPDATE`/`DELETE` assertions.
   - *Fix*: Wrapped `SET LOCAL ROLE pcwatch_app` assertions in `TransactionTemplate` with `status.setRollbackOnly()`.

---

## 6. Final Regression Results (`mvn clean test`)
Executed against clean `pcwatch_test` (`PostgreSQL 18.4`, `10.512s`, **BUILD SUCCESS**):
- **Total Tests**: 25
- **Passed**: **18** (`ExternalPostgresVerificationTest`: 3, `AuditAndBootstrapSecurityUnitTest`: 5, `AuthSecurityUnitTest`: 4, `FoundationUnitTest`: 2, `InventoryAndExcelUnitTest`: 4)
- **Failed / Errors**: **0**
- **Skipped (Docker-only Testcontainers wrappers)**: **7** (`PostgresFoundationIntegrationTest`: 4, `AuthRbacIntegrationTest`: 2, `InventoryIntegrationTest`: 1 — all equivalent scenarios verified via `ExternalPostgresVerificationTest` on PostgreSQL 18.4).

---

## 7. Final Disposition

**PASS WITH QUALIFICATIONS**

- **Verified End-to-End**: All Phase 2, 3, and 4 database migrations (`V1`–`V3`), role permissions, auth/RBAC/MFA, RFC 8785 audit hash chain, inventory, and CSV import workflows passed against real **PostgreSQL 18.4**.
- **Qualification**: Docker Engine is not installed on this Windows host, so the Testcontainers container-lifecycle wrapper classes remain skipped until run in a Docker-enabled environment.

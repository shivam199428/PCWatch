# Phase 3 — Authentication & Authorization (RBAC) Report

## 1. Approved Documents & Phase 2 Components Reviewed
- Reviewed all 12 approved Phase 1 documents (`02`, `04`, `05`, `07`, `10`, `11`, `12` in particular) and `docs/phase-2/PHASE-2-BACKEND-FOUNDATION-AND-DATABASE-IMPLEMENTATION.md`.
- Reused Phase 2 foundation: `PcWatchProperties`, `ClockConfig` (UTC), `OpenApiConfig`, `GlobalExceptionHandler` (RFC 9457 `ProblemDetail`), `V1__init_foundation.sql` (`pcwatch_app` role, `audit_chain_head`).

---

## 2. Database Migrations & Schema Changes
Added `src/main/resources/db/migration/V2__auth_rbac_audit.sql` (without modifying `V1__init_foundation.sql`):
- `pc_department`, `app_user`, `app_role` (seeded with `SUPER_ADMIN`, `IT_ADMIN`, `MONITORING_OPERATOR`, `DEPARTMENT_ADMIN`, `AUDITOR`), `app_user_role`, `app_refresh_token`, `app_audit_log`.
- **Least-Privilege Grants**: `pcwatch_app` receives `SELECT` on `pc_department`, `app_role`; `SELECT, INSERT, UPDATE` on `app_user`, `app_refresh_token`; `SELECT, INSERT, DELETE` on `app_user_role`; and **`SELECT, INSERT` only** on `app_audit_log` (no `UPDATE`/`DELETE`), alongside `SELECT` + column-level `UPDATE (last_seq, last_hash, updated_at)` on `audit_chain_head` from `V1`.

---

## 3. RFC 8785 JCS Audit Hash Canonicalization Findings & Correction
- **Finding**: The initial `AuditService` relied on Jackson `ORDER_MAP_ENTRIES_BY_KEYS` + a custom `normalizeMap` helper, which was **not** fully RFC 8785 compliant (e.g., `1.0` vs `1`, `-0.0` vs `0`, nested maps inside arrays, and ECMAScript number/string canonicalization rules).
- **Correction**: Added `io.github.erdtman:java-json-canonicalization:1.1` (RFC 8785 JCS reference library) to `pom.xml` and updated `AuditService.java` (`canonicalizeJson` / `canonicalizeJsonBytes` using `org.erdtman.jcs.JsonCanonicalizer`).
- **Consistency**: Both `record()` (hash generation + `details` JSONB normalization) and `verifyChain()` / `verifyEntries()` invoke the exact same `computeAppAuditHash()` -> `canonicalizeAppAuditBytes()` -> `JsonCanonicalizer.getEncodedUTF8()` -> lowercase 64-char hex SHA-256 pipeline.
- **Audit Transaction & Privileges Verified**: `AuditService.record()` runs in a single `@Transactional` boundary locking `audit_chain_head` via `SELECT ... FOR UPDATE`, allocating `nextSeq = prevSeq + 1`, inserting `app_audit_log`, and updating `audit_chain_head` atomically.

---

## 4. JWT Signing-Key Security Findings (`JwtService.java`)
- Verified:
  - Production (`pcwatch.environment=prod`) **fails closed** (`IllegalStateException`) if `PCWATCH_JWT_SIGNING_SECRET` is missing.
  - Minimum 32-byte (256-bit) HMAC secret length is enforced (`decoded.length < 32` throws `IllegalStateException`).
  - No production secret is hardcoded in Java or YAML (`application.yml` defaults to empty; `application-dev.yml.example` documents `PCWATCH_JWT_SIGNING_SECRET`).
  - Ephemeral key generation is strictly restricted to non-`prod` environments.
  - Signature, `iss`, `aud`, `exp`, and `typ` (`access` vs `elevation`) validation are enforced, preventing token substitution.

---

## 5. TOTP Encryption-Key Protection Findings (`TotpService.java`)
- Verified:
  - Uses `AES/GCM/NoPadding` with a 256-bit key, 12-byte `SecureRandom` IV per encryption (never reused), and 128-bit authentication tag.
  - Production (`prod`) **fails closed** (`IllegalStateException`) if `PCWATCH_TOTP_ENC_KEY` is missing; keys are never stored in PostgreSQL.
  - GCM tag tampering fails closed (`IllegalStateException`).
  - TOTP secrets are never logged or exposed in `UserSummary`, `UserProfileDto`, or `app_user` list APIs (returned only once in `/mfa/enroll` response).
  - Documented `PCWATCH_TOTP_ENC_KEY` in `application-dev.yml.example`.

---

## 6. Initial `SUPER_ADMIN` Bootstrap Verification (`SuperAdminBootstrap.java`)
- Verified:
  - Non-`prod`: creates `admin` / `Admin@123` with `SUPER_ADMIN` role (full `Permission` set via `RolePermissionMatrix`), `department_id = null`, `must_change_password = true`, Argon2id hash, and `BOOTSTRAP_ADMIN_CREATED` audit record.
  - Idempotent: repeated restarts skip creation if any `SUPER_ADMIN` or `admin` already exists (never resetting passwords).
  - `prod`: **never** seeds `Admin@123`; only creates `admin` if `PCWATCH_BOOTSTRAP_ADMIN_PASSWORD` is explicitly supplied.

---

## 7. Source Code Changes Made in Final Review
- `backend/pom.xml`: Added `io.github.erdtman:java-json-canonicalization:1.1`.
- `backend/src/main/java/com/pcwatch/backend/audit/AuditService.java`: Replaced custom map-sorting canonicalization with RFC 8785 `JsonCanonicalizer` and exposed `verifyEntries()` / `computeAppAuditHash()`.
- `backend/src/main/resources/application-dev.yml.example`: Documented `PCWATCH_JWT_SIGNING_SECRET`, `PCWATCH_TOTP_ENC_KEY`, and `PCWATCH_BOOTSTRAP_ADMIN_PASSWORD` placeholders.
- `backend/src/test/java/com/pcwatch/backend/AuditAndBootstrapSecurityUnitTest.java`: Added 4 test methods covering RFC 8785 vectors, audit tampering/missing/reordering detection, JWT/TOTP prod fail-closed & GCM tamper rejection, and `SuperAdminBootstrap` dev/prod/idempotency rules.

---

## 8. Timestamp Precision & Audit-Record Reproducibility Verification
- **Java-to-PostgreSQL Timestamp Lifecycle**:
  1. `AuditService.record()` normalizes `Instant.now(clock)` via `.truncatedTo(ChronoUnit.MICROS)` **before** both canonicalization and `INSERT`.
  2. `canonicalizeAppAuditBytes()` formats `occurredAt` with `yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'` in `ZoneOffset.UTC` (exact 6-digit microsecond UTC ISO-8601).
  3. Persisted to PostgreSQL `TIMESTAMPTZ` (microsecond precision) via `Timestamp.from(occurredAt)` (zero sub-microsecond truncation).
  4. Retrieved via `rs.getObject("occurred_at", OffsetDateTime.class).toInstant()` (timezone-independent JDBC 4.2 mapping, avoiding JVM-default-timezone `Timestamp` parsing).
  5. `verifyChain()` / `verifyEntries()` reconstructs the identical 12-field logical JSON object from persisted `app_audit_log` columns (`details::text` parsed by Jackson and re-canonicalized via RFC 8785 `JsonCanonicalizer`).
- **Source Code Update**: Switched `AuditService.mapRow()` from `rs.getTimestamp("occurred_at").toInstant()` to `rs.getObject("occurred_at", OffsetDateTime.class).toInstant()`, and added `timestampPrecisionAndDbRoundTripReproducibilityHold` to `AuditAndBootstrapSecurityUnitTest.java`.

---

## 9. Build, Test Results & Disposition
- **`mvn clean test`**: **BUILD SUCCESS** (4.665s; 27 main + 5 test Java files compiled to Java 21 bytecode).
  - **Unit Tests**: **11 run, 0 failures, 0 errors, 0 skipped**:
    - `AuditAndBootstrapSecurityUnitTest`: **5/5 passed** (RFC 8785 vectors, timestamp microsecond normalization & DB round-trip reproducibility, tampering/missing/reordering detection, JWT/TOTP prod fail-closed & GCM tamper rejection, `SuperAdminBootstrap`).
    - `AuthSecurityUnitTest`: **4/4 passed**.
    - `FoundationUnitTest`: **2/2 passed**.
  - **PostgreSQL Testcontainers Integration Tests**: **6 skipped (`BLOCKED`)** (`AuthRbacIntegrationTest` 2, `PostgresFoundationIntegrationTest` 4) — Docker is not installed/running on this Windows host; local `postgresql-x64-18` was left untouched per operational guardrails.
- **Phase 4 Prerequisites**: Docker (or dedicated `pcwatch_dev` PostgreSQL DB) to run the 6 skipped Testcontainers integration tests.

**Final Disposition: PASS WITH QUALIFICATIONS**

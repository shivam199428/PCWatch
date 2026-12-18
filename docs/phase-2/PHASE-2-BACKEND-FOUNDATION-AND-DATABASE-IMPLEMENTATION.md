# Phase 2 — Backend Foundation & Database Implementation Report

## 1. Pre-Implementation Review & Approved References
Reviewed all 12 approved Phase 1 documents in `d:\StatusMonitor\docs\`, focusing on:
- `02-SYSTEM-ARCHITECTURE.md` (modular monolith boundaries)
- `03-TECHNOLOGY-EVALUATION.md` (Java 21 LTS, Spring Boot 4.x GA, BOM-managed dependencies, springdoc 3.x, Testcontainers 2.x)
- `04-DATABASE-DESIGN.md` (`pcwatch_migrator` / `pcwatch_app` roles, `audit_chain_head`, `system_config` foundation)
- `07-SECURITY-AND-NETWORK-REQUIREMENTS.md` (column-level `audit_chain_head` permissions, RFC 9457 Problem Details)
- `10-IMPLEMENTATION-ROADMAP.md` & `11-TESTING-STRATEGY.md` (Phase 2 scope and boundary)

---

## 2. Selected Dependency Versions & Compatibility Verification

Verified directly against Maven Central (`repo1.maven.org`) on `2026-12-18`:

| Component | Selected Version | Notes |
|---|---|---|
| **Java Target** | **Java 21 LTS** (`<maven.compiler.release>21</maven.compiler.release>`) | Host JDK is `25.0.2 LTS` compiling to Java 21 bytecode |
| **Spring Boot** | **`4.2.1` GA** | Latest stable 4.2.x GA (`spring-boot-starter-parent`) |
| **Spring Boot Starters** | `webmvc`, `validation`, `data-jpa`, `jdbc`, `flyway`, `actuator` (`4.2.1`) | BOM-managed modular starters |
| **Flyway PostgreSQL** | `flyway-database-postgresql` (BOM-managed) | Compatible with Spring Boot 4.2.1 |
| **PostgreSQL JDBC** | `org.postgresql:postgresql` (BOM-managed) | Runtime scope |
| **OpenAPI / Swagger** | `org.springdoc:springdoc-openapi-starter-webmvc-ui:3.3.0` | Latest stable 3.x GA compatible with Spring Boot 4.x |
| **Testcontainers** | `2.0.5` (`testcontainers-junit-jupiter`, `testcontainers-postgresql`, BOM-managed) | Used with `@ServiceConnection` |

---

## 3. Implemented Backend Project Structure

Location: `d:\StatusMonitor\backend\`
- `pom.xml` — Maven build, Java 21 release target, Spring Boot 4.2.1 BOM, springdoc 3.3.0, Testcontainers 2.0.5.
- `src/main/java/com/pcwatch/backend/`:
  - `PcWatchBackendApplication.java` — Spring Boot entrypoint + `@EnableConfigurationProperties`.
  - `config/PcWatchProperties.java` — Validated externalized properties (`pcwatch.*`).
  - `config/OpenApiConfig.java` — OpenAPI v1 metadata.
  - `config/ClockConfig.java` — UTC `Clock.systemUTC()` bean.
  - `common/exception/GlobalExceptionHandler.java` — Centralized `@RestControllerAdvice` returning **RFC 9457 `ProblemDetail`** with UTC timestamps.
  - `common/exception/ResourceNotFoundException.java`, `ConflictException.java`.
  - `common/api/SystemStatusController.java` — Minimal operational endpoint `GET /api/v1/system/info` verifying `JdbcTemplate` connectivity and UTC server clock.
- `src/main/resources/`:
  - `application.yml` — Externalized DB, Flyway, Virtual Threads (`true`), `hibernate.ddl-auto=validate`, Actuator `health`/`info`, OpenAPI paths.
  - `application-dev.yml.example` — Safe placeholder template (no real secrets).
  - `logback-spring.xml` — UTC structured console logging.

---

## 4. Database Schema Objects & Flyway Migrations Implemented

- `src/main/resources/db/migration/V1__init_foundation.sql`:
  - Creates `pcwatch_app` role (`NOLOGIN`) idempotently when permitted.
  - Creates `system_config` (`config_key PK`, `config_value`, `description`, `updated_at TIMESTAMPTZ`) and seeds 7 baseline monitoring/retention parameters (`60s` heartbeat, `120s` ping, `1500ms` timeout, `1` retry, `100` max concurrency, `30` UTC days retention, `48h` dedup retention).
  - Creates `audit_chain_head` (`chain_name PK`, `last_seq CHECK >= 0`, `last_hash CHAR(64) CHECK ^[0-9a-f]{64}$`, `updated_at`) and seeds `APP_AUDIT` and `COMMAND_AUDIT` genesis rows (`last_seq = 0`, 64 hex zeros).
  - Later-phase tables (`app_user`, `pc_master`, `pc_agent`, `pc_heartbeat`, `pc_ping_history`, `pc_command_batch`, `pc_command`, `app_audit_log`, etc.) are intentionally deferred to Phases 3, 4, 7, 8, and 12 per the approved roadmap.

---

## 5. Database Roles & Privileges Implemented

In `V1__init_foundation.sql`:
- Migration role (`pcwatch_migrator` / schema owner) owns `system_config` and `audit_chain_head`.
- `pcwatch_app` receives:
  - `GRANT USAGE ON SCHEMA public`
  - `GRANT SELECT ON system_config`
  - `GRANT SELECT ON audit_chain_head`
  - `GRANT UPDATE (last_seq, last_hash, updated_at) ON audit_chain_head` (cannot `UPDATE chain_name`, cannot `INSERT` or `DELETE`).

---

## 6. Tests Executed & Actual Results

1. **Build & Packaging**:
   - `mvn clean test`: **BUILD SUCCESS** (23.976s). Compiled cleanly to Java 21 bytecode.
   - `mvn package -DskipTests`: **BUILD SUCCESS** (packaged `target/pcwatch-backend-0.1.0-SNAPSHOT.jar`).
2. **Unit Tests (`FoundationUnitTest`)**:
   - **2 run, 0 failures, 0 errors, 0 skipped** — verified `PcWatchProperties` defaults and `GlobalExceptionHandler` RFC 9457 `ProblemDetail` responses (`404`, `409`).
3. **PostgreSQL / Flyway Integration Tests (`PostgresFoundationIntegrationTest`)**:
   - **4 tests skipped (`BLOCKED` by environment)**: `Testcontainers` reported `Could not find a valid Docker environment` because Docker is not installed/running on this Windows host.
   - Note: Local service `postgresql-x64-18` is running on the host, but was **not** modified or used without explicit user credentials/approval per Section 8 guardrails.

---

## 7. Deviations, Limitations & Phase 3 Prerequisites

- **Environmental Limitation**: Docker is unavailable in the current shell environment, blocking execution of `PostgresFoundationIntegrationTest` (Flyway migration on clean PostgreSQL, `pcwatch_app` role privilege assertions, `/actuator/health`, and `/api/v1/system/info` live DB checks).
- **Phase 3 Prerequisites**: Before or at the start of Phase 3, either start/install Docker for Testcontainers 2.x **or** provide a dedicated local `pcwatch_dev` PostgreSQL database + `pcwatch_migrator` credentials so `PostgresFoundationIntegrationTest` and live Flyway migrations can execute end-to-end.

---

## 8. Final Phase 2 Disposition

**PASS WITH QUALIFICATIONS**

- **Passed**: Maven build, Java 21 compilation, Spring Boot `4.2.1` GA + `springdoc-openapi` `3.3.0` + `Testcontainers` `2.0.5` dependency resolution, `V1__init_foundation.sql` migration artifact, RFC 9457 exception handling, externalized configuration, and all unit tests (`2/2` passed).
- **Qualification (Blocked Test Execution)**: Live PostgreSQL + Flyway + Testcontainers integration tests (`PostgresFoundationIntegrationTest`, 4 tests) were skipped because no Docker daemon is available on the host.

# 03 — Technology Evaluation

## 1. Purpose

This document evaluates and finalizes the technology stack for PCWatch, establishing version-selection policies and verifying dependency compatibility for **Java 21 LTS + Spring Boot 4.x GA**, **Go**, **React 19 (TypeScript + Vite)**, and **PostgreSQL**.

---

## 2. Backend Stack & Spring Boot 4.x GA Compatibility Verification

PCWatch uses **Java 21 LTS** and targets the **latest stable Spring Boot 4.x GA release** available when Phase 2 begins. Based on the current project review date (December 2026), **Spring Boot 4.2.x GA** (released November 19, 2026, built on **Spring Framework 7.1** and **Jakarta EE 11**) is evaluated as the primary target.

### Version Policy
- **Stable GA Only**: Milestones, release candidates (RC), snapshots, and unsupported dependencies are prohibited.
- **BOM-First Dependency Management**: All Spring, Hibernate, Jackson, Flyway, PostgreSQL JDBC, and Testcontainers versions are managed through `spring-boot-starter-parent` / Spring Boot BOM whenever possible.
- **No Silent Fallback**: Do not fall back to Spring Boot 3.x; any incompatible third-party library must be replaced with a Spring Boot 4.x-compatible GA alternative.

### Verified Compatibility Matrix (Spring Boot 4.2.x GA + Java 21 LTS)

| Component | Target Version / Line | Compatibility Notes |
|---|---|---|
| **Java** | **Java 21 LTS** | Minimum Spring Boot 4.2 baseline is Java 17; Java 21 LTS is fully supported and provides Virtual Threads (`spring.threads.virtual.enabled=true`). |
| **Spring Boot** | **4.2.x GA** (latest stable 4.x GA) | Spring Framework 7.1, Jakarta EE 11, modularized starters. |
| **Spring Security** | **7.1.x** (managed by Boot 4.2 BOM) | Supports Argon2id, JWT resource server, refresh rotation, and TOTP step-up MFA. |
| **Spring Data JPA / JDBC** | **4.x** / Hibernate 7 (managed by BOM) | JPA for domain entities + `JdbcTemplate` batch operations for high-volume heartbeat/ping telemetry. |
| **Jackson** | **Jackson 3.x** (managed by BOM) | Spring Boot 4.x defaults to Jackson 3 (`tools.jackson.*` package updates accounted for in DTOs). |
| **Flyway** | `flyway-core` + `flyway-database-postgresql` (managed by BOM) | Native Spring Boot 4.x auto-configuration for PostgreSQL migrations. |
| **PostgreSQL Driver** | `org.postgresql:postgresql` (managed by BOM) | Full JDBC support for PostgreSQL 16/17/18 (`INET`, `JSONB`, partitioning). |
| **OpenAPI Tooling** | **`springdoc-openapi-starter-webmvc-ui` v3.x** (e.g., `3.2.x` evaluated) | **Compatibility Note**: `springdoc-openapi` 2.x is incompatible with Spring Boot 4.x / Spring Framework 7; **v3.x GA** is required. Verify latest compatible stable GA release at Phase 2 start. |
| **Testing** | **Testcontainers 2.x** (`testcontainers-postgresql`, `testcontainers-junit-jupiter`) | Uses Spring Boot `@ServiceConnection` with Flyway auto-migration. (Testcontainers 2.x updated artifact names from 1.x.) |
| **Excel Import/Export** | **Apache POI (`poi-ooxml` 5.3+ GA)** | Pure Java library; compatible with Java 21 and Spring Boot 4.x. |
| **Maven Plugins** | `spring-boot-maven-plugin` (4.2.x), `maven-compiler-plugin` (`<release>21</release>`), `maven-surefire-plugin` / `failsafe` (3.5+) | All GA and Java 21 compatible. |

---

## 3. Endpoint Agent Technology Evaluation (Go vs. Java 21)

| Criterion | Go (Latest Stable Supported GA) | Java 21 (Standard JVM) | Java 21 (GraalVM Native Image) |
|---|---|---|---|
| **Memory Footprint (RSS)** | **15 – 25 MB** | 120 – 250 MB | 30 – 55 MB |
| **CPU Usage (Idle / Heartbeat)** | **< 0.5% idle, < 1% burst** | 1–2% idle (GC/JIT) | < 1% |
| **Startup Time** | **< 100 ms** | 1.5 – 4.0 seconds | < 150 ms |
| **Artifact / Installer Size** | **~12 – 18 MB** single static binary | 45+ MB (bundled JRE) | ~35 – 50 MB |
| **Windows Service Support** | **Native** (`golang.org/x/sys/windows/svc`) | Requires wrapper (WinSW) | Requires wrapper (WinSW) |
| **Linux systemd Support** | **Native** single binary + unit file | Requires JRE | Native binary + unit file |
| **Cross-Compilation** | **First-class** (`GOOS=windows`/`linux`, `GOARCH=amd64`/`arm64`) | Platform-independent JAR | Must build on target OS |
| **Dependency Management** | `go.mod` + `go.sum` cryptographic checksums | Maven `pom.xml` | Maven + GraalVM metadata |
| **Binary Signing & Reproducibility** | `-trimpath -ldflags="-s -w"`, Authenticode (Win) & Ed25519 manifest (Linux) | JAR signing | Authenticode / GPG |

### Go Version-Selection & Maintenance Policy
- **Decision**: **Go** for both Windows and Linux agents.
- **Version Policy**: Select the **latest stable supported Go GA release** available when Phase 5/6 agent development begins (as of December 2026, **Go 1.27.x**). Do not hardcode outdated toolchains (such as Go 1.23) or patch numbers.
- **Compatibility & Security Policy**: Verify `golang.org/x/sys` compatibility with Windows 10/11 and target Linux kernels, pin dependencies in `go.mod`/`go.sum`, and track Go's active 2-release security maintenance window for timely patch rebuilds.

---

## 4. Command Delivery Mechanism Evaluation (HTTPS Polling vs. WebSockets)

| Criterion | HTTPS Polling (Piggybacked on Heartbeat + Fast Poll) | WebSockets (Persistent Bidirectional) |
|---|---|---|
| **Connection State at 2,000 Agents** | **Stateless** (short-lived HTTPS requests) | 2,000 persistent open TCP/TLS connections |
| **Nginx & Proxy Compatibility** | **Universal** | Requires `Upgrade` headers & timeout tuning |
| **Reconnect / Network Drop Handling** | **Trivial** (exponential backoff + jitter) | Reconnect storms, half-open socket detection |
| **Command Delivery Latency** | <= 60s (heartbeat) or 10–15s (configurable fast-poll) | < 1 second |
| **Idempotency & Reliability** | **High** (pull-based + fresh pre-exec auth for scheduled cmds) | Still requires DB queue + ACK |

### Decision: **HTTPS Polling (Piggybacked on 60s Heartbeat + Configurable Fast-Poll)**
- **Throughput**: 2,000 target endpoints per 120s ping cycle with a **maximum of 100 simultaneous probes** and ~33.3 heartbeats/s average.

---

## 5. Frontend & Reverse Proxy Stack

- **Frontend**: **React 19 (TypeScript + Vite)** + **Tailwind CSS / shadcn/ui** + **Apache ECharts (`echarts-for-react`)**.
- **Reverse Proxy**: **Nginx** for TLS 1.2/1.3 termination, static React production bundle serving, rate limiting, and security headers.

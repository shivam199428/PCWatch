# Phase 11 — Uptime & After-Hours Analytics Implementation Report

## 1. Implementation Summary
Phase 11 (**Uptime & After-Hours Analytics**) has been implemented across the PostgreSQL schema (`V7__uptime_after_hours_analytics.sql`), Spring Boot backend (`com.pcwatch.backend.analytics`), and React 19 + Apache ECharts frontend (`AnalyticsPage`, `AfterHoursPage`, `SchedulesPage`), and verified via unit tests, PostgreSQL 18.4 integration tests, Vitest, production build, and live Chrome DevTools inspection.

---

## 2. Existing Telemetry Data Sources
Daily UTC aggregation reconstructs historical intervals strictly from persisted telemetry:
- `pc_heartbeat` (`received_at`) — establishes `ONLINE` evidence for `[receivedAt, receivedAt + 150s)`.
- `pc_session_history` (`started_at`, `ended_at`, `last_observed_at`) — establishes `ONLINE` and `observed_session_seconds`.
- `pc_power_events` (`event_type`, `occurred_at`) — establishes `OFFLINE` (confirmed `SHUTDOWN` / `POWER_OFF`), `SLEEPING` (`SLEEP` / `SUSPEND`, capped at `72h`), and `HIBERNATING` (`HIBERNATE`, capped at `72h`).
- `pc_ping_history` (`probed_at`, `network_status`, `rtt_ms`) — aggregated independently into `pc_ping_daily_agg`.

---

## 3. Analytics Data Model
- `pc_office_schedule`: IANA timezone, working days (`SMALLINT[]`), `start_time`, `end_time`, `break_minutes`, `effective_from`, `effective_to`, `department_id`, `location_id`.
- `pc_holiday`: Holiday calendar (`holiday_date`, `department_id`, `location_id`, `is_enabled`).
- `pc_uptime_daily_agg`: Precomputed daily UTC aggregates per `(pc_id, aggregation_date)`.
- `pc_ping_daily_agg`: Precomputed daily UTC ICMP probe aggregates per `(pc_id, aggregation_date)`.
- `pc_aggregation_job_log`: Tracks `(job_type, target_date)` execution status (`RUNNING`, `COMPLETED`, `FAILED`, `SKIPPED`).

---

## 4. Daily Aggregation Design
- `DailyUptimeCalculator` divides each UTC day (`[00:00:00Z, +24h)`) into `1,440` 1-minute buckets (`86,400` seconds total), guaranteeing:
  - `online_seconds + offline_seconds + sleeping_seconds + hibernating_seconds + unknown_seconds == 86,400` (zero double-counting).
  - Idempotent `ON CONFLICT (pc_id, aggregation_date) DO UPDATE` recalculation for late-arriving observations.
  - Bounded `200`-PC batches in `DailyAggregationService` with bulk per-batch telemetry loading (zero N+1 queries) and per-PC failure isolation.
  - Scheduled at `00:15 UTC` daily (`UPTIME_DAILY` + `PING_DAILY`), with verified partition retention cleanup at `01:00 UTC`.

---

## 5. Availability Formula
- **Per-PC & Duration-Weighted Fleet Availability**:
  $$\text{Availability (\%)} = \frac{\sum \text{online\_seconds}}{\sum \text{online\_seconds} + \sum \text{offline\_seconds}} \times 100$$
  (Returns `NULL` / `N/A` when `online_seconds + offline_seconds == 0`.)
- **Data Coverage**:
  $$\text{Data Coverage (\%)} = \frac{86400 - \text{unknown\_seconds}}{86400} \times 100$$

---

## 6. Unknown-Duration Handling
- Missing heartbeats, failed ICMP probes, missing sessions, and expired sleeping states remain `UNKNOWN`.
- `unknown_seconds` is tracked explicitly, excluded from `online_seconds`, `offline_seconds`, and `after_hours_online_seconds`, and surfaced via `data_coverage_percentage` so missing telemetry never produces `100%` availability.

---

## 7. Working Schedule Model
- Precedence hierarchy in `WorkingScheduleResolver`:
  1. `Department + Location`
  2. `Department only`
  3. `Location only`
  4. `Global default` (`Standard Organization Hours`, `Asia/Kolkata`, Mon–Fri `09:00`–`18:00`, `effective_from = 2020-01-01`)
- Within the same tier, the most recent `effective_from` applicable to `aggregation_date` wins.

---

## 8. Time-Zone and Daylight-Saving Handling
- Storage remains UTC (`DATE` + `TIMESTAMPTZ`).
- Each 1-minute UTC bucket is converted to `ZoneId.of(schedule.timezone())` (`ZonedDateTime`), handling IANA offsets, DST transitions, and midnight-crossing shifts (`end_time < start_time`) accurately.

---

## 9. Holiday Management
- `pc_holiday` supports global, department-scoped, or location-scoped holidays evaluated in the schedule's local `LocalDate` without external API dependencies.

---

## 10. After-Hours Classification
- Only `ONLINE` minutes falling outside working hours, on weekends, or on holidays are counted toward `after_hours_online_seconds` (`weekend_online_seconds` / `holiday_online_seconds` tracked separately).
- `observed_session_seconds` distinguishes user-session presence from endpoint power-on state without employee-surveillance framing.

---

## 11. API Contracts
Implemented in [AnalyticsController.java](file:///d:/StatusMonitor/backend/src/main/java/com/pcwatch/backend/analytics/AnalyticsController.java):
- Schedules & Holidays: `GET/POST /api/v1/admin/schedules`, `DELETE /api/v1/admin/schedules/{id}`, `GET/POST /api/v1/admin/holidays`, `DELETE /api/v1/admin/holidays/{id}` (`PERM_VIEW_REPORTS` read / `PERM_MANAGE_SCHEDULES` write).
- Analytics (`PERM_VIEW_REPORTS`, department-scoped for `DEPARTMENT_ADMIN`, max 366-day range):
  - `GET /api/v1/admin/analytics/availability`
  - `GET /api/v1/admin/analytics/trends`
  - `GET /api/v1/admin/analytics/departments`
  - `GET /api/v1/admin/analytics/locations`
  - `GET /api/v1/admin/analytics/after-hours`
  - `GET /api/v1/admin/analytics/pcs/{pcId}/uptime`
  - `GET /api/v1/admin/analytics/jobs`
  - `POST /api/v1/admin/analytics/aggregate` (`PERM_MANAGE_SCHEDULES`)

---

## 12. Frontend Analytics Implementation
- [AnalyticsPage.tsx](file:///d:/StatusMonitor/frontend/src/pages/AnalyticsPage.tsx): 6 KPIs, Availability & Coverage ECharts line chart, Daily Duration Breakdown stacked bar chart (showing `Unknown`), interactive Daily Availability Heatmap, and Department Comparison table.
- [AfterHoursPage.tsx](file:///d:/StatusMonitor/frontend/src/pages/AfterHoursPage.tsx): After-hours KPIs, daily trend bar chart, and top after-hours endpoints table.
- [SchedulesPage.tsx](file:///d:/StatusMonitor/frontend/src/pages/SchedulesPage.tsx): Working schedules CRUD, holiday CRUD, and daily aggregation job log + manual trigger.
- Fixed `hasPermission` in [auth.tsx](file:///d:/StatusMonitor/frontend/src/lib/auth.tsx) to normalize `PERM_` prefix vs backend permission names (`VIEW_REPORTS`, `MANAGE_AGENTS`, `MANAGE_SCHEDULES`), plus responsive KPI grid & ECharts label spacing fixes verified in Chrome.

---

## 13. Database Migration Details
- Added [V7__uptime_after_hours_analytics.sql](file:///d:/StatusMonitor/backend/src/main/resources/db/migration/V7__uptime_after_hours_analytics.sql) with `pc_office_schedule`, `pc_holiday`, `pc_uptime_daily_agg`, `pc_ping_daily_agg`, `pc_aggregation_job_log`, `drop_expired_telemetry_partitions(INT)` (`SECURITY DEFINER`), and `pcwatch_app` least-privilege grants.

---

## 14. Aggregation Performance
- Uses `200`-PC bounded batches with array-based bulk telemetry loading (`pc_id = ANY(?)`) and `batchUpdate` upserts (`42 ms` measured for 4 PCs / 120 records in live demo; `set-based` `aggregatePingDailySql` runs in a single PostgreSQL `INSERT ... SELECT ... GROUP BY`).

---

## 15. Security and Department-Isolation Evidence
- `ExternalPostgresPhase11VerificationTest` verified `ENG11` `DEPARTMENT_ADMIN` receives `403 Forbidden` on `GET /api/v1/admin/analytics/pcs/{finPcId}/uptime`.
- Verified `drop_expired_telemetry_partitions(30)` refuses to drop partitions older than 30 days until **both** `UPTIME_DAILY` and `PING_DAILY` are `COMPLETED` in `pc_aggregation_job_log`.

---

## 16. Unit-Test Results
- `AnalyticsAndScheduleUnitTest`: **3/3 PASS** (schedule scope precedence + historical effective date, timezone/DST/midnight-crossing/holiday classification, and 86,400s bucket sum + unknown exclusion).

---

## 17. PostgreSQL Integration-Test Results
- `ExternalPostgresPhase11VerificationTest` against **PostgreSQL 18.4** (`127.0.0.1:5433/pcwatch_test`): **2/2 PASS** (`flywayV7AndDefaultScheduleExist`, `dailyAggregationIdempotencyRetentionGateAndDepartmentIsolationWorkOnPostgres`).

---

## 18. Frontend Test Results
- `npx vitest run`: **6/6 PASS** (`src/test/pcwatch.test.tsx`).
- `npx tsc -b`: **PASS** (0 errors).
- `npm run build`: **PASS** (`3,300` modules, `462 ms`).
- **Live Chrome Verification (`127.0.0.1:9222`, `1440×900`)**: Verified Command Overview (4×2 KPI grid + ECharts), Endpoints + PC Details Drawer (`UptimeTimeline`), Uptime Analytics (KPIs, ECharts, Heatmap, Department table), After-Hours Activity, and Schedules & Holidays. All temporary demo servers stopped cleanly afterward.

---

## 19. Regression-Test Results
- Full `mvn clean test` against **PostgreSQL 18.4** (`23.007 s`, **BUILD SUCCESS**):
  - **Total**: 51 | **Passed**: **44** | **Failures/Errors**: **0** | **Skipped**: **7** (Docker-only Testcontainers wrappers).

---

## 20. Known Limitations
- Docker Desktop daemon was not running on the host, so the 7 Testcontainers wrapper classes remain skipped.

---

## 21. Deferred Features
- Phase 12: Remote shutdown/restart & Ed25519 command execution.
- Phase 13: CSV/XLSX report exports & audit log viewer UI.

---

## 22. Final Disposition
**PASS WITH QUALIFICATIONS** (all Phase 11 backend, PostgreSQL 18.4 integration, retention-gate, frontend Vitest, TypeScript, production build, and live Chrome visual checks passed; qualified solely by the 7 skipped Docker-only Testcontainers wrappers).

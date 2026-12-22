export type OverallStatus =
  | 'ONLINE'
  | 'OFFLINE'
  | 'UNREACHABLE'
  | 'STALE'
  | 'AGENT_ERROR'
  | 'SLEEPING'
  | 'UNKNOWN'

export type AgentStatus = 'HEALTHY' | 'STALE' | 'ERROR' | 'NOT_ENROLLED' | 'REVOKED'

export type NetworkStatus =
  | 'REACHABLE'
  | 'NO_REPLY'
  | 'TIMEOUT'
  | 'HOST_UNREACHABLE'
  | 'PROBE_ERROR'
  | 'ICMP_BLOCKED'
  | 'UNKNOWN'

export type PowerState = 'ACTIVE' | 'SLEEPING' | 'HIBERNATING' | 'SHUTDOWN_CONFIRMED' | 'UNKNOWN'

export type OsFamily = 'WINDOWS' | 'LINUX' | 'UNKNOWN'

export interface UserProfile {
  userId: string
  username: string
  departmentId: string | null
  roles: string[]
  permissions: string[]
  mustChangePassword: boolean
}

export interface AuthTokenResponse {
  accessToken: string
  expiresInSeconds: number
  user: UserProfile
}

export interface DepartmentDto {
  departmentId: string
  code: string
  name: string
}

export interface LocationDto {
  locationId: string
  code: string
  name: string
  timezone: string
}

export interface PcSummaryDto {
  pcId: string
  hostname: string | null
  ipAddress: string | null
  macAddress: string | null
  assetNumber: string | null
  serialNumber: string | null
  osFamily: OsFamily
  osName: string | null
  departmentId: string | null
  departmentCode: string | null
  locationId: string | null
  locationCode: string | null
  assignedUser: string | null
  registrationSource: string
  ipConflict: boolean
  active: boolean
  updatedAt: string
}

export interface PcDetailDto extends PcSummaryDto {
  manufacturer: string | null
  model: string | null
  osVersion: string | null
  excludedFromPowerMgmt: boolean
  exclusionReason: string | null
  remarks: string | null
  createdBy: string | null
  updatedBy: string | null
  createdAt: string
}

export interface PagedResponse<T> {
  content: T[]
  page: number
  size: number
  totalElements: number
  totalPages: number
}

export interface PcStatusRow {
  pcId: string
  departmentId: string | null
  overallStatus: OverallStatus
  agentStatus: AgentStatus
  networkStatus: NetworkStatus
  powerState: PowerState
  lastHeartbeatAt: string | null
  lastPingAttemptAt: string | null
  lastPingSuccessAt: string | null
  lastPingRttMs: number | null
  lastBootTime: string | null
  lastUptimeSec: number | null
  cpuPercent: number | null
  ramPercent: number | null
  diskPercent: number | null
  sleepStartedAt: string | null
  sleepExpiredAt: string | null
  lastPowerEventAt: string | null
  statusCalculatedAt: string | null
  updatedAt: string
  enrollmentStatus: string | null
  heartbeatIntervalSec: number | null
  enrolledAt: string | null
}

export interface FleetStatusSummary {
  totalPcs: number
  overallCounts: Record<string, number>
  agentCounts: Record<string, number>
  networkCounts: Record<string, number>
  powerCounts: Record<string, number>
  latestHeartbeatAt: string | null
  latestPingAttemptAt: string | null
  latestStatusCalculatedAt: string | null
}

export interface SessionHistoryRow {
  sessionId: string
  pcId: string
  agentId: string | null
  bootTime: string | null
  sessionState: string
  activeSessionsCount: number
  startedAt: string
  lastObservedAt: string
  endedAt: string | null
  endReason: string | null
  source: string
}

export interface PingHistoryEntry {
  pingId: number
  pcId: string
  probedAt: string
  targetIp: string
  networkStatus: NetworkStatus
  rttMs: number | null
  attemptsMade: number
  diagnosticError: string | null
}

export interface AgentSummaryDto {
  agentId: string
  pcId: string | null
  departmentId: string | null
  installationId: string
  osFamily: OsFamily
  hostname: string | null
  ipAddress: string | null
  macAddress: string | null
  serialNumber: string | null
  agentVersion: string
  serviceAccount: string | null
  enrollmentStatus: string
  agentHealthStatus: string
  lastHeartbeatAt: string | null
  lastAgentTimestamp: string | null
  clockSkewSec: number | null
  consecutiveErrors: number
  lastError: string | null
  enrolledAt: string
  revokedAt: string | null
  tokenExpiresAt: string | null
}

export interface HeartbeatHistoryDto {
  heartbeatId: number
  pcId: string | null
  agentId: string
  heartbeatIdempotencyKey: string
  receivedAt: string
  agentTimestamp: string
  bootTime: string | null
  uptimeSec: number
  cpuPercent: number | null
  ramPercent: number | null
  diskPercent: number | null
  ipAddress: string | null
  activeSessionsCount: number
  agentVersion: string
}

export interface SystemInfoDto {
  serverTimeUtc: string
  environment: string
  configEntriesCount: number
  application: string
}

export interface OfficeScheduleDto {
  scheduleId: string
  name: string
  departmentId: string | null
  departmentCode: string | null
  locationId: string | null
  locationCode: string | null
  timezone: string
  workingDays: number[]
  startTime: string
  endTime: string
  breakMinutes: number
  effectiveFrom: string
  effectiveTo: string | null
  enabled: boolean
}

export interface HolidayDto {
  holidayId: string
  name: string
  holidayDate: string
  departmentId: string | null
  departmentCode: string | null
  locationId: string | null
  locationCode: string | null
  description: string | null
  enabled: boolean
}

export interface AvailabilitySummaryDto {
  fromDate: string
  toDate: string
  totalPcs: number
  onlineSeconds: number
  offlineSeconds: number
  sleepingSeconds: number
  hibernatingSeconds: number
  unknownSeconds: number
  afterHoursOnlineSeconds: number
  weekendOnlineSeconds: number
  holidayOnlineSeconds: number
  observedSessionSeconds: number
  availabilityPercentage: number | null
  dataCoveragePercentage: number
}

export interface DailyTrendPoint {
  date: string
  onlineSeconds: number
  offlineSeconds: number
  sleepingSeconds: number
  hibernatingSeconds: number
  unknownSeconds: number
  afterHoursOnlineSeconds: number
  availabilityPercentage: number | null
  dataCoveragePercentage: number
}

export interface GroupAvailabilityDto {
  groupId: string
  groupCode: string
  groupName: string
  pcCount: number
  onlineSeconds: number
  offlineSeconds: number
  sleepingSeconds: number
  unknownSeconds: number
  afterHoursOnlineSeconds: number
  availabilityPercentage: number | null
  dataCoveragePercentage: number
}

export interface AfterHoursPcRankDto {
  pcId: string
  hostname: string | null
  assetNumber: string | null
  departmentCode: string | null
  locationCode: string | null
  afterHoursOnlineSeconds: number
  weekendOnlineSeconds: number
  holidayOnlineSeconds: number
  observedSessionSeconds: number
}

export interface AfterHoursSummaryDto {
  fromDate: string
  toDate: string
  pcsObservedAfterHours: number
  totalAfterHoursOnlineSeconds: number
  weekendOnlineSeconds: number
  holidayOnlineSeconds: number
  observedSessionSeconds: number
  dailyTrends: DailyTrendPoint[]
  topPcs: AfterHoursPcRankDto[]
}

export interface AggregationJobLogDto {
  jobLogId: string
  jobType: string
  targetDate: string
  status: string
  pcsProcessed: number
  recordsProcessed: number
  failuresCount: number
  durationMs: number
  message: string | null
  startedAt: string
  completedAt: string | null
}

export type PowerOperation = 'SHUTDOWN' | 'RESTART'

export type CommandStatus =
  | 'CREATED'
  | 'PENDING'
  | 'DELIVERED'
  | 'ACKNOWLEDGED'
  | 'AUTHORIZED'
  | 'EXECUTING'
  | 'SUCCESS'
  | 'FAILED'
  | 'EXPIRED'
  | 'CANCELLED'
  | 'OUTCOME_UNKNOWN'

export interface PowerCommandRequest {
  pcIds: string[]
  operation: PowerOperation
  gracePeriodSec: number
  scheduledFor?: string | null
  reason?: string
  idempotencyKey: string
}

export interface ExcludedTargetDto {
  pcId: string
  hostname: string | null
  reason: string
}

export interface BatchCommandItemDto {
  pcId: string
  hostname: string | null
  commandId: string
  status: CommandStatus
}

export interface PowerCommandBatchResponse {
  batchId: string
  operation: PowerOperation
  totalRequested: number
  acceptedCount: number
  excludedTargets: ExcludedTargetDto[]
  commands: BatchCommandItemDto[]
}

export interface CommandSummaryDto {
  commandId: string
  batchId: string
  pcId: string
  hostname: string | null
  departmentId: string | null
  agentId: string
  operation: PowerOperation
  status: CommandStatus
  gracePeriodSec: number
  scheduledFor: string | null
  issuedAt: string
  expiresAt: string
  keyId: string
  resultMessage: string | null
  createdAt: string
  updatedAt: string
}

export interface CommandBatchSummaryDto {
  batchId: string
  requestedBy: string
  requestedByUsername: string
  operation: PowerOperation
  totalTargets: number
  excludedTargets: ExcludedTargetDto[]
  reason: string | null
  createdAt: string
  totalCommands: number
  pendingCount: number
  executingCount: number
  successCount: number
  failedCount: number
  cancelledCount: number
  expiredCount: number
  outcomeUnknownCount: number
}

export interface CommandAuditEntry {
  auditId: number
  chainSeq: number
  commandId: string
  fromStatus: string | null
  toStatus: string
  actorType: string
  actorId: string
  message: string | null
  prevHash: string
  recordHash: string
  occurredAt: string
}

export interface SigningKeyDto {
  keyId: string
  keyPurpose: string
  publicKeyEd25519: string
  status: 'ACTIVE' | 'VERIFY_ONLY' | 'REVOKED'
  createdAt: string
  rotatedAt: string | null
}

export interface MaintenanceWindowDto {
  windowId: string
  name: string
  departmentId: string | null
  locationId: string | null
  timezone: string
  allowedDays: number[]
  startTime: string
  endTime: string
  isEnabled: boolean
  createdAt: string
  updatedAt: string
}

export type ReportCategory =
  | 'INVENTORY'
  | 'AVAILABILITY'
  | 'AFTER_HOURS'
  | 'NETWORK'
  | 'AGENT_HEALTH'
  | 'REMOTE_POWER'
  | 'IMPORT_HISTORY'

export type ExportFormat = 'CSV' | 'XLSX'

export interface ReportCategoryMeta {
  id: ReportCategory
  name: string
  supportsDateRange: boolean
  maxExportRows: number
  maxRangeDays: number
}

export interface ReportPreviewResponse {
  category: ReportCategory
  categoryName: string
  timezone: string
  totalRows: number
  previewLimit: number
  truncatedForPreview: boolean
  columns: string[]
  rows: string[][]
}

export type AuditStream = 'APP_AUDIT' | 'COMMAND_AUDIT'

export interface AuditEventDto {
  auditId: number
  chainSeq: number
  stream: AuditStream
  occurredAt: string
  actorType: string
  actorId: string
  actorName: string | null
  action: string
  resourceType: string | null
  resourceId: string | null
  departmentId: string | null
  outcome: string
  sourceIp: string | null
  description: string
  detailsJson: string | null
  prevHash: string
  recordHash: string
}

export interface AuditPageResponse {
  stream: AuditStream
  items: AuditEventDto[]
  page: number
  size: number
  totalElements: number
  totalPages: number
}

export type IntegrityState = 'VALID' | 'INVALID' | 'INCOMPLETE' | 'VERIFICATION_ERROR'

export interface StreamIntegrityReport {
  stream: string
  state: IntegrityState
  verifiedAt: string
  recordsVerified: number
  expectedHeadSeq: number
  failedAtSeq: number | null
  expectedHash: string | null
  observedHash: string | null
  message: string
}


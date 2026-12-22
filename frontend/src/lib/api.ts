import type {
  AfterHoursSummaryDto,
  AgentSummaryDto,
  AggregationJobLogDto,
  AuditEventDto,
  AuditPageResponse,
  AuditStream,
  AuthTokenResponse,
  AvailabilitySummaryDto,
  CommandAuditEntry,
  CommandBatchSummaryDto,
  CommandSummaryDto,
  DailyTrendPoint,
  DepartmentDto,
  ExportFormat,
  FleetStatusSummary,
  GroupAvailabilityDto,
  HeartbeatHistoryDto,
  HolidayDto,
  LocationDto,
  MaintenanceWindowDto,
  OfficeScheduleDto,
  OverallStatus,
  PagedResponse,
  PcDetailDto,
  PcStatusRow,
  PcSummaryDto,
  PingHistoryEntry,
  PowerCommandBatchResponse,
  PowerCommandRequest,
  ReportCategory,
  ReportCategoryMeta,
  ReportPreviewResponse,
  SessionHistoryRow,
  SigningKeyDto,
  StreamIntegrityReport,
  SystemInfoDto,
  UserProfile,
} from '@/types/pcwatch'

export class ApiError extends Error {
  status: number
  title: string
  detail: string

  constructor(status: number, title: string, detail: string) {
    super(detail || title)
    this.status = status
    this.title = title
    this.detail = detail
  }
}

let inMemoryAccessToken: string | null = null
let refreshInFlight: Promise<string | null> | null = null
let onAuthExpiredCallback: (() => void) | null = null

export function setAccessToken(token: string | null) {
  inMemoryAccessToken = token
}

export function getAccessToken(): string | null {
  return inMemoryAccessToken
}

export function setOnAuthExpired(cb: (() => void) | null) {
  onAuthExpiredCallback = cb
}

async function parseErrorResponse(res: Response): Promise<ApiError> {
  try {
    const body = await res.json()
    return new ApiError(
      res.status,
      body.title || res.statusText || 'Request Failed',
      body.detail || body.message || `HTTP ${res.status}`,
    )
  } catch {
    return new ApiError(res.status, res.statusText || 'Request Failed', `HTTP ${res.status}`)
  }
}

async function refreshAccessToken(): Promise<string | null> {
  if (refreshInFlight) return refreshInFlight
  refreshInFlight = (async () => {
    try {
      const res = await fetch('/api/v1/auth/refresh', {
        method: 'POST',
        credentials: 'include',
        headers: {
          'X-Requested-With': 'XMLHttpRequest',
        },
      })
      if (!res.ok) {
        inMemoryAccessToken = null
        return null
      }
      const data = (await res.json()) as AuthTokenResponse
      inMemoryAccessToken = data.accessToken
      return data.accessToken
    } catch {
      inMemoryAccessToken = null
      return null
    } finally {
      refreshInFlight = null
    }
  })()
  return refreshInFlight
}

async function request<T>(path: string, init: RequestInit = {}, retryOn401 = true): Promise<T> {
  const headers = new Headers(init.headers)
  if (!headers.has('Accept')) headers.set('Accept', 'application/json')
  if (init.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json')
  }
  if (inMemoryAccessToken) {
    headers.set('Authorization', `Bearer ${inMemoryAccessToken}`)
  }

  const res = await fetch(path, {
    ...init,
    headers,
    credentials: 'include',
  })

  if (res.status === 401 && retryOn401 && !path.startsWith('/api/v1/auth/login')) {
    const nextToken = await refreshAccessToken()
    if (nextToken) {
      return request<T>(path, init, false)
    }
    if (onAuthExpiredCallback) {
      onAuthExpiredCallback()
    }
  }

  if (!res.ok) {
    throw await parseErrorResponse(res)
  }
  if (res.status === 204) {
    return undefined as T
  }
  return (await res.json()) as T
}

export const api = {
  login(username: string, password: string, totpCode?: string): Promise<AuthTokenResponse> {
    return request<AuthTokenResponse>(
      '/api/v1/auth/login',
      {
        method: 'POST',
        body: JSON.stringify({ username, password, totpCode: totpCode || undefined }),
      },
      false,
    )
  },

  refresh(): Promise<string | null> {
    return refreshAccessToken()
  },

  logout(): Promise<void> {
    return request<void>(
      '/api/v1/auth/logout',
      {
        method: 'POST',
        headers: { 'X-Requested-With': 'XMLHttpRequest' },
      },
      false,
    )
  },

  me(signal?: AbortSignal): Promise<UserProfile> {
    return request<UserProfile>('/api/v1/auth/me', { signal })
  },

  systemInfo(signal?: AbortSignal): Promise<SystemInfoDto> {
    return request<SystemInfoDto>('/api/v1/system/info', { signal })
  },

  getFleetStatusSummary(departmentId?: string, signal?: AbortSignal): Promise<FleetStatusSummary> {
    const qs = departmentId ? `?departmentId=${encodeURIComponent(departmentId)}` : ''
    return request<FleetStatusSummary>(`/api/v1/admin/pcs/statuses/summary${qs}`, { signal })
  },

  listStatuses(
    params: { departmentId?: string; overallStatus?: OverallStatus; limit?: number; offset?: number },
    signal?: AbortSignal,
  ): Promise<PcStatusRow[]> {
    const q = new URLSearchParams()
    if (params.departmentId) q.set('departmentId', params.departmentId)
    if (params.overallStatus) q.set('overallStatus', params.overallStatus)
    if (params.limit !== undefined) q.set('limit', String(params.limit))
    if (params.offset !== undefined) q.set('offset', String(params.offset))
    const qs = q.toString()
    return request<PcStatusRow[]>(`/api/v1/admin/pcs/statuses${qs ? `?${qs}` : ''}`, { signal })
  },

  listPcs(
    params: {
      search?: string
      departmentId?: string
      locationId?: string
      osFamily?: string
      active?: boolean
      page?: number
      size?: number
      sortField?: string
      sortDir?: 'asc' | 'desc'
    },
    signal?: AbortSignal,
  ): Promise<PagedResponse<PcSummaryDto>> {
    const q = new URLSearchParams()
    if (params.search) q.set('search', params.search)
    if (params.departmentId) q.set('departmentId', params.departmentId)
    if (params.locationId) q.set('locationId', params.locationId)
    if (params.osFamily) q.set('osFamily', params.osFamily)
    if (params.active !== undefined) q.set('active', String(params.active))
    q.set('page', String(params.page ?? 0))
    q.set('size', String(params.size ?? 25))
    q.set('sortField', params.sortField ?? 'updatedAt')
    q.set('sortDir', params.sortDir ?? 'desc')
    return request<PagedResponse<PcSummaryDto>>(`/api/v1/admin/pcs?${q.toString()}`, { signal })
  },

  getPc(pcId: string, signal?: AbortSignal): Promise<PcDetailDto> {
    return request<PcDetailDto>(`/api/v1/admin/pcs/${encodeURIComponent(pcId)}`, { signal })
  },

  getPcStatus(pcId: string, signal?: AbortSignal): Promise<PcStatusRow> {
    return request<PcStatusRow>(`/api/v1/admin/pcs/${encodeURIComponent(pcId)}/status`, { signal })
  },

  getPcSessions(pcId: string, limit = 100, signal?: AbortSignal): Promise<SessionHistoryRow[]> {
    return request<SessionHistoryRow[]>(
      `/api/v1/admin/pcs/${encodeURIComponent(pcId)}/sessions?limit=${limit}`,
      { signal },
    )
  },

  getPcPingHistory(pcId: string, limit = 100, signal?: AbortSignal): Promise<PingHistoryEntry[]> {
    return request<PingHistoryEntry[]>(
      `/api/v1/admin/pcs/${encodeURIComponent(pcId)}/ping-history?limit=${limit}`,
      { signal },
    )
  },

  pingNow(pcId: string): Promise<PingHistoryEntry> {
    return request<PingHistoryEntry>(`/api/v1/admin/pcs/${encodeURIComponent(pcId)}/ping-now`, {
      method: 'POST',
    })
  },

  listDepartments(signal?: AbortSignal): Promise<DepartmentDto[]> {
    return request<DepartmentDto[]>('/api/v1/admin/departments', { signal })
  },

  listLocations(signal?: AbortSignal): Promise<LocationDto[]> {
    return request<LocationDto[]>('/api/v1/admin/locations', { signal })
  },

  listAgents(
    params: { status?: string; osFamily?: string; departmentId?: string; limit?: number } = {},
    signal?: AbortSignal,
  ): Promise<AgentSummaryDto[]> {
    const q = new URLSearchParams()
    if (params.status) q.set('status', params.status)
    if (params.osFamily) q.set('osFamily', params.osFamily)
    if (params.departmentId) q.set('departmentId', params.departmentId)
    if (params.limit !== undefined) q.set('limit', String(params.limit))
    const qs = q.toString()
    return request<AgentSummaryDto[]>(`/api/v1/admin/agents${qs ? `?${qs}` : ''}`, { signal })
  },

  listPendingLinks(signal?: AbortSignal): Promise<AgentSummaryDto[]> {
    return request<AgentSummaryDto[]>('/api/v1/admin/agents/pending-links', { signal })
  },

  getAgentHeartbeats(agentId: string, limit = 100, signal?: AbortSignal): Promise<HeartbeatHistoryDto[]> {
    return request<HeartbeatHistoryDto[]>(
      `/api/v1/admin/agents/${encodeURIComponent(agentId)}/heartbeats?limit=${limit}`,
      { signal },
    )
  },

  linkAgent(agentId: string, payload: { pcId?: string; createNewPc?: boolean; departmentId?: string }) {
    return request<AgentSummaryDto>(`/api/v1/admin/agents/${encodeURIComponent(agentId)}/link`, {
      method: 'POST',
      body: JSON.stringify(payload),
    })
  },

  getAvailabilitySummary(
    params: { from?: string; to?: string; departmentId?: string; locationId?: string },
    signal?: AbortSignal,
  ): Promise<AvailabilitySummaryDto> {
    const q = new URLSearchParams()
    if (params.from) q.set('from', params.from)
    if (params.to) q.set('to', params.to)
    if (params.departmentId) q.set('departmentId', params.departmentId)
    if (params.locationId) q.set('locationId', params.locationId)
    return request<AvailabilitySummaryDto>(`/api/v1/admin/analytics/availability?${q.toString()}`, { signal })
  },

  getDailyTrends(
    params: { from?: string; to?: string; departmentId?: string; locationId?: string },
    signal?: AbortSignal,
  ): Promise<DailyTrendPoint[]> {
    const q = new URLSearchParams()
    if (params.from) q.set('from', params.from)
    if (params.to) q.set('to', params.to)
    if (params.departmentId) q.set('departmentId', params.departmentId)
    if (params.locationId) q.set('locationId', params.locationId)
    return request<DailyTrendPoint[]>(`/api/v1/admin/analytics/trends?${q.toString()}`, { signal })
  },

  getDepartmentAnalytics(params: { from?: string; to?: string }, signal?: AbortSignal): Promise<GroupAvailabilityDto[]> {
    const q = new URLSearchParams()
    if (params.from) q.set('from', params.from)
    if (params.to) q.set('to', params.to)
    return request<GroupAvailabilityDto[]>(`/api/v1/admin/analytics/departments?${q.toString()}`, { signal })
  },

  getAfterHoursSummary(
    params: { from?: string; to?: string; departmentId?: string; locationId?: string; limit?: number },
    signal?: AbortSignal,
  ): Promise<AfterHoursSummaryDto> {
    const q = new URLSearchParams()
    if (params.from) q.set('from', params.from)
    if (params.to) q.set('to', params.to)
    if (params.departmentId) q.set('departmentId', params.departmentId)
    if (params.locationId) q.set('locationId', params.locationId)
    if (params.limit) q.set('limit', String(params.limit))
    return request<AfterHoursSummaryDto>(`/api/v1/admin/analytics/after-hours?${q.toString()}`, { signal })
  },

  listSchedules(signal?: AbortSignal): Promise<OfficeScheduleDto[]> {
    return request<OfficeScheduleDto[]>('/api/v1/admin/schedules', { signal })
  },

  createSchedule(payload: {
    name: string
    departmentId?: string | null
    locationId?: string | null
    timezone: string
    workingDays: number[]
    startTime: string
    endTime: string
    breakMinutes?: number
    effectiveFrom: string
  }) {
    return request<{ scheduleId: string }>('/api/v1/admin/schedules', {
      method: 'POST',
      body: JSON.stringify(payload),
    })
  },

  deleteSchedule(scheduleId: string): Promise<void> {
    return request<void>(`/api/v1/admin/schedules/${encodeURIComponent(scheduleId)}`, { method: 'DELETE' })
  },

  listHolidays(signal?: AbortSignal): Promise<HolidayDto[]> {
    return request<HolidayDto[]>('/api/v1/admin/holidays', { signal })
  },

  createHoliday(payload: {
    name: string
    holidayDate: string
    departmentId?: string | null
    locationId?: string | null
    description?: string
  }) {
    return request<{ holidayId: string }>('/api/v1/admin/holidays', {
      method: 'POST',
      body: JSON.stringify(payload),
    })
  },

  deleteHoliday(holidayId: string): Promise<void> {
    return request<void>(`/api/v1/admin/holidays/${encodeURIComponent(holidayId)}`, { method: 'DELETE' })
  },

  listAggregationJobs(limit = 20, signal?: AbortSignal): Promise<AggregationJobLogDto[]> {
    return request<AggregationJobLogDto[]>(`/api/v1/admin/analytics/jobs?limit=${limit}`, { signal })
  },

  triggerAggregation(date?: string) {
    const qs = date ? `?date=${encodeURIComponent(date)}` : ''
    return request<{ status: string; targetDate: string }>(`/api/v1/admin/analytics/aggregate${qs}`, {
      method: 'POST',
    })
  },

  reauthenticate(password: string, totpCode?: string): Promise<{ elevationToken: string; expiresInSeconds: number }> {
    return request<{ elevationToken: string; expiresInSeconds: number }>('/api/v1/auth/reauthenticate', {
      method: 'POST',
      body: JSON.stringify({ password, totpCode: totpCode?.trim() || undefined }),
    })
  },

  issuePowerCommand(payload: PowerCommandRequest, elevationToken: string): Promise<PowerCommandBatchResponse> {
    return request<PowerCommandBatchResponse>('/api/v1/admin/commands/power', {
      method: 'POST',
      headers: {
        'X-Elevation-Token': elevationToken,
      },
      body: JSON.stringify(payload),
    })
  },

  cancelCommand(commandId: string, reason?: string): Promise<{ commandId: string; status: string; cancelled: boolean }> {
    return request<{ commandId: string; status: string; cancelled: boolean }>(
      `/api/v1/admin/commands/${encodeURIComponent(commandId)}/cancel`,
      {
        method: 'POST',
        body: JSON.stringify({ reason: reason || undefined }),
      },
    )
  },

  cancelBatch(batchId: string, reason?: string): Promise<{ batchId: string; cancelledCount: number; alreadyTerminalOrExecutingCount: number }> {
    return request<{ batchId: string; cancelledCount: number; alreadyTerminalOrExecutingCount: number }>(
      `/api/v1/admin/command-batches/${encodeURIComponent(batchId)}/cancel`,
      {
        method: 'POST',
        body: JSON.stringify({ reason: reason || undefined }),
      },
    )
  },

  listCommands(params: { pcId?: string; batchId?: string; status?: string; limit?: number; offset?: number } = {}, signal?: AbortSignal): Promise<CommandSummaryDto[]> {
    const q = new URLSearchParams()
    if (params.pcId) q.set('pcId', params.pcId)
    if (params.batchId) q.set('batchId', params.batchId)
    if (params.status) q.set('status', params.status)
    if (params.limit) q.set('limit', String(params.limit))
    if (params.offset) q.set('offset', String(params.offset))
    return request<CommandSummaryDto[]>(`/api/v1/admin/commands?${q.toString()}`, { signal })
  },

  listCommandBatches(limit = 25, offset = 0, signal?: AbortSignal): Promise<CommandBatchSummaryDto[]> {
    return request<CommandBatchSummaryDto[]>(`/api/v1/admin/command-batches?limit=${limit}&offset=${offset}`, { signal })
  },

  getCommandAudit(commandId: string, signal?: AbortSignal): Promise<CommandAuditEntry[]> {
    return request<CommandAuditEntry[]>(`/api/v1/admin/commands/${encodeURIComponent(commandId)}/audit`, { signal })
  },

  listSigningKeys(signal?: AbortSignal): Promise<SigningKeyDto[]> {
    return request<SigningKeyDto[]>('/api/v1/admin/signing-keys', { signal })
  },

  rotateSigningKey(): Promise<SigningKeyDto> {
    return request<SigningKeyDto>('/api/v1/admin/signing-keys/rotate', { method: 'POST' })
  },

  revokeSigningKey(keyId: string): Promise<void> {
    return request<void>(`/api/v1/admin/signing-keys/${encodeURIComponent(keyId)}/revoke`, { method: 'POST' })
  },

  listMaintenanceWindows(signal?: AbortSignal): Promise<MaintenanceWindowDto[]> {
    return request<MaintenanceWindowDto[]>('/api/v1/admin/maintenance-windows', { signal })
  },

  createMaintenanceWindow(payload: {
    name: string
    departmentId?: string | null
    locationId?: string | null
    timezone: string
    allowedDays: number[]
    startTime: string
    endTime: string
    isEnabled?: boolean
  }): Promise<MaintenanceWindowDto> {
    return request<MaintenanceWindowDto>('/api/v1/admin/maintenance-windows', {
      method: 'POST',
      body: JSON.stringify(payload),
    })
  },

  deleteMaintenanceWindow(windowId: string): Promise<void> {
    return request<void>(`/api/v1/admin/maintenance-windows/${encodeURIComponent(windowId)}`, { method: 'DELETE' })
  },

  getReportMetadata(signal?: AbortSignal): Promise<ReportCategoryMeta[]> {
    return request<ReportCategoryMeta[]>('/api/v1/admin/reports/metadata', { signal })
  },

  previewReport(
    params: {
      category: ReportCategory
      fromDate?: string
      toDate?: string
      departmentId?: string
      locationId?: string
      timezone?: string
    },
    signal?: AbortSignal,
  ): Promise<ReportPreviewResponse> {
    const q = new URLSearchParams()
    q.set('category', params.category)
    if (params.fromDate) q.set('fromDate', params.fromDate)
    if (params.toDate) q.set('toDate', params.toDate)
    if (params.departmentId) q.set('departmentId', params.departmentId)
    if (params.locationId) q.set('locationId', params.locationId)
    if (params.timezone) q.set('timezone', params.timezone)
    return request<ReportPreviewResponse>(`/api/v1/admin/reports/preview?${q.toString()}`, { signal })
  },

  async exportReportFile(params: {
    category: ReportCategory
    format: ExportFormat
    fromDate?: string
    toDate?: string
    departmentId?: string
    locationId?: string
    timezone?: string
  }): Promise<{ blob: Blob; filename: string }> {
    const q = new URLSearchParams()
    q.set('category', params.category)
    q.set('format', params.format)
    if (params.fromDate) q.set('fromDate', params.fromDate)
    if (params.toDate) q.set('toDate', params.toDate)
    if (params.departmentId) q.set('departmentId', params.departmentId)
    if (params.locationId) q.set('locationId', params.locationId)
    if (params.timezone) q.set('timezone', params.timezone)

    const url = `/api/v1/admin/reports/export?${q.toString()}`
    const headers: Record<string, string> = {}
    if (inMemoryAccessToken) headers['Authorization'] = `Bearer ${inMemoryAccessToken}`
    let res = await fetch(url, { headers, credentials: 'include' })
    if (res.status === 401) {
      const nextToken = await refreshAccessToken()
      if (nextToken) {
        headers['Authorization'] = `Bearer ${nextToken}`
        res = await fetch(url, { headers, credentials: 'include' })
      }
    }
    if (!res.ok) {
      throw await parseErrorResponse(res)
    }
    const cd = res.headers.get('Content-Disposition') || ''
    const match = /filename="?([^";]+)"?/i.exec(cd)
    const ext = params.format === 'CSV' ? 'csv' : 'xlsx'
    const filename = match?.[1] || `pcwatch-${params.category.toLowerCase()}.${ext}`
    const blob = await res.blob()
    return { blob, filename }
  },

  queryAuditEvents(
    params: {
      stream: AuditStream
      from?: string
      to?: string
      actor?: string
      action?: string
      outcome?: string
      search?: string
      page?: number
      size?: number
    },
    signal?: AbortSignal,
  ): Promise<AuditPageResponse> {
    const q = new URLSearchParams()
    q.set('stream', params.stream)
    if (params.from) q.set('from', params.from)
    if (params.to) q.set('to', params.to)
    if (params.actor) q.set('actor', params.actor)
    if (params.action) q.set('action', params.action)
    if (params.outcome) q.set('outcome', params.outcome)
    if (params.search) q.set('search', params.search)
    if (params.page !== undefined) q.set('page', String(params.page))
    if (params.size !== undefined) q.set('size', String(params.size))
    return request<AuditPageResponse>(`/api/v1/admin/audit/events?${q.toString()}`, { signal })
  },

  getAuditEventDetail(stream: AuditStream, auditId: number, signal?: AbortSignal): Promise<AuditEventDto> {
    return request<AuditEventDto>(`/api/v1/admin/audit/events/${stream}/${auditId}`, { signal })
  },

  verifyAuditIntegrity(stream: 'APP_AUDIT' | 'COMMAND_AUDIT' | 'ALL' = 'ALL'): Promise<StreamIntegrityReport[]> {
    return request<StreamIntegrityReport[]>(`/api/v1/admin/audit/verify?stream=${stream}`, {
      method: 'POST',
    })
  },
}

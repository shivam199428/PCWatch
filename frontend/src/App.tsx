import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { api, ApiError } from '@/lib/api'
import { AuthProvider, useAuth } from '@/lib/auth'
import { ThemeProvider } from '@/lib/theme'
import { ToastProvider, useToast } from '@/components/ui/Toast'
import { AppShell, type NavSection } from '@/components/layout/AppShell'
import { LoginPage } from '@/pages/LoginPage'
import { DashboardPage } from '@/pages/DashboardPage'
import { EndpointsPage } from '@/pages/EndpointsPage'
import { AnalyticsPage } from '@/pages/AnalyticsPage'
import { AfterHoursPage } from '@/pages/AfterHoursPage'
import { SchedulesPage } from '@/pages/SchedulesPage'
import { PendingAgentsPage } from '@/pages/PendingAgentsPage'
import { PowerCommandsPage } from '@/pages/PowerCommandsPage'
import { ReportsPage } from '@/pages/ReportsPage'
import { AuditViewerPage } from '@/pages/AuditViewerPage'
import { PcDetailsDrawer } from '@/components/pc/PcDetailsDrawer'
import type {
  AgentSummaryDto,
  DepartmentDto,
  FleetStatusSummary,
  LocationDto,
  OverallStatus,
  PagedResponse,
  PcStatusRow,
  PcSummaryDto,
} from '@/types/pcwatch'

function AuthenticatedApp() {
  const { user, initializing, hasPermission } = useAuth()
  const { pushToast } = useToast()

  const [section, setSection] = useState<NavSection>('dashboard')
  const [selectedPcId, setSelectedPcId] = useState<string | null>(null)

  // Dashboard & shared reference state
  const [summary, setSummary] = useState<FleetStatusSummary | null>(null)
  const [recentStatuses, setRecentStatuses] = useState<PcStatusRow[]>([])
  const [departments, setDepartments] = useState<DepartmentDto[]>([])
  const [locations, setLocations] = useState<LocationDto[]>([])
  const [pendingAgents, setPendingAgents] = useState<AgentSummaryDto[]>([])

  // Endpoints table state (server-side paginated)
  const [pcsPage, setPcsPage] = useState<PagedResponse<PcSummaryDto> | null>(null)
  const [search, setSearch] = useState('')
  const [departmentId, setDepartmentId] = useState('')
  const [locationId, setLocationId] = useState('')
  const [osFamily, setOsFamily] = useState('')
  const [overallFilter, setOverallFilter] = useState<OverallStatus | ''>('')
  const [sortField, setSortField] = useState('updatedAt')
  const [sortDir, setSortDir] = useState<'asc' | 'desc'>('desc')
  const [page, setPage] = useState(0)

  const [loading, setLoading] = useState(false)
  const [refreshing, setRefreshing] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [lastRefreshedAt, setLastRefreshedAt] = useState<string | null>(null)
  const inFlightRef = useRef(false)

  const statusByPcId = useMemo(() => {
    const map: Record<string, PcStatusRow> = {}
    for (const row of recentStatuses) {
      map[row.pcId] = row
    }
    return map
  }, [recentStatuses])

  const loadData = useCallback(
    async (isBackground = false, signal?: AbortSignal) => {
      if (!user || inFlightRef.current) return
      inFlightRef.current = true
      if (isBackground) setRefreshing(true)
      else setLoading(true)
      setError(null)

      try {
        const [sumRes, statusRes, pcsRes, deptRes, locRes, pendingRes] = await Promise.all([
          api.getFleetStatusSummary(departmentId || undefined, signal),
          api.listStatuses({ departmentId: departmentId || undefined, limit: 500 }, signal),
          api.listPcs(
            {
              search: search.trim() || undefined,
              departmentId: departmentId || undefined,
              locationId: locationId || undefined,
              osFamily: osFamily || undefined,
              page,
              size: 25,
              sortField,
              sortDir,
            },
            signal,
          ),
          api.listDepartments(signal),
          api.listLocations(signal),
          hasPermission('PERM_MANAGE_AGENTS')
            ? api.listPendingLinks(signal).catch(() => [])
            : Promise.resolve([]),
        ])
        if (signal?.aborted) return
        setSummary(sumRes)
        setRecentStatuses(statusRes)
        setPcsPage(pcsRes)
        setDepartments(deptRes)
        setLocations(locRes)
        setPendingAgents(pendingRes)
        setLastRefreshedAt(new Date().toISOString())
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') return
        const msg = err instanceof ApiError ? err.detail : 'Failed to load monitoring data'
        setError(msg)
        if (!isBackground) {
          pushToast('Monitoring Sync Error', msg, 'error')
        }
      } finally {
        inFlightRef.current = false
        setLoading(false)
        setRefreshing(false)
      }
    },
    [
      departmentId,
      hasPermission,
      locationId,
      osFamily,
      page,
      pushToast,
      search,
      sortDir,
      sortField,
      user,
    ],
  )

  useEffect(() => {
    if (!user) return
    const controller = new AbortController()
    loadData(false, controller.signal)
    return () => controller.abort()
  }, [user, loadData])

  // 60-second background polling (respects document visibility, cancels on unmount)
  useEffect(() => {
    if (!user) return
    const id = window.setInterval(() => {
      if (document.visibilityState === 'visible') {
        loadData(true)
      }
    }, 60_000)
    return () => window.clearInterval(id)
  }, [user, loadData])

  if (initializing) {
    return (
      <div className="min-h-screen flex items-center justify-center bg-[var(--bg-canvas)] text-sm text-[var(--text-secondary)]">
        Initializing PCWatch Command Center...
      </div>
    )
  }

  if (!user) {
    return <LoginPage />
  }

  const handleSortChange = (field: string) => {
    if (sortField === field) {
      setSortDir((d) => (d === 'asc' ? 'desc' : 'asc'))
    } else {
      setSortField(field)
      setSortDir('asc')
    }
    setPage(0)
  }

  const resetFilters = () => {
    setSearch('')
    setDepartmentId('')
    setLocationId('')
    setOsFamily('')
    setOverallFilter('')
    setPage(0)
  }

  return (
    <AppShell
      activeSection={section}
      onNavigate={setSection}
      globalSearch={search}
      onGlobalSearchChange={(v) => {
        setSearch(v)
        setPage(0)
      }}
      pendingLinksCount={pendingAgents.length}
      lastRefreshedAt={lastRefreshedAt}
      refreshing={refreshing}
      onManualRefresh={() => loadData(true)}
    >
      {section === 'dashboard' && (
        <DashboardPage
          summary={summary}
          recentStatuses={recentStatuses}
          loading={loading}
          lastRefreshedAt={lastRefreshedAt}
          onFilterByStatus={(st) => {
            setOverallFilter(st)
            setPage(0)
            setSection('endpoints')
          }}
          onSelectPc={(pcId) => setSelectedPcId(pcId)}
        />
      )}

      {section === 'endpoints' && (
        <EndpointsPage
          pcsPage={pcsPage}
          statusByPcId={statusByPcId}
          departments={departments}
          locations={locations}
          loading={loading}
          error={error}
          search={search}
          onSearchChange={(v) => {
            setSearch(v)
            setPage(0)
          }}
          departmentId={departmentId}
          onDepartmentChange={(v) => {
            setDepartmentId(v)
            setPage(0)
          }}
          locationId={locationId}
          onLocationChange={(v) => {
            setLocationId(v)
            setPage(0)
          }}
          osFamily={osFamily}
          onOsFamilyChange={(v) => {
            setOsFamily(v)
            setPage(0)
          }}
          overallFilter={overallFilter}
          onOverallFilterChange={(v) => {
            setOverallFilter(v)
            setPage(0)
          }}
          sortField={sortField}
          sortDir={sortDir}
          onSortChange={handleSortChange}
          page={page}
          onPageChange={setPage}
          onSelectPc={(pcId) => setSelectedPcId(pcId)}
          onResetFilters={resetFilters}
        />
      )}

      {section === 'power' && <PowerCommandsPage />}

      {section === 'analytics' && (
        <AnalyticsPage departments={departments} locations={locations} />
      )}

      {section === 'after-hours' && (
        <AfterHoursPage
          departments={departments}
          locations={locations}
          onSelectPc={(pcId) => setSelectedPcId(pcId)}
        />
      )}

      {section === 'schedules' && (
        <SchedulesPage departments={departments} locations={locations} />
      )}

      {section === 'reports' && (
        <ReportsPage departments={departments} locations={locations} />
      )}

      {section === 'audit' && <AuditViewerPage />}

      {section === 'pending-agents' && (
        <PendingAgentsPage
          pendingAgents={pendingAgents}
          pcs={pcsPage?.content ?? []}
          onLinked={() => loadData(true)}
        />
      )}

      <PcDetailsDrawer
        pcId={selectedPcId}
        onClose={() => setSelectedPcId(null)}
        onRefreshParent={() => loadData(true)}
      />
    </AppShell>
  )
}

export default function App() {
  return (
    <ThemeProvider>
      <ToastProvider>
        <AuthProvider>
          <AuthenticatedApp />
        </AuthProvider>
      </ToastProvider>
    </ThemeProvider>
  )
}

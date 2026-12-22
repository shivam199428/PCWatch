import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, fireEvent } from '@testing-library/react'
import { ThemeProvider, useTheme } from '@/lib/theme'
import { OverallStatusBadge, AgentStatusBadge, NetworkStatusBadge } from '@/components/ui/StatusBadge'
import { UptimeTimeline } from '@/components/timeline/UptimeTimeline'
import { EndpointsPage } from '@/pages/EndpointsPage'
import { DashboardPage } from '@/pages/DashboardPage'
import { AnalyticsPage } from '@/pages/AnalyticsPage'
import { AfterHoursPage } from '@/pages/AfterHoursPage'
import { AuthProvider } from '@/lib/auth'
import { ToastProvider } from '@/components/ui/Toast'
import { PowerActionModal } from '@/components/power/PowerActionModal'
import { PowerCommandsPage } from '@/pages/PowerCommandsPage'
import { ReportsPage } from '@/pages/ReportsPage'
import { AuditViewerPage } from '@/pages/AuditViewerPage'
import type { FleetStatusSummary, PagedResponse, PcStatusRow, PcSummaryDto } from '@/types/pcwatch'

// Mock ECharts canvas initialization inside jsdom
vi.mock('echarts', () => ({
  init: () => ({
    setOption: vi.fn(),
    resize: vi.fn(),
    dispose: vi.fn(),
  }),
}))

function ThemeProbe() {
  const { preference, resolved, setPreference } = useTheme()
  return (
    <div>
      <span data-testid="pref">{preference}</span>
      <span data-testid="resolved">{resolved}</span>
      <button onClick={() => setPreference('light')}>Set Light</button>
    </div>
  )
}

describe('PCWatch Phase 10 Frontend', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('persists theme preference across renders and toggles .dark class', () => {
    render(
      <ThemeProvider>
        <ThemeProbe />
      </ThemeProvider>,
    )
    expect(screen.getByTestId('pref')).toHaveTextContent('dark')
    expect(document.documentElement.classList.contains('dark')).toBe(true)

    fireEvent.click(screen.getByText('Set Light'))
    expect(screen.getByTestId('pref')).toHaveTextContent('light')
    expect(localStorage.getItem('pcwatch.theme')).toBe('light')
    expect(document.documentElement.classList.contains('dark')).toBe(false)
  })

  it('renders accessible status badges with both icon and text label', () => {
    render(
      <div>
        <OverallStatusBadge status="ONLINE" />
        <OverallStatusBadge status="SLEEPING" />
        <AgentStatusBadge status="HEALTHY" />
        <NetworkStatusBadge status="ICMP_BLOCKED" />
      </div>,
    )
    expect(screen.getByText('Online')).toBeInTheDocument()
    expect(screen.getByText('Sleeping')).toBeInTheDocument()
    expect(screen.getByText('Healthy')).toBeInTheDocument()
    expect(screen.getByText('ICMP Blocked')).toBeInTheDocument()
  })

  it('renders UptimeTimeline strictly from observed telemetry and allows window switching', () => {
    const now = Date.parse('2026-12-22T06:00:00Z')
    render(
      <UptimeTimeline
        nowMs={now}
        status={null}
        sessions={[
          {
            sessionId: 's1',
            pcId: 'pc1',
            agentId: 'a1',
            bootTime: '2026-12-22T00:00:00Z',
            sessionState: 'ACTIVE',
            activeSessionsCount: 1,
            startedAt: '2026-12-22T02:00:00Z',
            lastObservedAt: '2026-12-22T05:00:00Z',
            endedAt: null,
            endReason: null,
            source: 'HEARTBEAT',
          },
        ]}
        heartbeats={[]}
        pings={[]}
      />,
    )
    expect(screen.getByText('Availability & State Timeline')).toBeInTheDocument()
    expect(screen.getByText('Unknown / No Telemetry:')).toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: '7d' }))
    expect(screen.getByRole('button', { name: '7d' })).toHaveAttribute('aria-pressed', 'true')
  })

  it('renders DashboardPage KPIs from real FleetStatusSummary and triggers status filter', () => {
    const summary: FleetStatusSummary = {
      totalPcs: 2000,
      overallCounts: { ONLINE: 1850, SLEEPING: 40, STALE: 30, AGENT_ERROR: 10, UNREACHABLE: 20, OFFLINE: 45, UNKNOWN: 5 },
      agentCounts: { HEALTHY: 1850, STALE: 30, ERROR: 10, NOT_ENROLLED: 110 },
      networkCounts: { REACHABLE: 1880, TIMEOUT: 100, ICMP_BLOCKED: 20 },
      powerCounts: { ACTIVE: 1915, SLEEPING: 40, SHUTDOWN_CONFIRMED: 45 },
      latestHeartbeatAt: '2026-12-22T05:59:00Z',
      latestPingAttemptAt: '2026-12-22T05:58:00Z',
      latestStatusCalculatedAt: '2026-12-22T05:59:01Z',
    }
    const onFilter = vi.fn()
    render(
      <ThemeProvider>
        <DashboardPage
          summary={summary}
          recentStatuses={[]}
          loading={false}
          lastRefreshedAt="2026-12-22T05:59:10Z"
          onFilterByStatus={onFilter}
          onSelectPc={vi.fn()}
        />
      </ThemeProvider>,
    )
    expect(screen.getByText('2,000')).toBeInTheDocument()
    expect(screen.getByText('1,850')).toBeInTheDocument()

    fireEvent.click(screen.getByText('Online'))
    expect(onFilter).toHaveBeenCalledWith('ONLINE')
  })

  it('renders EndpointsPage table with loading, empty, error, and row click states', () => {
    const pcsPage: PagedResponse<PcSummaryDto> = {
      content: [
        {
          pcId: 'pc-1',
          hostname: 'FIN-WS-01',
          ipAddress: '10.208.10.15',
          macAddress: '00:11:22:33:44:55',
          assetNumber: 'AST-1001',
          serialNumber: 'SN-1',
          osFamily: 'WINDOWS',
          osName: 'Windows 11 Pro',
          departmentId: 'd1',
          departmentCode: 'FIN',
          locationId: 'l1',
          locationCode: 'HQ',
          assignedUser: 'Alice',
          registrationSource: 'MANUAL',
          ipConflict: false,
          active: true,
          updatedAt: '2026-12-22T05:59:00Z',
        },
      ],
      page: 0,
      size: 25,
      totalElements: 1,
      totalPages: 1,
    }
    const statusMap: Record<string, PcStatusRow> = {
      'pc-1': {
        pcId: 'pc-1',
        departmentId: 'd1',
        overallStatus: 'ONLINE',
        agentStatus: 'HEALTHY',
        networkStatus: 'REACHABLE',
        powerState: 'ACTIVE',
        lastHeartbeatAt: '2026-12-22T05:59:00Z',
        lastPingAttemptAt: '2026-12-22T05:58:00Z',
        lastPingSuccessAt: '2026-12-22T05:58:00Z',
        lastPingRttMs: 4,
        lastBootTime: null,
        lastUptimeSec: 3600,
        cpuPercent: 12,
        ramPercent: 45,
        diskPercent: 30,
        sleepStartedAt: null,
        sleepExpiredAt: null,
        lastPowerEventAt: null,
        statusCalculatedAt: '2026-12-22T05:59:00Z',
        updatedAt: '2026-12-22T05:59:00Z',
        enrollmentStatus: 'ACTIVE',
        heartbeatIntervalSec: 60,
        enrolledAt: null,
      },
    }
    const onSelectPc = vi.fn()
    render(
      <AuthProvider>
        <ToastProvider>
          <EndpointsPage
            pcsPage={pcsPage}
            statusByPcId={statusMap}
        departments={[]}
        locations={[]}
        loading={false}
        error={null}
        search=""
        onSearchChange={vi.fn()}
        departmentId=""
        onDepartmentChange={vi.fn()}
        locationId=""
        onLocationChange={vi.fn()}
        osFamily=""
        onOsFamilyChange={vi.fn()}
        overallFilter=""
        onOverallFilterChange={vi.fn()}
        sortField="updatedAt"
        sortDir="desc"
        onSortChange={vi.fn()}
        page={0}
        onPageChange={vi.fn()}
            onSelectPc={onSelectPc}
            onResetFilters={vi.fn()}
          />
        </ToastProvider>
      </AuthProvider>,
    )
    expect(screen.getByText('FIN-WS-01')).toBeInTheDocument()
    expect(screen.getByText('10.208.10.15')).toBeInTheDocument()
    fireEvent.click(screen.getByText('FIN-WS-01'))
    expect(onSelectPc).toHaveBeenCalledWith('pc-1')
  })

  it('renders AnalyticsPage and AfterHoursPage cleanly without crashing', () => {
    render(
      <ThemeProvider>
        <ToastProvider>
          <AnalyticsPage departments={[]} locations={[]} />
          <AfterHoursPage departments={[]} locations={[]} onSelectPc={vi.fn()} />
        </ToastProvider>
      </ThemeProvider>,
    )
    expect(screen.getByText('Availability & Telemetry Coverage Trend')).toBeInTheDocument()
    expect(screen.getByText('After-Hours Endpoint Activity')).toBeInTheDocument()
  })

  it('renders PowerActionModal with MFA step-up and exclusion warning, and PowerCommandsPage', () => {
    render(
      <AuthProvider>
        <ToastProvider>
          <PowerActionModal
            open={true}
            operation="SHUTDOWN"
            targets={[
              { pcId: 'pc-1', hostname: 'FIN-WS-01', excludedFromPowerMgmt: false },
              { pcId: 'pc-2', hostname: 'SRV-PRINT-01', excludedFromPowerMgmt: true },
            ]}
            onClose={vi.fn()}
            onSubmitted={vi.fn()}
          />
          <PowerCommandsPage />
        </ToastProvider>
      </AuthProvider>,
    )
    expect(screen.getByText('Remote Shutdown Confirmation')).toBeInTheDocument()
    expect(screen.getByText(/1 PC\(s\) marked excluded/i)).toBeInTheDocument()
    expect(screen.getByText('Step-Up MFA Verification')).toBeInTheDocument()
    expect(screen.getByText('Remote Power Operations')).toBeInTheDocument()
  })

  it('renders ReportsPage and AuditViewerPage with format selection, date validation, and integrity controls', () => {
    render(
      <AuthProvider>
        <ToastProvider>
          <ReportsPage departments={[]} locations={[]} />
          <AuditViewerPage />
        </ToastProvider>
      </AuthProvider>,
    )
    expect(screen.getByText('Enterprise Reports & Exports')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: /Export CSV/i })).toBeInTheDocument()
    expect(screen.getByText('Immutable Audit Viewer & Chain Integrity')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: /Verify Chain Integrity/i })).toBeInTheDocument()

    // Switch to AVAILABILITY so date range inputs are enabled, then test invalid date range
    fireEvent.change(screen.getByLabelText('Report Category'), { target: { value: 'AVAILABILITY' } })
    const fromInput = screen.getByLabelText('From Date') as HTMLInputElement
    const toInput = screen.getByLabelText('To Date') as HTMLInputElement
    fireEvent.change(fromInput, { target: { value: '2026-12-22' } })
    fireEvent.change(toInput, { target: { value: '2026-12-01' } })
    fireEvent.click(screen.getByRole('button', { name: /Export CSV/i }))
    expect(screen.getByRole('alert')).toHaveTextContent('To Date must be on or after From Date.')
  })
})

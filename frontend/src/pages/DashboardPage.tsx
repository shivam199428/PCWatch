import { useMemo } from 'react'
import { motion } from 'motion/react'
import type { EChartsOption } from 'echarts'
import {
  Activity,
  AlertTriangle,
  CheckCircle2,
  Clock,
  HelpCircle,
  Monitor,
  Moon,
  PowerOff,
  Radio,
  WifiOff,
} from 'lucide-react'
import type { FleetStatusSummary, OverallStatus, PcStatusRow } from '@/types/pcwatch'
import { cn, formatRelativeTime, formatTimestamp } from '@/lib/utils'
import { AnimatedCounter } from '@/components/ui/AnimatedCounter'
import { Skeleton } from '@/components/ui/Skeleton'
import { OverallStatusBadge, AgentStatusBadge, NetworkStatusBadge } from '@/components/ui/StatusBadge'
import { EChartBox } from '@/components/charts/EChartBox'
import { useTheme } from '@/lib/theme'

interface DashboardPageProps {
  summary: FleetStatusSummary | null
  recentStatuses: PcStatusRow[]
  loading: boolean
  lastRefreshedAt: string | null
  onFilterByStatus: (status: OverallStatus) => void
  onSelectPc: (pcId: string) => void
}

export function DashboardPage({
  summary,
  recentStatuses,
  loading,
  lastRefreshedAt,
  onFilterByStatus,
  onSelectPc,
}: DashboardPageProps) {
  const { resolved } = useTheme()
  const oc = summary?.overallCounts ?? {}
  const ac = summary?.agentCounts ?? {}
  const nc = summary?.networkCounts ?? {}
  const pc = summary?.powerCounts ?? {}

  const kpis: {
    key: OverallStatus | 'TOTAL'
    label: string
    value: number
    Icon: typeof Monitor
    accent: string
    ring: string
  }[] = [
    {
      key: 'TOTAL',
      label: 'Total Registered PCs',
      value: summary?.totalPcs ?? 0,
      Icon: Monitor,
      accent: 'text-cyan-500 dark:text-cyan-400',
      ring: 'hover:border-cyan-500/40',
    },
    {
      key: 'ONLINE',
      label: 'Online',
      value: oc.ONLINE ?? 0,
      Icon: CheckCircle2,
      accent: 'text-emerald-500 dark:text-emerald-400',
      ring: 'hover:border-emerald-500/40',
    },
    {
      key: 'OFFLINE',
      label: 'Offline (Confirmed)',
      value: oc.OFFLINE ?? 0,
      Icon: PowerOff,
      accent: 'text-slate-500 dark:text-slate-300',
      ring: 'hover:border-slate-400/40',
    },
    {
      key: 'UNREACHABLE',
      label: 'Unreachable',
      value: oc.UNREACHABLE ?? 0,
      Icon: WifiOff,
      accent: 'text-rose-500 dark:text-rose-400',
      ring: 'hover:border-rose-500/40',
    },
    {
      key: 'STALE',
      label: 'Stale Agents',
      value: oc.STALE ?? 0,
      Icon: Clock,
      accent: 'text-amber-500 dark:text-amber-400',
      ring: 'hover:border-amber-500/40',
    },
    {
      key: 'AGENT_ERROR',
      label: 'Agent Errors',
      value: oc.AGENT_ERROR ?? 0,
      Icon: AlertTriangle,
      accent: 'text-red-500 dark:text-red-400',
      ring: 'hover:border-red-500/40',
    },
    {
      key: 'SLEEPING',
      label: 'Sleeping',
      value: oc.SLEEPING ?? 0,
      Icon: Moon,
      accent: 'text-violet-500 dark:text-violet-400',
      ring: 'hover:border-violet-500/40',
    },
    {
      key: 'UNKNOWN',
      label: 'Unknown Status',
      value: oc.UNKNOWN ?? 0,
      Icon: HelpCircle,
      accent: 'text-slate-400',
      ring: 'hover:border-slate-500/40',
    },
  ]

  const textColor = resolved === 'dark' ? '#cbd5e1' : '#334155'
  const gridBorder = resolved === 'dark' ? 'rgba(148,163,184,0.12)' : 'rgba(15,23,42,0.08)'

  const overallOption = useMemo<EChartsOption>(
    () => ({
      tooltip: { trigger: 'item', confine: true },
      legend: {
        bottom: 0,
        textStyle: { color: textColor, fontSize: 11 },
      },
      series: [
        {
          name: 'Overall Status',
          type: 'pie',
          radius: ['52%', '74%'],
          center: ['50%', '43%'],
          avoidLabelOverlap: true,
          itemStyle: { borderRadius: 6, borderWidth: 2, borderColor: resolved === 'dark' ? '#0d131f' : '#ffffff' },
          label: { show: false },
          data: [
            { value: oc.ONLINE ?? 0, name: 'Online', itemStyle: { color: '#10b981' } },
            { value: oc.SLEEPING ?? 0, name: 'Sleeping', itemStyle: { color: '#8b5cf6' } },
            { value: oc.STALE ?? 0, name: 'Stale', itemStyle: { color: '#f59e0b' } },
            { value: oc.AGENT_ERROR ?? 0, name: 'Agent Error', itemStyle: { color: '#ef4444' } },
            { value: oc.UNREACHABLE ?? 0, name: 'Unreachable', itemStyle: { color: '#f43f5e' } },
            { value: oc.OFFLINE ?? 0, name: 'Offline', itemStyle: { color: '#64748b' } },
            { value: oc.UNKNOWN ?? 0, name: 'Unknown', itemStyle: { color: '#475569' } },
          ].filter((d) => d.value > 0),
        },
      ],
    }),
    [oc, resolved, textColor],
  )

  const agentVsNetworkOption = useMemo<EChartsOption>(
    () => ({
      tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' }, confine: true },
      grid: { left: 10, right: 16, top: 18, bottom: 26, containLabel: true },
      xAxis: {
        type: 'category',
        data: ['Healthy/Reach', 'Stale/Timeout', 'Error/Unreach', 'Blocked', 'Unknown'],
        axisLabel: { color: textColor, fontSize: 10, interval: 0, rotate: 15 },
        axisLine: { lineStyle: { color: gridBorder } },
      },
      yAxis: {
        type: 'value',
        axisLabel: { color: textColor, fontSize: 11 },
        splitLine: { lineStyle: { color: gridBorder } },
      },
      legend: {
        top: 0,
        right: 0,
        textStyle: { color: textColor, fontSize: 11 },
      },
      series: [
        {
          name: 'Agent',
          type: 'bar',
          barMaxWidth: 20,
          itemStyle: { color: '#10b981', borderRadius: [4, 4, 0, 0] },
          data: [
            ac.HEALTHY ?? 0,
            ac.STALE ?? 0,
            (ac.ERROR ?? 0) + (ac.REVOKED ?? 0),
            0,
            ac.NOT_ENROLLED ?? 0,
          ],
        },
        {
          name: 'ICMP Network',
          type: 'bar',
          barMaxWidth: 20,
          itemStyle: { color: '#06b6d4', borderRadius: [4, 4, 0, 0] },
          data: [
            nc.REACHABLE ?? 0,
            (nc.TIMEOUT ?? 0) + (nc.NO_REPLY ?? 0),
            (nc.HOST_UNREACHABLE ?? 0) + (nc.PROBE_ERROR ?? 0),
            nc.ICMP_BLOCKED ?? 0,
            nc.UNKNOWN ?? 0,
          ],
        },
      ],
    }),
    [ac, gridBorder, nc, textColor],
  )

  const powerOption = useMemo<EChartsOption>(
    () => ({
      tooltip: { trigger: 'item', confine: true },
      legend: { bottom: 0, textStyle: { color: textColor, fontSize: 11 } },
      series: [
        {
          name: 'Power State',
          type: 'pie',
          radius: ['46%', '70%'],
          center: ['50%', '43%'],
          itemStyle: { borderRadius: 6, borderWidth: 2, borderColor: resolved === 'dark' ? '#0d131f' : '#ffffff' },
          label: { show: false },
          data: [
            { value: pc.ACTIVE ?? 0, name: 'Active', itemStyle: { color: '#22d3ee' } },
            { value: (pc.SLEEPING ?? 0) + (pc.HIBERNATING ?? 0), name: 'Sleep/Hibernate', itemStyle: { color: '#a78bfa' } },
            { value: pc.SHUTDOWN_CONFIRMED ?? 0, name: 'Shutdown', itemStyle: { color: '#64748b' } },
            { value: pc.UNKNOWN ?? 0, name: 'Unknown', itemStyle: { color: '#475569' } },
          ].filter((d) => d.value > 0),
        },
      ],
    }),
    [pc, resolved, textColor],
  )

  return (
    <div className="space-y-6">
      {/* KPI Grid */}
      <section aria-label="Fleet Overview Metrics" className="grid grid-cols-2 sm:grid-cols-4 gap-3">
        {loading && !summary
          ? Array.from({ length: 8 }).map((_, i) => <Skeleton key={i} className="h-24" />)
          : kpis.map((kpi, idx) => {
              const Icon = kpi.Icon
              const clickable = kpi.key !== 'TOTAL'
              return (
                <motion.button
                  key={kpi.key}
                  type="button"
                  onClick={() => clickable && onFilterByStatus(kpi.key as OverallStatus)}
                  initial={{ opacity: 0, y: 8 }}
                  animate={{ opacity: 1, y: 0 }}
                  transition={{ duration: 0.22, delay: idx * 0.03, ease: [0.23, 1, 0.32, 1] }}
                  className={cn(
                    'surface-panel rounded-xl p-3.5 text-left transition-[transform,border-color] duration-150',
                    clickable ? 'cursor-pointer hover:-translate-y-0.5' : 'cursor-default',
                    kpi.ring,
                  )}
                >
                  <div className="flex items-center justify-between gap-2 mb-2">
                    <span className="text-xs font-medium text-[var(--text-secondary)] truncate">
                      {kpi.label}
                    </span>
                    <Icon className={cn('h-4 w-4 shrink-0', kpi.accent)} aria-hidden="true" />
                  </div>
                  <div className="text-2xl font-bold tracking-tight tabular-nums text-[var(--text-primary)]">
                    <AnimatedCounter value={kpi.value} />
                  </div>
                </motion.button>
              )
            })}
      </section>

      {/* ECharts Fleet Visualizations */}
      <section aria-label="Fleet Status Distributions" className="grid grid-cols-1 lg:grid-cols-3 gap-4">
        <div className="surface-panel rounded-xl p-4">
          <h2 className="text-sm font-semibold text-[var(--text-primary)] mb-1">Overall Status Distribution</h2>
          <p className="text-xs text-[var(--text-secondary)] mb-2">Hybrid synthesis across active inventory</p>
          <EChartBox
            option={overallOption}
            height={240}
            ariaLabel="Overall fleet status distribution donut chart"
          />
        </div>

        <div className="surface-panel rounded-xl p-4">
          <h2 className="text-sm font-semibold text-[var(--text-primary)] mb-1">Agent vs. ICMP Reachability</h2>
          <p className="text-xs text-[var(--text-secondary)] mb-2">Independent observation channels</p>
          <EChartBox
            option={agentVsNetworkOption}
            height={240}
            ariaLabel="Agent health versus ICMP network reachability bar chart"
          />
        </div>

        <div className="surface-panel rounded-xl p-4">
          <h2 className="text-sm font-semibold text-[var(--text-primary)] mb-1">Power State Observations</h2>
          <p className="text-xs text-[var(--text-secondary)] mb-2">OS-reported active, sleep, and shutdown</p>
          <EChartBox
            option={powerOption}
            height={240}
            ariaLabel="Power state distribution donut chart"
          />
        </div>
      </section>

      {/* Monitoring Health & Recent Activity */}
      <section className="grid grid-cols-1 lg:grid-cols-3 gap-4">
        <div className="surface-panel rounded-xl p-4 space-y-3">
          <div className="flex items-center gap-2">
            <Radio className="h-4 w-4 text-cyan-500" aria-hidden="true" />
            <h2 className="text-sm font-semibold text-[var(--text-primary)]">Monitoring Pipeline Freshness</h2>
          </div>
          <dl className="space-y-2.5 text-xs">
            <div className="flex items-center justify-between py-1.5 border-b border-[var(--border-subtle)]">
              <dt className="text-[var(--text-secondary)]">UI Last Refreshed</dt>
              <dd className="font-mono-tech tabular-nums text-[var(--text-primary)]">
                {formatRelativeTime(lastRefreshedAt)}
              </dd>
            </div>
            <div className="flex items-center justify-between py-1.5 border-b border-[var(--border-subtle)]">
              <dt className="text-[var(--text-secondary)]">Latest Agent Heartbeat (60s cadence)</dt>
              <dd className="font-mono-tech tabular-nums text-[var(--text-primary)]" title={formatTimestamp(summary?.latestHeartbeatAt)}>
                {formatRelativeTime(summary?.latestHeartbeatAt)}
              </dd>
            </div>
            <div className="flex items-center justify-between py-1.5 border-b border-[var(--border-subtle)]">
              <dt className="text-[var(--text-secondary)]">Latest ICMP Probe (120s cadence)</dt>
              <dd className="font-mono-tech tabular-nums text-[var(--text-primary)]" title={formatTimestamp(summary?.latestPingAttemptAt)}>
                {formatRelativeTime(summary?.latestPingAttemptAt)}
              </dd>
            </div>
            <div className="flex items-center justify-between py-1.5">
              <dt className="text-[var(--text-secondary)]">Latest Hybrid Calculation</dt>
              <dd className="font-mono-tech tabular-nums text-[var(--text-primary)]" title={formatTimestamp(summary?.latestStatusCalculatedAt)}>
                {formatRelativeTime(summary?.latestStatusCalculatedAt)}
              </dd>
            </div>
          </dl>
        </div>

        <div className="lg:col-span-2 surface-panel rounded-xl p-4">
          <div className="flex items-center justify-between mb-3">
            <div className="flex items-center gap-2">
              <Activity className="h-4 w-4 text-emerald-500" aria-hidden="true" />
              <h2 className="text-sm font-semibold text-[var(--text-primary)]">Recent Endpoint Observations</h2>
            </div>
            <span className="text-xs text-[var(--text-muted)]">Click a row to inspect</span>
          </div>

          {recentStatuses.length === 0 ? (
            <p className="text-xs text-[var(--text-muted)] py-6 text-center">
              No status observations recorded yet.
            </p>
          ) : (
            <div className="divide-y divide-[var(--border-subtle)] max-h-60 overflow-y-auto">
              {recentStatuses.slice(0, 8).map((row) => (
                <button
                  key={row.pcId}
                  type="button"
                  onClick={() => onSelectPc(row.pcId)}
                  className="w-full py-2 px-2 flex flex-wrap items-center justify-between gap-2 text-left hover:bg-[var(--bg-elevated)] rounded-lg transition-colors cursor-pointer"
                >
                  <div className="flex items-center gap-2.5 min-w-0">
                    <OverallStatusBadge status={row.overallStatus} />
                    <span className="font-mono-tech text-xs text-[var(--text-secondary)] truncate">
                      {row.pcId.slice(0, 8)}…
                    </span>
                  </div>
                  <div className="flex items-center gap-2">
                    <AgentStatusBadge status={row.agentStatus} />
                    <NetworkStatusBadge status={row.networkStatus} />
                    <span className="text-[11px] font-mono-tech tabular-nums text-[var(--text-muted)]">
                      {formatRelativeTime(row.updatedAt)}
                    </span>
                  </div>
                </button>
              ))}
            </div>
          )}
        </div>
      </section>
    </div>
  )
}

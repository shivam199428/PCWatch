import { useCallback, useEffect, useMemo, useState } from 'react'
import type { EChartsOption } from 'echarts'
import { BarChart3, Calendar, CheckCircle2, Clock, HelpCircle, Moon, PowerOff } from 'lucide-react'
import { api, ApiError } from '@/lib/api'
import { useTheme } from '@/lib/theme'
import { cn, formatDurationSec } from '@/lib/utils'
import type {
  AvailabilitySummaryDto,
  DailyTrendPoint,
  DepartmentDto,
  GroupAvailabilityDto,
  LocationDto,
} from '@/types/pcwatch'
import { EChartBox } from '@/components/charts/EChartBox'
import { Skeleton } from '@/components/ui/Skeleton'
import { useToast } from '@/components/ui/Toast'

interface AnalyticsPageProps {
  departments: DepartmentDto[]
  locations: LocationDto[]
}

function isoDateDaysAgo(days: number): string {
  const d = new Date()
  d.setUTCDate(d.getUTCDate() - days)
  return d.toISOString().slice(0, 10)
}

export function AnalyticsPage({ departments, locations }: AnalyticsPageProps) {
  const { resolved } = useTheme()
  const { pushToast } = useToast()

  const [preset, setPreset] = useState<'7d' | '30d' | 'custom'>('30d')
  const [fromDate, setFromDate] = useState(() => isoDateDaysAgo(29))
  const [toDate, setToDate] = useState(() => isoDateDaysAgo(0))
  const [departmentId, setDepartmentId] = useState('')
  const [locationId, setLocationId] = useState('')

  const [loading, setLoading] = useState(false)
  const [summary, setSummary] = useState<AvailabilitySummaryDto | null>(null)
  const [trends, setTrends] = useState<DailyTrendPoint[]>([])
  const [deptRows, setDeptRows] = useState<GroupAvailabilityDto[]>([])
  const [selectedDay, setSelectedDay] = useState<DailyTrendPoint | null>(null)

  const applyPreset = (p: '7d' | '30d') => {
    setPreset(p)
    setFromDate(isoDateDaysAgo(p === '7d' ? 6 : 29))
    setToDate(isoDateDaysAgo(0))
  }

  const load = useCallback(
    async (signal?: AbortSignal) => {
      setLoading(true)
      try {
        const [sumRes, trendRes, deptRes] = await Promise.all([
          api.getAvailabilitySummary(
            { from: fromDate, to: toDate, departmentId: departmentId || undefined, locationId: locationId || undefined },
            signal,
          ),
          api.getDailyTrends(
            { from: fromDate, to: toDate, departmentId: departmentId || undefined, locationId: locationId || undefined },
            signal,
          ),
          api.getDepartmentAnalytics({ from: fromDate, to: toDate }, signal),
        ])
        if (signal?.aborted) return
        setSummary(sumRes)
        setTrends(trendRes)
        setDeptRows(deptRes)
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') return
        pushToast('Analytics Load Error', err instanceof ApiError ? err.detail : undefined, 'error')
      } finally {
        if (!signal?.aborted) setLoading(false)
      }
    },
    [departmentId, fromDate, locationId, pushToast, toDate],
  )

  useEffect(() => {
    const controller = new AbortController()
    load(controller.signal)
    return () => controller.abort()
  }, [load])

  const textColor = resolved === 'dark' ? '#cbd5e1' : '#334155'
  const gridBorder = resolved === 'dark' ? 'rgba(148,163,184,0.12)' : 'rgba(15,23,42,0.08)'

  const durationTrendOption = useMemo<EChartsOption>(
    () => ({
      tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' }, confine: true },
      legend: { top: 0, textStyle: { color: textColor, fontSize: 11 } },
      grid: { left: 10, right: 14, top: 32, bottom: 24, containLabel: true },
      xAxis: {
        type: 'category',
        data: trends.map((t) => t.date),
        axisLabel: { color: textColor, fontSize: 10 },
        axisLine: { lineStyle: { color: gridBorder } },
      },
      yAxis: {
        type: 'value',
        name: 'Hours',
        nameTextStyle: { color: textColor, fontSize: 10 },
        axisLabel: { color: textColor, fontSize: 11 },
        splitLine: { lineStyle: { color: gridBorder } },
      },
      series: [
        {
          name: 'Online',
          type: 'bar',
          stack: 'dur',
          itemStyle: { color: '#10b981' },
          data: trends.map((t) => Number((t.onlineSeconds / 3600).toFixed(2))),
        },
        {
          name: 'Sleeping/Hib',
          type: 'bar',
          stack: 'dur',
          itemStyle: { color: '#8b5cf6' },
          data: trends.map((t) => Number(((t.sleepingSeconds + t.hibernatingSeconds) / 3600).toFixed(2))),
        },
        {
          name: 'Offline (Confirmed)',
          type: 'bar',
          stack: 'dur',
          itemStyle: { color: '#64748b' },
          data: trends.map((t) => Number((t.offlineSeconds / 3600).toFixed(2))),
        },
        {
          name: 'Unknown',
          type: 'bar',
          stack: 'dur',
          itemStyle: { color: '#334155' },
          data: trends.map((t) => Number((t.unknownSeconds / 3600).toFixed(2))),
        },
      ],
    }),
    [gridBorder, textColor, trends],
  )

  const availabilityTrendOption = useMemo<EChartsOption>(
    () => ({
      tooltip: { trigger: 'axis', confine: true },
      legend: { top: 0, textStyle: { color: textColor, fontSize: 11 } },
      grid: { left: 10, right: 14, top: 32, bottom: 24, containLabel: true },
      xAxis: {
        type: 'category',
        data: trends.map((t) => t.date),
        axisLabel: { color: textColor, fontSize: 10 },
        axisLine: { lineStyle: { color: gridBorder } },
      },
      yAxis: {
        type: 'value',
        min: 0,
        max: 100,
        axisLabel: { color: textColor, fontSize: 11, formatter: '{value}%' },
        splitLine: { lineStyle: { color: gridBorder } },
      },
      series: [
        {
          name: 'Availability %',
          type: 'line',
          smooth: true,
          itemStyle: { color: '#22d3ee' },
          data: trends.map((t) => t.availabilityPercentage),
        },
        {
          name: 'Data Coverage %',
          type: 'line',
          smooth: true,
          lineStyle: { type: 'dashed' },
          itemStyle: { color: '#a78bfa' },
          data: trends.map((t) => t.dataCoveragePercentage),
        },
      ],
    }),
    [gridBorder, textColor, trends],
  )

  return (
    <div className="space-y-6">
      {/* Controls */}
      <section className="surface-panel rounded-xl p-3.5 flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-2">
          {(['7d', '30d'] as const).map((p) => (
            <button
              key={p}
              type="button"
              onClick={() => applyPreset(p)}
              className={cn(
                'px-3 py-1.5 rounded-lg text-xs font-medium cursor-pointer border',
                preset === p
                  ? 'bg-cyan-500 text-slate-950 border-cyan-400 font-semibold'
                  : 'bg-[var(--bg-elevated)] text-[var(--text-secondary)] border-[var(--border-subtle)]',
              )}
            >
              Last {p === '7d' ? '7 Days' : '30 Days'}
            </button>
          ))}
          <input
            type="date"
            aria-label="From date"
            value={fromDate}
            onChange={(e) => {
              setPreset('custom')
              setFromDate(e.target.value)
            }}
            className="h-8 px-2 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs"
          />
          <span className="text-xs text-[var(--text-muted)]">to</span>
          <input
            type="date"
            aria-label="To date"
            value={toDate}
            onChange={(e) => {
              setPreset('custom')
              setToDate(e.target.value)
            }}
            className="h-8 px-2 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs"
          />
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <select
            aria-label="Filter analytics by department"
            value={departmentId}
            onChange={(e) => setDepartmentId(e.target.value)}
            className="h-8 px-2.5 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs"
          >
            <option value="">All Departments</option>
            {departments.map((d) => (
              <option key={d.departmentId} value={d.departmentId}>
                {d.code} — {d.name}
              </option>
            ))}
          </select>

          <select
            aria-label="Filter analytics by location"
            value={locationId}
            onChange={(e) => setLocationId(e.target.value)}
            className="h-8 px-2.5 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs"
          >
            <option value="">All Locations</option>
            {locations.map((l) => (
              <option key={l.locationId} value={l.locationId}>
                {l.code} — {l.name}
              </option>
            ))}
          </select>
        </div>
      </section>

      {/* KPIs */}
      <section className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-6 gap-3">
        {loading && !summary
          ? Array.from({ length: 6 }).map((_, i) => <Skeleton key={i} className="h-24" />)
          : [
              {
                label: 'Availability (Weighted)',
                val:
                  summary?.availabilityPercentage !== null && summary?.availabilityPercentage !== undefined
                    ? `${summary.availabilityPercentage.toFixed(2)}%`
                    : 'N/A',
                Icon: CheckCircle2,
                tone: 'text-emerald-500',
              },
              {
                label: 'Data Coverage',
                val: `${(summary?.dataCoveragePercentage ?? 0).toFixed(2)}%`,
                Icon: BarChart3,
                tone: 'text-cyan-500',
              },
              {
                label: 'Observed Online',
                val: formatDurationSec(summary?.onlineSeconds),
                Icon: Clock,
                tone: 'text-emerald-500',
              },
              {
                label: 'Confirmed Downtime',
                val: formatDurationSec(summary?.offlineSeconds),
                Icon: PowerOff,
                tone: 'text-slate-400',
              },
              {
                label: 'Sleeping / Hibernating',
                val: formatDurationSec((summary?.sleepingSeconds ?? 0) + (summary?.hibernatingSeconds ?? 0)),
                Icon: Moon,
                tone: 'text-violet-500',
              },
              {
                label: 'Unknown Telemetry',
                val: formatDurationSec(summary?.unknownSeconds),
                Icon: HelpCircle,
                tone: 'text-amber-500',
              },
            ].map((item) => (
              <div key={item.label} className="surface-panel rounded-xl p-3.5">
                <div className="flex items-center justify-between gap-1 text-xs text-[var(--text-secondary)] mb-2">
                  <span className="truncate">{item.label}</span>
                  <item.Icon className={cn('h-4 w-4 shrink-0', item.tone)} aria-hidden="true" />
                </div>
                <div className="text-lg font-bold font-mono-tech tabular-nums text-[var(--text-primary)]">
                  {item.val}
                </div>
              </div>
            ))}
      </section>

      {/* Charts */}
      <section className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        <div className="surface-panel rounded-xl p-4">
          <h2 className="text-sm font-semibold mb-1">Availability &amp; Telemetry Coverage Trend</h2>
          <p className="text-xs text-[var(--text-secondary)] mb-2">
            Availability = Online / (Online + Confirmed Offline). Unknown periods are excluded from denominator.
          </p>
          <EChartBox option={availabilityTrendOption} height={260} ariaLabel="Daily availability and coverage trend chart" />
        </div>

        <div className="surface-panel rounded-xl p-4">
          <h2 className="text-sm font-semibold mb-1">Daily Duration Breakdown (Hours)</h2>
          <p className="text-xs text-[var(--text-secondary)] mb-2">
            Observed Online, Sleeping, Confirmed Offline, and Unknown hours per UTC day
          </p>
          <EChartBox option={durationTrendOption} height={260} ariaLabel="Daily duration breakdown stacked bar chart" />
        </div>
      </section>

      {/* Interactive Calendar Heatmap */}
      <section className="surface-panel rounded-xl p-4 space-y-3">
        <div className="flex items-center justify-between flex-wrap gap-2">
          <div className="flex items-center gap-2">
            <Calendar className="h-4 w-4 text-cyan-500" aria-hidden="true" />
            <h2 className="text-sm font-semibold">Daily Availability Heatmap</h2>
          </div>
          <div className="flex items-center gap-3 text-[11px] text-[var(--text-secondary)]">
            <span className="flex items-center gap-1"><span className="h-2.5 w-2.5 rounded-xs bg-emerald-500" /> ≥95%</span>
            <span className="flex items-center gap-1"><span className="h-2.5 w-2.5 rounded-xs bg-cyan-500" /> 75–94%</span>
            <span className="flex items-center gap-1"><span className="h-2.5 w-2.5 rounded-xs bg-amber-500" /> &lt;75%</span>
            <span className="flex items-center gap-1"><span className="h-2.5 w-2.5 rounded-xs bg-slate-600/50" /> Insufficient Data</span>
          </div>
        </div>

        {trends.length === 0 ? (
          <p className="text-xs text-[var(--text-muted)] py-6 text-center">
            No daily aggregates recorded for this date range yet.
          </p>
        ) : (
          <div className="flex flex-wrap gap-1.5">
            {trends.map((t) => {
              const av = t.availabilityPercentage
              const cellColor =
                av === null || t.dataCoveragePercentage < 1
                  ? 'bg-slate-600/40 text-slate-300'
                  : av >= 95
                    ? 'bg-emerald-500/80 text-slate-950'
                    : av >= 75
                      ? 'bg-cyan-500/80 text-slate-950'
                      : 'bg-amber-500/85 text-slate-950'
              return (
                <button
                  key={t.date}
                  type="button"
                  onClick={() => setSelectedDay(t)}
                  title={`${t.date}: Availability ${av !== null ? av + '%' : 'N/A'} | Coverage ${t.dataCoveragePercentage}%`}
                  className={cn(
                    'h-9 px-2.5 rounded-lg text-[11px] font-mono-tech tabular-nums cursor-pointer transition-transform hover:scale-105',
                    cellColor,
                    selectedDay?.date === t.date && 'ring-2 ring-cyan-400',
                  )}
                >
                  {t.date.slice(5)}
                </button>
              )
            })}
          </div>
        )}

        {selectedDay && (
          <div className="rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] px-3 py-2 text-xs flex flex-wrap justify-between gap-2">
            <span className="font-mono-tech font-semibold">{selectedDay.date}</span>
            <span className="font-mono-tech tabular-nums text-[var(--text-secondary)]">
              Avail: {selectedDay.availabilityPercentage !== null ? `${selectedDay.availabilityPercentage}%` : 'N/A'} ·
              Coverage: {selectedDay.dataCoveragePercentage}% ·
              Online: {formatDurationSec(selectedDay.onlineSeconds)} ·
              Unknown: {formatDurationSec(selectedDay.unknownSeconds)}
            </span>
          </div>
        )}
      </section>

      {/* Department Comparison Table */}
      <section className="surface-panel rounded-xl overflow-hidden">
        <div className="px-4 py-3 border-b border-[var(--border-subtle)]">
          <h2 className="text-sm font-semibold">Department Availability Comparison</h2>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="bg-[var(--bg-elevated)] border-b border-[var(--border-subtle)] text-[var(--text-secondary)]">
              <tr>
                <th className="py-2.5 px-4">Department</th>
                <th className="py-2.5 px-3">PCs</th>
                <th className="py-2.5 px-3">Availability</th>
                <th className="py-2.5 px-3">Coverage</th>
                <th className="py-2.5 px-3">Online</th>
                <th className="py-2.5 px-3">Downtime</th>
                <th className="py-2.5 px-3">After-Hours</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-[var(--border-subtle)]">
              {deptRows.length === 0 ? (
                <tr><td colSpan={7} className="py-8 text-center text-[var(--text-muted)]">No department analytics available.</td></tr>
              ) : deptRows.map((d) => (
                <tr key={d.groupId}>
                  <td className="py-2.5 px-4 font-medium">{d.groupCode} — {d.groupName}</td>
                  <td className="py-2.5 px-3 font-mono-tech tabular-nums">{d.pcCount}</td>
                  <td className="py-2.5 px-3 font-mono-tech tabular-nums">
                    {d.availabilityPercentage !== null ? `${d.availabilityPercentage}%` : 'N/A'}
                  </td>
                  <td className="py-2.5 px-3 font-mono-tech tabular-nums">{d.dataCoveragePercentage}%</td>
                  <td className="py-2.5 px-3 font-mono-tech tabular-nums">{formatDurationSec(d.onlineSeconds)}</td>
                  <td className="py-2.5 px-3 font-mono-tech tabular-nums">{formatDurationSec(d.offlineSeconds)}</td>
                  <td className="py-2.5 px-3 font-mono-tech tabular-nums">{formatDurationSec(d.afterHoursOnlineSeconds)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </div>
  )
}

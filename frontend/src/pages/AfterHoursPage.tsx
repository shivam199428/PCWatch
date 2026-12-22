import { useCallback, useEffect, useMemo, useState } from 'react'
import type { EChartsOption } from 'echarts'
import { CalendarDays, Clock, Monitor, MoonStar } from 'lucide-react'
import { api, ApiError } from '@/lib/api'
import { useTheme } from '@/lib/theme'
import { formatDurationSec } from '@/lib/utils'
import type { AfterHoursSummaryDto, DepartmentDto, LocationDto } from '@/types/pcwatch'
import { EChartBox } from '@/components/charts/EChartBox'
import { useToast } from '@/components/ui/Toast'

interface AfterHoursPageProps {
  departments: DepartmentDto[]
  locations: LocationDto[]
  onSelectPc: (pcId: string) => void
}

function isoDateDaysAgo(days: number): string {
  const d = new Date()
  d.setUTCDate(d.getUTCDate() - days)
  return d.toISOString().slice(0, 10)
}

export function AfterHoursPage({ departments, locations, onSelectPc }: AfterHoursPageProps) {
  const { resolved } = useTheme()
  const { pushToast } = useToast()

  const [fromDate, setFromDate] = useState(() => isoDateDaysAgo(29))
  const [toDate, setToDate] = useState(() => isoDateDaysAgo(0))
  const [departmentId, setDepartmentId] = useState('')
  const [locationId, setLocationId] = useState('')
  const [data, setData] = useState<AfterHoursSummaryDto | null>(null)

  const load = useCallback(
    async (signal?: AbortSignal) => {
      try {
        const res = await api.getAfterHoursSummary(
          {
            from: fromDate,
            to: toDate,
            departmentId: departmentId || undefined,
            locationId: locationId || undefined,
            limit: 25,
          },
          signal,
        )
        if (!signal?.aborted) setData(res)
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') return
        pushToast('After-Hours Load Error', err instanceof ApiError ? err.detail : undefined, 'error')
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

  const trendOption = useMemo<EChartsOption>(
    () => ({
      tooltip: { trigger: 'axis', confine: true },
      grid: { left: 10, right: 16, top: 28, bottom: 24, containLabel: true },
      xAxis: {
        type: 'category',
        data: (data?.dailyTrends ?? []).map((t) => t.date),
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
          name: 'Endpoints Online After Hours (hrs)',
          type: 'bar',
          barMaxWidth: 24,
          itemStyle: { color: '#f59e0b', borderRadius: [4, 4, 0, 0] },
          data: (data?.dailyTrends ?? []).map((t) => Number((t.afterHoursOnlineSeconds / 3600).toFixed(2))),
        },
      ],
    }),
    [data, gridBorder, textColor],
  )

  return (
    <div className="space-y-6">
      <section className="surface-panel rounded-xl p-3.5 flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-sm font-semibold">After-Hours Endpoint Activity</h2>
          <p className="text-xs text-[var(--text-secondary)]">
            Infrastructure power-on duration outside assigned working schedules (unknown intervals excluded)
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <input
            type="date"
            aria-label="From date"
            value={fromDate}
            onChange={(e) => setFromDate(e.target.value)}
            className="h-8 px-2 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs"
          />
          <input
            type="date"
            aria-label="To date"
            value={toDate}
            onChange={(e) => setToDate(e.target.value)}
            className="h-8 px-2 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs"
          />
          <select
            aria-label="Filter by Department"
            value={departmentId}
            onChange={(e) => setDepartmentId(e.target.value)}
            className="h-8 px-2.5 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs"
          >
            <option value="">All Departments</option>
            {departments.map((d) => (
              <option key={d.departmentId} value={d.departmentId}>
                {d.code}
              </option>
            ))}
          </select>
          <select
            aria-label="Filter by Location"
            value={locationId}
            onChange={(e) => setLocationId(e.target.value)}
            className="h-8 px-2.5 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs"
          >
            <option value="">All Locations</option>
            {locations.map((l) => (
              <option key={l.locationId} value={l.locationId}>
                {l.code}
              </option>
            ))}
          </select>
        </div>
      </section>

      <section className="grid grid-cols-2 lg:grid-cols-4 gap-3">
        {[
          { label: 'PCs Observed After Hours', val: String(data?.pcsObservedAfterHours ?? 0), Icon: Monitor },
          { label: 'Total After-Hours Online', val: formatDurationSec(data?.totalAfterHoursOnlineSeconds), Icon: MoonStar },
          { label: 'Weekend Online Duration', val: formatDurationSec(data?.weekendOnlineSeconds), Icon: CalendarDays },
          { label: 'Holiday Online Duration', val: formatDurationSec(data?.holidayOnlineSeconds), Icon: Clock },
        ].map((k) => (
          <div key={k.label} className="surface-panel rounded-xl p-3.5">
            <div className="flex items-center justify-between text-xs text-[var(--text-secondary)] mb-2">
              <span>{k.label}</span>
              <k.Icon className="h-4 w-4 text-amber-500" aria-hidden="true" />
            </div>
            <div className="text-xl font-bold font-mono-tech tabular-nums">{k.val}</div>
          </div>
        ))}
      </section>

      <section className="surface-panel rounded-xl p-4">
        <h3 className="text-sm font-semibold mb-2">Daily After-Hours Online Trend</h3>
        <EChartBox option={trendOption} height={240} ariaLabel="Daily after-hours online duration chart" />
      </section>

      <section className="surface-panel rounded-xl overflow-hidden">
        <div className="px-4 py-3 border-b border-[var(--border-subtle)]">
          <h3 className="text-sm font-semibold">Endpoints with Highest After-Hours Online Duration</h3>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="bg-[var(--bg-elevated)] border-b border-[var(--border-subtle)] text-[var(--text-secondary)]">
              <tr>
                <th className="py-2.5 px-4">Hostname</th>
                <th className="py-2.5 px-3">Asset #</th>
                <th className="py-2.5 px-3">Department</th>
                <th className="py-2.5 px-3">After-Hours Online</th>
                <th className="py-2.5 px-3">Weekend Online</th>
                <th className="py-2.5 px-3">Holiday Online</th>
                <th className="py-2.5 px-3">Observed Sessions</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-[var(--border-subtle)]">
              {(data?.topPcs ?? []).length === 0 ? (
                <tr><td colSpan={7} className="py-8 text-center text-[var(--text-muted)]">No after-hours endpoint activity recorded.</td></tr>
              ) : (data?.topPcs ?? []).map((pc) => (
                <tr
                  key={pc.pcId}
                  onClick={() => onSelectPc(pc.pcId)}
                  className="hover:bg-[var(--bg-elevated)]/70 cursor-pointer"
                >
                  <td className="py-2.5 px-4 font-medium text-[var(--text-primary)]">{pc.hostname || 'Unnamed PC'}</td>
                  <td className="py-2.5 px-3 font-mono-tech">{pc.assetNumber || '—'}</td>
                  <td className="py-2.5 px-3">{pc.departmentCode || '—'}</td>
                  <td className="py-2.5 px-3 font-mono-tech tabular-nums text-amber-500 font-semibold">
                    {formatDurationSec(pc.afterHoursOnlineSeconds)}
                  </td>
                  <td className="py-2.5 px-3 font-mono-tech tabular-nums">{formatDurationSec(pc.weekendOnlineSeconds)}</td>
                  <td className="py-2.5 px-3 font-mono-tech tabular-nums">{formatDurationSec(pc.holidayOnlineSeconds)}</td>
                  <td className="py-2.5 px-3 font-mono-tech tabular-nums">{formatDurationSec(pc.observedSessionSeconds)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </div>
  )
}

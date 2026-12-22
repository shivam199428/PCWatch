import React, { useCallback, useEffect, useState } from 'react'
import { Calendar, Play, Plus, Trash2 } from 'lucide-react'
import { api, ApiError } from '@/lib/api'
import { useAuth } from '@/lib/auth'
import type {
  AggregationJobLogDto,
  DepartmentDto,
  HolidayDto,
  LocationDto,
  OfficeScheduleDto,
} from '@/types/pcwatch'
import { Button } from '@/components/ui/Button'
import { useToast } from '@/components/ui/Toast'

interface SchedulesPageProps {
  departments: DepartmentDto[]
  locations: LocationDto[]
}

export function SchedulesPage({ departments, locations }: SchedulesPageProps) {
  const { hasPermission } = useAuth()
  const { pushToast } = useToast()
  const canManage = hasPermission('PERM_MANAGE_SCHEDULES')

  const [schedules, setSchedules] = useState<OfficeScheduleDto[]>([])
  const [holidays, setHolidays] = useState<HolidayDto[]>([])
  const [jobs, setJobs] = useState<AggregationJobLogDto[]>([])

  const [schedName, setSchedName] = useState('')
  const [schedTz, setSchedTz] = useState('Asia/Kolkata')
  const [schedStart, setSchedStart] = useState('09:00')
  const [schedEnd, setSchedEnd] = useState('18:00')
  const [schedDept, setSchedDept] = useState('')
  const [schedLoc, setSchedLoc] = useState('')

  const [holName, setHolName] = useState('')
  const [holDate, setHolDate] = useState(() => new Date().toISOString().slice(0, 10))
  const [runningAgg, setRunningAgg] = useState(false)

  const loadAll = useCallback(async (signal?: AbortSignal) => {
    try {
      const [sRes, hRes, jRes] = await Promise.all([
        api.listSchedules(signal),
        api.listHolidays(signal),
        api.listAggregationJobs(20, signal),
      ])
      if (signal?.aborted) return
      setSchedules(sRes)
      setHolidays(hRes)
      setJobs(jRes)
    } catch (err) {
      if (err instanceof DOMException && err.name === 'AbortError') return
      pushToast('Failed to load schedules', err instanceof ApiError ? err.detail : undefined, 'error')
    }
  }, [pushToast])

  useEffect(() => {
    const controller = new AbortController()
    loadAll(controller.signal)
    return () => controller.abort()
  }, [loadAll])

  const handleCreateSchedule = async (e: React.FormEvent) => {
    e.preventDefault()
    try {
      await api.createSchedule({
        name: schedName,
        departmentId: schedDept || null,
        locationId: schedLoc || null,
        timezone: schedTz,
        workingDays: [1, 2, 3, 4, 5],
        startTime: `${schedStart}:00`,
        endTime: `${schedEnd}:00`,
        effectiveFrom: new Date().toISOString().slice(0, 10),
      })
      setSchedName('')
      pushToast('Working Schedule Created', undefined, 'success')
      loadAll()
    } catch (err) {
      pushToast('Schedule Error', err instanceof ApiError ? err.detail : undefined, 'error')
    }
  }

  const handleCreateHoliday = async (e: React.FormEvent) => {
    e.preventDefault()
    try {
      await api.createHoliday({ name: holName, holidayDate: holDate })
      setHolName('')
      pushToast('Holiday Added', undefined, 'success')
      loadAll()
    } catch (err) {
      pushToast('Holiday Error', err instanceof ApiError ? err.detail : undefined, 'error')
    }
  }

  const handleRunAggregation = async () => {
    setRunningAgg(true)
    try {
      const res = await api.triggerAggregation(new Date().toISOString().slice(0, 10))
      pushToast('Aggregation Complete', `Aggregated UTC date ${res.targetDate}`, 'success')
      loadAll()
    } catch (err) {
      pushToast('Aggregation Failed', err instanceof ApiError ? err.detail : undefined, 'error')
    } finally {
      setRunningAgg(false)
    }
  }

  return (
    <div className="space-y-6">
      {/* Working Schedules */}
      <section className="surface-panel rounded-xl p-4 space-y-4">
        <div className="flex items-center justify-between flex-wrap gap-2">
          <div>
            <h2 className="text-sm font-semibold">Working Schedules</h2>
            <p className="text-xs text-[var(--text-secondary)]">
              Precedence: Department + Location → Department → Location → Global Default
            </p>
          </div>
          {canManage && (
            <Button variant="secondary" size="sm" onClick={handleRunAggregation} loading={runningAgg}>
              <Play className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Run Today&apos;s Aggregation</span>
            </Button>
          )}
        </div>

        {canManage && (
          <form onSubmit={handleCreateSchedule} className="grid grid-cols-1 sm:grid-cols-6 gap-2 text-xs">
            <input
              required
              value={schedName}
              onChange={(e) => setSchedName(e.target.value)}
              placeholder="Schedule name"
              className="h-9 px-3 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] sm:col-span-2"
            />
            <select
              value={schedTz}
              onChange={(e) => setSchedTz(e.target.value)}
              aria-label="Timezone"
              className="h-9 px-2 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)]"
            >
              <option value="Asia/Kolkata">Asia/Kolkata</option>
              <option value="UTC">UTC</option>
              <option value="America/New_York">America/New_York</option>
              <option value="Europe/London">Europe/London</option>
            </select>
            <div className="flex items-center gap-1">
              <input type="time" value={schedStart} onChange={(e) => setSchedStart(e.target.value)} className="h-9 px-2 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] w-full" />
              <input type="time" value={schedEnd} onChange={(e) => setSchedEnd(e.target.value)} className="h-9 px-2 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] w-full" />
            </div>
            <select value={schedDept} onChange={(e) => setSchedDept(e.target.value)} aria-label="Department scope" className="h-9 px-2 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)]">
              <option value="">Global Dept</option>
              {departments.map((d) => <option key={d.departmentId} value={d.departmentId}>{d.code}</option>)}
            </select>
            <div className="flex gap-2">
              <select value={schedLoc} onChange={(e) => setSchedLoc(e.target.value)} aria-label="Location scope" className="h-9 px-2 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] flex-1">
                <option value="">All Locs</option>
                {locations.map((l) => <option key={l.locationId} value={l.locationId}>{l.code}</option>)}
              </select>
              <Button type="submit" variant="primary" size="sm">
                <Plus className="h-3.5 w-3.5" aria-hidden="true" />
              </Button>
            </div>
          </form>
        )}

        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="bg-[var(--bg-elevated)] border-b border-[var(--border-subtle)]">
              <tr>
                <th className="py-2 px-3">Name</th>
                <th className="py-2 px-3">Scope</th>
                <th className="py-2 px-3">Timezone</th>
                <th className="py-2 px-3">Window</th>
                <th className="py-2 px-3">Effective From</th>
                {canManage && <th className="py-2 px-3 text-right">Action</th>}
              </tr>
            </thead>
            <tbody className="divide-y divide-[var(--border-subtle)]">
              {schedules.map((s) => (
                <tr key={s.scheduleId}>
                  <td className="py-2 px-3 font-medium">{s.name}</td>
                  <td className="py-2 px-3">{s.departmentCode || 'Global'} / {s.locationCode || 'All'}</td>
                  <td className="py-2 px-3 font-mono-tech">{s.timezone}</td>
                  <td className="py-2 px-3 font-mono-tech">{s.startTime} – {s.endTime}</td>
                  <td className="py-2 px-3 font-mono-tech">{s.effectiveFrom}</td>
                  {canManage && (
                    <td className="py-2 px-3 text-right">
                      <button
                        type="button"
                        onClick={() => api.deleteSchedule(s.scheduleId).then(() => loadAll())}
                        aria-label={`Delete ${s.name}`}
                        className="text-rose-500 hover:text-rose-400 p-1 cursor-pointer"
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                      </button>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>

      {/* Holidays & Aggregation Job Logs */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        <section className="surface-panel rounded-xl p-4 space-y-3">
          <div className="flex items-center gap-2">
            <Calendar className="h-4 w-4 text-cyan-500" aria-hidden="true" />
            <h3 className="text-sm font-semibold">Holidays</h3>
          </div>
          {canManage && (
            <form onSubmit={handleCreateHoliday} className="flex gap-2 text-xs">
              <input
                required
                value={holName}
                onChange={(e) => setHolName(e.target.value)}
                placeholder="Holiday name"
                className="h-9 px-3 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] flex-1"
              />
              <input
                type="date"
                value={holDate}
                onChange={(e) => setHolDate(e.target.value)}
                className="h-9 px-2 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)]"
              />
              <Button type="submit" variant="primary" size="sm">Add</Button>
            </form>
          )}
          <div className="divide-y divide-[var(--border-subtle)] text-xs">
            {holidays.length === 0 ? (
              <p className="py-6 text-center text-[var(--text-muted)]">No holidays configured.</p>
            ) : holidays.map((h) => (
              <div key={h.holidayId} className="py-2 flex items-center justify-between">
                <div>
                  <span className="font-medium">{h.name}</span>
                  <span className="ml-2 font-mono-tech text-[var(--text-muted)]">{h.holidayDate}</span>
                </div>
                {canManage && (
                  <button
                    type="button"
                    onClick={() => api.deleteHoliday(h.holidayId).then(() => loadAll())}
                    aria-label={`Delete ${h.name}`}
                    className="text-rose-500 p-1 cursor-pointer"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                )}
              </div>
            ))}
          </div>
        </section>

        <section className="surface-panel rounded-xl p-4 space-y-3">
          <h3 className="text-sm font-semibold">Daily Aggregation Job Log</h3>
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead className="bg-[var(--bg-elevated)] border-b border-[var(--border-subtle)]">
                <tr>
                  <th className="py-2 px-2">Job</th>
                  <th className="py-2 px-2">UTC Date</th>
                  <th className="py-2 px-2">Status</th>
                  <th className="py-2 px-2">PCs</th>
                  <th className="py-2 px-2">Duration</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-[var(--border-subtle)]">
                {jobs.length === 0 ? (
                  <tr><td colSpan={5} className="py-6 text-center text-[var(--text-muted)]">No aggregation jobs recorded yet.</td></tr>
                ) : jobs.map((j) => (
                  <tr key={j.jobLogId}>
                    <td className="py-2 px-2 font-mono-tech">{j.jobType}</td>
                    <td className="py-2 px-2 font-mono-tech">{j.targetDate}</td>
                    <td className="py-2 px-2">{j.status}</td>
                    <td className="py-2 px-2 font-mono-tech tabular-nums">{j.pcsProcessed}</td>
                    <td className="py-2 px-2 font-mono-tech tabular-nums">{j.durationMs} ms</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      </div>
    </div>
  )
}

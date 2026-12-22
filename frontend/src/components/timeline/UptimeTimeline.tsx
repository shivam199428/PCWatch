import { useMemo, useState } from 'react'
import { motion } from 'motion/react'
import { Info } from 'lucide-react'
import type {
  HeartbeatHistoryDto,
  PcStatusRow,
  PingHistoryEntry,
  SessionHistoryRow,
} from '@/types/pcwatch'
import { cn, formatDurationSec, formatTimestamp } from '@/lib/utils'

export type TimelineWindow = '24h' | '7d' | '30d'
type SegmentState = 'ONLINE' | 'SLEEPING' | 'OFFLINE' | 'UNREACHABLE' | 'UNKNOWN'

interface TimelineSegment {
  id: string
  state: SegmentState
  startMs: number
  endMs: number
  widthPct: number
  source: string
}

const STATE_STYLES: Record<SegmentState, { label: string; bar: string; badge: string }> = {
  ONLINE: {
    label: 'Online',
    bar: 'bg-emerald-500 hover:bg-emerald-400',
    badge: 'text-emerald-600 dark:text-emerald-400',
  },
  SLEEPING: {
    label: 'Sleeping',
    bar: 'bg-violet-500 hover:bg-violet-400',
    badge: 'text-violet-600 dark:text-violet-400',
  },
  OFFLINE: {
    label: 'Offline (Confirmed)',
    bar: 'bg-slate-500 hover:bg-slate-400',
    badge: 'text-slate-600 dark:text-slate-300',
  },
  UNREACHABLE: {
    label: 'Unreachable',
    bar: 'bg-rose-500 hover:bg-rose-400',
    badge: 'text-rose-600 dark:text-rose-400',
  },
  UNKNOWN: {
    label: 'Unknown / No Telemetry',
    bar: 'bg-slate-300/60 dark:bg-slate-700/60 hover:bg-slate-400/70',
    badge: 'text-[var(--text-muted)]',
  },
}

interface UptimeTimelineProps {
  status: PcStatusRow | null
  sessions: SessionHistoryRow[]
  heartbeats: HeartbeatHistoryDto[]
  pings: PingHistoryEntry[]
  nowMs?: number
}

export function UptimeTimeline({
  status,
  sessions,
  heartbeats,
  pings,
  nowMs = Date.now(),
}: UptimeTimelineProps) {
  const [windowRange, setWindowRange] = useState<TimelineWindow>('24h')
  const [selectedId, setSelectedId] = useState<string | null>(null)

  const windowHours = windowRange === '24h' ? 24 : windowRange === '7d' ? 24 * 7 : 24 * 30
  const windowMs = windowHours * 3600 * 1000
  const windowStart = nowMs - windowMs
  const windowEnd = nowMs

  const segments = useMemo<TimelineSegment[]>(() => {
    // Build observed intervals strictly from actual backend telemetry (never fabricate missing history).
    const rawEvents: { startMs: number; endMs: number; state: SegmentState; source: string }[] = []

    for (const s of sessions) {
      const sStart = Math.max(windowStart, Date.parse(s.startedAt))
      const sEnd = Math.min(windowEnd, s.endedAt ? Date.parse(s.endedAt) : Date.parse(s.lastObservedAt))
      if (!Number.isNaN(sStart) && !Number.isNaN(sEnd) && sEnd > sStart) {
        rawEvents.push({
          startMs: sStart,
          endMs: Math.max(sStart + 60_000, sEnd),
          state: 'ONLINE',
          source: `Session (${s.activeSessionsCount} active)`,
        })
      }
      if (s.endedAt && s.endReason === 'CONFIRMED_SHUTDOWN') {
        const offStart = Date.parse(s.endedAt)
        if (offStart >= windowStart && offStart < windowEnd) {
          rawEvents.push({
            startMs: offStart,
            endMs: Math.min(windowEnd, offStart + 120_000),
            state: 'OFFLINE',
            source: 'Confirmed Shutdown',
          })
        }
      }
    }

    for (const hb of heartbeats) {
      const t = Date.parse(hb.receivedAt)
      if (!Number.isNaN(t) && t >= windowStart && t <= windowEnd) {
        rawEvents.push({
          startMs: t,
          endMs: Math.min(windowEnd, t + 90_000),
          state: 'ONLINE',
          source: `Heartbeat (uptime ${formatDurationSec(hb.uptimeSec)})`,
        })
      }
    }

    if (status?.sleepStartedAt) {
      const sleepStart = Math.max(windowStart, Date.parse(status.sleepStartedAt))
      const sleepEnd = Math.min(
        windowEnd,
        status.sleepExpiredAt ? Date.parse(status.sleepExpiredAt) : windowEnd,
      )
      if (!Number.isNaN(sleepStart) && sleepEnd > sleepStart) {
        rawEvents.push({
          startMs: sleepStart,
          endMs: sleepEnd,
          state: 'SLEEPING',
          source: 'OS Sleep/Hibernate',
        })
      }
    }

    for (const p of pings) {
      const t = Date.parse(p.probedAt)
      if (!Number.isNaN(t) && t >= windowStart && t <= windowEnd && p.networkStatus !== 'REACHABLE') {
        rawEvents.push({
          startMs: t,
          endMs: Math.min(windowEnd, t + 120_000),
          state: 'UNREACHABLE',
          source: `ICMP ${p.networkStatus}`,
        })
      }
    }

    if (rawEvents.length === 0) {
      return [
        {
          id: 'unknown-all',
          state: 'UNKNOWN',
          startMs: windowStart,
          endMs: windowEnd,
          widthPct: 100,
          source: 'No historical observations in selected window',
        },
      ]
    }

    // Discretize into 48 buckets for crisp, deterministic visualization without overlapping segments
    const bucketCount = 48
    const bucketMs = windowMs / bucketCount
    const bucketStates: { state: SegmentState; source: string }[] = []

    const priority: Record<SegmentState, number> = {
      ONLINE: 4,
      SLEEPING: 3,
      OFFLINE: 2,
      UNREACHABLE: 1,
      UNKNOWN: 0,
    }

    for (let i = 0; i < bucketCount; i++) {
      const bStart = windowStart + i * bucketMs
      const bEnd = bStart + bucketMs
      let bestState: SegmentState = 'UNKNOWN'
      let bestSource = 'No telemetry recorded'
      for (const ev of rawEvents) {
        if (ev.endMs > bStart && ev.startMs < bEnd) {
          if (priority[ev.state] > priority[bestState]) {
            bestState = ev.state
            bestSource = ev.source
          }
        }
      }
      bucketStates.push({ state: bestState, source: bestSource })
    }

    // Merge contiguous buckets with identical state
    const merged: TimelineSegment[] = []
    let curStart = 0
    for (let i = 1; i <= bucketCount; i++) {
      if (i === bucketCount || bucketStates[i].state !== bucketStates[curStart].state) {
        const startMs = windowStart + curStart * bucketMs
        const endMs = windowStart + i * bucketMs
        merged.push({
          id: `${windowRange}-${curStart}`,
          state: bucketStates[curStart].state,
          startMs,
          endMs,
          widthPct: ((i - curStart) / bucketCount) * 100,
          source: bucketStates[curStart].source,
        })
        curStart = i
      }
    }
    return merged
  }, [heartbeats, pings, sessions, status, windowEnd, windowMs, windowRange, windowStart])

  const totals = useMemo(() => {
    const map: Record<SegmentState, number> = {
      ONLINE: 0,
      SLEEPING: 0,
      OFFLINE: 0,
      UNREACHABLE: 0,
      UNKNOWN: 0,
    }
    for (const seg of segments) {
      map[seg.state] += Math.round((seg.endMs - seg.startMs) / 1000)
    }
    return map
  }, [segments])

  const activeSegment = segments.find((s) => s.id === selectedId) ?? null

  return (
    <section aria-label="PC Uptime and Availability Timeline" className="surface-panel rounded-xl p-4 space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div>
          <h3 className="text-sm font-semibold text-[var(--text-primary)]">
            Availability &amp; State Timeline
          </h3>
          <p className="text-xs text-[var(--text-secondary)]">
            Derived strictly from recorded sessions, heartbeats, power events, and ICMP probes
          </p>
        </div>

        <div className="inline-flex rounded-lg bg-[var(--bg-elevated)] p-0.5 border border-[var(--border-subtle)]" role="group" aria-label="Timeline window">
          {(['24h', '7d', '30d'] as TimelineWindow[]).map((w) => (
            <button
              key={w}
              type="button"
              onClick={() => {
                setWindowRange(w)
                setSelectedId(null)
              }}
              aria-pressed={windowRange === w}
              className={cn(
                'px-2.5 py-1 text-xs font-medium rounded-md transition-colors cursor-pointer',
                windowRange === w
                  ? 'bg-cyan-500 text-slate-950 font-semibold'
                  : 'text-[var(--text-secondary)] hover:text-[var(--text-primary)]',
              )}
            >
              {w}
            </button>
          ))}
        </div>
      </div>

      {/* Animated Filling Timeline Bar */}
      <div
        key={windowRange}
        className="h-7 w-full rounded-lg overflow-hidden flex bg-[var(--bg-elevated)] border border-[var(--border-subtle)]"
        role="list"
        aria-label={`Timeline segments for last ${windowRange}`}
      >
        {segments.map((seg, idx) => (
          <motion.button
            key={seg.id}
            type="button"
            role="listitem"
            onClick={() => setSelectedId(seg.id === selectedId ? null : seg.id)}
            initial={{ scaleX: 0 }}
            animate={{ scaleX: 1 }}
            transition={{
              duration: 0.32,
              delay: Math.min(idx * 0.015, 0.2),
              ease: [0.23, 1, 0.32, 1],
            }}
            style={{ width: `${seg.widthPct}%`, transformOrigin: 'left center' }}
            title={`${STATE_STYLES[seg.state].label}: ${formatDurationSec(Math.round((seg.endMs - seg.startMs) / 1000))}`}
            aria-label={`${STATE_STYLES[seg.state].label} from ${formatTimestamp(new Date(seg.startMs).toISOString())} to ${formatTimestamp(new Date(seg.endMs).toISOString())}`}
            className={cn(
              'h-full border-r border-black/15 last:border-r-0 cursor-pointer transition-opacity focus-visible:ring-2 focus-visible:ring-cyan-400',
              STATE_STYLES[seg.state].bar,
              selectedId && selectedId !== seg.id ? 'opacity-55' : 'opacity-100',
            )}
          />
        ))}
      </div>

      {/* Legend & Totals */}
      <div className="flex flex-wrap items-center gap-x-4 gap-y-1.5 text-xs">
        {(['ONLINE', 'SLEEPING', 'OFFLINE', 'UNREACHABLE', 'UNKNOWN'] as SegmentState[]).map((st) => (
          <div key={st} className="flex items-center gap-1.5">
            <span className={cn('h-2.5 w-2.5 rounded-xs shrink-0', STATE_STYLES[st].bar.split(' ')[0])} aria-hidden="true" />
            <span className="text-[var(--text-secondary)]">{STATE_STYLES[st].label}:</span>
            <span className="font-mono-tech tabular-nums text-[var(--text-primary)]">
              {formatDurationSec(totals[st])}
            </span>
          </div>
        ))}
      </div>

      {/* Selected Segment Detail or Honest Coverage Note */}
      {activeSegment ? (
        <div className="rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] px-3 py-2 text-xs flex flex-wrap items-center justify-between gap-2">
          <div className="space-y-0.5">
            <span className={cn('font-semibold', STATE_STYLES[activeSegment.state].badge)}>
              {STATE_STYLES[activeSegment.state].label}
            </span>
            <span className="text-[var(--text-secondary)] ml-2">({activeSegment.source})</span>
          </div>
          <div className="font-mono-tech tabular-nums text-[var(--text-secondary)]">
            {formatTimestamp(new Date(activeSegment.startMs).toISOString())} →{' '}
            {formatTimestamp(new Date(activeSegment.endMs).toISOString())} (
            {formatDurationSec(Math.round((activeSegment.endMs - activeSegment.startMs) / 1000))})
          </div>
        </div>
      ) : (
        <div className="flex items-center gap-1.5 text-[11px] text-[var(--text-muted)]">
          <Info className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          <span>
            Click or hover any segment to inspect exact timestamps. Unobserved intervals are shown as Unknown and never fabricated as Online or Offline.
          </span>
        </div>
      )}
    </section>
  )
}

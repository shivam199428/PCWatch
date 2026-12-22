import { useCallback, useEffect, useState } from 'react'
import { AnimatePresence, motion } from 'motion/react'
import { Cpu, HardDrive, MemoryStick, Power, Radio, RotateCcw, Server, X } from 'lucide-react'
import { api, ApiError } from '@/lib/api'
import { useAuth } from '@/lib/auth'
import { PowerActionModal } from '@/components/power/PowerActionModal'
import type {
  AgentSummaryDto,
  HeartbeatHistoryDto,
  PcDetailDto,
  PcStatusRow,
  PingHistoryEntry,
  PowerOperation,
  SessionHistoryRow,
} from '@/types/pcwatch'
import { cn, formatDurationSec, formatPercent, formatRelativeTime, formatTimestamp } from '@/lib/utils'
import { Button } from '@/components/ui/Button'
import { Skeleton } from '@/components/ui/Skeleton'
import {
  AgentStatusBadge,
  NetworkStatusBadge,
  OverallStatusBadge,
  PowerStateBadge,
} from '@/components/ui/StatusBadge'
import { UptimeTimeline } from '@/components/timeline/UptimeTimeline'
import { useToast } from '@/components/ui/Toast'

interface PcDetailsDrawerProps {
  pcId: string | null
  onClose: () => void
  onRefreshParent: () => void
}

type DetailTab = 'overview' | 'pings' | 'sessions' | 'heartbeats'

export function PcDetailsDrawer({ pcId, onClose, onRefreshParent }: PcDetailsDrawerProps) {
  const { hasPermission } = useAuth()
  const { pushToast } = useToast()
  const [tab, setTab] = useState<DetailTab>('overview')
  const [loading, setLoading] = useState(false)
  const [pinging, setPinging] = useState(false)
  const [powerModalOp, setPowerModalOp] = useState<PowerOperation | null>(null)
  const [detail, setDetail] = useState<PcDetailDto | null>(null)
  const [status, setStatus] = useState<PcStatusRow | null>(null)
  const [pings, setPings] = useState<PingHistoryEntry[]>([])
  const [sessions, setSessions] = useState<SessionHistoryRow[]>([])
  const [agent, setAgent] = useState<AgentSummaryDto | null>(null)
  const [heartbeats, setHeartbeats] = useState<HeartbeatHistoryDto[]>([])

  const loadAll = useCallback(async (targetId: string, signal?: AbortSignal) => {
    setLoading(true)
    try {
      const [pcRes, statusRes, pingRes, sessionRes, agentsRes] = await Promise.all([
        api.getPc(targetId, signal),
        api.getPcStatus(targetId, signal).catch(() => null),
        api.getPcPingHistory(targetId, 100, signal).catch(() => []),
        api.getPcSessions(targetId, 100, signal).catch(() => []),
        api.listAgents({ limit: 500 }, signal).catch(() => []),
      ])
      if (signal?.aborted) return
      setDetail(pcRes)
      setStatus(statusRes)
      setPings(pingRes)
      setSessions(sessionRes)

      const linkedAgent = agentsRes.find((a) => a.pcId === targetId && a.enrollmentStatus === 'ACTIVE') ?? null
      setAgent(linkedAgent)
      if (linkedAgent) {
        const hbRes = await api.getAgentHeartbeats(linkedAgent.agentId, 100, signal).catch(() => [])
        if (!signal?.aborted) setHeartbeats(hbRes)
      } else {
        setHeartbeats([])
      }
    } catch (err) {
      if (err instanceof DOMException && err.name === 'AbortError') return
      pushToast('Failed to load PC details', err instanceof ApiError ? err.detail : undefined, 'error')
    } finally {
      if (!signal?.aborted) setLoading(false)
    }
  }, [pushToast])

  useEffect(() => {
    if (!pcId) return
    setTab('overview')
    const controller = new AbortController()
    loadAll(pcId, controller.signal)
    return () => controller.abort()
  }, [pcId, loadAll])

  useEffect(() => {
    if (!pcId) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [pcId, onClose])

  const handlePingNow = async () => {
    if (!pcId) return
    setPinging(true)
    try {
      const obs = await api.pingNow(pcId)
      pushToast('ICMP Probe Complete', `${obs.targetIp ?? 'Endpoint'}: ${obs.networkStatus}`, 'success')
      await loadAll(pcId)
      onRefreshParent()
    } catch (err) {
      pushToast('ICMP Probe Failed', err instanceof ApiError ? err.detail : undefined, 'error')
    } finally {
      setPinging(false)
    }
  }

  return (
    <AnimatePresence>
      {pcId && (
        <motion.div
          initial={{ opacity: 0 }}
          animate={{ opacity: 1 }}
          exit={{ opacity: 0 }}
          transition={{ duration: 0.18 }}
          className="fixed inset-0 z-50 bg-black/55 backdrop-blur-xs flex justify-end"
          onClick={onClose}
        >
          <motion.aside
            role="dialog"
            aria-modal="true"
            aria-label={detail?.hostname ? `Details for ${detail.hostname}` : 'PC Details'}
            initial={{ x: '100%' }}
            animate={{ x: 0 }}
            exit={{ x: '100%' }}
            transition={{ duration: 0.24, ease: [0.32, 0.72, 0, 1] }}
            onClick={(e) => e.stopPropagation()}
            className="w-full max-w-3xl h-full bg-[var(--bg-surface)] border-l border-[var(--border-subtle)] flex flex-col shadow-2xl"
          >
            {/* Header */}
            <div className="px-5 py-4 border-b border-[var(--border-subtle)] flex items-center justify-between gap-3">
              <div className="flex items-center gap-3 min-w-0">
                <div className="h-9 w-9 rounded-xl bg-cyan-500/15 border border-cyan-500/30 flex items-center justify-center text-cyan-500 shrink-0">
                  <Server className="h-4 w-4" aria-hidden="true" />
                </div>
                <div className="min-w-0">
                  <div className="flex items-center gap-2 flex-wrap">
                    <h2 className="text-base font-semibold text-[var(--text-primary)] truncate">
                      {detail?.hostname || 'Loading PC...'}
                    </h2>
                    {status && <OverallStatusBadge status={status.overallStatus} />}
                  </div>
                  <p className="text-xs font-mono-tech text-[var(--text-secondary)] truncate">
                    {detail?.ipAddress || 'No IP'} · {detail?.assetNumber || 'No Asset #'}
                  </p>
                </div>
              </div>

              <div className="flex items-center gap-2">
                {detail && hasPermission('PERM_EXECUTE_RESTART') && !detail.excludedFromPowerMgmt && (
                  <Button variant="secondary" size="sm" onClick={() => setPowerModalOp('RESTART')}>
                    <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                    <span>Restart</span>
                  </Button>
                )}
                {detail && hasPermission('PERM_EXECUTE_SHUTDOWN') && !detail.excludedFromPowerMgmt && (
                  <Button variant="danger" size="sm" onClick={() => setPowerModalOp('SHUTDOWN')}>
                    <Power className="h-3.5 w-3.5" aria-hidden="true" />
                    <span>Shutdown</span>
                  </Button>
                )}
                <Button variant="secondary" size="sm" onClick={handlePingNow} loading={pinging}>
                  <Radio className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Ping Now</span>
                </Button>
                <button
                  type="button"
                  onClick={onClose}
                  aria-label="Close details panel"
                  className="p-2 rounded-lg text-[var(--text-muted)] hover:text-[var(--text-primary)] hover:bg-[var(--bg-elevated)] cursor-pointer"
                >
                  <X className="h-4 w-4" />
                </button>
              </div>
            </div>

            {/* Tabs */}
            <div className="px-5 pt-2 border-b border-[var(--border-subtle)] flex gap-1 overflow-x-auto" role="tablist">
              {(
                [
                  ['overview', 'Overview & Timeline'],
                  ['pings', `Ping History (${pings.length})`],
                  ['sessions', `Sessions (${sessions.length})`],
                  ['heartbeats', `Heartbeats (${heartbeats.length})`],
                ] as [DetailTab, string][]
              ).map(([id, label]) => (
                <button
                  key={id}
                  type="button"
                  role="tab"
                  aria-selected={tab === id}
                  onClick={() => setTab(id)}
                  className={cn(
                    'px-3 py-2 text-xs font-medium border-b-2 whitespace-nowrap cursor-pointer transition-colors',
                    tab === id
                      ? 'border-cyan-500 text-cyan-600 dark:text-cyan-400'
                      : 'border-transparent text-[var(--text-secondary)] hover:text-[var(--text-primary)]',
                  )}
                >
                  {label}
                </button>
              ))}
            </div>

            {/* Body */}
            <div className="flex-1 overflow-y-auto p-5 space-y-5">
              {loading && !detail ? (
                <div className="space-y-4">
                  <Skeleton className="h-28 w-full" />
                  <Skeleton className="h-44 w-full" />
                </div>
              ) : tab === 'overview' ? (
                <>
                  {/* Independent Observation Matrix */}
                  <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
                    <div className="surface-panel rounded-xl p-3.5 space-y-1.5">
                      <span className="text-[11px] font-medium text-[var(--text-muted)]">Agent Channel</span>
                      <div>
                        <AgentStatusBadge status={status?.agentStatus ?? 'NOT_ENROLLED'} />
                      </div>
                      <p className="text-xs text-[var(--text-secondary)] font-mono-tech tabular-nums">
                        Last HB: {formatRelativeTime(status?.lastHeartbeatAt)}
                      </p>
                      <p className="text-[11px] text-[var(--text-muted)] font-mono-tech">
                        Version: {agent?.agentVersion || '—'}
                      </p>
                    </div>

                    <div className="surface-panel rounded-xl p-3.5 space-y-1.5">
                      <span className="text-[11px] font-medium text-[var(--text-muted)]">ICMP Network Channel</span>
                      <div>
                        <NetworkStatusBadge status={status?.networkStatus ?? 'UNKNOWN'} />
                      </div>
                      <p className="text-xs text-[var(--text-secondary)] font-mono-tech tabular-nums">
                        Last Ping: {formatRelativeTime(status?.lastPingAttemptAt)}
                      </p>
                      <p className="text-[11px] text-[var(--text-muted)] font-mono-tech tabular-nums">
                        RTT: {status?.lastPingRttMs !== null && status?.lastPingRttMs !== undefined ? `${status.lastPingRttMs} ms` : '—'}
                      </p>
                    </div>

                    <div className="surface-panel rounded-xl p-3.5 space-y-1.5">
                      <span className="text-[11px] font-medium text-[var(--text-muted)]">Power &amp; Calculation</span>
                      <div>
                        <PowerStateBadge state={status?.powerState ?? 'UNKNOWN'} />
                      </div>
                      <p className="text-xs text-[var(--text-secondary)] font-mono-tech tabular-nums">
                        Uptime: {formatDurationSec(status?.lastUptimeSec)}
                      </p>
                      <p className="text-[11px] text-[var(--text-muted)] font-mono-tech tabular-nums">
                        Calc: {formatRelativeTime(status?.statusCalculatedAt)}
                      </p>
                    </div>
                  </div>

                  {/* Uptime & Availability Timeline */}
                  <UptimeTimeline
                    status={status}
                    sessions={sessions}
                    heartbeats={heartbeats}
                    pings={pings}
                  />

                  {/* System Metrics */}
                  <div className="surface-panel rounded-xl p-4 space-y-3">
                    <h3 className="text-sm font-semibold text-[var(--text-primary)]">Latest Telemetry Metrics</h3>
                    <div className="grid grid-cols-1 sm:grid-cols-3 gap-4 text-xs">
                      {[
                        { label: 'CPU', val: status?.cpuPercent, Icon: Cpu, color: 'bg-cyan-500' },
                        { label: 'Memory (RAM)', val: status?.ramPercent, Icon: MemoryStick, color: 'bg-indigo-500' },
                        { label: 'Disk', val: status?.diskPercent, Icon: HardDrive, color: 'bg-emerald-500' },
                      ].map((m) => (
                        <div key={m.label} className="space-y-1.5">
                          <div className="flex items-center justify-between">
                            <span className="flex items-center gap-1.5 text-[var(--text-secondary)]">
                              <m.Icon className="h-3.5 w-3.5" aria-hidden="true" />
                              {m.label}
                            </span>
                            <span className="font-mono-tech tabular-nums font-medium">{formatPercent(m.val)}</span>
                          </div>
                          <div className="h-2 rounded-full bg-[var(--bg-elevated)] overflow-hidden">
                            <div
                              className={cn('h-full rounded-full transition-[width] duration-300', m.color)}
                              style={{ width: `${Math.min(100, Math.max(0, m.val ?? 0))}%` }}
                            />
                          </div>
                        </div>
                      ))}
                    </div>
                  </div>

                  {/* Identity Metadata */}
                  <div className="surface-panel rounded-xl p-4">
                    <h3 className="text-sm font-semibold text-[var(--text-primary)] mb-3">Endpoint Identity</h3>
                    <dl className="grid grid-cols-1 sm:grid-cols-2 gap-x-6 gap-y-2 text-xs">
                      {[
                        ['PC ID', detail?.pcId],
                        ['Serial Number', detail?.serialNumber || '—'],
                        ['Department', detail?.departmentCode || '—'],
                        ['Location', detail?.locationCode || '—'],
                        ['MAC Address', detail?.macAddress || '—'],
                        ['Operating System', `${detail?.osFamily ?? ''} ${detail?.osName ?? ''} ${detail?.osVersion ?? ''}`.trim()],
                        ['Manufacturer / Model', `${detail?.manufacturer || '—'} / ${detail?.model || '—'}`],
                        ['Sleep Started / Expired', `${formatTimestamp(status?.sleepStartedAt)} / ${formatTimestamp(status?.sleepExpiredAt)}`],
                      ].map(([k, v]) => (
                        <div key={k} className="flex justify-between gap-2 py-1 border-b border-[var(--border-subtle)]">
                          <dt className="text-[var(--text-muted)]">{k}</dt>
                          <dd className="font-mono-tech text-[var(--text-primary)] text-right truncate">{v}</dd>
                        </div>
                      ))}
                    </dl>
                  </div>
                </>
              ) : tab === 'pings' ? (
                <div className="surface-panel rounded-xl overflow-hidden">
                  <table className="w-full text-left text-xs">
                    <thead className="bg-[var(--bg-elevated)] border-b border-[var(--border-subtle)]">
                      <tr>
                        <th className="py-2.5 px-3">Probed At</th>
                        <th className="py-2.5 px-3">Status</th>
                        <th className="py-2.5 px-3">RTT</th>
                        <th className="py-2.5 px-3">Attempts</th>
                        <th className="py-2.5 px-3">Diagnostic</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[var(--border-subtle)]">
                      {pings.length === 0 ? (
                        <tr><td colSpan={5} className="py-8 text-center text-[var(--text-muted)]">No ICMP probes recorded yet.</td></tr>
                      ) : pings.map((p) => (
                        <tr key={p.pingId}>
                          <td className="py-2 px-3 font-mono-tech tabular-nums">{formatTimestamp(p.probedAt)}</td>
                          <td className="py-2 px-3"><NetworkStatusBadge status={p.networkStatus} /></td>
                          <td className="py-2 px-3 font-mono-tech tabular-nums">{p.rttMs !== null ? `${p.rttMs} ms` : '—'}</td>
                          <td className="py-2 px-3 font-mono-tech tabular-nums">{p.attemptsMade}</td>
                          <td className="py-2 px-3 text-[var(--text-muted)]">{p.diagnosticError || '—'}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              ) : tab === 'sessions' ? (
                <div className="surface-panel rounded-xl overflow-hidden">
                  <table className="w-full text-left text-xs">
                    <thead className="bg-[var(--bg-elevated)] border-b border-[var(--border-subtle)]">
                      <tr>
                        <th className="py-2.5 px-3">State</th>
                        <th className="py-2.5 px-3">Active Count</th>
                        <th className="py-2.5 px-3">Started</th>
                        <th className="py-2.5 px-3">Last Observed</th>
                        <th className="py-2.5 px-3">Ended / Reason</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[var(--border-subtle)]">
                      {sessions.length === 0 ? (
                        <tr><td colSpan={5} className="py-8 text-center text-[var(--text-muted)]">No session history recorded yet.</td></tr>
                      ) : sessions.map((s) => (
                        <tr key={s.sessionId}>
                          <td className="py-2 px-3 font-medium">{s.sessionState}</td>
                          <td className="py-2 px-3 font-mono-tech tabular-nums">{s.activeSessionsCount}</td>
                          <td className="py-2 px-3 font-mono-tech tabular-nums">{formatTimestamp(s.startedAt)}</td>
                          <td className="py-2 px-3 font-mono-tech tabular-nums">{formatTimestamp(s.lastObservedAt)}</td>
                          <td className="py-2 px-3 font-mono-tech text-[var(--text-muted)]">
                            {s.endedAt ? `${formatTimestamp(s.endedAt)} (${s.endReason})` : 'Open'}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              ) : (
                <div className="surface-panel rounded-xl overflow-hidden">
                  <table className="w-full text-left text-xs">
                    <thead className="bg-[var(--bg-elevated)] border-b border-[var(--border-subtle)]">
                      <tr>
                        <th className="py-2.5 px-3">Received At</th>
                        <th className="py-2.5 px-3">Uptime</th>
                        <th className="py-2.5 px-3">CPU / RAM / Disk</th>
                        <th className="py-2.5 px-3">Sessions</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[var(--border-subtle)]">
                      {heartbeats.length === 0 ? (
                        <tr><td colSpan={4} className="py-8 text-center text-[var(--text-muted)]">No heartbeats recorded for this PC.</td></tr>
                      ) : heartbeats.map((hb) => (
                        <tr key={hb.heartbeatId}>
                          <td className="py-2 px-3 font-mono-tech tabular-nums">{formatTimestamp(hb.receivedAt)}</td>
                          <td className="py-2 px-3 font-mono-tech tabular-nums">{formatDurationSec(hb.uptimeSec)}</td>
                          <td className="py-2 px-3 font-mono-tech tabular-nums">
                            {formatPercent(hb.cpuPercent)} / {formatPercent(hb.ramPercent)} / {formatPercent(hb.diskPercent)}
                          </td>
                          <td className="py-2 px-3 font-mono-tech tabular-nums">{hb.activeSessionsCount}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>
          </motion.aside>
        </motion.div>
      )}
      {detail && (
        <PowerActionModal
          open={powerModalOp !== null}
          operation={powerModalOp ?? 'RESTART'}
          targets={[
            {
              pcId: detail.pcId,
              hostname: detail.hostname,
              excludedFromPowerMgmt: detail.excludedFromPowerMgmt,
            },
          ]}
          onClose={() => setPowerModalOp(null)}
          onSubmitted={() => {
            onRefreshParent()
          }}
        />
      )}
    </AnimatePresence>
  )
}

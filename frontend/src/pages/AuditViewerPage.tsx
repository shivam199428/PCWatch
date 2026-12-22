import { useCallback, useEffect, useState } from 'react'
import { AlertTriangle, CheckCircle2, Eye, Search, ShieldAlert, ShieldCheck, X } from 'lucide-react'
import { api, ApiError } from '@/lib/api'
import type {
  AuditEventDto,
  AuditPageResponse,
  AuditStream,
  StreamIntegrityReport,
} from '@/types/pcwatch'
import { formatTimestamp } from '@/lib/utils'
import { Button } from '@/components/ui/Button'
import { useToast } from '@/components/ui/Toast'

export function AuditViewerPage() {
  const { pushToast } = useToast()

  const [stream, setStream] = useState<AuditStream>('APP_AUDIT')
  const [actor, setActor] = useState('')
  const [action, setAction] = useState('')
  const [outcome, setOutcome] = useState('')
  const [search, setSearch] = useState('')
  const [page, setPage] = useState(0)

  const [data, setData] = useState<AuditPageResponse | null>(null)
  const [loading, setLoading] = useState(false)
  const [selectedEvent, setSelectedEvent] = useState<AuditEventDto | null>(null)

  const [verifying, setVerifying] = useState(false)
  const [integrityReports, setIntegrityReports] = useState<StreamIntegrityReport[] | null>(null)

  const loadEvents = useCallback(async () => {
    setLoading(true)
    try {
      const res = await api.queryAuditEvents({
        stream,
        actor: actor.trim() || undefined,
        action: action.trim() || undefined,
        outcome: outcome.trim() || undefined,
        search: search.trim() || undefined,
        page,
        size: 25,
      })
      setData(res)
    } catch (err) {
      pushToast('Failed to load audit events', err instanceof ApiError ? err.detail : undefined, 'error')
    } finally {
      setLoading(false)
    }
  }, [stream, actor, action, outcome, search, page, pushToast])

  useEffect(() => {
    loadEvents()
  }, [loadEvents])

  const handleVerifyChains = async () => {
    setVerifying(true)
    try {
      const reports = await api.verifyAuditIntegrity('ALL')
      setIntegrityReports(reports)
      const allValid = reports.every((r) => r.state === 'VALID')
      pushToast(
        allValid ? 'Audit chains verified' : 'Audit integrity alert',
        allValid ? 'Both APP_AUDIT and COMMAND_AUDIT chains are VALID.' : 'One or more audit chains failed verification.',
        allValid ? 'success' : 'error',
      )
      loadEvents()
    } catch (err) {
      pushToast('Integrity verification failed', err instanceof ApiError ? err.detail : undefined, 'error')
    } finally {
      setVerifying(false)
    }
  }

  const hasIntegrityAlert = integrityReports?.some((r) => r.state !== 'VALID') ?? false

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-xl font-bold tracking-tight text-slate-900 dark:text-white">
            Immutable Audit Viewer &amp; Chain Integrity
          </h1>
          <p className="text-xs text-slate-500 dark:text-slate-400">
            Read-only RFC 8785 JCS + SHA-256 hash-chained audit streams (APP_AUDIT &amp; COMMAND_AUDIT).
          </p>
        </div>
        <Button variant="primary" size="sm" onClick={handleVerifyChains} disabled={verifying}>
          <ShieldCheck className="h-3.5 w-3.5" />
          {verifying ? 'Verifying Chains...' : 'Verify Chain Integrity'}
        </Button>
      </div>

      {/* Integrity Status Panel */}
      <section className="surface-panel rounded-2xl p-4" aria-label="Chain Integrity Status">
        {!integrityReports ? (
          <p className="text-xs text-slate-500 dark:text-slate-400">
            Chain integrity has not been verified in this session. Click <strong>Verify Chain Integrity</strong> to recompute
            and verify every SHA-256 JCS hash from genesis.
          </p>
        ) : (
          <div className="space-y-3">
            {hasIntegrityAlert && (
              <div
                role="alert"
                className="flex items-start gap-2.5 rounded-xl border border-rose-500/40 bg-rose-500/10 p-3 text-xs text-rose-700 dark:text-rose-300"
              >
                <ShieldAlert className="mt-0.5 h-4 w-4 shrink-0" />
                <div>
                  <strong>Audit Chain Integrity Failure Detected.</strong> Preserve original database evidence immediately
                  and investigate the sequence reported below. Automated repair is disabled by security policy.
                </div>
              </div>
            )}
            <div className="grid grid-cols-1 gap-3 md:grid-cols-2">
              {integrityReports.map((r) => (
                <div
                  key={r.stream}
                  className={`rounded-xl border p-3 text-xs ${
                    r.state === 'VALID'
                      ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-900 dark:text-emerald-200'
                      : 'border-rose-500/40 bg-rose-500/10 text-rose-900 dark:text-rose-200'
                  }`}
                >
                  <div className="flex items-center justify-between font-semibold">
                    <span className="flex items-center gap-1.5">
                      {r.state === 'VALID' ? <CheckCircle2 className="h-4 w-4" /> : <AlertTriangle className="h-4 w-4" />}
                      {r.stream}
                    </span>
                    <span className="font-mono">{r.state}</span>
                  </div>
                  <p className="mt-1 text-[11px] opacity-90">{r.message}</p>
                  <p className="mt-1 font-mono text-[11px] opacity-75">
                    Verified {r.recordsVerified} / head #{r.expectedHeadSeq} · {formatTimestamp(r.verifiedAt)}
                  </p>
                </div>
              ))}
            </div>
          </div>
        )}
      </section>

      {/* Stream Tabs & Filters */}
      <section className="surface-panel rounded-2xl p-4 space-y-3" aria-label="Audit Filters">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="inline-flex rounded-xl bg-slate-100 p-1 dark:bg-slate-800">
            {(['APP_AUDIT', 'COMMAND_AUDIT'] as AuditStream[]).map((s) => (
              <button
                key={s}
                type="button"
                onClick={() => {
                  setStream(s)
                  setPage(0)
                }}
                className={`rounded-lg px-3 py-1.5 text-xs font-medium transition ${
                  stream === s
                    ? 'bg-white text-slate-900 shadow-xs dark:bg-slate-900 dark:text-white'
                    : 'text-slate-500 hover:text-slate-800 dark:text-slate-400'
                }`}
              >
                {s}
              </button>
            ))}
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <div className="relative">
              <Search className="h-3.5 w-3.5 text-slate-400 absolute left-2.5 top-1/2 -translate-y-1/2" />
              <input
                type="search"
                placeholder="Search actor, action, target..."
                value={search}
                onChange={(e) => {
                  setSearch(e.target.value)
                  setPage(0)
                }}
                className="rounded-lg border border-slate-200 bg-white pl-8 pr-2.5 py-1.5 text-xs dark:border-slate-700 dark:bg-slate-950"
              />
            </div>
            <input
              type="text"
              placeholder="Actor"
              value={actor}
              onChange={(e) => {
                setActor(e.target.value)
                setPage(0)
              }}
              className="w-28 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs dark:border-slate-700 dark:bg-slate-950"
            />
            <input
              type="text"
              placeholder="Action"
              value={action}
              onChange={(e) => {
                setAction(e.target.value)
                setPage(0)
              }}
              className="w-32 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs dark:border-slate-700 dark:bg-slate-950"
            />
            <input
              type="text"
              placeholder="Outcome"
              value={outcome}
              onChange={(e) => {
                setOutcome(e.target.value)
                setPage(0)
              }}
              className="w-28 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs dark:border-slate-700 dark:bg-slate-950"
            />
          </div>
        </div>

        {/* Events Table */}
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead>
              <tr className="border-b border-slate-200 text-slate-500 dark:border-slate-800 dark:text-slate-400">
                <th className="py-2 pr-3 font-medium">Seq</th>
                <th className="py-2 pr-3 font-medium">Timestamp (UTC)</th>
                <th className="py-2 pr-3 font-medium">Actor</th>
                <th className="py-2 pr-3 font-medium">Action</th>
                <th className="py-2 pr-3 font-medium">Resource</th>
                <th className="py-2 pr-3 font-medium">Outcome</th>
                <th className="py-2 text-right font-medium">Inspect</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100 dark:divide-slate-800/70">
              {data?.items.map((ev) => (
                <tr key={ev.auditId} className="hover:bg-slate-50 dark:hover:bg-slate-800/40">
                  <td className="py-2 pr-3 font-mono text-slate-500">#{ev.chainSeq}</td>
                  <td className="py-2 pr-3 font-mono whitespace-nowrap">{formatTimestamp(ev.occurredAt)}</td>
                  <td className="py-2 pr-3">{ev.actorName || ev.actorId}</td>
                  <td className="py-2 pr-3 font-mono">{ev.action}</td>
                  <td className="py-2 pr-3 text-slate-500">
                    {ev.resourceType ? `${ev.resourceType}: ${ev.resourceId ?? '—'}` : '—'}
                  </td>
                  <td className="py-2 pr-3 font-medium">{ev.outcome}</td>
                  <td className="py-2 text-right">
                    <button
                      type="button"
                      onClick={() => setSelectedEvent(ev)}
                      className="inline-flex items-center gap-1 text-sky-600 hover:underline dark:text-sky-400"
                    >
                      <Eye className="h-3.5 w-3.5" /> Details
                    </button>
                  </td>
                </tr>
              ))}
              {!loading && (!data || data.items.length === 0) && (
                <tr>
                  <td colSpan={7} className="py-8 text-center text-slate-500">
                    No audit events match your filters.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>

        {/* Pagination */}
        {data && (
          <div className="flex items-center justify-between pt-2 text-xs text-slate-500">
            <span>
              Total: {data.totalElements} event(s) · Page {data.page + 1} / {Math.max(1, data.totalPages)}
            </span>
            <div className="flex gap-2">
              <Button size="sm" variant="secondary" disabled={page <= 0} onClick={() => setPage((p) => p - 1)}>
                Previous
              </Button>
              <Button
                size="sm"
                variant="secondary"
                disabled={page + 1 >= data.totalPages}
                onClick={() => setPage((p) => p + 1)}
              >
                Next
              </Button>
            </div>
          </div>
        )}
      </section>

      {/* Read-only Event Detail Drawer */}
      {selectedEvent && (
        <div
          role="dialog"
          aria-modal="true"
          aria-label="Audit Event Details"
          className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/60 p-4"
        >
          <div className="w-full max-w-xl rounded-2xl border border-slate-200 bg-white p-5 shadow-2xl dark:border-slate-800 dark:bg-slate-900">
            <div className="flex items-center justify-between border-b border-slate-200 pb-3 dark:border-slate-800">
              <h3 className="text-sm font-semibold text-slate-900 dark:text-white">
                {selectedEvent.stream} Event #{selectedEvent.chainSeq}
              </h3>
              <button onClick={() => setSelectedEvent(null)} aria-label="Close event details">
                <X className="h-4 w-4 text-slate-400" />
              </button>
            </div>
            <div className="mt-3 space-y-2 text-xs">
              <p><strong>Description:</strong> {selectedEvent.description}</p>
              <p><strong>Timestamp:</strong> {formatTimestamp(selectedEvent.occurredAt)}</p>
              <p><strong>Actor:</strong> {selectedEvent.actorName || selectedEvent.actorId} ({selectedEvent.actorType})</p>
              <p><strong>Source IP:</strong> {selectedEvent.sourceIp || '—'}</p>
              <p className="font-mono break-all"><strong>Prev Hash:</strong> {selectedEvent.prevHash}</p>
              <p className="font-mono break-all"><strong>Record Hash:</strong> {selectedEvent.recordHash}</p>
              {selectedEvent.detailsJson && (
                <div>
                  <strong>Sanitized Details:</strong>
                  <pre className="mt-1 max-h-48 overflow-auto rounded-xl bg-slate-100 p-2.5 font-mono text-[11px] dark:bg-slate-950">
                    {selectedEvent.detailsJson}
                  </pre>
                </div>
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  )
}

import { useCallback, useEffect, useState } from 'react'
import {
  Ban,
  FileCheck2,
  HelpCircle,
  Key,
  Power,
  RefreshCw,
  RotateCw,
  ShieldCheck,
  XCircle,
} from 'lucide-react'
import { api, ApiError } from '@/lib/api'
import { useAuth } from '@/lib/auth'
import type {
  CommandAuditEntry,
  CommandBatchSummaryDto,
  CommandStatus,
  CommandSummaryDto,
  MaintenanceWindowDto,
  SigningKeyDto,
} from '@/types/pcwatch'
import { formatRelativeTime, formatTimestamp } from '@/lib/utils'
import { Button } from '@/components/ui/Button'
import { useToast } from '@/components/ui/Toast'

const CANCELLABLE_STATUSES = new Set<CommandStatus>([
  'CREATED',
  'PENDING',
  'DELIVERED',
  'ACKNOWLEDGED',
  'AUTHORIZED',
])

const STATUS_BADGE_MAP: Record<CommandStatus, string> = {
  CREATED: 'bg-slate-500/15 text-slate-600 dark:text-slate-300',
  PENDING: 'bg-sky-500/15 text-sky-600 dark:text-sky-300',
  DELIVERED: 'bg-indigo-500/15 text-indigo-600 dark:text-indigo-300',
  ACKNOWLEDGED: 'bg-cyan-500/15 text-cyan-600 dark:text-cyan-300',
  AUTHORIZED: 'bg-violet-500/15 text-violet-600 dark:text-violet-300',
  EXECUTING: 'bg-amber-500/15 text-amber-600 dark:text-amber-300',
  SUCCESS: 'bg-emerald-500/15 text-emerald-600 dark:text-emerald-300',
  FAILED: 'bg-rose-500/15 text-rose-600 dark:text-rose-300',
  EXPIRED: 'bg-slate-500/15 text-slate-500 dark:text-slate-400',
  CANCELLED: 'bg-slate-500/15 text-slate-500 dark:text-slate-400',
  OUTCOME_UNKNOWN: 'bg-orange-500/20 text-orange-700 dark:text-orange-300 border border-orange-500/40',
}

export function PowerCommandsPage() {
  const { user, hasPermission } = useAuth()
  const { pushToast } = useToast()

  const canExecutePower =
    hasPermission('PERM_EXECUTE_SHUTDOWN') || hasPermission('PERM_EXECUTE_RESTART')
  const isSuperAdmin = user?.roles.includes('SUPER_ADMIN') ?? false

  const [batches, setBatches] = useState<CommandBatchSummaryDto[]>([])
  const [commands, setCommands] = useState<CommandSummaryDto[]>([])
  const [selectedBatchId, setSelectedBatchId] = useState<string>('')
  const [statusFilter, setStatusFilter] = useState<string>('')
  const [signingKeys, setSigningKeys] = useState<SigningKeyDto[]>([])
  const [maintenanceWindows, setMaintenanceWindows] = useState<MaintenanceWindowDto[]>([])
  const [auditEntries, setAuditEntries] = useState<CommandAuditEntry[] | null>(null)
  const [auditCommandId, setAuditCommandId] = useState<string | null>(null)
  const [loading, setLoading] = useState(false)

  const loadAll = useCallback(async () => {
    setLoading(true)
    try {
      const [bRes, cRes, mwRes] = await Promise.all([
        api.listCommandBatches(20, 0),
        api.listCommands({
          batchId: selectedBatchId || undefined,
          status: statusFilter || undefined,
          limit: 100,
        }),
        api.listMaintenanceWindows().catch(() => []),
      ])
      setBatches(bRes)
      setCommands(cRes)
      setMaintenanceWindows(mwRes)

      if (hasPermission('PERM_MANAGE_AGENTS')) {
        const kRes = await api.listSigningKeys().catch(() => [])
        setSigningKeys(kRes)
      }
    } catch (err) {
      pushToast('Failed to load remote power commands', err instanceof ApiError ? err.detail : undefined, 'error')
    } finally {
      setLoading(false)
    }
  }, [selectedBatchId, statusFilter, hasPermission, pushToast])

  useEffect(() => {
    loadAll()
  }, [loadAll])

  const handleCancelCommand = async (commandId: string) => {
    try {
      await api.cancelCommand(commandId, 'Cancelled from PCWatch console')
      pushToast('Command cancelled', commandId, 'success')
      loadAll()
    } catch (err) {
      pushToast('Failed to cancel command', err instanceof ApiError ? err.detail : undefined, 'error')
    }
  }

  const handleCancelBatch = async (batchId: string) => {
    try {
      const res = await api.cancelBatch(batchId, 'Batch cancelled from PCWatch console')
      pushToast('Batch cancelled', `${res.cancelledCount} command(s) cancelled`, 'success')
      loadAll()
    } catch (err) {
      pushToast('Failed to cancel batch', err instanceof ApiError ? err.detail : undefined, 'error')
    }
  }

  const handleRotateKey = async () => {
    try {
      const rotated = await api.rotateSigningKey()
      pushToast('Signing key rotated', `New active key: ${rotated.keyId}`, 'success')
      loadAll()
    } catch (err) {
      pushToast('Key rotation failed', err instanceof ApiError ? err.detail : undefined, 'error')
    }
  }

  const openCommandAudit = async (commandId: string) => {
    try {
      const entries = await api.getCommandAudit(commandId)
      setAuditCommandId(commandId)
      setAuditEntries(entries)
    } catch (err) {
      pushToast('Failed to load command audit', err instanceof ApiError ? err.detail : undefined, 'error')
    }
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-xl font-bold tracking-tight text-slate-900 dark:text-white">
            Remote Power Operations
          </h1>
          <p className="text-xs text-slate-500 dark:text-slate-400">
            Ed25519-signed shutdown &amp; restart batches, execution-gate status, cancellation, and hash-chained command audit.
          </p>
        </div>
        <Button variant="secondary" size="sm" onClick={loadAll} disabled={loading}>
          <RefreshCw className={`h-3.5 w-3.5 ${loading ? 'animate-spin' : ''}`} />
          Refresh
        </Button>
      </div>

      {/* Batches */}
      <div className="rounded-2xl border border-slate-200 bg-white p-5 shadow-xs dark:border-slate-800 dark:bg-slate-900">
        <div className="mb-3 flex items-center justify-between">
          <h2 className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-slate-100">
            <Power className="h-4 w-4 text-sky-500" /> Command Batches
          </h2>
          {selectedBatchId && (
            <button
              onClick={() => setSelectedBatchId('')}
              className="text-xs font-medium text-sky-600 hover:underline dark:text-sky-400"
            >
              Show all batches
            </button>
          )}
        </div>

        {batches.length === 0 ? (
          <p className="py-6 text-center text-xs text-slate-500">
            No remote power batches issued yet. Select endpoints in the Endpoints view to issue a Shutdown or Restart command.
          </p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead>
                <tr className="border-b border-slate-200 text-slate-500 dark:border-slate-800 dark:text-slate-400">
                  <th className="py-2 pr-3 font-medium">Operation</th>
                  <th className="py-2 pr-3 font-medium">Issued By</th>
                  <th className="py-2 pr-3 font-medium">Targets</th>
                  <th className="py-2 pr-3 font-medium">Progress</th>
                  <th className="py-2 pr-3 font-medium">Reason</th>
                  <th className="py-2 pr-3 font-medium">Created</th>
                  <th className="py-2 text-right font-medium">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100 dark:divide-slate-800/70">
                {batches.map((b) => (
                  <tr
                    key={b.batchId}
                    className={`cursor-pointer transition hover:bg-slate-50 dark:hover:bg-slate-800/40 ${
                      selectedBatchId === b.batchId ? 'bg-sky-500/5' : ''
                    }`}
                    onClick={() => setSelectedBatchId(b.batchId === selectedBatchId ? '' : b.batchId)}
                  >
                    <td className="py-2.5 pr-3 font-semibold text-slate-900 dark:text-slate-100">
                      {b.operation}
                    </td>
                    <td className="py-2.5 pr-3 text-slate-600 dark:text-slate-300">{b.requestedByUsername}</td>
                    <td className="py-2.5 pr-3">
                      {b.totalCommands} queued
                      {b.excludedTargets.length > 0 && (
                        <span className="ml-1 text-amber-600 dark:text-amber-400">
                          ({b.excludedTargets.length} excluded)
                        </span>
                      )}
                    </td>
                    <td className="py-2.5 pr-3">
                      <div className="flex flex-wrap gap-1.5">
                        {b.pendingCount > 0 && (
                          <span className="rounded-md bg-sky-500/15 px-1.5 py-0.5 text-[11px] text-sky-600 dark:text-sky-300">
                            {b.pendingCount} open
                          </span>
                        )}
                        {b.executingCount > 0 && (
                          <span className="rounded-md bg-amber-500/15 px-1.5 py-0.5 text-[11px] text-amber-600 dark:text-amber-300">
                            {b.executingCount} executing
                          </span>
                        )}
                        {b.successCount > 0 && (
                          <span className="rounded-md bg-emerald-500/15 px-1.5 py-0.5 text-[11px] text-emerald-600 dark:text-emerald-300">
                            {b.successCount} success
                          </span>
                        )}
                        {b.outcomeUnknownCount > 0 && (
                          <span className="rounded-md bg-orange-500/15 px-1.5 py-0.5 text-[11px] text-orange-600 dark:text-orange-300">
                            {b.outcomeUnknownCount} unknown
                          </span>
                        )}
                        {b.cancelledCount > 0 && (
                          <span className="rounded-md bg-slate-500/15 px-1.5 py-0.5 text-[11px] text-slate-500">
                            {b.cancelledCount} cancelled
                          </span>
                        )}
                      </div>
                    </td>
                    <td className="py-2.5 pr-3 text-slate-500 dark:text-slate-400">{b.reason || '—'}</td>
                    <td className="py-2.5 pr-3 text-slate-500 dark:text-slate-400" title={formatTimestamp(b.createdAt)}>
                      {formatRelativeTime(b.createdAt)}
                    </td>
                    <td className="py-2.5 text-right" onClick={(e) => e.stopPropagation()}>
                      {canExecutePower && b.pendingCount > 0 && (
                        <Button size="sm" variant="ghost" onClick={() => handleCancelBatch(b.batchId)}>
                          <Ban className="h-3.5 w-3.5 text-rose-500" /> Cancel Open
                        </Button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {/* Per-PC Command Table */}
      <div className="rounded-2xl border border-slate-200 bg-white p-5 shadow-xs dark:border-slate-800 dark:bg-slate-900">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-3">
          <h2 className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-slate-100">
            <FileCheck2 className="h-4 w-4 text-emerald-500" /> Per-Endpoint Command Status
          </h2>
          <select
            value={statusFilter}
            onChange={(e) => setStatusFilter(e.target.value)}
            className="rounded-lg border border-slate-200 bg-white px-2.5 py-1 text-xs text-slate-700 dark:border-slate-700 dark:bg-slate-950 dark:text-slate-200"
          >
            <option value="">All Statuses</option>
            <option value="PENDING">PENDING</option>
            <option value="DELIVERED">DELIVERED</option>
            <option value="ACKNOWLEDGED">ACKNOWLEDGED</option>
            <option value="AUTHORIZED">AUTHORIZED</option>
            <option value="EXECUTING">EXECUTING</option>
            <option value="SUCCESS">SUCCESS</option>
            <option value="FAILED">FAILED</option>
            <option value="OUTCOME_UNKNOWN">OUTCOME_UNKNOWN</option>
            <option value="CANCELLED">CANCELLED</option>
            <option value="EXPIRED">EXPIRED</option>
          </select>
        </div>

        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead>
              <tr className="border-b border-slate-200 text-slate-500 dark:border-slate-800 dark:text-slate-400">
                <th className="py-2 pr-3 font-medium">Endpoint</th>
                <th className="py-2 pr-3 font-medium">Operation</th>
                <th className="py-2 pr-3 font-medium">Status</th>
                <th className="py-2 pr-3 font-medium">Scheduled</th>
                <th className="py-2 pr-3 font-medium">Message</th>
                <th className="py-2 text-right font-medium">Actions</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100 dark:divide-slate-800/70">
              {commands.map((c) => (
                <tr key={c.commandId}>
                  <td className="py-2.5 pr-3 font-medium text-slate-900 dark:text-slate-100">
                    {c.hostname || c.pcId}
                  </td>
                  <td className="py-2.5 pr-3 font-mono">{c.operation}</td>
                  <td className="py-2.5 pr-3">
                    <span className={`inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium ${STATUS_BADGE_MAP[c.status]}`}>
                      {c.status === 'OUTCOME_UNKNOWN' && (
                        <HelpCircle className="h-3 w-3" aria-label="Crash or reboot outcome unconfirmed; reconciles on next boot" />
                      )}
                      {c.status}
                    </span>
                  </td>
                  <td className="py-2.5 pr-3 text-slate-500 dark:text-slate-400">
                    {c.scheduledFor ? formatTimestamp(c.scheduledFor) : 'Immediate'}
                  </td>
                  <td className="max-w-xs truncate py-2.5 pr-3 text-slate-500 dark:text-slate-400" title={c.resultMessage || ''}>
                    {c.resultMessage || '—'}
                  </td>
                  <td className="py-2.5 text-right space-x-2">
                    <button
                      onClick={() => openCommandAudit(c.commandId)}
                      className="text-xs font-medium text-sky-600 hover:underline dark:text-sky-400"
                    >
                      Audit
                    </button>
                    {canExecutePower && CANCELLABLE_STATUSES.has(c.status) && (
                      <button
                        onClick={() => handleCancelCommand(c.commandId)}
                        className="inline-flex items-center gap-1 text-xs font-medium text-rose-600 hover:underline dark:text-rose-400"
                      >
                        <XCircle className="h-3 w-3" /> Cancel
                      </button>
                    )}
                  </td>
                </tr>
              ))}
              {commands.length === 0 && (
                <tr>
                  <td colSpan={6} className="py-6 text-center text-slate-500">
                    No commands match the current filter.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </div>

      {/* Audit Trail Panel */}
      {auditEntries && (
        <div className="rounded-2xl border border-slate-200 bg-white p-5 shadow-xs dark:border-slate-800 dark:bg-slate-900">
          <div className="mb-3 flex items-center justify-between">
            <h3 className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-slate-100">
              <ShieldCheck className="h-4 w-4 text-emerald-500" /> COMMAND_AUDIT Hash Chain ({auditCommandId})
            </h3>
            <button onClick={() => setAuditEntries(null)} className="text-xs text-slate-500 hover:underline">
              Close
            </button>
          </div>
          <div className="space-y-2 text-xs">
            {auditEntries.map((a) => (
              <div
                key={a.auditId}
                className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-100 bg-slate-50 px-3 py-2 dark:border-slate-800 dark:bg-slate-950/60"
              >
                <div>
                  <span className="font-mono font-semibold text-slate-700 dark:text-slate-200">
                    #{a.chainSeq}
                  </span>{' '}
                  <span className="text-slate-500">{a.fromStatus ?? '∅'} →</span>{' '}
                  <span className="font-semibold text-slate-900 dark:text-white">{a.toStatus}</span>{' '}
                  <span className="text-slate-500">
                    ({a.actorType}: {a.actorId})
                  </span>
                  {a.message && <span className="ml-2 text-slate-600 dark:text-slate-300">— {a.message}</span>}
                </div>
                <span className="font-mono text-[11px] text-slate-400" title={`hash=${a.recordHash}`}>
                  {a.recordHash.slice(0, 12)}… · {formatTimestamp(a.occurredAt)}
                </span>
              </div>
            ))}
          </div>
        </div>
      )}

      {/* Signing Keys & Maintenance Windows */}
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        {signingKeys.length > 0 && (
          <div className="rounded-2xl border border-slate-200 bg-white p-5 shadow-xs dark:border-slate-800 dark:bg-slate-900">
            <div className="mb-3 flex items-center justify-between">
              <h3 className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-slate-100">
                <Key className="h-4 w-4 text-violet-500" /> Ed25519 Signing Keys (Public Metadata)
              </h3>
              {isSuperAdmin && (
                <Button size="sm" variant="secondary" onClick={handleRotateKey}>
                  <RotateCw className="h-3.5 w-3.5" /> Rotate Key
                </Button>
              )}
            </div>
            <div className="space-y-2 text-xs">
              {signingKeys.map((k) => (
                <div
                  key={k.keyId}
                  className="flex items-center justify-between rounded-xl border border-slate-100 px-3 py-2 dark:border-slate-800"
                >
                  <div>
                    <div className="font-mono font-semibold text-slate-800 dark:text-slate-100">{k.keyId}</div>
                    <div className="font-mono text-[11px] text-slate-400">{k.publicKeyEd25519.slice(0, 24)}…</div>
                  </div>
                  <span
                    className={`rounded-md px-2 py-0.5 text-[11px] font-medium ${
                      k.status === 'ACTIVE'
                        ? 'bg-emerald-500/15 text-emerald-600 dark:text-emerald-300'
                        : k.status === 'VERIFY_ONLY'
                          ? 'bg-amber-500/15 text-amber-600 dark:text-amber-300'
                          : 'bg-rose-500/15 text-rose-600 dark:text-rose-300'
                    }`}
                  >
                    {k.status}
                  </span>
                </div>
              ))}
            </div>
          </div>
        )}

        <div className="rounded-2xl border border-slate-200 bg-white p-5 shadow-xs dark:border-slate-800 dark:bg-slate-900">
          <h3 className="mb-3 text-sm font-semibold text-slate-900 dark:text-slate-100">
            Maintenance Windows ({maintenanceWindows.length})
          </h3>
          {maintenanceWindows.length === 0 ? (
            <p className="text-xs text-slate-500">No maintenance windows configured.</p>
          ) : (
            <div className="space-y-2 text-xs">
              {maintenanceWindows.map((w) => (
                <div
                  key={w.windowId}
                  className="flex items-center justify-between rounded-xl border border-slate-100 px-3 py-2 dark:border-slate-800"
                >
                  <div>
                    <div className="font-medium text-slate-800 dark:text-slate-100">{w.name}</div>
                    <div className="text-slate-500">
                      {w.startTime}–{w.endTime} ({w.timezone})
                    </div>
                  </div>
                  <span className="rounded-md bg-emerald-500/10 px-2 py-0.5 text-[11px] text-emerald-600 dark:text-emerald-300">
                    {w.isEnabled ? 'Enabled' : 'Disabled'}
                  </span>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}

import { useEffect, useState } from 'react'
import { AnimatePresence, motion } from 'motion/react'
import { AlertTriangle, Clock, KeyRound, Power, RotateCcw, ShieldAlert, X } from 'lucide-react'
import { api, ApiError } from '@/lib/api'
import type { MaintenanceWindowDto, PowerCommandBatchResponse, PowerOperation } from '@/types/pcwatch'
import { Button } from '@/components/ui/Button'
import { useToast } from '@/components/ui/Toast'

export interface PowerTarget {
  pcId: string
  hostname: string | null
  excludedFromPowerMgmt?: boolean
}

interface PowerActionModalProps {
  open: boolean
  operation: PowerOperation
  targets: PowerTarget[]
  onClose: () => void
  onSubmitted: (result: PowerCommandBatchResponse) => void
}

export function PowerActionModal({
  open,
  operation,
  targets,
  onClose,
  onSubmitted,
}: PowerActionModalProps) {
  const { pushToast } = useToast()
  const [mode, setMode] = useState<'immediate' | 'scheduled'>('immediate')
  const [scheduledLocal, setScheduledLocal] = useState('')
  const [gracePeriodSec, setGracePeriodSec] = useState(60)
  const [reason, setReason] = useState('')
  const [password, setPassword] = useState('')
  const [totpCode, setTotpCode] = useState('')
  const [confirmed, setConfirmed] = useState(false)
  const [submitting, setSubmitting] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [result, setResult] = useState<PowerCommandBatchResponse | null>(null)
  const [maintenanceWindows, setMaintenanceWindows] = useState<MaintenanceWindowDto[]>([])

  useEffect(() => {
    if (!open) return
    api.listMaintenanceWindows().then(setMaintenanceWindows).catch(() => setMaintenanceWindows([]))
  }, [open])

  if (!open) return null

  const enabledWindows = maintenanceWindows.filter((w) => w.isEnabled)
  const targetDate = mode === 'scheduled' && scheduledLocal ? new Date(scheduledLocal) : new Date()
  const isInsideAnyWindow =
    enabledWindows.length === 0 ||
    enabledWindows.some((w) => {
      const hhmm = targetDate.toTimeString().slice(0, 8)
      return w.startTime <= w.endTime
        ? hhmm >= w.startTime && hhmm <= w.endTime
        : hhmm >= w.startTime || hhmm <= w.endTime
    })

  const excludedLocally = targets.filter((t) => t.excludedFromPowerMgmt)
  const eligibleCount = targets.length - excludedLocally.length

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault()
    if (!confirmed) {
      setError('Please confirm that you understand the impact of this remote power operation.')
      return
    }
    if (!password) {
      setError('Your current password is required for MFA step-up verification.')
      return
    }
    if (mode === 'scheduled' && !scheduledLocal) {
      setError('Please select a scheduled date and time.')
      return
    }

    setSubmitting(true)
    setError(null)
    try {
      const elev = await api.reauthenticate(password, totpCode)
      const scheduledIso =
        mode === 'scheduled' && scheduledLocal ? new Date(scheduledLocal).toISOString() : null
      const idempotencyKey =
        typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
          ? crypto.randomUUID()
          : `pw-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`

      const batchResp = await api.issuePowerCommand(
        {
          pcIds: targets.map((t) => t.pcId),
          operation,
          gracePeriodSec,
          scheduledFor: scheduledIso,
          reason: reason.trim() || undefined,
          idempotencyKey,
        },
        elev.elevationToken,
      )
      setResult(batchResp)
      pushToast(
        `${operation} batch submitted`,
        `${batchResp.acceptedCount} accepted, ${batchResp.excludedTargets.length} excluded`,
        batchResp.acceptedCount > 0 ? 'success' : 'info',
      )
      onSubmitted(batchResp)
    } catch (err) {
      setError(err instanceof ApiError ? err.detail : 'Failed to issue remote power command')
    } finally {
      setSubmitting(false)
    }
  }

  const handleClose = () => {
    setPassword('')
    setTotpCode('')
    setConfirmed(false)
    setError(null)
    setResult(null)
    onClose()
  }

  return (
    <AnimatePresence>
      <div className="fixed inset-0 z-50 flex items-center justify-center p-4">
        <motion.div
          initial={{ opacity: 0 }}
          animate={{ opacity: 1 }}
          exit={{ opacity: 0 }}
          onClick={handleClose}
          className="fixed inset-0 bg-slate-950/60 backdrop-blur-xs"
        />

        <motion.div
          initial={{ opacity: 0, scale: 0.96, y: 8 }}
          animate={{ opacity: 1, scale: 1, y: 0 }}
          exit={{ opacity: 0, scale: 0.96, y: 8 }}
          className="relative z-10 w-full max-w-lg rounded-2xl border border-slate-200 bg-white p-6 shadow-2xl dark:border-slate-800 dark:bg-slate-900"
        >
          <div className="flex items-start justify-between gap-3">
            <div className="flex items-center gap-3">
              <div
                className={`flex h-10 w-10 items-center justify-center rounded-xl ${
                  operation === 'SHUTDOWN'
                    ? 'bg-rose-500/10 text-rose-500'
                    : 'bg-amber-500/10 text-amber-500'
                }`}
              >
                {operation === 'SHUTDOWN' ? <Power className="h-5 w-5" /> : <RotateCcw className="h-5 w-5" />}
              </div>
              <div>
                <h3 className="text-base font-semibold text-slate-900 dark:text-slate-100">
                  Remote {operation === 'SHUTDOWN' ? 'Shutdown' : 'Restart'} Confirmation
                </h3>
                <p className="text-xs text-slate-500 dark:text-slate-400">
                  {targets.length} selected endpoint{targets.length === 1 ? '' : 's'} ({eligibleCount} eligible)
                </p>
              </div>
            </div>
            <button
              onClick={handleClose}
              className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-100 hover:text-slate-600 dark:hover:bg-slate-800"
              aria-label="Close modal"
            >
              <X className="h-4 w-4" />
            </button>
          </div>

          {excludedLocally.length > 0 && (
            <div className="mt-4 flex items-start gap-2.5 rounded-xl border border-amber-500/30 bg-amber-500/10 p-3 text-xs text-amber-700 dark:text-amber-300">
              <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
              <div>
                <span className="font-semibold">{excludedLocally.length} PC(s) marked excluded</span> from power
                management ({excludedLocally.map((t) => t.hostname || t.pcId).join(', ')}) and will be skipped by the
                server.
              </div>
            </div>
          )}

          {enabledWindows.length > 0 && !isInsideAnyWindow && (
            <div className="mt-3 flex items-start gap-2.5 rounded-xl border border-amber-500/30 bg-amber-500/10 p-3 text-xs text-amber-700 dark:text-amber-300">
              <Clock className="mt-0.5 h-4 w-4 shrink-0" />
              <div>
                <span className="font-semibold">Outside configured maintenance window.</span> Target time falls outside
                enabled windows ({enabledWindows.map((w) => `${w.name} ${w.startTime}–${w.endTime}`).join(', ')}).
              </div>
            </div>
          )}

          {result ? (
            <div className="mt-4 space-y-3">
              <div className="rounded-xl border border-emerald-500/30 bg-emerald-500/10 p-3 text-xs text-emerald-800 dark:text-emerald-200">
                Batch <span className="font-mono font-semibold">{result.batchId}</span> created:{' '}
                <strong>{result.acceptedCount}</strong> command(s) queued,{' '}
                <strong>{result.excludedTargets.length}</strong> excluded.
              </div>
              {result.excludedTargets.length > 0 && (
                <div className="max-h-36 overflow-y-auto rounded-xl border border-slate-200 p-2.5 text-xs dark:border-slate-800">
                  {result.excludedTargets.map((ex) => (
                    <div key={ex.pcId} className="flex justify-between py-1">
                      <span className="font-medium text-slate-700 dark:text-slate-200">
                        {ex.hostname || ex.pcId}
                      </span>
                      <span className="font-mono text-amber-600 dark:text-amber-400">{ex.reason}</span>
                    </div>
                  ))}
                </div>
              )}
              <div className="flex justify-end pt-2">
                <Button onClick={handleClose}>Done</Button>
              </div>
            </div>
          ) : (
            <form onSubmit={handleSubmit} className="mt-4 space-y-4">
              <div className="grid grid-cols-2 gap-2 rounded-xl bg-slate-100 p-1 dark:bg-slate-800">
                <button
                  type="button"
                  onClick={() => setMode('immediate')}
                  className={`rounded-lg py-1.5 text-xs font-medium transition ${
                    mode === 'immediate'
                      ? 'bg-white text-slate-900 shadow-xs dark:bg-slate-900 dark:text-white'
                      : 'text-slate-500 hover:text-slate-800 dark:text-slate-400'
                  }`}
                >
                  Immediate Execution
                </button>
                <button
                  type="button"
                  onClick={() => setMode('scheduled')}
                  className={`flex items-center justify-center gap-1.5 rounded-lg py-1.5 text-xs font-medium transition ${
                    mode === 'scheduled'
                      ? 'bg-white text-slate-900 shadow-xs dark:bg-slate-900 dark:text-white'
                      : 'text-slate-500 hover:text-slate-800 dark:text-slate-400'
                  }`}
                >
                  <Clock className="h-3.5 w-3.5" /> Scheduled
                </button>
              </div>

              {mode === 'scheduled' && (
                <div>
                  <label className="mb-1 block text-xs font-medium text-slate-700 dark:text-slate-300">
                    Scheduled Execution Time (Local)
                  </label>
                  <input
                    type="datetime-local"
                    value={scheduledLocal}
                    onChange={(e) => setScheduledLocal(e.target.value)}
                    required
                    className="w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm text-slate-900 dark:border-slate-700 dark:bg-slate-950 dark:text-slate-100"
                  />
                </div>
              )}

              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="mb-1 block text-xs font-medium text-slate-700 dark:text-slate-300">
                    Grace Period (seconds)
                  </label>
                  <input
                    type="number"
                    min={0}
                    max={3600}
                    value={gracePeriodSec}
                    onChange={(e) => setGracePeriodSec(Number(e.target.value))}
                    className="w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm text-slate-900 dark:border-slate-700 dark:bg-slate-950 dark:text-slate-100"
                  />
                </div>
                <div>
                  <label className="mb-1 block text-xs font-medium text-slate-700 dark:text-slate-300">
                    Reason (Audit Log)
                  </label>
                  <input
                    type="text"
                    maxLength={255}
                    placeholder="End-of-day power saving"
                    value={reason}
                    onChange={(e) => setReason(e.target.value)}
                    className="w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm text-slate-900 dark:border-slate-700 dark:bg-slate-950 dark:text-slate-100"
                  />
                </div>
              </div>

              <div className="rounded-xl border border-slate-200 bg-slate-50 p-3 dark:border-slate-800 dark:bg-slate-950/60">
                <div className="mb-2 flex items-center gap-1.5 text-xs font-semibold text-slate-800 dark:text-slate-200">
                  <KeyRound className="h-3.5 w-3.5 text-sky-500" /> Step-Up MFA Verification
                </div>
                <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                  <input
                    type="password"
                    required
                    placeholder="Current password"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    className="w-full rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs text-slate-900 dark:border-slate-700 dark:bg-slate-900 dark:text-slate-100"
                  />
                  <input
                    type="text"
                    inputMode="numeric"
                    maxLength={6}
                    placeholder="TOTP code (if MFA enabled)"
                    value={totpCode}
                    onChange={(e) => setTotpCode(e.target.value)}
                    className="w-full rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs text-slate-900 dark:border-slate-700 dark:bg-slate-900 dark:text-slate-100"
                  />
                </div>
              </div>

              <label className="flex cursor-pointer items-start gap-2.5 text-xs text-slate-600 dark:text-slate-300">
                <input
                  type="checkbox"
                  checked={confirmed}
                  onChange={(e) => setConfirmed(e.target.checked)}
                  className="mt-0.5 rounded border-slate-300"
                />
                <span>
                  I confirm this Ed25519-signed remote <strong>{operation}</strong> command for {targets.length} PC(s).
                </span>
              </label>

              {error && (
                <div className="flex items-start gap-2 rounded-xl border border-rose-500/30 bg-rose-500/10 p-2.5 text-xs text-rose-700 dark:text-rose-300">
                  <ShieldAlert className="mt-0.5 h-4 w-4 shrink-0" />
                  <span>{error}</span>
                </div>
              )}

              <div className="flex justify-end gap-2 pt-2">
                <Button type="button" variant="ghost" onClick={handleClose}>
                  Cancel
                </Button>
                <Button
                  type="submit"
                  variant={operation === 'SHUTDOWN' ? 'danger' : 'primary'}
                  disabled={submitting}
                >
                  {submitting ? 'Authorizing...' : `Execute ${operation}`}
                </Button>
              </div>
            </form>
          )}
        </motion.div>
      </div>
    </AnimatePresence>
  )
}

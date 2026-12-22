import { useState } from 'react'
import { Link2, PlusCircle } from 'lucide-react'
import { api, ApiError } from '@/lib/api'
import type { AgentSummaryDto, PcSummaryDto } from '@/types/pcwatch'
import { formatRelativeTime } from '@/lib/utils'
import { Button } from '@/components/ui/Button'
import { useToast } from '@/components/ui/Toast'

interface PendingAgentsPageProps {
  pendingAgents: AgentSummaryDto[]
  pcs: PcSummaryDto[]
  onLinked: () => void
}

export function PendingAgentsPage({ pendingAgents, pcs, onLinked }: PendingAgentsPageProps) {
  const { pushToast } = useToast()
  const [selectedPcByAgent, setSelectedPcByAgent] = useState<Record<string, string>>({})
  const [busyAgentId, setBusyAgentId] = useState<string | null>(null)

  const handleLink = async (agentId: string, createNewPc: boolean) => {
    const pcId = selectedPcByAgent[agentId]
    if (!createNewPc && !pcId) {
      pushToast('Select a PC', 'Choose an existing PC record or click Create & Link.', 'error')
      return
    }
    setBusyAgentId(agentId)
    try {
      await api.linkAgent(agentId, createNewPc ? { createNewPc: true } : { pcId, createNewPc: false })
      pushToast('Agent Linked', 'Agent is now ACTIVE and pending heartbeats were backfilled.', 'success')
      onLinked()
    } catch (err) {
      pushToast('Linking Failed', err instanceof ApiError ? err.detail : undefined, 'error')
    } finally {
      setBusyAgentId(null)
    }
  }

  return (
    <div className="space-y-4">
      <div className="surface-panel rounded-xl p-4">
        <h2 className="text-sm font-semibold text-[var(--text-primary)]">Pending Agent Links</h2>
        <p className="text-xs text-[var(--text-secondary)] mt-0.5">
          Agents enrolled with unbound tokens await explicit administrator linking. Telemetry is preserved and automatically backfilled upon linking.
        </p>
      </div>

      {pendingAgents.length === 0 ? (
        <div className="surface-panel rounded-xl p-10 text-center text-xs text-[var(--text-muted)]">
          No agents are currently awaiting linking.
        </div>
      ) : (
        <div className="grid grid-cols-1 gap-3">
          {pendingAgents.map((ag) => (
            <div
              key={ag.agentId}
              className="surface-panel rounded-xl p-4 flex flex-wrap items-center justify-between gap-4"
            >
              <div className="space-y-1 min-w-[220px]">
                <div className="flex items-center gap-2">
                  <span className="font-semibold text-sm text-[var(--text-primary)]">
                    {ag.hostname || 'Unnamed Endpoint'}
                  </span>
                  <span className="px-2 py-0.5 text-[11px] rounded-md bg-amber-500/15 text-amber-600 dark:text-amber-400 border border-amber-500/30">
                    PENDING_LINK
                  </span>
                </div>
                <p className="text-xs font-mono-tech text-[var(--text-secondary)]">
                  {ag.osFamily} · {ag.ipAddress || 'No IP'} · {ag.macAddress || 'No MAC'} · v{ag.agentVersion}
                </p>
                <p className="text-[11px] text-[var(--text-muted)]">
                  Last heartbeat: {formatRelativeTime(ag.lastHeartbeatAt)}
                </p>
              </div>

              <div className="flex flex-wrap items-center gap-2">
                <select
                  aria-label={`Select PC for ${ag.hostname || ag.agentId}`}
                  value={selectedPcByAgent[ag.agentId] ?? ''}
                  onChange={(e) =>
                    setSelectedPcByAgent((prev) => ({ ...prev, [ag.agentId]: e.target.value }))
                  }
                  className="h-9 px-2.5 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
                >
                  <option value="">Select inventory PC...</option>
                  {pcs.map((pc) => (
                    <option key={pc.pcId} value={pc.pcId}>
                      {pc.hostname || pc.assetNumber || pc.pcId.slice(0, 8)} ({pc.ipAddress || 'no IP'})
                    </option>
                  ))}
                </select>

                <Button
                  variant="primary"
                  size="sm"
                  loading={busyAgentId === ag.agentId}
                  onClick={() => handleLink(ag.agentId, false)}
                >
                  <Link2 className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Link to PC</span>
                </Button>

                <Button
                  variant="secondary"
                  size="sm"
                  loading={busyAgentId === ag.agentId}
                  onClick={() => handleLink(ag.agentId, true)}
                >
                  <PlusCircle className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Create &amp; Link</span>
                </Button>
              </div>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}

import {
  Activity,
  AlertTriangle,
  CheckCircle2,
  Clock,
  HelpCircle,
  Moon,
  PowerOff,
  Radio,
  ShieldAlert,
  ShieldOff,
  Wifi,
  WifiOff,
} from 'lucide-react'
import type { AgentStatus, NetworkStatus, OverallStatus, PowerState } from '@/types/pcwatch'
import { cn } from '@/lib/utils'

const OVERALL_META: Record<
  OverallStatus,
  { label: string; tone: string; dot: string; Icon: typeof CheckCircle2 }
> = {
  ONLINE: {
    label: 'Online',
    tone: 'bg-emerald-500/12 text-emerald-600 dark:text-emerald-400 border-emerald-500/25',
    dot: 'bg-emerald-500',
    Icon: CheckCircle2,
  },
  OFFLINE: {
    label: 'Offline',
    tone: 'bg-slate-500/12 text-slate-600 dark:text-slate-300 border-slate-500/25',
    dot: 'bg-slate-400',
    Icon: PowerOff,
  },
  UNREACHABLE: {
    label: 'Unreachable',
    tone: 'bg-rose-500/12 text-rose-600 dark:text-rose-400 border-rose-500/25',
    dot: 'bg-rose-500',
    Icon: WifiOff,
  },
  STALE: {
    label: 'Stale',
    tone: 'bg-amber-500/12 text-amber-700 dark:text-amber-400 border-amber-500/25',
    dot: 'bg-amber-500',
    Icon: Clock,
  },
  AGENT_ERROR: {
    label: 'Agent Error',
    tone: 'bg-red-500/12 text-red-600 dark:text-red-400 border-red-500/25',
    dot: 'bg-red-500',
    Icon: AlertTriangle,
  },
  SLEEPING: {
    label: 'Sleeping',
    tone: 'bg-violet-500/12 text-violet-700 dark:text-violet-400 border-violet-500/25',
    dot: 'bg-violet-500',
    Icon: Moon,
  },
  UNKNOWN: {
    label: 'Unknown',
    tone: 'bg-slate-500/10 text-slate-600 dark:text-slate-400 border-slate-500/20',
    dot: 'bg-slate-500',
    Icon: HelpCircle,
  },
}

export function OverallStatusBadge({ status, className }: { status: OverallStatus; className?: string }) {
  const meta = OVERALL_META[status] ?? OVERALL_META.UNKNOWN
  const Icon = meta.Icon
  return (
    <span
      className={cn(
        'inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-medium border whitespace-nowrap',
        meta.tone,
        className,
      )}
    >
      <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
      <span>{meta.label}</span>
    </span>
  )
}

export function AgentStatusBadge({ status }: { status: AgentStatus }) {
  const map: Record<AgentStatus, { label: string; cls: string; Icon: typeof Activity }> = {
    HEALTHY: {
      label: 'Healthy',
      cls: 'bg-emerald-500/10 text-emerald-600 dark:text-emerald-400 border-emerald-500/20',
      Icon: Activity,
    },
    STALE: {
      label: 'Stale',
      cls: 'bg-amber-500/10 text-amber-700 dark:text-amber-400 border-amber-500/20',
      Icon: Clock,
    },
    ERROR: {
      label: 'Error',
      cls: 'bg-rose-500/10 text-rose-600 dark:text-rose-400 border-rose-500/20',
      Icon: AlertTriangle,
    },
    NOT_ENROLLED: {
      label: 'Not Enrolled',
      cls: 'bg-slate-500/10 text-slate-600 dark:text-slate-400 border-slate-500/20',
      Icon: HelpCircle,
    },
    REVOKED: {
      label: 'Revoked',
      cls: 'bg-red-500/10 text-red-600 dark:text-red-400 border-red-500/20',
      Icon: ShieldOff,
    },
  }
  const m = map[status] ?? map.NOT_ENROLLED
  const Icon = m.Icon
  return (
    <span className={cn('inline-flex items-center gap-1 px-2 py-0.5 rounded-md text-xs font-medium border whitespace-nowrap', m.cls)}>
      <Icon className="h-3 w-3 shrink-0" aria-hidden="true" />
      <span>{m.label}</span>
    </span>
  )
}

export function NetworkStatusBadge({ status }: { status: NetworkStatus }) {
  const map: Record<NetworkStatus, { label: string; cls: string; Icon: typeof Wifi }> = {
    REACHABLE: {
      label: 'Reachable',
      cls: 'bg-cyan-500/10 text-cyan-700 dark:text-cyan-400 border-cyan-500/20',
      Icon: Wifi,
    },
    TIMEOUT: {
      label: 'Timeout',
      cls: 'bg-amber-500/10 text-amber-700 dark:text-amber-400 border-amber-500/20',
      Icon: Clock,
    },
    NO_REPLY: {
      label: 'No Reply',
      cls: 'bg-amber-500/10 text-amber-700 dark:text-amber-400 border-amber-500/20',
      Icon: Radio,
    },
    HOST_UNREACHABLE: {
      label: 'Host Unreachable',
      cls: 'bg-rose-500/10 text-rose-600 dark:text-rose-400 border-rose-500/20',
      Icon: WifiOff,
    },
    ICMP_BLOCKED: {
      label: 'ICMP Blocked',
      cls: 'bg-violet-500/10 text-violet-700 dark:text-violet-400 border-violet-500/20',
      Icon: ShieldAlert,
    },
    PROBE_ERROR: {
      label: 'Probe Error',
      cls: 'bg-red-500/10 text-red-600 dark:text-red-400 border-red-500/20',
      Icon: AlertTriangle,
    },
    UNKNOWN: {
      label: 'Unknown',
      cls: 'bg-slate-500/10 text-slate-600 dark:text-slate-400 border-slate-500/20',
      Icon: HelpCircle,
    },
  }
  const m = map[status] ?? map.UNKNOWN
  const Icon = m.Icon
  return (
    <span className={cn('inline-flex items-center gap-1 px-2 py-0.5 rounded-md text-xs font-medium border whitespace-nowrap', m.cls)}>
      <Icon className="h-3 w-3 shrink-0" aria-hidden="true" />
      <span>{m.label}</span>
    </span>
  )
}

export function PowerStateBadge({ state }: { state: PowerState }) {
  const labels: Record<PowerState, string> = {
    ACTIVE: 'Active',
    SLEEPING: 'Sleeping',
    HIBERNATING: 'Hibernating',
    SHUTDOWN_CONFIRMED: 'Shutdown',
    UNKNOWN: 'Unknown',
  }
  return (
    <span className="inline-flex items-center px-2 py-0.5 rounded-md text-xs font-medium bg-[var(--bg-elevated)] text-[var(--text-secondary)] border border-[var(--border-subtle)] whitespace-nowrap">
      {labels[state] ?? state}
    </span>
  )
}

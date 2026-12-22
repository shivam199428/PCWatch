import { useState } from 'react'
import { ArrowDown, ArrowUp, Columns3, FilterX, Monitor, Power, RotateCcw, Search } from 'lucide-react'
import { useAuth } from '@/lib/auth'
import { PowerActionModal } from '@/components/power/PowerActionModal'
import type {
  DepartmentDto,
  LocationDto,
  OverallStatus,
  PagedResponse,
  PcStatusRow,
  PcSummaryDto,
  PowerOperation,
} from '@/types/pcwatch'
import { formatRelativeTime } from '@/lib/utils'
import { Button } from '@/components/ui/Button'
import { Skeleton } from '@/components/ui/Skeleton'
import {
  AgentStatusBadge,
  NetworkStatusBadge,
  OverallStatusBadge,
  PowerStateBadge,
} from '@/components/ui/StatusBadge'

interface EndpointsPageProps {
  pcsPage: PagedResponse<PcSummaryDto> | null
  statusByPcId: Record<string, PcStatusRow>
  departments: DepartmentDto[]
  locations: LocationDto[]
  loading: boolean
  error: string | null
  search: string
  onSearchChange: (v: string) => void
  departmentId: string
  onDepartmentChange: (v: string) => void
  locationId: string
  onLocationChange: (v: string) => void
  osFamily: string
  onOsFamilyChange: (v: string) => void
  overallFilter: OverallStatus | ''
  onOverallFilterChange: (v: OverallStatus | '') => void
  sortField: string
  sortDir: 'asc' | 'desc'
  onSortChange: (field: string) => void
  page: number
  onPageChange: (next: number) => void
  onSelectPc: (pcId: string) => void
  onResetFilters: () => void
}

export function EndpointsPage({
  pcsPage,
  statusByPcId,
  departments,
  locations,
  loading,
  error,
  search,
  onSearchChange,
  departmentId,
  onDepartmentChange,
  locationId,
  onLocationChange,
  osFamily,
  onOsFamilyChange,
  overallFilter,
  onOverallFilterChange,
  sortField,
  sortDir,
  onSortChange,
  page,
  onPageChange,
  onSelectPc,
  onResetFilters,
}: EndpointsPageProps) {
  const { hasPermission } = useAuth()
  const [selectedIds, setSelectedIds] = useState<Record<string, boolean>>({})
  const [bulkOp, setBulkOp] = useState<PowerOperation | null>(null)
  const canPower = hasPermission('PERM_EXECUTE_SHUTDOWN') || hasPermission('PERM_EXECUTE_RESTART')
  const [showColumnsMenu, setShowColumnsMenu] = useState(false)
  const [visibleCols, setVisibleCols] = useState({
    asset: true,
    department: true,
    location: false,
    ip: true,
    os: true,
    agent: true,
    network: true,
    power: false,
    overall: true,
    lastHb: true,
    lastPing: false,
  })

  const rows = (pcsPage?.content ?? []).filter((pc) => {
    if (!overallFilter) return true
    const st = statusByPcId[pc.pcId]?.overallStatus ?? 'UNKNOWN'
    return st === overallFilter
  })

  const hasActiveFilters = Boolean(search || departmentId || locationId || osFamily || overallFilter)

  const SortIcon = ({ field }: { field: string }) => {
    if (sortField !== field) return null
    return sortDir === 'asc' ? (
      <ArrowUp className="h-3 w-3 inline ml-1" aria-hidden="true" />
    ) : (
      <ArrowDown className="h-3 w-3 inline ml-1" aria-hidden="true" />
    )
  }

  return (
    <div className="space-y-4">
      {canPower && Object.values(selectedIds).some(Boolean) && (
        <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-sky-500/30 bg-sky-500/10 px-4 py-2.5 text-xs">
          <span className="font-medium text-sky-900 dark:text-sky-100">
            {Object.values(selectedIds).filter(Boolean).length} endpoint(s) selected for bulk power action
          </span>
          <div className="flex items-center gap-2">
            {hasPermission('PERM_EXECUTE_RESTART') && (
              <Button size="sm" variant="secondary" onClick={() => setBulkOp('RESTART')}>
                <RotateCcw className="h-3.5 w-3.5" /> Restart Selected
              </Button>
            )}
            {hasPermission('PERM_EXECUTE_SHUTDOWN') && (
              <Button size="sm" variant="danger" onClick={() => setBulkOp('SHUTDOWN')}>
                <Power className="h-3.5 w-3.5" /> Shutdown Selected
              </Button>
            )}
            <Button size="sm" variant="ghost" onClick={() => setSelectedIds({})}>
              Clear
            </Button>
          </div>
        </div>
      )}
      {/* Filter Bar */}
      <section aria-label="PC Filters" className="surface-panel rounded-xl p-3.5 space-y-3">
        <div className="flex flex-wrap items-center gap-2.5">
          <div className="relative flex-1 min-w-[200px]">
            <Search className="h-3.5 w-3.5 text-[var(--text-muted)] absolute left-3 top-1/2 -translate-y-1/2" aria-hidden="true" />
            <input
              type="search"
              aria-label="Filter by hostname, IP, or asset number"
              value={search}
              onChange={(e) => onSearchChange(e.target.value)}
              placeholder="Search hostname, IP address, asset #..."
              className="w-full h-9 pl-8 pr-3 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)] placeholder:text-[var(--text-muted)]"
            />
          </div>

          <select
            aria-label="Filter by Department"
            value={departmentId}
            onChange={(e) => onDepartmentChange(e.target.value)}
            className="h-9 px-2.5 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          >
            <option value="">All Departments</option>
            {departments.map((d) => (
              <option key={d.departmentId} value={d.departmentId}>
                {d.code} — {d.name}
              </option>
            ))}
          </select>

          <select
            aria-label="Filter by Location"
            value={locationId}
            onChange={(e) => onLocationChange(e.target.value)}
            className="h-9 px-2.5 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          >
            <option value="">All Locations</option>
            {locations.map((l) => (
              <option key={l.locationId} value={l.locationId}>
                {l.code} — {l.name}
              </option>
            ))}
          </select>

          <select
            aria-label="Filter by Operating System"
            value={osFamily}
            onChange={(e) => onOsFamilyChange(e.target.value)}
            className="h-9 px-2.5 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          >
            <option value="">All OS</option>
            <option value="WINDOWS">Windows</option>
            <option value="LINUX">Linux</option>
            <option value="UNKNOWN">Unknown</option>
          </select>

          <select
            aria-label="Filter by Overall Status"
            value={overallFilter}
            onChange={(e) => onOverallFilterChange(e.target.value as OverallStatus | '')}
            className="h-9 px-2.5 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)]"
          >
            <option value="">All Overall Statuses</option>
            <option value="ONLINE">Online</option>
            <option value="SLEEPING">Sleeping</option>
            <option value="STALE">Stale</option>
            <option value="AGENT_ERROR">Agent Error</option>
            <option value="UNREACHABLE">Unreachable</option>
            <option value="OFFLINE">Offline</option>
            <option value="UNKNOWN">Unknown</option>
          </select>

          <div className="relative">
            <Button
              variant="secondary"
              size="sm"
              onClick={() => setShowColumnsMenu((v) => !v)}
              aria-expanded={showColumnsMenu}
              aria-label="Toggle table columns"
            >
              <Columns3 className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Columns</span>
            </Button>
            {showColumnsMenu && (
              <div className="absolute right-0 mt-1.5 w-48 surface-panel rounded-xl p-2 z-20 space-y-1 text-xs">
                {(
                  [
                    ['asset', 'Asset #'],
                    ['department', 'Department'],
                    ['location', 'Location'],
                    ['ip', 'IP Address'],
                    ['os', 'OS Family'],
                    ['agent', 'Agent Status'],
                    ['network', 'Network Status'],
                    ['power', 'Power State'],
                    ['overall', 'Overall Status'],
                    ['lastHb', 'Last Heartbeat'],
                    ['lastPing', 'Last Ping'],
                  ] as [keyof typeof visibleCols, string][]
                ).map(([key, label]) => (
                  <label key={key} className="flex items-center gap-2 px-2 py-1 rounded hover:bg-[var(--bg-elevated)] cursor-pointer">
                    <input
                      type="checkbox"
                      checked={visibleCols[key]}
                      onChange={() => setVisibleCols((prev) => ({ ...prev, [key]: !prev[key] }))}
                    />
                    <span>{label}</span>
                  </label>
                ))}
              </div>
            )}
          </div>

          {hasActiveFilters && (
            <Button variant="ghost" size="sm" onClick={onResetFilters}>
              <FilterX className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Reset</span>
            </Button>
          )}
        </div>
      </section>

      {/* Error State */}
      {error && (
        <div role="alert" className="surface-panel rounded-xl p-4 border-rose-500/35 text-xs text-rose-500">
          {error}
        </div>
      )}

      {/* Table */}
      <div className="surface-panel rounded-xl overflow-hidden">
        <div
          tabIndex={0}
          role="region"
          aria-labelledby="pc-inventory-table-caption"
          className="pcwatch-table-wrap max-h-[65vh]"
        >
          <table className="w-full text-left border-collapse text-xs">
            <caption id="pc-inventory-table-caption" className="sr-only">
              Registered PC Inventory and Live Hybrid Status Table
            </caption>
            <thead className="sticky top-0 z-10 bg-[var(--bg-elevated)] border-b border-[var(--border-subtle)] text-[var(--text-secondary)]">
              <tr>
                {canPower && (
                  <th className="py-3 pl-4 pr-1 w-8">
                    <input
                      type="checkbox"
                      aria-label="Select all visible endpoints"
                      checked={rows.length > 0 && rows.every((r) => selectedIds[r.pcId])}
                      onChange={(e) => {
                        const checked = e.target.checked
                        const next: Record<string, boolean> = {}
                        if (checked) {
                          for (const r of rows) next[r.pcId] = true
                        }
                        setSelectedIds(next)
                      }}
                    />
                  </th>
                )}
                <th className="py-3 px-4 font-semibold whitespace-nowrap">
                  <button type="button" onClick={() => onSortChange('hostname')} className="cursor-pointer hover:text-[var(--text-primary)]">
                    Hostname <SortIcon field="hostname" />
                  </button>
                </th>
                {visibleCols.asset && (
                  <th className="py-3 px-3 font-semibold whitespace-nowrap">
                    <button type="button" onClick={() => onSortChange('assetNumber')} className="cursor-pointer hover:text-[var(--text-primary)]">
                      Asset # <SortIcon field="assetNumber" />
                    </button>
                  </th>
                )}
                {visibleCols.department && <th className="py-3 px-3 font-semibold whitespace-nowrap">Department</th>}
                {visibleCols.location && <th className="py-3 px-3 font-semibold whitespace-nowrap">Location</th>}
                {visibleCols.ip && (
                  <th className="py-3 px-3 font-semibold whitespace-nowrap">
                    <button type="button" onClick={() => onSortChange('ipAddress')} className="cursor-pointer hover:text-[var(--text-primary)]">
                      IP Address <SortIcon field="ipAddress" />
                    </button>
                  </th>
                )}
                {visibleCols.os && <th className="py-3 px-3 font-semibold whitespace-nowrap">OS</th>}
                {visibleCols.overall && <th className="py-3 px-3 font-semibold whitespace-nowrap">Overall</th>}
                {visibleCols.agent && <th className="py-3 px-3 font-semibold whitespace-nowrap">Agent</th>}
                {visibleCols.network && <th className="py-3 px-3 font-semibold whitespace-nowrap">Network</th>}
                {visibleCols.power && <th className="py-3 px-3 font-semibold whitespace-nowrap">Power</th>}
                {visibleCols.lastHb && <th className="py-3 px-3 font-semibold whitespace-nowrap">Last Heartbeat</th>}
                {visibleCols.lastPing && <th className="py-3 px-3 font-semibold whitespace-nowrap">Last Ping</th>}
              </tr>
            </thead>
            <tbody className="divide-y divide-[var(--border-subtle)]">
              {loading && rows.length === 0 ? (
                Array.from({ length: 6 }).map((_, idx) => (
                  <tr key={idx}>
                    <td colSpan={12} className="p-3">
                      <Skeleton className="h-6 w-full" />
                    </td>
                  </tr>
                ))
              ) : rows.length === 0 ? (
                <tr>
                  <td colSpan={12} className="py-12 px-4 text-center text-[var(--text-muted)]">
                    <Monitor className="h-8 w-8 mx-auto mb-2 opacity-40" aria-hidden="true" />
                    <p className="text-sm font-medium text-[var(--text-secondary)]">No matching endpoints found</p>
                    <p className="text-xs mt-1">Adjust your search or filters to view registered PCs.</p>
                  </td>
                </tr>
              ) : (
                rows.map((pc) => {
                  const st = statusByPcId[pc.pcId]
                  return (
                    <tr
                      key={pc.pcId}
                      onClick={() => onSelectPc(pc.pcId)}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' || e.key === ' ') {
                          e.preventDefault()
                          onSelectPc(pc.pcId)
                        }
                      }}
                      tabIndex={0}
                      className="hover:bg-[var(--bg-elevated)]/70 cursor-pointer transition-colors focus-visible:bg-[var(--bg-elevated)]"
                    >
                      {canPower && (
                        <td className="py-2.5 pl-4 pr-1" onClick={(e) => e.stopPropagation()}>
                          <input
                            type="checkbox"
                            aria-label={`Select ${pc.hostname || pc.pcId}`}
                            checked={Boolean(selectedIds[pc.pcId])}
                            onChange={(e) =>
                              setSelectedIds((prev) => ({ ...prev, [pc.pcId]: e.target.checked }))
                            }
                          />
                        </td>
                      )}
                      <th scope="row" className="py-2.5 px-4 font-medium text-[var(--text-primary)] whitespace-nowrap">
                        <div className="flex items-center gap-2">
                          <span>{pc.hostname || 'Unnamed PC'}</span>
                          {pc.ipConflict && (
                            <span className="px-1.5 py-0.5 text-[10px] rounded bg-amber-500/15 text-amber-500 border border-amber-500/30">
                              IP Conflict
                            </span>
                          )}
                        </div>
                      </th>
                      {visibleCols.asset && (
                        <td className="py-2.5 px-3 font-mono-tech text-[var(--text-secondary)] whitespace-nowrap">
                          {pc.assetNumber || '—'}
                        </td>
                      )}
                      {visibleCols.department && (
                        <td className="py-2.5 px-3 text-[var(--text-secondary)] whitespace-nowrap">
                          {pc.departmentCode || '—'}
                        </td>
                      )}
                      {visibleCols.location && (
                        <td className="py-2.5 px-3 text-[var(--text-secondary)] whitespace-nowrap">
                          {pc.locationCode || '—'}
                        </td>
                      )}
                      {visibleCols.ip && (
                        <td className="py-2.5 px-3 font-mono-tech tabular-nums text-[var(--text-primary)] whitespace-nowrap">
                          {pc.ipAddress || '—'}
                        </td>
                      )}
                      {visibleCols.os && (
                        <td className="py-2.5 px-3 text-[var(--text-secondary)] whitespace-nowrap">{pc.osFamily}</td>
                      )}
                      {visibleCols.overall && (
                        <td className="py-2.5 px-3 whitespace-nowrap">
                          <OverallStatusBadge status={st?.overallStatus ?? 'UNKNOWN'} />
                        </td>
                      )}
                      {visibleCols.agent && (
                        <td className="py-2.5 px-3 whitespace-nowrap">
                          <AgentStatusBadge status={st?.agentStatus ?? 'NOT_ENROLLED'} />
                        </td>
                      )}
                      {visibleCols.network && (
                        <td className="py-2.5 px-3 whitespace-nowrap">
                          <NetworkStatusBadge status={st?.networkStatus ?? 'UNKNOWN'} />
                        </td>
                      )}
                      {visibleCols.power && (
                        <td className="py-2.5 px-3 whitespace-nowrap">
                          <PowerStateBadge state={st?.powerState ?? 'UNKNOWN'} />
                        </td>
                      )}
                      {visibleCols.lastHb && (
                        <td className="py-2.5 px-3 font-mono-tech tabular-nums text-[var(--text-secondary)] whitespace-nowrap">
                          {formatRelativeTime(st?.lastHeartbeatAt)}
                        </td>
                      )}
                      {visibleCols.lastPing && (
                        <td className="py-2.5 px-3 font-mono-tech tabular-nums text-[var(--text-secondary)] whitespace-nowrap">
                          {formatRelativeTime(st?.lastPingAttemptAt)}
                        </td>
                      )}
                    </tr>
                  )
                })
              )}
            </tbody>
          </table>
        </div>

        {/* Pagination */}
        <div className="px-4 py-3 border-t border-[var(--border-subtle)] flex flex-wrap items-center justify-between gap-2 text-xs text-[var(--text-secondary)]">
          <span className="tabular-nums">
            Showing <strong className="text-[var(--text-primary)]">{rows.length}</strong> of{' '}
            <strong className="text-[var(--text-primary)]">{pcsPage?.totalElements ?? 0}</strong> registered PCs
          </span>
          <div className="flex items-center gap-2">
            <Button
              variant="secondary"
              size="sm"
              disabled={page <= 0}
              onClick={() => onPageChange(page - 1)}
            >
              Previous
            </Button>
            <span className="tabular-nums font-mono-tech">
              Page {page + 1} / {Math.max(1, pcsPage?.totalPages ?? 1)}
            </span>
            <Button
              variant="secondary"
              size="sm"
              disabled={!pcsPage || page + 1 >= pcsPage.totalPages}
              onClick={() => onPageChange(page + 1)}
            >
              Next
            </Button>
          </div>
        </div>
      </div>

      <PowerActionModal
        open={bulkOp !== null}
        operation={bulkOp ?? 'SHUTDOWN'}
        targets={rows
          .filter((r) => selectedIds[r.pcId])
          .map((r) => ({
            pcId: r.pcId,
            hostname: r.hostname,
          }))}
        onClose={() => setBulkOp(null)}
        onSubmitted={() => {
          setSelectedIds({})
        }}
      />
    </div>
  )
}

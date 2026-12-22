import React, { useEffect, useRef, useState } from 'react'
import { AnimatePresence, motion } from 'motion/react'
import {
  Activity,
  BarChart3,
  CalendarClock,
  ChevronLeft,
  ChevronRight,
  FileSpreadsheet,
  LayoutDashboard,
  Link2,
  LogOut,
  Menu,
  Monitor,
  Moon,
  MoonStar,
  Power,
  RefreshCw,
  Search,
  ShieldCheck,
  Sun,
  SunMoon,
  X,
} from 'lucide-react'
import { useAuth } from '@/lib/auth'
import { useTheme, type ThemePreference } from '@/lib/theme'
import { cn, formatRelativeTime } from '@/lib/utils'
import { Button } from '@/components/ui/Button'

export type NavSection = 'dashboard' | 'endpoints' | 'power' | 'analytics' | 'after-hours' | 'schedules' | 'reports' | 'audit' | 'pending-agents'

interface AppShellProps {
  activeSection: NavSection
  onNavigate: (section: NavSection) => void
  globalSearch: string
  onGlobalSearchChange: (value: string) => void
  pendingLinksCount: number
  lastRefreshedAt: string | null
  refreshing: boolean
  onManualRefresh: () => void
  children: React.ReactNode
}

export function AppShell({
  activeSection,
  onNavigate,
  globalSearch,
  onGlobalSearchChange,
  pendingLinksCount,
  lastRefreshedAt,
  refreshing,
  onManualRefresh,
  children,
}: AppShellProps) {
  const { user, logout, hasPermission } = useAuth()
  const { preference, setPreference } = useTheme()
  const [collapsed, setCollapsed] = useState(false)
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false)
  const searchInputRef = useRef<HTMLInputElement>(null)

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault()
        searchInputRef.current?.focus()
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [])

  const navItems: { id: NavSection; label: string; Icon: typeof LayoutDashboard; badge?: number; visible: boolean }[] = [
    { id: 'dashboard', label: 'Command Overview', Icon: LayoutDashboard, visible: true },
    { id: 'endpoints', label: 'Endpoints & Fleet', Icon: Monitor, visible: true },
    { id: 'power', label: 'Remote Power', Icon: Power, visible: hasPermission('PERM_VIEW_PCS') },
    { id: 'analytics', label: 'Uptime Analytics', Icon: BarChart3, visible: hasPermission('PERM_VIEW_REPORTS') },
    { id: 'after-hours', label: 'After-Hours Activity', Icon: MoonStar, visible: hasPermission('PERM_VIEW_REPORTS') },
    { id: 'schedules', label: 'Schedules & Holidays', Icon: CalendarClock, visible: hasPermission('PERM_VIEW_REPORTS') },
    { id: 'reports', label: 'Reports & Exports', Icon: FileSpreadsheet, visible: hasPermission('PERM_VIEW_REPORTS') },
    { id: 'audit', label: 'Audit & Integrity', Icon: ShieldCheck, visible: hasPermission('PERM_VIEW_AUDIT_LOGS') },
    {
      id: 'pending-agents',
      label: 'Pending Agents',
      Icon: Link2,
      badge: pendingLinksCount,
      visible: hasPermission('PERM_MANAGE_AGENTS'),
    },
  ]

  const sectionTitle =
    activeSection === 'dashboard'
      ? 'Live Monitoring Overview'
      : activeSection === 'endpoints'
        ? 'PC Inventory & Live Status'
        : activeSection === 'power'
          ? 'Remote Power Management'
          : activeSection === 'analytics'
          ? 'Historical Uptime & Availability Analytics'
          : activeSection === 'after-hours'
            ? 'After-Hours Endpoint Activity'
            : activeSection === 'schedules'
              ? 'Working Schedules, Holidays & Aggregation Jobs'
              : activeSection === 'reports'
                ? 'Enterprise Reports & CSV/XLSX Exports'
                : activeSection === 'audit'
                  ? 'Immutable Audit Viewer & Chain Integrity'
                  : 'Pending Agent Enrollment Links'

  const cycleTheme = () => {
    const order: ThemePreference[] = ['dark', 'light', 'system']
    const next = order[(order.indexOf(preference) + 1) % order.length]
    setPreference(next)
  }

  const ThemeIcon = preference === 'dark' ? Moon : preference === 'light' ? Sun : SunMoon

  const renderNavList = (isMobile: boolean) => (
    <nav aria-label="Primary Navigation" className="flex-1 px-2.5 py-3 space-y-1">
      {navItems
        .filter((item) => item.visible)
        .map((item) => {
          const active = activeSection === item.id
          const Icon = item.Icon
          return (
            <button
              key={item.id}
              type="button"
              onClick={() => {
                onNavigate(item.id)
                if (isMobile) setMobileMenuOpen(false)
              }}
              aria-current={active ? 'page' : undefined}
              className={cn(
                'w-full flex items-center gap-3 px-3 py-2.5 rounded-xl text-sm font-medium relative cursor-pointer',
                'transition-colors duration-150 ease-[var(--ease-out)]',
                active
                  ? 'text-[var(--text-primary)] bg-cyan-500/12 border border-cyan-500/25'
                  : 'text-[var(--text-secondary)] hover:text-[var(--text-primary)] hover:bg-[var(--bg-elevated)] border border-transparent',
              )}
            >
              <Icon
                className={cn('h-4 w-4 shrink-0', active ? 'text-cyan-500 dark:text-cyan-400' : '')}
                aria-hidden="true"
              />
              {(!collapsed || isMobile) && (
                <>
                  <span className="flex-1 text-left truncate">{item.label}</span>
                  {item.badge !== undefined && item.badge > 0 && (
                    <span className="px-1.5 py-0.5 text-[11px] font-mono-tech rounded-md bg-amber-500/15 text-amber-600 dark:text-amber-400 border border-amber-500/30">
                      {item.badge}
                    </span>
                  )}
                </>
              )}
            </button>
          )
        })}
    </nav>
  )

  return (
    <div className="min-h-screen flex bg-[var(--bg-canvas)] text-[var(--text-primary)]">
      {/* Desktop Sidebar */}
      <aside
        className={cn(
          'hidden lg:flex flex-col border-r border-[var(--border-subtle)] bg-[var(--bg-surface)] shrink-0',
          'transition-[width] duration-200 ease-[var(--ease-out)]',
          collapsed ? 'w-[68px]' : 'w-60',
        )}
      >
        <div className="h-14 px-3.5 flex items-center justify-between border-b border-[var(--border-subtle)]">
          <div className="flex items-center gap-2.5 min-w-0">
            <div className="h-8 w-8 rounded-lg bg-cyan-500/15 border border-cyan-500/30 flex items-center justify-center text-cyan-500 dark:text-cyan-400 shrink-0">
              <Activity className="h-4 w-4" aria-hidden="true" />
            </div>
            {!collapsed && (
              <div className="truncate">
                <span className="font-semibold text-sm tracking-tight">PCWatch</span>
                <span className="block text-[10px] text-[var(--text-muted)] font-mono-tech">NOC v1.0</span>
              </div>
            )}
          </div>
          <button
            type="button"
            onClick={() => setCollapsed((c) => !c)}
            aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
            className="p-1.5 rounded-lg text-[var(--text-muted)] hover:text-[var(--text-primary)] hover:bg-[var(--bg-elevated)] cursor-pointer"
          >
            {collapsed ? <ChevronRight className="h-4 w-4" /> : <ChevronLeft className="h-4 w-4" />}
          </button>
        </div>

        {renderNavList(false)}

        <div className="p-3 border-t border-[var(--border-subtle)] text-xs text-[var(--text-muted)]">
          {!collapsed && (
            <div className="space-y-1">
              <p className="font-medium text-[var(--text-secondary)] truncate">{user?.username}</p>
              <p className="truncate font-mono-tech text-[11px]">{user?.roles.join(', ')}</p>
            </div>
          )}
        </div>
      </aside>

      {/* Mobile Drawer */}
      <AnimatePresence>
        {mobileMenuOpen && (
          <motion.div
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            exit={{ opacity: 0 }}
            transition={{ duration: 0.16 }}
            className="fixed inset-0 z-40 lg:hidden bg-black/50 backdrop-blur-xs"
            onClick={() => setMobileMenuOpen(false)}
          >
            <motion.aside
              initial={{ x: -260 }}
              animate={{ x: 0 }}
              exit={{ x: -260 }}
              transition={{ duration: 0.22, ease: [0.32, 0.72, 0, 1] }}
              onClick={(e) => e.stopPropagation()}
              className="w-64 h-full bg-[var(--bg-surface)] border-r border-[var(--border-subtle)] flex flex-col"
            >
              <div className="h-14 px-4 flex items-center justify-between border-b border-[var(--border-subtle)]">
                <div className="flex items-center gap-2">
                  <Activity className="h-4 w-4 text-cyan-400" aria-hidden="true" />
                  <span className="font-semibold text-sm">PCWatch</span>
                </div>
                <button
                  type="button"
                  onClick={() => setMobileMenuOpen(false)}
                  aria-label="Close navigation menu"
                  className="p-1.5 rounded-lg text-[var(--text-muted)]"
                >
                  <X className="h-4 w-4" />
                </button>
              </div>
              {renderNavList(true)}
            </motion.aside>
          </motion.div>
        )}
      </AnimatePresence>

      {/* Main Column */}
      <div className="flex-1 flex flex-col min-w-0">
        <header className="h-14 sticky top-0 z-30 glass-bar border-b px-4 lg:px-6 flex items-center justify-between gap-3">
          <div className="flex items-center gap-3 min-w-0">
            <button
              type="button"
              onClick={() => setMobileMenuOpen(true)}
              aria-label="Open navigation menu"
              className="lg:hidden p-2 rounded-lg text-[var(--text-secondary)] hover:bg-[var(--bg-elevated)]"
            >
              <Menu className="h-4 w-4" />
            </button>
            <div className="min-w-0">
              <div className="flex items-center gap-1.5 text-xs text-[var(--text-muted)]">
                <span>PCWatch</span>
                <span>/</span>
                <span className="text-[var(--text-primary)] font-medium truncate">{sectionTitle}</span>
              </div>
            </div>
          </div>

          <div className="flex items-center gap-2 sm:gap-3">
            {/* Global Search */}
            <div className="relative hidden md:block w-56 xl:w-72">
              <Search
                className="h-3.5 w-3.5 text-[var(--text-muted)] absolute left-3 top-1/2 -translate-y-1/2"
                aria-hidden="true"
              />
              <input
                ref={searchInputRef}
                type="search"
                aria-label="Global PC search"
                value={globalSearch}
                onChange={(e) => {
                  onGlobalSearchChange(e.target.value)
                  if (activeSection !== 'endpoints' && e.target.value.trim().length > 0) {
                    onNavigate('endpoints')
                  }
                }}
                placeholder="Search hostname, IP, asset... (Ctrl+K)"
                className="w-full h-8 pl-8 pr-3 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-primary)] placeholder:text-[var(--text-muted)] focus:border-cyan-500/60"
              />
            </div>

            {/* Freshness Indicator */}
            <div
              className="hidden sm:flex items-center gap-2 px-2.5 py-1 rounded-lg bg-[var(--bg-elevated)] border border-[var(--border-subtle)] text-xs text-[var(--text-secondary)]"
              title="Agent heartbeat cadence: 60s | ICMP probe cadence: 120s"
            >
              <span className="h-2 w-2 rounded-full bg-emerald-500 shrink-0" aria-hidden="true" />
              <span className="tabular-nums whitespace-nowrap">
                Refreshed {formatRelativeTime(lastRefreshedAt)}
              </span>
            </div>

            <Button
              variant="secondary"
              size="sm"
              onClick={onManualRefresh}
              loading={refreshing}
              aria-label="Refresh monitoring data"
              title="Refresh now"
            >
              {!refreshing && <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />}
              <span className="hidden xl:inline">Refresh</span>
            </Button>

            <Button
              variant="ghost"
              size="icon"
              onClick={cycleTheme}
              aria-label={`Theme: ${preference}. Click to switch theme`}
              title={`Theme: ${preference}`}
            >
              <ThemeIcon className="h-4 w-4" aria-hidden="true" />
            </Button>

            <Button
              variant="ghost"
              size="sm"
              onClick={logout}
              aria-label="Sign out"
              title="Sign out"
            >
              <LogOut className="h-4 w-4" aria-hidden="true" />
              <span className="hidden sm:inline">Sign out</span>
            </Button>
          </div>
        </header>

        <main className="flex-1 p-4 lg:p-6 max-w-[1600px] w-full mx-auto">{children}</main>
      </div>
    </div>
  )
}

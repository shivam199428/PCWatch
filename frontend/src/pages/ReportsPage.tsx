import { useEffect, useState } from 'react'
import { Download, Eye, FileSpreadsheet, FileText, Info } from 'lucide-react'
import { api, ApiError } from '@/lib/api'
import { useAuth } from '@/lib/auth'
import type {
  DepartmentDto,
  ExportFormat,
  LocationDto,
  ReportCategory,
  ReportPreviewResponse,
} from '@/types/pcwatch'
import { Button } from '@/components/ui/Button'
import { useToast } from '@/components/ui/Toast'

interface ReportsPageProps {
  departments: DepartmentDto[]
  locations: LocationDto[]
}

const CATEGORIES: { id: ReportCategory; label: string; supportsDateRange: boolean }[] = [
  { id: 'INVENTORY', label: 'Endpoint Inventory & Live Status', supportsDateRange: false },
  { id: 'AVAILABILITY', label: 'Endpoint Availability & Uptime', supportsDateRange: true },
  { id: 'AFTER_HOURS', label: 'After-Hours Activity', supportsDateRange: true },
  { id: 'NETWORK', label: 'Network ICMP Monitoring', supportsDateRange: true },
  { id: 'AGENT_HEALTH', label: 'Agent Health & Enrollment', supportsDateRange: false },
  { id: 'REMOTE_POWER', label: 'Remote Power Commands', supportsDateRange: true },
  { id: 'IMPORT_HISTORY', label: 'Inventory Import History', supportsDateRange: true },
]

const TIMEZONES = ['UTC', 'Asia/Kolkata', 'America/New_York', 'Europe/London', 'Asia/Singapore']

export function ReportsPage({ departments, locations }: ReportsPageProps) {
  const { user } = useAuth()
  const { pushToast } = useToast()

  const isDeptScoped =
    user?.roles.includes('DEPARTMENT_ADMIN') &&
    !user.roles.includes('SUPER_ADMIN') &&
    !user.roles.includes('IT_ADMIN') &&
    !user.roles.includes('MONITORING_OPERATOR') &&
    !user.roles.includes('AUDITOR')

  const todayStr = new Date().toISOString().slice(0, 10)
  const weekAgoStr = new Date(Date.now() - 7 * 86400_000).toISOString().slice(0, 10)

  const [category, setCategory] = useState<ReportCategory>('INVENTORY')
  const [format, setFormat] = useState<ExportFormat>('CSV')
  const [fromDate, setFromDate] = useState(weekAgoStr)
  const [toDate, setToDate] = useState(todayStr)
  const [departmentId, setDepartmentId] = useState(isDeptScoped && user?.departmentId ? user.departmentId : '')
  const [locationId, setLocationId] = useState('')
  const [timezone, setTimezone] = useState('UTC')

  const [preview, setPreview] = useState<ReportPreviewResponse | null>(null)
  const [loadingPreview, setLoadingPreview] = useState(false)
  const [exporting, setExporting] = useState(false)
  const [validationError, setValidationError] = useState<string | null>(null)

  useEffect(() => {
    if (isDeptScoped && user?.departmentId) {
      setDepartmentId(user.departmentId)
    }
  }, [isDeptScoped, user?.departmentId])

  const selectedMeta = CATEGORIES.find((c) => c.id === category)!

  const validateDates = (): boolean => {
    if (selectedMeta.supportsDateRange) {
      if (!fromDate || !toDate) {
        setValidationError('Both From Date and To Date are required.')
        return false
      }
      if (toDate < fromDate) {
        setValidationError('To Date must be on or after From Date.')
        return false
      }
      const diffDays = Math.floor((Date.parse(toDate) - Date.parse(fromDate)) / 86400_000) + 1
      if (diffDays > 366) {
        setValidationError('Date range cannot exceed 366 days.')
        return false
      }
    }
    setValidationError(null)
    return true
  }

  const handlePreview = async () => {
    if (!validateDates()) return
    setLoadingPreview(true)
    try {
      const res = await api.previewReport({
        category,
        fromDate: selectedMeta.supportsDateRange ? fromDate : undefined,
        toDate: selectedMeta.supportsDateRange ? toDate : undefined,
        departmentId: departmentId || undefined,
        locationId: locationId || undefined,
        timezone,
      })
      setPreview(res)
    } catch (err) {
      pushToast('Preview failed', err instanceof ApiError ? err.detail : undefined, 'error')
    } finally {
      setLoadingPreview(false)
    }
  }

  const handleExport = async () => {
    if (exporting || !validateDates()) return
    setExporting(true)
    try {
      const { blob, filename } = await api.exportReportFile({
        category,
        format,
        fromDate: selectedMeta.supportsDateRange ? fromDate : undefined,
        toDate: selectedMeta.supportsDateRange ? toDate : undefined,
        departmentId: departmentId || undefined,
        locationId: locationId || undefined,
        timezone,
      })
      const url = URL.createObjectURL(blob)
      const a = document.createElement('a')
      a.href = url
      a.download = filename
      document.body.appendChild(a)
      a.click()
      a.remove()
      URL.revokeObjectURL(url)
      pushToast('Report exported', `${filename} downloaded`, 'success')
    } catch (err) {
      pushToast('Export failed', err instanceof ApiError ? err.detail : undefined, 'error')
    } finally {
      setExporting(false)
    }
  }

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-xl font-bold tracking-tight text-slate-900 dark:text-white">
          Enterprise Reports &amp; Exports
        </h1>
        <p className="text-xs text-slate-500 dark:text-slate-400">
          Generate formula-injection-safe UTF-8 CSV and streaming XLSX reports scoped to your RBAC &amp; department permissions.
        </p>
      </div>

      <section className="surface-panel rounded-2xl p-5 space-y-4" aria-label="Report Configuration">
        <div className="grid grid-cols-1 gap-4 md:grid-cols-3">
          <div>
            <label htmlFor="report-category" className="mb-1 block text-xs font-medium text-slate-700 dark:text-slate-300">
              Report Category
            </label>
            <select
              id="report-category"
              value={category}
              onChange={(e) => {
                setCategory(e.target.value as ReportCategory)
                setPreview(null)
              }}
              className="w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-xs text-slate-900 dark:border-slate-700 dark:bg-slate-950 dark:text-slate-100"
            >
              {CATEGORIES.map((c) => (
                <option key={c.id} value={c.id}>
                  {c.label}
                </option>
              ))}
            </select>
          </div>

          <div>
            <label htmlFor="report-dept" className="mb-1 block text-xs font-medium text-slate-700 dark:text-slate-300">
              Department
            </label>
            <select
              id="report-dept"
              value={departmentId}
              disabled={Boolean(isDeptScoped)}
              onChange={(e) => setDepartmentId(e.target.value)}
              className="w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-xs text-slate-900 disabled:opacity-60 dark:border-slate-700 dark:bg-slate-950 dark:text-slate-100"
            >
              {!isDeptScoped && <option value="">All Departments</option>}
              {departments.map((d) => (
                <option key={d.departmentId} value={d.departmentId}>
                  {d.code} — {d.name}
                </option>
              ))}
            </select>
          </div>

          <div>
            <label htmlFor="report-loc" className="mb-1 block text-xs font-medium text-slate-700 dark:text-slate-300">
              Location
            </label>
            <select
              id="report-loc"
              value={locationId}
              onChange={(e) => setLocationId(e.target.value)}
              className="w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-xs text-slate-900 dark:border-slate-700 dark:bg-slate-950 dark:text-slate-100"
            >
              <option value="">All Locations</option>
              {locations.map((l) => (
                <option key={l.locationId} value={l.locationId}>
                  {l.code} — {l.name}
                </option>
              ))}
            </select>
          </div>
        </div>

        <div className="grid grid-cols-1 gap-4 md:grid-cols-4">
          <div>
            <label htmlFor="report-from" className="mb-1 block text-xs font-medium text-slate-700 dark:text-slate-300">
              From Date
            </label>
            <input
              id="report-from"
              type="date"
              disabled={!selectedMeta.supportsDateRange}
              value={fromDate}
              onChange={(e) => setFromDate(e.target.value)}
              className="w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-xs text-slate-900 disabled:opacity-50 dark:border-slate-700 dark:bg-slate-950 dark:text-slate-100"
            />
          </div>
          <div>
            <label htmlFor="report-to" className="mb-1 block text-xs font-medium text-slate-700 dark:text-slate-300">
              To Date
            </label>
            <input
              id="report-to"
              type="date"
              disabled={!selectedMeta.supportsDateRange}
              value={toDate}
              onChange={(e) => setToDate(e.target.value)}
              className="w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-xs text-slate-900 disabled:opacity-50 dark:border-slate-700 dark:bg-slate-950 dark:text-slate-100"
            />
          </div>
          <div>
            <label htmlFor="report-tz" className="mb-1 block text-xs font-medium text-slate-700 dark:text-slate-300">
              Reporting Timezone
            </label>
            <select
              id="report-tz"
              value={timezone}
              onChange={(e) => setTimezone(e.target.value)}
              className="w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-xs text-slate-900 dark:border-slate-700 dark:bg-slate-950 dark:text-slate-100"
            >
              {TIMEZONES.map((tz) => (
                <option key={tz} value={tz}>
                  {tz}
                </option>
              ))}
            </select>
          </div>
          <div>
            <span className="mb-1 block text-xs font-medium text-slate-700 dark:text-slate-300">Export Format</span>
            <div className="grid grid-cols-2 gap-1.5 rounded-xl bg-slate-100 p-1 dark:bg-slate-800">
              <button
                type="button"
                onClick={() => setFormat('CSV')}
                className={`flex items-center justify-center gap-1 rounded-lg py-1.5 text-xs font-medium ${
                  format === 'CSV'
                    ? 'bg-white text-slate-900 shadow-xs dark:bg-slate-900 dark:text-white'
                    : 'text-slate-500'
                }`}
              >
                <FileText className="h-3.5 w-3.5" /> CSV
              </button>
              <button
                type="button"
                onClick={() => setFormat('XLSX')}
                className={`flex items-center justify-center gap-1 rounded-lg py-1.5 text-xs font-medium ${
                  format === 'XLSX'
                    ? 'bg-white text-slate-900 shadow-xs dark:bg-slate-900 dark:text-white'
                    : 'text-slate-500'
                }`}
              >
                <FileSpreadsheet className="h-3.5 w-3.5" /> XLSX
              </button>
            </div>
          </div>
        </div>

        <div className="flex flex-wrap items-center justify-between gap-3 pt-1">
          <div className="flex items-center gap-2 text-xs text-slate-500 dark:text-slate-400">
            <Info className="h-4 w-4 text-sky-500 shrink-0" />
            <span>Maximum export size: 50,000 rows · Maximum date span: 366 days.</span>
          </div>
          <div className="flex items-center gap-2">
            <Button variant="secondary" size="sm" onClick={handlePreview} disabled={loadingPreview}>
              <Eye className="h-3.5 w-3.5" /> {loadingPreview ? 'Loading...' : 'Preview (Top 100)'}
            </Button>
            <Button variant="primary" size="sm" onClick={handleExport} disabled={exporting}>
              <Download className="h-3.5 w-3.5" /> {exporting ? `Exporting ${format}...` : `Export ${format}`}
            </Button>
          </div>
        </div>

        {validationError && (
          <p className="text-xs font-medium text-rose-600 dark:text-rose-400" role="alert">
            {validationError}
          </p>
        )}
      </section>

      {preview && (
        <section className="surface-panel rounded-2xl p-5" aria-label="Report Preview">
          <div className="mb-3 flex items-center justify-between text-xs">
            <span className="font-semibold text-slate-900 dark:text-slate-100">
              {preview.categoryName} ({preview.totalRows} row{preview.totalRows === 1 ? '' : 's'} shown
              {preview.truncatedForPreview ? ', more available in export' : ''})
            </span>
            <span className="font-mono text-slate-400">TZ: {preview.timezone}</span>
          </div>
          <div className="overflow-x-auto max-h-[50vh]">
            <table className="w-full text-left text-xs">
              <thead>
                <tr className="border-b border-slate-200 text-slate-500 dark:border-slate-800 dark:text-slate-400">
                  {preview.columns.map((c) => (
                    <th key={c} className="py-2 pr-3 font-medium whitespace-nowrap">
                      {c}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100 dark:divide-slate-800/70">
                {preview.rows.map((row, idx) => (
                  <tr key={idx}>
                    {row.map((val, cIdx) => (
                      <td key={cIdx} className="py-2 pr-3 whitespace-nowrap text-slate-700 dark:text-slate-200">
                        {val || '—'}
                      </td>
                    ))}
                  </tr>
                ))}
                {preview.rows.length === 0 && (
                  <tr>
                    <td colSpan={preview.columns.length} className="py-8 text-center text-slate-500">
                      No matching records for the selected filters.
                    </td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
        </section>
      )}
    </div>
  )
}

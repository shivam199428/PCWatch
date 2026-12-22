package com.pcwatch.backend.report;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class ReportDtos {

    private ReportDtos() {
    }

    public enum ReportCategory {
        INVENTORY("Endpoint Inventory Report", "inventory"),
        AVAILABILITY("Endpoint Availability & Uptime Report", "availability"),
        AFTER_HOURS("After-Hours Activity Report", "after-hours"),
        NETWORK("Network ICMP Monitoring Report", "network"),
        AGENT_HEALTH("Agent Health & Enrollment Report", "agent-health"),
        REMOTE_POWER("Remote Power Command Report", "remote-power"),
        IMPORT_HISTORY("Inventory Import History Report", "import-history");

        private final String displayName;
        private final String fileSlug;

        ReportCategory(String displayName, String fileSlug) {
            this.displayName = displayName;
            this.fileSlug = fileSlug;
        }

        public String displayName() {
            return displayName;
        }

        public String fileSlug() {
            return fileSlug;
        }
    }

    public enum ExportFormat {
        CSV,
        XLSX
    }

    public record ReportFilter(
            ReportCategory category,
            LocalDate fromDate,
            LocalDate toDate,
            UUID departmentId,
            UUID locationId,
            UUID pcId,
            String osFamily,
            String agentStatus,
            String networkStatus,
            String overallStatus,
            String commandStatus,
            String timezone
    ) {
    }

    public record ReportCategoryMeta(
            String id,
            String name,
            boolean supportsDateRange,
            int maxExportRows,
            int maxRangeDays
    ) {
    }

    public record ReportPreviewResponse(
            String category,
            String categoryName,
            String timezone,
            int totalRows,
            int previewLimit,
            boolean truncatedForPreview,
            List<String> columns,
            List<List<String>> rows
    ) {
    }
}

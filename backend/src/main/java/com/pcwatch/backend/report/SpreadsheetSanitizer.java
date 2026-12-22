package com.pcwatch.backend.report;

import java.util.Set;

public final class SpreadsheetSanitizer {

    private static final Set<Character> DANGEROUS_PREFIXES = Set.of('=', '+', '-', '@', '\t', '\r');

    private SpreadsheetSanitizer() {
    }

    /**
     * Neutralizes spreadsheet formula injection by prefixing untrusted text that starts
     * with dangerous formula characters (=, +, -, @, tab, CR) with a leading apostrophe.
     */
    public static String sanitizeCell(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        char first = value.charAt(0);
        if (DANGEROUS_PREFIXES.contains(first)) {
            return "'" + value;
        }
        // Also guard against leading spaces followed by a formula prefix
        String trimmed = value.stripLeading();
        if (!trimmed.isEmpty() && DANGEROUS_PREFIXES.contains(trimmed.charAt(0))) {
            return "'" + value;
        }
        return value;
    }

    /**
     * Produces a safe Content-Disposition filename containing only [A-Za-z0-9._-].
     */
    public static String safeFilename(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "pcwatch-report";
        }
        String sanitized = rawName.replaceAll("[^A-Za-z0-9._-]", "_");
        return sanitized.isBlank() ? "pcwatch-report" : sanitized;
    }
}

package com.pcwatch.backend.inventory;

import java.util.Locale;
import java.util.regex.Pattern;

public final class InventoryValidation {

    private static final Pattern IPV4_PATTERN = Pattern.compile(
            "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$");
    private static final Pattern MAC_PATTERN = Pattern.compile(
            "^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$");

    private InventoryValidation() {
    }

    public static boolean isValidIpv4(String ip) {
        return ip != null && IPV4_PATTERN.matcher(ip.trim()).matches();
    }

    public static boolean isValidMac(String mac) {
        return mac != null && MAC_PATTERN.matcher(mac.trim()).matches();
    }

    public static String normalizeMac(String mac) {
        if (mac == null || mac.isBlank()) {
            return null;
        }
        return mac.trim().replace('-', ':').toLowerCase(Locale.ROOT);
    }

    public static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static OsFamily parseOsFamily(String raw) {
        if (raw == null || raw.isBlank()) {
            return OsFamily.UNKNOWN;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (upper.contains("WIN")) {
            return OsFamily.WINDOWS;
        }
        if (upper.contains("LINUX") || upper.contains("UBUNTU") || upper.contains("RHEL")
                || upper.contains("CENTOS") || upper.contains("DEBIAN") || upper.contains("FEDORA")) {
            return OsFamily.LINUX;
        }
        return OsFamily.valueOf(upper);
    }
}

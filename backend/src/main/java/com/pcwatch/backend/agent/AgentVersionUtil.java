package com.pcwatch.backend.agent;

import java.util.ArrayList;
import java.util.List;

public final class AgentVersionUtil {

    private AgentVersionUtil() {
    }

    /**
     * Compares dotted numeric version prefixes (e.g. "0.5.0-phase5" vs "0.5.0").
     * Returns negative if actual < minimum, 0 if equal, positive if actual > minimum.
     */
    public static int compareVersions(String actual, String minimum) {
        List<Integer> a = parseNumericParts(actual);
        List<Integer> m = parseNumericParts(minimum);
        int len = Math.max(a.size(), m.size());
        for (int i = 0; i < len; i++) {
            int av = i < a.size() ? a.get(i) : 0;
            int mv = i < m.size() ? m.get(i) : 0;
            if (av != mv) {
                return Integer.compare(av, mv);
            }
        }
        return 0;
    }

    public static boolean isAtLeast(String actual, String minimum) {
        if (minimum == null || minimum.isBlank()) {
            return true;
        }
        if (actual == null || actual.isBlank()) {
            return false;
        }
        return compareVersions(actual, minimum) >= 0;
    }

    private static List<Integer> parseNumericParts(String version) {
        String core = version.trim();
        int dashIdx = core.indexOf('-');
        if (dashIdx >= 0) {
            core = core.substring(0, dashIdx);
        }
        String[] parts = core.split("\\.");
        List<Integer> nums = new ArrayList<>(parts.length);
        for (String p : parts) {
            String digits = p.replaceAll("[^0-9]", "");
            nums.add(digits.isEmpty() ? 0 : Integer.parseInt(digits));
        }
        return nums;
    }
}

package com.hoyin1600p.cma.baritone;

import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Sanitizes JVM/mod-loader class resource URLs ({@code jar:}, {@code union:}, Fabric Knot, {@code module:})
 * to the containing archive basename without leaking user-home paths or returning {@code BaritoneAPI.class}.
 */
public final class BaritoneRuntimeUrls {
    private static final String[] STRIP_SCHEMES = {
            "jar:",
            "union:",
            "file:",
            "zip:",
            "nested:"
    };

    private BaritoneRuntimeUrls() {
    }

    public static String containingArchive(URL url) {
        return url == null ? "" : containingArchive(url.toString());
    }

    public static String containingArchive(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        String value = rawUrl.trim();

        if (startsWithIgnoreCase(value, "module:")) {
            String rest = value.substring("module:".length());
            while (rest.startsWith("/")) {
                rest = rest.substring(1);
            }
            int end = findModuleEnd(rest);
            String moduleName = end >= 0 ? rest.substring(0, end) : rest;
            moduleName = stripUnionSuffix(moduleName).trim();
            return moduleName.isEmpty() ? "unknown" : "module:" + moduleName;
        }

        int bangSlash = value.lastIndexOf("!/");
        boolean hadArchiveSeparator = bangSlash >= 0;
        if (hadArchiveSeparator) {
            value = value.substring(0, bangSlash);
        }

        int queryIndex = value.indexOf('?');
        if (queryIndex >= 0) {
            value = value.substring(0, queryIndex);
        }
        int fragmentIndex = value.indexOf('#');
        if (fragmentIndex >= 0) {
            value = value.substring(0, fragmentIndex);
        }

        value = stripSchemes(value);
        value = value.replace('\\', '/');
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }

        if (!hadArchiveSeparator && endsWithIgnoreCase(value, ".class")) {
            int baritonePkg = lastIndexOfIgnoreCase(value, "/baritone/");
            if (baritonePkg >= 0) {
                value = value.substring(0, baritonePkg);
            } else {
                int lastSlash = value.lastIndexOf('/');
                value = lastSlash >= 0 ? value.substring(0, lastSlash) : "";
            }
            while (value.endsWith("/")) {
                value = value.substring(0, value.length() - 1);
            }
        }

        int lastSlash = value.lastIndexOf('/');
        String base = lastSlash >= 0 ? value.substring(lastSlash + 1) : value;
        while (base.startsWith("!")) {
            base = base.substring(1);
        }
        base = stripUnionSuffix(base).trim();

        if (base.isEmpty() || endsWithIgnoreCase(base, ".class") || base.contains(":")) {
            return "unknown";
        }
        return base;
    }

    public static List<String> sanitizeAll(List<String> rawUrls) {
        if (rawUrls == null || rawUrls.isEmpty()) {
            return List.of();
        }
        List<String> sanitized = new ArrayList<>(rawUrls.size());
        for (String url : rawUrls) {
            String archive = containingArchive(url);
            sanitized.add(archive.isEmpty() ? "unknown" : archive);
        }
        return Collections.unmodifiableList(sanitized);
    }

    public static String duplicateRuntimeError(List<String> rawUrls) {
        List<String> sanitized = sanitizeAll(rawUrls);
        return "Expected exactly one Baritone runtime, found " + sanitized.size() + ": " + sanitized;
    }

    private static String stripSchemes(String input) {
        String value = input;
        boolean stripped;
        do {
            stripped = false;
            for (String scheme : STRIP_SCHEMES) {
                if (startsWithIgnoreCase(value, scheme)) {
                    value = value.substring(scheme.length());
                    stripped = true;
                    break;
                }
            }
        } while (stripped);
        return value;
    }

    private static String stripUnionSuffix(String input) {
        String value = input;
        while (true) {
            int marker = lastIndexOfIgnoreCase(value, "%23");
            if (marker < 0 || marker + 3 >= value.length()) {
                return value;
            }
            boolean allDigits = true;
            for (int i = marker + 3; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c < '0' || c > '9') {
                    allDigits = false;
                    break;
                }
            }
            if (!allDigits) {
                return value;
            }
            value = value.substring(0, marker);
        }
    }

    private static int findModuleEnd(String input) {
        int best = -1;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '/' || c == '\\' || c == '?' || c == '#' || c == '!') {
                best = i;
                break;
            }
        }
        return best;
    }

    private static boolean startsWithIgnoreCase(String value, String prefix) {
        return value.length() >= prefix.length()
                && value.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static boolean endsWithIgnoreCase(String value, String suffix) {
        return value.length() >= suffix.length()
                && value.regionMatches(true, value.length() - suffix.length(), suffix, 0, suffix.length());
    }

    private static int lastIndexOfIgnoreCase(String value, String needle) {
        int maxStart = value.length() - needle.length();
        for (int i = maxStart; i >= 0; i--) {
            if (value.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }
}

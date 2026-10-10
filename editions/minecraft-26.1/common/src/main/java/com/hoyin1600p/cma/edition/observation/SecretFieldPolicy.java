package com.hoyin1600p.cma.edition.observation;

import java.util.regex.Pattern;

/** Pure policy for values that must not appear in semantic observations. */
public final class SecretFieldPolicy {
    public static final String REDACTED = "<redacted>";
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)(pass(word|wd|phrase|code)?|secret|token|api[ _-]?key|oauth|credential|masked|private[ _-]?key|auth|pin\\b)");

    private SecretFieldPolicy() {
    }

    public static boolean isSecret(boolean modSubclass, String className, String label, String value, String rendered) {
        if (modSubclass && className != null && SENSITIVE.matcher(simpleName(className)).find()) {
            return true;
        }
        if (label != null && SENSITIVE.matcher(label).find()) {
            return true;
        }
        return value != null && !value.isEmpty() && rendered != null && !rendered.equals(value);
    }

    private static String simpleName(String className) {
        int separator = Math.max(className.lastIndexOf('.'), className.lastIndexOf('$'));
        return separator < 0 ? className : className.substring(separator + 1);
    }
}

package com.hoyin1600p.cma.observation;

import java.util.regex.Pattern;

/** Pure decision for whether a text field's value is a secret that CMA output and evidence must never contain. */
public final class SecretFieldPolicy {
    public static final String REDACTED = "<redacted>";
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)(pass(word|wd|phrase|code)?|secret|token|api[ _-]?key|oauth|credential|masked|private[ _-]?key|auth|pin\\b)");

    private SecretFieldPolicy() {
    }

    /**
     * Secret when a mod subclass is named like a masked/password field, its label names a secret, or its formatter
     * renders something other than the stored value (masking). Over-redaction is the safe failure.
     */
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

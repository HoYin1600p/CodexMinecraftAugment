package com.hoyin1600p.cma.edition.screens;

import java.util.regex.Pattern;

/** Unknown custom fields and formatted fields are conservatively redacted. */
public final class TextFieldPrivacy {
    public static final String REDACTED = "<redacted>";
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)(pass(word|wd|phrase|code)?|secret|token|api[ _-]?key|oauth|credential|masked|private[ _-]?key|auth|pin\\b)");
    private TextFieldPrivacy() { }

    public static boolean redact(boolean custom, boolean formatted, String label) {
        return custom || formatted || label != null && SENSITIVE.matcher(label).find();
    }
}

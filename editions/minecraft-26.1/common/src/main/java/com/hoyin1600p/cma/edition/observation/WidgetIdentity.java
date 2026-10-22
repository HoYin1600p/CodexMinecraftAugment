package com.hoyin1600p.cma.edition.observation;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Stable semantic identity changes with the target's label, path, class and bounds. */
public final class WidgetIdentity {
    private WidgetIdentity() {
    }

    public static String elementId(String screenClass, String type, String text, String path, String className,
                                   Integer x, Integer y, Integer width, Integer height) {
        String label = slug(text.isBlank() ? simpleName(className) : text);
        String identity = screenClass + '|' + type + '|' + text + '|' + path + '|'
                + className + '|' + x + '|' + y + '|' + width + '|' + height;
        return slug(simpleName(screenClass)) + '.' + type + '.' + label + '.' + hash(identity).substring(0, 12);
    }

    public static String hash(String value) {
        return ObservationImageEncoder.sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String slug(String value) {
        String normalized = value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (normalized.isBlank()) {
            normalized = "element";
        }
        return normalized.length() > 32 ? normalized.substring(0, 32) : normalized;
    }

    private static String simpleName(String value) {
        int separator = value.lastIndexOf('.');
        String simple = separator < 0 ? value : value.substring(separator + 1);
        return simple.isBlank() ? "element" : simple;
    }
}

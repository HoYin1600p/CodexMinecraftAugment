package com.hoyin1600p.cma.edition.screens;

import java.util.List;
import java.util.function.Predicate;

/** Shared exact-match and current-index selection without fuzzy fallback (Java 17). */
public final class ExactSelection {
    private ExactSelection() { }

    public static <T> T select(List<T> entries, Integer index, Predicate<T> matches, boolean only) {
        if (index != null) {
            if (index < 0 || index >= entries.size()) throw new IllegalArgumentException("Index outside the current list: " + index);
            return entries.get(index);
        }
        List<T> found = only ? entries : entries.stream().filter(matches).toList();
        if (found.size() != 1) throw new IllegalArgumentException("Expected one exact matching entry, found " + found.size());
        return found.get(0);
    }
}

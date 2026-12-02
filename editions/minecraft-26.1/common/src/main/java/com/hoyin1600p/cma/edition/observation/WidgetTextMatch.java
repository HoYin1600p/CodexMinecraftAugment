package com.hoyin1600p.cma.edition.observation;

import java.util.Collection;
import java.util.Optional;

/** Finds the widget {@code observe.click_text} clicks: the first visible, active one whose text equals, case ignored. */
public final class WidgetTextMatch {
    private WidgetTextMatch() {
    }

    public static Optional<String> firstElementId(Collection<WidgetInspector.WidgetInfo> widgets, String text) {
        if (text == null) {
            return Optional.empty();
        }
        String wanted = text.trim();
        if (wanted.isEmpty()) {
            return Optional.empty();
        }
        return widgets.stream()
                .filter(widget -> widget.visible() && widget.active())
                .filter(widget -> widget.text() != null && widget.text().trim().equalsIgnoreCase(wanted))
                .map(WidgetInspector.WidgetInfo::id)
                .findFirst();
    }
}

package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.observation.RenderedTextLog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code screen.inspect} with the Forge 1.18.2 arguments: {@code actionableOnly} filters the widget list and
 * {@code includeText} arms {@link RenderedTextLog} for the next {@code frames} rendered frames, then adds
 * {@code textCapture} and {@code text} (text, item icons and tooltip lines that mod screens draw without widgets).
 * Minecraft-independent, so every edition shares this one source; each edition supplies its own widget reader.
 */
final class ScreenTextInspect {
    /** The tick budget the Forge root waits for the requested frames before reporting {@code no_frame}. */
    static final int MAX_WAIT_TICKS = 20;

    private ScreenTextInspect() {
    }

    @FunctionalInterface
    interface Reader {
        Map<String, Object> read(ActionContext context);
    }

    static ActionRun start(ActionContext context, boolean screenOpen, Reader reader, boolean actionableOnly,
                           boolean includeText, int frames) {
        if (includeText) {
            if (!screenOpen) {
                return ActionRun.completed(ActionOutcome.failure("No Minecraft screen is open"));
            }
            RenderedTextLog.armFrames(frames);
        }
        return new ActionRun() {
            private int ticks;

            @Override
            public ActionOutcome tick(ActionContext tickContext) {
                ticks++;
                if (includeText && !RenderedTextLog.framesComplete() && ticks < MAX_WAIT_TICKS) {
                    return null;
                }
                Map<String, Object> data = reader.read(tickContext);
                if (actionableOnly) {
                    filterActionable(data);
                }
                if (includeText) {
                    data.putAll(RenderedTextLog.take(RenderedTextLog.framesComplete()));
                }
                return ActionOutcome.success("Inspected current screen", data);
            }

            @Override
            public void cancel(ActionContext cancelContext) {
                if (includeText) {
                    RenderedTextLog.cancel();
                }
            }
        };
    }

    /** Keeps the widgets that have positive bounds and are active and visible when those flags are present. */
    @SuppressWarnings("unchecked")
    static void filterActionable(Map<String, Object> data) {
        if (!(data.get("widgets") instanceof List<?> widgets)) {
            return;
        }
        List<Object> kept = new ArrayList<>();
        for (Object widget : widgets) {
            if (widget instanceof Map<?, ?> entry
                    && entry.get("width") instanceof Number width && width.intValue() > 0
                    && entry.get("height") instanceof Number height && height.intValue() > 0
                    && !Boolean.FALSE.equals(entry.get("active"))
                    && !Boolean.FALSE.equals(entry.get("visible"))) {
                kept.add(widget);
            }
        }
        data.put("widgets", kept);
        data.put("widgetCount", kept.size());
    }
}

package com.hoyin1600p.cma.observation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Collects the text, item icons and tooltip lines drawn while a hover capture holds its frames, for
 * {@code observe.hover_capture includeText}. Minecraft-independent: every edition compiles this one source and
 * feeds it from its own render hooks (font, item icon and tooltip), so the response has the same shape everywhere.
 * The Forge 1.18.2 root keeps its own {@code RenderedTextRecorder} (also used by {@code screen.inspect}).
 *
 * <p>All calls happen on the client render thread; the flag is volatile so the hooks cost one read when idle.
 */
public final class RenderedTextLog {
    /** Largest number of distinct entries kept per capture. */
    public static final int MAX_ENTRIES = 500;

    private static volatile boolean recording;
    private static int tooltipDepth;
    private static int fontCalls;
    private static boolean truncated;
    private static boolean armed;
    private static boolean frameMode;
    private static int framesWanted;
    private static int framesDone;
    private static int screenDepth;
    private static boolean screenDrawn;
    private static final List<Map<String, Object>> ENTRIES = new ArrayList<>();
    private static final Set<String> SEEN = new HashSet<>();

    private RenderedTextLog() {
    }

    /** Starts a new capture and discards any earlier one. Recording itself is switched with {@link #setRecording}. */
    public static synchronized void arm() {
        ENTRIES.clear();
        SEEN.clear();
        tooltipDepth = 0;
        fontCalls = 0;
        truncated = false;
        frameMode = false;
        screenDepth = 0;
        armed = true;
        recording = false;
    }

    /** Opens or closes the recording window around one rendered frame of the held hover. */
    public static synchronized void setRecording(boolean on) {
        recording = on && armed;
        if (!on) {
            tooltipDepth = 0;
        }
    }

    public static boolean recording() {
        return recording;
    }

    /**
     * Starts a capture of the next {@code frames} (1 to 5) whole rendered frames, for {@code screen.inspect
     * includeText}. {@link #frameStart} and {@link #frameEnd} bracket each frame; the in-game HUD is skipped by keeping only what is drawn between
     * {@link #screenStart} and {@link #screenEnd} so only the open screen's own text and items remain.
     */
    public static synchronized void armFrames(int frames) {
        arm();
        frameMode = true;
        screenDrawn = false;
        framesWanted = Math.max(1, Math.min(5, frames));
        framesDone = 0;
    }

    /** A frame is about to render (start of the client's render tick). */
    public static synchronized void frameStart() {
        if (frameMode && armed && framesDone < framesWanted) {
            recording = true;
        }
    }

    /** The frame finished rendering. */
    public static synchronized void frameEnd() {
        if (frameMode && recording) {
            recording = false;
            tooltipDepth = 0;
            screenDepth = 0;
            // A frame without a screen draw (for example a frame between screens) is not counted.
            if (screenDrawn) {
                framesDone++;
            }
            screenDrawn = false;
        }
    }

    public static synchronized boolean framesComplete() {
        return frameMode && framesDone >= framesWanted;
    }

    public static synchronized int framesRecorded() {
        return framesDone;
    }

    /** The open screen starts drawing; in frame mode only text and items drawn inside this scope are kept. */
    public static synchronized void screenStart() {
        if (recording) {
            screenDepth++;
            screenDrawn = true;
        }
    }

    public static synchronized void screenEnd() {
        if (screenDepth > 0) {
            screenDepth--;
        }
    }

    public static synchronized void cancel() {
        armed = false;
        recording = false;
        frameMode = false;
        screenDepth = 0;
        ENTRIES.clear();
        SEEN.clear();
    }

    public static void tooltipStart() {
        if (recording) {
            synchronized (RenderedTextLog.class) {
                tooltipDepth++;
            }
        }
    }

    public static void tooltipEnd() {
        if (recording) {
            synchronized (RenderedTextLog.class) {
                if (tooltipDepth > 0) {
                    tooltipDepth--;
                }
            }
        }
    }

    /** One drawn string at GUI coordinates (already transformed by the pose in effect). */
    public static void text(String text, double x, double y, int color) {
        if (!recording || text == null) {
            return;
        }
        synchronized (RenderedTextLog.class) {
            if (frameMode && screenDepth == 0) {
                return;
            }
            fontCalls++;
            add(tooltipDepth > 0 ? "tooltip" : "font", text, x, y, color & 0xFFFFFF);
        }
    }

    /** One item icon; {@code id} is the registry id. */
    public static void item(String id, int count, double x, double y) {
        if (!recording || id == null) {
            return;
        }
        synchronized (RenderedTextLog.class) {
            if (frameMode && screenDepth == 0) {
                return;
            }
            add("item", id + (count > 1 ? " x" + count : ""), x, y, 0);
        }
    }

    private static void add(String source, String text, double x, double y, int color) {
        String trimmed = text.strip();
        if (trimmed.isEmpty()) {
            return;
        }
        int guiX = (int) Math.round(x);
        int guiY = (int) Math.round(y);
        // Shadowed text and repeated frames draw the same string at the same place.
        if (!SEEN.add(source + '|' + trimmed + '|' + guiX + '|' + guiY)) {
            return;
        }
        if (ENTRIES.size() >= MAX_ENTRIES) {
            truncated = true;
            return;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("source", source);
        entry.put("text", trimmed);
        entry.put("x", guiX);
        entry.put("y", guiY);
        entry.put("color", color);
        ENTRIES.add(entry);
    }

    /**
     * Ends the capture and returns its response fields: {@code textCapture} (no_frame, no_font_calls, truncated or
     * complete) and {@code text}, sorted top to bottom, left to right.
     *
     * @param frameRendered whether at least one hover frame was recorded
     */
    public static synchronized Map<String, Object> take(boolean frameRendered) {
        List<Map<String, Object>> sorted = new ArrayList<>(ENTRIES);
        sorted.sort(Comparator.<Map<String, Object>>comparingInt(entry -> (Integer) entry.get("y"))
                .thenComparingInt(entry -> (Integer) entry.get("x")));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("textCapture", !frameRendered ? "no_frame" : truncated ? "truncated" : fontCalls == 0 ? "no_font_calls" : "complete");
        data.put("text", sorted);
        cancel();
        return data;
    }
}

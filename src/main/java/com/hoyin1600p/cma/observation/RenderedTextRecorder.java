package com.hoyin1600p.cma.observation;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Matrix4f;
import com.mojang.math.Vector4f;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Records text, items and tooltips drawn while the open screen renders, for {@code screen.inspect includeText}.
 * Mod screens often draw labels, tabs and tooltips directly with {@code Font} and {@code ItemRenderer}, which
 * the widget inspector cannot see. Recording is armed for a bounded number of frames and is otherwise a single
 * volatile check in the render hooks. All calls happen on the client render thread.
 */
public final class RenderedTextRecorder {
    public static final int MAX_ENTRIES = 500;

    private static volatile boolean recording;
    private static boolean includeOverlays;
    private static int framesRequested;
    private static int framesRecorded;
    private static int tooltipDepth;
    private static boolean truncated;
    private static int fontCalls;
    private static int overlayEntriesOmitted;
    private static final List<Entry> ENTRIES = new ArrayList<>();
    private static final Set<String> SEEN = new HashSet<>();

    private RenderedTextRecorder() {
    }

    public record Entry(String source, String text, int x, int y, int color) {
    }

    public record Capture(List<Entry> entries, int framesRecorded, boolean truncated, int fontCalls,
                          int overlayEntriesOmitted) {
        public Capture(List<Entry> entries, int framesRecorded, boolean truncated, int fontCalls) {
            this(entries, framesRecorded, truncated, fontCalls, 0);
        }
    }

    /** Starts a new capture of the next {@code frames} screen renders, discarding any previous one. */
    public static synchronized void arm(int frames) {
        arm(frames, false);
    }

    /**
     * @param overlays also record what other mods draw in their post-draw handlers (for example JEI's ingredient
     *                 list, which adds hundreds of item entries to every screen)
     */
    public static synchronized void arm(int frames, boolean overlays) {
        includeOverlays = overlays;
        ENTRIES.clear();
        SEEN.clear();
        framesRequested = Math.max(1, Math.min(5, frames));
        framesRecorded = 0;
        truncated = false;
        fontCalls = 0;
        overlayEntriesOmitted = 0;
        tooltipDepth = 0;
    }

    public static synchronized void cancel() {
        framesRequested = 0;
        recording = false;
    }

    public static synchronized boolean complete() {
        return framesRequested > 0 && framesRecorded >= framesRequested;
    }

    public static synchronized Capture take() {
        List<Entry> sorted = new ArrayList<>(ENTRIES);
        sorted.sort(Comparator.comparingInt(Entry::y).thenComparingInt(Entry::x));
        Capture capture = new Capture(List.copyOf(sorted), framesRecorded, truncated, fontCalls, overlayEntriesOmitted);
        cancel();
        ENTRIES.clear();
        SEEN.clear();
        return capture;
    }

    /** Screen draw started (Forge DrawScreenEvent.Pre, highest priority). */
    public static synchronized void screenDrawStart() {
        recording = framesRequested > 0 && framesRecorded < framesRequested;
    }

    /** The screen itself has drawn (DrawScreenEvent.Post, highest priority); other mods' overlays follow. */
    public static synchronized void screenContentDrawn() {
        if (!includeOverlays) {
            screenDrawEnd();
        }
    }

    /** Screen draw finished, including other mods' post handlers (DrawScreenEvent.Post, lowest priority). */
    public static synchronized void screenDrawEnd() {
        if (recording) {
            recording = false;
            framesRecorded++;
        }
    }

    public static boolean recording() {
        return recording;
    }

    public static void tooltipStart() {
        if (recording) tooltipDepth++;
    }

    public static void tooltipEnd() {
        if (recording && tooltipDepth > 0) tooltipDepth--;
    }

    public static void font(String text, float x, float y, int color, Matrix4f pose) {
        if (!recording || text == null) return;
        record(tooltipDepth > 0 ? "tooltip" : "font", text, x, y, color, pose);
    }

    public static void font(FormattedCharSequence sequence, float x, float y, int color, Matrix4f pose) {
        if (!recording || sequence == null) return;
        StringBuilder text = new StringBuilder();
        sequence.accept((index, style, codePoint) -> {
            text.appendCodePoint(codePoint);
            return true;
        });
        record(tooltipDepth > 0 ? "tooltip" : "font", text.toString(), x, y, color, pose);
    }

    public static void item(ItemStack stack, int x, int y) {
        if (!recording || stack == null || stack.isEmpty()) return;
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        String text = (key == null ? "unknown" : key.toString()) + (stack.getCount() > 1 ? " x" + stack.getCount() : "");
        record("item", text, x, y, 0, null);
    }

    private static synchronized void record(String source, String text, float x, float y, int color, Matrix4f pose) {
        if (source.equals("font") || source.equals("tooltip")) fontCalls++;
        String trimmed = text.strip();
        if (trimmed.isEmpty()) return;
        if (!includeOverlays && drawnByOverlay()) {
            overlayEntriesOmitted++;
            return;
        }
        Vector4f position = new Vector4f(x, y, 0.0F, 1.0F);
        if (pose != null) position.transform(pose);
        // Use the model-view stack top, not the last applied matrix: renderers such as JEI push a translation and
        // call renderGuiItem(stack, 0, 0) before applying it.
        position.transform(RenderSystem.getModelViewStack().last().pose());
        int guiX = Math.round(position.x());
        int guiY = Math.round(position.y());
        // Shadowed text and multi-frame captures repeat the same string at the same place.
        if (!SEEN.add(source + '|' + trimmed + '|' + guiX + '|' + guiY)) return;
        if (ENTRIES.size() >= MAX_ENTRIES) {
            truncated = true;
            return;
        }
        ENTRIES.add(new Entry(source, trimmed, guiX, guiY, color & 0xFFFFFF));
    }

    /**
     * Item-list overlays that draw inside the screen's own render pass (JEI's ingredient list and bookmarks draw
     * from the background event), so they cannot be cut off by event order. Only walked while recording.
     */
    private static final List<String> OVERLAY_PACKAGES = List.of("mezz.jei.common.gui.overlay.", "mezz.jei.gui.overlay.");
    private static final StackWalker STACK = StackWalker.getInstance();

    private static boolean drawnByOverlay() {
        return STACK.walk(frames -> frames.anyMatch(frame ->
                OVERLAY_PACKAGES.stream().anyMatch(frame.getClassName()::startsWith)));
    }

    /** Result fields for screen.inspect. */
    public static Map<String, Object> data(Capture capture, boolean frameRendered) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("textCapture", !frameRendered ? "no_frame"
                : capture.truncated() ? "truncated"
                : capture.fontCalls() == 0 ? "no_font_calls" : "complete");
        data.put("text", capture.entries());
        if (capture.overlayEntriesOmitted() > 0) {
            data.put("overlayEntriesOmitted", capture.overlayEntriesOmitted());
        }
        return data;
    }
}

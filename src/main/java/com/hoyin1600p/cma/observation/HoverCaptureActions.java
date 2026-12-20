package com.hoyin1600p.cma.observation;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.benchmark.BenchmarkIsolation;
import com.hoyin1600p.cma.control.ControlContext;
import com.hoyin1600p.cma.control.RenderHoverLease;
import com.hoyin1600p.cma.runtime.CmaRuntimePaths;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.Util;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** One screenshot taken after a stable rendered hover, not an event-only modifier pulse. */
public final class HoverCaptureActions {
    private static final int SCREEN_WAIT_TICKS = 20;
    private static Capture active;
    private HoverCaptureActions() { }

    public static ControlAction capture(Integer menuId, Integer slotIndex, Double x, Double y, int modifiers, int settleFrames) {
        return capture(menuId, slotIndex, x, y, modifiers, settleFrames, false);
    }

    /**
     * @param includeText also return the text, items and tooltip lines the screen drew while the hover was held
     *                    ({@code data.text}), recorded by the same hooks as {@code screen.inspect includeText}
     */
    public static ControlAction capture(Integer menuId, Integer slotIndex, Double x, Double y, int modifiers,
                                        int settleFrames, boolean includeText) {
        validate(menuId, slotIndex, x, y, modifiers, settleFrames);
        return new ControlAction() {
            public String type() { return "observe.hover_capture"; }
            public String describe() { return "Capture a rendered tooltip with bounded hover and modifiers"; }
            public ActionExecution start(ControlContext context) {
                if (active != null) throw new IllegalStateException("Hover capture is already active");
                if (BenchmarkIsolation.owned()) throw new IllegalStateException("Hover capture cannot interfere with a benchmark");
                if (context.minecraft().screen != null) return begin(context);
                // A screen opened by a just-submitted key or click appears on a later tick; wait for it briefly.
                return new ActionExecution() {
                    private int waited;
                    private Capture capture;

                    public ActionOutcome tick(ControlContext tick) {
                        if (capture == null) {
                            if (tick.minecraft().screen == null) {
                                if (++waited < SCREEN_WAIT_TICKS) return null;
                                throw new IllegalStateException("A screen must be open for hover capture (none appeared within "
                                        + SCREEN_WAIT_TICKS + " ticks)");
                            }
                            if (active != null) throw new IllegalStateException("Hover capture is already active");
                            capture = begin(tick);
                        }
                        return capture.tick(tick);
                    }

                    public void cancel(ControlContext cancel) {
                        if (capture != null) capture.cancel(cancel);
                    }
                };
            }

            private Capture begin(ControlContext context) {
                Capture capture = new Capture(context.minecraft(), menuId, slotIndex, x, y, modifiers, settleFrames, includeText);
                active = capture;
                return capture;
            }
        };
    }

    static void validate(Integer menuId, Integer slotIndex, Double x, Double y, int modifiers, int frames) {
        boolean slot = slotIndex != null;
        if (slot ? menuId == null || x != null || y != null : x == null || y == null) {
            throw new IllegalArgumentException("Specify menuId + slotIndex OR x + y (optional menuId guard), not both");
        }
        if (menuId != null && menuId < 0 || slot && slotIndex < 0 || modifiers < 0 || modifiers > 7 || frames < 2 || frames > 60
                || x != null && (!Double.isFinite(x) || x < 0) || y != null && (!Double.isFinite(y) || y < 0)) {
            throw new IllegalArgumentException("Invalid hover target, modifiers (0..7), or settleFrames (2..60)");
        }
    }

    public static void renderStart() { if (active != null) active.renderStart(); }
    public static void renderEnd() { if (active != null) active.renderEnd(); }
    public static void reset() { if (active != null) active.cancel(null); RenderHoverLease.clear(); }

    private static final class Capture implements ActionExecution {
        private final Minecraft minecraft;
        private final Screen screen;
        private final AbstractContainerMenu menu;
        private final boolean synchronizedMenu;
        private final Slot slot;
        private final ItemStack originalStack;
        private final int width, height, windowWidth, windowHeight, modifiers, settleFrames;
        private final boolean includeText;
        private final double x, y;
        private final long started = System.nanoTime();
        private final Path root = CmaRuntimePaths.currentInstance();
        private final String filename = "hover-" + UUID.randomUUID() + ".png";
        private final CompletableFuture<ActionOutcome> written = new CompletableFuture<>();
        private RenderHoverLease lease;
        private int renderedFrames;
        private boolean captured;
        private boolean renderInProgress;
        private boolean closed;
        private String failure;

        Capture(Minecraft minecraft, Integer menuId, Integer slotIndex, Double requestedX, Double requestedY, int modifiers, int frames,
                boolean includeText) {
            this.minecraft = minecraft; this.screen = minecraft.screen; this.includeText = includeText;
            if (screen == null) throw new IllegalStateException("A screen must be open for hover capture");
            menu = screen instanceof AbstractContainerScreen<?> container ? container.getMenu() : null;
            synchronizedMenu = menuId != null;
            if (menuId != null && (menu == null || menu.containerId != menuId)) throw new IllegalStateException("Synchronized menu ID does not match");
            if (synchronizedMenu && (minecraft.player == null || minecraft.player.containerMenu != menu)) {
                throw new IllegalStateException("Screen is not the synchronized player menu; use observed x/y without menuId for creative or custom screens");
            }
            width = screen.width; height = screen.height;
            windowWidth = minecraft.getWindow().getScreenWidth(); windowHeight = minecraft.getWindow().getScreenHeight();
            this.modifiers = modifiers; settleFrames = frames;
            if (slotIndex != null) {
                if (menu == null || slotIndex >= menu.slots.size()) throw new IllegalArgumentException("Slot is outside the synchronized menu");
                slot = menu.getSlot(slotIndex);
                if (!slot.isActive() || !slot.hasItem()) throw new IllegalStateException("Target slot is inactive or empty");
                originalStack = slot.getItem().copy();
                AbstractContainerScreen<?> container = (AbstractContainerScreen<?>) screen;
                x = container.getGuiLeft() + slot.x + 8; y = container.getGuiTop() + slot.y + 8;
            } else {
                slot = null; originalStack = null; x = requestedX; y = requestedY;
            }
            if (x < 0 || y < 0 || x >= width || y >= height || width <= 0 || height <= 0 || windowWidth <= 0 || windowHeight <= 0) {
                throw new IllegalArgumentException("Hover point is outside the current GUI");
            }
            lease = RenderHoverLease.acquire(modifiers, x * windowWidth / width, y * windowHeight / height, this::targetValid);
            if (includeText) RenderedTextRecorder.arm(Math.min(5, frames));
        }

        private boolean targetValid() {
            try {
            return !closed && !minecraft.noRender && minecraft.getOverlay() == null
                    && minecraft.screen == screen && screen.width == width && screen.height == height
                    && minecraft.getWindow().getScreenWidth() == windowWidth && minecraft.getWindow().getScreenHeight() == windowHeight
                    && (menu == null || screen instanceof AbstractContainerScreen<?> container && container.getMenu() == menu)
                    && (!synchronizedMenu || minecraft.player != null && minecraft.player.containerMenu == menu)
                    && (slot == null || slot.isActive() && ItemStack.matches(originalStack, slot.getItem()));
            } catch (RuntimeException exception) { return false; }
        }

        public ActionOutcome tick(ControlContext context) {
            if (failure != null) { cleanup(); return ActionOutcome.failure(failure); }
            if (!targetValid()) { cleanup(); return ActionOutcome.failure("Hover screen, menu, target item or window size changed"); }
            if (System.nanoTime() - started >= 10_000_000_000L) { cleanup(); return ActionOutcome.failure("Hover capture exceeded its 10 second deadline"); }
            if (written.isDone()) { cleanup(); return written.join(); }
            return null;
        }

        void renderStart() {
            if (captured || closed || failure != null) return;
            if (!targetValid() || !lease.valid()) { failure = "Hover context expired or changed before rendering"; cleanup(); return; }
            try { screen.mouseMoved(x, y); renderInProgress = true; }
            catch (RuntimeException exception) { failure = "Hover dispatch failed: " + exception.getClass().getSimpleName(); cleanup(); }
        }

        void renderEnd() {
            if (captured || closed || failure != null || !renderInProgress) return;
            renderInProgress = false;
            if (!targetValid() || !lease.valid()) { failure = "Hover context changed before framebuffer capture"; cleanup(); return; }
            if (++renderedFrames < settleFrames) return;
            captured = true;
            Map<String, Object> textData = null;
            if (includeText) {
                boolean rendered = RenderedTextRecorder.complete();
                textData = RenderedTextRecorder.data(RenderedTextRecorder.take(), rendered);
            }
            final Map<String, Object> text = textData;
            try {
                NativeImage pixels = Screenshot.takeScreenshot(minecraft.getMainRenderTarget());
                try { Util.ioPool().execute(() -> {
                    try (pixels) {
                    Path directory = root.resolve("screenshots");
                    Files.createDirectories(directory);
                    Path imagePath = directory.resolve(filename);
                    pixels.writeToFile(imagePath);
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("latestImagePath", imagePath.toAbsolutePath().toString());
                    data.put("filename", filename); data.put("artifactCategory", "screenshots");
                    data.put("screenClass", screen.getClass().getName()); data.put("menuId", menu == null ? -1 : menu.containerId);
                    data.put("slotIndex", slot == null ? -1 : slot.index); data.put("x", x); data.put("y", y);
                    data.put("modifiers", modifiers); data.put("renderedFrames", renderedFrames);
                    data.put("captured", true); data.put("tooltipContentVerified", false);
                    if (text != null) data.putAll(text);
                    written.complete(ActionOutcome.success("Captured rendered hover; inspect image to verify tooltip content", data));
                    } catch (Exception exception) {
                        written.complete(ActionOutcome.failure("Screenshot write failed: " + exception.getClass().getSimpleName()));
                    }
                }); } catch (RuntimeException exception) { pixels.close(); throw exception; }
            } catch (RuntimeException exception) {
                failure = "Framebuffer capture failed: " + exception.getClass().getSimpleName();
            } finally {
                releaseOverride(); // Pixel readback is synchronous; asynchronous PNG writing needs no held input.
            }
        }

        private void releaseOverride() {
            if (lease != null) { lease.close(); lease = null; }
            if (minecraft.screen == screen) {
                try { screen.mouseMoved(minecraft.mouseHandler.xpos() * width / windowWidth, minecraft.mouseHandler.ypos() * height / windowHeight); }
                catch (RuntimeException ignored) { /* Never keep an override due to a mod's mouseMoved failure. */ }
            }
        }

        private void cleanup() {
            closed = true; releaseOverride(); if (active == this) active = null;
            if (includeText && !captured) RenderedTextRecorder.cancel();
        }
        public void cancel(ControlContext context) { cleanup(); }
    }
}

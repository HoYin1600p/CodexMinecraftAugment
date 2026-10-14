package com.hoyin1600p.cma.edition.observation;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.mixin.observation.ContainerObservationAccessor;
import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A bounded hover held across complete rendered frames, without native desktop input. */
public final class HoverCapture implements ActionRun {
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "cma-hover-image-writer");
        thread.setDaemon(true);
        return thread;
    });
    private static HoverCapture active;
    private final Minecraft minecraft;
    private final HoverTarget target;
    private final Path screenshots;
    private final long started = System.nanoTime();
    private final CompletableFuture<ActionOutcome> completion = new CompletableFuture<>();
    private ActionOutcome terminalFailure;
    private Screen screen;
    private AbstractContainerMenu menu;
    private Slot slot;
    private ItemStack original;
    private int width, height, windowWidth, windowHeight;
    private double x, y;
    private int waited, renderedFrames;
    private boolean captured, prepared, closed;
    private SyntheticModifiers.Scope scope;

    public HoverCapture(ActionContext context, HoverTarget target) {
        if (active != null) throw new IllegalStateException("Hover capture is already active");
        this.minecraft = context.minecraft();
        this.target = target;
        screenshots = context.screenshotDirectory();
        if (ClientCompat.screen(minecraft) != null) begin();
        active = this;
        if (target.includeText()) RenderedTextLog.arm();
    }

    private void begin() {
        screen = ClientCompat.screen(minecraft);
        menu = screen instanceof AbstractContainerScreen<?> container ? container.getMenu() : null;
        if (target.menuId() != null && (menu == null || menu.containerId != target.menuId())) {
            throw new IllegalStateException("Synchronized menu ID does not match");
        }
        if (target.menuId() != null && (minecraft.player == null || minecraft.player.containerMenu != menu)) {
            throw new IllegalStateException("Screen is not the synchronized player menu; use x/y without menuId for custom screens");
        }
        width = screen.width; height = screen.height;
        windowWidth = minecraft.getWindow().getScreenWidth(); windowHeight = minecraft.getWindow().getScreenHeight();
        if (target.slotIndex() != null) {
            if (target.slotIndex() >= menu.slots.size()) throw new IllegalArgumentException("Slot is outside the synchronized menu");
            slot = menu.getSlot(target.slotIndex());
            if (!slot.isActive() || !slot.hasItem()) throw new IllegalStateException("Target slot is inactive or empty");
            original = slot.getItem().copy();
            ContainerObservationAccessor bounds = (ContainerObservationAccessor) screen;
            x = bounds.cma$observationLeft() + slot.x + 8;
            y = bounds.cma$observationTop() + slot.y + 8;
        } else {
            x = target.x(); y = target.y();
        }
        if (width <= 0 || height <= 0 || windowWidth <= 0 || windowHeight <= 0 || x < 0 || y < 0 || x >= width || y >= height) {
            throw new IllegalArgumentException("Hover point is outside the current GUI");
        }
    }

    private boolean valid() {
        try {
            return !closed && screen != null && GLFW.glfwGetWindowAttrib(minecraft.getWindow().getWindow(), GLFW.GLFW_ICONIFIED) == 0
                && ClientCompat.overlay(minecraft) == null
                && ClientCompat.screen(minecraft) == screen && screen.width == width && screen.height == height
                && minecraft.getWindow().getScreenWidth() == windowWidth && minecraft.getWindow().getScreenHeight() == windowHeight
                && (menu == null || screen instanceof AbstractContainerScreen<?> container && container.getMenu() == menu)
                && (target.menuId() == null || minecraft.player != null && minecraft.player.containerMenu == menu)
                && (slot == null || slot.isActive() && ItemStack.matches(original, slot.getItem()));
        } catch (RuntimeException exception) {
            return false;
        }
    }

    @Override
    public ActionOutcome tick(ActionContext context) {
        if (terminalFailure != null) return terminalFailure;
        if (screen != null && !valid()) return fail("Hover screen, menu, target item or window size changed");
        if (completion.isDone()) {
            ActionOutcome result = completion.join();
            cleanup();
            return result;
        }
        if (System.nanoTime() - started >= 10_000_000_000L) return fail("Hover capture exceeded its 10 second deadline");
        if (screen == null) {
            if (ClientCompat.screen(minecraft) == null) {
                if (++waited >= 20) return fail("A screen must be open for hover capture (none appeared within 20 ticks)");
                return null;
            }
            try { begin(); }
            catch (RuntimeException exception) { return fail(exception.getMessage()); }
        }
        if (!valid()) return fail("Hover screen, menu, target item or window size changed");
        return null;
    }

    public static void checkActive() {
        HoverCapture capture = active;
        if (capture != null && (System.nanoTime() - capture.started >= 10_000_000_000L
                || capture.screen != null && !capture.valid())) {
            capture.fail("Hover context expired or changed");
        }
    }

    public static void renderStart() {
        HoverCapture capture = active;
        if (capture == null || capture.screen == null || capture.captured || capture.closed) return;
        if (!capture.valid()) { capture.fail("Hover context changed before rendering"); return; }
        try {
            capture.releaseScope();
            capture.scope = SyntheticModifiers.hover(capture.target.modifiers(),
                    capture.x * capture.windowWidth / capture.width, capture.y * capture.windowHeight / capture.height);
            capture.screen.mouseMoved(capture.x, capture.y);
            capture.prepared = true;
            if (capture.target.includeText()) RenderedTextLog.setRecording(true);
        } catch (RuntimeException exception) {
            capture.fail("Hover dispatch failed: " + exception.getClass().getSimpleName());
        }
    }

    public static void renderEnd() {
        HoverCapture capture = active;
        if (capture == null || !capture.prepared) return;
        capture.prepared = false;
        if (capture.target.includeText()) RenderedTextLog.setRecording(false);
        try {
            if (!capture.valid()) { capture.fail("Hover context changed before readback"); return; }
            if (++capture.renderedFrames < capture.target.settleFrames()) return;
            capture.captured = true;
            String filename = "hover-" + UUID.randomUUID() + ".png";
            Path path = capture.screenshots.resolve(filename);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("latestImagePath", path.toAbsolutePath().toString());
            data.put("filename", filename); data.put("artifactCategory", "screenshots");
            data.put("screenClass", capture.screen.getClass().getName());
            data.put("menuId", capture.menu == null ? -1 : capture.menu.containerId);
            data.put("slotIndex", capture.slot == null ? -1 : capture.slot.index);
            data.put("x", capture.x); data.put("y", capture.y); data.put("modifiers", capture.target.modifiers());
            data.put("renderedFrames", capture.renderedFrames); data.put("captured", true); data.put("tooltipContentVerified", false);
            if (capture.target.includeText()) data.putAll(RenderedTextLog.take(true));
            ClientCompat.takeScreenshot(ClientCompat.mainRenderTarget(capture.minecraft), image -> {
                try {
                    WRITER.execute(() -> {
                        try (image) {
                            Files.createDirectories(capture.screenshots);
                            image.writeToFile(path);
                            capture.completion.complete(ActionOutcome.success(
                                    "Captured rendered hover; inspect image to verify tooltip content", Map.copyOf(data)));
                        } catch (Exception exception) {
                            capture.completion.complete(ActionOutcome.failure("Screenshot write failed: " + exception.getClass().getSimpleName()));
                        }
                    });
                } catch (RuntimeException exception) {
                    image.close();
                    capture.completion.complete(ActionOutcome.failure("Hover screenshot writer is unavailable"));
                }
            });
        } catch (RuntimeException exception) {
            capture.fail("Hover framebuffer readback failed: " + exception.getClass().getSimpleName());
        } finally {
            capture.releaseScope();
        }
    }

    public static void cancelActive(String reason) {
        if (active != null) active.fail(reason);
    }

    private ActionOutcome fail(String reason) {
        ActionOutcome failure = ActionOutcome.failure(reason);
        terminalFailure = failure;
        completion.complete(failure);
        cleanup();
        return failure;
    }

    private void releaseScope() {
        if (scope != null) { scope.close(); scope = null; }
    }

    private void cleanup() {
        releaseScope();
        if (closed) return;
        closed = true;
        if (target.includeText()) RenderedTextLog.cancel();
        if (active == this) active = null;
        if (ClientCompat.screen(minecraft) == screen && screen != null && windowWidth > 0 && windowHeight > 0) {
            try {
                screen.mouseMoved(minecraft.mouseHandler.xpos() * width / windowWidth,
                        minecraft.mouseHandler.ypos() * height / windowHeight);
            } catch (RuntimeException ignored) {
                // Input overrides have already been released.
            }
        }
    }

    @Override
    public void cancel(ActionContext context) {
        fail("Hover capture cancelled");
    }
}

package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.mixin.MouseHandlerInvoker;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Presses raw keyboard keys and mouse buttons through Minecraft's own KeyboardHandler/MouseHandler, so hardcoded
 * vanilla keys (F3 and its combos) and mods that read raw KeyInputEvent/MouseInputEvent react as to a physical press.
 */
public final class RawKeyActions {
    public static final int MAX_HOLD_TICKS = 100;

    private RawKeyActions() {
    }

    public static ControlAction press(String requestedKey, String requestedHoldKey, int holdTicks, int modifiers) {
        return press(requestedKey, requestedHoldKey, holdTicks, modifiers, null, null);
    }

    /**
     * With a cursor point (GUI coordinates), the render-time cursor stays there while the key is held and for one tick
     * after the release, so a screen that opens while a key is held and acts on release from the cursor position (a mod
     * radial menu) sees that point. Native OS input is never moved.
     */
    public static ControlAction press(String requestedKey, String requestedHoldKey, int holdTicks, int modifiers, Double cursorX, Double cursorY) {
        if ((cursorX == null) != (cursorY == null)) throw new IllegalArgumentException("cursorX and cursorY must be given together");
        if (cursorX != null && (!Double.isFinite(cursorX) || !Double.isFinite(cursorY) || cursorX < 0 || cursorY < 0)) {
            throw new IllegalArgumentException("cursorX and cursorY must be finite GUI coordinates >= 0");
        }
        String keyName = RawKeyNames.normalize(requestedKey);
        String holdName = requestedHoldKey == null || requestedHoldKey.isBlank() ? "" : RawKeyNames.normalize(requestedHoldKey);
        String refused = RawKeyNames.refusedReason(keyName, holdName);
        if (!refused.isEmpty()) throw new IllegalArgumentException(refused);
        int duration = Math.max(1, Math.min(holdTicks, MAX_HOLD_TICKS));
        String label = (holdName.isEmpty() ? "" : holdName + "+") + keyName;
        return new ControlAction() {
            public String type() { return "key.raw"; }
            public String describe() { return "Raw press " + label + " for " + duration + " tick(s)"; }
            public ActionExecution start(ControlContext context) {
                if (BackgroundInput.isolated() && duration > 40) throw new IllegalArgumentException("Background key hold exceeds 40 ticks");
                InputConstants.Key key = resolve(keyName);
                InputConstants.Key hold = holdName.isEmpty() ? null : resolve(holdName);
                return execution(
                        duration,
                        cursorX != null,
                        (tick, valid) -> acquireCursor(tick.minecraft(), cursorX, cursorY, modifiers, valid),
                        tick -> {
                            if (hold != null) send(tick, hold, GLFW.GLFW_PRESS, modifiers);
                            send(tick, key, GLFW.GLFW_PRESS, modifiers);
                        },
                        release -> {
                            send(release, key, GLFW.GLFW_RELEASE, modifiers);
                            if (hold != null) send(release, hold, GLFW.GLFW_RELEASE, modifiers);
                        },
                        tick -> {
                            Map<String, Object> data = new LinkedHashMap<>();
                            data.put("key", keyName);
                            data.put("holdKey", holdName);
                            data.put("holdTicks", duration);
                            data.put("modifiers", modifiers);
                            if (cursorX != null) {
                                data.put("cursorX", cursorX);
                                data.put("cursorY", cursorY);
                            }
                            data.put("renderDebug", tick.minecraft().options.renderDebug);
                            data.put("screen", tick.minecraft().screen == null ? "none" : tick.minecraft().screen.getClass().getName());
                            return ActionOutcome.success("Dispatched raw " + label, data);
                        }
                );
            }
        };
    }

    static ActionExecution execution(
            int duration,
            boolean hasCursor,
            BiFunction<ControlContext, BooleanSupplier, RenderHoverLease> acquireCursor,
            Consumer<ControlContext> pressKeys,
            Consumer<ControlContext> releaseKeys,
            Function<ControlContext, ActionOutcome> complete
    ) {
        return new ActionExecution() {
            private int elapsed;
            private boolean pressed;
            private boolean released;
            private boolean cursorHeldPastRelease;
            private RenderHoverLease cursor;

            @Override
            public ActionOutcome tick(ControlContext tick) {
                if (!pressed) {
                    if (hasCursor) {
                        cursor = acquireCursor.apply(tick, () -> !cursorHeldPastRelease);
                    }
                    pressed = true;
                    pressKeys.accept(tick);
                }
                if (++elapsed < duration) return null;
                if (!released) {
                    release(tick);
                    if (cursor != null) return null;
                }
                cursorHeldPastRelease = true;
                closeCursor();
                return complete.apply(tick);
            }

            @Override
            public void cancel(ControlContext cancel) {
                try {
                    if (pressed) release(cancel);
                } finally {
                    closeCursor();
                }
            }

            private void closeCursor() {
                if (cursor != null) {
                    cursor.close();
                    cursor = null;
                }
            }

            private void release(ControlContext release) {
                if (released) return;
                released = true;
                releaseKeys.accept(release);
            }
        };
    }

    private static RenderHoverLease acquireCursor(Minecraft minecraft, double guiX, double guiY, int modifiers, java.util.function.BooleanSupplier valid) {
        var window = minecraft.getWindow();
        if (guiX >= window.getGuiScaledWidth() || guiY >= window.getGuiScaledHeight()) {
            throw new IllegalArgumentException("Cursor point " + guiX + "," + guiY + " is outside the GUI (" + window.getGuiScaledWidth() + "x" + window.getGuiScaledHeight() + ")");
        }
        double windowX = guiX * window.getScreenWidth() / window.getGuiScaledWidth();
        double windowY = guiY * window.getScreenHeight() / window.getGuiScaledHeight();
        return RenderHoverLease.acquire(modifiers & 7, windowX, windowY, valid);
    }

    private static InputConstants.Key resolve(String name) {
        InputConstants.Key key;
        try {
            key = InputConstants.getKey(name);
        } catch (IllegalArgumentException exception) {
            key = InputConstants.UNKNOWN;
        }
        if (key == InputConstants.UNKNOWN || key.getValue() == InputConstants.UNKNOWN.getValue()) {
            throw new IllegalArgumentException("Unknown raw key: " + name + " (use names such as F3, B, LEFT_SHIFT, SPACE, middle)");
        }
        if (key.getType() != InputConstants.Type.KEYSYM && key.getType() != InputConstants.Type.MOUSE) {
            throw new IllegalArgumentException("Raw key must be a keyboard key or mouse button: " + name);
        }
        return key;
    }

    private static void send(ControlContext context, InputConstants.Key key, int action, int modifiers) {
        Minecraft minecraft = context.minecraft();
        long window = minecraft.getWindow().getWindow();
        boolean keyboard = key.getType() == InputConstants.Type.KEYSYM;
        if (keyboard) context.inputs().setRawKey(key.getValue(), action == GLFW.GLFW_PRESS);
        BackgroundInput.dispatch(() -> {
            if (keyboard) {
                minecraft.keyboardHandler.keyPress(window, key.getValue(), GLFW.glfwGetKeyScancode(key.getValue()), action, modifiers);
            } else {
                ((MouseHandlerInvoker) minecraft.mouseHandler).cma$invokePress(window, key.getValue(), action, modifiers);
            }
            return null;
        });
    }
}

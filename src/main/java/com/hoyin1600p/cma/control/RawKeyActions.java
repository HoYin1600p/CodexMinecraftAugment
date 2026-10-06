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

/**
 * Presses raw keyboard keys and mouse buttons through Minecraft's own KeyboardHandler/MouseHandler, so hardcoded
 * vanilla keys (F3 and its combos) and mods that read raw KeyInputEvent/MouseInputEvent react as to a physical press.
 */
public final class RawKeyActions {
    public static final int MAX_HOLD_TICKS = 100;

    private RawKeyActions() {
    }

    public static ControlAction press(String requestedKey, String requestedHoldKey, int holdTicks, int modifiers) {
        String keyName = RawKeyNames.normalize(requestedKey);
        String holdName = requestedHoldKey == null || requestedHoldKey.isBlank() ? "" : RawKeyNames.normalize(requestedHoldKey);
        String refused = RawKeyNames.refusedReason(keyName, holdName);
        if (!refused.isEmpty()) throw new IllegalArgumentException(refused);
        int duration = Math.max(1, Math.min(holdTicks, MAX_HOLD_TICKS));
        String label = (holdName.isEmpty() ? "" : holdName + "+") + keyName;
        return new ControlAction() {
            public String type() { return "raw_key"; }
            public String describe() { return "Raw press " + label + " for " + duration + " tick(s)"; }
            public ActionExecution start(ControlContext context) {
                if (BackgroundInput.isolated() && duration > 40) throw new IllegalArgumentException("Background key hold exceeds 40 ticks");
                InputConstants.Key key = resolve(keyName);
                InputConstants.Key hold = holdName.isEmpty() ? null : resolve(holdName);
                return new ActionExecution() {
                    private int elapsed;
                    private boolean pressed;
                    private boolean released;

                    public ActionOutcome tick(ControlContext tick) {
                        if (!pressed) {
                            pressed = true;
                            if (hold != null) send(tick, hold, GLFW.GLFW_PRESS, modifiers);
                            send(tick, key, GLFW.GLFW_PRESS, modifiers);
                        }
                        if (++elapsed < duration) return null;
                        release(tick);
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("key", keyName);
                        data.put("holdKey", holdName);
                        data.put("holdTicks", duration);
                        data.put("modifiers", modifiers);
                        data.put("renderDebug", tick.minecraft().options.renderDebug);
                        data.put("screen", tick.minecraft().screen == null ? "none" : tick.minecraft().screen.getClass().getName());
                        return ActionOutcome.success("Dispatched raw " + label, data);
                    }

                    public void cancel(ControlContext cancel) {
                        if (pressed) release(cancel);
                    }

                    private void release(ControlContext release) {
                        if (released) return;
                        released = true;
                        send(release, key, GLFW.GLFW_RELEASE, modifiers);
                        if (hold != null) send(release, hold, GLFW.GLFW_RELEASE, modifiers);
                    }
                };
            }
        };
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

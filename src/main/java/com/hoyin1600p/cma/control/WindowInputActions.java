package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import java.util.LinkedHashMap;
import java.util.Map;
import org.lwjgl.glfw.GLFW;

public final class WindowInputActions {
    private static final int MAX_HOLD_TICKS = 40;

    private WindowInputActions() {
    }

    public static ControlAction pointer(double x, double y) {
        return immediate("window.pointer", "Move the window pointer to " + x + "," + y, context -> {
            WindowInput.moveTo(context.minecraft(), x, y);
            return ActionOutcome.success("Moved the window pointer", WindowInput.describe());
        });
    }

    public static ControlAction button(int button, String action, int modifiers) {
        boolean press = switch (action) {
            case "press" -> true;
            case "release" -> false;
            default -> throw new IllegalArgumentException("Button action must be press or release");
        };
        return immediate("window.button", action + " window mouse button " + button, context -> {
            WindowInput.button(context.minecraft(), button, press, modifiers);
            return ActionOutcome.success("Dispatched window mouse button " + action, WindowInput.describe());
        });
    }

    public static ControlAction click(double x, double y, int button, int modifiers, int holdTicks) {
        int ticks = requireHoldTicks(holdTicks);
        return new DescribedAction("window.click", "Click window mouse button " + button + " at " + x + "," + y) {
            @Override
            public ActionExecution start(ControlContext context) {
                return new ActionExecution() {
                    private int elapsed;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        if (elapsed == 0) {
                            WindowInput.moveTo(tickContext.minecraft(), x, y);
                            WindowInput.button(tickContext.minecraft(), button, true, modifiers);
                        }
                        elapsed++;
                        if (elapsed < ticks) {
                            return null;
                        }
                        WindowInput.button(tickContext.minecraft(), button, false, modifiers);
                        return ActionOutcome.success("Clicked in the game window", WindowInput.describe());
                    }

                    @Override
                    public void cancel(ControlContext cancelContext) {
                        if (elapsed > 0) {
                            WindowInput.button(cancelContext.minecraft(), button, false, modifiers);
                        }
                    }
                };
            }
        };
    }

    public static ControlAction scroll(double x, double y, double horizontal, double vertical) {
        return immediate("window.scroll", "Scroll the game window at " + x + "," + y, context -> {
            WindowInput.moveTo(context.minecraft(), x, y);
            WindowInput.scroll(context.minecraft(), horizontal, vertical);
            Map<String, Object> data = new LinkedHashMap<>(WindowInput.describe());
            data.put("horizontal", horizontal);
            data.put("vertical", vertical);
            return ActionOutcome.success("Scrolled the game window", data);
        });
    }

    public static ControlAction key(int keyCode, int scanCode, String action, int modifiers, int holdTicks) {
        int ticks = requireHoldTicks(holdTicks);
        int resolvedScanCode = scanCode != 0 ? scanCode : GLFW.glfwGetKeyScancode(keyCode);
        return switch (action) {
            case "press" -> immediate("window.key", "Press window key " + keyCode, context -> {
                WindowInput.key(context.minecraft(), keyCode, resolvedScanCode, true, modifiers);
                return ActionOutcome.success("Pressed window key", WindowInput.describe());
            });
            case "release" -> immediate("window.key", "Release window key " + keyCode, context -> {
                WindowInput.key(context.minecraft(), keyCode, resolvedScanCode, false, modifiers);
                return ActionOutcome.success("Released window key", WindowInput.describe());
            });
            case "tap" -> new DescribedAction("window.key", "Tap window key " + keyCode) {
                @Override
                public ActionExecution start(ControlContext context) {
                    return new ActionExecution() {
                        private int elapsed;

                        @Override
                        public ActionOutcome tick(ControlContext tickContext) {
                            if (elapsed == 0) {
                                WindowInput.key(tickContext.minecraft(), keyCode, resolvedScanCode, true, modifiers);
                            }
                            elapsed++;
                            if (elapsed < ticks) {
                                return null;
                            }
                            WindowInput.key(tickContext.minecraft(), keyCode, resolvedScanCode, false, modifiers);
                            return ActionOutcome.success("Tapped window key", WindowInput.describe());
                        }

                        @Override
                        public void cancel(ControlContext cancelContext) {
                            if (elapsed > 0) {
                                WindowInput.key(cancelContext.minecraft(), keyCode, resolvedScanCode, false, modifiers);
                            }
                        }
                    };
                }
            };
            default -> throw new IllegalArgumentException("Key action must be tap, press or release");
        };
    }

    public static ControlAction type(String text) {
        if (text.length() > 4096) {
            throw new IllegalArgumentException("Text exceeds 4096 characters");
        }
        return immediate("window.type", "Type text through the game window", context -> {
            int typed = 0;
            for (int offset = 0; offset < text.length(); ) {
                int codePoint = text.codePointAt(offset);
                WindowInput.typeCodePoint(context.minecraft(), codePoint, 0);
                offset += Character.charCount(codePoint);
                typed++;
            }
            Map<String, Object> data = new LinkedHashMap<>(WindowInput.describe());
            data.put("typedCodePoints", typed);
            return ActionOutcome.success("Typed text through the game window", data);
        });
    }

    public static ControlAction release() {
        return immediate("window.release", "Release window input", context ->
                ActionOutcome.success("Released window input", WindowInput.release(context.minecraft())));
    }

    private static int requireHoldTicks(int holdTicks) {
        if (holdTicks < 1 || holdTicks > MAX_HOLD_TICKS) {
            throw new IllegalArgumentException("Hold ticks must be 1.." + MAX_HOLD_TICKS);
        }
        return holdTicks;
    }

    private static ControlAction immediate(String type, String description, Operation operation) {
        return new DescribedAction(type, description) {
            @Override
            public ActionExecution start(ControlContext context) {
                return operation::run;
            }
        };
    }

    @FunctionalInterface
    private interface Operation {
        ActionOutcome run(ControlContext context);
    }

    private abstract static class DescribedAction implements ControlAction {
        private final String type;
        private final String description;

        private DescribedAction(String type, String description) {
            this.type = type;
            this.description = description;
        }

        @Override
        public final String type() {
            return type;
        }

        @Override
        public final String describe() {
            return description;
        }
    }
}

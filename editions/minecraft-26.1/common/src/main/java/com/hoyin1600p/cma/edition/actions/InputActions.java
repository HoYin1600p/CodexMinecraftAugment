package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.client.WindowCompat;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.HeldKeys;
import com.hoyin1600p.cma.edition.input.InputRequests;
import com.hoyin1600p.cma.edition.input.InputTrace;
import com.hoyin1600p.cma.edition.input.OwnedInput;
import com.hoyin1600p.cma.edition.input.RawKeyNames;
import com.hoyin1600p.cma.edition.input.WindowInput;
import com.hoyin1600p.cma.edition.mixin.input.MouseInput;
import com.hoyin1600p.cma.edition.screens.GesturePointer;
import com.hoyin1600p.cma.edition.screens.GuiGesture;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;

import net.minecraft.world.phys.Vec3;


import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/** Raw handler input, input diagnostics and GLFW callback-level window input. */
public final class InputActions {
    /** Contract key codes (GLFW numbering) of the keys that form the F3+C debug chord. */
    private static final int KEY_F3 = 292;
    private static final int KEY_C = 67;
    private static final long RAW_KEY_CURSOR_LEASE_NANOS = 10_000_000_000L;

    private InputActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        builder.add("input.apply", "input", false,
                "Atomically apply multiple key states, optional absolute view, and optional hotbar selection.",
                InputActions::apply,
                optional("keys", "object", Map.of(), "Translation-key names mapped to pressed true or released false."),
                optional("yaw", "number", null, "Optional absolute Minecraft yaw."),
                optional("pitch", "number", null, "Optional absolute pitch.").range(-90, 90),
                optional("hotbarSlot", "integer", null, "Optional zero-based hotbar slot.").range(0, 8),
                optional("releaseUnspecified", "boolean", false, "Release every CMA-owned key before applying listed states."));
        builder.add("input.pulse", "input", false,
                "Hold logical bindings for at most 40 ticks or two wall-clock seconds, then release.",
                args -> pulse(InputRequests.pulseKeys(args.array("keys")), args.integer("ticks")),
                required("keys", "array", "1..16 logical key mapping names."),
                optional("ticks", "integer", 1, "Hold ticks.").range(1, 40));
        builder.add("key.raw", "input", false, "Press and release a raw key or mouse button; refuses F11 and F3+C.",
                args -> raw(args.string("key"), args.string("holdKey"), args.integer("ticks"), args.integer("modifiers"),
                        args.has("cursorX") ? args.number("cursorX") : null, args.has("cursorY") ? args.number("cursorY") : null),
                required("key", "string", "Raw keyboard key or mouse button name."),
                optional("holdKey", "string", "", "Optional raw key held around the press."),
                optional("ticks", "integer", 2, "Ticks held.").range(1, 100),
                optional("modifiers", "integer", 0, "GLFW modifiers.").range(0, 15),
                optional("cursorX", "number", null, "Optional GUI x (with cursorY) where the render-time cursor stays while the key is held "
                        + "and one tick after the release, for screens that open on a held key and act on release from the cursor "
                        + "position (mod radial menus).").atLeast(0),
                optional("cursorY", "number", null, "Optional GUI y, given together with cursorX.").atLeast(0));
        builder.add("mouse.scroll", "input", false, "Dispatch normal Minecraft mouse-wheel input.", args ->
                SimpleAction.immediate("mouse.scroll", "Scroll mouse", context -> {
                    var minecraft = context.minecraft();
                    int before = minecraft.player == null ? -1 : minecraft.player.getInventory().getSelectedSlot();
                    String screen = screen(context);
                    double horizontal = args.number("horizontal"), vertical = args.number("vertical");
                    ((MouseInput) minecraft.mouseHandler).cma$scroll(minecraft.getWindow().handle(), horizontal, vertical);
                    return ActionOutcome.success("Dispatched normal Minecraft mouse wheel input", Map.of(
                            "vertical", vertical, "horizontal", horizontal, "screen", screen,
                            "hotbarBefore", before, "hotbarAfter", minecraft.player == null ? -1 : minecraft.player.getInventory().getSelectedSlot(),
                            "discreteScroll", minecraft.options.discreteMouseScroll().get(),
                            "sensitivity", minecraft.options.mouseWheelSensitivity().get()));
                }), required("vertical", "number", "Raw vertical offset.").range(-100, 100),
                optional("horizontal", "number", 0.0, "Raw horizontal offset.").range(-100, 100));
        builder.add("input.trace", "diagnostics", false, "Enable or disable keyboard-handler tracing.", args ->
                SimpleAction.immediate("input.trace", "Set input tracing", context -> {
                    InputTrace.setEnabled(args.bool("enabled"));
                    return ActionOutcome.success("Updated input tracing", Map.of("enabled", InputTrace.enabled()));
                }), required("enabled", "boolean", "Desired tracing state."));
        builder.add("input.bindings", "diagnostics", true, "Find bindings for a GLFW key and scan code.", args ->
                SimpleAction.immediate("input.bindings", "Inspect key bindings", context -> ActionOutcome.success(
                        "Captured matching key bindings", Map.of("key", args.integer("key"), "scanCode", args.integer("scanCode"),
                                "bindings", InputTrace.bindings(WindowCompat.keyEvent(args.integer("key"), args.integer("scanCode"), 0))))),
                required("key", "integer", "GLFW key code."), optional("scanCode", "integer", 0, "Platform scan code."));
        builder.add("input.recent", "diagnostics", true, "Read recent traced keyboard events.", args ->
                SimpleAction.immediate("input.recent", "Read input trace", context -> ActionOutcome.success(
                        "Captured recent input events", Map.of("enabled", InputTrace.enabled(), "events", InputTrace.recent(args.integer("limit"))))),
                optional("limit", "integer", 64, "Maximum records.").range(1, 4096));
        builder.add("input.conflicts", "diagnostics", true, "Report conflicting Minecraft key mappings.", args ->
                SimpleAction.immediate("input.conflicts", "Inspect conflicts", context -> ActionOutcome.success(
                        "Captured conflicting key bindings", Map.of("conflicts", InputTrace.conflicts()))));
        builder.add("input.catalog", "diagnostics", true, "Read the current key mapping catalog.", args ->
                SimpleAction.immediate("input.catalog", "Inspect input catalog", context -> {
                    var bindings = InputTrace.catalog(context.platform());
                    return ActionOutcome.success("Captured current key mapping catalog", Map.of("count", bindings.size(), "bindings", bindings));
                }));
        registerWindow(builder);
    }

    private static SimpleAction apply(Arguments args) {
        Map<String, Boolean> requested = InputRequests.keyStates(args.object("keys"));
        Float yaw = args.has("yaw") ? InputRequests.rotation(args.number("yaw")) : null;
        Float pitch = args.has("pitch") ? InputRequests.rotation(args.number("pitch")) : null;
        Integer slot = args.has("hotbarSlot") ? args.integer("hotbarSlot") : null;
        boolean releaseUnspecified = args.bool("releaseUnspecified");
        return SimpleAction.immediate("input.apply", "Atomically apply input, view, and hotbar state", context -> {
            // Resolve every binding and require any needed player before changing owned input.
            var resolved = requested.entrySet().stream()
                    .map(entry -> Map.entry(HeldKeys.resolve(entry.getKey()), entry.getValue())).toList();
            var player = yaw == null && pitch == null && slot == null
                    ? context.minecraft().player : Describe.requirePlayer(context.minecraft());
            int released = releaseUnspecified ? context.heldKeys().releaseAll() : 0;
            for (var entry : resolved) {
                if (entry.getValue()) context.heldKeys().press(entry.getKey());
                else context.heldKeys().release(entry.getKey());
            }
            if (player != null && (yaw != null || pitch != null)) {
                float finalYaw = yaw == null ? player.getYRot() : yaw;
                float finalPitch = Math.max(-90.0F, Math.min(90.0F, pitch == null ? player.getXRot() : pitch));
                player.setDeltaMovement(Vec3.ZERO);
                player.setPos(player.getX(), player.getY(), player.getZ());
                ViewActions.setRotation(player, finalYaw, finalPitch);
            }
            if (player != null && slot != null) player.getInventory().setSelectedSlot(slot);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("keys", requested);
            result.put("releasedBeforeApply", released);
            result.put("controlledKeys", context.heldKeys().heldNames());
            if (player != null) {
                result.put("yaw", player.getYRot());
                result.put("pitch", player.getXRot());
                result.put("hotbarSlot", player.getInventory().getSelectedSlot());
            }
            return ActionOutcome.success("Applied atomic client control state", result);
        });
    }

    private static SimpleAction pulse(List<String> keys, int ticks) {
        return new SimpleAction("input.pulse", "Bounded logical input pulse", context -> {
            List<KeyMapping> mappings = keys.stream().map(HeldKeys::resolve).toList();
            return new ActionRun() {
                private final long startedAt = System.nanoTime();
                private int elapsed;
                private boolean pressed;
                private boolean released;

                @Override public ActionOutcome tick(ActionContext tickContext) {
                    if (!pressed) {
                        pressed = true;
                        mappings.forEach(tickContext.heldKeys()::press);
                    }
                    if (!InputRequests.pulseFinished(++elapsed, ticks, System.nanoTime() - startedAt)) return null;
                    cancel(tickContext);
                    return ActionOutcome.success("Input released after bounded pulse", Map.of(
                            "dispatch", "completed", "verification", "inspect state.full for task postcondition", "ticks", elapsed));
                }

                @Override public void cancel(ActionContext cancelContext) {
                    if (pressed && !released) {
                        released = true;
                        mappings.forEach(cancelContext.heldKeys()::release);
                    }
                }
            };
        });
    }

    private static String screen(ActionContext context) {
        var screen = ClientCompat.screen(context.minecraft());
        return screen == null ? "none" : screen.getClass().getName();
    }

    private static SimpleAction raw(String requested, String requestedHold, int ticks, int modifiers, Double cursorX, Double cursorY) {
        GuiGesture.Point cursor = InputRequests.rawKeyCursor(cursorX, cursorY);
        String name = RawKeyNames.normalize(requested);
        String holdName = requestedHold.isBlank() ? "" : RawKeyNames.normalize(requestedHold);
        String refusal = RawKeyNames.refusedReason(name, holdName);
        if (!refusal.isEmpty()) throw new IllegalArgumentException(refusal);
        return new SimpleAction("key.raw", "Raw press " + name, context -> {
            InputConstants.Key key = OwnedInput.resolve(name);
            InputConstants.Key hold = holdName.isEmpty() ? null : OwnedInput.resolve(holdName);
            if ((name.equals("key.keyboard.c") && WindowCompat.isKeyDown(context.minecraft(), KEY_F3))
                    || (name.equals("key.keyboard.f3") && WindowCompat.isKeyDown(context.minecraft(), KEY_C))) {
                throw new IllegalArgumentException("F3+C is not available through key.raw, including an already held key");
            }
            if (cursor != null) {
                InputRequests.requireRawKeyCursorInsideGui(cursor, context.minecraft().getWindow().getGuiScaledWidth(),
                        context.minecraft().getWindow().getGuiScaledHeight());
            }
            return rawKeyHold(ticks, cursor, modifiers, () -> {
                if (hold != null) OwnedInput.send(context.minecraft(), hold, true, modifiers);
                OwnedInput.send(context.minecraft(), key, true, modifiers);
            }, () -> {
                try { OwnedInput.send(context.minecraft(), key, false, modifiers); }
                finally { if (hold != null) OwnedInput.send(context.minecraft(), hold, false, modifiers); }
            }, () -> Map.of("key", name, "holdKey", holdName, "holdTicks", ticks, "modifiers", modifiers,
                    "renderDebug", context.minecraft().getDebugOverlay().showDebugScreen(), "screen", screen(context)));
        });
    }

    /**
     * Holds the key for the given ticks. With a cursor point, the render-time cursor stays there during the hold and for
     * one tick after the release, so a screen that opens on the held key and acts on release (a mod radial menu) reads
     * that point; native OS input is never moved.
     */
    private static ActionRun rawKeyHold(int ticks, GuiGesture.Point cursor, int modifiers, Runnable press, Runnable release,
                                        Supplier<Map<String, Object>> result) {
        return new ActionRun() {
            private int elapsed;
            private boolean pressed;
            private boolean released;
            private GesturePointer cursorPointer;

            @Override public ActionOutcome tick(ActionContext context) {
                if (!pressed) {
                    if (cursor != null) cursorPointer = holdRawKeyCursor(cursor, modifiers);
                    pressed = true;
                    press.run();
                }
                if (++elapsed < ticks) return null;
                if (!released) {
                    releaseKeys();
                    if (cursorPointer != null) return null;
                }
                releaseCursor();
                Map<String, Object> data = new LinkedHashMap<>(result.get());
                if (cursor != null) {
                    data.put("cursorX", cursor.x());
                    data.put("cursorY", cursor.y());
                }
                return ActionOutcome.success("Dispatched input and released held state", data);
            }

            @Override public void cancel(ActionContext context) {
                try {
                    releaseKeys();
                } finally {
                    releaseCursor();
                }
            }

            private void releaseKeys() {
                if (pressed && !released) { released = true; release.run(); }
            }

            private void releaseCursor() {
                if (cursorPointer != null) { cursorPointer.close(); cursorPointer = null; }
            }
        };
    }

    private static GesturePointer holdRawKeyCursor(GuiGesture.Point cursor, int modifiers) {
        long deadline = System.nanoTime() + RAW_KEY_CURSOR_LEASE_NANOS;
        return GesturePointer.acquire(cursor, modifiers & 7, () -> System.nanoTime() - deadline < 0);
    }

    private static void registerWindow(ActionCatalog.Builder builder) {
        builder.add("window.pointer", "window_input", false, "Move the virtual pointer through the GLFW callback.", args ->
                SimpleAction.immediate("window.pointer", "Move window pointer", context -> {
                    WindowInput.moveTo(context.minecraft(), args.number("x"), args.number("y"));
                    return ActionOutcome.success("Moved the window pointer", WindowInput.describe());
                }), required("x", "number", "Window x.").atLeast(0), required("y", "number", "Window y.").atLeast(0));
        builder.add("window.button", "window_input", false, "Press or release a window mouse button after window.pointer.", args ->
                SimpleAction.immediate("window.button", "Dispatch window button", context -> {
                    WindowInput.button(context.minecraft(), args.integer("button"), args.string("action").equals("press"), args.integer("modifiers"));
                    return ActionOutcome.success("Dispatched window mouse button " + args.string("action"), WindowInput.describe());
                }), optional("button", "integer", 0, "GLFW mouse button.").range(0, 7),
                required("action", "string", "press or release.").oneOf("press", "release"),
                optional("modifiers", "integer", 0, "GLFW modifiers.").range(0, 63));
        builder.add("window.click", "window_input", false, "Move the pointer, press, hold, then release.", args ->
                new SimpleAction("window.click", "Click window", context -> bounded(args.integer("ticks"), () -> {
                    WindowInput.moveTo(context.minecraft(), args.number("x"), args.number("y"));
                    WindowInput.button(context.minecraft(), args.integer("button"), true, args.integer("modifiers"));
                }, () -> WindowInput.button(context.minecraft(), args.integer("button"), false, args.integer("modifiers")), WindowInput::describe)),
                required("x", "number", "Window x.").atLeast(0), required("y", "number", "Window y.").atLeast(0),
                optional("button", "integer", 0, "GLFW mouse button.").range(0, 7),
                optional("modifiers", "integer", 0, "GLFW modifiers.").range(0, 63),
                optional("ticks", "integer", 2, "Ticks held.").range(1, 40));
        builder.add("window.scroll", "window_input", false, "Move the window pointer and dispatch scroll.", args ->
                SimpleAction.immediate("window.scroll", "Scroll window", context -> {
                    WindowInput.moveTo(context.minecraft(), args.number("x"), args.number("y"));
                    WindowInput.scroll(context.minecraft(), args.number("horizontal"), args.number("vertical"));
                    Map<String, Object> data = new LinkedHashMap<>(WindowInput.describe());
                    data.put("horizontal", args.number("horizontal")); data.put("vertical", args.number("vertical"));
                    return ActionOutcome.success("Scrolled the game window", data);
                }), required("x", "number", "Window x.").atLeast(0), required("y", "number", "Window y.").atLeast(0),
                optional("horizontal", "number", 0.0, "Horizontal offset."), optional("vertical", "number", 0.0, "Vertical offset."));
        builder.add("window.key", "window_input", false, "Tap, press or release a key through the GLFW callback.", args ->
                new SimpleAction("window.key", "Dispatch window key", context -> {
                    int key = args.integer("keyCode");
                    int scan = args.integer("scanCode") == 0 ? WindowCompat.scanCodeOf(key) : args.integer("scanCode");
                    int modifiers = args.integer("modifiers");
                    String action = args.string("action");
                    if (action.equals("tap")) return bounded(args.integer("ticks"),
                            () -> WindowInput.key(context.minecraft(), key, scan, true, modifiers),
                            () -> WindowInput.key(context.minecraft(), key, scan, false, modifiers), WindowInput::describe);
                    WindowInput.key(context.minecraft(), key, scan, action.equals("press"), modifiers);
                    return ActionRun.completed(ActionOutcome.success(action.equals("press") ? "Pressed window key" : "Released window key", WindowInput.describe()));
                }), required("keyCode", "integer", "GLFW key code.").range(32, 348),
                optional("scanCode", "integer", 0, "Zero resolves scan code from the key."),
                optional("action", "string", "tap", "tap, press or release.").oneOf("tap", "press", "release"),
                optional("modifiers", "integer", 0, "GLFW modifiers.").range(0, 63),
                optional("ticks", "integer", 2, "Ticks held.").range(1, 40));
        builder.add("window.type", "window_input", false, "Type through window character callbacks.", args ->
                SimpleAction.immediate("window.type", "Type window text", context -> {
                    String text = args.string("text");
                    text.codePoints().forEach(code -> WindowInput.typeCodePoint(context.minecraft(), code, 0));
                    Map<String, Object> data = new LinkedHashMap<>(WindowInput.describe());
                    data.put("typedCodePoints", text.codePointCount(0, text.length()));
                    return ActionOutcome.success("Typed text through the game window", data);
                }), required("text", "string", "Text, at most 4096 characters."));
        builder.add("window.release", "window_input", false, "Release all virtual window keys and buttons.", args ->
                SimpleAction.immediate("window.release", "Release window input", context ->
                        ActionOutcome.success("Released window input", WindowInput.release(context.minecraft()))));
    }

    private static ActionRun bounded(int ticks, Runnable press, Runnable release, java.util.function.Supplier<Map<String, Object>> result) {
        return new ActionRun() {
            private int elapsed;
            private boolean pressed;
            private boolean released;

            @Override public ActionOutcome tick(ActionContext context) {
                if (!pressed) { pressed = true; press.run(); }
                if (++elapsed < ticks) return null;
                cancel(context);
                return ActionOutcome.success("Dispatched input and released held state", result.get());
            }

            @Override public void cancel(ActionContext context) {
                if (pressed && !released) { released = true; release.run(); }
            }
        };
    }
}

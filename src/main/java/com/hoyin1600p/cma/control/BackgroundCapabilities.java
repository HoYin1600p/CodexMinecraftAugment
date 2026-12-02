package com.hoyin1600p.cma.control;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Deliberate compatibility allowlist, not an inference from legacy focus metadata. */
public final class BackgroundCapabilities {
    private static final Pattern PLAN_PLACEHOLDER = Pattern.compile("\\$\\{[A-Za-z_][A-Za-z0-9_.-]{0,63}\\}");

    private BackgroundCapabilities() { }
    private static final Set<String> SAFE = Set.of("message", "chat", "command", "look", "teleport", "teleport.safe", "wait",
            "key.tap", "key.raw", "key.release_all", "input.pulse", "ui.gesture", "ui.replace_text", "clipboard.set", "clipboard.get",
            "ui.click", "ui.scroll", "ui.key", "ui.type", "observe.capture", "observe.hover_capture",
            "observe.click", "observe.click_current", "observe.click_text", "vault.claim_summaries", "screenshot", "inventory.select", "inventory.click",
            "client.hud", "client.disconnect", "client.quit", "screen.open_pause_menu", "screen.open_mod_config",
            "screen.close", "screen.respawn", "screen.open_world", "screen.enter_world", "screen.join_server", "screen.connect",
            "jei.filter", "jei.show", "recipe.craft", "world.turn", "world.look", "world.aim.block", "world.aim.point", "world.aim.entity",
            "world.use.block", "world.use.entity", "world.attack.entity", "wait.world", "wait.screen", "wait.stable_frames",
            "assert.mod", "assert.shader", "assert.dh", "assert.dimension", "assert.screen", "assert.not_frozen");
    public static boolean allows(String action) { return SAFE.contains(action); }
    public static void validate(String action, JsonObject arguments) {
        if (!allows(action)) throw new IllegalArgumentException("Action is not qualified for background control: " + action);
        if (arguments == null) return;
        if (action.equals("ui.key")) {
            Integer key = optionalInt(arguments, "keyCode", true, "Argument 'keyCode' must be an integer");
            Integer modifiers = optionalInt(arguments, "modifiers", true, "Argument 'modifiers' must be an integer");
            if (key != null && modifiers != null && (modifiers & 2) != 0 && (key == 67 || key == 86 || key == 88)) {
                throw new IllegalArgumentException("Background clipboard shortcuts are unavailable");
            }
        }
        if (action.equals("key.raw")) {
            String key = optionalString(arguments, "key", "Argument 'key' must be a string");
            Integer modifiers = optionalInt(arguments, "modifiers", true, "Argument 'modifiers' must be an integer");
            if (key != null && modifiers != null && (modifiers & 2) != 0) {
                String normalized = key.trim().toLowerCase(Locale.ROOT);
                if (normalized.equals("c") || normalized.equals("v") || normalized.equals("x")
                        || normalized.endsWith(".c") || normalized.endsWith(".v") || normalized.endsWith(".x")) {
                    throw new IllegalArgumentException("Background clipboard shortcuts are unavailable");
                }
            }
        }
        if (action.equals("key.tap") || action.equals("key.raw")) {
            // Dynamic hold durations are intentionally rejected at admission (must be a literal 1..40 integer).
            Integer ticks = optionalInt(arguments, "ticks", false, "Background key hold must be a literal bounded integer");
            if (ticks != null && (ticks < 1 || ticks > 40)) {
                throw new IllegalArgumentException("Background key holds must be 1..40 ticks");
            }
        }
    }

    private static Integer optionalInt(JsonObject arguments, String name, boolean allowPlaceholder, String errorMessage) {
        if (!arguments.has(name)) {
            return null;
        }
        JsonElement element = arguments.get(name);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (!element.isJsonPrimitive()) {
            throw new IllegalArgumentException(errorMessage);
        }
        JsonPrimitive primitive = element.getAsJsonPrimitive();
        if (allowPlaceholder && primitive.isString() && isPlaceholder(primitive.getAsString())) {
            return null;
        }
        if (!primitive.isNumber()) {
            throw new IllegalArgumentException(errorMessage);
        }
        try {
            return primitive.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException exception) {
            throw new IllegalArgumentException(errorMessage);
        }
    }

    private static String optionalString(JsonObject arguments, String name, String errorMessage) {
        if (!arguments.has(name)) {
            return null;
        }
        JsonElement element = arguments.get(name);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(errorMessage);
        }
        String value = element.getAsString();
        return isPlaceholder(value) ? null : value;
    }

    private static boolean isPlaceholder(String value) {
        return PLAN_PLACEHOLDER.matcher(value).matches();
    }

    public static Map<String,Object> all() {
        return Map.of("protocol", 1, "exclusiveOwnership", true, "backgroundInput", true,
                "heldModifiers", true, "guiGestures", true, "semanticObservation", true,
                "nativePlans", true, "nativeGlfwPolling", false, "minimizedRendering", false,
                "allowedMutations", SAFE.stream().sorted().toList());
    }
}

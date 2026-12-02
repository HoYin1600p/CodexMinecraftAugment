package com.hoyin1600p.cma.control;

import java.util.Map;
import java.util.Set;

/** Deliberate compatibility allowlist, not an inference from legacy focus metadata. */
public final class BackgroundCapabilities {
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
    public static void validate(String action, com.google.gson.JsonObject arguments) {
        if (!allows(action)) throw new IllegalArgumentException("Action is not qualified for background control: " + action);
        if (action.equals("ui.key") && arguments.has("keyCode") && arguments.has("modifiers")) {
            int key = arguments.get("keyCode").getAsInt(), modifiers=arguments.get("modifiers").getAsInt();
            if ((modifiers & 2)!=0 && (key==67 || key==86 || key==88)) throw new IllegalArgumentException("Background clipboard shortcuts are unavailable");
        }
        if (action.equals("key.raw")) {
            String key = arguments.has("key") ? arguments.get("key").getAsString().trim().toLowerCase(java.util.Locale.ROOT) : "";
            int modifiers = arguments.has("modifiers") ? arguments.get("modifiers").getAsInt() : 0;
            if ((modifiers & 2) != 0 && (key.equals("c") || key.equals("v") || key.equals("x") || key.endsWith(".c") || key.endsWith(".v") || key.endsWith(".x")))
                throw new IllegalArgumentException("Background clipboard shortcuts are unavailable");
        }
        if ((action.equals("key.tap") || action.equals("key.raw")) && arguments.has("ticks")) {
            try {
                int ticks = arguments.get("ticks").getAsInt();
                if (ticks < 1 || ticks > 40) throw new IllegalArgumentException("Background key holds must be 1..40 ticks");
            } catch (NumberFormatException exception) { throw new IllegalArgumentException("Background key hold must be a literal bounded integer"); }
        }
    }
    public static Map<String,Object> all() {
        return Map.of("protocol", 1, "exclusiveOwnership", true, "backgroundInput", true,
                "heldModifiers", true, "guiGestures", true, "semanticObservation", true,
                "nativePlans", true, "nativeGlfwPolling", false, "minimizedRendering", false,
                "allowedMutations", SAFE.stream().sorted().toList());
    }
}

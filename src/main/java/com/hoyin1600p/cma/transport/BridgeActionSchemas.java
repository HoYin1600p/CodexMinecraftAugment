package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.scenario.ActionCatalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class BridgeActionSchemas {
    private final Map<String, ActionSchema> schemas;
    private final Set<String> readOnlyActions;

    public BridgeActionSchemas(ActionCatalog catalog) {
        Map<String, ActionSchema> values = definitions();
        if (!values.keySet().equals(catalog.actionNames())) {
            Set<String> missing = new java.util.LinkedHashSet<>(catalog.actionNames());
            missing.removeAll(values.keySet());
            Set<String> extra = new java.util.LinkedHashSet<>(values.keySet());
            extra.removeAll(catalog.actionNames());
            throw new IllegalStateException("Bridge action schema mismatch; missing=" + missing + " extra=" + extra);
        }
        schemas = Collections.unmodifiableMap(values);
        readOnlyActions = values.values().stream()
                .filter(ActionSchema::readOnly)
                .map(ActionSchema::name)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public List<ActionSchema> all() {
        return schemas.values().stream().sorted(java.util.Comparator.comparing(ActionSchema::name)).toList();
    }

    public ActionSchema get(String name) {
        return schemas.get(name);
    }

    public Set<String> readOnlyActions() {
        return readOnlyActions;
    }

    private static Map<String, ActionSchema> definitions() {
        Map<String, ActionSchema> values = new LinkedHashMap<>();

        add(values, "message", "communication", false, "Display a client-only message.",
                req("text", "string", "Message text."));
        add(values, "chat", "communication", false, "Send ordinary server-visible chat.",
                req("text", "string", "Chat text."));
        add(values, "command", "communication", false, "Send an ordinary Minecraft command.",
                req("command", "string", "Command text with or without a leading slash."));
        add(values, "look", "view", false, "Set absolute player yaw and pitch.",
                req("yaw", "number", "Minecraft yaw."), range(req("pitch", "number", "Pitch."), -90, 90));
        add(values, "teleport", "movement", false, "Request a server-authoritative teleport.",
                req("x", "number", "X coordinate."), req("y", "number", "Y coordinate."),
                req("z", "number", "Z coordinate."), req("yaw", "number", "Final yaw."),
                range(req("pitch", "number", "Final pitch."), -90, 90));
        add(values, "move", "movement", false, "Move directly along a deterministic local path.",
                req("x", "number", "X coordinate."), req("y", "number", "Y coordinate."),
                req("z", "number", "Z coordinate."), req("yaw", "number", "Final yaw."),
                range(req("pitch", "number", "Final pitch."), -90, 90),
                min(req("blocksPerSecond", "number", "Requested movement speed."), 0));
        add(values, "wait", "wait", true, "Wait for client ticks.",
                range(req("ticks", "integer", "Client ticks to wait."), 0, 72000));
        add(values, "screenshot", "observation", true, "Capture a normal Minecraft PNG screenshot.",
                opt("name", "string", null, "Optional safe screenshot filename."));

        add(values, "client.fullscreen", "client", false, "Set fullscreen mode.",
                req("enabled", "boolean", "Desired fullscreen state."));
        add(values, "client.resize", "client", false, "Resize the window while windowed.",
                range(req("width", "integer", "Window width."), 320, 16384),
                range(req("height", "integer", "Window height."), 240, 16384));
        add(values, "client.hud", "client", false, "Set HUD visibility.",
                req("hidden", "boolean", "Whether the HUD is hidden."));
        add(values, "client.render_distance", "client", false, "Set vanilla render distance.",
                range(req("chunks", "integer", "Render-distance chunks."), 2, 64));
        add(values, "client.reload_resources", "client", false, "Reload client resources.");

        add(values, "key.press", "input", false, "Press and hold a Minecraft key mapping.",
                req("key", "string", "Key mapping translation key."));
        add(values, "key.release", "input", false, "Release a Minecraft key mapping.",
                req("key", "string", "Key mapping translation key."));
        add(values, "key.tap", "input", false, "Tap a Minecraft key mapping.",
                req("key", "string", "Key mapping translation key."),
                range(opt("ticks", "integer", 1, "Ticks to hold."), 1, 1200));
        add(values, "key.release_all", "input", false, "Release all CMA-owned input.");

        add(values, "ui.click", "ui", false, "Click the current screen at GUI coordinates.",
                req("x", "number", "GUI X coordinate."), req("y", "number", "GUI Y coordinate."),
                range(opt("button", "integer", 0, "Mouse button."), 0, 8));
        add(values, "ui.scroll", "ui", false, "Scroll the current screen at GUI coordinates.",
                req("x", "number", "GUI X coordinate."), req("y", "number", "GUI Y coordinate."),
                req("amount", "number", "Scroll amount."));
        add(values, "ui.key", "ui", false, "Dispatch a GLFW key event to the current screen.",
                req("keyCode", "integer", "GLFW key code."), opt("scanCode", "integer", 0, "Platform scan code."),
                opt("modifiers", "integer", 0, "GLFW modifier mask."));
        add(values, "ui.type", "ui", false, "Type text into the current focused screen element.",
                req("text", "string", "Text to type."));

        add(values, "observe.capture", "observation", true, "Capture semantic state and a JPEG framebuffer.",
                opt("reason", "string", "scenario", "Capture reason."));
        add(values, "observe.click", "observation", false, "Click a current semantic widget safely.",
                req("frameId", "integer", "Observation frame ID."), req("elementId", "string", "Stable element ID."),
                range(opt("button", "integer", 0, "Mouse button."), 0, 8));
        add(values, "observe.click_current", "observation", false,
                "Resolve an observed element ID against the live screen and click it without an exact frame dependency.",
                req("elementId", "string", "Stable element ID."),
                range(opt("button", "integer", 0, "Mouse button."), 0, 8));
        add(values, "observe.status", "observation", true, "Read observation service status.");

        add(values, "inventory.inspect", "inventory", true,
                "Read the synchronized player inventory or open container menu, carried stack, and slot roles.");
        add(values, "inventory.click", "inventory", false,
                "Click a synchronized menu slot through Minecraft's normal server-authoritative menu protocol.",
                min(req("menuId", "integer", "Expected synchronized menu ID."), 0),
                min(req("slotIndex", "integer", "Current menu slot index."), 0),
                range(opt("button", "integer", 0, "Menu click button."), 0, 8),
                enumeration(req("clickType", "string", "Minecraft menu click type."),
                        "pickup", "quick_move", "swap", "clone", "throw", "quick_craft", "pickup_all"),
                opt("expectedFingerprint", "string", null, "Optional full inventory fingerprint guard."),
                opt("expectedItem", "string", null, "Optional expected slot item registry ID."),
                min(opt("expectedCount", "integer", null, "Optional expected slot stack count."), 0),
                opt("expectedCarriedItem", "string", null, "Optional expected carried item registry ID."));

        add(values, "profile.start", "profile", false, "Start the configured Spark client profiler.");
        add(values, "profile.stop", "profile", false, "Stop Spark and await its report URL.");
        add(values, "profile.report", "profile", true, "Read the latest detected Spark report.");
        add(values, "profile.timed", "profile", false, "Run a named timed Spark profile.",
                opt("name", "string", "scenario", "Profile marker name."),
                range(req("durationTicks", "integer", "Profile duration in ticks."), 20, 144000));

        add(values, "diagnostics.snapshot", "diagnostics", true, "Capture a structured client snapshot.");
        add(values, "diagnostics.bundle", "diagnostics", true, "Write a bounded diagnostic bundle.",
                opt("name", "string", "scenario", "Safe bundle label."));
        add(values, "diagnostics.marker", "diagnostics", true, "Write a diagnostic marker to latest.log.",
                req("message", "string", "Marker text."));
        add(values, "diagnostics.threads", "diagnostics", true, "Capture a JVM thread dump.");
        add(values, "render.status", "diagnostics", true, "Read render-stack and OpenGL status.");

        add(values, "shader.set", "render", false, "Enable or disable Oculus shaders.",
                req("enabled", "boolean", "Desired shader state."));
        add(values, "shader.reload", "render", false, "Reload the active shader pack.");
        add(values, "shader.select", "render", false, "Select a shader pack.",
                req("pack", "string", "Shader-pack filename."));
        add(values, "shader.option", "render", false, "Set a shader option.",
                req("option", "string", "Option key."), req("value", "string", "Option value."));
        add(values, "dh.set", "render", false, "Enable or disable Distant Horizons rendering.",
                req("enabled", "boolean", "Desired DH state."));
        add(values, "dh.rebuild", "render", false, "Request a nearby DH rebuild.",
                min(req("radius", "integer", "Chunk radius."), 0));

        add(values, "input.trace", "diagnostics", false, "Enable or disable CMA key-event tracing.",
                req("enabled", "boolean", "Desired tracing state."));
        add(values, "input.bindings", "diagnostics", true, "Find bindings for a GLFW key and scan code.",
                req("key", "integer", "GLFW key code."), opt("scanCode", "integer", 0, "Platform scan code."));
        add(values, "input.recent", "diagnostics", true, "Read recent traced key events.",
                range(opt("limit", "integer", 64, "Maximum records."), 1, 4096));
        add(values, "input.conflicts", "diagnostics", true, "Report conflicting Minecraft key mappings.");

        add(values, "baritone.goto", "navigation", false, "Navigate with the embedded conservative Baritone.",
                req("x", "integer", "Block X."), req("y", "integer", "Block Y."),
                req("z", "integer", "Block Z."), range(opt("radius", "integer", 0, "Goal radius."), 0, 128));
        add(values, "baritone.stop", "navigation", false, "Stop active Baritone navigation.");
        add(values, "baritone.policy", "navigation", false, "Reapply the configured Baritone safety policy.");

        add(values, "benchmark.status", "benchmark", true, "Read VH Benchmark automation status.");
        add(values, "benchmark.configure", "benchmark", false, "Configure session-only VH Benchmark settings.",
                range(opt("speed", "number", null, "Flight speed in blocks per second."), 0.1, 256),
                range(opt("preloadRuns", "integer", null, "Unmeasured preload flights."), 0, 20),
                range(opt("warmupTicks", "integer", null, "Warmup ticks before each trial."), 0, 72000),
                range(opt("maxTrialTicks", "integer", null, "Per-trial route timeout."), 20, 72000),
                range(opt("compareCycles", "integer", null, "Default ABBA comparison cycles."), 1, 20),
                opt("frameCsv", "boolean", null, "Write compressed raw frame data."),
                opt("forceSpectator", "boolean", null, "Temporarily request spectator mode."));
        add(values, "benchmark.run", "benchmark", false, "Run and await an autonomous VH Benchmark test.",
                enumeration(req("mode", "string", "Benchmark mode."),
                        "flight", "compare", "compare-exact", "diagnose", "route"),
                req("profile", "string", "Safe result profile name."),
                range(opt("count", "integer", 1,
                        "Flight runs, ABBA cycles, or exact trials per condition."), 1, 100),
                opt("routeFile", "string", "", "Route filename for route mode."),
                range(opt("timeoutTicks", "integer", 144000, "Action-level benchmark timeout."), 20, 144000),
                opt("disableAfter", "boolean", true, "Return VH Benchmark to dormant mode after completion."));
        add(values, "benchmark.abort", "benchmark", false, "Abort the active VH Benchmark run.");

        add(values, "world.checkpoint.save", "world", false, "Save a process-local player checkpoint.",
                req("name", "string", "Checkpoint name."));
        add(values, "world.checkpoint.list", "world", true, "List process-local checkpoints.");
        add(values, "world.checkpoint.delete", "world", false, "Delete one checkpoint.",
                req("name", "string", "Checkpoint name."));
        add(values, "world.checkpoint.clear", "world", false, "Delete all checkpoints.");
        add(values, "world.checkpoint.return", "world", false, "Navigate to a saved checkpoint.",
                req("name", "string", "Checkpoint name."),
                range(opt("radius", "integer", 0, "Goal radius."), 0, 128));
        add(values, "world.turn", "world", false, "Turn relative to the current view.",
                req("yawDelta", "number", "Relative yaw."),
                opt("pitchDelta", "number", 0.0, "Relative pitch."));
        add(values, "world.look", "world", false, "Look at a world-space point.",
                req("x", "number", "World X."), req("y", "number", "World Y."),
                req("z", "number", "World Z."));
        add(values, "world.aim.block", "world", false, "Aim at a shape-aware point on a loaded block.",
                req("x", "integer", "Block X."), req("y", "integer", "Block Y."),
                req("z", "integer", "Block Z."));
        add(values, "world.aim.entity", "world", false, "Aim at a loaded entity.",
                req("uuid", "uuid", "Entity UUID."));
        add(values, "world.walk.forward", "world", false, "Walk using normal forward input.",
                min(req("distance", "number", "Distance in blocks."), 0));
        add(values, "world.walk.cardinal", "world", false, "Walk in a cardinal direction.",
                min(req("distance", "number", "Distance in blocks."), 0),
                enumeration(req("direction", "string", "Cardinal direction."), "north", "east", "south", "west"));
        add(values, "world.inspect.crosshair", "world", true, "Inspect the current crosshair target.");
        add(values, "world.inspect.blocks", "world", true, "Scan loaded blocks around the player.",
                opt("selector", "string", "*", "Registry ID or wildcard."),
                min(req("radius", "integer", "Loaded-block radius."), 0),
                range(opt("limit", "integer", 256, "Maximum records."), 1, 4096));
        add(values, "world.inspect.entities", "world", true, "Scan loaded entities around the player.",
                opt("selector", "string", "*", "Registry ID or wildcard."),
                min(req("radius", "number", "Loaded-entity radius."), 0),
                range(opt("limit", "integer", 256, "Maximum records."), 1, 4096));
        add(values, "world.use.block", "world", false, "Use a freshly verified crosshair block.",
                req("expectedId", "string", "Expected block registry ID."),
                opt("x", "integer", null, "Optional exact block X."),
                opt("y", "integer", null, "Optional exact block Y."),
                opt("z", "integer", null, "Optional exact block Z."));
        add(values, "world.use.entity", "world", false, "Use a freshly verified crosshair entity.",
                req("expectedId", "string", "Expected entity registry ID."),
                opt("uuid", "uuid", null, "Optional exact entity UUID."));
        add(values, "world.attack.entity", "world", false, "Attack a freshly verified crosshair entity.",
                req("expectedId", "string", "Expected entity registry ID."),
                opt("uuid", "uuid", null, "Optional exact entity UUID."));

        add(values, "wait.world", "wait", true, "Wait for a playable client world.",
                range(opt("timeoutTicks", "integer", 1200, "Wait timeout."), 1, 144000));
        add(values, "wait.screen", "wait", true, "Wait for a matching screen.",
                req("contains", "string", "Screen class/title substring."),
                range(opt("timeoutTicks", "integer", 1200, "Wait timeout."), 1, 144000));
        add(values, "wait.stable_frames", "wait", true, "Wait for a stable frame-time window.",
                min(opt("maximumMilliseconds", "number", 33.4, "Maximum frame time."), 0),
                min(opt("consecutiveFrames", "integer", 20, "Required consecutive frames."), 1),
                range(opt("timeoutTicks", "integer", 1200, "Wait timeout."), 1, 144000));

        add(values, "assert.mod", "assertion", true, "Assert whether a mod is loaded.",
                req("modId", "string", "Forge mod ID."), opt("loaded", "boolean", true, "Expected state."));
        add(values, "assert.shader", "assertion", true, "Assert Oculus shader state.",
                req("enabled", "boolean", "Expected state."));
        add(values, "assert.dh", "assertion", true, "Assert Distant Horizons state.",
                req("enabled", "boolean", "Expected state."));
        add(values, "assert.dimension", "assertion", true, "Assert the current dimension.",
                req("dimension", "string", "Expected dimension registry ID."));
        add(values, "assert.screen", "assertion", true, "Assert the current screen.",
                req("contains", "string", "Screen class/title substring."));
        add(values, "assert.not_frozen", "assertion", true, "Assert recent observations do not indicate a frozen scene.");

        return values;
    }

    private static void add(
            Map<String, ActionSchema> values,
            String name,
            String category,
            boolean readOnly,
            String summary,
            ArgumentSchema... arguments
    ) {
        ActionSchema previous = values.put(name, new ActionSchema(
                name,
                category,
                readOnly,
                summary,
                List.of(arguments),
                true
        ));
        if (previous != null) {
            throw new IllegalStateException("Duplicate bridge action schema: " + name);
        }
    }

    private static ArgumentSchema req(String name, String type, String description) {
        return new ArgumentSchema(name, type, true, null, null, null, List.of(), description);
    }

    private static ArgumentSchema opt(String name, String type, Object defaultValue, String description) {
        return new ArgumentSchema(name, type, false, defaultValue, null, null, List.of(), description);
    }

    private static ArgumentSchema range(ArgumentSchema value, double minimum, double maximum) {
        return value.withRange(minimum, maximum);
    }

    private static ArgumentSchema min(ArgumentSchema value, double minimum) {
        return value.withRange(minimum, null);
    }

    private static ArgumentSchema enumeration(ArgumentSchema value, String... options) {
        return value.withEnum(List.of(options));
    }

    public record ActionSchema(
            String name,
            String category,
            boolean readOnly,
            String summary,
            List<ArgumentSchema> arguments,
            boolean additionalArgumentsIgnored
    ) {
    }

    public record ArgumentSchema(
            String name,
            String type,
            boolean required,
            Object defaultValue,
            Double minimum,
            Double maximum,
            List<String> enumValues,
            String description
    ) {
        private ArgumentSchema withRange(Double minimum, Double maximum) {
            return new ArgumentSchema(
                    name, type, required, defaultValue, minimum, maximum,
                    enumValues, description
            );
        }

        private ArgumentSchema withEnum(List<String> values) {
            return new ArgumentSchema(
                    name, type, required, defaultValue, minimum, maximum,
                    Collections.unmodifiableList(new ArrayList<>(values)), description
            );
        }
    }
}

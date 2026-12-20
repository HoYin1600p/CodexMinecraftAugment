package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.control.GuiScaleRules;
import com.hoyin1600p.cma.scenario.ActionCatalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class BridgeActionSchemas {
    private static final String COMPACT_INVENTORY = "Recommended for agents: only non-empty slots (slot, role, item, count, "
            + "damage, custom name, SNBT), empty slots counted by role, no class names or GUI coordinates. "
            + "menuId, slot indexes and fingerprint still support guarded inventory.click.";
    /** The single declaration of action names, arguments, types, ranges and defaults. */
    private static final Map<String, ActionSchema> DEFINITIONS = Collections.unmodifiableMap(definitions());

    private final Map<String, ActionSchema> schemas;
    private final Set<String> readOnlyActions;

    public static Map<String, ActionSchema> definitionsByName() {
        return DEFINITIONS;
    }

    public BridgeActionSchemas(ActionCatalog catalog) {
        Map<String, ActionSchema> values = new LinkedHashMap<>(DEFINITIONS);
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

        add(values, "agent.context", "agent", true,
                "Return compact player, screen, inventory, crosshair, and recommended-action context.");
        add(values, "state.chat", "state", true, "Read bounded incoming chat messages after a sequence cursor.",
                min(opt("afterSequence", "integer", 0, "Last consumed chat sequence."), 0),
                range(opt("limit", "integer", 50, "Maximum messages returned."), 1, 100));
        add(values, "state.players", "state", true, "Read the current online player-list entries.");
        add(values, "state.full", "state", true,
                "Read combined screen, player, crosshair, inventory, chat, player-list, and controlled-input state without a framebuffer capture.",
                min(opt("afterSequence", "integer", 0, "Last consumed chat sequence."), 0),
                range(opt("chatLimit", "integer", 50, "Maximum messages returned."), 1, 100),
                opt("compact", "boolean", false, COMPACT_INVENTORY));

        add(values, "message", "communication", false, "Display a client-only message.",
                req("text", "string", "Message text."));
        add(values, "chat", "communication", false, "Send ordinary server-visible chat.",
                req("text", "string", "Chat text."));
        add(values, "command", "communication", false,
                "Send a Minecraft command and wait for acknowledgement or rejection feedback.",
                req("command", "string", "Command text with or without a leading slash."),
                range(opt("feedbackTicks", "integer", 20, "Ticks to wait for Minecraft feedback."), 1, 100),
                opt("allowUnverified", "boolean", false,
                        "Treat a dispatch with no acknowledgement as successful but explicitly unverified."));
        add(values, "look", "view", false, "Set absolute player yaw and pitch.",
                req("yaw", "number", "Minecraft yaw."), range(req("pitch", "number", "Pitch."), -90, 90));
        add(values, "teleport", "movement", false, "Request a server-authoritative teleport.",
                req("x", "number", "X coordinate."), req("y", "number", "Y coordinate."),
                req("z", "number", "Z coordinate."), req("yaw", "number", "Final yaw."),
                range(req("pitch", "number", "Final pitch."), -90, 90));
        add(values, "teleport.safe", "movement", false,
                "Teleport without falling: flight (creative/spectator) or Slow Falling first, then wait until the player "
                        + "is there and report the floor below, any fall, damage, death and incidents.",
                req("x", "number", "X coordinate."), req("y", "number", "Y coordinate."),
                req("z", "number", "Z coordinate."), req("yaw", "number", "Final yaw."),
                range(req("pitch", "number", "Final pitch."), -90, 90),
                opt("dimension", "string", "", "Target dimension id; empty keeps the current one."),
                enumeration(opt("safety", "string", "auto",
                        "auto flies in creative or spectator and slow-falls elsewhere (also for a survival player allowed to "
                                + "fly) and teleports unprotected, with a warning, when the server refuses Slow Falling; "
                                + "slow_falling fails then; fly forces flight; none is a plain teleport with the report."),
                        "auto", "fly", "slow_falling", "none"),
                range(opt("settleTicks", "integer", 20, "Ticks to watch the player after arriving."), 0, 200),
                range(opt("timeoutTicks", "integer", 200, "Ticks allowed to arrive."), 20, 1200));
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
        add(values, "client.gui_scale", "client", false, GuiScaleRules.DESCRIPTION,
                min(req("scale", "integer", GuiScaleRules.SCALE_DESCRIPTION), 0));
        add(values, "client.video_settings", "client", false,
                "Set and persist VSync and the 1.18.2 frame limiter.",
                req("vsync", "boolean", "Requested VSync state."),
                range(req("frameLimit", "integer", "Requested FPS limit; 260 is unlimited."), 10, 260));
        add(values, "client.reload_resources", "client", false, "Reload client resources.");
        add(values, "client.disconnect", "client", false,
                "Gracefully leave the current world and wait for the title screen.");
        add(values, "client.quit", "client", false,
                "Save and disconnect, then schedule normal shutdown after a two-second acknowledgement window. Verify process exit separately.");

        add(values, "key.press", "input", false, "Press and hold a Minecraft key mapping.",
                req("key", "string", "Key mapping translation key."));
        add(values, "key.release", "input", false, "Release a Minecraft key mapping.",
                req("key", "string", "Key mapping translation key."));
        add(values, "key.tap", "input", false, "Tap a Minecraft key mapping.",
                req("key", "string", "Key mapping translation key."),
                range(opt("ticks", "integer", 1, "Ticks to hold."), 1, 1200));
        add(values, "key.raw", "input", false,
                "Press, hold and release a raw keyboard key or mouse button through Minecraft's KeyboardHandler/MouseHandler, "
                        + "for keys that are not key mappings (F3 debug screen, F3 combos via holdKey) and mods that read raw input events. "
                        + "F11 and F3+C are refused.",
                req("key", "string", "Raw key: F3, B, LEFT_SHIFT, SPACE, key.keyboard.f3, left/right/middle or mouse4."),
                opt("holdKey", "string", "", "Optional raw key held around key, e.g. F3 for F3+B."),
                range(opt("ticks", "integer", 2, "Ticks to hold before release."), 1, 100),
                range(opt("modifiers", "integer", 0, "GLFW modifier bits passed with the event (1 Shift, 2 Control, 4 Alt)."), 0, 15),
                min(opt("cursorX", "number", null, "Optional GUI x (with cursorY) where the render-time cursor stays while the key is held and one tick after the release, for screens that open on a held key and act on release from the cursor position (mod radial menus)."), 0),
                min(opt("cursorY", "number", null, "Optional GUI y, given together with cursorX."), 0));
        add(values, "key.release_all", "input", false, "Release all CMA-owned input.");
        add(values, "window.pointer", "window_input", false,
                "Move a virtual pointer through the game window's GLFW cursor callback; reaches in-game Dear ImGui UIs. "
                        + "Coordinates are GLFW window coordinates (top-left origin). Starts window input; end with window.release.",
                min(req("x", "number", "Window x."), 0), min(req("y", "number", "Window y."), 0));
        add(values, "window.button", "window_input", false,
                "Press or release a virtual mouse button through the window callback (after window.pointer); use for drags.",
                range(opt("button", "integer", 0, "GLFW mouse button 0..7."), 0, 7),
                enumeration(req("action", "string", "press or release."), "press", "release"),
                range(opt("modifiers", "integer", 0, "GLFW modifier mask."), 0, 63));
        add(values, "window.click", "window_input", false,
                "Move the virtual pointer and click through the window callbacks, holding for ticks.",
                min(req("x", "number", "Window x."), 0), min(req("y", "number", "Window y."), 0),
                range(opt("button", "integer", 0, "GLFW mouse button 0..7."), 0, 7),
                range(opt("modifiers", "integer", 0, "GLFW modifier mask."), 0, 63),
                range(opt("ticks", "integer", 2, "Client ticks to hold the button."), 1, 40));
        add(values, "window.scroll", "window_input", false,
                "Move the virtual pointer and scroll through the window scroll callback.",
                min(req("x", "number", "Window x."), 0), min(req("y", "number", "Window y."), 0),
                opt("horizontal", "number", 0.0D, "Horizontal offset."), opt("vertical", "number", 0.0D, "Vertical offset; positive scrolls up."));
        add(values, "window.key", "window_input", false,
                "Tap, press or release a GLFW key through the window key callback (reaches ImGui and Minecraft).",
                range(req("keyCode", "integer", "GLFW key code."), 32, 348),
                opt("scanCode", "integer", 0, "Platform scan code; 0 resolves it from the key code."),
                enumeration(opt("action", "string", "tap", "tap, press or release."), "tap", "press", "release"),
                range(opt("modifiers", "integer", 0, "GLFW modifier mask."), 0, 63),
                range(opt("ticks", "integer", 2, "Client ticks to hold a tap."), 1, 40));
        add(values, "window.type", "window_input", false, "Type text through the window character callback.",
                req("text", "string", "Text, at most 4096 characters."));
        add(values, "window.release", "window_input", false,
                "Release every virtual window button and key and return GLFW polling to the OS.");
        add(values, "input.pulse", "input", false, "Hold logical bindings for at most 40 ticks or two wall-clock seconds, then release.",
                req("keys","array","1..16 logical key mapping names."),range(opt("ticks","integer",1,"Hold ticks."),1,40));
        add(values, "ui.gesture", "screen", false, "Bounded hover/click/double_click/drag, independent of the host cursor; inspect resulting pixels/state.",
                req("kind","string","hover, click, double_click or drag."),req("points","array","1..40 GUI x/y points."),
                req("screenEpoch","integer","Current control observation screen epoch."),range(opt("ticks","integer",2,"Hold ticks."),1,40),
                range(opt("button","integer",0,"Mouse button."),0,2),range(opt("modifiers","integer",0,"Shift=1, Control=2, Alt=4."),0,7));
        add(values, "clipboard.set", "screen", false, "Put text on the private in-game clipboard and switch the game to it until the bridge disarms: paste buttons read it and copy buttons write into it; the host clipboard is never read or written.",
                req("text","string","At most 32767 characters."));
        add(values, "clipboard.get", "screen", true, "Read the private in-game clipboard, e.g. what a mod's copy button wrote after clipboard.set or while CMA owned input.");
        add(values, "ui.replace_text", "screen", false, "Replace a visible editable vanilla EditBox without clipboard access; focus the one at x,y first when given; return equality verification.",
                req("text","string","At most 4096 characters."),req("screenEpoch","integer","Current screen epoch from status, state.full or screen.inspect."),
                min(opt("x","integer",null,"Optional GUI-scaled X inside the target EditBox; requires y."),0),
                min(opt("y","integer",null,"Optional GUI-scaled Y inside the target EditBox; requires x."),0));
        add(values, "input.apply", "input", false,
                "Atomically apply multiple key states, optional absolute view, and optional hotbar selection.",
                opt("keys", "object", Map.of(), "Translation-key names mapped to pressed true or released false."),
                opt("yaw", "number", null, "Optional absolute Minecraft yaw."),
                range(opt("pitch", "number", null, "Optional absolute pitch."), -90, 90),
                range(opt("hotbarSlot", "integer", null, "Optional zero-based hotbar slot."), 0, 8),
                opt("releaseUnspecified", "boolean", false, "Release every CMA-owned key before applying listed states."));
        add(values, "mouse.scroll", "input", false,
                "Dispatch a normal Minecraft mouse-wheel event through MouseHandler.",
                range(req("vertical", "number", "Raw vertical wheel offset; one notch is normally 1 or -1."), -100, 100),
                range(opt("horizontal", "number", 0.0, "Optional raw horizontal wheel offset."), -100, 100));

        add(values, "ui.click", "ui", false, "Click the current screen at GUI coordinates.",
                req("x", "number", "GUI X coordinate."), req("y", "number", "GUI Y coordinate."),
                range(opt("button", "integer", 0, "Mouse button."), 0, 8),
                range(opt("modifiers", "integer", 0, "GLFW modifier mask: Shift=1, Control=2, Alt=4, Super=8."), 0, 15));
        add(values, "ui.scroll", "ui", false, "Scroll the current screen at GUI coordinates.",
                req("x", "number", "GUI X coordinate."), req("y", "number", "GUI Y coordinate."),
                req("amount", "number", "Scroll amount."),
                range(opt("modifiers", "integer", 0, "GLFW modifier mask held during the scroll: Shift=1, Control=2, Alt=4, Super=8."), 0, 15));
        add(values, "ui.key", "ui", false, "Dispatch a GLFW key event to the current screen.",
                req("keyCode", "integer", "GLFW key code."), opt("scanCode", "integer", 0, "Platform scan code."),
                opt("modifiers", "integer", 0, "GLFW modifier mask."));
        add(values, "ui.type", "ui", false, "Type text into the current focused screen element.",
                req("text", "string", "Text to type."));

        add(values, "observe.capture", "observation", true, "Capture semantic state and a JPEG framebuffer.",
                opt("reason", "string", "scenario", "Capture reason."),
                enumeration(opt("source", "string", "world",
                        "world: Minecraft's main render target. window: the composited window back buffer before the swap, "
                                + "including overlays drawn outside the main target (for example Dear ImGui editors); "
                                + "needs a visible, unobscured window."), "world", "window"),
                range(opt("timeoutTicks", "integer", 600,
                        "Maximum client ticks to wait for observation readback completion."), 20, 7200));
        add(values, "observe.hover_capture", "observation", false,
                "Hold a virtual GUI hover and Screen modifiers through rendered frames, then capture a private PNG. Use menuId + slotIndex OR x + y. Ten second deadline; inspect pixels before claiming tooltip content.",
                min(opt("menuId", "integer", null, "Expected synchronized menu ID; required with slotIndex."), 0),
                min(opt("slotIndex", "integer", null, "Nonempty active menu slot; excludes x/y."), 0),
                min(opt("x", "number", null, "GUI-scaled coordinate; requires y, excludes slotIndex."), 0),
                min(opt("y", "number", null, "GUI-scaled coordinate; requires x, excludes slotIndex."), 0),
                range(opt("modifiers", "integer", 1, "Screen helper mask: Shift=1, Control=2, Alt=4. Not a remapped sneak key or native OS input."), 0, 7),
                range(opt("settleFrames", "integer", 2, "Complete hover-rendered frames before capture."), 2, 60),
                opt("includeText", "boolean", false, "Also return data.text, the text, item icons and tooltip lines drawn "
                        + "while the hover was held (source tooltip, item or font, with GUI x/y and colour), and data.textCapture."));
        add(values, "observe.particles", "observation", true,
                "Read-only census of the live client particles. Returns data.count (matches), data.engineTotal (all live "
                        + "particles), data.byType (type id to count), data.bbox (min/max x,y,z or null), data.colors (top 8 "
                        + "r,g,b buckets with counts, 0-255) and data.particles (type, x, y, z, r, g, b, age; capped by limit). "
                        + "Particles added without a type (for example firework sparks) report unknown:<class>. "
                        + "A particle is counted only while it is alive, so read soon after causing it.",
                opt("type", "string", "*", "Particle type id such as minecraft:flame (namespace optional), or * for all."),
                opt("centerX", "number", null, "Centre of the radius filter; give all three or none (none: the player)."),
                opt("centerY", "number", null, "Centre Y."),
                opt("centerZ", "number", null, "Centre Z."),
                min(opt("radius", "number", null, "Only particles within this many blocks of the centre; omit for every particle."), 0),
                range(opt("limit", "integer", 64, "Entries returned in data.particles (counts still cover every match)."), 0, 1000));
        add(values, "observe.click", "observation", false, "Click a current semantic widget safely.",
                req("frameId", "integer", "Observation frame ID."), req("elementId", "string", "Stable element ID."),
                range(opt("button", "integer", 0, "Mouse button."), 0, 8),
                range(opt("modifiers", "integer", 0, "GLFW modifier mask: Shift=1, Control=2, Alt=4, Super=8."), 0, 15));
        add(values, "observe.click_text", "observation", false,
                "Click the first visible, active widget whose text matches (case ignored), e.g. a Claim or Done button; "
                        + "no coordinates, so it survives GUI scale changes.",
                req("text", "string", "Widget text as screen.inspect reports it."),
                range(opt("button", "integer", 0, "Mouse button."), 0, 8));
        add(values, "observe.click_current", "observation", false,
                "Resolve an observed element ID against the live screen and click it without an exact frame dependency.",
                req("elementId", "string", "Stable element ID."),
                range(opt("button", "integer", 0, "Mouse button."), 0, 8),
                range(opt("modifiers", "integer", 0, "GLFW modifier mask: Shift=1, Control=2, Alt=4, Super=8."), 0, 15));
        add(values, "observe.status", "observation", true, "Read observation service status.");
        add(values, "screen.inspect", "observation", true,
                "Read the open screen's semantic widgets (IDs, text, bounds, state, values) without a framebuffer "
                        + "capture. Use observe.capture when appearance itself must be checked.",
                opt("actionableOnly", "boolean", false, "Return only widgets with clickable bounds."),
                opt("includeText", "boolean", false, "Also return text, item icons and tooltips drawn by the screen "
                        + "(labels, tabs and panels that mod screens draw without widgets), with GUI positions. "
                        + "Waits for the next rendered frame(s). Appearance still needs observe.capture."),
                range(opt("frames", "integer", 1, "Rendered frames to merge when includeText is true."), 1, 5),
                opt("overlays", "boolean", false, "With includeText, also record what other mods draw over the "
                        + "screen afterwards (for example JEI's ingredient list, often hundreds of item entries)."));
        add(values, "observe.heartbeat", "observation", true,
                "Turn periodic heartbeat captures on for visual/render testing (flicker, corruption, frozen frames, "
                        + "watching a scene over time) or off. Lasts until called without intervalTicks or logout. "
                        + "Heartbeat is off by default; ordinary testing captures on demand.",
                range(opt("intervalTicks", "integer", null,
                        "Capture interval in ticks (100 = 5 s); 0 disables; omit to return to the config."), 0, 72000));
        add(values, "observe.sounds", "observation", true,
                "Record the sounds the client plays (client-side and server-sent, positioned and UI) in a ring buffer of "
                        + com.hoyin1600p.cma.observation.SoundRecorder.CAPACITY + " entries. start clears the buffer and begins recording; "
                        + "read returns data.sounds (id, category, x, y, z, volume, pitch, tick, gameTime), oldest first; "
                        + "stop ends recording but keeps the buffer.",
                enumeration(opt("mode", "string", "read",
                        "start: clear the buffer and record; read: return the recorded sounds; stop: stop recording."),
                        "start", "read", "stop"),
                min(opt("since", "integer", null,
                        "read only: keep entries whose client tick is at least this value (data.tick is the current tick)."), 0),
                opt("contains", "string", null, "read only: keep entries whose sound id contains this text, case-insensitive."));

        add(values, "inventory.inspect", "inventory", true,
                "Read the synchronized menu, selected/carried stacks, complete stack NBT, slot roles, and fingerprint.",
                opt("compact", "boolean", false, COMPACT_INVENTORY));
        add(values, "inventory.tooltip", "inventory", true,
                "Read the tooltip lines the game would show for one item, without hovering it. Give exactly one of slot, "
                        + "menuSlot, held=true or item. Returns data.item, data.count, data.lines (plain text) and "
                        + "data.linesRaw (component JSON, one string per line).",
                range(opt("slot", "integer", null, "Player inventory slot: 0-8 hotbar, 9-35 main, 36-39 armor, 40 offhand."), 0, 40),
                min(opt("menuSlot", "integer", null, "Slot index in the currently open container menu."), 0),
                opt("held", "boolean", null, "true: the main-hand stack."),
                opt("item", "string", null, "Item id with optional data, for example minecraft:stick or minecraft:diamond_sword{display:{Lore:['\"x\"']}}; built client-side."),
                opt("advanced", "boolean", false, "true: advanced tooltips (F3+H), which add the registry id and durability."),
                range(opt("modifiers", "integer", 0, "GLFW modifier mask the lines are read with: Shift=1, Control=2, Alt=4, Super=8. "
                        + "Shift-gated lines (hold Shift for details) only appear with modifiers=1."), 0, 15));
        add(values, "inventory.select", "inventory", false,
                "Select an item by registry ID, moving it into a requested hotbar slot when necessary.",
                req("item", "string", "Item registry ID."),
                range(opt("preferredHotbarSlot", "integer", 0, "Hotbar destination when the item is in main inventory."), 0, 8));
        add(values, "inventory.click", "inventory", false,
                "Dispatch a guarded vanilla menu packet, not a custom screen handler. Verify inventory/server state afterward; use observed ui.click for custom AE2 screen actions.",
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
        add(values, "input.catalog", "diagnostics", true,
                "Read every assigned key mapping, category, modifier, context, state, and conflict.");

        add(values, "screen.worlds", "screen", true, "List visible singleplayer world entries semantically.");
        add(values, "screen.open_world", "screen", false, "Open one exact singleplayer world entry.",
                opt("folderId", "string", null, "Exact unique save folder ID; use alone, not name or index."),
                opt("name", "string", "", "Exact world display name."),
                min(opt("index", "integer", null, "Optional current list index."), 0),
                opt("confirmExperimental", "boolean", true, "Press I know what I'm doing! on the experimental-settings load warning that mod worldgen can raise; result reports experimentalConfirmed."),
                range(opt("overlayWaitTicks", "integer", 600, "Maximum client ticks to wait for resource-loading/splash overlay to clear."), 20, 6000));
        add(values, "screen.enter_world", "screen", false,
                "From the title menu, world list or disconnected screen, open one exact world; without a selector, require exactly one world.",
                opt("folderId", "string", null, "Exact unique save folder ID; use alone, not name or index."),
                opt("name", "string", "", "Exact world display name."),
                min(opt("index", "integer", null, "Optional current list index."), 0),
                opt("confirmExperimental", "boolean", true, "Press I know what I'm doing! on the experimental-settings load warning that mod worldgen can raise; result reports experimentalConfirmed."),
                range(opt("overlayWaitTicks", "integer", 600, "Maximum client ticks to wait for resource-loading/splash overlay to clear."), 20, 6000));
        add(values, "screen.create_world", "screen", false,
                "Singleplayer only, and only while no world is loaded (title or world-list screens, including modded title screens): "
                        + "create a new world through the vanilla creation path and complete once the player is inside.",
                req("name", "string", "World display name; the save folder is made unique automatically."),
                enumeration(opt("gameMode", "string", "creative", "survival, creative, adventure or spectator."),
                        "survival", "creative", "adventure", "spectator"),
                opt("cheats", "boolean", true, "Allow cheats (commands)."),
                enumeration(opt("worldType", "string", "flat", "World type."),
                        "default", "flat", "large_biomes", "amplified", "debug"),
                opt("seed", "string", "", "Optional seed text (numbers are used as-is, other text is hashed, empty is random)."),
                opt("generateStructures", "boolean", null,
                        "Generate structures; default false for flat and debug worlds, true otherwise."),
                range(opt("overlayWaitTicks", "integer", 600, "Maximum client ticks to wait for resource-loading/splash overlay to clear."), 20, 6000));
        add(values, "screen.servers", "screen", true, "List visible multiplayer server entries semantically.");
        add(values, "screen.close", "screen", false, "Close the current screen and verify world control returns.");
        add(values, "screen.creative_tab", "screen", false,
                "Select a creative inventory tab while the creative inventory is open. Returns data.tab, data.title and "
                        + "data.items (id, name, count of the items the tab shows). Forge 1.18.2 tabs have no registry id: "
                        + "minecraft:building_blocks style names select vanilla tabs, namespace:key selects a modded tab by its language key.",
                req("tab", "string", "Creative tab id, for example minecraft:building_blocks or examplemod:example_tab."),
                range(opt("limit", "integer", 256, "Maximum items returned (data.itemCount is the full count)."), 1, 4096));
        add(values, "screen.respawn", "screen", false,
                "On the death screen, press Respawn (Spectate in hardcore) once it activates and verify the player is alive; "
                        + "a living player is a success with nothing to do (alreadyAlive).",
                range(opt("waitForDeathTicks", "integer", 0,
                        "Ticks to wait for a living player to die first (a kill that is about to land)."), 0, 1200));
        add(values, "screen.open_pause_menu", "screen", false,
                "Open the vanilla pause menu from gameplay and verify its screen on the next tick; no simulated Escape or OS focus required.");
        add(values, "screen.open_mod_config", "screen", false,
                "Open a registered Forge config screen from Pause, Title or Mods; verify the exact resulting screen without discarding custom screens.",
                req("modId", "string", "Exact loaded Forge mod ID; unsupported configuration integrations fail explicitly."));
        add(values, "screen.join_server", "screen", false,
                "Join one exact multiplayer server entry; opens the server list from the title or disconnected screen first.",
                opt("name", "string", "", "Exact saved server name."),
                opt("address", "string", "", "Exact server address."),
                min(opt("index", "integer", null, "Optional current list index."), 0));

        add(values, "screen.connect", "screen", false,
                "Connect directly to a localhost or loopback/private-network IP server from the title, server list or disconnected screen; no saved entry needed.",
                req("address", "string", "host[:port]; localhost or a loopback/private IPv4 or IPv6 literal. Public addresses and host names are rejected."),
                opt("waitForWorld", "boolean", false,
                        "Finish only when the world is loaded; fail at once with the reason when the server disconnects the client."),
                range(opt("timeoutTicks", "integer", 1200, "Ticks allowed to reach the world with waitForWorld."), 20, 72000));

        add(values, "task.begin", "task", false, "Validate and begin a bounded task contract.",
                opt("name", "string", "unnamed", "Task name."),
                opt("expectedGameMode", "string", "", "Required game mode when non-empty."),
                opt("expectedDimension", "string", "", "Required dimension when non-empty."),
                opt("requireAlive", "boolean", true, "Require a live player."),
                opt("requireNoScreen", "boolean", true, "Require no GUI screen."),
                opt("requireSurvivalDrops", "boolean", false, "Reject creative mode for item-producing work."),
                min(opt("minimumHealth", "number", 0.0, "Minimum starting health."), 0),
                min(opt("minimumFood", "integer", 0, "Minimum starting food."), 0),
                min(opt("maximumDistanceFromStart", "number", 0.0, "Maximum allowed displacement; zero disables."), 0),
                opt("requiredItems", "object", Map.of(), "Required starting item counts by registry ID."),
                opt("completionItems", "object", Map.of(), "Required final item counts by registry ID."),
                opt("completionDeltas", "object", Map.of(), "Required positive item deltas by registry ID."));
        add(values, "task.status", "task", true, "Read the active task contract and progress.");
        add(values, "task.complete", "task", false, "Validate all completion conditions and close the task.");
        add(values, "task.abort", "task", false, "Abort the active task contract.",
                opt("reason", "string", "requested", "Abort reason."));

        add(values, "recipe.search", "recipe", true,
                "Search Minecraft RecipeManager recipes only; does not include JEI-only categories or recipes.",
                req("query", "string", "Item ID or name fragment."),
                range(opt("limit", "integer", 64, "Maximum recipes."), 1, 512));
        add(values, "jei.status", "jei", true, "Report whether the optional JEI runtime adapter is available.");
        add(values, "jei.categories", "jei", true, "Page visible categories from the real JEI runtime.",
                opt("includeHidden", "boolean", false, "Include hidden entries and label visibility explicitly."),
                opt("item", "string", "", "Optional item registry ID focus."),
                enumeration(opt("role", "string", "output", "Item focus role."), "input", "output", "catalyst"),
                range(opt("offset", "integer", 0, "Page offset."), 0, 1000000),
                range(opt("limit", "integer", 64, "Page size."), 1, 512));
        add(values, "jei.recipes", "jei", true, "Page visible JEI recipes in an exact category; custom recipes may have no registry ID or vanilla ingredients.",
                opt("includeHidden", "boolean", false, "Include hidden entries and label visibility explicitly."),
                req("category", "string", "Exact JEI category ID."),
                opt("item", "string", "", "Optional item registry ID focus."),
                enumeration(opt("role", "string", "output", "Item focus role."), "input", "output", "catalyst"),
                range(opt("offset", "integer", 0, "Page offset."), 0, 1000000),
                range(opt("limit", "integer", 64, "Page size."), 1, 512));
        add(values, "jei.filter", "jei", false, "Set JEI ingredient filter text through its runtime API.",
                req("text", "string", "JEI search text."));
        add(values, "jei.show", "jei", false, "Open a JEI category or focused item recipes/usages.",
                opt("category", "string", "", "Exact category; mutually exclusive with item."),
                opt("item", "string", "", "Item registry ID; mutually exclusive with category."),
                enumeration(opt("role", "string", "output", "Item focus role."), "input", "output", "catalyst"));
        add(values, "recipe.plan", "recipe", true, "Resolve ingredients and inventory availability for a recipe.",
                req("item", "string", "Output item registry ID."),
                min(opt("count", "integer", 1, "Requested output count."), 1),
                opt("recipeId", "string", "", "Exact recipe ID when output is ambiguous."));
        add(values, "recipe.craft", "recipe", false,
                "Place an unlocked recipe into the current crafting grid and quick-move its output through normal menu packets.",
                req("item", "string", "Output item registry ID."),
                min(opt("count", "integer", 1, "Requested output count."), 1),
                opt("recipeId", "string", "", "Exact recipe ID when output is ambiguous."));

        add(values, "defense.start", "defense", false,
                "Explicitly arm bounded survival defense using current per-instance key mappings.",
                range(opt("radius", "number", 8.0, "Hostile detection radius."), 1, 32),
                opt("attack", "boolean", true, "Attack in-reach visible hostiles."),
                opt("useShield", "boolean", true, "Hold a carried shield while threatened."),
                range(opt("attackReach", "number", 3.0, "Maximum attack reach."), 1, 6),
                range(opt("attackCooldownTicks", "integer", 12, "Attack cooldown."), 1, 200),
                range(opt("abilityHealthThreshold", "number", 8.0, "Trigger abilities at or below this health."), 0, 40),
                range(opt("abilityCooldownTicks", "integer", 200, "Ability cooldown."), 1, 72000),
                opt("abilityKeys", "array", List.of(), "Translation keys to trigger during low health."));
        add(values, "defense.status", "defense", true, "Read defense state and nearest threat.");
        add(values, "defense.panic", "defense", false, "Immediately trigger configured emergency abilities and shield.");
        add(values, "defense.stop", "defense", false, "Disarm defense and release owned inputs.",
                opt("reason", "string", "requested", "Stop reason."));

        add(values, "baritone.goto", "navigation", false, "Navigate with the embedded conservative Baritone.",
                req("x", "integer", "Block X."), req("y", "integer", "Block Y."),
                req("z", "integer", "Block Z."), range(opt("radius", "integer", 0, "Goal radius."), 0, 128),
                range(opt("maximumFallbackRadius", "integer", 2,
                        "Maximum near-goal radius if the exact goal is unreachable."), 0, 128));
        add(values, "baritone.stop", "navigation", false, "Stop active Baritone navigation.");
        add(values, "baritone.policy", "navigation", false, "Reapply the configured Baritone safety policy.");
        add(values, "baritone.status", "navigation", true,
                "Read embedded Baritone runtime, pathing and policy state.");

        add(values, "benchmark.status", "benchmark", true, "Read native CMA benchmark status; runs alongside an active benchmark.run.");
        add(values, "benchmark.configure", "benchmark", false, "Configure session-only native benchmark settings.",
                range(opt("speed", "number", null, "Flight speed in blocks per second."), 0.1, 256),
                range(opt("preloadRuns", "integer", null, "Unmeasured preload flights."), 0, 20),
                range(opt("warmupTicks", "integer", null, "Warmup ticks before each trial."), 0, 72000),
                range(opt("maxTrialTicks", "integer", null, "Per-trial route timeout."), 20, 72000),
                range(opt("compareCycles", "integer", null, "Default ABBA comparison cycles."), 1, 20),
                opt("frameCsv", "boolean", null, "Write compressed raw frame data."),
                opt("forceSpectator", "boolean", null, "Temporarily request spectator mode."),
                opt("reportScreenshots", "boolean", null,
                        "Capture report screenshots during unmeasured preload and warmup phases."),
                opt("speedLadder", "array", List.of(), "Optional speed steps in blocks per second."),
                opt("renderDistanceLadder", "array", List.of(), "Optional vanilla render-distance steps."),
                enumeration(opt("factoryState", "string", "unspecified", "Declared Create workload state."),
                        "unspecified", "stopped", "kinetic", "belts", "fluids", "contraptions", "trains", "mixed"),
                opt("worldSnapshotId", "string", "unspecified", "Stable cloned-world or snapshot identifier."),
                range(opt("hitchThresholdMs", "number", 33.3, "Frame threshold recorded on the hitch map."), 16, 1000),
                range(opt("maxHitches", "integer", 1000, "Maximum detailed hitch records per trial."), 0, 5000),
                opt("baselineFile", "string", "", "Exact prior benchmark JSON filename; no directory components."),
                opt("independentVariables", "array", List.of(), "Exact modJarFingerprints/file, configFingerprints/path, or activeMods/mod-id entries allowed to differ; requires baselineFile."));
        add(values, "benchmark.preflight", "benchmark", true,
                "Validate deterministic benchmark conditions without starting a run.",
                opt("expectedDimension", "string", "minecraft:overworld", "Required dimension registry ID."),
                range(opt("expectedRenderDistance", "integer", 32, "Required vanilla render distance."), 0, 64),
                range(opt("expectedTimeOfDay", "integer", 6000, "Required world time; 6000 is noon."), -1, 23999),
                range(opt("timeTolerance", "integer", 20, "Allowed circular time drift in ticks."), 0, 1200),
                opt("requireDaylightCycleOff", "boolean", true, "Require disabled daylight cycle."),
                opt("requireClearWeather", "boolean", true, "Require fully clear rain and thunder state."),
                opt("requireVsyncOff", "boolean", true, "Require VSync off."),
                range(opt("minimumFrameLimit", "integer", 260, "Minimum FPS limit; 260 is unlimited in 1.18.2."), 0, 1000),
                opt("requireFocused", "boolean", true, "Require the Minecraft window to remain focused."),
                opt("requireSpectator", "boolean", true, "Require spectator game mode."),
                opt("requireShadersDisabled", "boolean", true, "Require shaders disabled when Oculus is available."),
                opt("requireDistantHorizonsDisabled", "boolean", true, "Require DH rendering disabled when available."),
                range(opt("focusGraceTicks", "integer", 40, "Sustained focus-loss grace period."), 0, 200),
                range(opt("maximumStallTicks", "integer", 2400, "Maximum unchanged benchmark progress."), 200, 72000));
        add(values, "benchmark.run", "benchmark", false, "Run and await an autonomous native CMA benchmark.",
                enumeration(req("mode", "string", "Benchmark mode."),
                        "flight", "compare", "compare-exact", "diagnose", "route", "render-sweep",
                        "warm-streaming", "cold-generation", "boundary-churn", "create-simulation",
                        "mixed-worst-case"),
                req("profile", "string", "Safe result profile name."),
                range(opt("count", "integer", 1,
                        "Flight runs, ABBA cycles, or exact trials per condition."), 1, 100),
                opt("routeFile", "string", "", "Route filename for route mode."),
                range(opt("timeoutTicks", "integer", 144000, "Action-level benchmark timeout."), 20, 144000),
                opt("disableAfter", "boolean", true, "Compatibility field; the native sampler is always dormant after completion."),
                opt("expectedDimension", "string", "minecraft:overworld", "Required dimension registry ID."),
                range(opt("expectedRenderDistance", "integer", 32, "Required vanilla render distance."), 0, 64),
                range(opt("expectedTimeOfDay", "integer", 6000, "Required world time; 6000 is noon."), -1, 23999),
                range(opt("timeTolerance", "integer", 20, "Allowed circular time drift in ticks."), 0, 1200),
                opt("requireDaylightCycleOff", "boolean", true, "Require disabled daylight cycle."),
                opt("requireClearWeather", "boolean", true, "Require fully clear rain and thunder state."),
                opt("requireVsyncOff", "boolean", true, "Require VSync off."),
                range(opt("minimumFrameLimit", "integer", 260, "Minimum FPS limit; 260 is unlimited in 1.18.2."), 0, 1000),
                opt("requireFocused", "boolean", true, "Require the Minecraft window to remain focused."),
                opt("requireSpectator", "boolean", true, "Require spectator game mode."),
                opt("requireShadersDisabled", "boolean", true, "Require shaders disabled when Oculus is available."),
                opt("requireDistantHorizonsDisabled", "boolean", true, "Require DH rendering disabled when available."),
                range(opt("focusGraceTicks", "integer", 40, "Sustained focus-loss grace period."), 0, 200),
                range(opt("maximumStallTicks", "integer", 2400, "Maximum unchanged benchmark progress."), 200, 72000));
        add(values, "benchmark.abort", "benchmark", false, "Abort the active native CMA benchmark run; runs alongside an active benchmark.run.");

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
        add(values, "world.aim.point", "world", false,
                "Aim the camera at an exact world point, wait two ticks and report what the crosshair actually hits "
                        + "(hitResult type block/entity/miss, block position and face or entity, hit location). Never uses anything.",
                req("x", "number", "World X."), req("y", "number", "World Y."),
                req("z", "number", "World Z."));
        add(values, "world.aim.block", "world", false, "Aim at a loaded block and verify the settled crosshair target.",
                req("x", "integer", "Block X."), req("y", "integer", "Block Y."),
                req("z", "integer", "Block Z."));
        add(values, "world.mine.block", "world", false,
                "Mine one exact loaded block with normal attack input and verify that it changed.",
                req("x", "integer", "Block X."), req("y", "integer", "Block Y."),
                req("z", "integer", "Block Z."),
                opt("expectedSelector", "string", "*", "Expected block ID, tag prefixed with #, or wildcard."),
                range(opt("maximumTicks", "integer", 300, "Maximum mining ticks."), 1, 1200));
        add(values, "world.aim.entity", "world", false, "Aim at a loaded entity.",
                req("uuid", "uuid", "Entity UUID."));
        add(values, "world.walk.forward", "world", false, "Walk using normal forward input.",
                min(req("distance", "number", "Distance in blocks."), 0));
        add(values, "world.walk.cardinal", "world", false, "Walk in a cardinal direction.",
                min(req("distance", "number", "Distance in blocks."), 0),
                enumeration(req("direction", "string", "Cardinal direction."), "north", "east", "south", "west"));
        add(values, "world.inspect.crosshair", "world", true, "Inspect the current crosshair target.");
        add(values, "world.inspect.block", "world", true,
                "Read one exact loaded block: data.id, data.properties (block-state property to string value) and "
                        + "data.blockEntity (the block entity's NBT as SNBT text, absent when there is none).",
                req("x", "integer", "Block X."), req("y", "integer", "Block Y."), req("z", "integer", "Block Z."));
        add(values, "world.inspect.ticks", "world", true,
                "Read whether the integrated server has a block tick and a fluid tick scheduled at one exact position. "
                        + "Returns data.blockTickScheduled, data.fluidTickScheduled and data.pendingCount (the level's whole queues; "
                        + "data.blockTickCount and data.fluidTickCount split it). Fails with no_integrated_server in a remote world.",
                req("x", "integer", "Block X."), req("y", "integer", "Block Y."), req("z", "integer", "Block Z."),
                opt("block", "string", null, "Block id to look for; default: the block at the position."),
                opt("fluid", "string", null, "Fluid id to look for (for example minecraft:water or minecraft:flowing_water); default: the fluid at the position."));
        add(values, "world.pick_block", "world", false,
                "Pick the block under the crosshair with the game's own middle-click code (aim first with world.aim.block). "
                        + "Returns data.hitType (block, entity or miss), data.item, data.count, data.nbt (the picked stack's tag as SNBT, "
                        + "empty when none), data.hasNbt and data.selectedSlot. Creative mode puts the stack in the hotbar; survival only "
                        + "selects a matching stack the player already carries.",
                opt("sneak", "boolean", false, "Hold the sneak key for the pick (some blocks read it)."),
                opt("control", "boolean", false, "Pick with Control held; in creative mode this copies the block entity's data."));
        add(values, "world.inspect.blocks", "world", true, "Scan loaded blocks around the player.",
                opt("selector", "string", "*", "Exact block ID, #namespace:tag, namespace:* (such as ae2:*), or * for non-air blocks. Other glob syntax is rejected."),
                min(req("radius", "integer", "Loaded-block radius; capped by the client's worldInteraction.maxBlockScanRadius config (default 32)."), 0),
                range(opt("limit", "integer", 256, "Maximum records; capped by the client's worldInteraction.maxInspectionResults config (default 256)."), 1, 4096));
        add(values, "world.inspect.box", "world", true, "Scan loaded blocks in an absolute box (corners in any order, inclusive), such as the column above the player.",
                req("x1", "integer", "First corner X."), req("y1", "integer", "First corner Y."), req("z1", "integer", "First corner Z."),
                req("x2", "integer", "Second corner X."), req("y2", "integer", "Second corner Y."), req("z2", "integer", "Second corner Z."),
                opt("selector", "string", "*", "Exact block ID, #namespace:tag, namespace:* (such as ae2:*), or * for non-air blocks. Other glob syntax is rejected."),
                range(opt("limit", "integer", 256, "Maximum records; capped by the client's worldInteraction.maxInspectionResults config (default 256)."), 1, 4096));
        add(values, "world.inspect.entities", "world", true, "Scan loaded entities around the player.",
                opt("selector", "string", "*", "Registry ID or wildcard."),
                min(req("radius", "number", "Loaded-entity radius; capped by the client's worldInteraction.maxEntityRadius config (default 128)."), 0),
                range(opt("limit", "integer", 256, "Maximum records; capped by the client's worldInteraction.maxInspectionResults config (default 256)."), 1, 4096));
        add(values, "world.find.nearest", "world", true, "Find the nearest loaded block matching an ID or tag.",
                opt("selector", "string", "#minecraft:logs", "Block ID, tag prefixed with #, or wildcard."),
                range(opt("radius", "integer", 16, "Loaded search radius."), 1, 128));
        add(values, "world.find.connected", "world", true, "Find one bounded connected block cluster.",
                req("x", "integer", "Starting block X."), req("y", "integer", "Starting block Y."),
                req("z", "integer", "Starting block Z."),
                opt("selector", "string", "#minecraft:logs", "Block ID or tag prefixed with #."),
                range(opt("maximumBlocks", "integer", 256, "Maximum returned blocks."), 1, 4096),
                range(opt("maximumDistance", "integer", 16, "Maximum distance from start."), 1, 128));
        add(values, "world.harvest.tree", "world", false,
                "Navigate to and harvest one bounded connected tree with verified normal attack input.",
                range(opt("searchRadius", "integer", 16, "Nearest-tree search radius."), 1, 128),
                range(opt("maximumLogs", "integer", 64, "Maximum connected logs."), 1, 256),
                range(opt("minimumDrops", "integer", 1, "Minimum collected log-item delta."), 0, 256));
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

        add(values, "replay.status", "replay", true,
                "Report whether the optional ReplayMod adapter is available and, when a replay is open, its name, duration, time, paused state, speed, sync/async mode, jump progress, camera pose and spectated entity. Always succeeds.");
        add(values, "replay.list", "replay", true,
                "List replays in ReplayMod's replay folder, newest first, with size, duration, server name and recording date from each replay's metadata.",
                opt("filter", "string", "", "Case-insensitive name substring."),
                range(opt("offset", "integer", 0, "Page offset."), 0, 1000000),
                range(opt("limit", "integer", 32, "Page size."), 1, 256));
        add(values, "replay.open", "replay", false,
                "Open a replay by name from the title screen and wait until the camera is in the replay world.",
                req("name", "string", "Replay name from replay.list (file name without .mcpr)."),
                opt("ignoreModCompat", "boolean", false, "Open even when ReplayMod reports missing or different mods."),
                range(opt("timeoutSeconds", "integer", 300, "Wall-clock limit for loading the replay."), 1, 1800));
        add(values, "replay.play", "replay", false,
                "Resume playback at the overlay speed, like the play button.",
                opt("speed", "number", null, "Optional speed slider step to select first (0.1 to 0.9, then 1.0 upward in 0.25 steps)."));
        add(values, "replay.pause", "replay", false, "Pause playback, like the pause button.");
        add(values, "replay.speed", "replay", false,
                "Set the overlay speed slider; applies immediately while playing.",
                req("speed", "number", "Speed slider step (0.1 to 0.9, then 1.0 upward in 0.25 steps)."));
        add(values, "replay.jump", "replay", false,
                "Jump to a replay time through ReplayMod's timeline jump, including backward jumps that restart the replay, and wait until it has finished.",
                range(req("timeMs", "integer", "Target replay time in milliseconds, 0 to the replay duration."), 0, 2147483647),
                opt("retainCamera", "boolean", true, "Keep the camera position across the jump."),
                range(opt("timeoutSeconds", "integer", 300, "Wall-clock limit for the jump."), 1, 1800));
        add(values, "replay.exit", "replay", false, "Leave the open replay and wait until its world has unloaded.",
                range(opt("timeoutSeconds", "integer", 120, "Wall-clock limit for closing the replay."), 1, 1800));
        add(values, "replay.camera.get", "replay", true,
                "Read the open replay's free-camera pose: x, y, z, yaw, pitch and roll.");
        add(values, "replay.camera.set", "replay", false,
                "Move the open replay's free camera; yaw, pitch and roll keep their current values when omitted.",
                req("x", "number", "Camera X."),
                req("y", "number", "Camera Y."),
                req("z", "number", "Camera Z."),
                range(opt("yaw", "number", null, "Yaw in degrees."), -360, 360),
                range(opt("pitch", "number", null, "Pitch in degrees."), -90, 90),
                range(opt("roll", "number", null, "Roll in degrees."), -180, 180));
        add(values, "replay.skins.list", "replay", true,
                "List the ReplayMod skin library (<name>.png wide, <name>.slim.png slim, 64x64 or legacy 64x32) with its folder; a player whose cast skin or name matches is drawn with that skin, in replays and the live world.");
        add(values, "replay.cast.get", "replay", true,
                "Read the open replay's cast and the players in its tab list (UUID, recorded name, whether cast).");
        add(values, "replay.cast.set", "replay", false,
                "Show a recorded player under another name and skin, with or without a name tag; saved in the replay file. Skins and name tags apply at once, names after a backward jump.",
                req("uuid", "uuid", "Recorded player UUID from replay.cast.get."),
                req("name", "string", "Display name: 1 to 16 letters, digits or underscores."),
                opt("skin", "string", null, "Skin library name; defaults to the display name."),
                opt("nameTag", "boolean", true, "Show the name tag."));
        add(values, "replay.cast.remove", "replay", false, "Remove a player from the open replay's cast.",
                req("uuid", "uuid", "Recorded player UUID."));

        add(values, "actor.list", "actor", true,
                "List the scripted actor players of the integrated server with position, health, game mode, task and gaze.");
        add(values, "actor.spawn", "actor", false,
                "Add a scripted actor player to the singleplayer or LAN world this client hosts; every client and ReplayMod recording sees it as a player.",
                req("name", "string", "Player name: 3 to 16 letters, digits or underscores; not already in the world."),
                opt("x", "number", null, "Spawn X; x, y and z default to the local player's position."),
                opt("y", "number", null, "Spawn Y."),
                opt("z", "number", null, "Spawn Z."),
                range(opt("yaw", "number", null, "Spawn yaw; defaults to the local player's yaw."), -360, 360),
                range(opt("pitch", "number", null, "Spawn pitch."), -90, 90),
                enumeration(opt("gameMode", "string", "survival", "Game mode."), "survival", "creative", "adventure", "spectator"));
        add(values, "actor.remove", "actor", false, "Log an actor out of the world, or every actor with all=true.",
                opt("name", "string", null, "Actor name."),
                opt("all", "boolean", false, "Remove every actor."));
        add(values, "actor.move", "actor", false,
                "Walk an actor through waypoints with step-up and jumping; returns at once unless wait=true, so several actors can move together.",
                req("name", "string", "Actor name."),
                req("path", "string", "Waypoints as \"x y z; x y z\" (up to 64)."),
                enumeration(opt("gait", "string", "walk", "Movement speed."), "walk", "sprint", "sneak"),
                opt("wait", "boolean", false, "Wait until the actor arrives, gets stuck or is given another move."),
                range(opt("timeoutSeconds", "integer", 120, "Wall-clock limit when waiting."), 1, 600));
        add(values, "actor.stop", "actor", false, "Stop an actor's current move.",
                req("name", "string", "Actor name."));
        add(values, "actor.look", "actor", false,
                "Point an actor's gaze at a fixed yaw/pitch, a position or an entity, or back along its travel direction with clear=true; the head turns at a limited rate.",
                req("name", "string", "Actor name."),
                range(opt("yaw", "number", null, "Fixed yaw."), -360, 360),
                range(opt("pitch", "number", null, "Fixed pitch (with yaw)."), -90, 90),
                opt("x", "number", null, "Position to look at (with y and z)."),
                opt("y", "number", null, "Position Y."),
                opt("z", "number", null, "Position Z."),
                opt("uuid", "uuid", null, "Entity to keep looking at."),
                opt("clear", "boolean", false, "Look along the travel direction again."),
                range(opt("turnDegreesPerTick", "number", 15, "Largest head turn per tick."), 0.1, 180));
        add(values, "actor.equip", "actor", false, "Put an item in an actor's hand or armour slot.",
                req("name", "string", "Actor name."),
                enumeration(req("slot", "string", "Equipment slot."), "mainhand", "offhand", "head", "chest", "legs", "feet"),
                req("item", "string", "Item ID, or air to clear the slot."),
                range(opt("count", "integer", 1, "Stack size."), 1, 64));
        add(values, "actor.swing", "actor", false, "Swing an actor's arm.",
                req("name", "string", "Actor name."),
                enumeration(opt("hand", "string", "main", "Hand."), "main", "off"));
        add(values, "actor.use", "actor", false,
                "Use the item in an actor's hand, or use it on a block face like a right click.",
                req("name", "string", "Actor name."),
                enumeration(opt("hand", "string", "main", "Hand."), "main", "off"),
                opt("x", "integer", null, "Block X (with y and z) to use the item on."),
                opt("y", "integer", null, "Block Y."),
                opt("z", "integer", null, "Block Z."),
                enumeration(opt("face", "string", "up", "Clicked block face."), "down", "up", "north", "south", "west", "east"));
        add(values, "actor.attack", "actor", false, "Attack an entity as an actor (one hit with the held item).",
                req("name", "string", "Actor name."),
                req("uuid", "uuid", "Target entity in the actor's dimension."));
        add(values, "actor.pose", "actor", false, "Make an actor crouch or stand, ride an entity or dismount.",
                req("name", "string", "Actor name."),
                opt("sneak", "boolean", null, "Crouch (true) or stand (false)."),
                opt("ride", "uuid", null, "Entity to ride."),
                opt("dismount", "boolean", false, "Get off the current vehicle."));
        add(values, "actor.chat", "actor", false, "Send a chat message as an actor.",
                req("name", "string", "Actor name."),
                req("message", "string", "Message, up to 256 characters."));

        add(values, "vault.status", "vault", true,
                "Report whether the optional Vault Hunters adapter is available, its version and capabilities, and the active vault ID. Always succeeds.");
        add(values, "vault.state", "vault", true,
                "Read the active vault from client-synced data: level, theme, start, clock and time left, modifiers, objective tree, cake, the player's region and live stats. Works in multiplayer.",
                opt("integrated", "boolean", false,
                        "In a singleplayer world, also resolve server-only extras (room template ID of the player's region)."));
        add(values, "vault.cake", "vault", true,
                "Read the cake objective: position, distance, count, target, pending region (W/R builds) and state ready, generating, complete or none.");
        add(values, "vault.room.scan", "vault", true,
                "List chests, spawners, doors, pylons, monoliths, cakes, crates and coins in loaded chunks of a vault region (all Y), nearest first, with per-kind counts and unloaded-chunk count.",
                opt("regionX", "integer", null, "Region X; requires regionZ. Default is the player's region."),
                opt("regionZ", "integer", null, "Region Z; requires regionX. Default is the player's region."),
                range(opt("radiusRegions", "integer", 0, "Also scan regions up to this many away (0 = one region)."), 0, 2),
                range(opt("limit", "integer", 128, "Maximum listed blocks; counts cover every match."), 1, 512),
                opt("kinds", "string", "", "Comma list of chests, spawners, doors, pylons, monoliths, cakes, crates, coins; empty means all."));
        add(values, "vault.modifiers.available", "vault", true, "Page every registered vault modifier ID, sorted.",
                opt("filter", "string", "", "Case-insensitive ID substring."),
                range(opt("offset", "integer", 0, "Page offset."), 0, 1000000),
                range(opt("limit", "integer", 128, "Page size."), 1, 512));
        add(values, "vault.template_cache", "vault", true,
                "Singleplayer only: summarize the vault's room template cache (capacity, entries, most-used entries with region, template ID and idle time).",
                range(opt("limit", "integer", 20, "Entries listed, by access count."), 1, 256));
        add(values, "vault.time.add", "vault", false,
                "Singleplayer test aid: change the vault's time left (timer DISPLAY_TIME, stopwatch LIMIT); never below zero.",
                range(req("seconds", "integer", "Seconds to add; negative removes time. Not zero."), -86400, 86400));
        add(values, "vault.time.set", "vault", false,
                "Singleplayer test aid: set the vault's time left (timer DISPLAY_TIME, stopwatch LIMIT).",
                range(req("seconds", "integer", "New time left in seconds."), 0, 86400));
        add(values, "vault.time.hold", "vault", false,
                "Singleplayer test aid: hold the vault clock paused by re-asserting PAUSED every server tick, or release the hold. Releases itself when the vault ends or the world closes.",
                req("enabled", "boolean", "True holds, false releases."));
        add(values, "vault.modifier.add", "vault", false,
                "Singleplayer test aid: add stacks of a registered vault modifier (applied once on the next server tick).",
                req("id", "string", "Modifier ID, see vault.modifiers.available."),
                range(opt("stacks", "integer", 1, "Stacks to add."), 1, 100),
                opt("display", "boolean", true, "Show the modifier on the vault HUD."));
        add(values, "vault.modifier.remove", "vault", false,
                "Singleplayer test aid: expire the newest active entries of a modifier (removed on the next server tick).",
                req("id", "string", "Modifier entry ID."),
                range(opt("stacks", "integer", null, "Stacks to remove; default all."), 1, 100));
        add(values, "vault.objective.complete", "vault", false,
                "Singleplayer test aid: satisfy the main objective's gate (count, completed players, boss or goals) so its reward and victory children run; objective side effects are bypassed.");
        add(values, "vault.exit", "vault", false,
                "Singleplayer test aid: record completion (completed or bailed) and remove the player from the vault like /the_vault vault kick; skips the reward crate.",
                opt("complete", "boolean", true, "True records COMPLETED, false BAILED."));
        add(values, "vault.claim_summaries", "vault", false,
                "Claim every Vault Hunters run summary (VaultEndScreen) by its Claim button until none has shown for "
                        + "quietTicks; the summaries open a few seconds after a run ends and a moment apart, and block input. "
                        + "VH 22 canvas summaries are located by their drawn Claim (or Close) label; the result names the route.",
                range(opt("quietTicks", "integer", 60, "Ticks without a summary before the action finishes."), 1, 600),
                range(opt("timeoutTicks", "integer", 1200, "Ticks before giving up while summaries keep showing."), 1, 6000));
        add(values, "vault.teleport", "vault", false,
                "Singleplayer test aid: teleport within the vault to the cake (on top), the start, an exact position or a region centre.",
                enumeration(req("target", "string", "Teleport target."), "cake", "start", "pos", "region"),
                opt("x", "number", null, "X for target pos."),
                opt("y", "number", null, "Y for target pos."),
                opt("z", "number", null, "Z for target pos."),
                opt("regionX", "integer", null, "Region X for target region."),
                opt("regionZ", "integer", null, "Region Z for target region."));
        add(values, "vault.portal.enter", "vault", false,
                "Build a vault portal frame around the player (bottom bar under the feet, two-wide opening to the right), use a vault crystal on the block under the feet and wait until the player is in the vault. Singleplayer builds on the integrated server; multiplayer needs operator permission for /fill, /tp and /give (sent one at a time, each waiting for the server reply, and a refused one is named), or build=false inside an existing frame.",
                opt("build", "boolean", true, "Build the frame around the player; false uses the frame the player already stands in."),
                opt("giveCrystal", "boolean", true, "Give a default vault crystal when the player has none."),
                range(opt("timeoutTicks", "integer", 300, "Ticks to wait for the frame, the portal and the vault."), 60, 1200));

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
        List<ArgumentSchema> declared = new ArrayList<>(List.of(arguments));
        // Background-lease plans must carry the observed screen epoch inside every GUI step.
        if (name.startsWith("ui.") && declared.stream().noneMatch(argument -> argument.name().equals("screenEpoch"))) {
            declared.add(min(opt("screenEpoch", "integer", null,
                    "Observed screen epoch; required for GUI steps in background-lease plans."), 0));
        }
        ActionSchema previous = values.put(name, new ActionSchema(
                name,
                category,
                readOnly,
                summary,
                List.copyOf(declared),
                false,
                focusRequirement(name)
        ));
        if (previous != null) {
            throw new IllegalStateException("Duplicate bridge action schema: " + name);
        }
    }

    private static String focusRequirement(String name) {
        if (name.equals("jei.show") || name.equals("jei.filter") || name.startsWith("key.")
                || name.startsWith("ui.")
                || name.startsWith("world.walk")
                || name.startsWith("world.mine")
                || name.startsWith("world.use")
                || name.startsWith("world.attack")
                || name.startsWith("world.harvest")
                || name.startsWith("defense.")
                || name.startsWith("benchmark.")
                || name.equals("inventory.select")
                || name.equals("screen.close")
                || name.equals("screen.respawn")
                || name.equals("screen.open_world")
                || name.equals("screen.enter_world")
                || name.equals("screen.create_world")
                || name.equals("screen.join_server")
                || name.equals("screen.connect")) {
            return "focused";
        }
        if (name.equals("screenshot") || name.equals("observe.capture") || name.equals("observe.hover_capture")
                || name.startsWith("shader.") || name.startsWith("dh.")) {
            return "visible";
        }
        return "none";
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
            boolean additionalArgumentsIgnored,
            String focusRequirement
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

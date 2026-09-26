package com.hoyin1600p.cma.scenario;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.agent.AgentActions;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.baritone.BaritoneActions;
import com.hoyin1600p.cma.benchmark.BenchmarkActions;
import com.hoyin1600p.cma.benchmark.BenchmarkGuard;
import com.hoyin1600p.cma.control.MinecraftActions;
import com.hoyin1600p.cma.diagnostic.DiagnosticActions;
import com.hoyin1600p.cma.defense.DefenseActions;
import com.hoyin1600p.cma.defense.DefenseService;
import com.hoyin1600p.cma.inventory.InventoryActions;
import com.hoyin1600p.cma.observation.ObservationActions;
import com.hoyin1600p.cma.recipe.RecipeActions;
import com.hoyin1600p.cma.recipe.JeiActions;
import com.hoyin1600p.cma.screen.ScreenActions;
import com.hoyin1600p.cma.state.ClientStateActions;
import com.hoyin1600p.cma.task.TaskActions;
import com.hoyin1600p.cma.task.TaskContract;
import com.hoyin1600p.cma.world.HarvestActions;
import com.hoyin1600p.cma.world.WorldActions;
import net.minecraft.core.BlockPos;
import net.minecraft.world.inventory.ClickType;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class ActionCatalog {
    private static final Set<String> ACTIONS;

    static {
        Set<String> actions = new LinkedHashSet<>();
        Collections.addAll(actions,
                "agent.context", "state.chat", "state.players", "state.full",
                "message", "chat", "command", "look", "teleport", "move", "wait", "screenshot",
                "client.fullscreen", "client.resize", "client.hud", "client.render_distance", "client.video_settings", "client.reload_resources",
                "client.disconnect", "client.quit",
                "key.press", "key.release", "key.tap", "key.release_all", "input.apply", "mouse.scroll",
                "ui.click", "ui.scroll", "ui.key", "ui.type", "ui.gesture", "ui.replace_text", "input.pulse",
                "observe.capture", "observe.hover_capture", "observe.click", "observe.click_current", "observe.status",
                "observe.heartbeat", "screen.inspect",
                "inventory.inspect", "inventory.select", "inventory.click",
                "profile.start", "profile.stop", "profile.report", "profile.timed",
                "diagnostics.snapshot", "diagnostics.bundle", "diagnostics.marker", "diagnostics.threads",
                "render.status", "shader.set", "shader.reload", "shader.select", "shader.option",
                "dh.set", "dh.rebuild",
                "input.trace", "input.bindings", "input.recent", "input.conflicts",
                "input.catalog",
                "screen.open_pause_menu", "screen.open_mod_config",
                "screen.close", "screen.worlds", "screen.open_world", "screen.enter_world", "screen.servers", "screen.join_server",
                "task.begin", "task.status", "task.complete", "task.abort",
                "recipe.search", "recipe.plan", "recipe.craft",
                "jei.status", "jei.categories", "jei.recipes", "jei.filter", "jei.show",
                "defense.start", "defense.status", "defense.panic", "defense.stop",
                "baritone.goto", "baritone.stop", "baritone.policy",
                "benchmark.status", "benchmark.configure", "benchmark.preflight", "benchmark.run", "benchmark.abort",
                "world.checkpoint.save", "world.checkpoint.list", "world.checkpoint.delete",
                "world.checkpoint.clear", "world.checkpoint.return", "world.turn", "world.look",
                "world.aim.block", "world.aim.entity", "world.mine.block", "world.walk.forward", "world.walk.cardinal",
                "world.inspect.crosshair", "world.inspect.blocks", "world.inspect.entities",
                "world.find.nearest", "world.find.connected", "world.harvest.tree",
                "world.use.block", "world.use.entity", "world.attack.entity",
                "wait.world", "wait.screen", "wait.stable_frames",
                "assert.mod", "assert.shader", "assert.dh", "assert.dimension", "assert.screen",
                "assert.not_frozen"
        );
        ACTIONS = Collections.unmodifiableSet(actions);
    }

    public Set<String> actionNames() {
        return ACTIONS;
    }

    public ControlAction create(String requestedAction, JsonObject args) {
        try {
            return createValidated(requestedAction, args);
        } catch (net.minecraft.ResourceLocationException exception) {
            // Minecraft's parser exception is a RuntimeException, not an
            // IllegalArgumentException. Treat malformed user IDs as HTTP 400.
            throw new IllegalArgumentException("Invalid registry identifier in action arguments", exception);
        } catch (UnsupportedOperationException | ClassCastException exception) {
            // Gson's getAsInt/getAsString on an object, array or null is a wrongly typed argument, not a crash.
            throw new IllegalArgumentException("Wrongly typed argument for " + requestedAction + ": "
                    + (exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage()),
                    exception);
        }
    }

    private ControlAction createValidated(String requestedAction, JsonObject args) {
        String action = requestedAction == null ? "" : requestedAction.toLowerCase(Locale.ROOT);
        JsonObject values = args == null ? new JsonObject() : args;
        return switch (action) {
            case "agent.context" -> AgentActions.context();
            case "state.chat" -> ClientStateActions.chat(
                    longInteger(values, "afterSequence", 0L), integer(values, "limit", 50));
            case "state.players" -> ClientStateActions.players();
            case "state.full" -> ClientStateActions.full(
                    longInteger(values, "afterSequence", 0L), integer(values, "chatLimit", 50),
                    bool(values, "compact", false));
            case "message" -> MinecraftActions.displayMessage(string(values, "text"));
            case "chat" -> MinecraftActions.sendChat(string(values, "text"));
            case "command" -> MinecraftActions.runCommand(
                    string(values, "command"), integer(values, "feedbackTicks", 20),
                    bool(values, "allowUnverified", false));
            case "look" -> MinecraftActions.setView(floating(values, "yaw"), floating(values, "pitch"));
            case "teleport" -> MinecraftActions.teleport(
                    decimal(values, "x"), decimal(values, "y"), decimal(values, "z"),
                    floating(values, "yaw"), floating(values, "pitch"));
            case "move" -> MinecraftActions.moveTo(
                    decimal(values, "x"), decimal(values, "y"), decimal(values, "z"),
                    floating(values, "yaw"), floating(values, "pitch"), decimal(values, "blocksPerSecond"));
            case "wait" -> MinecraftActions.waitTicks(integer(values, "ticks"));
            case "screenshot" -> MinecraftActions.screenshot(optionalString(values, "name", null));
            case "client.fullscreen" -> MinecraftActions.setFullscreen(bool(values, "enabled"));
            case "client.resize" -> MinecraftActions.resizeWindow(integer(values, "width"), integer(values, "height"));
            case "client.hud" -> MinecraftActions.setHudHidden(bool(values, "hidden"));
            case "client.render_distance" -> MinecraftActions.setRenderDistance(integer(values, "chunks"));
            case "client.video_settings" -> MinecraftActions.setVideoSettings(
                    bool(values, "vsync"), integer(values, "frameLimit"));
            case "client.reload_resources" -> MinecraftActions.reloadResources();
            case "client.disconnect" -> MinecraftActions.disconnect();
            case "client.quit" -> MinecraftActions.quit();
            case "jei.status", "jei.categories", "jei.recipes", "jei.filter", "jei.show" -> JeiActions.action(
                    action.substring(4), optionalString(values, "category", ""), optionalString(values, "item", ""),
                    optionalString(values, "role", "output"), optionalString(values, "text", ""),
                    integer(values, "offset", 0), integer(values, "limit", 64), bool(values, "includeHidden", false));
            case "key.press" -> MinecraftActions.setKey(string(values, "key"), true);
            case "key.release" -> MinecraftActions.setKey(string(values, "key"), false);
            case "key.tap" -> MinecraftActions.tapKey(string(values, "key"), integer(values, "ticks", 1));
            case "key.release_all" -> MinecraftActions.releaseInputs();
            case "input.pulse" -> com.hoyin1600p.cma.control.BackgroundActions.pulse(values);
            case "ui.gesture" -> com.hoyin1600p.cma.control.BackgroundActions.gesture(com.hoyin1600p.cma.control.GuiGesture.parse(values));
            case "ui.replace_text" -> com.hoyin1600p.cma.control.BackgroundActions.replaceText(string(values,"text"),longInteger(values,"screenEpoch",-1));
            case "input.apply" -> MinecraftActions.applyInput(
                    booleanMap(values, "keys"), optionalFloat(values, "yaw"), optionalFloat(values, "pitch"),
                    optionalInteger(values, "hotbarSlot"), bool(values, "releaseUnspecified", false));
            case "mouse.scroll" -> MinecraftActions.scrollMouse(
                    decimal(values, "vertical"), decimal(values, "horizontal", 0.0D));
            case "ui.click" -> MinecraftActions.clickScreen(
                    decimal(values, "x"), decimal(values, "y"), integer(values, "button", 0),
                    integer(values, "modifiers", 0));
            case "ui.scroll" -> MinecraftActions.scrollScreen(
                    decimal(values, "x"), decimal(values, "y"), decimal(values, "amount"));
            case "ui.key" -> MinecraftActions.pressScreenKey(
                    integer(values, "keyCode"), integer(values, "scanCode", 0), integer(values, "modifiers", 0));
            case "ui.type" -> MinecraftActions.typeScreenText(string(values, "text"));
            case "observe.capture" -> ObservationActions.capture(optionalString(values, "reason", "scenario"));
            case "observe.hover_capture" -> com.hoyin1600p.cma.observation.HoverCaptureActions.capture(
                    optionalInteger(values, "menuId"), optionalInteger(values, "slotIndex"),
                    values.has("x") ? decimal(values, "x") : null, values.has("y") ? decimal(values, "y") : null,
                    integer(values, "modifiers", 1), integer(values, "settleFrames", 2));
            case "observe.click" -> ObservationActions.clickElement(
                    longInteger(values, "frameId"), string(values, "elementId"), integer(values, "button", 0),
                    integer(values, "modifiers", 0));
            case "observe.click_current" -> ObservationActions.clickCurrentElement(
                    string(values, "elementId"), integer(values, "button", 0), integer(values, "modifiers", 0));
            case "observe.status" -> ObservationActions.status();
            case "observe.heartbeat" -> ObservationActions.heartbeat(optionalInteger(values, "intervalTicks"));
            case "screen.inspect" -> ObservationActions.screenInspect(bool(values, "actionableOnly", false));
            case "inventory.inspect" -> InventoryActions.inspect(bool(values, "compact", false));
            case "inventory.select" -> InventoryActions.select(
                    string(values, "item"), integer(values, "preferredHotbarSlot", 0));
            case "inventory.click" -> InventoryActions.click(
                    integer(values, "menuId"),
                    integer(values, "slotIndex"),
                    integer(values, "button", 0),
                    ClickType.valueOf(string(values, "clickType").toUpperCase(Locale.ROOT)),
                    optionalString(values, "expectedFingerprint", null),
                    optionalString(values, "expectedItem", null),
                    optionalInteger(values, "expectedCount"),
                    optionalString(values, "expectedCarriedItem", null));
            case "profile.start" -> MinecraftActions.profileStart();
            case "profile.stop" -> MinecraftActions.profileStop();
            case "profile.report" -> MinecraftActions.profileReport();
            case "profile.timed" -> MinecraftActions.profileTimed(
                    optionalString(values, "name", "scenario"), integer(values, "durationTicks"));
            case "diagnostics.snapshot" -> DiagnosticActions.snapshot();
            case "diagnostics.bundle" -> DiagnosticActions.bundle(optionalString(values, "name", "scenario"));
            case "diagnostics.marker" -> DiagnosticActions.marker(string(values, "message"));
            case "diagnostics.threads" -> DiagnosticActions.threadDump();
            case "render.status" -> DiagnosticActions.renderStatus();
            case "shader.set" -> DiagnosticActions.setShaders(bool(values, "enabled"));
            case "shader.reload" -> DiagnosticActions.reloadShaders();
            case "shader.select" -> DiagnosticActions.selectShaderPack(string(values, "pack"));
            case "shader.option" -> DiagnosticActions.setShaderOption(
                    string(values, "option"), string(values, "value"));
            case "dh.set" -> DiagnosticActions.setDistantHorizons(bool(values, "enabled"));
            case "dh.rebuild" -> DiagnosticActions.rebuildDistantHorizons(integer(values, "radius"));
            case "input.trace" -> DiagnosticActions.setInputTrace(bool(values, "enabled"));
            case "input.bindings" -> DiagnosticActions.inputBindings(
                    integer(values, "key"), integer(values, "scanCode", 0));
            case "input.recent" -> DiagnosticActions.inputRecent(integer(values, "limit", 64));
            case "input.conflicts" -> DiagnosticActions.inputConflicts();
            case "input.catalog" -> DiagnosticActions.inputCatalog();
            case "screen.close" -> ScreenActions.close();
            case "screen.open_pause_menu" -> com.hoyin1600p.cma.screen.MenuActions.pauseMenu();
            case "screen.open_mod_config" -> com.hoyin1600p.cma.screen.MenuActions.modConfig(string(values, "modId"));
            case "screen.worlds" -> ScreenActions.worlds();
            case "screen.open_world" -> ScreenActions.openWorld(
                    optionalString(values, "name", ""), optionalInteger(values, "index"),optionalString(values,"folderId",null));
            case "screen.enter_world" -> ScreenActions.enterWorld(
                    optionalString(values, "name", ""), optionalInteger(values, "index"),optionalString(values,"folderId",null));
            case "screen.servers" -> ScreenActions.servers();
            case "screen.join_server" -> ScreenActions.joinServer(
                    optionalString(values, "name", ""), optionalString(values, "address", ""),
                    optionalInteger(values, "index"));
            case "task.begin" -> TaskActions.begin(taskContract(values));
            case "task.status" -> TaskActions.status();
            case "task.complete" -> TaskActions.complete();
            case "task.abort" -> TaskActions.abort(optionalString(values, "reason", "requested"));
            case "recipe.search" -> RecipeActions.search(string(values, "query"), integer(values, "limit", 64));
            case "recipe.plan" -> RecipeActions.plan(
                    string(values, "item"), integer(values, "count", 1), optionalString(values, "recipeId", ""));
            case "recipe.craft" -> RecipeActions.craft(
                    string(values, "item"), integer(values, "count", 1), optionalString(values, "recipeId", ""));
            case "defense.start" -> DefenseActions.start(defenseConfig(values));
            case "defense.status" -> DefenseActions.status();
            case "defense.panic" -> DefenseActions.panic();
            case "defense.stop" -> DefenseActions.stop(optionalString(values, "reason", "requested"));
            case "baritone.goto" -> BaritoneActions.navigateTo(
                    CodexMinecraftAugment.baritone(), blockPos(values), integer(values, "radius", 0),
                    baritoneFallbackRadius(values));
            case "baritone.stop" -> BaritoneActions.stop(CodexMinecraftAugment.baritone());
            case "baritone.policy" -> BaritoneActions.applyPolicy(CodexMinecraftAugment.baritone());
            case "benchmark.status" -> BenchmarkActions.status();
            case "benchmark.configure" -> BenchmarkActions.configure(benchmarkSettings(values));
            case "benchmark.preflight" -> BenchmarkActions.preflight(benchmarkRequirements(values));
            case "benchmark.run" -> BenchmarkActions.run(
                    string(values, "mode"), string(values, "profile"), integer(values, "count", 1),
                    optionalString(values, "routeFile", ""), integer(values, "timeoutTicks", 144000),
                    bool(values, "disableAfter", true), benchmarkRequirements(values));
            case "benchmark.abort" -> BenchmarkActions.abort();
            case "world.checkpoint.save" -> WorldActions.saveCheckpoint(
                    CodexMinecraftAugment.checkpoints(), string(values, "name"));
            case "world.checkpoint.list" -> WorldActions.listCheckpoints(CodexMinecraftAugment.checkpoints());
            case "world.checkpoint.delete" -> WorldActions.deleteCheckpoint(
                    CodexMinecraftAugment.checkpoints(), string(values, "name"));
            case "world.checkpoint.clear" -> WorldActions.clearCheckpoints(CodexMinecraftAugment.checkpoints());
            case "world.checkpoint.return" -> WorldActions.returnToCheckpoint(
                    CodexMinecraftAugment.checkpoints(), CodexMinecraftAugment.baritone(),
                    string(values, "name"), integer(values, "radius", 0));
            case "world.turn" -> WorldActions.turnRelative(
                    floating(values, "yawDelta"), floating(values, "pitchDelta", 0.0F));
            case "world.look" -> WorldActions.lookAt(
                    decimal(values, "x"), decimal(values, "y"), decimal(values, "z"));
            case "world.aim.block" -> WorldActions.aimAtBlock(blockPos(values));
            case "world.aim.entity" -> WorldActions.aimAtEntity(uuid(values, "uuid"));
            case "world.mine.block" -> WorldActions.mineBlock(
                    blockPos(values), optionalString(values, "expectedSelector", "*"),
                    integer(values, "maximumTicks", 300));
            case "world.walk.forward" -> WorldActions.walkForward(decimal(values, "distance"));
            case "world.walk.cardinal" -> WorldActions.walkCardinal(
                    decimal(values, "distance"),
                    WorldActions.CardinalDirection.valueOf(string(values, "direction").toUpperCase(Locale.ROOT)));
            case "world.inspect.crosshair" -> WorldActions.inspectCrosshair();
            case "world.inspect.blocks" -> WorldActions.inspectBlocks(
                    optionalString(values, "selector", "*"), integer(values, "radius"), integer(values, "limit", 256));
            case "world.inspect.entities" -> WorldActions.inspectEntities(
                    optionalString(values, "selector", "*"), decimal(values, "radius"), integer(values, "limit", 256));
            case "world.find.nearest" -> HarvestActions.findNearest(
                    optionalString(values, "selector", "#minecraft:logs"), integer(values, "radius", 16));
            case "world.find.connected" -> HarvestActions.findConnected(
                    blockPos(values), optionalString(values, "selector", "#minecraft:logs"),
                    integer(values, "maximumBlocks", 256), integer(values, "maximumDistance", 16));
            case "world.harvest.tree" -> HarvestActions.harvestTree(
                    CodexMinecraftAugment.baritone(), integer(values, "searchRadius", 16),
                    integer(values, "maximumLogs", 64), integer(values, "minimumDrops", 1));
            case "world.use.block" -> WorldActions.verifiedUseBlock(
                    string(values, "expectedId"), hasCoordinates(values) ? blockPos(values) : null);
            case "world.use.entity" -> WorldActions.verifiedUseEntity(
                    string(values, "expectedId"), optionalUuid(values, "uuid"));
            case "world.attack.entity" -> WorldActions.verifiedAttackEntity(
                    string(values, "expectedId"), optionalUuid(values, "uuid"));
            case "wait.world" -> ScenarioActions.waitForWorld(integer(values, "timeoutTicks", 1200));
            case "wait.screen" -> ScenarioActions.waitForScreen(
                    string(values, "contains"), integer(values, "timeoutTicks", 1200));
            case "wait.stable_frames" -> ScenarioActions.waitForStableFrames(
                    decimal(values, "maximumMilliseconds", 33.4D),
                    integer(values, "consecutiveFrames", 20), integer(values, "timeoutTicks", 1200));
            case "assert.mod" -> ScenarioActions.assertModLoaded(
                    string(values, "modId"), bool(values, "loaded", true));
            case "assert.shader" -> ScenarioActions.assertShaderEnabled(bool(values, "enabled"));
            case "assert.dh" -> ScenarioActions.assertDistantHorizonsEnabled(bool(values, "enabled"));
            case "assert.dimension" -> ScenarioActions.assertDimension(string(values, "dimension"));
            case "assert.screen" -> ScenarioActions.assertScreen(string(values, "contains"));
            case "assert.not_frozen" -> ScenarioActions.assertNoFrozenFrame();
            default -> throw new IllegalArgumentException("Unknown scenario action: " + requestedAction);
        };
    }

    private static BlockPos blockPos(JsonObject args) {
        return new BlockPos(integer(args, "x"), integer(args, "y"), integer(args, "z"));
    }

    private static int baritoneFallbackRadius(JsonObject args) {
        int radius = integer(args, "radius", 0);
        return Math.max(radius, integer(args, "maximumFallbackRadius", 2));
    }

    private static Map<String, Object> benchmarkSettings(JsonObject args) {
        Map<String, Object> settings = new LinkedHashMap<>();
        if (args.has("speed")) settings.put("speed", args.get("speed").getAsDouble());
        if (args.has("preloadRuns")) settings.put("preloadRuns", args.get("preloadRuns").getAsInt());
        if (args.has("warmupTicks")) settings.put("warmupTicks", args.get("warmupTicks").getAsInt());
        if (args.has("maxTrialTicks")) settings.put("maxTrialTicks", args.get("maxTrialTicks").getAsInt());
        if (args.has("compareCycles")) settings.put("compareCycles", args.get("compareCycles").getAsInt());
        if (args.has("frameCsv")) settings.put("frameCsv", args.get("frameCsv").getAsBoolean());
        if (args.has("forceSpectator")) settings.put("forceSpectator", args.get("forceSpectator").getAsBoolean());
        if (args.has("reportScreenshots")) settings.put("reportScreenshots", args.get("reportScreenshots").getAsBoolean());
        if (args.has("speedLadder")) settings.put("speedLadder", numberList(args, "speedLadder"));
        if (args.has("renderDistanceLadder")) settings.put("renderDistanceLadder", integerList(args, "renderDistanceLadder"));
        if (args.has("factoryState")) settings.put("factoryState", args.get("factoryState").getAsString());
        if (args.has("worldSnapshotId")) settings.put("worldSnapshotId", args.get("worldSnapshotId").getAsString());
        if (args.has("hitchThresholdMs")) settings.put("hitchThresholdMs", args.get("hitchThresholdMs").getAsDouble());
        if (args.has("maxHitches")) settings.put("maxHitches", args.get("maxHitches").getAsInt());
        if (args.has("baselineFile")) settings.put("baselineFile", args.get("baselineFile").getAsString());
        if (args.has("independentVariables")) {
            List<String> variables = new java.util.ArrayList<>();
            args.getAsJsonArray("independentVariables").forEach(value -> variables.add(value.getAsString()));
            settings.put("independentVariables", variables);
        }
        return settings;
    }

    private static List<Double> numberList(JsonObject args, String key) {
        List<Double> values = new java.util.ArrayList<>();
        args.getAsJsonArray(key).forEach(value -> values.add(value.getAsDouble()));
        return values;
    }

    private static List<Integer> integerList(JsonObject args, String key) {
        List<Integer> values = new java.util.ArrayList<>();
        args.getAsJsonArray(key).forEach(value -> values.add(value.getAsInt()));
        return values;
    }

    private static BenchmarkGuard.Requirements benchmarkRequirements(JsonObject args) {
        return new BenchmarkGuard.Requirements(
                optionalString(args, "expectedDimension", "minecraft:overworld"),
                integer(args, "expectedRenderDistance", 32),
                integer(args, "expectedTimeOfDay", 6000),
                integer(args, "timeTolerance", 20),
                bool(args, "requireDaylightCycleOff", true),
                bool(args, "requireClearWeather", true),
                bool(args, "requireVsyncOff", true),
                integer(args, "minimumFrameLimit", 260),
                bool(args, "requireFocused", true),
                bool(args, "requireSpectator", true),
                bool(args, "requireShadersDisabled", true),
                bool(args, "requireDistantHorizonsDisabled", true),
                integer(args, "focusGraceTicks", 40),
                integer(args, "maximumStallTicks", 2400)
        );
    }

    private static TaskContract taskContract(JsonObject args) {
        return new TaskContract(
                optionalString(args, "name", "unnamed"),
                optionalString(args, "expectedGameMode", ""),
                optionalString(args, "expectedDimension", ""),
                bool(args, "requireAlive", true),
                bool(args, "requireNoScreen", true),
                bool(args, "requireSurvivalDrops", false),
                decimal(args, "minimumHealth", 0.0D),
                integer(args, "minimumFood", 0),
                decimal(args, "maximumDistanceFromStart", 0.0D),
                integerMap(args, "requiredItems"),
                integerMap(args, "completionItems"),
                integerMap(args, "completionDeltas")
        );
    }

    private static DefenseService.Config defenseConfig(JsonObject args) {
        return new DefenseService.Config(
                decimal(args, "radius", 8.0D),
                bool(args, "attack", true),
                bool(args, "useShield", true),
                decimal(args, "attackReach", 3.0D),
                integer(args, "attackCooldownTicks", 12),
                decimal(args, "abilityHealthThreshold", 8.0D),
                integer(args, "abilityCooldownTicks", 200),
                stringList(args, "abilityKeys")
        );
    }

    private static Map<String, Integer> integerMap(JsonObject args, String key) {
        if (!args.has(key) || !args.get(key).isJsonObject()) {
            return Map.of();
        }
        Map<String, Integer> result = new LinkedHashMap<>();
        args.getAsJsonObject(key).entrySet().forEach(entry -> {
            int value = entry.getValue().getAsInt();
            if (value < 0) {
                throw new IllegalArgumentException(key + " counts cannot be negative");
            }
            result.put(entry.getKey(), value);
        });
        return result;
    }

    private static Map<String, Boolean> booleanMap(JsonObject args, String key) {
        if (!args.has(key)) {
            return Map.of();
        }
        if (!args.get(key).isJsonObject()) {
            throw new IllegalArgumentException(key + " must be an object of key translation names to booleans");
        }
        Map<String, Boolean> result = new LinkedHashMap<>();
        args.getAsJsonObject(key).entrySet().forEach(entry -> {
            if (entry.getKey().isBlank() || !entry.getValue().isJsonPrimitive()
                    || !entry.getValue().getAsJsonPrimitive().isBoolean()) {
                throw new IllegalArgumentException(key + " must contain non-blank key names and boolean values");
            }
            result.put(entry.getKey(), entry.getValue().getAsBoolean());
        });
        return Map.copyOf(result);
    }

    private static List<String> stringList(JsonObject args, String key) {
        if (!args.has(key) || !args.get(key).isJsonArray()) {
            return List.of();
        }
        List<String> result = new java.util.ArrayList<>();
        args.getAsJsonArray(key).forEach(value -> result.add(value.getAsString()));
        return result;
    }

    private static boolean hasCoordinates(JsonObject args) {
        return args.has("x") && args.has("y") && args.has("z");
    }

    private static UUID uuid(JsonObject args, String key) {
        return UUID.fromString(string(args, key));
    }

    private static UUID optionalUuid(JsonObject args, String key) {
        String value = optionalString(args, key, "");
        return value.isBlank() ? null : UUID.fromString(value);
    }

    private static String string(JsonObject args, String key) {
        if (!args.has(key) || !args.get(key).isJsonPrimitive()) {
            throw new IllegalArgumentException("Missing string argument: " + key);
        }
        return args.get(key).getAsString();
    }

    private static String optionalString(JsonObject args, String key, String fallback) {
        return args.has(key) && args.get(key).isJsonPrimitive() ? args.get(key).getAsString() : fallback;
    }

    private static int integer(JsonObject args, String key) {
        return required(args, key).getAsInt();
    }

    private static int integer(JsonObject args, String key, int fallback) {
        return args.has(key) ? args.get(key).getAsInt() : fallback;
    }

    private static Integer optionalInteger(JsonObject args, String key) {
        return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsInt() : null;
    }

    private static long longInteger(JsonObject args, String key) {
        return required(args, key).getAsLong();
    }

    private static long longInteger(JsonObject args, String key, long fallback) {
        return args.has(key) ? args.get(key).getAsLong() : fallback;
    }

    private static float floating(JsonObject args, String key) {
        return required(args, key).getAsFloat();
    }

    private static float floating(JsonObject args, String key, float fallback) {
        return args.has(key) ? args.get(key).getAsFloat() : fallback;
    }

    private static Float optionalFloat(JsonObject args, String key) {
        return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsFloat() : null;
    }

    private static double decimal(JsonObject args, String key) {
        return required(args, key).getAsDouble();
    }

    private static double decimal(JsonObject args, String key, double fallback) {
        return args.has(key) ? args.get(key).getAsDouble() : fallback;
    }

    private static boolean bool(JsonObject args, String key) {
        return required(args, key).getAsBoolean();
    }

    private static boolean bool(JsonObject args, String key, boolean fallback) {
        return args.has(key) ? args.get(key).getAsBoolean() : fallback;
    }

    private static JsonElement required(JsonObject args, String key) {
        if (!args.has(key) || args.get(key).isJsonNull()) {
            throw new IllegalArgumentException("Missing argument: " + key);
        }
        return args.get(key);
    }
}

package com.hoyin1600p.cma.scenario;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.actor.ActorActions;
import com.hoyin1600p.cma.agent.AgentActions;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.baritone.BaritoneActions;
import com.hoyin1600p.cma.benchmark.BenchmarkActions;
import com.hoyin1600p.cma.benchmark.BenchmarkGuard;
import com.hoyin1600p.cma.control.MinecraftActions;
import com.hoyin1600p.cma.control.SafeTeleport;
import com.hoyin1600p.cma.control.SafeTeleportRules;
import com.hoyin1600p.cma.control.SequentialAction;
import com.hoyin1600p.cma.diagnostic.DiagnosticActions;
import com.hoyin1600p.cma.defense.DefenseActions;
import com.hoyin1600p.cma.defense.DefenseService;
import com.hoyin1600p.cma.inventory.InventoryActions;
import com.hoyin1600p.cma.observation.ObservationActions;
import com.hoyin1600p.cma.recipe.RecipeActions;
import com.hoyin1600p.cma.recipe.JeiActions;
import com.hoyin1600p.cma.replay.ReplayActions;
import com.hoyin1600p.cma.screen.ScreenActions;
import com.hoyin1600p.cma.state.ClientStateActions;
import com.hoyin1600p.cma.task.TaskActions;
import com.hoyin1600p.cma.task.TaskContract;
import com.hoyin1600p.cma.vault.VaultActions;
import com.hoyin1600p.cma.vault.VaultPortalEntry;
import com.hoyin1600p.cma.vault.VaultSummaryActions;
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
    /** Action names come from the schema definitions, the single declaration of every action. */
    private static final Set<String> ACTIONS =
            com.hoyin1600p.cma.transport.BridgeActionSchemas.definitionsByName().keySet();

    public Set<String> actionNames() {
        return ACTIONS;
    }

    public ControlAction create(String requestedAction, JsonObject args) {
        String name = requestedAction == null ? "" : requestedAction.toLowerCase(Locale.ROOT);
        com.hoyin1600p.cma.transport.BridgeActionSchemas.ActionSchema schema =
                com.hoyin1600p.cma.transport.BridgeActionSchemas.definitionsByName().get(name);
        if (schema == null) {
            throw new IllegalArgumentException("Unknown scenario action: " + requestedAction);
        }
        // Every entry point (bridge, native plans, scenarios) is held to the published schema.
        JsonObject validated = com.hoyin1600p.cma.transport.ActionArgumentValidator.validate(schema, args);
        try {
            return createValidated(name, validated);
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
            case "teleport.safe" -> SafeTeleport.action(
                    decimal(values, "x"), decimal(values, "y"), decimal(values, "z"),
                    floating(values, "yaw"), floating(values, "pitch"), optionalString(values, "dimension", ""),
                    optionalString(values, "safety", SafeTeleportRules.AUTO), integer(values, "settleTicks", 20),
                    integer(values, "timeoutTicks", 200));
            case "move" -> MinecraftActions.moveTo(
                    decimal(values, "x"), decimal(values, "y"), decimal(values, "z"),
                    floating(values, "yaw"), floating(values, "pitch"), decimal(values, "blocksPerSecond"));
            case "wait" -> MinecraftActions.waitTicks(integer(values, "ticks"));
            case "screenshot" -> MinecraftActions.screenshot(optionalString(values, "name", null));
            case "client.fullscreen" -> MinecraftActions.setFullscreen(bool(values, "enabled"));
            case "client.resize" -> MinecraftActions.resizeWindow(integer(values, "width"), integer(values, "height"));
            case "client.hud" -> MinecraftActions.setHudHidden(bool(values, "hidden"));
            case "client.render_distance" -> MinecraftActions.setRenderDistance(integer(values, "chunks"));
            case "client.gui_scale" -> MinecraftActions.setGuiScale(integer(values, "scale"));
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
            case "key.raw" -> com.hoyin1600p.cma.control.RawKeyActions.press(string(values, "key"),
                    optionalString(values, "holdKey", ""), integer(values, "ticks", 2), integer(values, "modifiers", 0),
                    optionalDecimal(values, "cursorX"), optionalDecimal(values, "cursorY"));
            case "key.release_all" -> MinecraftActions.releaseInputs();
            case "window.pointer" -> com.hoyin1600p.cma.control.WindowInputActions.pointer(decimal(values, "x"), decimal(values, "y"));
            case "window.button" -> com.hoyin1600p.cma.control.WindowInputActions.button(
                    integer(values, "button", 0), string(values, "action"), integer(values, "modifiers", 0));
            case "window.click" -> com.hoyin1600p.cma.control.WindowInputActions.click(
                    decimal(values, "x"), decimal(values, "y"), integer(values, "button", 0), integer(values, "modifiers", 0),
                    integer(values, "ticks", 2));
            case "window.scroll" -> com.hoyin1600p.cma.control.WindowInputActions.scroll(
                    decimal(values, "x"), decimal(values, "y"), decimal(values, "horizontal", 0.0D), decimal(values, "vertical", 0.0D));
            case "window.key" -> com.hoyin1600p.cma.control.WindowInputActions.key(
                    integer(values, "keyCode"), integer(values, "scanCode", 0), optionalString(values, "action", "tap"),
                    integer(values, "modifiers", 0), integer(values, "ticks", 2));
            case "window.type" -> com.hoyin1600p.cma.control.WindowInputActions.type(string(values, "text"));
            case "window.release" -> com.hoyin1600p.cma.control.WindowInputActions.release();
            case "input.pulse" -> com.hoyin1600p.cma.control.BackgroundActions.pulse(values);
            case "ui.gesture" -> com.hoyin1600p.cma.control.BackgroundActions.gesture(com.hoyin1600p.cma.control.GuiGesture.parse(values));
            case "clipboard.set" -> com.hoyin1600p.cma.control.PrivateClipboard.set(string(values, "text"));
            case "clipboard.get" -> com.hoyin1600p.cma.control.PrivateClipboard.get();
            case "ui.replace_text" -> com.hoyin1600p.cma.control.BackgroundActions.replaceText(string(values,"text"),longInteger(values,"screenEpoch",-1),
                    optionalInteger(values,"x"),optionalInteger(values,"y"));
            case "input.apply" -> MinecraftActions.applyInput(
                    booleanMap(values, "keys"), optionalFloat(values, "yaw"), optionalFloat(values, "pitch"),
                    optionalInteger(values, "hotbarSlot"), bool(values, "releaseUnspecified", false));
            case "mouse.scroll" -> MinecraftActions.scrollMouse(
                    decimal(values, "vertical"), decimal(values, "horizontal", 0.0D));
            case "ui.click" -> MinecraftActions.clickScreen(
                    decimal(values, "x"), decimal(values, "y"), integer(values, "button", 0),
                    integer(values, "modifiers", 0));
            case "ui.scroll" -> MinecraftActions.scrollScreen(
                    decimal(values, "x"), decimal(values, "y"), decimal(values, "amount"), integer(values, "modifiers", 0));
            case "ui.key" -> MinecraftActions.pressScreenKey(
                    integer(values, "keyCode"), integer(values, "scanCode", 0), integer(values, "modifiers", 0));
            case "ui.type" -> MinecraftActions.typeScreenText(string(values, "text"));
            case "observe.capture" -> ObservationActions.capture(
                    optionalString(values, "reason", "scenario"),
                    com.hoyin1600p.cma.observation.ObservationService.CaptureSource.parse(optionalString(values, "source", "world")),
                    integer(values, "timeoutTicks", ObservationActions.DEFAULT_CAPTURE_TIMEOUT_TICKS));
            case "observe.hover_capture" -> com.hoyin1600p.cma.observation.HoverCaptureActions.capture(
                    optionalInteger(values, "menuId"), optionalInteger(values, "slotIndex"),
                    values.has("x") ? decimal(values, "x") : null, values.has("y") ? decimal(values, "y") : null,
                    integer(values, "modifiers", 1), integer(values, "settleFrames", 2), bool(values, "includeText", false));
            case "observe.particles" -> ObservationActions.particles(optionalString(values, "type", null),
                    optionalDecimal(values, "centerX"), optionalDecimal(values, "centerY"), optionalDecimal(values, "centerZ"),
                    optionalDecimal(values, "radius"), optionalInteger(values, "limit"));
            case "observe.click" -> ObservationActions.clickElement(
                    longInteger(values, "frameId"), string(values, "elementId"), integer(values, "button", 0),
                    integer(values, "modifiers", 0));
            case "observe.click_current" -> ObservationActions.clickCurrentElement(
                    string(values, "elementId"), integer(values, "button", 0), integer(values, "modifiers", 0));
            case "observe.click_text" -> ObservationActions.clickText(string(values, "text"), integer(values, "button", 0));
            case "observe.status" -> ObservationActions.status();
            case "observe.heartbeat" -> ObservationActions.heartbeat(optionalInteger(values, "intervalTicks"));
            case "observe.sounds" -> ObservationActions.sounds(optionalString(values, "mode", "read"),
                    values.has("since") && !values.get("since").isJsonNull() ? Long.valueOf(longInteger(values, "since")) : null,
                    optionalString(values, "contains", null));
            case "screen.inspect" -> ObservationActions.screenInspect(bool(values, "actionableOnly", false),
                    bool(values, "includeText", false), integer(values, "frames", 1), bool(values, "overlays", false));
            case "inventory.inspect" -> InventoryActions.inspect(bool(values, "compact", false));
            case "inventory.tooltip" -> InventoryActions.tooltip(optionalInteger(values, "slot"),
                    optionalInteger(values, "menuSlot"), optionalBoolean(values, "held"),
                    optionalString(values, "item", null), bool(values, "advanced", false),
                    optionalInteger(values, "modifiers"));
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
            case "screen.creative_tab" -> ScreenActions.creativeTab(string(values, "tab"), integer(values, "limit", 256));
            case "screen.respawn" -> ScreenActions.respawn(integer(values, "waitForDeathTicks", 0));
            case "screen.open_pause_menu" -> com.hoyin1600p.cma.screen.MenuActions.pauseMenu();
            case "screen.open_mod_config" -> com.hoyin1600p.cma.screen.MenuActions.modConfig(string(values, "modId"));
            case "screen.worlds" -> ScreenActions.worlds();
            case "screen.open_world" -> ScreenActions.openWorld(
                    optionalString(values, "name", ""), optionalInteger(values, "index"),optionalString(values,"folderId",null),
                    !Boolean.FALSE.equals(optionalBoolean(values, "confirmExperimental")),
                    integer(values, "overlayWaitTicks", ScreenActions.DEFAULT_OVERLAY_WAIT_TICKS));
            case "screen.enter_world" -> ScreenActions.enterWorld(
                    optionalString(values, "name", ""), optionalInteger(values, "index"),optionalString(values,"folderId",null),
                    !Boolean.FALSE.equals(optionalBoolean(values, "confirmExperimental")),
                    integer(values, "overlayWaitTicks", ScreenActions.DEFAULT_OVERLAY_WAIT_TICKS));
            case "screen.create_world" -> ScreenActions.createWorld(com.hoyin1600p.cma.screen.WorldCreationOptions.parse(
                    string(values, "name"), optionalString(values, "gameMode", null),
                    optionalBoolean(values, "cheats"), optionalString(values, "worldType", null),
                    optionalString(values, "seed", null), optionalBoolean(values, "generateStructures")),
                    integer(values, "overlayWaitTicks", ScreenActions.DEFAULT_OVERLAY_WAIT_TICKS));
            case "screen.servers" -> ScreenActions.servers();
            case "screen.join_server" -> ScreenActions.joinServer(
                    optionalString(values, "name", ""), optionalString(values, "address", ""),
                    optionalInteger(values, "index"));
            case "screen.connect" -> bool(values, "waitForWorld", false)
                    ? SequentialAction.keyed("screen.connect", "Connect directly and wait for the world", List.of(
                            new SequentialAction.Step("screen_connect", ScreenActions.connect(string(values, "address"))),
                            new SequentialAction.Step("wait_world", ScenarioActions.waitForWorld(integer(values, "timeoutTicks", 1200)))))
                    : ScreenActions.connect(string(values, "address"));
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
            case "baritone.status" -> BaritoneActions.status(CodexMinecraftAugment.baritone());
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
            case "world.aim.point" -> WorldActions.aimAtPoint(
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
            case "world.inspect.block" -> WorldActions.inspectBlock(blockPos(values));
            case "world.inspect.ticks" -> WorldActions.inspectTicks(blockPos(values),
                    optionalString(values, "block", null), optionalString(values, "fluid", null));
            case "world.pick_block" -> WorldActions.pickBlock(bool(values, "sneak", false), bool(values, "control", false));
            case "world.inspect.crosshair" -> WorldActions.inspectCrosshair();
            case "world.inspect.blocks" -> WorldActions.inspectBlocks(
                    optionalString(values, "selector", "*"), integer(values, "radius"), integer(values, "limit", 256));
            case "world.inspect.box" -> WorldActions.inspectBox(
                    optionalString(values, "selector", "*"),
                    new BlockPos(integer(values, "x1"), integer(values, "y1"), integer(values, "z1")),
                    new BlockPos(integer(values, "x2"), integer(values, "y2"), integer(values, "z2")),
                    integer(values, "limit", 256));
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
            case "vault.status" -> VaultActions.status();
            case "vault.state" -> VaultActions.state(bool(values, "integrated", false));
            case "vault.cake" -> VaultActions.cake();
            case "vault.room.scan" -> VaultActions.roomScan(
                    optionalInteger(values, "regionX"), optionalInteger(values, "regionZ"),
                    integer(values, "radiusRegions", 0), integer(values, "limit", 128),
                    optionalString(values, "kinds", ""));
            case "vault.modifiers.available" -> VaultActions.modifiersAvailable(
                    optionalString(values, "filter", ""), integer(values, "offset", 0), integer(values, "limit", 128));
            case "vault.template_cache" -> VaultActions.templateCache(integer(values, "limit", 20));
            case "vault.time.add" -> VaultActions.timeAdd(integer(values, "seconds"));
            case "vault.time.set" -> VaultActions.timeSet(integer(values, "seconds"));
            case "vault.time.hold" -> VaultActions.timeHold(bool(values, "enabled"));
            case "vault.modifier.add" -> VaultActions.modifierAdd(
                    string(values, "id"), integer(values, "stacks", 1), bool(values, "display", true));
            case "vault.modifier.remove" -> VaultActions.modifierRemove(
                    string(values, "id"), optionalInteger(values, "stacks"));
            case "vault.objective.complete" -> VaultActions.objectiveComplete();
            case "vault.exit" -> VaultActions.exit(bool(values, "complete", true));
            case "vault.claim_summaries" -> VaultSummaryActions.claimSummaries(
                    integer(values, "quietTicks", 60), integer(values, "timeoutTicks", 1200));
            case "vault.teleport" -> VaultActions.teleport(
                    string(values, "target"), optionalDecimal(values, "x"), optionalDecimal(values, "y"),
                    optionalDecimal(values, "z"), optionalInteger(values, "regionX"), optionalInteger(values, "regionZ"));
            case "replay.status" -> ReplayActions.status(CodexMinecraftAugment.replayTickPump());
            case "replay.list" -> ReplayActions.list(
                    optionalString(values, "filter", ""), integer(values, "offset", 0), integer(values, "limit", 32));
            case "replay.open" -> ReplayActions.open(
                    string(values, "name"), bool(values, "ignoreModCompat", false), integer(values, "timeoutSeconds", 300));
            case "replay.play" -> ReplayActions.play(optionalDecimal(values, "speed"));
            case "replay.pause" -> ReplayActions.pause();
            case "replay.speed" -> ReplayActions.speed(decimal(values, "speed"));
            case "replay.jump" -> ReplayActions.jump(
                    integer(values, "timeMs"), bool(values, "retainCamera", true), integer(values, "timeoutSeconds", 300));
            case "replay.exit" -> ReplayActions.exit(integer(values, "timeoutSeconds", 120));
            case "replay.camera.get" -> ReplayActions.camera();
            case "replay.camera.set" -> ReplayActions.cameraSet(decimal(values, "x"), decimal(values, "y"),
                    decimal(values, "z"), optionalDecimal(values, "yaw"), optionalDecimal(values, "pitch"),
                    optionalDecimal(values, "roll"));
            case "replay.skins.list" -> ReplayActions.skins();
            case "replay.cast.get" -> ReplayActions.castGet();
            case "replay.cast.set" -> ReplayActions.castSet(uuid(values, "uuid"), string(values, "name"),
                    optionalString(values, "skin", null), bool(values, "nameTag", true));
            case "replay.cast.remove" -> ReplayActions.castRemove(uuid(values, "uuid"));
            case "actor.list" -> ActorActions.list();
            case "actor.spawn" -> ActorActions.spawn(string(values, "name"), optionalDecimal(values, "x"),
                    optionalDecimal(values, "y"), optionalDecimal(values, "z"), optionalDecimal(values, "yaw"),
                    optionalDecimal(values, "pitch"), optionalString(values, "gameMode", "survival"));
            case "actor.remove" -> ActorActions.remove(optionalString(values, "name", null), bool(values, "all", false));
            case "actor.move" -> ActorActions.move(string(values, "name"), string(values, "path"),
                    optionalString(values, "gait", "walk"), bool(values, "wait", false),
                    integer(values, "timeoutSeconds", 120));
            case "actor.stop" -> ActorActions.stop(string(values, "name"));
            case "actor.look" -> ActorActions.look(string(values, "name"), optionalDecimal(values, "yaw"),
                    optionalDecimal(values, "pitch"), optionalDecimal(values, "x"), optionalDecimal(values, "y"),
                    optionalDecimal(values, "z"), optionalUuid(values, "uuid"), bool(values, "clear", false),
                    decimal(values, "turnDegreesPerTick", 15));
            case "actor.equip" -> ActorActions.equip(string(values, "name"), string(values, "slot"),
                    string(values, "item"), integer(values, "count", 1));
            case "actor.swing" -> ActorActions.swing(string(values, "name"), optionalString(values, "hand", "main"));
            case "actor.use" -> ActorActions.use(string(values, "name"), optionalString(values, "hand", "main"),
                    optionalInteger(values, "x"), optionalInteger(values, "y"), optionalInteger(values, "z"),
                    optionalString(values, "face", "up"));
            case "actor.attack" -> ActorActions.attack(string(values, "name"), uuid(values, "uuid"));
            case "actor.pose" -> ActorActions.pose(string(values, "name"), optionalBoolean(values, "sneak"),
                    optionalUuid(values, "ride"), bool(values, "dismount", false));
            case "actor.chat" -> ActorActions.chat(string(values, "name"), string(values, "message"));
            case "vault.portal.enter" -> VaultPortalEntry.enter(
                    bool(values, "build", true), bool(values, "giveCrystal", true), integer(values, "timeoutTicks", 300));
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

    private static Double optionalDecimal(JsonObject args, String key) {
        return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsDouble() : null;
    }

    private static double decimal(JsonObject args, String key, double fallback) {
        return args.has(key) ? args.get(key).getAsDouble() : fallback;
    }

    private static Boolean optionalBoolean(JsonObject args, String key) {
        return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsBoolean() : null;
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

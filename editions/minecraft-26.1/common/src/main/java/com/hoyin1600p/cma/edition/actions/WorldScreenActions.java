package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.client.WindowCompat;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;
import com.hoyin1600p.cma.edition.observation.WidgetLabels;
import com.hoyin1600p.cma.edition.screens.ExactSelection;
import com.hoyin1600p.cma.edition.screens.ConfigScreenProvider;
import com.hoyin1600p.cma.edition.screens.ConfigScreenTransition;
import com.hoyin1600p.cma.edition.screens.LanServerEntryBridge;
import com.hoyin1600p.cma.edition.screens.PrivateServerAddress;
import com.hoyin1600p.cma.edition.screens.RespawnPolicy;
import com.hoyin1600p.cma.edition.screens.WorldCreationBridge;
import com.hoyin1600p.cma.edition.screens.WorldCreationOptions;
import com.hoyin1600p.cma.edition.state.PlayerCompat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/** Semantic vanilla menu operations. All work runs through the client action queue. */
public final class WorldScreenActions {
    /** Contract key code (GLFW numbering) of the Enter key. */
    private static final int KEY_ENTER = 257;

    private WorldScreenActions() { }

    public static void register(ActionCatalog.Builder builder) {
        builder.add("screen.worlds", "screen", true, "List visible singleplayer worlds.",
                args -> onWorldList("screen.worlds", screen -> {
                    WorldSelectionList list = child(screen, WorldSelectionList.class);
                    List<Map<String, Object>> worlds = new ArrayList<>();
                    List<WorldSelectionList.WorldListEntry> entries = worlds(list);
                    for (int i = 0; i < entries.size(); i++) {
                        Map<String, Object> entry = describeWorld(entries.get(i), i);
                        entry.put("selected", list.getSelected() == entries.get(i));
                        worlds.add(entry);
                    }
                    return ActionOutcome.success("Inspected singleplayer worlds", Map.of("count", worlds.size(), "worlds", worlds));
                }));
        builder.add("screen.open_world", "screen", false, "Open one exact singleplayer world entry.",
                args -> openWorld(args, false),
                optional("folderId", "string", null, "Exact save folder ID; use alone."),
                optional("name", "string", "", "Exact world display name."),
                optional("index", "integer", null, "Current list index.").atLeast(0),
                optional("confirmExperimental", "boolean", true, "Press I know what I'm doing! on the experimental-settings load warning that mod worldgen can raise; result reports experimentalConfirmed."),
                optional("overlayWaitTicks", "integer", IDLE_MENU_WAIT_TICKS,
                        "Ticks to wait for startup resource-loading/splash overlays to clear before failing.").range(20, 6000));
        builder.add("screen.create_world", "screen", false, "Request creation of a singleplayer world; follow with wait.world.",
                args -> createWorld(WorldCreationOptions.parse(args.string("name"), args.string("gameMode"), args.bool("cheats"),
                        args.string("worldType"), args.string("seed"), args.has("generateStructures") ? args.bool("generateStructures") : null),
                        args.bool("confirmExperimental"), args.integer("overlayWaitTicks")),
                required("name", "string", "World display name; save folder is made unique."),
                optional("gameMode", "string", "creative", "Game mode.").oneOf("survival", "creative", "adventure", "spectator"),
                optional("cheats", "boolean", true, "Allow commands."),
                optional("worldType", "string", "flat", "World type.").oneOf("default", "flat", "large_biomes", "amplified", "debug"),
                optional("seed", "string", "", "Numeric or text seed; empty is random."),
                optional("generateStructures", "boolean", null, "Defaults off for flat/debug, on otherwise."),
                optional("confirmExperimental", "boolean", true, "Press Yes on the experimental-settings warning that mod worldgen can raise; result reports experimentalConfirmed."),
                optional("overlayWaitTicks", "integer", IDLE_MENU_WAIT_TICKS,
                        "Ticks to wait for startup resource-loading/splash overlays to clear before failing.").range(20, 6000));
        builder.add("screen.servers", "screen", true, "List visible multiplayer server entries.",
                args -> SimpleAction.immediate("screen.servers", "Inspect servers", context -> {
                    ServerSelectionList list = child(require(context.minecraft(), JoinMultiplayerScreen.class), ServerSelectionList.class);
                    List<Map<String, Object>> servers = new ArrayList<>();
                    for (int i = 0; i < list.children().size(); i++) {
                        var entry = list.children().get(i);
                        Map<String, Object> data = describeServer(entry, i);
                        data.put("selected", list.getSelected() == entry);
                        servers.add(data);
                    }
                    return ActionOutcome.success("Inspected multiplayer servers", Map.of("count", servers.size(), "servers", servers));
                }));
        builder.add("screen.join_server", "screen", false, "Join one exact saved or LAN server.",
                args -> joinServer(args.string("name"), args.string("address"), args.has("index") ? args.integer("index") : null),
                optional("name", "string", "", "Exact saved server name."),
                optional("address", "string", "", "Exact server address."),
                optional("index", "integer", null, "Current list index.").atLeast(0));
        builder.add("screen.connect", "screen", false, "Connect to a loopback or private-network literal.",
                args -> connect(args.string("address"), args.bool("waitForWorld"), args.integer("timeoutTicks")),
                required("address", "string", "localhost or private IP literal, with optional port."),
                optional("waitForWorld", "boolean", false,
                        "Finish only when the world is loaded; fail at once with the reason when the server disconnects the client."),
                optional("timeoutTicks", "integer", 1200, "Ticks allowed to reach the world with waitForWorld.").range(20, 72000));
        builder.add("screen.respawn", "screen", false,
                "Press Respawn or Spectate once active and verify the player is alive; a living player is a success with nothing to do (alreadyAlive).",
                args -> respawn(args.integer("waitForDeathTicks")),
                optional("waitForDeathTicks", "integer", 0,
                        "Ticks to wait for a living player to die first (a kill that is about to land).").range(0, RespawnPolicy.MAXIMUM_DEATH_WAIT_TICKS));
        builder.add("screen.open_pause_menu", "screen", false, "Open and verify the vanilla pause menu.", args -> pauseMenu());
        builder.add("screen.open_mod_config", "screen", false, "Open a registered loader configuration screen.",
                args -> modConfig(args.string("modId")), required("modId", "string", "Exact loaded mod ID."));
        builder.add("ui.replace_text", "screen", false, "Replace a visible editable EditBox without clipboard access.",
                args -> ScreenActions.replaceText(args.string("text"), args.integer("screenEpoch"),
                        args.has("x") ? args.integer("x") : null, args.has("y") ? args.integer("y") : null),
                required("text", "string", "At most 4096 characters."),
                required("screenEpoch", "integer", "Current epoch from screen.inspect."),
                optional("x", "integer", null, "GUI X inside the target EditBox; requires y.").atLeast(0),
                optional("y", "integer", null, "GUI Y inside the target EditBox; requires x.").atLeast(0));
    }

    static SimpleAction enterWorld(Arguments arguments) { return openWorld(arguments, true); }

    private static SimpleAction openWorld(Arguments arguments, boolean enter) {
        String folder = arguments.string("folderId"), name = arguments.string("name");
        Integer index = arguments.has("index") ? arguments.integer("index") : null;
        if (folder != null && (folder.isBlank() || !name.isBlank() || index != null)) {
            throw new IllegalArgumentException("Specify folderId alone, not a display name or index");
        }
        String type = enter ? "screen.enter_world" : "screen.open_world";
        int overlayWaitTicks = arguments.integer("overlayWaitTicks");
        SimpleAction operation = onWorldList(type, overlayWaitTicks, screen -> {
            var entries = worlds(child(screen, WorldSelectionList.class));
            var selected = ExactSelection.select(entries, index,
                    entry -> folder != null ? entry.getLevelSummary().getLevelId().equals(folder) : entry.getLevelName().equalsIgnoreCase(name),
                    enter && folder == null && name.isBlank() && index == null);
            if (!selected.canInteract()) throw new IllegalStateException("Selected world is not available for entry");
            Map<String, Object> data = describeWorld(selected, entries.indexOf(selected));
            selected.joinWorld();
            return ActionOutcome.success("Requested exact singleplayer world", data);
        });
        boolean confirmExperimental = arguments.bool("confirmExperimental");
        if (!enter) return new SimpleAction(type, "Open one exact world", context ->
                awaitExperimentalLoadWarning(operation.start(context), context.minecraft(), confirmExperimental));
        return new SimpleAction(type, "Enter one exact or sole world", context -> {
            if (context.minecraft().level != null && context.minecraft().player != null) {
                return ActionRun.completed(ActionOutcome.success("A client world is already loaded", Map.of("alreadyLoaded", true, "elapsedTicks", 1)));
            }
            boolean opened = !(ClientCompat.screen(context.minecraft()) instanceof SelectWorldScreen);
            ActionRun run = awaitExperimentalLoadWarning(operation.start(context), context.minecraft(), confirmExperimental);
            return new ActionRun() {
                private int ticks;
                @Override public ActionOutcome tick(ActionContext current) throws Exception {
                    ticks++;
                    ActionOutcome outcome = run.tick(current);
                    if (outcome == null || !outcome.success()) return outcome;
                    Map<String, Object> data = new LinkedHashMap<>(outcome.data());
                    data.put("openedWorldList", opened);
                    data.put("elapsedTicks", ticks);
                    return ActionOutcome.success("Requested singleplayer world entry", data);
                }
                @Override public void cancel(ActionContext current) { run.cancel(current); }
            };
        });
    }

    /** Ticks screen.enter_world/open_world watch for the experimental load warning after requesting the join (26.x loads the world data asynchronously). */
    private static final int EXPERIMENTAL_LOAD_WAIT_TICKS = 100;
    private static final String EXPERIMENTAL_LOAD_TITLE_KEY = "selectWorld.backupQuestion.experimental";

    /** True once the integrated server is starting or the level screen shows: the warning, if any, has already been answered or never came. */
    private static boolean levelLoadStarted(Minecraft minecraft, Screen screen) {
        if (minecraft.level != null || minecraft.player != null || minecraft.hasSingleplayerServer()) return true;
        if (screen == null) return false;
        String name = screen.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
        return name.contains("levelloading") || name.contains("receiving");
    }

    /** True for the load-time experimental-settings warning (BackupConfirmScreen, or Forge's ConfirmScreen) and only that one. */
    private static boolean isExperimentalLoadWarning(Screen screen) {
        return screen != null && screen.getTitle() != null
                && screen.getTitle().getContents() instanceof TranslatableContents contents
                && contents.getKey().equals(EXPERIMENTAL_LOAD_TITLE_KEY);
    }

    /**
     * Vanilla shows the experimental-settings warning when an existing world with an experimental lifecycle is opened.
     * After the join is requested, press "I know what I'm doing!" (load without a backup) and report experimentalConfirmed.
     */
    private static ActionRun awaitExperimentalLoadWarning(ActionRun joinRun, Minecraft minecraft, boolean confirm) {
        return new ActionRun() {
            private ActionOutcome joined;
            private Map<String, Object> result;
            private int ticks;
            @Override public ActionOutcome tick(ActionContext current) throws Exception {
                if (joined == null) {
                    ActionOutcome outcome = joinRun.tick(current);
                    if (outcome == null || !outcome.success()) return outcome;
                    joined = outcome;
                    result = new LinkedHashMap<>(outcome.data());
                }
                Screen screen = ClientCompat.screen(minecraft);
                ticks++;
                if (isExperimentalLoadWarning(screen)) {
                    if (!confirm) {
                        result.put("experimentalConfirmed", false);
                        result.put("experimentalDialogOpen", true);
                        return ActionOutcome.success("Requested exact singleplayer world; the experimental-settings warning awaits an answer", result);
                    }
                    Button proceed = button(screen, "selectWorld.backupJoinSkipButton");
                    if (proceed == null) proceed = button(screen, "gui.proceed");
                    if (proceed == null) return ticks < EXPERIMENTAL_LOAD_WAIT_TICKS ? null
                            : ActionOutcome.failure("The experimental-settings load warning has no active proceed button");
                    proceed.onPress(WindowCompat.keyEvent(KEY_ENTER, 0, 0));
                    result.put("experimentalConfirmed", true);
                    return ActionOutcome.success("Requested exact singleplayer world; confirmed the experimental-settings warning", result);
                }
                // Still on the world list: the load has not reached its warning yet.
                if (ticks < EXPERIMENTAL_LOAD_WAIT_TICKS && !levelLoadStarted(minecraft, screen)) return null;
                result.put("experimentalConfirmed", false);
                return ActionOutcome.success(joined.message(), result);
            }
            @Override public void cancel(ActionContext current) { joinRun.cancel(current); }
        };
    }

    private static String overlayName(Object overlay) {
        if (overlay == null) return "none";
        String simple = overlay.getClass().getSimpleName();
        return simple.isEmpty() ? overlay.getClass().getName() : simple;
    }

    private static SimpleAction onWorldList(String type, Function<SelectWorldScreen, ActionOutcome> operation) {
        return onWorldList(type, IDLE_MENU_WAIT_TICKS, operation);
    }

    private static SimpleAction onWorldList(String type, int overlayWaitTicks, Function<SelectWorldScreen, ActionOutcome> operation) {
        return new SimpleAction(type, "Use the vanilla world list", context -> new ActionRun() {
            private int overlayTicks;
            private int listLoadTicks;
            private boolean opened;
            @Override public ActionOutcome tick(ActionContext current) {
                Minecraft minecraft = current.minecraft();
                if (minecraft.level != null || minecraft.player != null || minecraft.hasSingleplayerServer()) {
                    return ActionOutcome.failure("World list actions require an idle menu; a world or singleplayer server is already loaded");
                }
                Object overlay = ClientCompat.overlay(minecraft);
                if (overlay != null) {
                    // The resource-loading overlay still covers the menu right after launch; wait for it (bounded).
                    return ++overlayTicks < overlayWaitTicks ? null
                            : ActionOutcome.failure("Timed out waiting for resource-loading/splash overlay to clear after "
                                    + overlayWaitTicks + " ticks (" + overlayName(overlay) + ")");
                }
                Screen screen = leaveDisconnected(minecraft);
                if (screen instanceof SelectWorldScreen select) {
                    WorldSelectionList list = child(select, WorldSelectionList.class);
                    if (list.children().stream().anyMatch(WorldSelectionList.LoadingHeader.class::isInstance)) {
                        return ++listLoadTicks < 200 ? null : ActionOutcome.failure("Timed out loading the world list");
                    }
                    return operation.apply(select);
                }
                if (!opened && canOpenWorldList(minecraft, screen)) {
                    ClientCompat.setScreen(minecraft, new SelectWorldScreen(screen));
                    opened = true;
                    return null;
                }
                return ActionOutcome.failure("Expected world list; loading and connecting screens are never replaced: " + screenName(screen));
            }
        });
    }

    private static boolean canOpenWorldList(Minecraft minecraft, Screen screen) {
        if (minecraft.level != null || minecraft.player != null || minecraft.hasSingleplayerServer() || ClientCompat.overlay(minecraft) != null) return false;
        if (screen == null) return false;
        String name = screen.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        return !(screen instanceof ConnectScreen) && !name.contains("loading") && !name.contains("receiving")
                && !name.contains("progress") && !name.contains("connecting") && !name.contains("message")
                && !(screen instanceof CreateWorldScreen);
    }

    /** How long world list/creation actions wait by default for the title menu to settle (loading overlay gone) before refusing. */
    static final int IDLE_MENU_WAIT_TICKS = 600;

    /** Ticks screen.create_world watches for the experimental-settings warning after requesting creation. */
    private static final int EXPERIMENTAL_DIALOG_WAIT_TICKS = 40;
    private static final String EXPERIMENTAL_TITLE_KEY = "selectWorld.warning.experimental.title";

    /** True for the creation-time ConfirmScreen vanilla opens for an experimental registry lifecycle (and only that one). */
    private static boolean isExperimentalWarning(Screen screen) {
        return screen instanceof ConfirmScreen confirm
                && confirm.getTitle() != null
                && confirm.getTitle().getContents() instanceof TranslatableContents contents
                && contents.getKey().equals(EXPERIMENTAL_TITLE_KEY);
    }

    private static SimpleAction createWorld(WorldCreationOptions options, boolean confirmExperimental, int overlayWaitTicks) {
        if (!options.gameMode().equals("creative") && !options.gameMode().equals("survival")) {
            // The 26.x Create World screen offers survival, hardcore and creative only; never substitute silently.
            throw new IllegalArgumentException("screen.create_world on 26.x supports gameMode survival or creative; create the world, "
                    + "then change the mode with /gamemode " + options.gameMode());
        }
        return new SimpleAction("screen.create_world", "Create world " + options.name(), context -> {
            Minecraft minecraft = context.minecraft();
            if (minecraft.level != null || minecraft.player != null || minecraft.hasSingleplayerServer()) {
                throw new IllegalStateException("World creation requires an idle menu with no world loaded");
            }
            return new ActionRun() {
                private int ticks;
                private int overlayTicks;
                private int idleWaitTicks;
                private boolean dispatched;
                private Screen preparing;
                private CreateWorldScreen requested;
                private Map<String, Object> result;
                private int dialogTicks;
                @Override public ActionOutcome tick(ActionContext current) {
                    if (dispatched) return awaitExperimentalDialog();
                    if (preparing == null) {
                        // Right after launch the title screen can still be covered by the resource-loading overlay.
                        Screen parent = leaveDisconnected(minecraft);
                        if (minecraft.level != null || minecraft.player != null || minecraft.hasSingleplayerServer()) {
                            return ActionOutcome.failure("World creation requires an idle menu; a world or singleplayer server is already loaded");
                        }
                        Object overlay = ClientCompat.overlay(minecraft);
                        if (overlay != null) {
                            return ++overlayTicks < overlayWaitTicks ? null
                                    : ActionOutcome.failure("Timed out waiting for resource-loading/splash overlay to clear after "
                                            + overlayWaitTicks + " ticks (" + overlayName(overlay) + ")");
                        }
                        if (!canOpenWorldList(minecraft, parent)) {
                            return ++idleWaitTicks < IDLE_MENU_WAIT_TICKS ? null
                                    : ActionOutcome.failure("World creation requires an idle menu; the menu did not settle within "
                                    + IDLE_MENU_WAIT_TICKS / 20 + " seconds");
                        }
                        CreateWorldScreen.openFresh(minecraft, () -> ClientCompat.setScreen(minecraft, parent));
                        preparing = ClientCompat.screen(minecraft);
                        return null;
                    }
                    Screen screen = ClientCompat.screen(minecraft);
                    if (minecraft.level != null || minecraft.player != null || ClientCompat.overlay(minecraft) != null) {
                        return ActionOutcome.failure("World creation target is no longer an idle menu");
                    }
                    if (!(screen instanceof CreateWorldScreen create)) {
                        if (screen != preparing) return ActionOutcome.failure("World creation screen was replaced");
                        return ++ticks < 1200 ? null : ActionOutcome.failure("Timed out preparing world creation");
                    }
                    var ui = create.getUiState();
                    var preset = switch (options.worldType()) {
                        case "flat" -> WorldPresets.FLAT;
                        case "large_biomes" -> WorldPresets.LARGE_BIOMES;
                        case "amplified" -> WorldPresets.AMPLIFIED;
                        case "debug" -> WorldPresets.DEBUG;
                        default -> WorldPresets.NORMAL;
                    };
                    ui.setWorldType(new WorldCreationUiState.WorldTypeEntry(ui.getSettings().worldgenLoadContext()
                            .lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(preset)));
                    ui.setName(options.name());
                    ui.setGameMode(options.gameMode().equals("creative") ? WorldCreationUiState.SelectedGameMode.CREATIVE
                            : WorldCreationUiState.SelectedGameMode.SURVIVAL);
                    ui.setAllowCommands(options.cheats());
                    ui.setSeed(options.seed());
                    ui.setGenerateStructures(options.generateStructures());
                    WorldCreationBridge bridge = (WorldCreationBridge) create;
                    bridge.cma$creationOptions(options);
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("name", options.name()); data.put("folderId", ui.getTargetFolder());
                    data.put("worldType", options.worldType()); data.put("gameMode", options.gameMode());
                    data.put("cheats", options.cheats()); data.put("generateStructures", options.generateStructures());
                    data.put("seed", ui.getSettings().options().seed()); data.put("nextStep", "wait.world");
                    dispatched = true;
                    requested = create;
                    result = data;
                    minecraft.execute(() -> { if (ClientCompat.screen(minecraft) == create) bridge.cma$requestCreation(); });
                    return null;
                }
                /**
                 * Vanilla opens the experimental-settings ConfirmScreen synchronously from onCreate when a mod's worldgen has an
                 * experimental lifecycle. Answer it here, before the level load resets the controller, so wait.world can succeed.
                 */
                private ActionOutcome awaitExperimentalDialog() {
                    Screen screen = ClientCompat.screen(minecraft);
                    dialogTicks++;
                    if (isExperimentalWarning(screen)) {
                        if (!confirmExperimental) {
                            result.put("experimentalConfirmed", false);
                            result.put("experimentalDialogOpen", true);
                            return ActionOutcome.success("Requested singleplayer world creation; the experimental-settings warning awaits an answer", result);
                        }
                        Button yes = button(screen, "gui.yes");
                        if (yes == null) return dialogTicks < EXPERIMENTAL_DIALOG_WAIT_TICKS ? null
                                : ActionOutcome.failure("The experimental-settings warning has no active Yes button");
                        yes.onPress(WindowCompat.keyEvent(KEY_ENTER, 0, 0));
                        result.put("experimentalConfirmed", true);
                        return ActionOutcome.success("Requested singleplayer world creation; confirmed the experimental-settings warning", result);
                    }
                    // Still on the Create World screen: onCreate has not run yet (or the dialog is about to open).
                    if (screen == requested && dialogTicks < EXPERIMENTAL_DIALOG_WAIT_TICKS) return null;
                    result.put("experimentalConfirmed", false);
                    return ActionOutcome.success("Requested singleplayer world creation", result);
                }
                @Override public void cancel(ActionContext current) {
                    if (!dispatched && preparing != null && ClientCompat.screen(minecraft) == preparing
                            && preparing instanceof CreateWorldScreen create) {
                        create.onClose();
                    }
                }
            };
        });
    }

    private static SimpleAction connect(String address) {
        PrivateServerAddress target = PrivateServerAddress.parse(address);
        return SimpleAction.immediate("screen.connect", "Request private server connection", context -> {
            Minecraft minecraft = context.minecraft();
            Screen parent = leaveDisconnected(minecraft);
            if (minecraft.level != null || minecraft.player != null || minecraft.hasSingleplayerServer()
                    || ClientCompat.overlay(minecraft) != null || !(parent instanceof TitleScreen || parent instanceof JoinMultiplayerScreen)) {
                throw new IllegalStateException("Direct connection requires title, server list or disconnected screen");
            }
            ConnectScreen.startConnecting(parent, minecraft, ClientCompat.serverAddress(target.host(), target.port()),
                    new ServerData("CMA direct connection", address.trim(), ServerData.Type.OTHER), false, null);
            return ActionOutcome.success("Requested direct connection", Map.of("host", target.host(), "port", target.port()));
        });
    }

    private static SimpleAction joinServer(String name, String address, Integer index) {
        return SimpleAction.immediate("screen.join_server", "Join exact server", context -> {
            Minecraft minecraft = context.minecraft();
            Screen screen = leaveDisconnected(minecraft);
            boolean opened = !(screen instanceof JoinMultiplayerScreen);
            if (minecraft.level != null || ClientCompat.overlay(minecraft) != null) throw new IllegalStateException("Leave the current world first");
            if (screen instanceof TitleScreen) {
                Button multiplayer = button(screen, "menu.multiplayer");
                if (multiplayer == null) throw new IllegalStateException("Multiplayer is not available on the title screen");
                multiplayer.onPress(WindowCompat.keyEvent(KEY_ENTER, 0, 0));
            }
            if (!(ClientCompat.screen(minecraft) instanceof JoinMultiplayerScreen servers)) {
                throw new IllegalStateException("Expected server list; acknowledge the multiplayer warning before automating joins");
            }
            ServerSelectionList list = child(servers, ServerSelectionList.class);
            var selected = ExactSelection.select(list.children(), index, entry -> {
                Map<String, Object> data = describeServer(entry, 0);
                return !(entry instanceof ServerSelectionList.LANHeader) && (!name.isBlank() && name.equalsIgnoreCase((String) data.get("name"))
                        || !address.isBlank() && address.equalsIgnoreCase((String) data.get("address")));
            }, false);
            if (selected instanceof ServerSelectionList.LANHeader) throw new IllegalArgumentException("Selected index is a LAN header");
            Map<String, Object> data = describeServer(selected, list.children().indexOf(selected));
            data.put("openedServerList", opened);
            list.setSelected(selected);
            selected.join();
            return ActionOutcome.success("Requested exact multiplayer server", data);
        });
    }

    private static SimpleAction respawn(int waitForDeathTicks) {
        int deathWait = RespawnPolicy.deathWait(waitForDeathTicks);
        return new SimpleAction("screen.respawn", "Respawn player", context -> new ActionRun() {
            private int totalTicks;
            private int deadTicks;
            private int deathScreenTicks;
            private int postPressTicks;
            private boolean pressed;
            @Override public ActionOutcome tick(ActionContext current) {
                Minecraft minecraft = current.minecraft();
                totalTicks++;
                if (!pressed) {
                    if (!(ClientCompat.screen(minecraft) instanceof DeathScreen death)) {
                        boolean alive = minecraft.player != null && minecraft.level != null
                                && minecraft.player.isAlive() && !minecraft.player.isDeadOrDying();
                        deadTicks = alive ? 0 : deadTicks + 1;
                        return withoutDeathScreen(minecraft, alive, totalTicks, deadTicks, deathWait);
                    }
                    deathScreenTicks++;
                    Button button = button(death, "deathScreen.respawn");
                    if (button == null) button = button(death, "deathScreen.spectate");
                    if (button == null) return deathScreenTicks < RespawnPolicy.DEATH_SCREEN_TICKS ? null
                            : ActionOutcome.failure("The death screen respawn button never became active");
                    button.onPress(WindowCompat.keyEvent(KEY_ENTER, 0, 0)); pressed = true; return null;
                }
                postPressTicks++;
                if (minecraft.player != null && minecraft.player.isAlive() && !(ClientCompat.screen(minecraft) instanceof DeathScreen)) {
                    return ActionOutcome.success("Respawned the player", Map.of("dimension", minecraft.player.level().dimension().identifier().toString(),
                            "spectator", minecraft.player.isSpectator(), "elapsedTicks", totalTicks));
                }
                return postPressTicks < RespawnPolicy.RESPAWN_WAIT_TICKS ? null
                        : ActionOutcome.failure("Timed out waiting for the player to respawn");
            }
        });
    }

    private static ActionOutcome withoutDeathScreen(Minecraft minecraft, boolean alive, int totalTicks, int deadTicks, int deathWait) {
        return switch (RespawnPolicy.withoutDeathScreen(alive, totalTicks, deadTicks, deathWait)) {
            case ALREADY_ALIVE -> ActionOutcome.success("The player is alive; nothing to respawn", Map.of(
                    "alreadyAlive", true, "dimension", PlayerCompat.dimensionId(minecraft.level), "elapsedTicks", totalTicks));
            case WAIT -> null;
            case NO_DEATH_SCREEN -> ActionOutcome.failure("The player is dead but no death screen opened; found "
                    + screenName(ClientCompat.screen(minecraft)));
        };
    }

    private static EditionAction connect(String address, boolean waitForWorld, int timeoutTicks) {
        SimpleAction connect = connect(address);
        if (!waitForWorld) {
            return connect;
        }
        return new SequentialAction("screen.connect", "Connect directly and wait for the world", List.of(
                new SequentialAction.Step("screen_connect", connect),
                new SequentialAction.Step("wait_world", WaitActions.world(timeoutTicks))));
    }

    private static SimpleAction pauseMenu() {
        return new SimpleAction("screen.open_pause_menu", "Open pause menu", context -> {
            Minecraft minecraft = context.minecraft();
            Screen before = ClientCompat.screen(minecraft);
            if (minecraft.level == null || minecraft.player == null) return ActionRun.completed(menuFailure(minecraft, "no_world", "Pause menu requires a loaded client world", ""));
            if (before instanceof PauseScreen) return ActionRun.completed(menuSuccess(before, before, true, "", 1));
            if (before != null) return ActionRun.completed(menuFailure(minecraft, "screen_already_open", "Close the current screen before opening pause menu", ""));
            minecraft.pauseGame(false);
            Screen expected = ClientCompat.screen(minecraft);
            if (!(expected instanceof PauseScreen)) return ActionRun.completed(menuFailure(minecraft, "pause_not_opened", "Minecraft did not open a vanilla pause menu", ""));
            return new ActionRun() {
                private boolean waited;
                @Override public ActionOutcome tick(ActionContext current) {
                    if (ClientCompat.screen(minecraft) != expected) return menuFailure(minecraft, "screen_replaced", "Requested screen was replaced", "");
                    if (minecraft.level == null || minecraft.player == null) return menuFailure(minecraft, "world_unloaded", "World unloaded while opening pause menu", "");
                    if (!waited) { waited = true; return null; }
                    return menuSuccess(expected, before, false, "", 2);
                }
                @Override public void cancel(ActionContext current) {
                    if (ClientCompat.screen(minecraft) == expected) ClientCompat.setScreen(minecraft, before);
                }
            };
        });
    }

    private static SimpleAction modConfig(String id) {
        ConfigScreenTransition.requireModId(id);
        return new SimpleAction("screen.open_mod_config", "Open registered mod configuration", context -> {
            Minecraft minecraft = context.minecraft();
            ConfigScreenTransition<Screen> transition = new ConfigScreenTransition<>(new ConfigScreenTransition.Backend<Screen>() {
                private Optional<ConfigScreenProvider> provider = Optional.empty();
                @Override public Screen current() { return ClientCompat.screen(minecraft); }
                @Override public String name(Screen screen) { return screenName(screen); }
                @Override public boolean modLoaded(String modId) { return context.platform().loadedModVersion(modId).isPresent(); }
                @Override public Optional<Function<Screen, Screen>> factory(String modId) {
                    provider = ConfigScreenProvider.find(context.platform().loader());
                    return provider.flatMap(adapter -> adapter.factory(modId)).map(factory -> factory::create);
                }
                @Override public boolean safeParent(Screen screen) {
                    return ClientCompat.overlay(minecraft) == null && (screen instanceof PauseScreen || screen instanceof TitleScreen
                            || provider.map(adapter -> adapter.isConfigParent(screen)).orElse(false));
                }
                @Override public String unavailableMessage(String modId) {
                    if (context.platform().loader().equals("fabric")) {
                        return context.platform().loadedModVersion("modmenu").isEmpty()
                                ? "Mod Menu is not installed; no registered configuration API is available"
                                : "This build has no version-matched Mod Menu API adapter; configuration is unavailable";
                    }
                    return "Mod has no registered loader configuration screen: " + modId;
                }
                @Override public void display(Screen screen) { ClientCompat.setScreen(minecraft, screen); }
            }, id);
            return new ActionRun() {
                @Override public ActionOutcome tick(ActionContext current) { return transition.tick(); }
                @Override public void cancel(ActionContext current) { transition.cancel(); }
            };
        });
    }

    private static ActionOutcome menuFailure(Minecraft minecraft, String reason, String message, String id) {
        return new ActionOutcome(false, message, Map.of("verified", false, "reason", reason,
                "screenClass", screenName(ClientCompat.screen(minecraft)), "modId", id));
    }
    private static ActionOutcome menuSuccess(Screen expected, Screen before, boolean already, String id, int ticks) {
        return ActionOutcome.success("Verified requested screen", Map.of("verified", true, "alreadyOpen", already,
                "screenClass", screenName(expected), "previousScreen", screenName(before), "modId", id, "elapsedTicks", ticks));
    }
    private static List<WorldSelectionList.WorldListEntry> worlds(WorldSelectionList list) {
        return list.children().stream().filter(WorldSelectionList.WorldListEntry.class::isInstance).map(WorldSelectionList.WorldListEntry.class::cast).toList();
    }
    private static Map<String, Object> describeWorld(WorldSelectionList.WorldListEntry entry, int index) {
        return new LinkedHashMap<>(Map.of("index", index, "name", entry.getLevelName(), "folderId", entry.getLevelSummary().getLevelId()));
    }
    private static Map<String, Object> describeServer(ServerSelectionList.Entry entry, int index) {
        String type = "header", name = entry.getNarration().getString(), address = "";
        if (entry instanceof ServerSelectionList.OnlineServerEntry online) {
            type = "saved"; name = online.getServerData().name; address = online.getServerData().ip;
        } else if (entry instanceof ServerSelectionList.NetworkServerEntry) {
            type = "lan"; name = ((LanServerEntryBridge) entry).cma$motd(); address = ((LanServerEntryBridge) entry).cma$address();
        }
        return new LinkedHashMap<>(Map.of("index", index, "type", type, "name", name, "address", address));
    }
    private static Button button(Screen screen, String key) {
        String text = Component.translatable(key).getString();
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> ClientCompat.isWidgetVisible(button) && button.isActive() && WidgetLabels.text(button.getMessage()).equals(text)).findFirst().orElse(null);
    }
    private static Screen leaveDisconnected(Minecraft minecraft) {
        Screen screen = ClientCompat.screen(minecraft);
        if (minecraft.level == null && ClientCompat.overlay(minecraft) == null && (screen instanceof DisconnectedScreen
                || screen != null && screen.getClass().getSimpleName().equals("ModMismatchDisconnectedScreen"))) {
            ClientCompat.setScreen(minecraft, new TitleScreen());
        }
        return ClientCompat.screen(minecraft);
    }
    private static String screenName(Screen screen) { return screen == null ? "none" : screen.getClass().getName(); }
    private static <T extends Screen> T require(Minecraft minecraft, Class<T> type) {
        Screen screen = ClientCompat.screen(minecraft);
        if (!type.isInstance(screen)) throw new IllegalStateException("Expected " + type.getSimpleName() + ", found " + screenName(screen));
        return type.cast(screen);
    }
    private static <T> T child(Screen screen, Class<T> type) {
        return screen.children().stream().filter(type::isInstance).map(type::cast).findFirst()
                .orElseThrow(() -> new IllegalStateException("Unable to find " + type.getSimpleName()));
    }
}

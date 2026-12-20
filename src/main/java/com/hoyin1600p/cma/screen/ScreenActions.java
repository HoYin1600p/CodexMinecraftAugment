package com.hoyin1600p.cma.screen;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import com.hoyin1600p.cma.mixin.CreativeTabInvoker;
import com.hoyin1600p.cma.observation.GuiProbe;
import com.hoyin1600p.cma.observation.WidgetLabels;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.FileUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraftforge.client.gui.ModMismatchDisconnectedScreen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ScreenActions {
    public static final int DEFAULT_OVERLAY_WAIT_TICKS = 600;
    private static final int MIN_OVERLAY_WAIT_TICKS = 20;
    private static final int MAX_OVERLAY_WAIT_TICKS = 6000;
    private static final int MAX_PARENT_SCREENS_CLOSED = 4;
    private static final int RESPAWN_BUTTON_TIMEOUT_TICKS = 60;
    private static final int RESPAWN_TIMEOUT_TICKS = 200;

    private ScreenActions() {
    }

    private static int validateOverlayWaitTicks(int overlayWaitTicks) {
        if (overlayWaitTicks < MIN_OVERLAY_WAIT_TICKS || overlayWaitTicks > MAX_OVERLAY_WAIT_TICKS) {
            throw new IllegalArgumentException(
                    "overlayWaitTicks must be between " + MIN_OVERLAY_WAIT_TICKS + " and " + MAX_OVERLAY_WAIT_TICKS);
        }
        return overlayWaitTicks;
    }

    private static String overlayTimeoutMessage(int overlayWaitTicks, Minecraft minecraft) {
        String overlayName = minecraft.getOverlay() == null ? "unknown" : minecraft.getOverlay().getClass().getSimpleName();
        return "Timed out waiting for resource-loading/splash overlay to clear after "
                + overlayWaitTicks + " ticks (" + overlayName + ")";
    }

    public static ControlAction worlds() {
        return onWorldList("screen.worlds", "Inspect singleplayer world entries", screen -> {
            WorldSelectionList list = findChild(screen, WorldSelectionList.class);
            List<Map<String, Object>> entries = new ArrayList<>();
            for (int index = 0; index < list.children().size(); index++) {
                WorldSelectionList.WorldListEntry entry = list.children().get(index);
                entries.add(Map.of(
                        "index", index,
                        "name", entry.getLevelName(),
                        "folderId", folderId(entry),
                        "selected", list.getSelected() == entry
                ));
            }
            return ActionOutcome.success("Inspected singleplayer worlds", Map.of(
                    "count", entries.size(),
                    "worlds", entries
            ));
        });
    }

    public static ControlAction openWorld(String name, Integer requestedIndex) {
        return openWorld(name,requestedIndex,null);
    }
    public static ControlAction openWorld(String name, Integer requestedIndex, String folderId) {
        return openWorld(name, requestedIndex, folderId, true);
    }
    public static ControlAction openWorld(String name, Integer requestedIndex, String folderId, boolean confirmExperimental) {
        return openWorld(name, requestedIndex, folderId, confirmExperimental, DEFAULT_OVERLAY_WAIT_TICKS);
    }
    public static ControlAction openWorld(String name, Integer requestedIndex, String folderId, boolean confirmExperimental, int overlayWaitTicks) {
        int maxOverlayWait = validateOverlayWaitTicks(overlayWaitTicks);
        return withExperimentalLoadWarning(onWorldList("screen.open_world", "Open an exact singleplayer world", maxOverlayWait, screen -> {
            WorldSelectionList list = findChild(screen, WorldSelectionList.class);
            WorldSelectionList.WorldListEntry selected = folderId==null ? selectWorld(list,name,requestedIndex) : selectFolder(list,name,requestedIndex,folderId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("index", list.children().indexOf(selected));
            data.put("name", selected.getLevelName());
            data.put("folderId",folderId(selected));
            selected.joinWorld();
            return ActionOutcome.success("Requested exact singleplayer world", data);
        }), confirmExperimental);
    }

    public static ControlAction enterWorld(String name, Integer requestedIndex) {
        return enterWorld(name,requestedIndex,null);
    }
    public static ControlAction enterWorld(String name, Integer requestedIndex, String folderId) {
        return enterWorld(name, requestedIndex, folderId, true);
    }
    public static ControlAction enterWorld(String name, Integer requestedIndex, String folderId, boolean confirmExperimental) {
        return enterWorld(name, requestedIndex, folderId, confirmExperimental, DEFAULT_OVERLAY_WAIT_TICKS);
    }
    public static ControlAction enterWorld(String name, Integer requestedIndex, String folderId, boolean confirmExperimental, int overlayWaitTicks) {
        int maxOverlayWait = validateOverlayWaitTicks(overlayWaitTicks);
        return withExperimentalLoadWarning(new ControlAction() {
            @Override
            public String type() {
                return "screen.enter_world";
            }

            @Override
            public String describe() {
                return "Open Singleplayer semantically and enter one exact or sole world";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return new ActionExecution() {
                    private int elapsedTicks;
                    private int overlayTicks;
                    private boolean requestedWorldList;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        Minecraft minecraft = tickContext.minecraft();
                        if (minecraft.player != null && minecraft.level != null) {
                            return ActionOutcome.success("A client world is already loaded", Map.of(
                                    "alreadyLoaded", true,
                                    "elapsedTicks", elapsedTicks + 1
                            ));
                        }
                        if (!requestedWorldList && minecraft.getOverlay() != null) {
                            overlayTicks++;
                            if (overlayTicks >= maxOverlayWait) {
                                return ActionOutcome.failure(overlayTimeoutMessage(maxOverlayWait, minecraft));
                            }
                            return null;
                        }
                        elapsedTicks++;

                        Screen current = leaveDisconnectedScreen(tickContext);
                        if (current instanceof SelectWorldScreen worldScreen) {
                            WorldSelectionList list = findChild(worldScreen, WorldSelectionList.class);
                            if (list.children().isEmpty() && elapsedTicks < 200) {
                                return null;
                            }
                            WorldSelectionList.WorldListEntry selected = folderId==null ? selectWorldOrOnly(list,name,requestedIndex) : selectFolder(list,name,requestedIndex,folderId);
                            Map<String, Object> data = new LinkedHashMap<>();
                            data.put("index", list.children().indexOf(selected));
                            data.put("name", selected.getLevelName());
                            data.put("folderId",folderId(selected));
                            data.put("openedWorldList", requestedWorldList);
                            data.put("elapsedTicks", elapsedTicks);
                            selected.joinWorld();
                            return ActionOutcome.success("Requested singleplayer world entry", data);
                        }

                        if (!requestedWorldList) {
                            Button singleplayer = findActiveButton(current, "menu.singleplayer");
                            if (singleplayer == null && canOpenWorldList(tickContext.minecraft(), current)) {
                                // Modded title screens (for example a pack menu) have no vanilla Singleplayer button.
                                tickContext.minecraft().setScreen(new SelectWorldScreen(current));
                                requestedWorldList = true;
                                return null;
                            }
                            if (singleplayer == null) {
                                return ActionOutcome.failure("Singleplayer is not available on the current screen: "
                                        + (current == null ? "none" : current.getClass().getName()));
                            }
                            singleplayer.onPress();
                            requestedWorldList = true;
                            return null;
                        }

                        if (elapsedTicks >= 200) {
                            return ActionOutcome.failure("Timed out waiting for the singleplayer world list");
                        }
                        return null;
                    }
                };
            }
        }, confirmExperimental);
    }

    private static final int EXPERIMENTAL_LOAD_WAIT_TICKS = 100;
    private static final String EXPERIMENTAL_LOAD_TITLE_KEY = "selectWorld.backupQuestion.experimental";

    /** True once the integrated server is starting or the level screen shows: the warning, if any, has already been answered or never came. */
    private static boolean levelLoadStarted(Minecraft minecraft, Screen screen) {
        if (minecraft.level != null || minecraft.player != null || minecraft.hasSingleplayerServer()) return true;
        if (screen == null) return false;
        String name = screen.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
        return name.contains("levelloading") || name.contains("receiving");
    }

    /** True for the load-time experimental-settings warning (Forge ConfirmScreen or vanilla BackupConfirmScreen) and only that one. */
    private static boolean isExperimentalLoadWarning(Screen screen) {
        return screen != null && screen.getTitle() instanceof TranslatableComponent title
                && title.getKey().equals(EXPERIMENTAL_LOAD_TITLE_KEY);
    }

    /**
     * Opening an existing world whose worldgen has an experimental lifecycle raises a warning screen. After the join is
     * requested, press its proceed button (no backup) and report experimentalConfirmed; confirm=false leaves it open.
     */
    private static ControlAction withExperimentalLoadWarning(ControlAction inner, boolean confirm) {
        return new ControlAction() {
            @Override public String type() { return inner.type(); }
            @Override public String describe() { return inner.describe(); }
            @Override public ActionExecution start(ControlContext context) throws Exception {
                ActionExecution join = inner.start(context);
                return new ActionExecution() {
                    private ActionOutcome joined;
                    private Map<String, Object> result;
                    private int ticks;
                    @Override public ActionOutcome tick(ControlContext tickContext) throws Exception {
                        if (joined == null) {
                            ActionOutcome outcome = join.tick(tickContext);
                            if (outcome == null || !outcome.success()) return outcome;
                            if (outcome.data().containsKey("alreadyLoaded")) return outcome;
                            joined = outcome;
                            result = new LinkedHashMap<>(outcome.data());
                        }
                        Screen screen = tickContext.minecraft().screen;
                        ticks++;
                        if (isExperimentalLoadWarning(screen)) {
                            if (!confirm) {
                                result.put("experimentalConfirmed", false);
                                result.put("experimentalDialogOpen", true);
                                return ActionOutcome.success("Requested exact singleplayer world; the experimental-settings warning awaits an answer", result);
                            }
                            Button proceed = findActiveButton(screen, "selectWorld.backupJoinSkipButton");
                            if (proceed == null) proceed = findActiveButton(screen, "gui.proceed");
                            if (proceed == null) return ticks < EXPERIMENTAL_LOAD_WAIT_TICKS ? null
                                    : ActionOutcome.failure("The experimental-settings load warning has no active proceed button");
                            proceed.onPress();
                            result.put("experimentalConfirmed", true);
                            return ActionOutcome.success("Requested exact singleplayer world; confirmed the experimental-settings warning", result);
                        }
                        if (ticks < EXPERIMENTAL_LOAD_WAIT_TICKS && !levelLoadStarted(tickContext.minecraft(), screen)) return null;
                        result.put("experimentalConfirmed", false);
                        return ActionOutcome.success(joined.message(), result);
                    }
                    @Override public void cancel(ControlContext c) { join.cancel(c); }
                    @Override public ActionOutcome cancellationTick(ControlContext c) throws Exception { return join.cancellationTick(c); }
                };
            }
        };
    }

    /**
     * Requests a new singleplayer world through the vanilla {@code Minecraft#createLevel} path (the one the Create World
     * screen uses). Only valid while no level is loaded. Like {@code screen.enter_world}, the action completes once the
     * creation is requested: loading a level resets CMA's controller (client logout), which would cancel an action
     * that waited across it. Wait for the world afterwards with {@code wait.world}.
     */
    public static ControlAction createWorld(WorldCreationOptions options) {
        return createWorld(options, DEFAULT_OVERLAY_WAIT_TICKS);
    }

    public static ControlAction createWorld(WorldCreationOptions options, int overlayWaitTicks) {
        int maxOverlayWait = validateOverlayWaitTicks(overlayWaitTicks);
        return new ControlAction() {
            @Override
            public String type() {
                return "screen.create_world";
            }

            @Override
            public String describe() {
                return "Create and enter singleplayer world '" + options.name() + "'";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return new ActionExecution() {
                    private int overlayTicks;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        Minecraft minecraft = tickContext.minecraft();
                        if (minecraft.getOverlay() != null) {
                            overlayTicks++;
                            if (overlayTicks >= maxOverlayWait) {
                                return ActionOutcome.failure(overlayTimeoutMessage(maxOverlayWait, minecraft));
                            }
                            return null;
                        }
                        if (minecraft.level != null || minecraft.player != null || minecraft.hasSingleplayerServer()) {
                            return ActionOutcome.failure(
                                    "World list actions require an idle menu; a world or singleplayer server is already loaded");
                        }
                        String folderId;
                        try {
                            folderId = FileUtil.findAvailableName(minecraft.getLevelSource().getBaseDir(), options.name(), "");
                        } catch (java.io.IOException exception) {
                            throw new IllegalStateException("Could not pick a save folder: " + exception.getMessage(), exception);
                        }
                        RegistryAccess.Frozen registries = RegistryAccess.BUILTIN.get();
                        long seed = WorldGenSettings.parseSeed(options.seed()).orElseGet(() -> new java.util.Random().nextLong());
                        WorldGenSettings generation = worldGenSettings(registries, options, seed);
                        GameType gameType = GameType.byName(options.gameMode());
                        LevelSettings settings = new LevelSettings(options.name(), gameType, false, Difficulty.NORMAL,
                                options.cheats(), new GameRules(), DataPackConfig.DEFAULT);
                        // Runs on the client thread after this action has completed, outside the controller tick.
                        minecraft.tell(() -> minecraft.createLevel(folderId, settings, registries, generation));
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("name", options.name());
                        data.put("folderId", folderId);
                        data.put("worldType", options.worldType());
                        data.put("gameMode", options.gameMode());
                        data.put("cheats", options.cheats());
                        data.put("generateStructures", options.generateStructures());
                        data.put("seed", seed);
                        data.put("nextStep", "wait.world");
                        return ActionOutcome.success("Requested singleplayer world creation", data);
                    }
                };
            }
        };
    }

    private static WorldGenSettings worldGenSettings(RegistryAccess registries, WorldCreationOptions options, long seed) {
        Registry<net.minecraft.world.level.biome.Biome> biomes = registries.registryOrThrow(Registry.BIOME_REGISTRY);
        Registry<StructureSet> structureSets = registries.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY);
        ChunkGenerator generator = switch (options.worldType()) {
            case "flat" -> new FlatLevelSource(structureSets, FlatLevelGeneratorSettings.getDefault(biomes, structureSets));
            case "debug" -> new DebugLevelSource(structureSets, biomes);
            case "large_biomes" -> WorldGenSettings.makeOverworld(registries, seed, NoiseGeneratorSettings.LARGE_BIOMES);
            case "amplified" -> WorldGenSettings.makeOverworld(registries, seed, NoiseGeneratorSettings.AMPLIFIED);
            default -> WorldGenSettings.makeDefaultOverworld(registries, seed);
        };
        return new WorldGenSettings(seed, options.generateStructures(), false, WorldGenSettings.withOverworld(
                registries.registryOrThrow(Registry.DIMENSION_TYPE_REGISTRY),
                DimensionType.defaultDimensions(registries, seed), generator));
    }

    public static ControlAction servers() {
        return immediate("screen.servers", "Inspect multiplayer server entries", context -> {
            JoinMultiplayerScreen screen = requireScreen(context, JoinMultiplayerScreen.class);
            ServerSelectionList list = findChild(screen, ServerSelectionList.class);
            List<Map<String, Object>> entries = new ArrayList<>();
            for (int index = 0; index < list.children().size(); index++) {
                ServerSelectionList.Entry entry = list.children().get(index);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("index", index);
                data.put("selected", list.getSelected() == entry);
                if (entry instanceof ServerSelectionList.OnlineServerEntry online) {
                    data.put("type", "saved");
                    data.put("name", online.getServerData().name);
                    data.put("address", online.getServerData().ip);
                } else if (entry instanceof ServerSelectionList.NetworkServerEntry network) {
                    data.put("type", "lan");
                    data.put("name", network.getServerData().getMotd());
                    data.put("address", network.getServerData().getAddress());
                } else {
                    data.put("type", "header");
                    data.put("name", entry.getNarration().getString());
                    data.put("address", "");
                }
                entries.add(data);
            }
            return ActionOutcome.success("Inspected multiplayer servers", Map.of(
                    "count", entries.size(),
                    "servers", entries
            ));
        });
    }

    public static ControlAction joinServer(String name, String address, Integer requestedIndex) {
        return immediate("screen.join_server", "Join an exact multiplayer server", context -> {
            boolean openedServerList = !(context.minecraft().screen instanceof JoinMultiplayerScreen);
            JoinMultiplayerScreen screen = openServerList(context);
            ServerSelectionList list = findChild(screen, ServerSelectionList.class);
            ServerSelectionList.Entry selected = selectServer(list, name, address, requestedIndex);
            Map<String, Object> data = new LinkedHashMap<>(describeServer(selected, list.children().indexOf(selected)));
            data.put("openedServerList", openedServerList);
            screen.setSelected(selected);
            screen.joinSelectedServer();
            return ActionOutcome.success("Requested exact multiplayer server", data);
        });
    }

    public static ControlAction connect(String address) {
        PrivateServerAddress target = PrivateServerAddress.parse(address);
        return immediate("screen.connect", "Connect directly to a localhost or private-network server", context -> {
            Minecraft minecraft = context.minecraft();
            if (minecraft.level != null) {
                throw new IllegalStateException("Leave the current world before connecting to another server");
            }
            Screen current = leaveDisconnectedScreen(context);
            if (!(current instanceof TitleScreen) && !(current instanceof JoinMultiplayerScreen)) {
                throw new IllegalStateException("Direct connection starts from the title, server list or disconnected screen, found "
                        + screenName(current));
            }
            ServerData serverData = new ServerData("CMA direct connection", address.trim(), false);
            ConnectScreen.startConnecting(current, minecraft, new ServerAddress(target.host(), target.port()), serverData);
            return ActionOutcome.success("Requested direct connection", Map.of(
                    "host", target.host(),
                    "port", target.port()
            ));
        });
    }

    public static ControlAction respawn() {
        return respawn(0);
    }

    /**
     * Presses Respawn once the death screen is there. A living player is a success with nothing to do (after waiting
     * up to {@code waitForDeathTicks} for a death that is about to happen); a dead player waits for the screen.
     */
    public static ControlAction respawn(int waitForDeathTicks) {
        return new ControlAction() {
            @Override
            public String type() {
                return "screen.respawn";
            }

            @Override
            public String describe() {
                return "Press the death screen respawn button and verify the player is alive";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                RespawnTracker tracker = new RespawnTracker(waitForDeathTicks);
                return new ActionExecution() {
                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        Minecraft minecraft = tickContext.minecraft();
                        boolean onDeathScreen = minecraft.screen instanceof DeathScreen;
                        boolean alive = minecraft.player != null && minecraft.level != null
                                && minecraft.player.isAlive() && !minecraft.player.isDeadOrDying();
                        boolean respawnedAlive = minecraft.player != null && minecraft.player.isAlive();
                        Button respawnButton = null;
                        if (onDeathScreen && !tracker.pressedRespawn()) {
                            DeathScreen deathScreen = (DeathScreen) minecraft.screen;
                            respawnButton = findActiveButton(deathScreen, "deathScreen.respawn");
                            if (respawnButton == null) {
                                respawnButton = findActiveButton(deathScreen, "deathScreen.spectate");
                            }
                        }
                        return switch (tracker.tick(alive, onDeathScreen, respawnButton != null, respawnedAlive)) {
                            case WAIT -> null;
                            case PRESS_RESPAWN -> {
                                respawnButton.onPress();
                                yield null;
                            }
                            case ALREADY_ALIVE -> ActionOutcome.success("The player is alive; nothing to respawn", Map.of(
                                    "alreadyAlive", true,
                                    "dimension", minecraft.player.level.dimension().location().toString(),
                                    "elapsedTicks", tracker.totalTicks()
                            ));
                            case RESPAWNED -> ActionOutcome.success("Respawned the player", Map.of(
                                    "dimension", minecraft.player.level.dimension().location().toString(),
                                    "spectator", minecraft.player.isSpectator(),
                                    "elapsedTicks", tracker.totalTicks()
                            ));
                            case NO_DEATH_SCREEN -> ActionOutcome.failure(
                                    "The player is dead but no death screen opened; found " + screenName(minecraft.screen));
                            case NO_ACTIVE_BUTTON -> ActionOutcome.failure(
                                    "The death screen respawn button never became active");
                            case RESPAWN_TIMEOUT -> ActionOutcome.failure(
                                    "Timed out waiting for the player to respawn");
                        };
                    }
                };
            }
        };
    }

    static final class RespawnTracker {
        enum Decision {
            WAIT,
            PRESS_RESPAWN,
            ALREADY_ALIVE,
            RESPAWNED,
            NO_DEATH_SCREEN,
            NO_ACTIVE_BUTTON,
            RESPAWN_TIMEOUT
        }

        private final int deathWait;
        private int totalTicks;
        private int deadTicks;
        private int deathScreenTicks;
        private int postPressTicks;
        private boolean pressedRespawn;

        RespawnTracker(int waitForDeathTicks) {
            this.deathWait = Math.max(0, Math.min(1200, waitForDeathTicks));
        }

        Decision tick(boolean alive, boolean onDeathScreen, boolean hasActiveRespawnButton, boolean respawnedAlive) {
            totalTicks++;
            if (pressedRespawn) {
                postPressTicks++;
                if (respawnedAlive && !onDeathScreen) {
                    return Decision.RESPAWNED;
                }
                return postPressTicks >= RESPAWN_TIMEOUT_TICKS ? Decision.RESPAWN_TIMEOUT : Decision.WAIT;
            }
            if (!onDeathScreen) {
                if (alive) {
                    deadTicks = 0;
                    return totalTicks > deathWait ? Decision.ALREADY_ALIVE : Decision.WAIT;
                }
                deadTicks++;
                return deadTicks >= RESPAWN_BUTTON_TIMEOUT_TICKS ? Decision.NO_DEATH_SCREEN : Decision.WAIT;
            }
            deathScreenTicks++;
            if (!hasActiveRespawnButton) {
                return deathScreenTicks >= RESPAWN_BUTTON_TIMEOUT_TICKS ? Decision.NO_ACTIVE_BUTTON : Decision.WAIT;
            }
            pressedRespawn = true;
            return Decision.PRESS_RESPAWN;
        }

        boolean pressedRespawn() {
            return pressedRespawn;
        }

        int totalTicks() {
            return totalTicks;
        }
    }

    /** Selects a creative tab by id while the creative inventory is open and lists the items it shows. */
    public static ControlAction creativeTab(String tabId, int limit) {
        return immediate("screen.creative_tab", "Select creative tab " + tabId, context -> {
            Screen current = context.minecraft().screen;
            if (!(current instanceof CreativeModeInventoryScreen screen)) {
                return ActionOutcome.failure("The creative inventory is not open; press the inventory key in creative mode first");
            }
            CreativeModeTab tab = null;
            for (CreativeModeTab candidate : CreativeModeTab.TABS) {
                if (GuiProbe.legacyTabMatches(tabId, candidate.getRecipeFolderName())) {
                    tab = candidate;
                    break;
                }
            }
            if (tab == null) {
                return ActionOutcome.failure("Unknown creative tab: " + tabId);
            }
            ((CreativeTabInvoker) screen).cma$selectTab(tab);
            if (CreativeTabInvoker.cma$selectedTab() != tab.getId()) {
                return ActionOutcome.failure("The creative inventory did not select " + tabId);
            }
            List<GuiProbe.TabItem> items = new ArrayList<>();
            for (ItemStack stack : screen.getMenu().items) {
                if (!stack.isEmpty()) {
                    ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
                    items.add(new GuiProbe.TabItem(id == null ? "unknown" : id.toString(),
                            stack.getHoverName().getString(), stack.getCount()));
                }
            }
            return ActionOutcome.success("Creative tab selected", GuiProbe.creativeTabData(
                    tabId, tab.getDisplayName().getString(), 0, items, limit));
        });
    }

    public static ControlAction close() {
        return new ControlAction() {
            @Override
            public String type() {
                return "screen.close";
            }

            @Override
            public String describe() {
                return "Close the current Minecraft screen and verify world control";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                Screen before = context.minecraft().screen;
                if (before == null) {
                    return tickContext -> ActionOutcome.success("No screen was open", Map.of("closed", false));
                }
                before.onClose();
                if (context.minecraft().screen == before) {
                    context.minecraft().setScreen(null);
                }
                return new ActionExecution() {
                    private int elapsedTicks;
                    private int parentsClosed;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        elapsedTicks++;
                        Screen current = tickContext.minecraft().screen;
                        if (current == null) {
                            return ActionOutcome.success("Closed current screen", Map.of(
                                    "closed", true,
                                    "previousScreen", before.getClass().getName(),
                                    "elapsedTicks", elapsedTicks
                            ));
                        }
                        // Screens such as JEI's recipe view or nested config screens return to their parent on
                        // close. Close that chain like repeated Escape presses, within a small bound. Never answer
                        // a confirmation dialog (for example unsaved changes) on the caller's behalf.
                        if (current != before && parentsClosed < MAX_PARENT_SCREENS_CLOSED
                                && !(current instanceof net.minecraft.client.gui.screens.ConfirmScreen)) {
                            parentsClosed++;
                            current.onClose();
                            if (tickContext.minecraft().screen == current) {
                                tickContext.minecraft().setScreen(null);
                            }
                            return null;
                        }
                        if (elapsedTicks >= 10) {
                            return ActionOutcome.failure("Current screen did not close; still open: "
                                    + current.getClass().getName());
                        }
                        return null;
                    }
                };
            }
        };
    }

    private static String folderId(WorldSelectionList.WorldListEntry entry) {
        return ((com.hoyin1600p.cma.mixin.WorldListEntryAccessor)(Object)entry).cma$summary().getLevelId();
    }
    private static WorldSelectionList.WorldListEntry selectFolder(WorldSelectionList list,String name,Integer index,String folder) {
        if (folder.isBlank() || name!=null && !name.isBlank() || index!=null) throw new IllegalArgumentException("Specify folderId alone, not a display name or index");
        var matches=list.children().stream().filter(entry -> folderId(entry).equals(folder)).toList();
        if(matches.size()!=1) throw new IllegalArgumentException("Expected one exact world folderId, found "+matches.size());
        return matches.get(0);
    }

    private static WorldSelectionList.WorldListEntry selectWorld(
            WorldSelectionList list,
            String name,
            Integer requestedIndex
    ) {
        if (requestedIndex != null) {
            if (requestedIndex < 0 || requestedIndex >= list.children().size()) {
                throw new IllegalArgumentException("World index is outside the current list: " + requestedIndex);
            }
            return list.children().get(requestedIndex);
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("World name or index is required");
        }
        List<WorldSelectionList.WorldListEntry> matches = list.children().stream()
                .filter(entry -> entry.getLevelName().equalsIgnoreCase(name))
                .toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException("Expected one exact world named '" + name + "', found " + matches.size());
        }
        return matches.get(0);
    }

    private static WorldSelectionList.WorldListEntry selectWorldOrOnly(
            WorldSelectionList list,
            String name,
            Integer requestedIndex
    ) {
        if ((name == null || name.isBlank()) && requestedIndex == null) {
            if (list.children().size() != 1) {
                throw new IllegalArgumentException("World name or index is required when the list contains "
                        + list.children().size() + " entries");
            }
            return list.children().get(0);
        }
        return selectWorld(list, name, requestedIndex);
    }

    private static Button findActiveButton(Screen screen, String translationKey) {
        if (screen == null) {
            return null;
        }
        String expected = new TranslatableComponent(translationKey).getString();
        return screen.children().stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(button -> button.visible && button.active && WidgetLabels.text(button.getMessage()).equals(expected))
                .findFirst()
                .orElse(null);
    }

    private static ServerSelectionList.Entry selectServer(
            ServerSelectionList list,
            String name,
            String address,
            Integer requestedIndex
    ) {
        if (requestedIndex != null) {
            if (requestedIndex < 0 || requestedIndex >= list.children().size()) {
                throw new IllegalArgumentException("Server index is outside the current list: " + requestedIndex);
            }
            ServerSelectionList.Entry entry = list.children().get(requestedIndex);
            if (entry instanceof ServerSelectionList.LANHeader) {
                throw new IllegalArgumentException("The selected index is a LAN header, not a server");
            }
            return entry;
        }
        List<ServerSelectionList.Entry> matches = list.children().stream().filter(entry -> {
            if (entry instanceof ServerSelectionList.OnlineServerEntry online) {
                boolean nameMatches = name != null && !name.isBlank() && online.getServerData().name.equalsIgnoreCase(name);
                boolean addressMatches = address != null && !address.isBlank() && online.getServerData().ip.equalsIgnoreCase(address);
                return nameMatches || addressMatches;
            }
            if (entry instanceof ServerSelectionList.NetworkServerEntry network) {
                boolean nameMatches = name != null && !name.isBlank() && network.getServerData().getMotd().equalsIgnoreCase(name);
                boolean addressMatches = address != null && !address.isBlank() && network.getServerData().getAddress().equalsIgnoreCase(address);
                return nameMatches || addressMatches;
            }
            return false;
        }).toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException("Expected one exact matching server, found " + matches.size());
        }
        return matches.get(0);
    }

    private static Map<String, Object> describeServer(ServerSelectionList.Entry entry, int index) {
        if (entry instanceof ServerSelectionList.OnlineServerEntry online) {
            return Map.of("index", index, "type", "saved", "name", online.getServerData().name,
                    "address", online.getServerData().ip);
        }
        if (entry instanceof ServerSelectionList.NetworkServerEntry network) {
            return Map.of("index", index, "type", "lan", "name", network.getServerData().getMotd(),
                    "address", network.getServerData().getAddress());
        }
        return Map.of("index", index, "type", "unknown", "name", "", "address", "");
    }

    private static Screen leaveDisconnectedScreen(ControlContext context) {
        Minecraft minecraft = context.minecraft();
        if (minecraft.level == null
                && (minecraft.screen instanceof DisconnectedScreen || minecraft.screen instanceof ModMismatchDisconnectedScreen)) {
            minecraft.setScreen(new TitleScreen());
        }
        return minecraft.screen;
    }

    private static JoinMultiplayerScreen openServerList(ControlContext context) {
        Screen current = leaveDisconnectedScreen(context);
        if (current instanceof JoinMultiplayerScreen serverList) {
            return serverList;
        }
        if (!(current instanceof TitleScreen)) {
            return requireScreen(context, JoinMultiplayerScreen.class);
        }
        Button multiplayer = findActiveButton(current, "menu.multiplayer");
        if (multiplayer == null) {
            throw new IllegalStateException("Multiplayer is not available on the title screen");
        }
        multiplayer.onPress();
        Screen opened = context.minecraft().screen;
        if (opened instanceof JoinMultiplayerScreen serverList) {
            return serverList;
        }
        throw new IllegalStateException("Multiplayer opened " + screenName(opened)
                + " instead of the server list; acknowledge it once before automating joins");
    }

    private static String screenName(Screen screen) {
        return screen == null ? "none" : screen.getClass().getName();
    }

    private static <T extends Screen> T requireScreen(ControlContext context, Class<T> type) {
        Screen current = context.minecraft().screen;
        if (!type.isInstance(current)) {
            throw new IllegalStateException("Expected " + type.getSimpleName() + ", found "
                    + (current == null ? "none" : current.getClass().getName()));
        }
        return type.cast(current);
    }

    private static <T extends GuiEventListener> T findChild(Screen screen, Class<T> type) {
        return screen.children().stream()
                .filter(type::isInstance)
                .map(type::cast)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Unable to find " + type.getSimpleName()));
    }

    /**
     * The world list may replace a menu screen (vanilla or modded title screen), never a loading, connecting or
     * resource-reload screen that is part of entering or leaving a world.
     */
    private static boolean canOpenWorldList(Minecraft minecraft, Screen current) {
        return minecraft.level == null && minecraft.getOverlay() == null
                && !(current instanceof ConnectScreen)
                && !(current instanceof net.minecraft.client.gui.screens.ProgressScreen)
                && !(current instanceof net.minecraft.client.gui.screens.GenericDirtMessageScreen)
                && !(current instanceof net.minecraft.client.gui.screens.LevelLoadingScreen)
                && !(current instanceof net.minecraft.client.gui.screens.ReceivingLevelScreen);
    }

    @FunctionalInterface
    private interface WorldListOperation {
        ActionOutcome run(SelectWorldScreen screen);
    }

    /**
     * Runs an operation on the singleplayer world list. With no level loaded and another screen open (for example a
     * modded title screen), the vanilla list is opened first and the operation runs once it has been created.
     */
    private static ControlAction onWorldList(String type, String description, WorldListOperation operation) {
        return onWorldList(type, description, DEFAULT_OVERLAY_WAIT_TICKS, operation);
    }

    private static ControlAction onWorldList(String type, String description, int overlayWaitTicks, WorldListOperation operation) {
        return new ControlAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return description;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return new ActionExecution() {
                    private int elapsedTicks;
                    private int overlayTicks;
                    private boolean opened;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        Minecraft minecraft = tickContext.minecraft();
                        if (!opened && minecraft.getOverlay() != null) {
                            overlayTicks++;
                            if (overlayTicks >= overlayWaitTicks) {
                                return ActionOutcome.failure(overlayTimeoutMessage(overlayWaitTicks, minecraft));
                            }
                            return null;
                        }
                        if (!opened && (minecraft.level != null || minecraft.player != null || minecraft.hasSingleplayerServer())) {
                            return ActionOutcome.failure(
                                    "World list actions require an idle menu; a world or singleplayer server is already loaded");
                        }
                        elapsedTicks++;
                        Screen current = leaveDisconnectedScreen(tickContext);
                        if (current instanceof SelectWorldScreen screen) {
                            WorldSelectionList list = findChild(screen, WorldSelectionList.class);
                            if (opened && list.children().isEmpty() && elapsedTicks < 100) {
                                return null;
                            }
                            return operation.run(screen);
                        }
                        if (!opened && canOpenWorldList(minecraft, current)) {
                            minecraft.setScreen(new SelectWorldScreen(current));
                            opened = true;
                            return null;
                        }
                        if (opened && elapsedTicks < 100) {
                            return null;
                        }
                        return operation.run(requireScreen(tickContext, SelectWorldScreen.class));
                    }
                };
            }
        };
    }

    private static ControlAction immediate(String type, String description, Operation operation) {
        return new ControlAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return description;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> operation.run(tickContext);
            }
        };
    }

    @FunctionalInterface
    private interface Operation {
        ActionOutcome run(ControlContext context);
    }
}

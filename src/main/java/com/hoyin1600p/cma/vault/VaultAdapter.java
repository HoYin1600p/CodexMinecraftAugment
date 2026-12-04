package com.hoyin1600p.cma.vault;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Dependency-optional adapter for Vault Hunters ({@code the_vault}), which is all-rights-reserved and therefore never a
 * compile dependency. Every class, static key field and method is resolved lazily, once, by an exact name from the
 * fixed allowlist below; callers only reach the fixed operations of {@link VaultSnapshots}, {@link VaultServerOps} and
 * {@link VaultClockHold}, never a generic reflection capability. A missing core member leaves the whole adapter
 * {@code unavailable} with a reason; a missing optional member removes only its capability.
 *
 * <p>Vault classes are not obfuscated, so they are named plainly. Vanilla members are never reached reflectively:
 * returned vanilla objects are cast to their compiled types.
 */
public final class VaultAdapter {
    static final String MOD_ID = "the_vault";
    static final String VAULT_PACKAGE = "iskallia.vault";
    static final String ISPAWNER_PACKAGE = "iskallia.ispawner";

    /** Objective key fields read or written; any other static field stays unreachable. */
    static final List<String> OBJECTIVE_KEYS = List.of("COUNT", "TARGET", "BASE_TARGET", "COMPLETED_PLAYERS",
            "BOSS_DEAD", "PROGRESS", "GOALS", "CAKE_POS", "PENDING_CAKE_REGION_X", "PENDING_CAKE_REGION_Z", "TILES", "TASK");
    /** Scavenger and elixir goal key fields. */
    static final List<String> GOAL_KEYS = List.of("CURRENT", "TOTAL", "TARGET");

    public static final String CLIENT_STATE = "client_state";
    public static final String CAKE_PENDING_REGION = "cake_pending_region";
    public static final String STATS = "stats";
    public static final String MODIFIER_REGISTRY = "modifier_registry";
    public static final String SERVER_VAULTS = "server_vaults";
    public static final String SERVER_MODIFIERS = "server_modifiers";
    public static final String SERVER_EXIT = "server_exit";
    public static final String SERVER_ROOM_ID = "server_room_id";
    public static final String SERVER_TEMPLATE_CACHE = "server_template_cache";
    public static final String CHEST_DETAILS = "chest_details";
    public static final String PYLON_DETAILS = "pylon_details";
    public static final String ISPAWNER_DETAILS = "ispawner_details";
    public static final String BINGO_BOARD = "bingo_board";

    private static final class Production {
        private static final VaultAdapter INSTANCE = new VaultAdapter(VAULT_PACKAGE, ISPAWNER_PACKAGE,
                VaultAdapter::vaultModLoaded, VaultAdapter.class.getClassLoader());
    }

    private final String vaultPackage;
    private final String ispawnerPackage;
    private final BooleanSupplier modLoaded;
    private final ClassLoader loader;
    private volatile Bindings bindings;

    private final ClassValue<Map<String, Object>> objectiveKeys = new ClassValue<>() {
        @Override
        protected Map<String, Object> computeValue(Class<?> type) {
            return staticKeys(type, OBJECTIVE_KEYS);
        }
    };
    private final ClassValue<Map<String, Object>> goalKeys = new ClassValue<>() {
        @Override
        protected Map<String, Object> computeValue(Class<?> type) {
            return staticKeys(type, GOAL_KEYS);
        }
    };

    VaultAdapter(String vaultPackage, String ispawnerPackage, BooleanSupplier modLoaded, ClassLoader loader) {
        this.vaultPackage = vaultPackage;
        this.ispawnerPackage = ispawnerPackage;
        this.modLoaded = modLoaded;
        this.loader = loader;
    }

    public static VaultAdapter get() {
        return Production.INSTANCE;
    }

    private static boolean vaultModLoaded() {
        ModList list = ModList.get();
        return list != null && list.isLoaded(MOD_ID);
    }

    /** The installed Vault Hunters version string, or {@code null}. */
    public static String modVersion() {
        ModList list = ModList.get();
        if (list == null) {
            return null;
        }
        return list.getModContainerById(MOD_ID).map(container -> container.getModInfo().getVersion().toString())
                .orElse(null);
    }

    // ---------------------------------------------------------------- status

    public boolean available() {
        return bindings().core != null;
    }

    public String unavailableReason() {
        return bindings().failure;
    }

    public boolean has(String capability) {
        return bindings().capabilities.contains(capability);
    }

    public List<String> capabilities() {
        return List.copyOf(bindings().capabilities);
    }

    public Map<String, String> missingCapabilities() {
        return Collections.unmodifiableMap(bindings().missing);
    }

    Core core() {
        Core core = bindings().core;
        if (core == null) {
            throw new VaultUnavailableException(bindings().failure);
        }
        return core;
    }

    Optionals optionals() {
        core();
        return bindings().optionals;
    }

    private Bindings bindings() {
        Bindings current = bindings;
        if (current == null) {
            synchronized (this) {
                current = bindings;
                if (current == null) {
                    current = bind();
                    bindings = current;
                }
            }
        }
        return current;
    }

    private Bindings bind() {
        boolean loaded;
        try {
            loaded = modLoaded.getAsBoolean();
        } catch (RuntimeException | LinkageError exception) {
            loaded = false;
        }
        if (!loaded) {
            return Bindings.failed("the_vault is not installed");
        }
        Core core;
        try {
            core = new Core(new Lookup(vaultPackage));
        } catch (Missing missing) {
            return Bindings.failed("incompatible Vault Hunters API: " + missing.getMessage());
        } catch (RuntimeException | LinkageError exception) {
            return Bindings.failed("Vault Hunters API lookup failed: " + exception.getClass().getSimpleName());
        }
        Lookup lookup = new Lookup(vaultPackage);
        Map<String, String> missing = new LinkedHashMap<>();
        List<String> capabilities = new ArrayList<>();
        capabilities.add(CLIENT_STATE);
        Optionals optionals = new Optionals();
        optionals.pendingCakeRegion = optional(missing, capabilities, CAKE_PENDING_REGION,
                () -> new PendingCake(lookup));
        optionals.stats = optional(missing, capabilities, STATS, () -> new Stats(lookup));
        optionals.registry = optional(missing, capabilities, MODIFIER_REGISTRY, () -> new Registry(lookup));
        optionals.server = optional(missing, capabilities, SERVER_VAULTS, () -> new Server(lookup, core));
        if (optionals.server != null && optionals.registry != null) {
            optionals.modifierWrite = optional(missing, capabilities, SERVER_MODIFIERS,
                    () -> new ModifierWrite(lookup, core, optionals.registry));
        } else {
            missing.put(SERVER_MODIFIERS, "requires server_vaults and modifier_registry");
        }
        if (optionals.server != null && optionals.stats != null) {
            optionals.exit = optional(missing, capabilities, SERVER_EXIT, () -> new Exit(lookup, core));
        } else {
            missing.put(SERVER_EXIT, "requires server_vaults and stats");
        }
        if (optionals.server != null) {
            optionals.room = optional(missing, capabilities, SERVER_ROOM_ID, () -> new Room(lookup, core));
            optionals.templateCache = optional(missing, capabilities, SERVER_TEMPLATE_CACHE,
                    () -> lookup.method(core.gridGenerator, "getTemplateCacheDebugSnapshot"));
        } else {
            missing.put(SERVER_ROOM_ID, "requires server_vaults");
            missing.put(SERVER_TEMPLATE_CACHE, "requires server_vaults");
        }
        optionals.bingoBoard = optional(missing, capabilities, BINGO_BOARD, () -> new BingoBoard(lookup));
        optionals.chest = optional(missing, capabilities, CHEST_DETAILS, () -> new Chest(lookup));
        optionals.pylon = optional(missing, capabilities, PYLON_DETAILS, () -> {
            Class<?> pylon = lookup.cls("block.entity.PylonTileEntity");
            return new Pylon(pylon, lookup.method(pylon, "isConsumed"));
        });
        optionals.ispawner = optional(missing, capabilities, ISPAWNER_DETAILS,
                () -> new ISpawner(new Lookup(ispawnerPackage)));
        return new Bindings(core, optionals, List.copyOf(capabilities), missing, null);
    }

    private static <T> T optional(Map<String, String> missing, List<String> capabilities, String capability,
                                  Binder<T> binder) {
        try {
            T value = binder.bind();
            capabilities.add(capability);
            return value;
        } catch (Missing absent) {
            missing.put(capability, absent.getMessage());
        } catch (RuntimeException | LinkageError exception) {
            missing.put(capability, "lookup failed: " + exception.getClass().getSimpleName());
        }
        return null;
    }

    @FunctionalInterface
    private interface Binder<T> {
        T bind() throws Missing;
    }

    // ------------------------------------------------------- data-object access

    Object get(Object data, Object key) {
        return call(core().get, data, key);
    }

    boolean has(Object data, Object key) {
        return Boolean.TRUE.equals(call(core().has, data, key));
    }

    /** The value when present, else {@code null}. */
    Object value(Object data, Object key) {
        return data != null && key != null && has(data, key) ? get(data, key) : null;
    }

    Integer integer(Object data, Object key) {
        return value(data, key) instanceof Integer number ? number : null;
    }

    void set(Object data, Object key, Object value) {
        call(core().set, data, key, value);
    }

    /** Sets a {@code Void} flag key: present means true. */
    void flag(Object data, Object key) {
        call(core().setFlag, data, key);
    }

    void remove(Object data, Object key) {
        call(core().remove, data, key);
    }

    /** The {@code getKey().getId()} of a supplier-keyed Vault object as a string, or its simple class name. */
    String typeId(Object keyed) {
        Core core = core();
        if (keyed != null && core.supplierKeyed.isInstance(keyed)) {
            Object key = call(core.getKey, keyed);
            if (key != null) {
                Object id = call(core.getId, key);
                if (id != null) {
                    return id.toString();
                }
            }
        }
        return keyed == null ? null : keyed.getClass().getSimpleName();
    }

    /** Allowlisted static key fields declared (or inherited) by an objective class. */
    Map<String, Object> objectiveKeys(Object objective) {
        return objectiveKeys.get(objective.getClass());
    }

    Map<String, Object> goalKeys(Object goal) {
        return goalKeys.get(goal.getClass());
    }

    private Map<String, Object> staticKeys(Class<?> type, List<String> names) {
        Map<String, Object> keys = new LinkedHashMap<>();
        Class<?> keyType = core().genericFieldKey;
        for (String name : names) {
            try {
                Field field = type.getField(name);
                if (Modifier.isStatic(field.getModifiers())) {
                    Object value = field.get(null);
                    if (keyType.isInstance(value)) {
                        keys.put(name, value);
                    }
                }
            } catch (NoSuchFieldException | IllegalAccessException | RuntimeException | LinkageError ignored) {
                // Absent in this build or not a data key: that objective simply lacks the value.
            }
        }
        return Collections.unmodifiableMap(keys);
    }

    /** The live client vault; replaced on unload, so never cache it. Read on the client thread only. */
    Object clientVault() {
        try {
            return core().active.get(null);
        } catch (IllegalAccessException exception) {
            throw new VaultCallException("ClientVaults.ACTIVE is not readable");
        }
    }

    /** {@code ClientVaults.getActive()} semantics: a vault exists when its LISTENERS key is present. */
    boolean isActive(Object vault) {
        return vault != null && has(vault, core().listenersKey);
    }

    static Object call(Method method, Object target, Object... arguments) {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            throw new VaultCallException(method.getDeclaringClass().getSimpleName() + "." + method.getName()
                    + " failed: " + cause.getClass().getSimpleName()
                    + (cause.getMessage() == null ? "" : ": " + cause.getMessage()));
        } catch (IllegalAccessException | IllegalArgumentException exception) {
            throw new VaultCallException(method.getDeclaringClass().getSimpleName() + "." + method.getName()
                    + " is not callable: " + exception.getClass().getSimpleName());
        }
    }

    static Optional<?> optional(Object value) {
        return value instanceof Optional<?> optional ? optional : Optional.empty();
    }

    // -------------------------------------------------------------- bindings

    private record Bindings(Core core, Optionals optionals, List<String> capabilities, Map<String, String> missing,
                            String failure) {
        static Bindings failed(String reason) {
            return new Bindings(null, new Optionals(), List.of(), Map.of(), reason);
        }
    }

    static final class Optionals {
        PendingCake pendingCakeRegion;
        Stats stats;
        Registry registry;
        Server server;
        ModifierWrite modifierWrite;
        Exit exit;
        BingoBoard bingoBoard;
        Room room;
        Method templateCache;
        Chest chest;
        Pylon pylon;
        ISpawner ispawner;
    }

    /** Members every feature needs. Any absence makes the adapter unavailable. */
    static final class Core {
        final Class<?> genericFieldKey;
        final Method has;
        final Method get;
        final Method set;
        final Method setFlag;
        final Method remove;
        final Class<?> supplierKeyed;
        final Method getKey;
        final Method getId;
        final Field active;
        final Class<?> vault;
        final Object idKey;
        final Object levelKey;
        final Object clockKey;
        final Object worldKey;
        final Object finishedKey;
        final Object listenersKey;
        final Object objectivesKey;
        final Object modifiersKey;
        final Object statsKey;
        final Method levelValue;
        final Object globalTime;
        final Object logicalTime;
        final Object displayTime;
        final Object paused;
        final Object visible;
        final Object infinite;
        final Class<?> tickTimer;
        final Class<?> tickStopwatch;
        final Object stopwatchLimit;
        final Method modifierEntries;
        final Object entryModifier;
        final Object entryContext;
        final Object entryDisplay;
        final Object entryConsumed;
        final Object contextTicksLeft;
        final Method contextSetExpired;
        final Object objectiveList;
        final Object objectiveId;
        final Object objectiveChildren;
        final Object facing;
        final Object theme;
        final Object portalLogic;
        final Object generator;
        final Class<?> gridGenerator;
        final Object cellX;
        final Object cellZ;
        final Class<?> classicPortalLogic;
        final Method portalStart;
        final Method playerStartPos;
        final Method listenerById;
        final Method listenersOfType;
        final Class<?> runner;
        final Class<?> listener;
        final Method listenerId;

        Core(Lookup lookup) throws Missing {
            genericFieldKey = lookup.cls("core.data.key.GenericFieldKey");
            Class<?> dataObject = lookup.cls("core.data.IDataObject");
            has = lookup.method(dataObject, "has", genericFieldKey);
            get = lookup.method(dataObject, "get", genericFieldKey);
            set = lookup.method(dataObject, "set", genericFieldKey, Object.class);
            setFlag = lookup.method(dataObject, "set", genericFieldKey);
            remove = lookup.method(dataObject, "remove", genericFieldKey);
            supplierKeyed = lookup.cls("core.data.key.registry.ISupplierKey");
            getKey = lookup.method(supplierKeyed, "getKey");
            getId = lookup.method(lookup.cls("core.data.key.VersionedKey"), "getId");
            Class<?> clientVaults = lookup.cls("core.vault.ClientVaults");
            active = lookup.staticField(clientVaults, "ACTIVE");
            vault = lookup.cls("core.vault.Vault");
            idKey = lookup.key(vault, "ID", genericFieldKey);
            levelKey = lookup.key(vault, "LEVEL", genericFieldKey);
            clockKey = lookup.key(vault, "CLOCK", genericFieldKey);
            worldKey = lookup.key(vault, "WORLD", genericFieldKey);
            finishedKey = lookup.key(vault, "FINISHED", genericFieldKey);
            listenersKey = lookup.key(vault, "LISTENERS", genericFieldKey);
            objectivesKey = lookup.key(vault, "OBJECTIVES", genericFieldKey);
            modifiersKey = lookup.key(vault, "MODIFIERS", genericFieldKey);
            statsKey = lookup.key(vault, "STATS", genericFieldKey);
            levelValue = lookup.method(lookup.cls("core.vault.VaultLevel"), "get");
            Class<?> tickClock = lookup.cls("core.vault.time.TickClock");
            globalTime = lookup.key(tickClock, "GLOBAL_TIME", genericFieldKey);
            logicalTime = lookup.key(tickClock, "LOGICAL_TIME", genericFieldKey);
            displayTime = lookup.key(tickClock, "DISPLAY_TIME", genericFieldKey);
            paused = lookup.key(tickClock, "PAUSED", genericFieldKey);
            visible = lookup.key(tickClock, "VISIBLE", genericFieldKey);
            infinite = lookup.key(tickClock, "INFINITE", genericFieldKey);
            tickTimer = lookup.cls("core.vault.time.TickTimer");
            tickStopwatch = lookup.cls("core.vault.time.TickStopwatch");
            stopwatchLimit = lookup.key(tickStopwatch, "LIMIT", genericFieldKey);
            Class<?> modifiers = lookup.cls("core.vault.Modifiers");
            modifierEntries = lookup.method(modifiers, "getEntries");
            Class<?> entry = lookup.cls("core.vault.Modifiers$Entry");
            entryModifier = lookup.key(entry, "MODIFIER", genericFieldKey);
            entryContext = lookup.key(entry, "CONTEXT", genericFieldKey);
            entryDisplay = lookup.key(entry, "DISPLAY", genericFieldKey);
            entryConsumed = lookup.key(entry, "CONSUMED", genericFieldKey);
            Class<?> context = lookup.cls("core.vault.modifier.spi.ModifierContext");
            contextTicksLeft = lookup.key(context, "TICKS_LEFT", genericFieldKey);
            Method setExpiredMethod = null;
            try {
                setExpiredMethod = lookup.method(context, "setExpired");
            } catch (Missing ignored) {
                // Vault Hunters 22.0.1+ removed ModifierContext.setExpired(); hasExpired() checks TICKS_LEFT <= 0.
            }
            contextSetExpired = setExpiredMethod;
            objectiveList = lookup.key(lookup.cls("core.vault.objective.Objectives"), "LIST", genericFieldKey);
            Class<?> objective = lookup.cls("core.vault.objective.Objective");
            objectiveId = lookup.key(objective, "ID", genericFieldKey);
            objectiveChildren = lookup.key(objective, "CHILDREN", genericFieldKey);
            Class<?> worldManager = lookup.cls("core.vault.WorldManager");
            facing = lookup.key(worldManager, "FACING", genericFieldKey);
            theme = lookup.key(worldManager, "THEME", genericFieldKey);
            portalLogic = lookup.key(worldManager, "PORTAL_LOGIC", genericFieldKey);
            generator = lookup.key(worldManager, "GENERATOR", genericFieldKey);
            gridGenerator = lookup.cls("core.world.generator.GridGenerator");
            cellX = lookup.key(gridGenerator, "CELL_X", genericFieldKey);
            cellZ = lookup.key(gridGenerator, "CELL_Z", genericFieldKey);
            classicPortalLogic = lookup.cls("core.vault.ClassicPortalLogic");
            portalStart = lookup.method(classicPortalLogic, "getStart");
            playerStartPos = lookup.method(classicPortalLogic, "getPlayerStartPos", vault);
            Class<?> listeners = lookup.cls("core.vault.player.Listeners");
            listenerById = lookup.method(listeners, "get", UUID.class);
            listenersOfType = lookup.method(listeners, "getAll", Class.class);
            runner = lookup.cls("core.vault.player.Runner");
            listener = lookup.cls("core.vault.player.Listener");
            listenerId = lookup.method(listener, "getId");
        }
    }

    /** W and R only: the queued next cake region while its room generates. */
    static final class PendingCake {
        final Class<?> cakeObjective;
        final Object pendingX;
        final Object pendingZ;

        PendingCake(Lookup lookup) throws Missing {
            cakeObjective = lookup.cls("core.vault.objective.CakeObjective");
            Class<?> keyType = lookup.cls("core.data.key.GenericFieldKey");
            pendingX = lookup.key(cakeObjective, "PENDING_CAKE_REGION_X", keyType);
            pendingZ = lookup.key(cakeObjective, "PENDING_CAKE_REGION_Z", keyType);
        }
    }

    static final class Stats {
        final Method collectorByPlayer;
        final Object liveStats;
        final Object roomsDiscovered;
        final Object completion;
        final Class<?> chestCountConsumer;
        final Method forEachChestCount;
        final Method forEachMobKill;

        Stats(Lookup lookup) throws Missing {
            Class<?> keyType = lookup.cls("core.data.key.GenericFieldKey");
            collectorByPlayer = lookup.method(lookup.cls("core.vault.stat.StatsCollector"), "get", UUID.class);
            Class<?> collector = lookup.cls("core.vault.stat.StatCollector");
            liveStats = lookup.key(collector, "LIVE_STATS", keyType);
            roomsDiscovered = lookup.key(collector, "ROOMS_DISCOVERED", keyType);
            completion = lookup.key(collector, "COMPLETION", keyType);
            Class<?> summary = lookup.cls("core.vault.stat.LiveStatSummary");
            chestCountConsumer = lookup.cls("core.vault.stat.LiveStatSummary$ChestCountConsumer");
            if (!chestCountConsumer.isInterface()) {
                throw new Missing("LiveStatSummary.ChestCountConsumer is not an interface");
            }
            forEachChestCount = lookup.method(summary, "forEachChestCount", boolean.class, chestCountConsumer);
            forEachMobKill = lookup.method(summary, "forEachMobKill", java.util.function.BiConsumer.class);
        }
    }

    static final class Registry {
        final Method byId;
        final Method all;
        final Class<?> vaultModifier;
        final Method modifierId;

        Registry(Lookup lookup) throws Missing {
            Class<?> registry = lookup.cls("core.vault.modifier.registry.VaultModifierRegistry");
            byId = lookup.staticMethod(registry, "get", ResourceLocation.class);
            all = lookup.staticMethod(registry, "getAll");
            vaultModifier = lookup.cls("core.vault.modifier.spi.VaultModifier");
            modifierId = lookup.method(vaultModifier, "getId");
        }
    }

    static final class Server {
        final Method vaultById;
        final Method worldOf;
        final Object seed;

        Server(Lookup lookup, Core core) throws Missing {
            Class<?> serverVaults = lookup.cls("world.data.ServerVaults");
            vaultById = lookup.staticMethod(serverVaults, "get", UUID.class);
            worldOf = lookup.staticMethod(serverVaults, "getWorld", core.vault);
            seed = lookup.key(core.vault, "SEED", core.genericFieldKey);
        }
    }

    static final class ModifierWrite {
        final Method addModifier;
        final Method randomOfInternal;

        ModifierWrite(Lookup lookup, Core core, Registry registry) throws Missing {
            Class<?> randomSource = lookup.cls("core.random.RandomSource");
            addModifier = lookup.method(lookup.cls("core.vault.Modifiers"), "addModifier",
                    registry.vaultModifier, int.class, boolean.class, randomSource);
            randomOfInternal = lookup.staticMethod(lookup.cls("core.random.JavaRandom"), "ofInternal", long.class);
            if (!randomSource.isAssignableFrom(randomOfInternal.getReturnType())) {
                throw new Missing("JavaRandom.ofInternal does not return a RandomSource");
            }
        }
    }

    static final class Exit {
        final Class<?> completion;
        final Method removeListener;

        Exit(Lookup lookup, Core core) throws Missing {
            completion = lookup.cls("core.vault.player.Completion");
            if (!completion.isEnum()) {
                throw new Missing("Completion is not an enum");
            }
            Class<?> virtualWorld = lookup.cls("core.world.storage.VirtualWorld");
            removeListener = lookup.method(lookup.cls("core.vault.player.Listeners"), "remove",
                    virtualWorld, core.vault, core.listener);
        }
    }

    /**
     * The bingo board's settled squares, settled lines and line rewards. They are private fields of {@code BingoTask}, bound by
     * exact name because the board has no public way to settle a square.
     */
    static final class BingoBoard {
        final Class<?> bingoTask;
        final Field settledSquares;
        final Field settledLines;
        final Field rewards;
        final Method child;
        final Method detach;

        BingoBoard(Lookup lookup) throws Missing {
            bingoTask = lookup.cls("task.BingoTask");
            settledSquares = lookup.privateField(bingoTask, "settledTasks", boolean[].class);
            settledLines = lookup.privateField(bingoTask, "settledBingos", boolean[].class);
            rewards = lookup.privateField(bingoTask, "rewards", List.class);
            child = lookup.method(bingoTask, "getChild", int.class);
            detach = lookup.method(lookup.cls("task.Task"), "onDetach");
        }
    }

    static final class Room {
        final Method resolveRoomTemplateId;
        final Method regionOf;
        final Object layout;

        Room(Lookup lookup, Core core) throws Missing {
            Class<?> regionPos = lookup.cls("core.util.RegionPos");
            Class<?> gridLayout = lookup.cls("core.world.generator.layout.VaultGridLayout");
            resolveRoomTemplateId = lookup.staticMethod(lookup.cls("core.vault.VaultUtils"), "resolveRoomTemplateId",
                    core.vault, gridLayout, regionPos);
            regionOf = lookup.staticMethod(regionPos, "of", int.class, int.class, int.class, int.class);
            layout = lookup.key(core.gridGenerator, "LAYOUT", core.genericFieldKey);
        }

        Class<?> layoutType() {
            return resolveRoomTemplateId.getParameterTypes()[1];
        }
    }

    static final class Chest {
        final Class<?> type;
        final Method isGenerated;
        final Method getRarity;
        final Method isHidden;

        Chest(Lookup lookup) throws Missing {
            type = lookup.cls("block.entity.VaultChestTileEntity");
            isGenerated = lookup.method(type, "isGenerated");
            getRarity = lookup.method(type, "getRarity");
            isHidden = lookup.method(type, "isHidden");
        }
    }

    record Pylon(Class<?> type, Method isConsumed) {
    }

    static final class ISpawner {
        final Class<?> type;
        final Field inventory;
        final Field manager;
        final Field settings;
        final Method playerRadius;
        final Method mode;

        ISpawner(Lookup lookup) throws Missing {
            type = lookup.cls("block.entity.SpawnerBlockEntity");
            inventory = lookup.instanceField(type, "inventory");
            manager = lookup.instanceField(type, "manager");
            settings = lookup.instanceField(manager.getType(), "settings");
            playerRadius = lookup.method(settings.getType(), "getPlayerRadius");
            mode = lookup.method(settings.getType(), "getMode");
        }
    }

    /** Exact-name resolution under one package; every miss is a {@link Missing} with a reason. */
    final class Lookup {
        private final String prefix;

        Lookup(String prefix) {
            this.prefix = prefix;
        }

        Class<?> cls(String relative) throws Missing {
            String name = prefix + "." + relative;
            try {
                return Class.forName(name, false, loader);
            } catch (ClassNotFoundException | LinkageError exception) {
                throw new Missing("class " + name + " not found");
            }
        }

        Object key(Class<?> owner, String name, Class<?> keyType) throws Missing {
            Field field = staticField(owner, name);
            try {
                Object value = field.get(null);
                if (!keyType.isInstance(value)) {
                    throw new Missing(owner.getSimpleName() + "." + name + " is not a data key");
                }
                return value;
            } catch (IllegalAccessException exception) {
                throw new Missing(owner.getSimpleName() + "." + name + " is not readable");
            }
        }

        Field staticField(Class<?> owner, String name) throws Missing {
            try {
                Field field = owner.getField(name);
                if (!Modifier.isStatic(field.getModifiers())) {
                    throw new Missing(owner.getSimpleName() + "." + name + " is not static");
                }
                return field;
            } catch (NoSuchFieldException exception) {
                throw new Missing(owner.getSimpleName() + "." + name + " not found");
            }
        }

        Field instanceField(Class<?> owner, String name) throws Missing {
            try {
                Field field = owner.getField(name);
                if (Modifier.isStatic(field.getModifiers())) {
                    throw new Missing(owner.getSimpleName() + "." + name + " is static");
                }
                return field;
            } catch (NoSuchFieldException exception) {
                throw new Missing(owner.getSimpleName() + "." + name + " not found");
            }
        }

        /** A private instance field declared by {@code owner} with exactly this type, made accessible. */
        Field privateField(Class<?> owner, String name, Class<?> type) throws Missing {
            try {
                Field field = owner.getDeclaredField(name);
                if (Modifier.isStatic(field.getModifiers()) || field.getType() != type) {
                    throw new Missing(owner.getSimpleName() + "." + name + " is not an instance " + type.getSimpleName());
                }
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException exception) {
                throw new Missing(owner.getSimpleName() + "." + name + " not found");
            } catch (RuntimeException exception) {
                throw new Missing(owner.getSimpleName() + "." + name + " is not accessible: " + exception.getMessage());
            }
        }

        Method method(Class<?> owner, String name, Class<?>... parameters) throws Missing {
            Method method = find(owner, name, parameters);
            if (Modifier.isStatic(method.getModifiers())) {
                throw new Missing(owner.getSimpleName() + "." + name + " is static");
            }
            return method;
        }

        Method staticMethod(Class<?> owner, String name, Class<?>... parameters) throws Missing {
            Method method = find(owner, name, parameters);
            if (!Modifier.isStatic(method.getModifiers())) {
                throw new Missing(owner.getSimpleName() + "." + name + " is not static");
            }
            return method;
        }

        private Method find(Class<?> owner, String name, Class<?>... parameters) throws Missing {
            try {
                return owner.getMethod(name, parameters);
            } catch (NoSuchMethodException exception) {
                throw new Missing(owner.getSimpleName() + "." + name + "(" + parameters.length + " args) not found");
            }
        }
    }

    static final class Missing extends Exception {
        Missing(String message) {
            super(message, null, false, false);
        }
    }

    /** The adapter or one of its capabilities is not usable. */
    public static final class VaultUnavailableException extends RuntimeException {
        public VaultUnavailableException(String message) {
            super(message);
        }
    }

    /** A bound Vault member failed while being called. */
    public static final class VaultCallException extends RuntimeException {
        public VaultCallException(String message) {
            super(message);
        }
    }

    static Set<String> keyNames(Map<String, Object> keys) {
        return keys.keySet();
    }
}

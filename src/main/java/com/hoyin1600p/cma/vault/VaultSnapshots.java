package com.hoyin1600p.cma.vault;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Client-thread read model of the active vault ({@code ClientVaults.ACTIVE}), rebuilt on every query from
 * client-synced keys only. Disk-only keys (seed, layout, room cache, crystal) are never on the client copy.
 */
final class VaultSnapshots {
    static final int MAX_OBJECTIVE_DEPTH = 6;
    static final int MAX_GOALS = 64;
    static final int MAX_TIMED_ENTRIES = 16;

    private VaultSnapshots() {
    }

    /** The active client vault, or an explanatory failure. */
    static Object requireVault(VaultAdapter adapter) {
        if (!adapter.available()) {
            throw new IllegalStateException("Vault Hunters integration unavailable: " + adapter.unavailableReason());
        }
        Object vault = adapter.clientVault();
        if (!adapter.isActive(vault)) {
            throw new IllegalStateException("not in a vault");
        }
        return vault;
    }

    static Map<String, Object> status(VaultAdapter adapter) {
        Map<String, Object> data = new LinkedHashMap<>();
        boolean available = adapter.available();
        data.put("available", available);
        data.put("modVersion", VaultAdapter.modVersion());
        if (!available) {
            data.put("reason", adapter.unavailableReason());
            data.put("capabilities", List.of());
            data.put("inVault", false);
            return data;
        }
        data.put("capabilities", adapter.capabilities());
        if (!adapter.missingCapabilities().isEmpty()) {
            data.put("missingCapabilities", adapter.missingCapabilities());
        }
        Object vault = adapter.clientVault();
        boolean inVault = adapter.isActive(vault);
        data.put("inVault", inVault);
        if (inVault) {
            data.put("vaultId", string(adapter.value(vault, adapter.core().idKey)));
        }
        Minecraft minecraft = Minecraft.getInstance();
        data.put("integratedServer", minecraft.getSingleplayerServer() != null);
        data.put("clockHeld", VaultClockHold.heldVault() != null);
        return data;
    }

    static Map<String, Object> state(VaultAdapter adapter, Minecraft minecraft) {
        Object vault = requireVault(adapter);
        VaultAdapter.Core core = adapter.core();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("vaultId", string(adapter.value(vault, core.idKey)));
        Object level = adapter.value(vault, core.levelKey);
        data.put("level", level == null ? null : VaultAdapter.call(core.levelValue, level));
        Object world = adapter.value(vault, core.worldKey);
        data.put("theme", string(adapter.value(world, core.theme)));
        Object facing = adapter.value(world, core.facing);
        data.put("facing", facing instanceof Direction direction ? direction.getSerializedName() : string(facing));
        Grid grid = grid(adapter, world);
        data.put("cell", grid == null ? null : Map.of("x", grid.cellX(), "z", grid.cellZ()));
        data.put("generator", adapter.typeId(adapter.value(world, core.generator)));
        data.putAll(start(adapter, vault, world));
        data.put("finished", adapter.has(vault, core.finishedKey));
        data.put("clock", clock(adapter, vault));
        data.put("modifiers", modifiers(adapter, vault));
        data.put("objectives", objectives(adapter, vault));
        data.put("cake", cake(adapter, minecraft, vault));
        LocalPlayer player = minecraft.player;
        if (player != null) {
            data.put("player", playerData(player));
            data.put("region", region(adapter, vault, grid, player));
            data.put("stats", liveStats(adapter, vault, player.getUUID()));
        }
        return data;
    }

    static Map<String, Object> playerData(LocalPlayer player) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("uuid", player.getUUID().toString());
        data.put("x", player.getX());
        data.put("y", player.getY());
        data.put("z", player.getZ());
        data.put("blockPos", pos(player.blockPosition()));
        return data;
    }

    // ------------------------------------------------------------------- grid

    record Grid(int cellX, int cellZ) {
        int regionX(int blockX) {
            return VaultMath.regionOf(blockX, cellX);
        }

        int regionZ(int blockZ) {
            return VaultMath.regionOf(blockZ, cellZ);
        }

        VaultMath.Bounds bounds(int regionX, int regionZ) {
            return VaultMath.bounds(regionX, regionZ, cellX, cellZ);
        }
    }

    /** Cell sizes of a grid-generated vault; {@code null} for any other generator. */
    static Grid grid(VaultAdapter adapter, Object world) {
        VaultAdapter.Core core = adapter.core();
        Object generator = adapter.value(world, core.generator);
        if (!core.gridGenerator.isInstance(generator)) {
            return null;
        }
        Integer cellX = adapter.integer(generator, core.cellX);
        Integer cellZ = adapter.integer(generator, core.cellZ);
        return cellX == null || cellZ == null || cellX <= 0 || cellZ <= 0 ? null : new Grid(cellX, cellZ);
    }

    static Grid requireGrid(VaultAdapter adapter, Object vault) {
        Grid grid = grid(adapter, adapter.value(vault, adapter.core().worldKey));
        if (grid == null) {
            throw new IllegalStateException("this vault is not grid-generated; regions are undefined");
        }
        return grid;
    }

    static Map<String, Object> region(VaultAdapter adapter, Object vault, Grid grid, LocalPlayer player) {
        if (grid == null) {
            return null;
        }
        BlockPos pos = player.blockPosition();
        int regionX = grid.regionX(pos.getX());
        int regionZ = grid.regionZ(pos.getZ());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("x", regionX);
        data.put("z", regionZ);
        data.put("bounds", grid.bounds(regionX, regionZ).data());
        data.put("discoveredRoom", discoveredRoom(adapter, vault, player.getUUID(), regionX, regionZ));
        return data;
    }

    /** The room ID the player's ROOMS_DISCOVERED stat recorded for a region, when the region was discovered. */
    static String discoveredRoom(VaultAdapter adapter, Object vault, UUID playerId, int regionX, int regionZ) {
        VaultAdapter.Stats stats = adapter.optionals().stats;
        if (stats == null) {
            return null;
        }
        Object collector = collector(adapter, vault, playerId);
        if (adapter.value(collector, stats.roomsDiscovered) instanceof Map<?, ?> rooms) {
            return string(rooms.get(new BlockPos(regionX, 0, regionZ)));
        }
        return null;
    }

    static Object collector(VaultAdapter adapter, Object vault, UUID playerId) {
        VaultAdapter.Stats stats = adapter.optionals().stats;
        Object statsCollector = adapter.value(vault, adapter.core().statsKey);
        return stats == null || statsCollector == null ? null
                : VaultAdapter.call(stats.collectorByPlayer, statsCollector, playerId);
    }

    // ------------------------------------------------------------------ start

    static Map<String, Object> start(VaultAdapter adapter, Object vault, Object world) {
        VaultAdapter.Core core = adapter.core();
        Map<String, Object> data = new LinkedHashMap<>();
        Object portal = adapter.value(world, core.portalLogic);
        data.put("portalLogic", adapter.typeId(portal));
        if (core.classicPortalLogic.isInstance(portal)) {
            data.put("start", pos(VaultAdapter.optional(VaultAdapter.call(core.portalStart, portal)).orElse(null)));
            data.put("playerStart", pos(VaultAdapter.optional(
                    VaultAdapter.call(core.playerStartPos, portal, vault)).orElse(null)));
        } else {
            data.put("start", null);
            data.put("playerStart", null);
        }
        return data;
    }

    static BlockPos playerStart(VaultAdapter adapter, Object vault) {
        VaultAdapter.Core core = adapter.core();
        Object portal = adapter.value(adapter.value(vault, core.worldKey), core.portalLogic);
        if (!core.classicPortalLogic.isInstance(portal)) {
            return null;
        }
        return VaultAdapter.optional(VaultAdapter.call(core.playerStartPos, portal, vault)).orElse(null)
                instanceof BlockPos pos ? pos : null;
    }

    // ------------------------------------------------------------------ clock

    static VaultMath.ClockKind clockKind(VaultAdapter adapter, Object clock) {
        VaultAdapter.Core core = adapter.core();
        if (core.tickStopwatch.isInstance(clock)) {
            return VaultMath.ClockKind.STOPWATCH;
        }
        return core.tickTimer.isInstance(clock) ? VaultMath.ClockKind.TIMER : VaultMath.ClockKind.OTHER;
    }

    static Map<String, Object> clock(VaultAdapter adapter, Object vault) {
        VaultAdapter.Core core = adapter.core();
        Object clock = adapter.value(vault, core.clockKey);
        if (clock == null) {
            return null;
        }
        VaultMath.ClockKind kind = clockKind(adapter, clock);
        Integer display = adapter.integer(clock, core.displayTime);
        Integer logical = adapter.integer(clock, core.logicalTime);
        Integer limit = kind == VaultMath.ClockKind.STOPWATCH ? adapter.integer(clock, core.stopwatchLimit) : null;
        Integer left = VaultMath.timeLeft(kind, display, logical, limit);
        String typeId = adapter.typeId(clock);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", typeId != null && typeId.endsWith("time_trial_tick_timer") ? "trial" : kind.label());
        data.put("typeId", typeId);
        data.put("timeLeftTicks", left);
        data.put("timeLeftSeconds", left == null ? null : VaultMath.seconds(left));
        data.put("displayTime", display);
        data.put("logicalTime", logical);
        data.put("globalTime", adapter.integer(clock, core.globalTime));
        if (limit != null) {
            data.put("limit", limit);
        }
        data.put("paused", adapter.has(clock, core.paused));
        data.put("infinite", adapter.has(clock, core.infinite));
        data.put("visible", adapter.has(clock, core.visible));
        UUID held = VaultClockHold.heldVault();
        data.put("held", held != null && held.equals(adapter.value(vault, core.idKey)));
        return data;
    }

    // -------------------------------------------------------------- modifiers

    static Map<String, Object> modifiers(VaultAdapter adapter, Object vault) {
        VaultAdapter.Core core = adapter.core();
        Object modifiers = adapter.value(vault, core.modifiersKey);
        Map<String, Object> data = new LinkedHashMap<>();
        if (modifiers == null) {
            data.put("entries", 0);
            data.put("groups", List.of());
            return data;
        }
        List<?> entries = VaultAdapter.call(core.modifierEntries, modifiers) instanceof List<?> list ? list : List.of();
        Map<String, Group> groups = new LinkedHashMap<>();
        for (Object entry : entries) {
            String id = string(adapter.value(entry, core.entryModifier));
            boolean displayed = adapter.has(entry, core.entryDisplay);
            Group group = groups.computeIfAbsent(id + "|" + displayed, ignored -> new Group(id, displayed));
            group.stacks++;
            if (adapter.has(entry, core.entryConsumed)) {
                group.applied++;
            }
            Integer ticksLeft = adapter.integer(adapter.value(entry, core.entryContext), core.contextTicksLeft);
            if (ticksLeft != null && group.ticksLeft.size() < MAX_TIMED_ENTRIES) {
                group.ticksLeft.add(ticksLeft);
            }
        }
        List<Map<String, Object>> groupData = new ArrayList<>();
        for (Group group : groups.values()) {
            groupData.add(group.data());
        }
        data.put("entries", entries.size());
        data.put("groups", groupData);
        return data;
    }

    private static final class Group {
        final String id;
        final boolean displayed;
        int stacks;
        int applied;
        final List<Integer> ticksLeft = new ArrayList<>();

        Group(String id, boolean displayed) {
            this.id = id;
            this.displayed = displayed;
        }

        Map<String, Object> data() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", id);
            data.put("stacks", stacks);
            data.put("displayed", displayed);
            data.put("applied", applied);
            if (!ticksLeft.isEmpty()) {
                data.put("ticksLeft", List.copyOf(ticksLeft));
            }
            return data;
        }
    }

    // ------------------------------------------------------------- objectives

    static List<?> topObjectives(VaultAdapter adapter, Object vault) {
        VaultAdapter.Core core = adapter.core();
        Object objectives = adapter.value(vault, core.objectivesKey);
        return adapter.value(objectives, core.objectiveList) instanceof List<?> list ? list : List.of();
    }

    static List<?> children(VaultAdapter adapter, Object objective) {
        return adapter.value(objective, adapter.core().objectiveChildren) instanceof List<?> list ? list : List.of();
    }

    static List<Map<String, Object>> objectives(VaultAdapter adapter, Object vault) {
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (Object objective : topObjectives(adapter, vault)) {
            nodes.add(objectiveNode(adapter, objective, 0));
        }
        return nodes;
    }

    static Map<String, Object> objectiveNode(VaultAdapter adapter, Object objective, int depth) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", adapter.integer(objective, adapter.core().objectiveId));
        node.put("type", adapter.typeId(objective));
        node.put("progress", progress(adapter, objective));
        List<?> children = children(adapter, objective);
        if (!children.isEmpty()) {
            if (depth + 1 >= MAX_OBJECTIVE_DEPTH) {
                node.put("childrenOmitted", children.size());
            } else {
                List<Map<String, Object>> childNodes = new ArrayList<>();
                for (Object child : children) {
                    childNodes.add(objectiveNode(adapter, child, depth + 1));
                }
                node.put("children", childNodes);
            }
        }
        return node;
    }

    static Map<String, Object> progress(VaultAdapter adapter, Object objective) {
        Map<String, Object> keys = adapter.objectiveKeys(objective);
        Map<String, Object> progress = new LinkedHashMap<>();
        for (String name : List.of("COUNT", "TARGET", "BASE_TARGET")) {
            if (keys.containsKey(name)) {
                progress.put(name.toLowerCase(java.util.Locale.ROOT), adapter.integer(objective, keys.get(name)));
            }
        }
        if (keys.containsKey("COMPLETED_PLAYERS")
                && adapter.value(objective, keys.get("COMPLETED_PLAYERS")) instanceof List<?> completed) {
            progress.put("completedPlayers", completed.stream().map(VaultSnapshots::string).toList());
        }
        if (keys.containsKey("BOSS_DEAD")) {
            progress.put("bossDead", adapter.has(objective, keys.get("BOSS_DEAD")));
        }
        if (keys.containsKey("PROGRESS") && adapter.value(objective, keys.get("PROGRESS")) instanceof Number number) {
            progress.put("progress", number.doubleValue());
        }
        if (keys.containsKey("GOALS") && adapter.value(objective, keys.get("GOALS")) instanceof Map<?, ?> goals) {
            progress.put("goals", goals(adapter, goals));
        }
        if (keys.containsKey("TILES") && adapter.value(objective, keys.get("TILES")) instanceof List<?> tiles) {
            progress.put("tiles", tiles.size());
            progress.put("tilesCompleted", tiles.stream().filter(tile -> tileCompleted(adapter, tile)).count());
        }
        return progress;
    }

    private static boolean tileCompleted(VaultAdapter adapter, Object tile) {
        Map<String, Object> keys = adapter.goalKeys(tile);
        if (!keys.containsKey("CURRENT") || !keys.containsKey("TOTAL")) {
            return false;
        }
        Integer current = adapter.integer(tile, keys.get("CURRENT"));
        Integer total = adapter.integer(tile, keys.get("TOTAL"));
        return current != null && total != null && current >= total;
    }

    /** Scavenger ({@code player -> goal list}) and elixir ({@code player -> goal}) goal progress, bounded. */
    static List<Map<String, Object>> goals(VaultAdapter adapter, Map<?, ?> goals) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<?, ?> entry : goals.entrySet()) {
            List<?> list = entry.getValue() instanceof List<?> values ? values : List.of(entry.getValue());
            for (Object goal : list) {
                if (result.size() >= MAX_GOALS || goal == null) {
                    return result;
                }
                Map<String, Object> keys = adapter.goalKeys(goal);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("player", string(entry.getKey()));
                data.put("current", keys.containsKey("CURRENT") ? adapter.integer(goal, keys.get("CURRENT")) : null);
                Object targetKey = keys.containsKey("TOTAL") ? keys.get("TOTAL") : keys.get("TARGET");
                data.put("target", targetKey == null ? null : adapter.integer(goal, targetKey));
                result.add(data);
            }
        }
        return result;
    }

    /** Depth-first search of the objective tree for the first objective with this type ID. */
    static Object findObjective(VaultAdapter adapter, Object vault, String typeId) {
        List<Object> stack = new ArrayList<>(topObjectives(adapter, vault));
        int visited = 0;
        while (!stack.isEmpty() && visited++ < 256) {
            Object objective = stack.remove(0);
            if (typeId.equals(adapter.typeId(objective))) {
                return objective;
            }
            stack.addAll(0, children(adapter, objective));
        }
        return null;
    }

    // ------------------------------------------------------------------- cake

    static Map<String, Object> cake(VaultAdapter adapter, Minecraft minecraft, Object vault) {
        Object cake = findObjective(adapter, vault, "the_vault:cake");
        Map<String, Object> data = new LinkedHashMap<>();
        if (cake == null) {
            data.put("state", VaultMath.cakeState(false, false, false, null, null));
            return data;
        }
        Map<String, Object> keys = adapter.objectiveKeys(cake);
        BlockPos pos = keys.containsKey("CAKE_POS") && adapter.value(cake, keys.get("CAKE_POS")) instanceof BlockPos p
                ? p : null;
        Integer count = keys.containsKey("COUNT") ? adapter.integer(cake, keys.get("COUNT")) : null;
        Integer target = keys.containsKey("TARGET") ? adapter.integer(cake, keys.get("TARGET")) : null;
        Integer pendingX = keys.containsKey("PENDING_CAKE_REGION_X")
                ? adapter.integer(cake, keys.get("PENDING_CAKE_REGION_X")) : null;
        Integer pendingZ = keys.containsKey("PENDING_CAKE_REGION_Z")
                ? adapter.integer(cake, keys.get("PENDING_CAKE_REGION_Z")) : null;
        boolean pending = pendingX != null && pendingZ != null;
        data.put("state", VaultMath.cakeState(true, pos != null, pending, count, target));
        data.put("pos", pos(pos));
        data.put("count", count);
        data.put("target", target);
        data.put("infinite", target == null);
        data.put("pendingRegionSupported", keys.containsKey("PENDING_CAKE_REGION_X"));
        LocalPlayer player = minecraft.player;
        if (pos != null && player != null) {
            data.put("distance", round(player.position().distanceTo(Vec3.atCenterOf(pos))));
        }
        if (pending) {
            Map<String, Object> region = new LinkedHashMap<>();
            region.put("x", pendingX);
            region.put("z", pendingZ);
            Grid grid = grid(adapter, adapter.value(vault, adapter.core().worldKey));
            if (grid != null) {
                region.put("bounds", grid.bounds(pendingX, pendingZ).data());
            }
            data.put("pendingRegion", region);
        }
        ClientLevel level = minecraft.level;
        if (pos != null && level != null) {
            boolean loaded = level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4);
            data.put("chunkLoaded", loaded);
            if (loaded) {
                ResourceLocation id = ForgeRegistries.BLOCKS.getKey(level.getBlockState(pos).getBlock());
                data.put("blockId", string(id));
                data.put("blockPresent", id != null && VaultBlockKinds.isCake(id.getNamespace(), id.getPath()));
            }
        }
        return data;
    }

    // ------------------------------------------------------------------ stats

    static Map<String, Object> liveStats(VaultAdapter adapter, Object vault, UUID playerId) {
        VaultAdapter.Stats stats = adapter.optionals().stats;
        if (stats == null) {
            return null;
        }
        Object collector = collector(adapter, vault, playerId);
        if (collector == null) {
            return null;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("completion", string(adapter.value(collector, stats.completion)));
        Object summary = adapter.value(collector, stats.liveStats);
        if (summary != null) {
            data.put("chests", counts(stats, summary, false));
            data.put("barrels", counts(stats, summary, true));
            Map<String, Object> kills = new LinkedHashMap<>();
            BiConsumer<Object, Object> killConsumer = (id, amount) -> kills.put(string(id), amount);
            VaultAdapter.call(stats.forEachMobKill, summary, killConsumer);
            data.put("mobKills", kills);
        }
        if (adapter.value(collector, stats.roomsDiscovered) instanceof Map<?, ?> rooms) {
            data.put("roomsDiscovered", rooms.size());
        }
        return data;
    }

    private static List<Map<String, Object>> counts(VaultAdapter.Stats stats, Object summary, boolean barrels) {
        List<Map<String, Object>> counts = new ArrayList<>();
        Object consumer = Proxy.newProxyInstance(stats.chestCountConsumer.getClassLoader(),
                new Class<?>[]{stats.chestCountConsumer}, (proxy, method, arguments) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == arguments[0];
                            default -> "VaultChestCountConsumer";
                        };
                    }
                    if (arguments != null && arguments.length == 3 && counts.size() < 256) {
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("type", enumName(arguments[0]));
                        entry.put("rarity", enumName(arguments[1]));
                        entry.put("count", arguments[2]);
                        counts.add(entry);
                    }
                    return null;
                });
        VaultAdapter.call(stats.forEachChestCount, summary, barrels, consumer);
        return counts;
    }

    // ---------------------------------------------------------------- helpers

    static Map<String, Object> pos(Object value) {
        if (!(value instanceof BlockPos pos)) {
            return null;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("x", pos.getX());
        data.put("y", pos.getY());
        data.put("z", pos.getZ());
        return data;
    }

    static Map<String, String> stateProperties(BlockState state) {
        Map<String, String> properties = new LinkedHashMap<>();
        for (Map.Entry<Property<?>, Comparable<?>> entry : state.getValues().entrySet()) {
            Comparable<?> value = entry.getValue();
            properties.put(entry.getKey().getName(),
                    value instanceof StringRepresentable named ? named.getSerializedName() : String.valueOf(value));
        }
        return properties;
    }

    static String string(Object value) {
        return value == null ? null : value.toString();
    }

    static String enumName(Object value) {
        return value instanceof Enum<?> constant ? constant.name().toLowerCase(java.util.Locale.ROOT) : string(value);
    }

    static double round(double value) {
        return Math.round(value * 100.0D) / 100.0D;
    }

    static Optional<UUID> vaultId(VaultAdapter adapter, Object vault) {
        return adapter.value(vault, adapter.core().idKey) instanceof UUID id ? Optional.of(id) : Optional.empty();
    }
}

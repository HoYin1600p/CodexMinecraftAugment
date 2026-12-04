package com.hoyin1600p.cma.vault;

import com.hoyin1600p.cma.api.ActionOutcome;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The fixed server-side vault operations. Every method runs on the integrated server thread inside
 * {@code MinecraftServer.execute} and receives the server copy of the vault, resolved by ID in the same task.
 */
final class VaultServerOps {
    /** Record accessors the template-cache summary may call; no other method of those records is reachable. */
    private static final Set<String> CACHE_ACCESSORS = Set.of("capacity", "entries", "region", "templateId",
            "createdNanos", "lastAccessNanos", "accessCount", "sectionStatus", "sectionCount", "tileCount",
            "entityCount");

    private VaultServerOps() {
    }

    static Optional<Object> findVault(VaultAdapter adapter, UUID vaultId) {
        VaultAdapter.Server server = adapter.optionals().server;
        if (server == null) {
            throw new VaultAdapter.VaultUnavailableException("server vault access is unavailable: "
                    + adapter.missingCapabilities().get(VaultAdapter.SERVER_VAULTS));
        }
        Optional<?> found = VaultAdapter.optional(VaultAdapter.call(server.vaultById, null, vaultId));
        return found.map(value -> value);
    }

    static Object requireVault(VaultAdapter adapter, UUID vaultId) {
        return findVault(adapter, vaultId).orElseThrow(() ->
                new IllegalStateException("vault " + vaultId + " is not running on the integrated server"));
    }

    static ServerLevel world(VaultAdapter adapter, Object vault) {
        Object world = VaultAdapter.optional(VaultAdapter.call(adapter.optionals().server.worldOf, null, vault))
                .orElse(null);
        if (!(world instanceof ServerLevel level)) {
            throw new IllegalStateException("the vault world is not loaded");
        }
        return level;
    }

    static List<UUID> runners(VaultAdapter adapter, Object vault) {
        VaultAdapter.Core core = adapter.core();
        Object listeners = adapter.value(vault, core.listenersKey);
        List<UUID> ids = new ArrayList<>();
        if (listeners != null && VaultAdapter.call(core.listenersOfType, listeners, core.runner)
                instanceof Collection<?> runners) {
            for (Object runner : runners) {
                if (VaultAdapter.call(core.listenerId, runner) instanceof UUID id) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }

    // ------------------------------------------------------------------- time

    static ActionOutcome time(VaultAdapter adapter, Object vault, boolean add, int seconds) {
        VaultAdapter.Core core = adapter.core();
        Object clock = adapter.value(vault, core.clockKey);
        if (clock == null) {
            return ActionOutcome.failure("vault has no clock");
        }
        VaultMath.ClockKind kind = VaultSnapshots.clockKind(adapter, clock);
        Integer limit = kind == VaultMath.ClockKind.STOPWATCH ? adapter.integer(clock, core.stopwatchLimit) : null;
        VaultMath.TimeEdit edit;
        try {
            edit = VaultMath.planTimeEdit(kind, adapter.integer(clock, core.displayTime),
                    adapter.integer(clock, core.logicalTime), limit, add, seconds);
        } catch (IllegalStateException exception) {
            return ActionOutcome.failure(exception.getMessage() + " (" + adapter.typeId(clock) + ")");
        }
        adapter.set(clock, kind == VaultMath.ClockKind.STOPWATCH ? core.stopwatchLimit : core.displayTime,
                edit.newValue());
        Map<String, Object> data = new LinkedHashMap<>(edit.data());
        data.put("clockType", kind.label());
        data.put("clockTypeId", adapter.typeId(clock));
        data.put("infinite", adapter.has(clock, core.infinite));
        data.put("paused", adapter.has(clock, core.paused));
        String verb = add ? "Changed" : "Set";
        return ActionOutcome.success(verb + " vault time left from " + VaultMath.seconds(edit.oldTimeLeftTicks())
                + " s to " + VaultMath.seconds(edit.newTimeLeftTicks()) + " s", data);
    }

    static ActionOutcome hold(VaultAdapter adapter, Object vault, UUID vaultId, boolean enabled) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("vaultId", vaultId.toString());
        if (enabled) {
            boolean wasPaused = VaultClockHold.hold(adapter, vault, vaultId);
            data.put("held", true);
            data.put("wasPaused", wasPaused);
            return ActionOutcome.success("Holding the vault clock paused", data);
        }
        UUID current = VaultClockHold.heldVault();
        if (current == null || !current.equals(vaultId)) {
            data.put("held", false);
            data.put("heldVault", current == null ? null : current.toString());
            return ActionOutcome.success("The clock of this vault was not held", data);
        }
        boolean pausedBefore = VaultClockHold.pausedBeforeHold();
        boolean removed = VaultClockHold.release(adapter, vault);
        data.put("held", false);
        data.put("pausedRemoved", removed);
        data.put("pausedBeforeHold", pausedBefore);
        return ActionOutcome.success("Released the vault clock hold", data);
    }

    // -------------------------------------------------------------- modifiers

    static ActionOutcome addModifier(VaultAdapter adapter, Object vault, ResourceLocation id, int stacks,
                                     boolean display) {
        VaultAdapter.Optionals optionals = adapter.optionals();
        if (optionals.modifierWrite == null) {
            return ActionOutcome.failure("modifier writes are unavailable: "
                    + adapter.missingCapabilities().get(VaultAdapter.SERVER_MODIFIERS));
        }
        Object modifier = VaultAdapter.call(optionals.registry.byId, null, id);
        if (modifier == null) {
            return ActionOutcome.failure("unknown vault modifier " + id);
        }
        if (!(adapter.value(vault, optionals.server.seed) instanceof Long seed)) {
            return ActionOutcome.failure("vault has no seed");
        }
        Object modifiers = adapter.value(vault, adapter.core().modifiersKey);
        if (modifiers == null) {
            return ActionOutcome.failure("vault has no modifier list");
        }
        List<?> entries = entries(adapter, modifiers);
        int before = entries.size();
        Object random = VaultAdapter.call(optionals.modifierWrite.randomOfInternal, null, seed);
        // Only addModifier: Modifiers.tickServer applies each new entry once on the next tick. The /the_vault command
        // additionally calls onVaultAdd/onListenerAdd itself, which applies the modifier twice.
        VaultAdapter.call(optionals.modifierWrite.addModifier, modifiers, modifier, stacks, display, random);
        List<String> added = new ArrayList<>();
        for (int index = before; index < entries.size(); index++) {
            added.add(VaultSnapshots.string(adapter.value(entries.get(index), adapter.core().entryModifier)));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", id.toString());
        data.put("stacks", stacks);
        data.put("displayed", display);
        data.put("entriesAdded", added.size());
        data.put("addedEntryIds", added);
        data.put("appliesOnNextServerTick", true);
        return ActionOutcome.success("Added " + stacks + " stack(s) of " + id, data);
    }

    static ActionOutcome removeModifier(VaultAdapter adapter, Object vault, ResourceLocation id, Integer stacks) {
        VaultAdapter.Core core = adapter.core();
        Object modifiers = adapter.value(vault, core.modifiersKey);
        if (modifiers == null) {
            return ActionOutcome.failure("vault has no modifier list");
        }
        List<?> entries = entries(adapter, modifiers);
        int wanted = stacks == null ? Integer.MAX_VALUE : stacks;
        int removed = 0;
        String target = id.toString();
        for (int index = entries.size() - 1; index >= 0 && removed < wanted; index--) {
            Object entry = entries.get(index);
            if (!target.equals(VaultSnapshots.string(adapter.value(entry, core.entryModifier)))) {
                continue;
            }
            Object context = adapter.value(entry, core.entryContext);
            if (context == null) {
                continue;
            }
            Integer ticksLeft = adapter.integer(context, core.contextTicksLeft);
            if (ticksLeft != null && ticksLeft <= 0) {
                continue;
            }
            if (core.contextSetExpired != null) {
                VaultAdapter.call(core.contextSetExpired, context);
            } else {
                adapter.set(context, core.contextTicksLeft, 0);
            }
            adapter.set(entry, core.entryContext, context);
            removed++;
        }
        if (removed == 0) {
            return ActionOutcome.failure("modifier " + id + " is not active in this vault");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", target);
        data.put("requested", stacks == null ? "all" : stacks);
        data.put("removed", removed);
        data.put("removedOnNextServerTick", true);
        return ActionOutcome.success("Expired " + removed + " stack(s) of " + id, data);
    }

    private static List<?> entries(VaultAdapter adapter, Object modifiers) {
        return VaultAdapter.call(adapter.core().modifierEntries, modifiers) instanceof List<?> list ? list : List.of();
    }

    // -------------------------------------------------------------- objective

    static ActionOutcome completeObjective(VaultAdapter adapter, Object vault) {
        Object main = null;
        for (Object objective : VaultSnapshots.topObjectives(adapter, vault)) {
            String type = adapter.typeId(objective);
            if (type != null && !type.endsWith(":bail") && !type.endsWith(":death")) {
                main = objective;
                break;
            }
        }
        if (main == null) {
            return ActionOutcome.failure("vault has no main objective");
        }
        String type = adapter.typeId(main);
        Map<String, Object> keys = adapter.objectiveKeys(main);
        Integer target = keys.containsKey("TARGET") ? adapter.integer(main, keys.get("TARGET")) : null;
        VaultMath.CompletionRule rule = VaultMath.completionRule(type, keys.keySet(), target != null);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("objective", type);
        data.put("rule", rule.name().toLowerCase(java.util.Locale.ROOT));
        data.put("ruleDescription", rule.description());
        List<UUID> runners = runners(adapter, vault);
        switch (rule) {
            case COUNT_TO_TARGET -> {
                data.put("countBefore", adapter.integer(main, keys.get("COUNT")));
                adapter.set(main, keys.get("COUNT"), target);
                data.put("countAfter", target);
            }
            case INFINITE_CAKE -> {
                Integer count = adapter.integer(main, keys.get("COUNT"));
                int value = count == null ? 0 : count;
                adapter.set(main, keys.get("TARGET"), value);
                data.put("targetSetTo", value);
                Object pedestal = findDescendantWith(adapter, main, "COMPLETED_PLAYERS");
                data.put("pedestalFound", pedestal != null);
                if (pedestal != null) {
                    data.put("playersAdded", addPlayers(adapter, pedestal, runners));
                }
            }
            case COMPLETED_PLAYERS -> data.put("playersAdded", addPlayers(adapter, main, runners));
            case BOSS_DEAD -> adapter.flag(main, keys.get("BOSS_DEAD"));
            case GOALS -> {
                int[] result = completeGoals(adapter, main, keys.get("GOALS"));
                if (result[1] > 0) {
                    return ActionOutcome.failure("unsupported objective " + type + ": " + result[1]
                            + " goal(s) lack CURRENT and TOTAL/TARGET");
                }
                data.put("goalsCompleted", result[0]);
            }
            case TILES -> {
                int[] result = completeGoalList(adapter, adapter.value(main, keys.get("TILES")));
                if (result[1] > 0) {
                    return ActionOutcome.failure("unsupported objective " + type + ": " + result[1] + " tile(s) lack CURRENT and TOTAL");
                }
                data.put("tilesCompleted", result[0]);
            }
            case BINGO_BOARD -> {
                ActionOutcome failure = settleBingoBoard(adapter, adapter.value(main, keys.get("TASK")), data);
                if (failure != null) {
                    return failure;
                }
            }
            case UNSUPPORTED -> {
                return ActionOutcome.failure("unsupported objective " + type);
            }
        }
        data.put("runners", runners.stream().map(UUID::toString).toList());
        data.put("sideEffectsBypassed", true);
        return ActionOutcome.success("Completed objective " + type + " (" + rule.description() + ")", data);
    }

    private static Object findDescendantWith(VaultAdapter adapter, Object root, String keyName) {
        List<Object> stack = new ArrayList<>(VaultSnapshots.children(adapter, root));
        int visited = 0;
        while (!stack.isEmpty() && visited++ < 256) {
            Object objective = stack.remove(0);
            if (adapter.objectiveKeys(objective).containsKey(keyName)) {
                return objective;
            }
            stack.addAll(0, VaultSnapshots.children(adapter, objective));
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static int addPlayers(VaultAdapter adapter, Object objective, List<UUID> runners) {
        Object value = adapter.value(objective, adapter.objectiveKeys(objective).get("COMPLETED_PLAYERS"));
        if (!(value instanceof List<?> list)) {
            throw new IllegalStateException("COMPLETED_PLAYERS is not a list");
        }
        int added = 0;
        for (UUID runner : runners) {
            if (!list.contains(runner)) {
                ((List<Object>) list).add(runner);
                added++;
            }
        }
        return added;
    }

    /** Returns {completed goals, goals without usable keys}. */
    private static int[] completeGoals(VaultAdapter adapter, Object objective, Object goalsKey) {
        int completed = 0;
        int unusable = 0;
        if (adapter.value(objective, goalsKey) instanceof Map<?, ?> goals) {
            for (Object value : goals.values()) {
                int[] result = completeGoalList(adapter, value);
                completed += result[0];
                unusable += result[1];
            }
        }
        return new int[]{completed, unusable};
    }

    /** One goal, or a list of goals or scavenger bingo tiles: returns {completed, without usable keys}. */
    private static int[] completeGoalList(VaultAdapter adapter, Object value) {
        int completed = 0;
        int unusable = 0;
        List<?> list = value instanceof List<?> values ? values : value == null ? List.of() : List.of(value);
        for (Object goal : list) {
            Map<String, Object> keys = adapter.goalKeys(goal);
            Object targetKey = keys.containsKey("TOTAL") ? keys.get("TOTAL") : keys.get("TARGET");
            Integer target = targetKey == null ? null : adapter.integer(goal, targetKey);
            if (!keys.containsKey("CURRENT") || target == null) {
                unusable++;
                continue;
            }
            adapter.set(goal, keys.get("CURRENT"), target);
            completed++;
        }
        return new int[]{completed, unusable};
    }

    /**
     * Settles every square and line the way the board's own tick does (detaching each square's task), and drops pending line
     * rewards, so {@code areAllCompleted()} holds: a full board, which also satisfies blackout boards. Returns a failure or null.
     */
    private static ActionOutcome settleBingoBoard(VaultAdapter adapter, Object task, Map<String, Object> data) {
        VaultAdapter.BingoBoard board = adapter.optionals().bingoBoard;
        if (board == null) {
            return ActionOutcome.failure("bingo completion is unavailable: "
                    + adapter.missingCapabilities().get(VaultAdapter.BINGO_BOARD));
        }
        if (!board.bingoTask.isInstance(task)) {
            return ActionOutcome.failure("unsupported objective the_vault:bingo: its task is not a single bingo board");
        }
        try {
            boolean[] squares = (boolean[]) board.settledSquares.get(task);
            boolean[] lines = (boolean[]) board.settledLines.get(task);
            List<?> rewards = (List<?>) board.rewards.get(task);
            if (squares == null || lines == null || rewards == null) {
                return ActionOutcome.failure("the bingo board is not populated yet");
            }
            int squaresSettled = 0;
            for (int index = 0; index < squares.length; index++) {
                if (!squares[index]) {
                    VaultAdapter.call(board.detach, VaultAdapter.call(board.child, task, index));
                    squares[index] = true;
                    squaresSettled++;
                }
            }
            int linesSettled = 0;
            for (int index = 0; index < lines.length; index++) {
                if (!lines[index]) {
                    lines[index] = true;
                    linesSettled++;
                }
            }
            for (Object reward : rewards) {
                VaultAdapter.call(board.detach, reward);
            }
            data.put("squares", squares.length);
            data.put("squaresSettled", squaresSettled);
            data.put("linesSettled", linesSettled);
            data.put("rewardsDropped", rewards.size());
            rewards.clear();
            return null;
        } catch (IllegalAccessException exception) {
            throw new VaultAdapter.VaultCallException("bingo board fields are not accessible: " + exception.getMessage());
        }
    }

    // ------------------------------------------------------------------- exit

    static ActionOutcome exit(VaultAdapter adapter, Object vault, UUID playerId, boolean complete) {
        VaultAdapter.Optionals optionals = adapter.optionals();
        if (optionals.exit == null) {
            return ActionOutcome.failure("vault exit is unavailable: "
                    + adapter.missingCapabilities().get(VaultAdapter.SERVER_EXIT));
        }
        VaultAdapter.Core core = adapter.core();
        Object listeners = adapter.value(vault, core.listenersKey);
        Object listener = listeners == null ? null : VaultAdapter.call(core.listenerById, listeners, playerId);
        if (listener == null) {
            return ActionOutcome.failure("the player is not a listener of this vault");
        }
        Object world = VaultAdapter.optional(VaultAdapter.call(optionals.server.worldOf, null, vault)).orElse(null);
        if (world == null) {
            return ActionOutcome.failure("the vault world is not loaded");
        }
        String completion = complete ? "COMPLETED" : "BAILED";
        Object collector = VaultSnapshots.collector(adapter, vault, playerId);
        boolean recorded = false;
        if (collector != null) {
            for (Object constant : optionals.exit.completion.getEnumConstants()) {
                if (((Enum<?>) constant).name().equals(completion)) {
                    adapter.set(collector, optionals.stats.completion, constant);
                    recorded = true;
                }
            }
        }
        VaultAdapter.call(optionals.exit.removeListener, listeners, world, vault, listener);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("completion", completion.toLowerCase(java.util.Locale.ROOT));
        data.put("completionRecorded", recorded);
        data.put("rewardCrateSkipped", true);
        return ActionOutcome.success("Removed the player from the vault as " + completion.toLowerCase(java.util.Locale.ROOT), data);
    }

    // --------------------------------------------------------------- teleport

    record TeleportTarget(String kind, Double x, Double y, Double z, Integer regionX, Integer regionZ) {
    }

    static ActionOutcome teleport(VaultAdapter adapter, MinecraftServer server, Object vault, UUID playerId,
                                  TeleportTarget target) {
        ServerPlayer player = server.getPlayerList().getPlayer(playerId);
        if (player == null) {
            return ActionOutcome.failure("the player is not on the integrated server");
        }
        ServerLevel world = world(adapter, vault);
        if (player.getLevel() != world) {
            return ActionOutcome.failure("the player is not in this vault's dimension");
        }
        double x;
        double y;
        double z;
        Map<String, Object> data = new LinkedHashMap<>();
        switch (target.kind()) {
            case "cake" -> {
                Object cake = findObjectiveServer(adapter, vault, "the_vault:cake");
                Map<String, Object> keys = cake == null ? Map.of() : adapter.objectiveKeys(cake);
                if (!(keys.containsKey("CAKE_POS") && adapter.value(cake, keys.get("CAKE_POS")) instanceof BlockPos pos)) {
                    return ActionOutcome.failure(cake == null ? "this vault has no cake objective"
                            : "no cake is placed right now (the next cake room may still be generating)");
                }
                x = pos.getX() + 0.5D;
                y = pos.getY() + 1.0D;
                z = pos.getZ() + 0.5D;
            }
            case "start" -> {
                BlockPos start = VaultSnapshots.playerStart(adapter, vault);
                if (start == null) {
                    return ActionOutcome.failure("this vault has no classic entrance start position");
                }
                x = start.getX() + 0.5D;
                y = start.getY();
                z = start.getZ() + 0.5D;
            }
            case "pos" -> {
                x = target.x();
                y = target.y();
                z = target.z();
            }
            case "region" -> {
                VaultSnapshots.Grid grid = VaultSnapshots.requireGrid(adapter, vault);
                BlockPos start = VaultSnapshots.playerStart(adapter, vault);
                int columnX = VaultMath.centre(target.regionX(), grid.cellX());
                int columnZ = VaultMath.centre(target.regionZ(), grid.cellZ());
                int baseY = start == null ? player.getBlockY() : start.getY();
                Integer safeY = safeY(world, columnX, columnZ, baseY);
                data.put("safeStanding", safeY != null);
                x = columnX + 0.5D;
                y = safeY == null ? baseY : safeY;
                z = columnZ + 0.5D;
            }
            default -> {
                return ActionOutcome.failure("unknown teleport target " + target.kind());
            }
        }
        if (!world.getWorldBorder().isWithinBounds(new BlockPos(x, y, z))) {
            return ActionOutcome.failure("teleport target is outside the world border");
        }
        player.connection.teleport(x, y, z, player.getYRot(), player.getXRot());
        player.fallDistance = 0.0F;
        data.put("target", target.kind());
        data.put("x", x);
        data.put("y", y);
        data.put("z", z);
        return ActionOutcome.success("Teleported to " + target.kind() + " at " + VaultSnapshots.round(x) + ", "
                + VaultSnapshots.round(y) + ", " + VaultSnapshots.round(z), data);
    }

    private static Object findObjectiveServer(VaultAdapter adapter, Object vault, String typeId) {
        return VaultSnapshots.findObjective(adapter, vault, typeId);
    }

    /** Nearest loaded standing spot (solid below, two free blocks) within 48 blocks of baseY, or {@code null}. */
    private static Integer safeY(ServerLevel level, int x, int z, int baseY) {
        if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
            return null;
        }
        for (int offset = 0; offset <= 48; offset++) {
            for (int sign : new int[]{1, -1}) {
                if (offset == 0 && sign < 0) {
                    continue;
                }
                int y = baseY + offset * sign;
                if (y - 1 < level.getMinBuildHeight() || y + 1 >= level.getMaxBuildHeight()) {
                    continue;
                }
                BlockPos feet = new BlockPos(x, y, z);
                BlockPos below = feet.below();
                if (!level.getBlockState(below).getCollisionShape(level, below).isEmpty()
                        && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                        && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()) {
                    return y;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------- server reads

    static String roomTemplateId(VaultAdapter adapter, Object vault, int regionX, int regionZ) {
        VaultAdapter.Room room = adapter.optionals().room;
        if (room == null) {
            throw new VaultAdapter.VaultUnavailableException("room lookup is unavailable: "
                    + adapter.missingCapabilities().get(VaultAdapter.SERVER_ROOM_ID));
        }
        VaultAdapter.Core core = adapter.core();
        Object generator = adapter.value(adapter.value(vault, core.worldKey), core.generator);
        if (!core.gridGenerator.isInstance(generator)) {
            throw new IllegalStateException("this vault is not grid-generated");
        }
        Object layout = adapter.value(generator, room.layout);
        if (!room.layoutType().isInstance(layout)) {
            throw new IllegalStateException("this vault does not use a grid layout");
        }
        VaultSnapshots.Grid grid = VaultSnapshots.requireGrid(adapter, vault);
        Object region = VaultAdapter.call(room.regionOf, null, regionX, regionZ, grid.cellX(), grid.cellZ());
        return VaultSnapshots.string(VaultAdapter.call(room.resolveRoomTemplateId, null, vault, layout, region));
    }

    static ActionOutcome templateCache(VaultAdapter adapter, Object vault, int limit) {
        Method snapshotMethod = adapter.optionals().templateCache;
        if (snapshotMethod == null) {
            return ActionOutcome.failure("template cache snapshot is unavailable: "
                    + adapter.missingCapabilities().get(VaultAdapter.SERVER_TEMPLATE_CACHE));
        }
        VaultAdapter.Core core = adapter.core();
        Object generator = adapter.value(adapter.value(vault, core.worldKey), core.generator);
        if (!core.gridGenerator.isInstance(generator)) {
            return ActionOutcome.failure("this vault is not grid-generated");
        }
        Object snapshot = VaultAdapter.optional(VaultAdapter.call(snapshotMethod, generator)).orElse(null);
        Map<String, Object> data = new LinkedHashMap<>();
        if (snapshot == null) {
            data.put("present", false);
            return ActionOutcome.success("The vault has no template cache", data);
        }
        long now = System.nanoTime();
        List<?> entries = accessor(snapshot, "entries") instanceof List<?> list ? list : List.of();
        List<Object> sorted = new ArrayList<>(entries);
        sorted.sort((left, right) -> Integer.compare(intAccessor(right, "accessCount"),
                intAccessor(left, "accessCount")));
        List<Map<String, Object>> top = new ArrayList<>();
        for (Object entry : sorted.subList(0, Math.min(limit, sorted.size()))) {
            Map<String, Object> item = new LinkedHashMap<>();
            if (accessor(entry, "region") instanceof Vec3i region) {
                item.put("regionX", region.getX());
                item.put("regionZ", region.getZ());
            }
            item.put("templateId", VaultSnapshots.string(accessor(entry, "templateId")));
            item.put("accessCount", intAccessor(entry, "accessCount"));
            if (accessor(entry, "lastAccessNanos") instanceof Long last) {
                item.put("idleMillis", (now - last) / 1_000_000L);
            }
            if (accessor(entry, "createdNanos") instanceof Long created) {
                item.put("ageMillis", (now - created) / 1_000_000L);
            }
            item.put("sectionStatus", VaultSnapshots.string(accessor(entry, "sectionStatus")));
            item.put("sectionCount", accessor(entry, "sectionCount"));
            item.put("tileCount", accessor(entry, "tileCount"));
            item.put("entityCount", accessor(entry, "entityCount"));
            top.add(item);
        }
        data.put("present", true);
        data.put("capacity", accessor(snapshot, "capacity"));
        data.put("entryCount", entries.size());
        data.put("returned", top.size());
        data.put("entries", top);
        return ActionOutcome.success("Template cache holds " + entries.size() + " entr(ies)", data);
    }

    private static Object accessor(Object record, String name) {
        if (!CACHE_ACCESSORS.contains(name) || record == null || !record.getClass().isRecord()) {
            return null;
        }
        try {
            Method method = record.getClass().getMethod(name);
            return method.getParameterCount() == 0 ? VaultAdapter.call(method, record) : null;
        } catch (NoSuchMethodException exception) {
            return null;
        }
    }

    private static int intAccessor(Object record, String name) {
        return accessor(record, name) instanceof Integer value ? value : 0;
    }
}

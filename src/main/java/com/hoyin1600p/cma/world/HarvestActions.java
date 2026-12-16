package com.hoyin1600p.cma.world;

import baritone.api.IBaritone;
import baritone.api.pathing.goals.GoalNear;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.baritone.BaritoneIntegration;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class HarvestActions {
    private static final String LOG_SELECTOR = "#minecraft:logs";
    private static final String LEAF_SELECTOR = "#minecraft:leaves";
    private static final int MAX_TREE_BASE_VERTICAL_DELTA = 4;
    private static final int MAX_OBSTRUCTING_LEAVES = 64;

    private HarvestActions() {
    }

    public static ControlAction findNearest(String selector, int radius) {
        return immediate("world_find_nearest", "Find nearest loaded block matching " + selector, context -> {
            Minecraft minecraft = context.minecraft();
            BlockPos pos = WorldInspector.nearestBlock(minecraft, selector, radius)
                    .orElseThrow(() -> new IllegalStateException("No loaded block matched " + selector
                            + " within " + radius + " blocks"));
            return ActionOutcome.success("Found nearest matching block", Map.of(
                    "selector", selector,
                    "radius", radius,
                    "block", WorldInspector.blockData(
                            minecraft.level,
                            pos,
                            minecraft.level.getBlockState(pos),
                            minecraft.player
                    )
            ));
        });
    }

    public static ControlAction findConnected(
            BlockPos start,
            String selector,
            int maximumBlocks,
            int maximumDistance
    ) {
        return immediate("world_find_connected", "Find connected blocks matching " + selector, context -> {
            Minecraft minecraft = context.minecraft();
            requireWorld(minecraft);
            List<BlockPos> positions = WorldInspector.connectedBlocks(
                    minecraft.level, start, selector, maximumBlocks, maximumDistance);
            List<Map<String, Object>> blocks = positions.stream().map(pos -> WorldInspector.blockData(
                    minecraft.level, pos, minecraft.level.getBlockState(pos), minecraft.player)).toList();
            return ActionOutcome.success("Found connected block cluster", Map.of(
                    "selector", selector,
                    "start", position(start),
                    "count", blocks.size(),
                    "truncated", blocks.size() >= maximumBlocks,
                    "blocks", blocks
            ));
        });
    }

    public static ControlAction harvestTree(
            BaritoneIntegration integration,
            int searchRadius,
            int maximumLogs,
            int minimumDrops
    ) {
        if (searchRadius < 1 || searchRadius > CmaConfig.WORLD_MAX_BLOCK_SCAN_RADIUS.get()) {
            throw new IllegalArgumentException("Tree search radius is outside the configured block scan limit");
        }
        if (maximumLogs < 1 || maximumLogs > 256 || minimumDrops < 0 || minimumDrops > maximumLogs) {
            throw new IllegalArgumentException("Tree harvest limits are invalid");
        }
        return new ControlAction() {
            @Override
            public String type() {
                return "world_harvest_tree";
            }

            @Override
            public String describe() {
                return "Harvest one bounded connected tree";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                Minecraft minecraft = context.minecraft();
                requireWorld(minecraft);
                if (!minecraft.gameMode.getPlayerMode().getName().equalsIgnoreCase("survival")) {
                    throw new IllegalStateException("Tree harvesting requires survival mode so broken logs create drops");
                }
                LocalPlayer player = minecraft.player;
                String requiredTool = itemId(player.getMainHandItem());
                if (requiredTool.isBlank()) {
                    throw new IllegalStateException("Tree harvesting requires a selected tool");
                }
                ClientLevel level = minecraft.level;
                BlockPos origin = player.blockPosition();
                BlockPos start = WorldInspector.nearestSupportedBlock(
                                minecraft,
                                LOG_SELECTOR,
                                searchRadius,
                                MAX_TREE_BASE_VERTICAL_DELTA)
                        .orElseThrow(() -> new IllegalStateException("No loaded supported tree trunk was found within "
                                + searchRadius + " blocks and " + MAX_TREE_BASE_VERTICAL_DELTA
                                + " vertical blocks"));
                List<BlockPos> targets = WorldInspector.connectedBlocks(level, start, LOG_SELECTOR, maximumLogs, 16);
                if (targets.isEmpty()) {
                    throw new IllegalStateException("The selected log is no longer part of a loaded tree");
                }
                int beforeLogs = countLogs(player);
                integration.applyPolicy();
                IBaritone baritone = integration.requirePrimary();
                baritone.getPathingBehavior().cancelEverything();

                return new ActionExecution() {
                    private int elapsedTicks;
                    private BlockPos navigationTarget;
                    private int navigationRadius = 2;
                    private int retryNavigationRadius = -1;
                    private boolean awaitingRetryMove;
                    private Vec3 retryStartPosition;
                    private int navigationIdleTicks;
                    private boolean collectingDrops;
                    private int collectionTicks;
                    private int unchangedCollectionTicks;
                    private int collectionIdleTicks;
                    private int lastCollectedLogs;
                    private int clearedLeaves;
                    private BlockPos collectionTarget;
                    private ActionExecution mining;
                    private int miningRetries;
                    private boolean cleanedUp;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        elapsedTicks++;
                        Minecraft current = tickContext.minecraft();
                        if (current.player == null || current.level == null || !current.player.isAlive()) {
                            return finish(false, "Player or world became unavailable during tree harvest", current);
                        }
                        if (current.screen != null) {
                            return finish(false, "A screen opened during tree harvest", current);
                        }
                        if (current.player.position().distanceTo(Vec3.atCenterOf(origin)) > searchRadius + 8.0D) {
                            return finish(false, "Tree harvest left its bounded work area", current);
                        }
                        if (elapsedTicks > CmaConfig.BARITONE_NAVIGATION_TIMEOUT_TICKS.get()) {
                            return finish(false, "Tree harvest timed out", current);
                        }

                        if (mining != null) {
                            try {
                                ActionOutcome outcome = mining.tick(tickContext);
                                if (outcome == null) {
                                    return null;
                                }
                                mining = null;
                                if (!outcome.success()) {
                                    if (outcome.message().contains("Crosshair could not acquire")
                                            && miningRetries++ < 3) {
                                        navigationTarget = null;
                                        retryNavigationRadius = Math.max(0, navigationRadius - 1);
                                        awaitingRetryMove = false;
                                        retryStartPosition = current.player.position();
                                        collectionTarget = null;
                                        return null;
                                    }
                                    return finish(false, "Tree mining failed: " + outcome.message(), current);
                                }
                                miningRetries = 0;
                                retryNavigationRadius = -1;
                                awaitingRetryMove = false;
                                retryStartPosition = null;
                            } catch (Exception exception) {
                                return finish(false, "Tree mining failed: " + exception, current);
                            }
                            return null;
                        }

                        List<BlockPos> remaining = targets.stream()
                                .filter(pos -> current.level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4))
                                .filter(pos -> WorldInspector.matchesSelector(current.level.getBlockState(pos), LOG_SELECTOR))
                                .sorted(java.util.Comparator.comparingDouble(
                                        pos -> current.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos))))
                                .toList();
                        if (!remaining.isEmpty() && !requiredTool.equals(itemId(current.player.getMainHandItem()))) {
                            return finish(false, "Required harvesting tool was lost or changed: "
                                    + requiredTool, current);
                        }
                        if (remaining.isEmpty()) {
                            if (!collectingDrops) {
                                collectingDrops = true;
                                collectionTicks = 0;
                                unchangedCollectionTicks = 0;
                                lastCollectedLogs = countLogs(current.player) - beforeLogs;
                                return null;
                            }

                            collectionTicks++;
                            int collected = countLogs(current.player) - beforeLogs;
                            if (collected != lastCollectedLogs) {
                                lastCollectedLogs = collected;
                                unchangedCollectionTicks = 0;
                            } else {
                                unchangedCollectionTicks++;
                            }
                            if (collected >= minimumDrops) {
                                baritone.getPathingBehavior().cancelEverything();
                                if (unchangedCollectionTicks >= 10) {
                                    return finish(true, "Harvested connected tree", current);
                                }
                                return null;
                            }

                            BlockPos dropTarget = nearestLogDrop(current.level, current.player, start);
                            if (dropTarget == null) {
                                dropTarget = start;
                            }
                            if (!dropTarget.equals(collectionTarget)) {
                                collectionTarget = dropTarget;
                                collectionIdleTicks = 0;
                                baritone.getCustomGoalProcess().setGoalAndPath(
                                        new GoalNear(collectionTarget, 0));
                                return null;
                            }
                            boolean collectionNavigationActive = baritone.getCustomGoalProcess().isActive()
                                    || baritone.getPathingBehavior().getInProgress().isPresent()
                                    || baritone.getPathingBehavior().hasPath();
                            if (collectionNavigationActive) {
                                collectionIdleTicks = 0;
                                return null;
                            }
                            if (++collectionIdleTicks >= 10) {
                                collectionIdleTicks = 0;
                                BlockPos blockingLeaf = visibleLeafInCorridor(
                                        current.level, current.player, dropTarget, effectivePickReach(current));
                                if (blockingLeaf != null && clearedLeaves < MAX_OBSTRUCTING_LEAVES) {
                                    baritone.getPathingBehavior().cancelEverything();
                                    collectionTarget = null;
                                    try {
                                        mining = WorldActions.mineBlock(
                                                blockingLeaf, LEAF_SELECTOR, 300).start(tickContext);
                                        clearedLeaves++;
                                    } catch (Exception exception) {
                                        return finish(false,
                                                "Unable to clear a leaf blocking drop collection: " + exception,
                                                current);
                                    }
                                    return null;
                                }
                                collectionTarget = null;
                            }
                            if (collectionTicks < 1200) {
                                return null;
                            }
                            if (collected < minimumDrops) {
                                return finish(false, "Tree was removed but expected drops were not collected", current);
                            }
                            return finish(true, "Harvested connected tree", current);
                        }

                        if (awaitingRetryMove) {
                            boolean retryNavActive = baritone.getCustomGoalProcess().isActive()
                                    || baritone.getPathingBehavior().getInProgress().isPresent()
                                    || baritone.getPathingBehavior().hasPath();
                            boolean movedCloser = retryStartPosition != null
                                    && current.player.position().distanceTo(retryStartPosition) >= 0.4D;
                            if (movedCloser || !retryNavActive) {
                                awaitingRetryMove = false;
                                retryStartPosition = null;
                            }
                        }

                        double pickReach = effectivePickReach(current);
                        BlockPos reachable = (retryNavigationRadius >= 0 || awaitingRetryMove)
                                ? null
                                : remaining.stream()
                                        .filter(pos -> hasVisibleAimPoint(current.level, current.player, pos, pickReach))
                                        .findFirst()
                                        .orElse(null);
                        if (reachable != null) {
                            baritone.getPathingBehavior().cancelEverything();
                            navigationTarget = null;
                            try {
                                mining = WorldActions.mineBlock(reachable, LOG_SELECTOR, 300).start(tickContext);
                            } catch (Exception exception) {
                                return finish(false, "Unable to start verified tree mining: " + exception, current);
                            }
                            return null;
                        }

                        BlockPos obstructed = remaining.stream()
                                .filter(pos -> current.player.getEyePosition().distanceTo(
                                        WorldInspector.targetPoint(
                                                current.level, pos, current.level.getBlockState(pos))) <= pickReach + 0.5D)
                                .findFirst()
                                .orElse(null);
                        if (obstructed != null && clearedLeaves < MAX_OBSTRUCTING_LEAVES) {
                            Vec3 target = WorldInspector.targetPoint(
                                    current.level, obstructed, current.level.getBlockState(obstructed));
                            BlockPos blocker = WorldInspector.firstBlockingBlock(
                                            current.level, current.player, target)
                                    .orElse(null);
                            if (blocker != null
                                    && current.level.getBlockState(blocker).is(BlockTags.LEAVES)
                                    && hasVisibleAimPoint(current.level, current.player, blocker, pickReach)) {
                                baritone.getPathingBehavior().cancelEverything();
                                navigationTarget = null;
                                try {
                                    mining = WorldActions.mineBlock(blocker, LEAF_SELECTOR, 300).start(tickContext);
                                    clearedLeaves++;
                                } catch (Exception exception) {
                                    return finish(false,
                                            "Unable to clear an obstructing tree leaf: " + exception, current);
                                }
                                return null;
                            }
                        }

                        BlockPos next = remaining.get(0);
                        if (!next.equals(navigationTarget)) {
                            navigationTarget = next;
                            if (retryNavigationRadius >= 0) {
                                navigationRadius = retryNavigationRadius;
                                retryNavigationRadius = -1;
                                awaitingRetryMove = true;
                            } else {
                                navigationRadius = 2;
                            }
                            navigationIdleTicks = 0;
                            BlockPos groundLevelTarget = new BlockPos(
                                    next.getX(), current.player.blockPosition().getY(), next.getZ());
                            baritone.getCustomGoalProcess().setGoalAndPath(
                                    new GoalNear(groundLevelTarget, navigationRadius));
                        } else {
                            boolean active = baritone.getCustomGoalProcess().isActive();
                            boolean calculating = baritone.getPathingBehavior().getInProgress().isPresent();
                            boolean hasPath = baritone.getPathingBehavior().hasPath();
                            if (!active && !calculating && !hasPath) {
                                navigationIdleTicks++;
                                if (navigationIdleTicks >= 20) {
                                    if (navigationRadius < 6) {
                                        navigationRadius += 2;
                                        navigationIdleTicks = 0;
                                        BlockPos groundLevelTarget = new BlockPos(
                                                next.getX(), current.player.blockPosition().getY(), next.getZ());
                                        baritone.getCustomGoalProcess().setGoalAndPath(
                                                new GoalNear(groundLevelTarget, navigationRadius));
                                    } else {
                                        return finish(false, "No safe path reached the next tree log", current);
                                    }
                                }
                            } else {
                                navigationIdleTicks = 0;
                            }
                        }
                        return null;
                    }

                    @Override
                    public void cancel(ControlContext cancelContext) {
                        if (mining != null) {
                            mining.cancel(cancelContext);
                        }
                        cleanup();
                    }

                    private ActionOutcome finish(boolean success, String message, Minecraft current) {
                        long remainingCount = current.level == null ? targets.size() : targets.stream()
                                .filter(pos -> WorldInspector.matchesSelector(current.level.getBlockState(pos), LOG_SELECTOR))
                                .count();
                        int after = current.player == null ? beforeLogs : countLogs(current.player);
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("start", position(start));
                        data.put("origin", position(origin));
                        data.put("targetLogs", targets.size());
                        data.put("remainingLogs", remainingCount);
                        data.put("logItemsBefore", beforeLogs);
                        data.put("logItemsAfter", after);
                        data.put("collectedDelta", after - beforeLogs);
                        data.put("clearedLeaves", clearedLeaves);
                        data.put("elapsedTicks", elapsedTicks);
                        cleanup();
                        return new ActionOutcome(success, message, data);
                    }

                    private void cleanup() {
                        if (cleanedUp) {
                            return;
                        }
                        cleanedUp = true;
                        integration.stop();
                        integration.applyPolicy();
                    }
                };
            }
        };
    }

    private static int countLogs(LocalPlayer player) {
        int count = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (!stack.isEmpty() && stack.getItem() instanceof BlockItem blockItem
                    && blockItem.getBlock().defaultBlockState().is(BlockTags.LOGS)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static String itemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        var id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return id == null ? "" : id.toString();
    }

    private static BlockPos nearestLogDrop(ClientLevel level, LocalPlayer player, BlockPos treeBase) {
        ItemEntity nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (var entity : level.entitiesForRendering()) {
            if (!(entity instanceof ItemEntity itemEntity)
                    || !itemEntity.isAlive()
                    || !isLogStack(itemEntity.getItem())
                    || itemEntity.distanceToSqr(Vec3.atCenterOf(treeBase)) > 64.0D) {
                continue;
            }
            double distance = player.distanceToSqr(itemEntity);
            if (distance < nearestDistance) {
                nearest = itemEntity;
                nearestDistance = distance;
            }
        }
        return nearest == null ? null : nearest.blockPosition();
    }

    private static double effectivePickReach(Minecraft current) {
        double raw = current != null && current.gameMode != null ? current.gameMode.getPickRange() : 4.5D;
        return Math.max(3.0D, raw - 0.1D);
    }

    private static boolean hasVisibleAimPoint(ClientLevel level, LocalPlayer player, BlockPos pos, double maxReach) {
        BlockState state = level.getBlockState(pos);
        Vec3 eye = player.getEyePosition();
        for (Vec3 point : WorldActions.candidateAimPoints(level, pos, state, eye)) {
            if (eye.distanceTo(point) <= maxReach && WorldInspector.isBlockVisible(level, player, pos, point)) {
                return true;
            }
        }
        return false;
    }

    private static BlockPos visibleLeafInCorridor(
            ClientLevel level,
            LocalPlayer player,
            BlockPos target,
            double pickReach
    ) {
        BlockPos playerPos = player.blockPosition();
        int minX = Math.min(playerPos.getX(), target.getX()) - 1;
        int maxX = Math.max(playerPos.getX(), target.getX()) + 1;
        int minY = Math.min(playerPos.getY(), target.getY()) + 1;
        int maxY = Math.max(playerPos.getY(), target.getY()) + 2;
        int minZ = Math.min(playerPos.getZ(), target.getZ()) - 1;
        int maxZ = Math.max(playerPos.getZ(), target.getZ()) + 1;
        BlockPos nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                        continue;
                    }
                    var state = level.getBlockState(pos);
                    if (!state.is(BlockTags.LEAVES)) {
                        continue;
                    }
                    Vec3 point = WorldInspector.targetPoint(level, pos, state);
                    double distance = player.getEyePosition().distanceToSqr(point);
                    if (distance >= nearestDistance || !hasVisibleAimPoint(level, player, pos, pickReach)) {
                        continue;
                    }
                    nearest = pos;
                    nearestDistance = distance;
                }
            }
        }
        return nearest;
    }

    private static boolean isLogStack(ItemStack stack) {
        return !stack.isEmpty()
                && stack.getItem() instanceof BlockItem blockItem
                && blockItem.getBlock().defaultBlockState().is(BlockTags.LOGS);
    }

    private static Map<String, Integer> position(BlockPos pos) {
        return Map.of("x", pos.getX(), "y", pos.getY(), "z", pos.getZ());
    }

    private static void requireWorld(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
            throw new IllegalStateException("A playable world is required");
        }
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

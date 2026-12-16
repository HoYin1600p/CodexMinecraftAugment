package com.hoyin1600p.cma.edition.actions;

import com.google.gson.JsonObject;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.baritone.BaritoneService;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Edition port of root {@code HarvestActions.harvestTree}. Navigates with {@link BaritoneService},
 * delegates block mining to each edition's tested {@code world.mine.block} action, checks tool identity
 * via {@code getItem() == requiredItem}, counts logs only in the 36 main inventory slots, retries
 * mining only on {@code "No visible face of "}, and forwards cancel to any active delegated mining run.
 */
public final class TreeHarvestAction {
    public static final String LOG_SELECTOR = "#minecraft:logs";
    public static final String LEAF_SELECTOR = "#minecraft:leaves";
    public static final String MINE_RETRY_PREFIX = "No visible face of ";
    static final int MAX_TREE_BASE_VERTICAL_DELTA = 4;
    static final int MAX_OBSTRUCTING_LEAVES = 64;
    public static final int MAX_MINING_RETRIES = 3;
    public static final int MINE_MAX_TICKS = 300;
    static final int MAX_SEARCH_RADIUS = 128;

    private TreeHarvestAction() {
    }

    static EditionAction create(
            BaritoneService service,
            Function<JsonObject, EditionAction> mineDelegate,
            int searchRadius,
            int maximumLogs,
            int minimumDrops
    ) {
        validateArguments(searchRadius, maximumLogs, minimumDrops);
        return new SimpleAction("world.harvest.tree", "Harvest one bounded connected tree", context -> {
            Minecraft minecraft = context.minecraft();
            if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
                throw new IllegalStateException("A playable world is required");
            }
            if (!minecraft.gameMode.getPlayerMode().getName().equalsIgnoreCase("survival")) {
                throw new IllegalStateException("Tree harvesting requires survival mode so broken logs create drops");
            }
            LocalPlayer player = minecraft.player;
            ItemStack initialStack = player.getMainHandItem();
            if (initialStack.isEmpty()) {
                throw new IllegalStateException("Tree harvesting requires a selected tool");
            }
            Item requiredItem = initialStack.getItem();
            String requiredToolLabel = String.valueOf(Describe.item(initialStack).get("item"));

            BaritoneService.Backend backend = service.requireBackend();
            ClientLevel level = minecraft.level;
            BlockPos origin = player.blockPosition();
            BlockPos start = HarvestGeometry.nearestSupportedLog(
                            level, player, searchRadius, MAX_TREE_BASE_VERTICAL_DELTA)
                    .orElseThrow(() -> new IllegalStateException("No loaded supported tree trunk was found within "
                            + searchRadius + " blocks and " + MAX_TREE_BASE_VERTICAL_DELTA + " vertical blocks"));
            List<BlockPos> targets = HarvestGeometry.connectedLogs(level, start, maximumLogs);
            if (targets.isEmpty()) {
                throw new IllegalStateException("The selected log is no longer part of a loaded tree");
            }
            int beforeLogs = HarvestGeometry.countMainInventoryLogs(player);
            service.applyPolicy(backend);
            backend.stop();

            return new ActionRun() {
                private int elapsedTicks;
                private BlockPos navigationTarget;
                private int navigationRadius = 2;
                private int navigationIdleTicks;
                private boolean collectingDrops;
                private int collectionTicks;
                private int unchangedCollectionTicks;
                private int collectionIdleTicks;
                private int lastCollectedLogs;
                private int clearedLeaves;
                private BlockPos collectionTarget;
                private ActionRun mining;
                private int miningRetries;
                private boolean cleanedUp;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    elapsedTicks++;
                    Minecraft current = tickContext.minecraft();
                    if (current.player == null || current.level == null || !current.player.isAlive()) {
                        return finish(false, "Player or world became unavailable during tree harvest", current, tickContext);
                    }
                    if (ClientCompat.screen(current) != null) {
                        return finish(false, "A screen opened during tree harvest", current, tickContext);
                    }
                    if (current.player.position().distanceTo(Vec3.atCenterOf(origin)) > searchRadius + 8.0D) {
                        return finish(false, "Tree harvest left its bounded work area", current, tickContext);
                    }
                    if (elapsedTicks > service.policy().navigationTimeoutTicks()) {
                        return finish(false, "Tree harvest timed out", current, tickContext);
                    }

                    if (!collectingDrops) {
                        ItemStack currentMainHand = current.player.getMainHandItem();
                        if (!isRequiredToolHeld(requiredItem, currentMainHand.getItem(), currentMainHand.isEmpty())) {
                            return finish(false, "Required harvesting tool was lost or changed: " + requiredToolLabel,
                                    current, tickContext);
                        }
                    }

                    if (mining != null) {
                        try {
                            ActionOutcome outcome = mining.tick(tickContext);
                            if (outcome == null) {
                                return null;
                            }
                            mining = null;
                            if (!outcome.success()) {
                                if (shouldRetryMiningFailure(outcome.message(), miningRetries)) {
                                    miningRetries++;
                                    navigationTarget = null;
                                    collectionTarget = null;
                                    return null;
                                }
                                return finish(false, "Tree mining failed: " + outcome.message(), current, tickContext);
                            }
                            miningRetries = 0;
                        } catch (Exception exception) {
                            mining = null;
                            return finish(false, "Tree mining failed: " + exception, current, tickContext);
                        }
                        return null;
                    }

                    List<BlockPos> remaining = targets.stream()
                            .filter(pos -> current.level.isLoaded(pos))
                            .filter(pos -> current.level.getBlockState(pos).is(BlockTags.LOGS))
                            .sorted(Comparator.comparingDouble(
                                    pos -> current.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos))))
                            .toList();
                    if (!remaining.isEmpty()) {
                        ItemStack currentMainHand = current.player.getMainHandItem();
                        if (!isRequiredToolHeld(requiredItem, currentMainHand.getItem(), currentMainHand.isEmpty())) {
                            return finish(false, "Required harvesting tool was lost or changed: " + requiredToolLabel,
                                    current, tickContext);
                        }
                    }
                    if (remaining.isEmpty()) {
                        return tickDropCollection(current, tickContext);
                    }

                    BlockPos reachable = remaining.stream()
                            .filter(pos -> {
                                Vec3 point = HarvestGeometry.targetPoint(
                                        current.level, pos, current.level.getBlockState(pos));
                                return HarvestGeometry.isWithinReach(current.player, point)
                                        && HarvestGeometry.isBlockVisible(current.level, current.player, pos, point);
                            })
                            .findFirst()
                            .orElse(null);
                    if (reachable != null) {
                        backend.stop();
                        navigationTarget = null;
                        try {
                            mining = startDelegatedMine(mineDelegate, reachable, LOG_SELECTOR, tickContext);
                        } catch (Exception exception) {
                            return finish(false, "Unable to start verified tree mining: " + exception, current, tickContext);
                        }
                        return null;
                    }

                    BlockPos obstructed = remaining.stream()
                            .filter(pos -> HarvestGeometry.isWithinReach(
                                    current.player,
                                    HarvestGeometry.targetPoint(current.level, pos, current.level.getBlockState(pos))))
                            .findFirst()
                            .orElse(null);
                    if (obstructed != null && clearedLeaves < MAX_OBSTRUCTING_LEAVES) {
                        Vec3 targetPoint = HarvestGeometry.targetPoint(
                                current.level, obstructed, current.level.getBlockState(obstructed));
                        BlockPos blocker = HarvestGeometry.firstBlockingBlock(current.level, current.player, targetPoint)
                                .orElse(null);
                        if (blocker != null && current.level.getBlockState(blocker).is(BlockTags.LEAVES)) {
                            backend.stop();
                            navigationTarget = null;
                            try {
                                mining = startDelegatedMine(mineDelegate, blocker, LEAF_SELECTOR, tickContext);
                                clearedLeaves++;
                            } catch (Exception exception) {
                                return finish(false, "Unable to clear an obstructing tree leaf: " + exception,
                                        current, tickContext);
                            }
                            return null;
                        }
                    }

                    BlockPos next = remaining.get(0);
                    if (!next.equals(navigationTarget)) {
                        navigationTarget = next;
                        navigationRadius = 2;
                        navigationIdleTicks = 0;
                        backend.setGoalNear(next.getX(), current.player.blockPosition().getY(), next.getZ(),
                                navigationRadius);
                    } else {
                        boolean active = backend.isGoalActive();
                        boolean calculating = backend.isCalculating();
                        boolean hasPath = backend.hasPath();
                        if (!active && !calculating && !hasPath) {
                            navigationIdleTicks++;
                            if (navigationIdleTicks >= 20) {
                                if (navigationRadius < 6) {
                                    navigationRadius += 2;
                                    navigationIdleTicks = 0;
                                    backend.setGoalNear(next.getX(), current.player.blockPosition().getY(), next.getZ(),
                                            navigationRadius);
                                } else {
                                    return finish(false, "No safe path reached the next tree log", current, tickContext);
                                }
                            }
                        } else {
                            navigationIdleTicks = 0;
                        }
                    }
                    return null;
                }

                private ActionOutcome tickDropCollection(Minecraft current, ActionContext tickContext) {
                    if (!collectingDrops) {
                        collectingDrops = true;
                        collectionTicks = 0;
                        unchangedCollectionTicks = 0;
                        lastCollectedLogs = HarvestGeometry.countMainInventoryLogs(current.player) - beforeLogs;
                        return null;
                    }

                    collectionTicks++;
                    int collected = HarvestGeometry.countMainInventoryLogs(current.player) - beforeLogs;
                    if (collected != lastCollectedLogs) {
                        lastCollectedLogs = collected;
                        unchangedCollectionTicks = 0;
                    } else {
                        unchangedCollectionTicks++;
                    }
                    if (collected >= minimumDrops) {
                        backend.stop();
                        if (unchangedCollectionTicks >= 10) {
                            return finish(true, "Harvested connected tree", current, tickContext);
                        }
                        return null;
                    }

                    BlockPos dropTarget = HarvestGeometry.nearestLogDrop(current.level, current.player, start);
                    if (dropTarget == null) {
                        dropTarget = start;
                    }
                    if (!dropTarget.equals(collectionTarget)) {
                        collectionTarget = dropTarget;
                        collectionIdleTicks = 0;
                        backend.setGoalNear(collectionTarget.getX(), collectionTarget.getY(), collectionTarget.getZ(), 0);
                        return null;
                    }
                    boolean collectionNavigationActive = backend.isGoalActive()
                            || backend.isCalculating()
                            || backend.hasPath();
                    if (collectionNavigationActive) {
                        collectionIdleTicks = 0;
                        return null;
                    }
                    if (++collectionIdleTicks >= 10) {
                        collectionIdleTicks = 0;
                        BlockPos blockingLeaf = HarvestGeometry.visibleLeafInCorridor(
                                current.level, current.player, dropTarget);
                        if (blockingLeaf != null && clearedLeaves < MAX_OBSTRUCTING_LEAVES) {
                            backend.stop();
                            collectionTarget = null;
                            try {
                                mining = startDelegatedMine(mineDelegate, blockingLeaf, LEAF_SELECTOR, tickContext);
                                clearedLeaves++;
                            } catch (Exception exception) {
                                return finish(false, "Unable to clear a leaf blocking drop collection: " + exception,
                                        current, tickContext);
                            }
                            return null;
                        }
                        collectionTarget = null;
                    }
                    if (collectionTicks < 1200) {
                        return null;
                    }
                    if (collected < minimumDrops) {
                        return finish(false, "Tree was removed but expected drops were not collected",
                                current, tickContext);
                    }
                    return finish(true, "Harvested connected tree", current, tickContext);
                }

                @Override
                public void cancel(ActionContext cancelContext) {
                    ActionRun activeMining = this.mining;
                    this.mining = null;
                    cancelActiveMining(activeMining, cancelContext, this::cleanup);
                }

                private ActionOutcome finish(boolean success, String message, Minecraft current, ActionContext tickContext) {
                    ActionRun activeMining = this.mining;
                    this.mining = null;
                    long remainingCount = current.level == null ? targets.size() : targets.stream()
                            .filter(pos -> current.level.isLoaded(pos)
                                    && current.level.getBlockState(pos).is(BlockTags.LOGS))
                            .count();
                    int after = current.player == null
                            ? beforeLogs
                            : HarvestGeometry.countMainInventoryLogs(current.player);
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("start", Describe.position(start));
                    data.put("origin", Describe.position(origin));
                    data.put("targetLogs", targets.size());
                    data.put("remainingLogs", remainingCount);
                    data.put("logItemsBefore", beforeLogs);
                    data.put("logItemsAfter", after);
                    data.put("collectedDelta", after - beforeLogs);
                    data.put("clearedLeaves", clearedLeaves);
                    data.put("elapsedTicks", elapsedTicks);
                    cancelActiveMining(activeMining, tickContext, this::cleanup);
                    return new ActionOutcome(success, message, data);
                }

                private void cleanup() {
                    if (cleanedUp) {
                        return;
                    }
                    cleanedUp = true;
                    service.stopIfPresent();
                    try {
                        service.applyPolicy(backend);
                    } catch (RuntimeException ignored) {
                        // Best-effort policy restore during cleanup.
                    }
                }
            };
        });
    }

    public static void validateArguments(int searchRadius, int maximumLogs, int minimumDrops) {
        if (searchRadius < 1 || searchRadius > MAX_SEARCH_RADIUS) {
            throw new IllegalArgumentException("Tree search radius is outside the configured block scan limit");
        }
        if (maximumLogs < 1 || maximumLogs > 256 || minimumDrops < 0 || minimumDrops > maximumLogs) {
            throw new IllegalArgumentException("Tree harvest limits are invalid");
        }
    }

    public static boolean isRequiredToolHeld(Object requiredItem, Object currentItem, boolean currentEmpty) {
        return requiredItem != null && !currentEmpty && currentItem == requiredItem;
    }

    public static boolean shouldRetryMiningFailure(String message, int retriesUsed) {
        return message != null && message.startsWith(MINE_RETRY_PREFIX) && retriesUsed < MAX_MINING_RETRIES;
    }

    public static void cancelActiveMining(ActionRun mining, ActionContext context, Runnable cleanup) {
        try {
            if (mining != null) {
                mining.cancel(context);
            }
        } finally {
            if (cleanup != null) {
                cleanup.run();
            }
        }
    }

    public static JsonObject mineArguments(BlockPos pos, String expectedSelector) {
        JsonObject arguments = new JsonObject();
        arguments.addProperty("x", pos.getX());
        arguments.addProperty("y", pos.getY());
        arguments.addProperty("z", pos.getZ());
        arguments.addProperty("expectedSelector", expectedSelector);
        arguments.addProperty("maximumTicks", MINE_MAX_TICKS);
        return arguments;
    }

    private static ActionRun startDelegatedMine(
            Function<JsonObject, EditionAction> mineDelegate,
            BlockPos pos,
            String expectedSelector,
            ActionContext context
    ) throws Exception {
        return mineDelegate.apply(mineArguments(pos, expectedSelector)).start(context);
    }
}

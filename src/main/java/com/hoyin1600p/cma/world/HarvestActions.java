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
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class HarvestActions {
    private static final String LOG_SELECTOR = "#minecraft:logs";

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
                ClientLevel level = minecraft.level;
                BlockPos origin = player.blockPosition();
                BlockPos start = WorldInspector.nearestBlock(minecraft, LOG_SELECTOR, searchRadius)
                        .orElseThrow(() -> new IllegalStateException("No loaded tree log was found within "
                                + searchRadius + " blocks"));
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
                    private int settleTicks;
                    private BlockPos navigationTarget;
                    private ActionExecution mining;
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

                        List<BlockPos> remaining = targets.stream()
                                .filter(pos -> current.level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4))
                                .filter(pos -> WorldInspector.matchesSelector(current.level.getBlockState(pos), LOG_SELECTOR))
                                .sorted(java.util.Comparator.comparingDouble(
                                        pos -> current.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos))))
                                .toList();
                        if (remaining.isEmpty()) {
                            settleTicks++;
                            if (settleTicks < 20) {
                                return null;
                            }
                            int collected = countLogs(current.player) - beforeLogs;
                            if (collected < minimumDrops) {
                                return finish(false, "Tree was removed but expected drops were not collected", current);
                            }
                            return finish(true, "Harvested connected tree", current);
                        }

                        if (mining != null) {
                            try {
                                ActionOutcome outcome = mining.tick(tickContext);
                                if (outcome == null) {
                                    return null;
                                }
                                mining = null;
                                if (!outcome.success()) {
                                    return finish(false, "Tree mining failed: " + outcome.message(), current);
                                }
                            } catch (Exception exception) {
                                return finish(false, "Tree mining failed: " + exception, current);
                            }
                            return null;
                        }

                        BlockPos reachable = remaining.stream()
                                .filter(pos -> current.player.getEyePosition().distanceTo(
                                        WorldInspector.targetPoint(current.level, pos, current.level.getBlockState(pos))) <= 4.75D)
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

                        BlockPos next = remaining.get(0);
                        if (!next.equals(navigationTarget)) {
                            navigationTarget = next;
                            baritone.getCustomGoalProcess().setGoalAndPath(new GoalNear(next, 2));
                        } else {
                            boolean active = baritone.getCustomGoalProcess().isActive();
                            boolean calculating = baritone.getPathingBehavior().getInProgress().isPresent();
                            boolean hasPath = baritone.getPathingBehavior().hasPath();
                            if (!active && !calculating && !hasPath) {
                                return finish(false, "No safe path reached the next tree log", current);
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

package com.hoyin1600p.cma.baritone;

import baritone.api.IBaritone;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalNear;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.Map;

public final class BaritoneActions {
    private BaritoneActions() {
    }

    public static ControlAction navigateTo(BaritoneIntegration integration, BlockPos target, int radius) {
        return navigateTo(integration, target, radius, radius);
    }

    public static ControlAction navigateTo(
            BaritoneIntegration integration,
            BlockPos target,
            int radius,
            int maximumFallbackRadius
    ) {
        if (radius < 0) {
            throw new IllegalArgumentException("Radius must not be negative");
        }
        if (maximumFallbackRadius < radius || maximumFallbackRadius > 128) {
            throw new IllegalArgumentException("maximumFallbackRadius must be between radius and 128");
        }
        return new DescribedAction(
                "baritone.navigate",
                "Navigate to " + target.toShortString() + " within " + radius + " block(s)",
                context -> {
                    Minecraft minecraft = context.minecraft();
                    if (minecraft.player == null || minecraft.level == null) {
                        throw new IllegalStateException("A player and world are required for Baritone navigation");
                    }

                    IBaritone baritone = integration.requirePrimary();
                    integration.applyPolicy();
                    baritone.getPathingBehavior().cancelEverything();
                    Goal[] goal = {radius == 0 ? new GoalBlock(target) : new GoalNear(target, radius)};
                    int[] activeRadius = {radius};
                    ResourceKey<Level> startingDimension = minecraft.level.dimension();
                    baritone.getCustomGoalProcess().setGoalAndPath(goal[0]);

                    return new ActionExecution() {
                        private int elapsedTicks;

                        @Override
                        public ActionOutcome tick(ControlContext tickContext) {
                            elapsedTicks++;
                            Minecraft current = tickContext.minecraft();
                            if (current.player == null || current.level == null) {
                                integration.stop();
                                return ActionOutcome.failure("Player or world became unavailable during navigation");
                            }
                            if (!current.player.isAlive()) {
                                integration.stop();
                                return ActionOutcome.failure("Player died during navigation");
                            }
                            if (current.screen != null) {
                                integration.stop();
                                return ActionOutcome.failure("A screen opened during navigation");
                            }
                            if (!current.level.dimension().equals(startingDimension)) {
                                integration.stop();
                                return ActionOutcome.failure("Dimension changed during navigation");
                            }
                            if (elapsedTicks > CmaConfig.BARITONE_NAVIGATION_TIMEOUT_TICKS.get()) {
                                integration.stop();
                                Map<String, Object> data = integration.navigationData(current, target, radius);
                                data.put("elapsedTicks", elapsedTicks);
                                return new ActionOutcome(false, "Baritone navigation timed out", data);
                            }

                            BlockPos position = current.player.blockPosition();
                            if (goal[0].isInGoal(position.getX(), position.getY(), position.getZ())) {
                                integration.stop();
                                Map<String, Object> data = integration.navigationData(current, target, activeRadius[0]);
                                data.put("requestedRadius", radius);
                                data.put("fallbackUsed", activeRadius[0] != radius);
                                data.put("elapsedTicks", elapsedTicks);
                                return ActionOutcome.success("Baritone reached the navigation goal", data);
                            }

                            boolean active = baritone.getCustomGoalProcess().isActive();
                            boolean calculating = baritone.getPathingBehavior().getInProgress().isPresent();
                            boolean hasPath = baritone.getPathingBehavior().hasPath();
                            if (elapsedTicks > 2 && !active && !calculating && !hasPath) {
                                if (activeRadius[0] < maximumFallbackRadius) {
                                    activeRadius[0]++;
                                    goal[0] = new GoalNear(target, activeRadius[0]);
                                    baritone.getCustomGoalProcess().setGoalAndPath(goal[0]);
                                    return null;
                                }
                                Map<String, Object> data = integration.navigationData(current, target, activeRadius[0]);
                                data.put("requestedRadius", radius);
                                data.put("maximumFallbackRadius", maximumFallbackRadius);
                                data.put("elapsedTicks", elapsedTicks);
                                return new ActionOutcome(false, "Baritone could not reach the navigation goal", data);
                            }
                            return null;
                        }

                        @Override
                        public void cancel(ControlContext cancelContext) {
                            integration.stop();
                        }
                    };
                }
        );
    }

    public static ControlAction stop(BaritoneIntegration integration) {
        return immediate(
                "baritone.stop",
                "Stop all Baritone pathing",
                context -> ActionOutcome.success(
                        integration.stop() ? "Stopped Baritone pathing" : "Baritone had no active path"
                )
        );
    }

    public static ControlAction applyPolicy(BaritoneIntegration integration) {
        return immediate(
                "baritone.policy",
                "Apply CMA Baritone policy",
                context -> {
                    integration.requirePrimaryForPolicy();
                    CmaConfig.reloadFromDisk();
                    BaritonePolicy policy = integration.currentPolicy();
                    applyPolicyWithGuardedStop(
                            policy.enabled(),
                            integration::stop,
                            () -> integration.applyPolicy(policy)
                    );
                    return ActionOutcome.success("Applied CMA Baritone policy", policy.asStatusMap());
                }
        );
    }

    static void applyPolicyWithGuardedStop(boolean enabled, Runnable stopOperation, Runnable applyOperation) {
        Throwable stopError = null;
        if (!enabled) {
            try {
                stopOperation.run();
            } catch (Throwable failure) {
                stopError = failure;
            }
        }
        try {
            applyOperation.run();
        } catch (Throwable policyFailure) {
            if (stopError != null) {
                policyFailure.addSuppressed(stopError);
            }
            throw propagatePolicyFailure(policyFailure);
        }
        if (stopError != null) {
            throw propagatePolicyFailure(stopError);
        }
    }

    private static RuntimeException propagatePolicyFailure(Throwable failure) {
        if (failure instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        return new IllegalStateException("Baritone policy application failed", failure);
    }

    public static ControlAction status(BaritoneIntegration integration) {
        return immediate(
                "baritone.status",
                "Read embedded Baritone runtime, pathing and policy state",
                context -> ActionOutcome.success(
                        "Read Baritone status",
                        integration.statusMap()
                )
        );
    }

    private static ControlAction immediate(String type, String description, ImmediateOperation operation) {
        return new DescribedAction(type, description, context -> new ActionExecution() {
            private boolean complete;

            @Override
            public ActionOutcome tick(ControlContext tickContext) throws Exception {
                if (complete) {
                    return ActionOutcome.failure("Immediate Baritone action was ticked more than once");
                }
                complete = true;
                return operation.run(tickContext);
            }
        });
    }

    @FunctionalInterface
    private interface ImmediateOperation {
        ActionOutcome run(ControlContext context) throws Exception;
    }

    private record DescribedAction(String type, String describe, Starter starter) implements ControlAction {
        @Override
        public ActionExecution start(ControlContext context) throws Exception {
            return starter.start(context);
        }
    }

    @FunctionalInterface
    private interface Starter {
        ActionExecution start(ControlContext context) throws Exception;
    }
}

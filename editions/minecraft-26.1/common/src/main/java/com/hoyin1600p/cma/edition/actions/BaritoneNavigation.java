package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.baritone.BaritoneService;
import com.hoyin1600p.cma.edition.baritone.NavigationFallback;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

import java.util.Map;

/**
 * Edition port of root {@code BaritoneActions.navigateTo}: checks {@link BaritoneService#requireBackend()}
 * before applying policy, enforces all 5 safety guards, uses {@link NavigationFallback} for fallback
 * radius progression and timeout, and stops Baritone on completion or cancel.
 */
final class BaritoneNavigation {
    private BaritoneNavigation() {
    }

    static EditionAction navigateTo(BaritoneService service, BlockPos target, int radius) {
        return navigateTo(service, target, radius, radius);
    }

    static EditionAction navigateTo(
            BaritoneService service,
            BlockPos target,
            int radius,
            int maximumFallbackRadius
    ) {
        if (radius < 0) {
            throw new IllegalArgumentException("Radius must not be negative");
        }
        if (maximumFallbackRadius < radius || maximumFallbackRadius > NavigationFallback.MAX_RADIUS) {
            throw new IllegalArgumentException(
                    "maximumFallbackRadius must be between radius and " + NavigationFallback.MAX_RADIUS);
        }
        BlockPos goalTarget = target.immutable();
        return new SimpleAction(
                "baritone.goto",
                "Navigate to " + goalTarget.toShortString() + " within " + radius + " block(s)",
                context -> {
                    Minecraft minecraft = context.minecraft();
                    if (minecraft.player == null || minecraft.level == null) {
                        throw new IllegalStateException("A player and world are required for Baritone navigation");
                    }

                    BaritoneService.Backend backend = service.requireBackend();
                    service.applyPolicy(backend);
                    backend.stop();

                    ResourceKey<Level> startingDimension = minecraft.level.dimension();
                    NavigationFallback fallback = new NavigationFallback(
                            radius, maximumFallbackRadius, service.policy().navigationTimeoutTicks());
                    setGoal(backend, goalTarget, radius);

                    return new ActionRun() {
                        @Override
                        public ActionOutcome tick(ActionContext tickContext) {
                            Minecraft current = tickContext.minecraft();
                            if (current.player == null || current.level == null) {
                                service.stopIfPresent();
                                return ActionOutcome.failure("Player or world became unavailable during navigation");
                            }
                            if (!current.player.isAlive()) {
                                service.stopIfPresent();
                                return ActionOutcome.failure("Player died during navigation");
                            }
                            if (ClientCompat.screen(current) != null) {
                                service.stopIfPresent();
                                return ActionOutcome.failure("A screen opened during navigation");
                            }
                            if (!current.level.dimension().equals(startingDimension)) {
                                service.stopIfPresent();
                                return ActionOutcome.failure("Dimension changed during navigation");
                            }

                            BlockPos position = new BlockPos(
                                    Mth.floor(current.player.getX()),
                                    Mth.floor(current.player.getY()),
                                    Mth.floor(current.player.getZ())
                            );
                            boolean inGoal = backend.isInGoal(position.getX(), position.getY(), position.getZ());
                            NavigationFallback.Decision decision = fallback.tick(
                                    inGoal, backend.isGoalActive(), backend.isCalculating(), backend.hasPath());

                            return switch (decision) {
                                case TIMED_OUT -> {
                                    service.stopIfPresent();
                                    Map<String, Object> data = service.navigationData(current, goalTarget, radius);
                                    data.put("elapsedTicks", fallback.elapsedTicks());
                                    yield new ActionOutcome(false, "Baritone navigation timed out", data);
                                }
                                case ARRIVED -> {
                                    service.stopIfPresent();
                                    Map<String, Object> data = service.navigationData(
                                            current, goalTarget, fallback.activeRadius());
                                    data.put("requestedRadius", radius);
                                    data.put("fallbackUsed", fallback.fallbackUsed());
                                    data.put("elapsedTicks", fallback.elapsedTicks());
                                    yield ActionOutcome.success("Baritone reached the navigation goal", data);
                                }
                                case EXPAND_RADIUS -> {
                                    backend.setGoalNear(
                                            goalTarget.getX(), goalTarget.getY(), goalTarget.getZ(),
                                            fallback.activeRadius());
                                    yield null;
                                }
                                case UNREACHABLE -> {
                                    Map<String, Object> data = service.navigationData(
                                            current, goalTarget, fallback.activeRadius());
                                    data.put("requestedRadius", radius);
                                    data.put("maximumFallbackRadius", maximumFallbackRadius);
                                    data.put("elapsedTicks", fallback.elapsedTicks());
                                    yield new ActionOutcome(false, "Baritone could not reach the navigation goal", data);
                                }
                                case CONTINUE -> null;
                            };
                        }

                        @Override
                        public void cancel(ActionContext cancelContext) {
                            service.stopIfPresent();
                        }
                    };
                }
        );
    }

    private static void setGoal(BaritoneService.Backend backend, BlockPos target, int radius) {
        if (radius == 0) {
            backend.setGoalBlock(target.getX(), target.getY(), target.getZ());
        } else {
            backend.setGoalNear(target.getX(), target.getY(), target.getZ(), radius);
        }
    }
}

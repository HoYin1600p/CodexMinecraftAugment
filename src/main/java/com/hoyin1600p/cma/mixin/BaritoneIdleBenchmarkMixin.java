package com.hoyin1600p.cma.mixin;

import baritone.Baritone;
import baritone.api.utils.IPlayerContext;
import baritone.event.GameEventHandler;
import baritone.utils.BlockStateInterface;
import com.hoyin1600p.cma.benchmark.BenchmarkIsolation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Baritone rebuilds its BlockStateInterface on every in-world client tick, copying the whole client chunk cache
 * (thousands of chunk references at render distance 32) even when Baritone is idle. While a CMA benchmark owns the
 * client, Baritone has been stopped and nothing may start it, so the previous interface is reused instead of
 * allocating hundreds of MiB per second inside the frames being measured. Outside benchmarks nothing changes.
 */
@Mixin(value = GameEventHandler.class, remap = false)
abstract class BaritoneIdleBenchmarkMixin {
    @Shadow @Final private Baritone baritone;

    @Redirect(method = "onTick", at = @At(value = "NEW", target = "baritone/utils/BlockStateInterface"),
            remap = false, require = 0)
    private BlockStateInterface cma$reuseWhileBenchmarkIdle(IPlayerContext context, boolean copyLoadedChunks) {
        BlockStateInterface previous = baritone.bsi;
        if (previous != null && BenchmarkIsolation.owned() && idle()) {
            return previous;
        }
        return new BlockStateInterface(context, copyLoadedChunks);
    }

    private boolean idle() {
        return !baritone.getPathingBehavior().isPathing()
                && baritone.getPathingBehavior().getGoal() == null
                && baritone.getPathingControlManager().mostRecentInControl().isEmpty()
                && !baritone.getCustomGoalProcess().isActive()
                && !baritone.getGetToBlockProcess().isActive()
                && !baritone.getMineProcess().isActive()
                && !baritone.getFollowProcess().isActive()
                && !baritone.getExploreProcess().isActive()
                && !baritone.getBuilderProcess().isActive()
                && !baritone.getFarmProcess().isActive();
    }
}

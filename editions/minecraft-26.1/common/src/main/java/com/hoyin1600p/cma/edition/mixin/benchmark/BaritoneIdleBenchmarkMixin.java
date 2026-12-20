package com.hoyin1600p.cma.edition.mixin.benchmark;

import baritone.Baritone;
import baritone.api.utils.IPlayerContext;
import baritone.event.GameEventHandler;
import baritone.utils.BlockStateInterface;
import com.hoyin1600p.cma.benchmark.BenchmarkIsolation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Reuses Baritone's previous {@link BlockStateInterface} on client ticks while a CMA benchmark owns isolation and
 * Baritone is idle, preventing redundant chunk-cache copies during measurement. Outside benchmarks nothing changes.
 */
@Pseudo
@Mixin(value = GameEventHandler.class, remap = false)
abstract class BaritoneIdleBenchmarkMixin {
    @Shadow @Final private Baritone baritone;

    @Redirect(
            method = "onTick",
            at = @At(value = "NEW", target = "baritone/utils/BlockStateInterface"),
            remap = false,
            require = 0
    )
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

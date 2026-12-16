package com.hoyin1600p.cma.edition.baritone;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalNear;
import com.hoyin1600p.cma.baritone.BaritonePolicy;
import com.hoyin1600p.cma.baritone.BaritoneRuntimeUrls;
import com.hoyin1600p.cma.baritone.BaritoneSettingsMapper;
import net.minecraft.core.BlockPos;

import java.net.URL;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * The sole edition class importing {@code baritone.*}. Loaded lazily through {@link BaritoneService}'s
 * holder class only after a class-resource probe confirms Baritone is present on the classpath.
 */
final class BaritoneBackend implements BaritoneService.Backend {
    static volatile boolean loadedForTest;
    static volatile boolean INITIALIZED;

    static {
        loadedForTest = true;
        INITIALIZED = true;
        BaritoneService.markBackendClassInitializedForTest();
    }

    private IBaritone primary;
    private Goal activeGoal;

    @Override
    public BaritoneSettingsMapper.ApplyResult lockdown() {
        Settings settings = BaritoneAPI.getSettings();
        return BaritoneSettingsMapper.lockdown(settings);
    }

    @Override
    public String verifySingleRuntime() throws Exception {
        Enumeration<URL> resources = BaritoneBackend.class.getClassLoader()
                .getResources(BaritoneService.BARITONE_API_RESOURCE);
        List<String> locations = new ArrayList<>();
        while (resources.hasMoreElements()) {
            locations.add(resources.nextElement().toString());
        }
        if (locations.size() != 1) {
            throw new IllegalStateException(BaritoneRuntimeUrls.duplicateRuntimeError(locations));
        }
        return BaritoneRuntimeUrls.containingArchive(locations.get(0));
    }

    @Override
    public void requirePrimary() {
        IBaritone candidate = BaritoneAPI.getProvider().getPrimaryBaritone();
        if (candidate == null) {
            throw new IllegalStateException("Baritone provider returned no primary instance");
        }
        this.primary = candidate;
    }

    @Override
    public BaritoneSettingsMapper.ApplyResult applyPolicy(BaritonePolicy policy) {
        Settings settings = BaritoneAPI.getSettings();
        return BaritoneSettingsMapper.applyPolicy(policy, settings);
    }

    @Override
    public boolean stop() {
        this.activeGoal = null;
        IBaritone baritone = this.primary;
        if (baritone == null) {
            return false;
        }
        return baritone.getPathingBehavior().cancelEverything();
    }

    @Override
    public boolean isPathing() {
        IBaritone baritone = this.primary;
        return baritone != null && baritone.getPathingBehavior().isPathing();
    }

    @Override
    public String goal() {
        IBaritone baritone = this.primary;
        if (baritone == null) {
            return "";
        }
        Goal current = baritone.getPathingBehavior().getGoal();
        return current == null ? "" : current.toString();
    }

    @Override
    public boolean hasPath() {
        IBaritone baritone = this.primary;
        return baritone != null && baritone.getPathingBehavior().hasPath();
    }

    @Override
    public boolean isCalculating() {
        IBaritone baritone = this.primary;
        return baritone != null && baritone.getPathingBehavior().getInProgress().isPresent();
    }

    @Override
    public boolean isGoalActive() {
        IBaritone baritone = this.primary;
        return baritone != null && baritone.getCustomGoalProcess().isActive();
    }

    @Override
    public void setGoalBlock(int x, int y, int z) {
        IBaritone baritone = requireInitializedPrimary();
        Goal goal = new GoalBlock(new BlockPos(x, y, z));
        this.activeGoal = goal;
        baritone.getCustomGoalProcess().setGoalAndPath(goal);
    }

    @Override
    public void setGoalNear(int x, int y, int z, int radius) {
        IBaritone baritone = requireInitializedPrimary();
        Goal goal = new GoalNear(new BlockPos(x, y, z), radius);
        this.activeGoal = goal;
        baritone.getCustomGoalProcess().setGoalAndPath(goal);
    }

    @Override
    public boolean isInGoal(int x, int y, int z) {
        Goal goal = this.activeGoal;
        return goal != null && goal.isInGoal(x, y, z);
    }

    private IBaritone requireInitializedPrimary() {
        IBaritone baritone = this.primary;
        if (baritone == null) {
            throw new IllegalStateException("Baritone primary instance is not initialized");
        }
        return baritone;
    }
}

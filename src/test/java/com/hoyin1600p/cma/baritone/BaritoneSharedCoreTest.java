package com.hoyin1600p.cma.baritone;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.config.CmaConfig;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BaritoneSharedCoreTest {
    @Test
    void policyDefaultsMatchRootConfigAndPreserveStatusKeyOrder() {
        BaritonePolicy defaults = BaritonePolicy.defaults();
        assertTrue(defaults.enabled());
        assertFalse(defaults.allowBreak());
        assertFalse(defaults.allowPlace());
        assertFalse(defaults.allowInventory());
        assertFalse(defaults.allowWaterBucketFall());
        assertFalse(defaults.allowPortals());
        assertFalse(defaults.chatCommands());
        assertFalse(defaults.renderPath());
        assertFalse(defaults.renderGoal());
        assertEquals(12000, defaults.navigationTimeoutTicks());

        assertEquals(defaults.enabled(), specDefault(CmaConfig.BARITONE_ENABLED));
        assertEquals(defaults.allowBreak(), specDefault(CmaConfig.BARITONE_ALLOW_BREAK));
        assertEquals(defaults.allowPlace(), specDefault(CmaConfig.BARITONE_ALLOW_PLACE));
        assertEquals(defaults.allowInventory(), specDefault(CmaConfig.BARITONE_ALLOW_INVENTORY));
        assertEquals(defaults.allowWaterBucketFall(), specDefault(CmaConfig.BARITONE_ALLOW_WATER_BUCKET_FALL));
        assertEquals(defaults.allowPortals(), specDefault(CmaConfig.BARITONE_ALLOW_PORTALS));
        assertEquals(defaults.chatCommands(), specDefault(CmaConfig.BARITONE_CHAT_COMMANDS));
        assertEquals(defaults.renderPath(), specDefault(CmaConfig.BARITONE_RENDER_PATH));
        assertEquals(defaults.renderGoal(), specDefault(CmaConfig.BARITONE_RENDER_GOAL));
        assertEquals(defaults.navigationTimeoutTicks(), specDefault(CmaConfig.BARITONE_NAVIGATION_TIMEOUT_TICKS));

        assertEquals(List.of(
                "enabled",
                "allowBreak",
                "allowPlace",
                "allowInventory",
                "allowWaterBucketFall",
                "allowPortals",
                "chatCommands",
                "renderPath",
                "renderGoal",
                "navigationTimeoutTicks"
        ), BaritonePolicy.TOML_KEYS);

        Map<String, Object> statusMap = defaults.asStatusMap();
        assertEquals(List.of(
                "allowBreak",
                "allowPlace",
                "allowInventory",
                "allowWaterBucketFall",
                "allowPortals",
                "chatCommands",
                "renderPath",
                "renderGoal",
                "navigationTimeoutTicks"
        ), List.copyOf(statusMap.keySet()));
        assertEquals(false, statusMap.get("allowBreak"));
        assertEquals(12000, statusMap.get("navigationTimeoutTicks"));
        assertThrows(UnsupportedOperationException.class, () -> statusMap.put("extra", true));

        BaritonePolicy disabled = defaults.withEnabled(false);
        assertFalse(disabled.enabled());
        assertEquals(defaults.asStatusMap(), disabled.asStatusMap());
    }

    @Test
    void policyValidatesNavigationTimeoutRange() {
        BaritonePolicy min = new BaritonePolicy(true, false, false, false, false, false, false, false, false, 20);
        BaritonePolicy max = new BaritonePolicy(true, false, false, false, false, false, false, false, false, 144000);
        assertEquals(20, min.navigationTimeoutTicks());
        assertEquals(144000, max.navigationTimeoutTicks());

        assertThrows(IllegalArgumentException.class,
                () -> new BaritonePolicy(true, false, false, false, false, false, false, false, false, 19));
        assertThrows(IllegalArgumentException.class,
                () -> new BaritonePolicy(true, false, false, false, false, false, false, false, false, 144001));
    }

    @Test
    void settingsMapperLockdownForcesAllFlagsOffAndClearsAllowBreakAnyway() {
        FakeByLowerNameSettings settings = FakeByLowerNameSettings.allEnabled();

        BaritoneSettingsMapper.ApplyResult result = BaritoneSettingsMapper.lockdown(settings);

        assertTrue(result.allRequiredApplied());
        assertTrue(result.missingSettings().isEmpty());
        assertTrue(result.missingRequiredSettings().isEmpty());
        for (String flag : BaritoneSettingsMapper.LOCKDOWN_BOOLEAN_SETTINGS) {
            assertEquals(Boolean.FALSE, settings.boolSetting(flag).value, "Expected locked down: " + flag);
        }
        assertTrue(settings.allowBreakAnyway.value.isEmpty());
    }

    @Test
    void settingsMapperToleratesMissingOptionalFieldsAndFailsClosedOnMissingRequired() {
        FakeByLowerNameSettings missingOptional = FakeByLowerNameSettings.allEnabled();
        missingOptional.byLowerName.remove("rendergoalxzbeacon");
        missingOptional.byLowerName.remove("notificationonpathcomplete");

        BaritoneSettingsMapper.ApplyResult optionalResult = BaritoneSettingsMapper.lockdown(missingOptional);
        assertTrue(optionalResult.allRequiredApplied());
        assertEquals(List.of("rendergoalxzbeacon", "notificationonpathcomplete"), optionalResult.missingSettings());
        assertTrue(optionalResult.missingRequiredSettings().isEmpty());
        assertEquals(Boolean.FALSE, missingOptional.boolSetting("chatcontrol").value);
        assertEquals(Boolean.FALSE, missingOptional.boolSetting("prefixcontrol").value);

        FakeByLowerNameSettings missingRequired = FakeByLowerNameSettings.allEnabled();
        missingRequired.byLowerName.remove("chatcontrol");
        missingRequired.byLowerName.remove("allowbreak");

        BaritoneSettingsMapper.ApplyResult requiredResult = BaritoneSettingsMapper.lockdown(missingRequired);
        assertFalse(requiredResult.allRequiredApplied());
        assertEquals(List.of("allowbreak", "chatcontrol"), requiredResult.missingRequiredSettings());
    }

    @Test
    void settingsMapperAppliesPolicyAndSupportsDirectFieldFallback() {
        FakeDirectFieldSettings settings = new FakeDirectFieldSettings();
        settings.allowBreakAnyway.value = List.of("minecraft:oak_log");

        BaritoneSettingsMapper.ApplyResult conservative = BaritoneSettingsMapper.applyPolicy(
                BaritonePolicy.defaults(),
                settings
        );
        assertTrue(conservative.allRequiredApplied());
        assertTrue(conservative.missingSettings().isEmpty());
        assertFalse(settings.allowBreak.value);
        assertFalse(settings.allowPlace.value);
        assertFalse(settings.chatControl.value);
        assertFalse(settings.chatControlAnyway.value);
        assertFalse(settings.prefixControl.value);
        assertFalse(settings.renderGoalXZBeacon.value);
        assertFalse(settings.disconnectOnArrival.value);
        assertFalse(settings.notificationOnPathComplete.value);
        assertTrue(settings.allowBreakAnyway.value.isEmpty());

        settings.allowBreakAnyway.value = new ArrayList<>(List.of("minecraft:stone"));
        BaritonePolicy custom = new BaritonePolicy(true, true, false, true, false, true, true, true, false, 600);
        BaritoneSettingsMapper.ApplyResult applied = BaritoneSettingsMapper.applyPolicy(custom, settings);
        assertTrue(applied.allRequiredApplied());
        assertTrue(settings.allowBreak.value);
        assertFalse(settings.allowPlace.value);
        assertTrue(settings.allowInventory.value);
        assertFalse(settings.allowWaterBucketFall.value);
        assertTrue(settings.enterPortal.value);
        assertTrue(settings.chatControl.value);
        assertTrue(settings.chatControlAnyway.value);
        assertTrue(settings.prefixControl.value);
        assertTrue(settings.renderPath.value);
        assertFalse(settings.renderGoal.value);
        assertFalse(settings.renderGoalXZBeacon.value);
        assertFalse(settings.disconnectOnArrival.value);
        assertFalse(settings.notificationOnPathComplete.value);
        assertEquals(List.of("minecraft:stone"), settings.allowBreakAnyway.value);
    }

    @Test
    void runtimeUrlsSanitizesJarUnionKnotModuleAndExplodedPaths() {
        assertEquals(
                "CodexMinecraftAugment-forge-1.18.2.jar",
                BaritoneRuntimeUrls.containingArchive(
                        "jar:file:/C:/Users/Alice/AppData/Roaming/PrismLauncher/instances/CMA/mods/"
                                + "CodexMinecraftAugment-forge-1.18.2.jar!/baritone/api/BaritoneAPI.class"
                )
        );
        assertEquals(
                "baritone-unoptimized-fabric-1.8.6.jar",
                BaritoneRuntimeUrls.containingArchive(
                        "jar:file:/C:/Users/Alice/mods/CodexMinecraftAugment-fabric-1.18.2.jar!"
                                + "/META-INF/jars/baritone-unoptimized-fabric-1.8.6.jar!/baritone/api/BaritoneAPI.class"
                )
        );
        assertEquals(
                "baritone-unoptimized-forge-1.20.1.jar",
                BaritoneRuntimeUrls.containingArchive(
                        "union:/C:/Users/Alice/instances/CMA/mods/baritone-unoptimized-forge-1.20.1.jar%23123"
                                + "!/baritone/api/BaritoneAPI.class"
                )
        );
        assertEquals(
                "baritone-unoptimized-neoforge-1.21.8.jar",
                BaritoneRuntimeUrls.containingArchive(
                        "union:file:///home/alice/.local/share/mods/baritone-unoptimized-neoforge-1.21.8.jar%2345"
                                + "!/baritone/api/BaritoneAPI.class"
                )
        );
        assertEquals(
                "baritone-unoptimized-fabric-1.21.8-9abc12.jar",
                BaritoneRuntimeUrls.containingArchive(
                        "jar:file:/home/alice/.fabric/processedMods/baritone-unoptimized-fabric-1.21.8-9abc12.jar"
                                + "!/baritone/api/BaritoneAPI.class"
                )
        );
        assertEquals(
                "baritone-1.8.6.jar",
                BaritoneRuntimeUrls.containingArchive(
                        "jar:file:/C:/Users/Alice/mods/baritone-1.8.6.jar?v=1#frag!/baritone/api/BaritoneAPI.class"
                )
        );
        assertEquals(
                "module:baritoe",
                BaritoneRuntimeUrls.containingArchive("module:baritoe/baritone/api/BaritoneAPI.class")
        );
        assertEquals(
                "module:baritone",
                BaritoneRuntimeUrls.containingArchive("module://baritone/baritone/api/BaritoneAPI.class")
        );

        String exploded = BaritoneRuntimeUrls.containingArchive(
                "file:/C:/Users/Alice/repo/build/classes/java/main/baritone/api/BaritoneAPI.class"
        );
        assertEquals("main", exploded);
        assertFalse(exploded.contains("BaritoneAPI.class"));
        assertFalse(exploded.contains("Alice"));

        assertEquals("", BaritoneRuntimeUrls.containingArchive((String) null));
        assertEquals("", BaritoneRuntimeUrls.containingArchive("   "));

        String duplicateError = BaritoneRuntimeUrls.duplicateRuntimeError(List.of(
                "union:/C:/Users/Alice/mods/baritone-unoptimized-forge-1.8.6.jar%23101!/baritone/api/BaritoneAPI.class",
                "jar:file:/C:/Users/Alice/mods/standalone-baritone.jar!/baritone/api/BaritoneAPI.class"
        ));
        assertEquals(
                "Expected exactly one Baritone runtime, found 2: "
                        + "[baritone-unoptimized-forge-1.8.6.jar, standalone-baritone.jar]",
                duplicateError
        );
        assertFalse(duplicateError.contains("Alice"));
        assertFalse(duplicateError.contains("BaritoneAPI.class"));
    }

    @Test
    void rootBaritoneStatusActionReturnsContractMap() throws Exception {
        BaritoneIntegration integration = new BaritoneIntegration();
        ControlAction action = BaritoneActions.status(integration);
        assertEquals("baritone.status", action.type());

        ActionExecution execution = action.start(null);
        ActionOutcome outcome = execution.tick(null);
        assertTrue(outcome.success());

        Map<String, Object> data = outcome.data();
        assertEquals("Baritone", data.get("engine"));
        assertEquals("vendored", data.get("pinnedKind"));
        assertEquals("cabaletta/baritone", data.get("pinnedRepo"));
        assertEquals(BaritoneIntegration.COMMIT, data.get("pinnedCommit"));
        assertEquals("1.18.2", data.get("pinnedBranch"));
        assertEquals("v1.8.6", data.get("pinnedTag"));
        assertEquals("1.8.6", data.get("pinnedVersion"));
        assertEquals("1.8.6", data.get("pinnedExpectedModVersion"));
        assertEquals(BaritoneIntegration.PINNED_FILE, data.get("pinnedFile"));
        assertEquals(BaritoneIntegration.PINNED_SHA256, data.get("pinnedSha256"));
        assertEquals(List.of(), data.get("pinnedPatches"));
        assertEquals("forge", data.get("loader"));
        assertEquals("1.18.2", data.get("minecraft"));
        assertEquals(Boolean.TRUE, data.get("embedded"));
        assertEquals(Boolean.FALSE, data.get("initialized"));
        assertEquals(Boolean.FALSE, data.get("pathing"));
        assertEquals("", data.get("goal"));
        assertEquals("Not initialized", data.get("error"));
        assertEquals("", data.get("runtimeSource"));
        assertEquals("", data.get("loadedModVersion"));
        assertEquals(Boolean.FALSE, data.get("runtimeMatchesPin"));
        assertEquals(Boolean.FALSE, data.get("lockdownApplied"));
        assertEquals(List.of(), data.get("lockdownMissingSettings"));
        assertEquals(BaritonePolicy.defaults().asStatusMap(), data.get("policy"));
    }

    @Test
    void applyPolicyWithGuardedStopAlwaysRunsLockdownEvenWhenStopThrows() {
        AtomicBoolean applyRan = new AtomicBoolean(false);
        IllegalStateException stopFailure = new IllegalStateException("stop failed");
        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                () -> BaritoneActions.applyPolicyWithGuardedStop(
                        false,
                        () -> {
                            throw stopFailure;
                        },
                        () -> applyRan.set(true)
                )
        );
        assertEquals(stopFailure, thrown);
        assertTrue(applyRan.get(), "applyPolicy/lockdown must execute even when stop() throws");

        // When both stop() and applyPolicy() fail, policy failure propagates with stopError suppressed.
        IllegalStateException policyFailure = new IllegalStateException("lockdown failed");
        IllegalStateException bothThrown = assertThrows(
                IllegalStateException.class,
                () -> BaritoneActions.applyPolicyWithGuardedStop(
                        false,
                        () -> {
                            throw stopFailure;
                        },
                        () -> {
                            throw policyFailure;
                        }
                )
        );
        assertEquals(policyFailure, bothThrown);
        assertEquals(1, bothThrown.getSuppressed().length);
        assertEquals(stopFailure, bothThrown.getSuppressed()[0]);

        // When enabled=true, stop() is not invoked.
        AtomicInteger stopCalls = new AtomicInteger();
        AtomicInteger applyCalls = new AtomicInteger();
        BaritoneActions.applyPolicyWithGuardedStop(true, stopCalls::incrementAndGet, applyCalls::incrementAndGet);
        assertEquals(0, stopCalls.get());
        assertEquals(1, applyCalls.get());
    }

    private static final class FakeSetting<T> {
        public T value;

        private FakeSetting(T value) {
            this.value = value;
        }
    }

    private static final class FakeByLowerNameSettings {
        public final Map<String, FakeSetting<?>> byLowerName = new LinkedHashMap<>();
        public final FakeSetting<List<String>> allowBreakAnyway =
                new FakeSetting<>(new ArrayList<>(List.of("minecraft:stone", "minecraft:oak_log")));

        private static FakeByLowerNameSettings allEnabled() {
            FakeByLowerNameSettings settings = new FakeByLowerNameSettings();
            for (String flag : BaritoneSettingsMapper.LOCKDOWN_BOOLEAN_SETTINGS) {
                settings.byLowerName.put(flag.toLowerCase(Locale.ROOT), new FakeSetting<>(Boolean.TRUE));
            }
            settings.byLowerName.put("allowbreakanyway", settings.allowBreakAnyway);
            return settings;
        }

        private FakeSetting<?> boolSetting(String lowerName) {
            return byLowerName.get(lowerName);
        }
    }

    private static final class FakeDirectFieldSettings {
        public final FakeSetting<Boolean> allowBreak = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> allowPlace = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> allowInventory = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> allowWaterBucketFall = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> enterPortal = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> chatControl = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> chatControlAnyway = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> prefixControl = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> renderPath = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> renderGoal = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> renderGoalXZBeacon = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> disconnectOnArrival = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<Boolean> notificationOnPathComplete = new FakeSetting<>(Boolean.TRUE);
        public final FakeSetting<List<String>> allowBreakAnyway = new FakeSetting<>(new ArrayList<>());
    }

    private static Object specDefault(ForgeConfigSpec.ConfigValue<?> configValue) {
        return ((ForgeConfigSpec.ValueSpec) CmaConfig.SPEC.getSpec().get(configValue.getPath())).getDefault();
    }
}

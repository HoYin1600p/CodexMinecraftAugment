package com.hoyin1600p.cma.edition.baritone;

import com.hoyin1600p.cma.baritone.BaritonePolicy;
import com.hoyin1600p.cma.baritone.BaritoneSettingsMapper;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.config.EditionSettings;
import com.hoyin1600p.cma.edition.control.ActionQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BaritoneServiceTest {
    private static final BaritoneRuntimeInfo EMBEDDED_INFO = new BaritoneRuntimeInfo(
            "source-build",
            "cabaletta/baritone",
            "5bb372ef00000000000000000000000000000000",
            "26.3",
            "",
            "1.15.0+cma.src.5bb372e",
            "1.15.0",
            "baritone-unoptimized-fabric-1.15.0+cma.src.5bb372e.jar",
            "DEADBEEF",
            List.of(),
            "fabric",
            "26.3",
            ""
    );

    @Test
    void actionCatalogStandardDoesNotLoadBaritoneBackendOrClasses() throws Exception {
        ActionCatalog catalog = ActionCatalog.standard();
        assertTrue(catalog.actionNames().contains("baritone.goto"));
        assertTrue(catalog.actionNames().contains("baritone.stop"));
        assertTrue(catalog.actionNames().contains("baritone.policy"));
        assertTrue(catalog.actionNames().contains("baritone.status"));
        assertTrue(catalog.actionNames().contains("world.harvest.tree"));
        assertFalse(BaritoneService.isBackendClassInitializedForTest(),
                "ActionCatalog.standard() must not trigger BaritoneBackend static initialization");
        assertFalse(BaritoneService.get().backendLoadedForTest(),
                "ActionCatalog.standard() must not instantiate BaritoneBackend");

        List<URL> urls = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        URL codeSource = ActionCatalog.class.getProtectionDomain().getCodeSource().getLocation();
        if (codeSource != null && seen.add(codeSource.toString())) {
            urls.add(codeSource);
        }
        String classPath = System.getProperty("java.class.path", "");
        for (String entry : classPath.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (!entry.isBlank()) {
                URL url = Path.of(entry).toUri().toURL();
                if (seen.add(url.toString())) {
                    urls.add(url);
                }
            }
        }

        try (BaritoneBlockingClassLoader isolated = new BaritoneBlockingClassLoader(
                urls.toArray(URL[]::new), ActionCatalog.class.getClassLoader())) {
            Class<?> isolatedCatalogClass = isolated.loadClass(ActionCatalog.class.getName());
            Method standard = isolatedCatalogClass.getMethod("standard");
            Object isolatedCatalog = standard.invoke(null);
            @SuppressWarnings("unchecked")
            Set<String> names = (Set<String>) isolatedCatalogClass.getMethod("actionNames").invoke(isolatedCatalog);
            assertTrue(names.contains("baritone.goto"));
            assertTrue(names.contains("baritone.status"));
            assertTrue(names.contains("world.harvest.tree"));

            Class<?> isolatedServiceClass = isolated.loadClass(BaritoneService.class.getName());
            Method initProbe = isolatedServiceClass.getDeclaredMethod("isBackendClassInitializedForTest");
            initProbe.setAccessible(true);
            assertFalse((Boolean) initProbe.invoke(null));
        }
    }

    @Test
    void lockdownRunsUnconditionallyWhenDisabledAndWhenInitFails() {
        FakeSettingsSink disabledSink = new FakeSettingsSink();
        FakeBackend disabledBackend = new FakeBackend(disabledSink);
        BaritoneService disabledService = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> disabledBackend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("1.15.0")
        );
        disabledService.initializeForTest(BaritonePolicy.defaults().withEnabled(false), null);

        assertEquals(1, disabledBackend.lockdownCalls);
        assertEquals(0, disabledBackend.applyPolicyCalls,
                "Disabled startup must keep lockdown settings rather than applying permissive policy");
        assertTrue(Boolean.TRUE.equals(disabledService.status().get("lockdownApplied")));
        assertEquals(Boolean.FALSE, disabledSink.booleans.get("chatcontrol"));
        assertEquals(Boolean.FALSE, disabledSink.booleans.get("prefixcontrol"));
        assertEquals(Boolean.FALSE, disabledSink.booleans.get("allowbreak"));
        assertTrue(disabledSink.clearedLists.contains("allowbreakanyway"));

        IllegalStateException disabledErr = assertThrows(IllegalStateException.class, disabledService::requireBackend);
        assertEquals("Baritone navigation is disabled in the CMA client config", disabledErr.getMessage());

        // Single-runtime failure STILL runs lockdown first.
        FakeSettingsSink dupSink = new FakeSettingsSink();
        FakeBackend dupBackend = new FakeBackend(dupSink);
        dupBackend.verifyError = new IllegalStateException("Expected exactly one Baritone runtime, found 2: [a.jar, b.jar]");
        BaritoneService dupService = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> dupBackend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("1.15.0")
        );
        dupService.initializeForTest(BaritonePolicy.defaults(), null);
        assertEquals(1, dupBackend.lockdownCalls);
        assertTrue(Boolean.TRUE.equals(dupService.status().get("lockdownApplied")));
        assertFalse(Boolean.TRUE.equals(dupService.status().get("initialized")));
        assertTrue(String.valueOf(dupService.status().get("error")).contains("Expected exactly one Baritone runtime"));

        // Missing required lockdown setting fails closed.
        FakeSettingsSink missingRequiredSink = new FakeSettingsSink();
        missingRequiredSink.missingKeys.add("allowbreak");
        FakeBackend missingRequiredBackend = new FakeBackend(missingRequiredSink);
        BaritoneService missingService = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> missingRequiredBackend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("1.15.0")
        );
        missingService.initializeForTest(BaritonePolicy.defaults(), null);
        assertFalse(Boolean.TRUE.equals(missingService.status().get("lockdownApplied")));
        assertFalse(Boolean.TRUE.equals(missingService.status().get("initialized")));
        assertTrue(String.valueOf(missingService.status().get("error")).contains("allowbreak"));
    }

    @Test
    void disableThenPolicyReloadThenEnableThenPolicyLiveReenablesWithoutRestart(@TempDir Path configDir) throws Exception {
        Path configFile = configDir.resolve(EditionSettings.FILE_NAME);
        Files.writeString(configFile, "[baritone]\nenabled = true\nallowBreak = false\n", StandardCharsets.UTF_8);

        FakeSettingsSink sink = new FakeSettingsSink();
        FakeBackend backend = new FakeBackend(sink);
        backend.pathing = true;
        BaritoneService service = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> backend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("1.15.0")
        );
        service.initializeForTest(EditionSettings.reloadBaritonePolicy(configDir), configDir);
        assertTrue(service.requireBackend() == backend);

        // Disable in config and run baritone.policy -> stops pathing, locks down, blocks requireBackend().
        Files.writeString(configFile, "[baritone]\nenabled = false\nchatCommands = true\n", StandardCharsets.UTF_8);
        Map<String, Object> disabledPolicyMap = service.reloadAndApplyPolicy();
        assertFalse(service.policy().enabled());
        assertEquals(Boolean.FALSE, service.status().get("enabled"));
        assertTrue(backend.stopCalls >= 1);
        assertEquals(Boolean.FALSE, sink.booleans.get("chatcontrol"));
        assertEquals(Boolean.TRUE, disabledPolicyMap.get("chatCommands"));
        assertThrows(IllegalStateException.class, service::requireBackend);

        // Malformed TOML preserves prior policy (still disabled).
        Files.writeString(configFile, "[baritone\nenabled = maybe\n", StandardCharsets.UTF_8);
        assertFalse(service.reloadPolicy().enabled());

        // Re-enable in config and run baritone.policy -> NOT blocked by enabled=false; live re-enables!
        Files.writeString(configFile, "[baritone]\nenabled = true\nrenderPath = true\n", StandardCharsets.UTF_8);
        Map<String, Object> reenabledPolicyMap = service.reloadAndApplyPolicy();
        assertTrue(service.policy().enabled());
        assertEquals(Boolean.TRUE, service.status().get("enabled"));
        assertEquals(Boolean.TRUE, reenabledPolicyMap.get("renderPath"));
        assertEquals(Boolean.TRUE, sink.booleans.get("renderpath"));
        assertTrue(service.requireBackend() == backend);
    }

    @Test
    void reloadAndApplyPolicyPreservesPriorPolicyOnFailure(@TempDir Path configDir) throws Exception {
        Path configFile = configDir.resolve("cma-client.toml");
        Files.writeString(configFile, "[baritone]\nenabled = true\nallowBreak = true\n", StandardCharsets.UTF_8);

        FakeBackend mismatchBackend = new FakeBackend(new FakeSettingsSink());
        BaritoneService service = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> mismatchBackend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("9.9.9-wrong")
        );
        BaritonePolicy initial = BaritonePolicy.defaults();
        service.initializeForTest(initial, configDir);

        assertEquals(Boolean.TRUE, service.status().get("enabled"));
        assertThrows(IllegalStateException.class, service::reloadAndApplyPolicy);
        assertEquals(initial, service.policy(),
                "Failed reloadAndApplyPolicy must not commit disk changes to in-memory policy");
        assertFalse(service.policy().allowBreak());
    }

    @Test
    void reloadAndApplyPolicyCommitsDisabledPolicyEvenWhenLockdownFails(@TempDir Path configDir) throws Exception {
        Path configFile = configDir.resolve("cma-client.toml");
        Files.writeString(configFile, "[baritone]\nenabled = true\n", StandardCharsets.UTF_8);

        FakeSettingsSink sink = new FakeSettingsSink();
        FakeBackend backend = new FakeBackend(sink);
        BaritoneService service = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> backend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("1.15.0")
        );
        service.initializeForTest(BaritonePolicy.defaults(), configDir);
        assertEquals(Boolean.TRUE, service.status().get("enabled"));

        // Switch disk config to disabled while lockdown reports a missing required setting.
        Files.writeString(configFile, "[baritone]\nenabled = false\n", StandardCharsets.UTF_8);
        backend.lockdownOverride = new BaritoneSettingsMapper.ApplyResult(
                List.of("chatControl"), List.of("chatControl"));

        assertThrows(IllegalStateException.class, service::reloadAndApplyPolicy);
        assertFalse(service.policy().enabled(), "Disabling policy must commit fail-closed even if lockdown fails");
        assertEquals(Boolean.FALSE, service.status().get("enabled"));
        assertEquals(Boolean.FALSE, service.status().get("lockdownApplied"));
        IllegalStateException navError = assertThrows(IllegalStateException.class, service::requireBackend);
        assertTrue(navError.getMessage().contains("disabled"), navError.getMessage());
    }

    @Test
    void reloadAndApplyPolicyRollsBackBackendWhenEnabledApplyFails(@TempDir Path configDir) throws Exception {
        Path configFile = configDir.resolve("cma-client.toml");
        Files.writeString(configFile, "[baritone]\nenabled = true\nrenderPath = false\n", StandardCharsets.UTF_8);

        FakeSettingsSink sink = new FakeSettingsSink();
        FakeBackend backend = new FakeBackend(sink);
        BaritoneService service = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> backend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("1.15.0")
        );
        BaritonePolicy initial = BaritonePolicy.defaults();
        service.initializeForTest(initial, configDir);
        assertEquals(Boolean.FALSE, sink.booleans.get("renderpath"));

        // Enabled candidate mutates live sink mid-apply then fails; service must preserve prior policy AND roll back sink.
        Files.writeString(configFile, "[baritone]\nenabled = true\nrenderPath = true\n", StandardCharsets.UTF_8);
        backend.failNextApplyAfterMutating = true;

        assertThrows(IllegalStateException.class, service::reloadAndApplyPolicy);
        assertEquals(initial, service.policy(), "Failed enabled apply must preserve prior policy");
        assertEquals(Boolean.FALSE, sink.booleans.get("renderpath"),
                "Live backend must be rolled back to prior policy after mid-apply failure");
        assertEquals(Boolean.TRUE, service.status().get("enabled"));
    }

    @Test
    void reloadAndApplyPolicyStillRunsLockdownWhenStopThrows(@TempDir Path configDir) throws Exception {
        Path configFile = configDir.resolve("cma-client.toml");
        Files.writeString(configFile, "[baritone]\nenabled = true\nrenderPath = true\n", StandardCharsets.UTF_8);

        FakeSettingsSink sink = new FakeSettingsSink();
        FakeBackend backend = new FakeBackend(sink);
        BaritoneService service = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> backend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("1.15.0")
        );
        service.initializeForTest(EditionSettings.reloadBaritonePolicy(configDir), configDir);
        int lockdownsBefore = backend.lockdownCalls;
        assertEquals(Boolean.TRUE, sink.booleans.get("renderpath"));

        // Disable in config while active.stop() throws; lockdown MUST still run and stopError propagates.
        Files.writeString(configFile, "[baritone]\nenabled = false\n", StandardCharsets.UTF_8);
        backend.stopError = new IllegalStateException("Simulated stop failure");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, service::reloadAndApplyPolicy);
        assertEquals("Simulated stop failure", thrown.getMessage());
        assertEquals(lockdownsBefore + 1, backend.lockdownCalls, "Lockdown must run even when stop() throws");
        assertFalse(service.policy().enabled());
        assertEquals(Boolean.FALSE, service.status().get("enabled"));
        assertEquals(Boolean.TRUE, service.status().get("lockdownApplied"));
        assertEquals(Boolean.FALSE, sink.booleans.get("renderpath"), "Lockdown must reset live Baritone settings");
    }

    @Test
    void ensureInitializedNeverRetriesAndEnforcesPinMismatchAndNotEmbedded() {
        AtomicInteger factoryCalls = new AtomicInteger();
        FakeBackend failingBackend = new FakeBackend(new FakeSettingsSink());
        failingBackend.primaryError = new IllegalStateException("No primary baritone");
        BaritoneService failingService = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> {
                    factoryCalls.incrementAndGet();
                    return failingBackend;
                },
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("1.15.0")
        );
        assertThrows(IllegalStateException.class, failingService::requireBackend);
        assertThrows(IllegalStateException.class, failingService::requireBackend);
        failingService.ensureInitialized();
        assertEquals(1, factoryCalls.get(), "ensureInitialized must never retry after failure");

        // Runtime version mismatch fails closed.
        FakeBackend mismatchBackend = new FakeBackend(new FakeSettingsSink());
        BaritoneService mismatchService = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> mismatchBackend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("9.9.9")
        );
        mismatchService.initializeForTest(BaritonePolicy.defaults(), null);
        assertEquals(Boolean.FALSE, mismatchService.status().get("runtimeMatchesPin"));
        IllegalStateException mismatchError = assertThrows(IllegalStateException.class, mismatchService::requireBackend);
        assertEquals("Loaded Baritone 9.9.9 does not match the pinned CMA runtime 1.15.0; remove other Baritone jars",
                mismatchError.getMessage());

        // Not-embedded opt-out fails with exact reason and never requires Baritone classes.
        BaritoneRuntimeInfo notEmbedded = new BaritoneRuntimeInfo(
                "not-embedded", "cabaletta/baritone", "", "", "", "unknown", "", "", "", List.of(),
                "neoforge", "26.4", "upstream mixin regression");
        BaritoneService notEmbeddedService = new BaritoneService(
                notEmbedded,
                () -> false,
                () -> {
                    throw new AssertionError("Should not instantiate backend when unavailable");
                },
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.empty()
        );
        notEmbeddedService.initializeForTest(BaritonePolicy.defaults(), null);
        assertFalse(notEmbeddedService.backendLoadedForTest());
        assertEquals(Boolean.FALSE, notEmbeddedService.status().get("embedded"));
        IllegalStateException notEmbeddedErr = assertThrows(IllegalStateException.class, notEmbeddedService::requireBackend);
        assertEquals("Baritone is not embedded in this edition build: upstream mixin regression",
                notEmbeddedErr.getMessage());
        assertFalse(notEmbeddedService.stopIfPresent());
    }

    @Test
    void offThreadMutatorsThrowWhileStopIfPresentLogsAndSkips() {
        AtomicBoolean onClientThread = new AtomicBoolean(true);
        FakeBackend backend = new FakeBackend(new FakeSettingsSink());
        backend.pathing = true;
        BaritoneService service = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> backend,
                EditionSettings::reloadBaritonePolicy,
                onClientThread::get,
                modId -> Optional.of("1.15.0")
        );
        service.initializeForTest(BaritonePolicy.defaults(), null);

        onClientThread.set(false);
        assertThrows(IllegalStateException.class, service::requireBackend);
        assertThrows(IllegalStateException.class, service::requireBackendForPolicy);
        assertThrows(IllegalStateException.class, service::reloadAndApplyPolicy);
        assertFalse(service.stopIfPresent(), "Off-thread stopIfPresent must skip without throwing");
        assertEquals(0, backend.stopCalls, "Off-thread stopIfPresent must not invoke backend.stop()");

        onClientThread.set(true);
        assertTrue(service.stopIfPresent());
        assertEquals(1, backend.stopCalls);
    }

    @Test
    void actionQueueResetHookStopsBackendAndIsolatesExceptions() {
        FakeBackend backend = new FakeBackend(new FakeSettingsSink());
        backend.pathing = true;
        BaritoneService service = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> backend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("1.15.0")
        );
        service.initializeForTest(BaritonePolicy.defaults(), null);

        ActionQueue queue = new ActionQueue(16, 100, result -> { });
        queue.setResetHook(service::stopIfPresent);
        queue.emergencyReset();
        assertTrue(queue.resetPending());
        queue.tick(null);
        assertFalse(queue.resetPending());
        assertEquals(1, backend.stopCalls);

        // Exceptions inside the reset hook must not crash queue.tick().
        queue.setResetHook(() -> {
            throw new IllegalStateException("simulated hook failure");
        });
        queue.emergencyReset();
        queue.tick(null);
        assertFalse(queue.resetPending());
    }

    @Test
    void statusPayloadContainsAllSection45ContractKeys() {
        FakeBackend backend = new FakeBackend(new FakeSettingsSink());
        BaritoneService service = new BaritoneService(
                EMBEDDED_INFO,
                () -> true,
                () -> backend,
                EditionSettings::reloadBaritonePolicy,
                () -> true,
                modId -> Optional.of("1.15.0")
        );
        service.initializeForTest(BaritonePolicy.defaults(), null);

        Map<String, Object> status = service.status();
        assertEquals(List.of(
                "engine",
                "pinnedKind",
                "pinnedRepo",
                "pinnedCommit",
                "pinnedBranch",
                "pinnedTag",
                "pinnedVersion",
                "pinnedExpectedModVersion",
                "pinnedFile",
                "pinnedSha256",
                "pinnedPatches",
                "loadedModVersion",
                "runtimeSource",
                "runtimeMatchesPin",
                "loader",
                "minecraft",
                "available",
                "embedded",
                "initialized",
                "enabled",
                "pathing",
                "goal",
                "error",
                "policy",
                "lockdownApplied",
                "lockdownMissingSettings"
        ), List.copyOf(status.keySet()));
        assertEquals("Baritone", status.get("engine"));
        assertEquals("source-build", status.get("pinnedKind"));
        assertEquals("1.15.0", status.get("loadedModVersion"));
        assertEquals("baritone-unoptimized-fabric-1.15.0+cma.src.5bb372e.jar", status.get("runtimeSource"));
        assertEquals(Boolean.TRUE, status.get("runtimeMatchesPin"));
        assertEquals(Boolean.TRUE, status.get("available"));
        assertEquals(Boolean.TRUE, status.get("embedded"));
        assertEquals(Boolean.TRUE, status.get("initialized"));
        assertEquals(Boolean.TRUE, status.get("enabled"));
        assertEquals(Boolean.TRUE, status.get("lockdownApplied"));
        assertEquals("", status.get("error"));
    }

    private static final class FakeSettingsSink implements BaritoneSettingsMapper.SettingsSink {
        private final Map<String, Boolean> booleans = new HashMap<>();
        private final Set<String> clearedLists = new HashSet<>();
        private final Set<String> missingKeys = new HashSet<>();

        @Override
        public boolean setBoolean(String lowerName, boolean value) {
            if (missingKeys.contains(lowerName)) {
                return false;
            }
            booleans.put(lowerName, value);
            return true;
        }

        @Override
        public boolean clearList(String lowerName) {
            if (missingKeys.contains(lowerName)) {
                return false;
            }
            clearedLists.add(lowerName);
            return true;
        }
    }

    private static final class FakeBackend implements BaritoneService.Backend {
        private final FakeSettingsSink sink;
        private int lockdownCalls;
        private int applyPolicyCalls;
        private int stopCalls;
        private boolean pathing;
        private RuntimeException verifyError;
        private RuntimeException primaryError;
        private RuntimeException stopError;
        private BaritoneSettingsMapper.ApplyResult lockdownOverride;
        private boolean failNextApplyAfterMutating;

        private FakeBackend(FakeSettingsSink sink) {
            this.sink = sink;
        }

        @Override
        public BaritoneSettingsMapper.ApplyResult lockdown() {
            lockdownCalls++;
            if (lockdownOverride != null) {
                return lockdownOverride;
            }
            return BaritoneSettingsMapper.lockdown(sink);
        }

        @Override
        public String verifySingleRuntime() {
            if (verifyError != null) {
                throw verifyError;
            }
            return EMBEDDED_INFO.file();
        }

        @Override
        public void requirePrimary() {
            if (primaryError != null) {
                throw primaryError;
            }
        }

        @Override
        public BaritoneSettingsMapper.ApplyResult applyPolicy(BaritonePolicy policy) {
            applyPolicyCalls++;
            if (failNextApplyAfterMutating) {
                failNextApplyAfterMutating = false;
                sink.booleans.put("renderpath", policy.renderPath());
                throw new IllegalStateException("Simulated mid-apply failure");
            }
            return BaritoneSettingsMapper.applyPolicy(policy, sink);
        }

        @Override
        public boolean stop() {
            stopCalls++;
            if (stopError != null) {
                RuntimeException err = stopError;
                stopError = null;
                throw err;
            }
            boolean wasPathing = pathing;
            pathing = false;
            return wasPathing;
        }

        @Override
        public boolean isPathing() {
            return pathing;
        }

        @Override
        public String goal() {
            return "";
        }

        @Override
        public boolean hasPath() {
            return pathing;
        }

        @Override
        public boolean isCalculating() {
            return false;
        }

        @Override
        public boolean isGoalActive() {
            return pathing;
        }

        @Override
        public void setGoalBlock(int x, int y, int z) {
            pathing = true;
        }

        @Override
        public void setGoalNear(int x, int y, int z, int radius) {
            pathing = true;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return false;
        }
    }

    private static final class BaritoneBlockingClassLoader extends URLClassLoader {
        private BaritoneBlockingClassLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("baritone.")) {
                throw new ClassNotFoundException("Blocked for lazy-load verification: " + name);
            }
            if (name.startsWith("com.hoyin1600p.cma.")) {
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) {
                        loaded = findClass(name);
                    }
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                }
            }
            return super.loadClass(name, resolve);
        }

        @Override
        public URL getResource(String name) {
            if (name != null && name.startsWith("baritone/")) {
                return null;
            }
            return super.getResource(name);
        }

        @Override
        public Enumeration<URL> getResources(String name) throws java.io.IOException {
            if (name != null && name.startsWith("baritone/")) {
                return Collections.emptyEnumeration();
            }
            return super.getResources(name);
        }
    }
}

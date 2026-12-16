package com.hoyin1600p.cma.baritone;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.Goal;
import com.hoyin1600p.cma.config.CmaConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.fml.ModList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

public final class BaritoneIntegration {
    public static final String VERSION = "1.8.6";
    public static final String COMMIT = "1d090d4292542f855963aa7e3d4bcc9662ac2e11";
    public static final String KIND = "vendored";
    public static final String REPO = "cabaletta/baritone";
    public static final String BRANCH = "1.18.2";
    public static final String TAG = "v1.8.6";
    public static final String EXPECTED_MOD_VERSION = "1.8.6";
    public static final String PINNED_FILE = "baritone-unoptimized-forge-1.8.6.jar";
    public static final String PINNED_SHA256 = "32A289F9F09D2DB09D1B6B15C1E825E4F81024090CB2E81FF20DEF986FDD7FA5";
    public static final String LOADER = "forge";
    public static final String MINECRAFT = "1.18.2";

    private static final String BARITONE_API_RESOURCE = "baritone/api/BaritoneAPI.class";
    private static final String PIN_PROPERTIES_RESOURCE = "cma-baritone.properties";
    private static final Logger LOGGER = LogManager.getLogger("cma/baritone");

    private final PinnedRuntime pin;

    private IBaritone primary;
    private boolean initializationAttempted;
    private boolean available;
    private boolean lockdownApplied;
    private List<String> lockdownMissingSettings = List.of();
    private String loadedModVersion = "";
    private boolean runtimeMatchesPin;
    private String initializationError = "Not initialized";
    private String runtimeSource = "";

    public BaritoneIntegration() {
        this.pin = loadPinnedRuntime();
    }

    public void initialize() {
        initializationAttempted = true;
        available = probeApiAvailable();
        lockdownApplied = false;
        lockdownMissingSettings = List.of();
        loadedModVersion = "";
        runtimeMatchesPin = false;

        Throwable lockdownError = null;
        if (available) {
            try {
                Settings settings = BaritoneAPI.getSettings();
                BaritoneSettingsMapper.ApplyResult result = BaritoneSettingsMapper.lockdown(settings);
                lockdownMissingSettings = result.missingSettings();
                lockdownApplied = result.allRequiredApplied();
                if (!result.allRequiredApplied()) {
                    lockdownError = new IllegalStateException(
                            "Baritone lockdown failed; missing required settings: " + result.missingRequiredSettings()
                    );
                }
            } catch (Throwable throwable) {
                lockdownError = throwable;
                LOGGER.error("CMA could not apply unconditional Baritone lockdown", throwable);
            }
        }

        try {
            if (!pin.embedded()) {
                throw new IllegalStateException(
                        "Baritone is not embedded in this build"
                                + (pin.reason().isBlank() ? "" : ": " + pin.reason())
                );
            }
            if (!available) {
                throw new IllegalStateException("Embedded Baritone API is not present on the classpath");
            }
            verifySingleRuntime();
            if (lockdownError != null) {
                throw lockdownError;
            }
            loadedModVersion = measureLoadedModVersion();
            runtimeMatchesPin = !loadedModVersion.isBlank()
                    && loadedModVersion.equals(pin.expectedModVersion());
            if (!runtimeMatchesPin) {
                throw new IllegalStateException(
                        "Loaded Baritone " + (loadedModVersion.isBlank() ? "unknown" : loadedModVersion)
                                + " does not match the pinned CMA runtime " + pin.expectedModVersion()
                                + "; remove other Baritone jars"
                );
            }
            IBaritone resolved = BaritoneAPI.getProvider().getPrimaryBaritone();
            if (resolved == null) {
                throw new IllegalStateException("Baritone primary instance was null");
            }
            primary = resolved;
            if (safeConfigEnabled()) {
                applyPolicy();
            }
            initializationError = "";
            LOGGER.info("CMA initialized embedded Baritone {} at commit {}", pin.version(), pin.commit());
        } catch (Throwable throwable) {
            primary = null;
            initializationError = throwable.toString();
            LOGGER.error("CMA could not initialize embedded Baritone", throwable);
        }
    }

    public BaritonePolicy currentPolicy() {
        return new BaritonePolicy(
                CmaConfig.BARITONE_ENABLED.get(),
                CmaConfig.BARITONE_ALLOW_BREAK.get(),
                CmaConfig.BARITONE_ALLOW_PLACE.get(),
                CmaConfig.BARITONE_ALLOW_INVENTORY.get(),
                CmaConfig.BARITONE_ALLOW_WATER_BUCKET_FALL.get(),
                CmaConfig.BARITONE_ALLOW_PORTALS.get(),
                CmaConfig.BARITONE_CHAT_COMMANDS.get(),
                CmaConfig.BARITONE_RENDER_PATH.get(),
                CmaConfig.BARITONE_RENDER_GOAL.get(),
                CmaConfig.BARITONE_NAVIGATION_TIMEOUT_TICKS.get()
        );
    }

    public void applyPolicy() {
        applyPolicy(currentPolicy());
    }

    public void applyPolicy(BaritonePolicy policy) {
        Settings settings = BaritoneAPI.getSettings();
        BaritoneSettingsMapper.ApplyResult result = policy.enabled()
                ? BaritoneSettingsMapper.applyPolicy(policy, settings)
                : BaritoneSettingsMapper.lockdown(settings);
        if (!policy.enabled()) {
            this.lockdownMissingSettings = result.missingSettings();
            this.lockdownApplied = result.allRequiredApplied();
        }
        if (!result.allRequiredApplied()) {
            throw new IllegalStateException(
                    "Baritone policy application failed; missing required settings: "
                            + result.missingRequiredSettings()
            );
        }
    }

    public IBaritone requirePrimaryForPolicy() {
        if (primary == null) {
            throw new IllegalStateException("Baritone is unavailable: " + initializationError);
        }
        if (!runtimeMatchesPin) {
            throw new IllegalStateException(
                    "Loaded Baritone " + (loadedModVersion.isBlank() ? "unknown" : loadedModVersion)
                            + " does not match the pinned CMA runtime " + pin.expectedModVersion()
                            + "; remove other Baritone jars"
            );
        }
        return primary;
    }

    public IBaritone requirePrimary() {
        if (!CmaConfig.BARITONE_ENABLED.get()) {
            throw new IllegalStateException("Baritone navigation is disabled in the CMA client config");
        }
        return requirePrimaryForPolicy();
    }

    public ScopedPolicy beginScopedHarvest(Collection<Block> allowedBlocks) {
        IBaritone baritone = requirePrimary();
        Settings settings = BaritoneAPI.getSettings();
        ScopedPolicy snapshot = new ScopedPolicy(
                settings.allowBreak.value,
                settings.allowPlace.value,
                settings.allowInventory.value,
                new ArrayList<>(settings.allowBreakAnyway.value)
        );
        baritone.getPathingBehavior().cancelEverything();
        settings.allowBreak.value = false;
        settings.allowPlace.value = false;
        settings.allowInventory.value = true;
        settings.allowBreakAnyway.value = new ArrayList<>(allowedBlocks);
        return snapshot;
    }

    public void restorePolicy(ScopedPolicy snapshot) {
        if (snapshot == null) {
            applyPolicy();
            return;
        }
        Settings settings = BaritoneAPI.getSettings();
        settings.allowBreak.value = snapshot.allowBreak();
        settings.allowPlace.value = snapshot.allowPlace();
        settings.allowInventory.value = snapshot.allowInventory();
        settings.allowBreakAnyway.value = new ArrayList<>(snapshot.allowBreakAnyway());
    }

    public boolean stop() {
        if (primary == null) {
            return false;
        }
        return primary.getPathingBehavior().cancelEverything();
    }

    public boolean isPathing() {
        return primary != null && primary.getPathingBehavior().isPathing();
    }

    public Status status() {
        if (primary == null) {
            return new Status(false, false, false, "", initializationError, runtimeSource, policy());
        }
        Goal goal = primary.getPathingBehavior().getGoal();
        return new Status(
                true,
                safeConfigEnabled(),
                primary.getPathingBehavior().isPathing(),
                goal == null ? "" : goal.toString(),
                initializationError,
                runtimeSource,
                policy()
        );
    }

    public Map<String, Object> statusMap() {
        Status current = status();
        boolean currentAvailable = initializationAttempted ? available : probeApiAvailable();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("engine", "Baritone");
        data.put("pinnedKind", pin.kind());
        data.put("pinnedRepo", pin.repo());
        data.put("pinnedCommit", pin.commit());
        data.put("pinnedBranch", pin.branch());
        data.put("pinnedTag", pin.tag());
        data.put("pinnedVersion", pin.version());
        data.put("pinnedExpectedModVersion", pin.expectedModVersion());
        data.put("pinnedFile", pin.file());
        data.put("pinnedSha256", pin.sha256());
        data.put("pinnedPatches", pin.patches());
        data.put("loadedModVersion", loadedModVersion);
        data.put("runtimeSource", current.runtimeSource());
        data.put("runtimeMatchesPin", runtimeMatchesPin);
        data.put("loader", pin.loader());
        data.put("minecraft", pin.minecraft());
        data.put("available", currentAvailable);
        data.put("embedded", pin.embedded());
        data.put("initialized", current.initialized());
        data.put("enabled", safeConfigEnabled());
        data.put("pathing", current.pathing());
        data.put("goal", current.goal());
        data.put("error", current.error());
        data.put("policy", current.policy());
        data.put("lockdownApplied", lockdownApplied);
        data.put("lockdownMissingSettings", lockdownMissingSettings);
        return Collections.unmodifiableMap(data);
    }

    private void verifySingleRuntime() throws Exception {
        Enumeration<URL> resources = BaritoneIntegration.class.getClassLoader()
                .getResources(BARITONE_API_RESOURCE);
        List<String> locations = new ArrayList<>();
        while (resources.hasMoreElements()) {
            locations.add(resources.nextElement().toString());
        }
        if (locations.size() != 1) {
            if (!locations.isEmpty()) {
                runtimeSource = BaritoneRuntimeUrls.containingArchive(locations.get(0));
            }
            throw new IllegalStateException(BaritoneRuntimeUrls.duplicateRuntimeError(locations));
        }
        runtimeSource = BaritoneRuntimeUrls.containingArchive(locations.get(0));
    }

    private static boolean probeApiAvailable() {
        ClassLoader loader = BaritoneIntegration.class.getClassLoader();
        return loader != null && loader.getResource(BARITONE_API_RESOURCE) != null;
    }

    private static String measureLoadedModVersion() {
        try {
            ModList modList = ModList.get();
            if (modList != null) {
                String fromModList = modList.getModContainerById("baritoe")
                        .map(container -> container.getModInfo().getVersion().toString())
                        .orElse("");
                if (!fromModList.isBlank() && !"NONE".equalsIgnoreCase(fromModList)) {
                    return fromModList.trim();
                }
            }
        } catch (Throwable ignored) {
            // Fall back to JAR manifest Implementation-Version when ModList is unavailable.
        }
        try {
            Package pkg = BaritoneAPI.class.getPackage();
            if (pkg != null) {
                String implVersion = pkg.getImplementationVersion();
                if (implVersion != null && !implVersion.isBlank()) {
                    return implVersion.trim();
                }
            }
        } catch (Throwable ignored) {
            // Unavailable.
        }
        return "";
    }

    public Map<String, Object> navigationData(Minecraft minecraft, BlockPos target, int radius) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("engine", "Baritone");
        data.put("baritoneVersion", pin.version());
        data.put("targetX", target.getX());
        data.put("targetY", target.getY());
        data.put("targetZ", target.getZ());
        data.put("radius", radius);
        if (minecraft.player != null) {
            BlockPos position = minecraft.player.blockPosition();
            data.put("playerX", position.getX());
            data.put("playerY", position.getY());
            data.put("playerZ", position.getZ());
        }
        return data;
    }

    private Map<String, Object> policy() {
        return safeCurrentPolicy().asStatusMap();
    }

    private BaritonePolicy safeCurrentPolicy() {
        try {
            return currentPolicy();
        } catch (IllegalStateException ignored) {
            return BaritonePolicy.defaults();
        }
    }

    private static boolean safeConfigEnabled() {
        try {
            return CmaConfig.BARITONE_ENABLED.get();
        } catch (IllegalStateException ignored) {
            return BaritonePolicy.defaults().enabled();
        }
    }

    private static PinnedRuntime loadPinnedRuntime() {
        Properties properties = new Properties();
        ClassLoader loader = BaritoneIntegration.class.getClassLoader();
        if (loader != null) {
            try (InputStream stream = loader.getResourceAsStream(PIN_PROPERTIES_RESOURCE)) {
                if (stream != null) {
                    properties.load(stream);
                }
            } catch (Exception ignored) {
                // Fall back to root vendored constants.
            }
        }
        String kind = prop(properties, "kind", KIND);
        String patchesRaw = prop(properties, "patches", "");
        List<String> patches = patchesRaw.isBlank()
                ? List.of()
                : Arrays.stream(patchesRaw.split(","))
                        .map(String::trim)
                        .filter(entry -> !entry.isEmpty())
                        .toList();
        return new PinnedRuntime(
                kind,
                prop(properties, "repo", REPO),
                prop(properties, "commit", COMMIT),
                prop(properties, "branch", BRANCH),
                prop(properties, "tag", TAG),
                prop(properties, "version", VERSION),
                prop(properties, "expectedModVersion", EXPECTED_MOD_VERSION),
                prop(properties, "file", PINNED_FILE),
                prop(properties, "sha256", PINNED_SHA256),
                patches,
                prop(properties, "loader", LOADER),
                prop(properties, "minecraft", MINECRAFT),
                prop(properties, "reason", ""),
                !"not-embedded".equalsIgnoreCase(kind)
        );
    }

    private static String prop(Properties properties, String key, String fallback) {
        String value = properties.getProperty(key);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private record PinnedRuntime(
            String kind,
            String repo,
            String commit,
            String branch,
            String tag,
            String version,
            String expectedModVersion,
            String file,
            String sha256,
            List<String> patches,
            String loader,
            String minecraft,
            String reason,
            boolean embedded
    ) {
    }

    public record Status(
            boolean initialized,
            boolean enabled,
            boolean pathing,
            String goal,
            String error,
            String runtimeSource,
            Map<String, Object> policy
    ) {
    }

    public record ScopedPolicy(
            boolean allowBreak,
            boolean allowPlace,
            boolean allowInventory,
            List<Block> allowBreakAnyway
    ) {
    }
}

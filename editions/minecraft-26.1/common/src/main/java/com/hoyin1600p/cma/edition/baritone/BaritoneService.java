package com.hoyin1600p.cma.edition.baritone;

import com.hoyin1600p.cma.baritone.BaritonePolicy;
import com.hoyin1600p.cma.baritone.BaritoneSettingsMapper;
import com.hoyin1600p.cma.edition.EditionPlatform;
import com.hoyin1600p.cma.edition.config.EditionSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Edition singleton facade over the embedded Baritone runtime.
 * <p>
 * Intentionally carries zero {@code baritone.*} imports so action catalog registration and plain JUnit
 * tests never load or initialize Baritone classes. {@link BaritoneBackend} is loaded lazily through a
 * holder class only after a class-resource probe confirms {@code baritone.api.BaritoneAPI} is present.
 */
public final class BaritoneService {
    public static final String BARITONE_API_RESOURCE = "baritone/api/BaritoneAPI.class";
    private static final Logger LOGGER = LoggerFactory.getLogger("cma/baritone");

    private static final BaritoneService INSTANCE = new BaritoneService(
            BaritoneRuntimeInfo.load(),
            () -> BaritoneService.class.getClassLoader().getResource(BARITONE_API_RESOURCE) != null,
            BackendHolder::create,
            EditionSettings::reloadBaritonePolicy,
            BaritoneService::isClientThread,
            modId -> Optional.empty()
    );

    private static volatile boolean backendClassInitializedForTest;

    private final BaritoneRuntimeInfo runtimeInfo;
    private final BooleanSupplier availabilityProbe;
    private final BackendFactory backendFactory;
    private final PolicyLoader policyLoader;
    private final BooleanSupplier threadCheck;

    private volatile Function<String, Optional<String>> loadedModVersionLookup;
    private volatile String platformLoader = "";
    private volatile Path configDirectory;
    private volatile BaritonePolicy policy = BaritonePolicy.defaults();

    private volatile boolean initializationAttempted;
    private volatile boolean available;
    private volatile boolean backendLoaded;
    private volatile Backend backend;
    private volatile String initializationError = "Not initialized";
    private volatile String runtimeSource = "";
    private volatile String loadedModVersion = "";
    private volatile boolean runtimeMatchesPin;
    private volatile boolean lockdownApplied;
    private volatile List<String> lockdownMissingSettings = List.of();

    public interface Backend {
        BaritoneSettingsMapper.ApplyResult lockdown();

        String verifySingleRuntime() throws Exception;

        void requirePrimary();

        BaritoneSettingsMapper.ApplyResult applyPolicy(BaritonePolicy policy);

        boolean stop();

        boolean isPathing();

        String goal();

        boolean hasPath();

        boolean isCalculating();

        boolean isGoalActive();

        void setGoalBlock(int x, int y, int z);

        void setGoalNear(int x, int y, int z, int radius);

        boolean isInGoal(int x, int y, int z);
    }

    @FunctionalInterface
    interface BackendFactory {
        Backend create();
    }

    @FunctionalInterface
    interface PolicyLoader {
        BaritonePolicy load(Path configDir) throws IOException;
    }

    BaritoneService(
            BaritoneRuntimeInfo runtimeInfo,
            BooleanSupplier availabilityProbe,
            BackendFactory backendFactory,
            PolicyLoader policyLoader,
            BooleanSupplier threadCheck,
            Function<String, Optional<String>> loadedModVersionLookup
    ) {
        this.runtimeInfo = Objects.requireNonNull(runtimeInfo, "runtimeInfo");
        this.availabilityProbe = Objects.requireNonNull(availabilityProbe, "availabilityProbe");
        this.backendFactory = Objects.requireNonNull(backendFactory, "backendFactory");
        this.policyLoader = Objects.requireNonNull(policyLoader, "policyLoader");
        this.threadCheck = Objects.requireNonNull(threadCheck, "threadCheck");
        this.loadedModVersionLookup = Objects.requireNonNull(loadedModVersionLookup, "loadedModVersionLookup");
    }

    public static BaritoneService get() {
        return INSTANCE;
    }

    static void markBackendClassInitializedForTest() {
        backendClassInitializedForTest = true;
    }

    static boolean isBackendClassInitializedForTest() {
        return backendClassInitializedForTest;
    }

    boolean backendLoadedForTest() {
        return backendLoaded;
    }

    /**
     * Initializes the service once on the client thread. Runs unconditional Baritone lockdown in its
     * own try block before single-runtime verification or policy checks, even when {@code enabled=false}.
     */
    public synchronized void initialize(BaritonePolicy initialPolicy, Path configDir, EditionPlatform platform) {
        this.policy = initialPolicy == null ? BaritonePolicy.defaults() : initialPolicy;
        this.configDirectory = configDir;
        if (platform != null) {
            this.platformLoader = platform.loader() == null ? "" : platform.loader();
            this.loadedModVersionLookup = platform::loadedModVersion;
        }
        initializeOnce();
    }

    synchronized void initializeForTest(BaritonePolicy initialPolicy, Path configDir) {
        this.policy = initialPolicy == null ? BaritonePolicy.defaults() : initialPolicy;
        this.configDirectory = configDir;
        initializeOnce();
    }

    /** Ensures one-shot initialization has been attempted; never retries after a prior failure. */
    public synchronized void ensureInitialized() {
        if (!initializationAttempted) {
            initializeOnce();
        }
    }

    private void initializeOnce() {
        if (initializationAttempted) {
            return;
        }
        requireClientThread("initialize");
        initializationAttempted = true;
        this.available = availabilityProbe.getAsBoolean();
        if (!this.available) {
            this.backend = null;
            this.initializationError = runtimeInfo.isNotEmbedded()
                    ? runtimeInfo.notEmbeddedMessage()
                    : "Embedded Baritone runtime classes were not found on the classpath";
            LOGGER.info("CMA Baritone unavailable: {}", this.initializationError);
            return;
        }

        Backend candidate;
        try {
            candidate = backendFactory.create();
            this.backendLoaded = true;
        } catch (Throwable throwable) {
            this.backend = null;
            this.initializationError = throwable.toString();
            LOGGER.error("CMA could not load embedded Baritone backend", throwable);
            return;
        }

        // Unconditional lockdown runs in its own try block before single-runtime verification,
        // before not-embedded opt-out, and even when [baritone] enabled=false.
        try {
            BaritoneSettingsMapper.ApplyResult lockdown = candidate.lockdown();
            this.lockdownMissingSettings = lockdown.missingSettings();
            if (!lockdown.allRequiredApplied()) {
                this.lockdownApplied = false;
                this.backend = null;
                this.initializationError = "Baritone lockdown missing required settings: "
                        + lockdown.missingRequiredSettings();
                LOGGER.error("CMA Baritone lockdown failed: {}", this.initializationError);
                return;
            }
            this.lockdownApplied = true;
        } catch (Throwable throwable) {
            this.lockdownApplied = false;
            this.backend = null;
            this.initializationError = throwable.toString();
            LOGGER.error("CMA Baritone lockdown failed", throwable);
            return;
        }

        if (runtimeInfo.isNotEmbedded()) {
            this.backend = null;
            this.initializationError = runtimeInfo.notEmbeddedMessage();
            LOGGER.info("CMA Baritone not embedded: {}", this.initializationError);
            return;
        }

        try {
            this.runtimeSource = nonNull(candidate.verifySingleRuntime());
            this.loadedModVersion = resolveLoadedModVersion();
            this.runtimeMatchesPin = runtimeInfo.matchesLoadedModVersion(this.loadedModVersion);
            candidate.requirePrimary();
            if (this.policy.enabled()) {
                BaritoneSettingsMapper.ApplyResult applied = candidate.applyPolicy(this.policy);
                if (!applied.allRequiredApplied()) {
                    throw new IllegalStateException(
                            "Baritone policy missing required settings: " + applied.missingRequiredSettings());
                }
            }
            this.backend = candidate;
            this.initializationError = "";
            LOGGER.info("CMA initialized embedded Baritone {} ({}) from {}",
                    runtimeInfo.version(), runtimeInfo.kind(),
                    this.runtimeSource.isEmpty() ? "unknown" : this.runtimeSource);
        } catch (Throwable throwable) {
            this.backend = null;
            this.initializationError = throwable.toString();
            LOGGER.error("CMA could not initialize embedded Baritone", throwable);
        }
    }

    private BaritonePolicy loadPolicyFromDisk() {
        Path dir = this.configDirectory;
        if (dir == null) {
            return this.policy;
        }
        try {
            BaritonePolicy reloaded = policyLoader.load(dir);
            return reloaded != null ? reloaded : this.policy;
        } catch (IOException | RuntimeException exception) {
            LOGGER.warn("Unable to reload [baritone] policy from {}; keeping prior policy: {}",
                    dir, exception.getMessage());
            return this.policy;
        }
    }

    /**
     * Re-reads {@code [baritone]} from {@code cma-client.toml}, preserving the prior policy if the file
     * cannot be read or contains malformed TOML / out-of-range values.
     */
    public synchronized BaritonePolicy reloadPolicy() {
        this.policy = loadPolicyFromDisk();
        return this.policy;
    }

    /**
     * Checks availability, embedded status, and runtime pin match WITHOUT the {@code enabled} gate,
     * so {@code baritone.policy} can re-enable Baritone live after a config edit without restarting.
     */
    public Backend requireBackendForPolicy() {
        requireClientThread("baritone.policy");
        ensureInitialized();
        if (runtimeInfo.isNotEmbedded()) {
            throw new IllegalStateException(runtimeInfo.notEmbeddedMessage());
        }
        Backend active = this.backend;
        if (active == null) {
            throw new IllegalStateException("Baritone is unavailable: " + this.initializationError);
        }
        if (!this.runtimeMatchesPin) {
            throw new IllegalStateException(runtimeMismatchMessage());
        }
        return active;
    }

    /**
     * Checks {@code enabled}, embedded status, availability, and runtime pin match in fail-closed order.
     */
    public Backend requireBackend() {
        requireClientThread("baritone");
        ensureInitialized();
        if (!this.policy.enabled()) {
            throw new IllegalStateException("Baritone navigation is disabled in the CMA client config");
        }
        if (runtimeInfo.isNotEmbedded()) {
            throw new IllegalStateException(runtimeInfo.notEmbeddedMessage());
        }
        Backend active = this.backend;
        if (active == null) {
            throw new IllegalStateException("Baritone is unavailable: " + this.initializationError);
        }
        if (!this.runtimeMatchesPin) {
            throw new IllegalStateException(runtimeMismatchMessage());
        }
        return active;
    }

    /**
     * Executes {@code baritone.policy} with fail-closed commit semantics:
     * <ul>
     *   <li>When disabling ({@code !candidate.enabled()}), commits {@code this.policy = candidate}
     *       <em>before</em> stopping and locking down so an incomplete lockdown or stop failure
     *       never leaves navigation enabled.</li>
     *   <li>When enabling/updating ({@code candidate.enabled()}), preserves {@code previous} and
     *       best-effort rolls back the live backend (falling back to {@code lockdown()} if rollback
     *       also fails) if applying {@code candidate} fails.</li>
     * </ul>
     */
    public synchronized Map<String, Object> reloadAndApplyPolicy() {
        requireClientThread("baritone.policy");
        BaritonePolicy previous = this.policy;
        BaritonePolicy candidate = loadPolicyFromDisk();
        Backend active = requireBackendForPolicy();
        if (!candidate.enabled()) {
            this.policy = candidate;
            Throwable stopError = null;
            try {
                active.stop();
            } catch (Throwable failure) {
                stopError = failure;
            }
            BaritoneSettingsMapper.ApplyResult lockdown;
            try {
                lockdown = active.lockdown();
            } catch (Throwable lockdownFailure) {
                this.lockdownApplied = false;
                if (stopError != null) {
                    lockdownFailure.addSuppressed(stopError);
                }
                throw propagatePolicyFailure(lockdownFailure);
            }
            this.lockdownMissingSettings = lockdown.missingSettings();
            this.lockdownApplied = lockdown.allRequiredApplied();
            if (!lockdown.allRequiredApplied()) {
                IllegalStateException lockdownError = new IllegalStateException(
                        "Baritone lockdown missing required settings: " + lockdown.missingRequiredSettings());
                if (stopError != null) {
                    lockdownError.addSuppressed(stopError);
                }
                throw lockdownError;
            }
            if (stopError != null) {
                throw propagatePolicyFailure(stopError);
            }
            return candidate.asStatusMap();
        }
        try {
            applyPolicy(active, candidate);
            this.policy = candidate;
            return candidate.asStatusMap();
        } catch (Throwable failure) {
            this.policy = previous;
            try {
                if (previous.enabled()) {
                    applyPolicy(active, previous);
                } else {
                    active.stop();
                    BaritoneSettingsMapper.ApplyResult lockdown = active.lockdown();
                    this.lockdownMissingSettings = lockdown.missingSettings();
                    this.lockdownApplied = lockdown.allRequiredApplied();
                }
            } catch (Throwable rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
                try {
                    BaritoneSettingsMapper.ApplyResult fallbackLockdown = active.lockdown();
                    this.lockdownMissingSettings = fallbackLockdown.missingSettings();
                    this.lockdownApplied = fallbackLockdown.allRequiredApplied();
                } catch (Throwable lockdownFailure) {
                    failure.addSuppressed(lockdownFailure);
                    this.lockdownApplied = false;
                }
            }
            throw propagatePolicyFailure(failure);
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

    /** Applies the current in-memory policy to an already verified backend. */
    public void applyPolicy(Backend active) {
        requireClientThread("applyPolicy");
        applyPolicy(active, this.policy);
    }

    private void applyPolicy(Backend active, BaritonePolicy targetPolicy) {
        BaritoneSettingsMapper.ApplyResult applied = active.applyPolicy(targetPolicy);
        if (!applied.allRequiredApplied()) {
            throw new IllegalStateException(
                    "Baritone policy missing required settings: " + applied.missingRequiredSettings());
        }
    }

    /**
     * Stops Baritone pathing if a backend is initialized. Never throws; if called off the Minecraft
     * client thread, logs a warning and returns {@code false}.
     */
    public boolean stopIfPresent() {
        if (!threadCheck.getAsBoolean()) {
            LOGGER.warn("Skipping Baritone stopIfPresent() off the Minecraft client thread");
            return false;
        }
        Backend active = this.backend;
        if (active == null) {
            return false;
        }
        try {
            return active.stop();
        } catch (Throwable throwable) {
            LOGGER.warn("CMA Baritone stopIfPresent() failed", throwable);
            return false;
        }
    }

    public boolean isPathing() {
        if (!threadCheck.getAsBoolean()) {
            return false;
        }
        Backend active = this.backend;
        if (active == null) {
            return false;
        }
        try {
            return active.isPathing();
        } catch (Throwable throwable) {
            LOGGER.warn("CMA Baritone isPathing() failed", throwable);
            return false;
        }
    }

    public BaritonePolicy policy() {
        return this.policy;
    }

    public BaritoneRuntimeInfo runtimeInfo() {
        return this.runtimeInfo;
    }

    public Map<String, Object> navigationData(Minecraft minecraft, BlockPos target, int radius) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("engine", "Baritone");
        data.put("baritoneVersion", runtimeInfo.version());
        data.put("targetX", target.getX());
        data.put("targetY", target.getY());
        data.put("targetZ", target.getZ());
        data.put("radius", radius);
        if (minecraft != null && minecraft.player != null) {
            BlockPos position = minecraft.player.blockPosition();
            data.put("playerX", position.getX());
            data.put("playerY", position.getY());
            data.put("playerZ", position.getZ());
        }
        return data;
    }

    /** Returns the full pinned + measured status map matching §4.5 and root {@code baritone.status}. */
    public Map<String, Object> status() {
        Backend active = this.backend;
        boolean onClientThread = threadCheck.getAsBoolean();
        boolean isAvailable = this.initializationAttempted ? this.available : availabilityProbe.getAsBoolean();
        boolean pathing = false;
        String currentGoal = "";
        if (active != null && onClientThread) {
            try {
                pathing = active.isPathing();
                currentGoal = nonNull(active.goal());
            } catch (Throwable throwable) {
                LOGGER.warn("CMA Baritone status read failed", throwable);
            }
        }
        String effectiveError = this.initializationError;
        if (effectiveError.isEmpty() && active != null && !this.runtimeMatchesPin) {
            effectiveError = runtimeMismatchMessage();
        }
        String effectiveLoader = !BaritoneRuntimeInfo.UNKNOWN.equals(runtimeInfo.loader())
                ? runtimeInfo.loader()
                : (platformLoader.isEmpty() ? BaritoneRuntimeInfo.UNKNOWN : platformLoader);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("engine", "Baritone");
        result.put("pinnedKind", runtimeInfo.kind());
        result.put("pinnedRepo", runtimeInfo.repo());
        result.put("pinnedCommit", runtimeInfo.commit());
        result.put("pinnedBranch", runtimeInfo.branch());
        result.put("pinnedTag", runtimeInfo.tag());
        result.put("pinnedVersion", runtimeInfo.version());
        result.put("pinnedExpectedModVersion", runtimeInfo.expectedModVersion());
        result.put("pinnedFile", runtimeInfo.file());
        result.put("pinnedSha256", runtimeInfo.sha256());
        result.put("pinnedPatches", runtimeInfo.patches());
        result.put("loadedModVersion", this.loadedModVersion);
        result.put("runtimeSource", this.runtimeSource);
        result.put("runtimeMatchesPin", this.runtimeMatchesPin);
        result.put("loader", effectiveLoader);
        result.put("minecraft", runtimeInfo.minecraft());
        result.put("available", isAvailable);
        result.put("embedded", runtimeInfo.isEmbedded());
        result.put("initialized", active != null);
        result.put("enabled", this.policy.enabled());
        result.put("pathing", pathing);
        result.put("goal", currentGoal);
        result.put("error", effectiveError);
        result.put("policy", this.policy.asStatusMap());
        result.put("lockdownApplied", this.lockdownApplied);
        result.put("lockdownMissingSettings", this.lockdownMissingSettings);
        return Collections.unmodifiableMap(result);
    }

    private String resolveLoadedModVersion() {
        String loaderName = !BaritoneRuntimeInfo.UNKNOWN.equals(runtimeInfo.loader())
                ? runtimeInfo.loader()
                : platformLoader;
        String modId = "fabric".equalsIgnoreCase(loaderName) ? "baritone" : "baritoe";
        Optional<String> found = loadedModVersionLookup.apply(modId);
        return found == null ? "" : found.map(String::trim).orElse("");
    }

    private String runtimeMismatchMessage() {
        String loaded = this.loadedModVersion.isBlank() ? "unknown" : this.loadedModVersion;
        String expected = runtimeInfo.expectedModVersion().isBlank() ? "unknown" : runtimeInfo.expectedModVersion();
        return "Loaded Baritone " + loaded + " does not match the pinned CMA runtime " + expected
                + "; remove other Baritone jars";
    }

    private void requireClientThread(String operation) {
        if (!threadCheck.getAsBoolean()) {
            throw new IllegalStateException(
                    "Baritone " + operation + " must run on the Minecraft client thread");
        }
    }

    private static boolean isClientThread() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft == null || minecraft.isSameThread();
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    /** Lazy holder class ensures {@link BaritoneBackend} is never linked until Baritone is probed present. */
    private static final class BackendHolder {
        private BackendHolder() {
        }

        private static Backend create() {
            return new BaritoneBackend();
        }
    }
}

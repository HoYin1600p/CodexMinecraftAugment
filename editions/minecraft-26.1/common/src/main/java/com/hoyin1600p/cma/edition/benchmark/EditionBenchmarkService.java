package com.hoyin1600p.cma.edition.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkAggregation;
import com.hoyin1600p.cma.benchmark.BenchmarkBaselinePolicy;
import com.hoyin1600p.cma.benchmark.BenchmarkFrameSeries;
import com.hoyin1600p.cma.benchmark.BenchmarkFrameStats;
import com.hoyin1600p.cma.benchmark.BenchmarkGpuTimer;
import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.hoyin1600p.cma.benchmark.BenchmarkIsolation;
import com.hoyin1600p.cma.benchmark.BenchmarkResult;
import com.hoyin1600p.cma.benchmark.BenchmarkResultWriter;
import com.hoyin1600p.cma.control.FrameMonitor;
import com.hoyin1600p.cma.edition.EditionPlatform;
import com.hoyin1600p.cma.edition.baritone.BaritoneService;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.control.ChatFeed;
import com.hoyin1600p.cma.edition.control.HeldKeys;
import com.hoyin1600p.cma.edition.observation.ObservationService;
import com.hoyin1600p.cma.edition.runtime.EditionRuntimePaths;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shared CMA-owned spectator benchmark engine for multi-version editions.
 * Performs no sampling or movement while idle.
 */
public final class EditionBenchmarkService {
    private static final Logger LOGGER = LoggerFactory.getLogger("cma/benchmark");
    private static final int FOCUS_RECOVERY_TICKS = 40;
    private static final int SPARK_SETTLE_TICKS = 40;
    private static final int SPARK_REPORT_TIMEOUT_TICKS = 200;
    private static final int REPORT_SCREENSHOT_WAIT_TICKS = 100;
    private static final int MAX_REPORT_SCREENSHOTS = 10;
    private static final long MAX_SCREENSHOT_BYTES = 5_242_880L;
    private static final long MAX_TOTAL_SCREENSHOT_BYTES = 20_971_520L;
    private static final String GPU_UNAVAILABLE_REASON =
            "OpenGL context unavailable (non-OpenGL/Vulkan backend or off render thread)";
    private static final String COMPARISON_UNAVAILABLE_REASON =
            "Comparison modes (compare/compare-exact) require a supported optimization toggle "
                    + "(e.g. VRO Compare Mode), which is unavailable on this edition";

    private static final ExecutorService FILE_WORK = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "cma-edition-benchmark-files");
        thread.setDaemon(true);
        return thread;
    });

    private static final EditionBenchmarkService INSTANCE = new EditionBenchmarkService();

    private final EditionSparkMonitor sparkMonitor = new EditionSparkMonitor();
    private EditionRuntimePaths paths;
    private EditionPlatform platform;
    private ChatFeed chatFeed;
    private HeldKeys heldKeys;
    private ObservationService observationService;
    private FrameMonitor frameMonitor = new FrameMonitor();
    private Minecraft activeMinecraft;

    private CompletableFuture<Map<String, Object>> preparation;
    private CompletableFuture<BenchmarkResultWriter.WrittenArtifacts> writing;

    private Settings settings = Settings.defaults();
    private String baselineFile = "";
    private List<String> independentVariables = List.of();
    private State state = State.IDLE;
    private State interruptionOrigin;
    private EditionBenchmarkRoute.Loaded loadedRoute;
    private List<TrialPlan> plans = List.of();
    private BenchmarkResult result;
    private PlayerState originalPlayerState;
    private BenchmarkFrameSeries frames;
    private final Map<String, BenchmarkFrameSeries> segmentFrames = new LinkedHashMap<>();
    private final Map<String, Integer> segmentOrder = new LinkedHashMap<>();
    private final List<BenchmarkResult.Hitch> trialHitches = new ArrayList<>();
    private BenchmarkGpuTimer gpuTimer;
    private BenchmarkInstrumentation.Snapshot trialInstrumentationStart;
    private EditionBenchmarkProbe.AllocationState allocationState;
    private BenchmarkResult.GcSnapshot runStartGc;
    private BenchmarkResult.GcSnapshot trialStartGc;
    private BenchmarkResult.ContextSnapshot trialStartContext;
    private final List<BenchmarkResult.ContextSnapshot> periodicContext = new ArrayList<>();
    private final Map<String, PendingScreenshot> pendingScreenshots = new LinkedHashMap<>();
    private final Map<String, ObservationService.CaptureRequest> pendingScreenshotRequests = new LinkedHashMap<>();
    private final List<String> incompleteScreenshotRequests = new ArrayList<>();
    private final Set<String> requestedConditionScreenshots = new HashSet<>();
    private int inFlightScreenshotDecodes;

    private int currentTrialIndex;
    private int routePointIndex;
    private int stateTicks;
    private int trialTicks;
    private int completedPreloads;
    private int sparkWaitTicks;
    private int reportWaitTicks;
    private int routeHoldTicks;
    private int originalRenderDistance;
    private long runTick;
    private long previousFrameStartNanos;
    private final RenderPassTracker renderPassTracker = new RenderPassTracker();
    private boolean trialWarmupCaptureDrainTimedOut;
    private long trialSkippedRenderPassFrames;
    private long trialFrameNumber;
    private long runFrames;
    private boolean frameBudgetExceeded;
    private long completionSequence;
    private String lastResultPath = "";
    private String lastReportPath = "";
    private String lastCompletionError = "";
    private boolean sparkStarted;
    private boolean sparkStopInvoked;
    private String currentSegment = "setup";
    private String currentPhase = "setup";

    private EditionBenchmarkService() {
    }

    public static EditionBenchmarkService get() {
        return INSTANCE;
    }

    public synchronized void initialize(
            EditionRuntimePaths paths,
            EditionPlatform platform,
            ChatFeed chatFeed,
            HeldKeys heldKeys,
            FrameMonitor frameMonitor,
            ObservationService observationService
    ) {
        this.paths = paths;
        this.platform = platform;
        this.chatFeed = chatFeed;
        this.heldKeys = heldKeys;
        if (frameMonitor != null) {
            this.frameMonitor = frameMonitor;
        }
        this.observationService = observationService;
    }

    public synchronized void initialize(
            EditionRuntimePaths paths,
            EditionPlatform platform,
            ChatFeed chatFeed,
            FrameMonitor frameMonitor,
            ObservationService observationService
    ) {
        initialize(paths, platform, chatFeed, null, frameMonitor, observationService);
    }

    public synchronized void setObservationService(ObservationService observationService) {
        this.observationService = observationService;
    }

    public synchronized FrameMonitor frameMonitor() {
        return frameMonitor;
    }

    public synchronized boolean comparisonAvailable() {
        return false;
    }

    public synchronized Map<String, Object> configure(Map<String, Object> requested) {
        if (isRunning()) {
            throw new IllegalStateException("Benchmark settings cannot change during a run");
        }
        Map<String, Object> changes = new LinkedHashMap<>(requested == null ? Map.of() : requested);
        String nextBaseline = changes.containsKey("baselineFile")
                ? String.valueOf(changes.remove("baselineFile")) : baselineFile;
        if (!nextBaseline.isEmpty() && !nextBaseline.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,200}\\.json")) {
            throw new IllegalArgumentException(
                    "baselineFile must be an exact benchmark JSON filename, without directories");
        }
        List<String> nextVariables = changes.containsKey("independentVariables")
                ? BenchmarkBaselinePolicy.validate(changes.remove("independentVariables")) : independentVariables;
        if (!nextVariables.isEmpty() && nextBaseline.isEmpty()) {
            throw new IllegalArgumentException("Declared differences require an explicit baselineFile");
        }
        settings = settings.updated(changes);
        baselineFile = nextBaseline;
        independentVariables = nextVariables;
        return status();
    }

    public synchronized String start(
            Minecraft minecraft, String mode, String profile, int count, String routeFile
    ) {
        if (isRunning()) {
            throw new IllegalStateException("A native CMA benchmark is already running");
        }
        if (minecraft == null || minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
            throw new IllegalStateException("A native CMA benchmark requires a loaded client world");
        }
        if (paths == null) {
            throw new IllegalStateException("Edition benchmark service is not initialized");
        }
        Mode requestedMode = Mode.parse(mode);
        if (requestedMode.comparison) {
            throw new IllegalStateException(COMPARISON_UNAVAILABLE_REASON);
        }
        if (requestedMode == Mode.COLD_GENERATION && settings.preloadRuns != 0) {
            throw new IllegalStateException("cold-generation requires preloadRuns=0 and a fresh cloned world");
        }
        if (requestedMode == Mode.COLD_GENERATION && settings.worldSnapshotId.isBlank()) {
            throw new IllegalStateException(
                    "cold-generation requires an explicit worldSnapshotId for clone provenance");
        }
        if (requestedMode == Mode.COLD_GENERATION && count != 1) {
            throw new IllegalStateException(
                    "cold-generation permits exactly one measured pass per fresh world clone");
        }
        if (requestedMode == Mode.COLD_GENERATION && minecraft.getSingleplayerServer() == null) {
            throw new IllegalStateException(
                    "cold-generation requires a local world clone with verifiable one-use provenance");
        }
        if (requestedMode == Mode.WARM_STREAMING && settings.preloadRuns < 1) {
            throw new IllegalStateException("warm-streaming requires at least one preload run");
        }
        EditionBenchmarkRoute.Loaded nextRoute;
        try {
            nextRoute = requestedMode == Mode.ROUTE
                    ? EditionBenchmarkRoute.load(paths, routeFile)
                    : EditionBenchmarkRoute.generated(minecraft, requestedMode.routeProfile);
        } catch (IOException exception) {
            throw new IllegalStateException(exception.getMessage(), exception);
        }

        int currentRenderDistance = BenchmarkCompat.renderDistance(minecraft);
        List<TrialPlan> nextPlans = buildPlans(requestedMode, count, settings, currentRenderDistance);
        if (nextPlans.size() > 100) {
            throw new IllegalArgumentException("Benchmark ladder expands beyond 100 measured trials");
        }
        if (requestedMode == Mode.COLD_GENERATION && nextPlans.size() != 1) {
            throw new IllegalArgumentException(
                    "cold-generation requires exactly one expanded trial; use a fresh clone for every ladder step");
        }
        if (sparkMonitor.session().map(EditionSparkMonitor.Session::running).orElse(false)) {
            throw new IllegalStateException("Stop the existing Spark session before starting a benchmark");
        }

        this.loadedRoute = nextRoute;
        this.plans = nextPlans;
        this.activeMinecraft = minecraft;
        currentTrialIndex = 0;
        routePointIndex = 1;
        stateTicks = 0;
        trialTicks = 0;
        completedPreloads = 0;
        sparkWaitTicks = 0;
        reportWaitTicks = 0;
        routeHoldTicks = 0;
        runTick = 0L;
        runFrames = 0L;
        renderPassTracker.resetRun();
        trialWarmupCaptureDrainTimedOut = false;
        frameBudgetExceeded = false;
        sparkStarted = false;
        sparkStopInvoked = false;
        interruptionOrigin = null;
        periodicContext.clear();
        pendingScreenshots.clear();
        pendingScreenshotRequests.clear();
        incompleteScreenshotRequests.clear();
        requestedConditionScreenshots.clear();
        cancelFrames();
        runStartGc = gcSnapshot();
        originalPlayerState = null;
        originalRenderDistance = currentRenderDistance;

        result = new BenchmarkResult();
        result.profileName = profile;
        result.baselineFile = baselineFile;
        result.independentVariables = independentVariables;
        result.mode = requestedMode.externalName;
        result.suiteProfile = requestedMode.routeProfile;
        result.cacheClassification = requestedMode.cacheClassification(settings.preloadRuns);
        result.factoryState = settings.factoryState;
        result.startedAt = Instant.now().toString();
        result.routeSource = loadedRoute.source();
        result.routeHashSha256 = loadedRoute.hashSha256();
        result.flightSpeedBlocksPerSecond = settings.speed;
        result.preloadRuns = settings.preloadRuns;
        result.warmupTicks = settings.warmupTicks;
        result.maxTrialTicks = settings.maxTrialTicks;
        result.requestedTrials = plans.size();
        result.metadata.putAll(EditionBenchmarkProbe.metadata(minecraft, platform, profile, settings.worldSnapshotId));
        result.metadata.put("nativeCmaBenchmark", true);
        result.metadata.put("vroAvailable", false);
        result.metadata.put("vroInitialOptimizationsEnabled", null);
        result.metadata.put("frameCsvEnabled", settings.frameCsv);
        result.metadata.put("reportScreenshots", settings.reportScreenshots);
        result.metadata.put("forceSpectator", settings.forceSpectator);
        result.metadata.put("sparkEnabled", requestedMode == Mode.DIAGNOSE && sparkMonitor.isAvailable(platform));
        result.metadata.put("sparkStartInvoked", false);
        result.metadata.put("sparkStopInvoked", false);
        result.metadata.put("suiteProfile", result.suiteProfile);
        result.metadata.put("cacheClassification", result.cacheClassification);
        result.metadata.put("factoryState", result.factoryState);
        result.metadata.put("speedLadder", settings.speedLadder);
        result.metadata.put("renderDistanceLadder", settings.renderDistanceLadder);
        result.metadata.put("observationIsolation",
                "routine captures, automatic profiling and defense suspended; owned screenshots only outside measurement");
        result.metadata.put("coldGenerationEvidence", requestedMode == Mode.COLD_GENERATION
                ? "operator-declared fresh clone; actual terrain generation timing is unavailable"
                : "not applicable");
        result.metadata.put("clientCpuScope", "unavailable");
        result.telemetryCapabilities.putAll(EditionBenchmarkProbe.capabilities(minecraft, platform));

        Path gameDirectory = paths.gameDirectory();
        Path registry = paths.runtimeDirectory().resolve("benchmarks").resolve("cold-clones");
        IntegratedServer server = minecraft.getSingleplayerServer();
        Path clone = requestedMode == Mode.COLD_GENERATION && server != null
                ? server.getWorldPath(LevelResource.ROOT) : null;
        preparation = CompletableFuture.supplyAsync(() -> {
            Map<String, Object> fingerprints = EditionBenchmarkProbe.fileFingerprints(gameDirectory);
            if (clone != null) {
                try {
                    claimColdClone(registry, clone);
                } catch (IOException exception) {
                    throw new CompletionException(exception);
                }
            }
            return fingerprints;
        }, FILE_WORK);

        state = State.PREPARING;
        BenchmarkIsolation.acquire();
        if (observationService != null) {
            observationService.discardRoutineCaptures();
        }
        EditionBenchmarkProbe.OsLoadSampler.latest();
        return "Preparing native CMA " + requestedMode.externalName + " benchmark '" + profile + "' with "
                + plans.size() + " measured trial(s); file fingerprints are collected off the client thread";
    }

    public synchronized String abort(String reason) {
        if (!isRunning()) {
            return "Native CMA benchmark is idle";
        }
        if (state == State.WRITING) {
            return "Measurement has stopped; report finalization is still pending";
        }
        if (preparation != null && !preparation.isDone()) {
            preparation.cancel(false);
        }
        String effectiveReason = reason == null || reason.isBlank() ? "Aborted" : reason;
        if (state == State.REPORT_WAIT || state == State.SPARK_WAIT) {
            recordIncompleteScreenshots();
            cancelPendingBenchmarkScreenshots();
            flushIncompleteScreenshotMetadata();
            if (inFlightScreenshotDecodes > 0) {
                result.metadata.put("inFlightScreenshotDecodesAtWrite", inFlightScreenshotDecodes);
            }
            result.stopReason = effectiveReason;
            result.valid = false;
            result.validityReason = effectiveReason;
            writeFinalResult();
            return "Aborted native CMA benchmark during report finalization";
        }
        cancelFrames();
        completeResult(activeMinecraft, effectiveReason);
        return "Aborted native CMA benchmark; completed trials were retained";
    }

    public synchronized boolean isRunning() {
        return state != State.IDLE;
    }

    public synchronized Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("apiVersion", 4);
        out.put("available", true);
        out.put("native", true);
        out.put("enabled", true);
        out.put("running", isRunning());
        out.put("state", state.externalName());
        out.put("status", statusText());
        out.put("mode", result == null ? "" : result.mode);
        out.put("profile", result == null ? "" : result.profileName);
        out.put("trial", plans.isEmpty() ? 0 : Math.min(currentTrialIndex + 1, plans.size()));
        out.put("currentTrial", plans.isEmpty() ? 0 : Math.min(currentTrialIndex + 1, plans.size()));
        out.put("requestedTrials", plans.size());
        out.put("completedTrials", result == null ? 0 : result.trials.size());
        out.put("runTick", runTick);
        out.put("completionSequence", completionSequence);
        out.put("lastResultPath", lastResultPath);
        out.put("lastReportPath", lastReportPath);
        out.put("lastCompletionError", lastCompletionError);
        out.put("valid", result != null && result.valid);
        out.put("validityReason", result == null ? "No run" : result.validityReason);
        int plannedDistance = state == State.IDLE || state == State.REPORT_WAIT || state == State.SPARK_WAIT
                || state == State.PREPARING || state == State.WRITING
                ? originalRenderDistance : currentPlan(activeMinecraft).renderDistance;
        out.put("plannedRenderDistance", plannedDistance);
        out.put("settings", settings.asMap());
        out.put("baselineFile", baselineFile);
        out.put("independentVariables", independentVariables);
        out.put("vroComparisonAvailable", false);
        out.put("comparisonAvailable", false);
        out.put("sparkAvailable", sparkMonitor.isAvailable(platform));
        return out;
    }

    public synchronized void onClientTick(Minecraft minecraft) {
        if (minecraft != null) {
            this.activeMinecraft = minecraft;
        }
        if (state == State.IDLE) {
            return;
        }
        if (state == State.WRITING) {
            tickWriting();
            return;
        }
        if (state == State.SPARK_WAIT) {
            tickSparkWait();
            return;
        }
        if (state == State.REPORT_WAIT) {
            tickReportWait();
            return;
        }
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            abort("Client world unloaded");
            return;
        }
        if (state == State.PREPARING) {
            tickPreparation(minecraft);
            return;
        }
        runTick++;
        if (frameBudgetExceeded) {
            abort("Run-level frame memory budget exceeded; reduce duration or trial count");
            return;
        }
        try {
            preparePlayer(minecraft);
            if (!BenchmarkCompat.isWindowFocused(minecraft) || ClientCompat.screen(minecraft) != null) {
                if (Mode.COLD_GENERATION.externalName.equals(result.mode)) {
                    abort("Cold-generation interrupted; discard this clone and use a fresh snapshot clone");
                    return;
                }
                if (state != State.FOCUS_WAIT) {
                    BenchmarkIsolation.measuring(false);
                    cancelFrames();
                    cancelGpuTimer();
                    interruptionOrigin = state;
                    state = State.FOCUS_WAIT;
                    stateTicks = 0;
                }
                return;
            }
            if (state == State.FOCUS_WAIT) {
                holdAtStart(minecraft);
                if (++stateTicks >= FOCUS_RECOVERY_TICKS) {
                    restartAfterInterruption(minecraft);
                }
                return;
            }
            if (!BenchmarkCompat.dimensionId(minecraft).equals(startPoint().dimension)) {
                abort("Dimension changed during benchmark");
                return;
            }

            switch (state) {
                case PRELOAD_WARMUP -> tickPreloadWarmup(minecraft);
                case PRELOAD_FLYING -> tickPreloadFlight(minecraft);
                case TRIAL_WARMUP -> tickTrialWarmup(minecraft);
                case SPARK_SETTLE -> tickSparkSettle(minecraft);
                case TRIAL_FLYING -> tickTrialFlight(minecraft);
                case PREPARING, WRITING, FOCUS_WAIT, SPARK_WAIT, REPORT_WAIT, IDLE -> {
                }
            }
        } catch (RuntimeException exception) {
            abort("Internal benchmark error: " + concise(exception));
        }
    }

    /**
     * Records frame-to-frame interval at {@code runTick} HEAD without spanning {@code ObservationService.renderEnd}.
     * Render-pass CPU/GPU timing is recorded separately by {@link #onRenderCpuStart}/{@link #onRenderCpuEnd}
     * and {@link #onRenderGpuStart}/{@link #onRenderGpuEnd} (or {@link #onRenderPassStart}/{@link #onRenderPassEnd}).
     */
    public synchronized void onFrameInterval(Minecraft minecraft) {
        frameMonitor.frameRendered();
        if (state != State.TRIAL_FLYING || frames == null || frameBudgetExceeded) {
            return;
        }
        if (runFrames >= 500_000L || trialFrameNumber >= 250_000L) {
            frameBudgetExceeded = true;
            return;
        }
        long now = System.nanoTime();
        long cpuNanos = renderPassTracker.consumeFrameCpuNanos();
        if (previousFrameStartNanos != 0L) {
            long intervalNanos = now - previousFrameStartNanos;
            if (cpuNanos >= 0L) {
                frames.add(intervalNanos, cpuNanos);
                segmentFrames.computeIfAbsent(currentSegment, ignored -> new BenchmarkFrameSeries(1024))
                        .add(intervalNanos, cpuNanos);
                segmentOrder.computeIfAbsent(currentSegment, ignored -> segmentOrder.size() + 1);
                trialFrameNumber++;
                runFrames++;
                if (intervalNanos / 1_000_000.0D >= settings.hitchThresholdMs
                        && trialHitches.size() < settings.maxHitches) {
                    trialHitches.add(recordHitch(minecraft, intervalNanos));
                }
            } else {
                trialSkippedRenderPassFrames++;
            }
        }
        previousFrameStartNanos = now;
    }

    /** Closes any open GPU query or abandoned CPU pass if a frame exits early or iconifies mid-frame. */
    public synchronized void onFrameEnd(Minecraft minecraft) {
        if (renderPassTracker.closeOpenGpu()) {
            if (gpuTimer != null) {
                gpuTimer.frameEnd();
            }
        }
        renderPassTracker.discardOpenCpu();
    }

    /** Starts CPU render timing (called from {@code GameRenderer.update} HEAD on 26.x). */
    public synchronized void onRenderCpuStart(Minecraft minecraft) {
        if (state != State.TRIAL_FLYING || frames == null || frameBudgetExceeded
                || (minecraft != null && ObservationService.isIconified(minecraft))) {
            return;
        }
        startRenderCpuUnchecked();
    }

    /** Starts GPU render timing (called from {@code GameRenderer.render} HEAD on 26.x). */
    public synchronized void onRenderGpuStart(Minecraft minecraft) {
        if (state != State.TRIAL_FLYING || frames == null || frameBudgetExceeded
                || (minecraft != null && ObservationService.isIconified(minecraft))) {
            return;
        }
        startRenderGpuUnchecked();
    }

    private void startRenderCpuUnchecked() {
        renderPassTracker.beginCpu(System.nanoTime());
    }

    private void startRenderGpuUnchecked() {
        if (previousFrameStartNanos != 0L && renderPassTracker.beginGpu() && gpuTimer != null) {
            gpuTimer.frameStart(trialFrameNumber, currentSegment);
        }
    }

    /** Ends GPU render timing (called from {@code GameRenderer.render} RETURN on 26.x). */
    public synchronized void onRenderGpuEnd(Minecraft minecraft) {
        if (renderPassTracker.endGpu() && gpuTimer != null) {
            gpuTimer.frameEnd();
        }
    }

    /** Ends CPU render timing (called from {@code GameRenderer.render} RETURN on 26.x). */
    public synchronized void onRenderCpuEnd(Minecraft minecraft) {
        renderPassTracker.endCpu(System.nanoTime());
    }

    /** Combined CPU+GPU start invoked by {@code GameRenderer.render} HEAD on 1.18.2–1.21.9. */
    public synchronized void onRenderPassStart(Minecraft minecraft) {
        if (state != State.TRIAL_FLYING || frames == null || frameBudgetExceeded
                || (minecraft != null && ObservationService.isIconified(minecraft))) {
            return;
        }
        startRenderCpuUnchecked();
        startRenderGpuUnchecked();
    }

    /** Combined GPU+CPU end invoked by {@code GameRenderer.render} RETURN on 1.18.2–1.21.9. */
    public synchronized void onRenderPassEnd(Minecraft minecraft) {
        onRenderGpuEnd(minecraft);
        onRenderCpuEnd(minecraft);
    }

    public synchronized void onWorldUnload() {
        if (isRunning()) {
            abort("Client world unloaded");
        }
        activeMinecraft = null;
    }

    public synchronized void onClientStopping() {
        if (isRunning()) {
            if (preparation != null && !preparation.isDone()) {
                preparation.cancel(true);
            }
            if (writing != null && !writing.isDone()) {
                writing.cancel(true);
            }
            cancelFrames();
            cancelGpuTimer();
            cancelPendingBenchmarkScreenshots();
            BenchmarkInstrumentation.setActive(false);
            BenchmarkIsolation.release();
            Minecraft minecraft = activeMinecraft;
            if (minecraft != null) {
                try {
                    restorePlayer(minecraft);
                } catch (RuntimeException exception) {
                    LOGGER.warn("Failed to restore player state on client stop: {}", concise(exception));
                }
                try {
                    restoreRenderDistance(minecraft);
                } catch (RuntimeException exception) {
                    LOGGER.warn("Failed to restore render distance on client stop: {}", concise(exception));
                }
            }
            sparkMonitor.reset();
            state = State.IDLE;
        }
        activeMinecraft = null;
    }

    public synchronized void onReset() {
        if (isRunning()) {
            abort("Control reset");
        } else {
            BenchmarkInstrumentation.setActive(false);
            BenchmarkIsolation.release();
        }
        if (state == State.IDLE) {
            sparkMonitor.reset();
        }
    }

    private void tickPreparation(Minecraft minecraft) {
        if (!preparation.isDone()) {
            return;
        }
        try {
            result.metadata.putAll(preparation.join());
            if (heldKeys != null) {
                heldKeys.releaseAll();
            }
            BaritoneService.get().stopIfPresent();
            originalPlayerState = PlayerState.capture(minecraft);
            BenchmarkInstrumentation.setActive(true);
            applyPlan(minecraft, plans.get(0));
            preparePlayer(minecraft);
            teleportTo(minecraft, startPoint());
            holdAtStart(minecraft);
            requestScreenshot(minecraft, "benchmark start", "", 0);
            state = settings.preloadRuns > 0 ? State.PRELOAD_WARMUP : State.TRIAL_WARMUP;
            if (state == State.TRIAL_WARMUP) {
                beginTrialWarmup(minecraft);
            }
        } catch (RuntimeException exception) {
            abort("Benchmark setup failed: " + concise(exception));
        }
    }

    private void tickPreloadWarmup(Minecraft minecraft) {
        holdAtStart(minecraft);
        if (++stateTicks >= Math.min(100, settings.warmupTicks)) {
            routePointIndex = 1;
            routeHoldTicks = 0;
            stateTicks = 0;
            state = State.PRELOAD_FLYING;
        }
    }

    private void tickPreloadFlight(Minecraft minecraft) {
        if (!advanceRoute(minecraft)) {
            return;
        }
        completedPreloads++;
        if (completedPreloads >= settings.preloadRuns) {
            beginTrialWarmup(minecraft);
            return;
        }
        teleportTo(minecraft, startPoint());
        holdAtStart(minecraft);
        routePointIndex = 1;
        routeHoldTicks = 0;
        stateTicks = 0;
        state = State.PRELOAD_WARMUP;
    }

    private void beginTrialWarmup(Minecraft minecraft) {
        BenchmarkIsolation.measuring(false);
        TrialPlan plan = plans.get(currentTrialIndex);
        applyPlan(minecraft, plan);
        teleportTo(minecraft, startPoint());
        holdAtStart(minecraft);
        if (requestedConditionScreenshots.add(plan.condition)) {
            requestScreenshot(minecraft, "condition " + plan.condition, plan.condition, currentTrialIndex + 1);
        }
        routePointIndex = 1;
        routeHoldTicks = 0;
        currentSegment = "warmup";
        currentPhase = "warmup";
        trialTicks = 0;
        stateTicks = 0;
        trialWarmupCaptureDrainTimedOut = false;
        periodicContext.clear();
        cancelFrames();
        cancelGpuTimer();
        state = State.TRIAL_WARMUP;
    }

    private void tickTrialWarmup(Minecraft minecraft) {
        holdAtStart(minecraft);
        if (++stateTicks < settings.warmupTicks) {
            return;
        }
        if (observationService != null && !observationService.isCaptureIdle()) {
            if (stateTicks <= settings.warmupTicks + REPORT_SCREENSHOT_WAIT_TICKS) {
                return;
            }
            trialWarmupCaptureDrainTimedOut = true;
            recordIncompleteScreenshots();
            cancelPendingBenchmarkScreenshots();
            observationService.discardRoutineCaptures();
            if (result != null) {
                result.metadata.put("warmupCaptureDrainTimedOut", true);
            }
        }
        if (result.mode.equals(Mode.DIAGNOSE.externalName) && !sparkStarted && sparkMonitor.isAvailable(platform)) {
            startSpark(minecraft);
            state = State.SPARK_SETTLE;
            stateTicks = 0;
            return;
        }
        beginMeasuredTrial(minecraft);
    }

    private void tickSparkSettle(Minecraft minecraft) {
        holdAtStart(minecraft);
        if (++stateTicks >= SPARK_SETTLE_TICKS) {
            beginMeasuredTrial(minecraft);
        }
    }

    private void beginMeasuredTrial(Minecraft minecraft) {
        BenchmarkIsolation.measuring(true);
        trialTicks = 0;
        routePointIndex = 1;
        trialStartGc = gcSnapshot();
        trialStartContext = context(minecraft, runTick);
        periodicContext.clear();
        segmentFrames.clear();
        segmentOrder.clear();
        trialHitches.clear();
        trialFrameNumber = 0L;
        trialSkippedRenderPassFrames = 0L;
        EditionBenchmarkRoute.RoutePoint firstTarget =
                loadedRoute.route().points.get(Math.min(1, loadedRoute.route().points.size() - 1));
        currentSegment = segmentOf(firstTarget);
        currentPhase = phaseOf(firstTarget);
        allocationState = new EditionBenchmarkProbe.AllocationState();
        trialInstrumentationStart = BenchmarkInstrumentation.snapshot();
        gpuTimer = new BenchmarkGpuTimer();
        gpuTimer.begin(BenchmarkCompat.hasOpenGlContext(minecraft), GPU_UNAVAILABLE_REASON);
        frames = new BenchmarkFrameSeries(2048);
        previousFrameStartNanos = 0L;
        renderPassTracker.beginTrial();
        state = State.TRIAL_FLYING;
    }

    private void tickTrialFlight(Minecraft minecraft) {
        trialTicks++;
        if (trialTicks % 20 == 0) {
            periodicContext.add(context(minecraft, runTick));
        }
        if (sparkStarted) {
            sparkMonitor.pollChat(chatFeed);
        }
        if (trialTicks >= settings.maxTrialTicks) {
            finishTrial(minecraft, false);
        } else if (advanceRoute(minecraft)) {
            finishTrial(minecraft, true);
        }
    }

    private void finishTrial(Minecraft minecraft, boolean completedRoute) {
        BenchmarkIsolation.measuring(false);
        BenchmarkFrameSeries finished = finishFrames();
        TrialPlan plan = plans.get(currentTrialIndex);
        BenchmarkGpuTimer.Result gpu = gpuTimer == null
                ? new BenchmarkGpuTimer.Result(false, "not started", new long[0], Map.of()) : gpuTimer.finish();
        gpuTimer = null;

        BenchmarkResult.Trial trial = new BenchmarkResult.Trial();
        trial.index = currentTrialIndex + 1;
        trial.condition = plan.condition;
        trial.vroOptimizationsEnabled = null;
        trial.completedRoute = completedRoute;
        trial.elapsedTicks = trialTicks;
        trial.speedBlocksPerSecond = plan.speed;
        trial.renderDistance = plan.renderDistance;
        trial.factoryState = settings.factoryState;
        boolean trialObserved = renderPassTracker.trialObserved();
        trial.rawIntervalsNanos = finished.intervals();
        trial.rawCpuNanos = trialObserved ? finished.cpuTimes() : new long[0];
        trial.frameIntervals = BenchmarkFrameStats.fromNanos(trial.rawIntervalsNanos);
        trial.clientCpu = BenchmarkFrameStats.fromNanos(trial.rawCpuNanos);
        trial.rawGpuNanos = trialObserved ? gpu.nanos() : new long[0];
        trial.rawGpuByFrameNanos = trialObserved ? gpu.aligned(trial.rawIntervalsNanos.length) : new long[0];
        trial.instrumentation.put("gpuUnmatchedFrames",
                trialObserved ? trial.rawIntervalsNanos.length - gpu.byFrame().size() : 0);
        trial.instrumentation.put("warmupCaptureDrainTimedOut", trialWarmupCaptureDrainTimedOut);
        trial.instrumentation.put("skippedRenderPassFrames", trialSkippedRenderPassFrames);
        trial.gpuFrame = BenchmarkFrameStats.fromNanos(trial.rawGpuNanos);
        trial.gcDelta = gcSnapshot().delta(trialStartGc);
        trial.startContext = trialStartContext;
        trial.endContext = context(minecraft, runTick);
        trial.periodicContext = new ArrayList<>(periodicContext);
        trial.hitches = new ArrayList<>(trialHitches);
        trial.instrumentation.putAll(BenchmarkInstrumentation.snapshot().delta(trialInstrumentationStart).asMap());
        boolean gpuSupported = trialObserved && gpu.supported();
        trial.instrumentation.put("gpuTimerSupported", gpuSupported);
        trial.instrumentation.put("gpuTimerQuery", gpuSupported);
        trial.instrumentation.put("gpuTimerUnavailableReason",
                trialObserved ? gpu.unavailableReason() : "render pass hook was not observed during this trial");
        trial.segments = segmentResults(gpu.bySegment(), trialObserved);
        result.trials.add(trial);

        if (!completedRoute || trial.rawIntervalsNanos.length == 0) {
            completeResult(minecraft,
                    !completedRoute ? "Route deadline exceeded; measured route is incomplete"
                            : "No rendered frames were measured");
            return;
        }

        currentTrialIndex++;
        if (currentTrialIndex >= plans.size()) {
            completeResult(minecraft, "Completed all measured trials");
        } else if (settings.preloadRuns > 0 && ladderStepChanged(plan, plans.get(currentTrialIndex))) {
            completedPreloads = 0;
            applyPlan(minecraft, plans.get(currentTrialIndex));
            teleportTo(minecraft, startPoint());
            holdAtStart(minecraft);
            routePointIndex = 1;
            routeHoldTicks = 0;
            stateTicks = 0;
            state = State.PRELOAD_WARMUP;
        } else {
            beginTrialWarmup(minecraft);
        }
    }

    private boolean advanceRoute(Minecraft minecraft) {
        if (routePointIndex >= loadedRoute.route().points.size()) {
            return true;
        }
        EditionBenchmarkRoute.RoutePoint point = loadedRoute.route().points.get(routePointIndex);
        currentSegment = segmentOf(point);
        currentPhase = phaseOf(point);
        if (!moveToward(minecraft, point)) {
            return false;
        }
        if (routeHoldTicks < point.holdTicks) {
            routeHoldTicks++;
            return false;
        }
        routeHoldTicks = 0;
        if (state == State.PRELOAD_FLYING && completedPreloads == 0) {
            requestScreenshot(minecraft, "route " + routePointIndex + " " + point.label, "preload", 0);
        }
        routePointIndex++;
        return routePointIndex >= loadedRoute.route().points.size();
    }

    private boolean moveToward(Minecraft minecraft, EditionBenchmarkRoute.RoutePoint target) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return false;
        }
        double dx = target.x - player.getX();
        double dy = target.y - player.getY();
        double dz = target.z - player.getZ();
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double step = currentPlan(minecraft).speed / 20.0D;
        if (distance <= step) {
            setPlayerPose(minecraft, target.x, target.y, target.z, target.yaw, target.pitch);
            return true;
        }
        double scale = step / distance;
        setPlayerPose(minecraft,
                player.getX() + dx * scale,
                player.getY() + dy * scale,
                player.getZ() + dz * scale,
                approachAngle(player.getYRot(), target.yaw, 12.0F),
                approachAngle(player.getXRot(), target.pitch, 8.0F));
        return false;
    }

    private void restartAfterInterruption(Minecraft minecraft) {
        State previous = interruptionOrigin;
        interruptionOrigin = null;
        stateTicks = 0;
        cancelFrames();
        if (previous == State.PRELOAD_WARMUP || previous == State.PRELOAD_FLYING) {
            teleportTo(minecraft, startPoint());
            holdAtStart(minecraft);
            routePointIndex = 1;
            routeHoldTicks = 0;
            state = State.PRELOAD_WARMUP;
        } else {
            beginTrialWarmup(minecraft);
        }
    }

    private void completeResult(Minecraft minecraft, String reason) {
        List<String> cleanupErrors = new ArrayList<>();
        attemptCleanup("frame capture", this::cancelFrames, cleanupErrors);
        attemptCleanup("GPU capture", this::cancelGpuTimer, cleanupErrors);
        BenchmarkInstrumentation.setActive(false);
        BenchmarkIsolation.release();
        if (minecraft != null) {
            attemptCleanup("player", () -> restorePlayer(minecraft), cleanupErrors);
            attemptCleanup("render distance", () -> restoreRenderDistance(minecraft), cleanupErrors);
        }
        if (!cleanupErrors.isEmpty()) {
            result.metadata.put("cleanupErrors", cleanupErrors);
            reason = "Benchmark cleanup incomplete: " + String.join("; ", cleanupErrors);
        }
        if (result != null) {
            result.metadata.put("clientCpuScope", renderPassTracker.runObserved() ? "render" : "unavailable");
        }
        result.stopReason = reason;
        result.valid = "Completed all measured trials".equals(reason)
                && result.trials.size() == result.requestedTrials
                && result.trials.stream().allMatch(trial -> trial.completedRoute && trial.frameIntervals.frames() > 0);
        result.validityReason = result.valid ? "All requested routes completed with rendered samples" : reason;
        result.finishedAt = Instant.now().toString();
        result.gcDelta = gcSnapshot().delta(runStartGc);

        if (sparkStarted && !sparkStopInvoked) {
            stopSpark(minecraft);
            state = State.SPARK_WAIT;
            sparkWaitTicks = 0;
            return;
        }
        beginReportWait();
    }

    private static void attemptCleanup(String name, Runnable cleanup, List<String> errors) {
        try {
            cleanup.run();
        } catch (RuntimeException exception) {
            errors.add(name + ": " + concise(exception));
        }
    }

    private void tickSparkWait() {
        sparkWaitTicks++;
        sparkMonitor.pollChat(chatFeed);
        if (sparkMonitor.lastReport().isPresent() || sparkWaitTicks >= SPARK_REPORT_TIMEOUT_TICKS) {
            beginReportWait();
        }
    }

    private void beginReportWait() {
        state = State.REPORT_WAIT;
        reportWaitTicks = 0;
        if (pendingScreenshots.isEmpty() && inFlightScreenshotDecodes == 0) {
            flushIncompleteScreenshotMetadata();
            writeFinalResult();
        }
    }

    private void tickReportWait() {
        reportWaitTicks++;
        if ((pendingScreenshots.isEmpty() && inFlightScreenshotDecodes == 0)
                || reportWaitTicks >= REPORT_SCREENSHOT_WAIT_TICKS) {
            if (!pendingScreenshots.isEmpty()) {
                recordIncompleteScreenshots();
                cancelPendingBenchmarkScreenshots();
            }
            if (inFlightScreenshotDecodes > 0 && result != null) {
                result.metadata.put("inFlightScreenshotDecodesAtWrite", inFlightScreenshotDecodes);
            }
            flushIncompleteScreenshotMetadata();
            writeFinalResult();
        }
    }

    private void recordIncompleteScreenshots() {
        for (String token : pendingScreenshots.keySet()) {
            if (token.startsWith("benchmark:") && !incompleteScreenshotRequests.contains(token)) {
                incompleteScreenshotRequests.add(token);
            }
        }
    }

    private void cancelPendingBenchmarkScreenshots() {
        List<ObservationService.CaptureRequest> toCancel = new ArrayList<>();
        for (String token : new ArrayList<>(pendingScreenshotRequests.keySet())) {
            if (token.startsWith("benchmark:")) {
                ObservationService.CaptureRequest request = pendingScreenshotRequests.remove(token);
                if (request != null) {
                    toCancel.add(request);
                }
                pendingScreenshots.remove(token);
            }
        }
        pendingScreenshots.keySet().removeIf(token -> token.startsWith("benchmark:"));
        if (observationService != null) {
            for (ObservationService.CaptureRequest request : toCancel) {
                observationService.cancel(request);
            }
        }
    }

    private void flushIncompleteScreenshotMetadata() {
        if (result != null && !incompleteScreenshotRequests.isEmpty()) {
            result.metadata.put("incompleteScreenshotRequests", new ArrayList<>(incompleteScreenshotRequests));
        }
    }

    private void writeFinalResult() {
        if (sparkStarted) {
            sparkMonitor.lastReport().ifPresent(report -> {
                Map<String, Object> spark = new LinkedHashMap<>();
                spark.put("viewerUrl", report.viewerUrl());
                spark.put("key", report.key());
                spark.put("rawDataUrl", report.rawDataUrl());
                spark.put("capturedAt", report.capturedAt().toString());
                spark.put("sessionName", report.sessionName());
                result.sparkReport = spark;
            });
        }
        BenchmarkResult finishedResult = result;
        boolean frameCsv = settings.frameCsv;
        Path benchmarkRoot = paths.runtimeDirectory().resolve("benchmarks");
        state = State.WRITING;
        writing = CompletableFuture.supplyAsync(() -> {
            finishedResult.conditions = BenchmarkAggregation.aggregateConditions(finishedResult.trials);
            finishedResult.comparison = finishedResult.valid
                    ? BenchmarkAggregation.comparison(finishedResult.conditions) : null;
            try {
                return BenchmarkResultWriter.write(benchmarkRoot, finishedResult, frameCsv);
            } catch (IOException exception) {
                throw new CompletionException(exception);
            }
        }, FILE_WORK);
    }

    private void tickWriting() {
        if (!writing.isDone()) {
            return;
        }
        try {
            BenchmarkResultWriter.WrittenArtifacts artifacts = writing.join();
            lastResultPath = artifacts.json().toString();
            lastReportPath = artifacts.html().toString();
            lastCompletionError = "";
            LOGGER.info("CMA benchmark report written: {}", artifacts.html());
        } catch (RuntimeException exception) {
            lastResultPath = "";
            lastReportPath = "";
            lastCompletionError = concise(exception);
            LOGGER.warn("CMA benchmark failed to write its result: {}", lastCompletionError);
        } finally {
            state = State.IDLE;
            completionSequence++;
        }
    }

    private void requestScreenshot(Minecraft minecraft, String label, String condition, int trial) {
        if (!settings.reportScreenshots || result == null || observationService == null
                || pendingScreenshots.size() >= MAX_REPORT_SCREENSHOTS || BenchmarkIsolation.measuring()) {
            return;
        }
        if (minecraft == null || !minecraft.isSameThread()) {
            return;
        }
        String token = "benchmark:" + UUID.randomUUID().toString().substring(0, 8);
        PendingScreenshot pending = new PendingScreenshot(label, condition, trial);
        pendingScreenshots.put(token, pending);
        try {
            ObservationService.CaptureRequest request = observationService.request(
                    minecraft, token, ObservationService.CaptureSource.WORLD);
            pendingScreenshotRequests.put(token, request);
            request.result().whenComplete((data, error) -> onScreenshotCompleted(token, data, error));
        } catch (RuntimeException exception) {
            pendingScreenshots.remove(token);
            pendingScreenshotRequests.remove(token);
        }
    }

    private void onScreenshotCompleted(String token, Map<String, Object> data, Throwable error) {
        PendingScreenshot pending;
        BenchmarkResult targetResult;
        Path observationRoot;
        synchronized (this) {
            pendingScreenshotRequests.remove(token);
            pending = pendingScreenshots.remove(token);
            if (pending == null || error != null || data == null || result == null || paths == null
                    || state == State.IDLE || state == State.WRITING
                    || result.screenshots.size() >= MAX_REPORT_SCREENSHOTS) {
                return;
            }
            targetResult = result;
            observationRoot = paths.runtimeDirectory().resolve("observations").toAbsolutePath().normalize();
            inFlightScreenshotDecodes++;
        }
        try {
            Object imagePathValue = data.get("imagePath");
            if (imagePathValue == null) {
                return;
            }
            Path image = Path.of(String.valueOf(imagePathValue)).toAbsolutePath().normalize();
            if (!image.startsWith(observationRoot) || !Files.isRegularFile(image)) {
                return;
            }
            long size = Files.size(image);
            if (size <= 0L || size > MAX_SCREENSHOT_BYTES) {
                return;
            }
            byte[] bytes = Files.readAllBytes(image);
            String digest = sha256(bytes);
            int[] dimensions = readImageDimensions(bytes);
            BenchmarkResult.ReportScreenshot screenshot = new BenchmarkResult.ReportScreenshot();
            screenshot.label = pending.label;
            screenshot.capturedAt = Instant.now().toString();
            screenshot.condition = pending.condition;
            screenshot.trial = pending.trial;
            Object frameId = data.get("frameId");
            screenshot.observationFrameId = frameId instanceof Number number ? number.longValue() : 0L;
            screenshot.width = dimensions[0];
            screenshot.height = dimensions[1];
            screenshot.sha256 = digest;
            screenshot.jpegBytes = bytes;
            synchronized (this) {
                if (result != targetResult || state == State.IDLE || state == State.WRITING
                        || result.screenshots.size() >= MAX_REPORT_SCREENSHOTS
                        || screenshotBytes() + bytes.length > MAX_TOTAL_SCREENSHOT_BYTES) {
                    return;
                }
                result.screenshots.add(screenshot);
            }
        } catch (IOException | RuntimeException ignored) {
            // Screenshots enrich the report but never invalidate benchmark measurements.
        } finally {
            synchronized (this) {
                inFlightScreenshotDecodes--;
            }
        }
    }

    private static int[] readImageDimensions(byte[] bytes) throws IOException {
        try (ImageInputStream stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                return new int[]{0, 0};
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                return new int[]{reader.getWidth(0), reader.getHeight(0)};
            } finally {
                reader.dispose();
            }
        }
    }

    private long screenshotBytes() {
        long total = 0L;
        for (BenchmarkResult.ReportScreenshot screenshot : result.screenshots) {
            total += screenshot.jpegBytes.length;
        }
        return total;
    }

    private static void claimColdClone(Path registry, Path worldClone) throws IOException {
        Files.createDirectories(registry);
        Path marker = registry.resolve(EditionRuntimePaths.instanceKey(worldClone.toRealPath()) + ".used");
        try {
            Files.writeString(marker, "Cold benchmark clone consumed at " + Instant.now(),
                    StandardOpenOption.CREATE_NEW);
        } catch (FileAlreadyExistsException exception) {
            throw new IOException(
                    "This world clone was already used for a cold benchmark; create a new clone directory",
                    exception);
        }
    }

    private void startSpark(Minecraft minecraft) {
        String name = "benchmark-" + result.profileName;
        if (sparkMonitor.start(minecraft, platform, chatFeed, name)) {
            sparkStarted = true;
            result.metadata.put("sparkStartInvoked", true);
        }
    }

    private void stopSpark(Minecraft minecraft) {
        sparkMonitor.stop(minecraft, chatFeed);
        sparkStopInvoked = true;
        result.metadata.put("sparkStopInvoked", true);
    }

    @SuppressWarnings("deprecation") // NeoForge 1.21.1 deprecates Abilities.mayfly; vanilla/Fabric use it across 1.18.2-26.4
    private void preparePlayer(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        player.setDeltaMovement(0.0D, 0.0D, 0.0D);
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.getAbilities().invulnerable = true;
        player.noPhysics = true;
        if (settings.forceSpectator && originalPlayerState != null
                && !"spectator".equals(originalPlayerState.gameMode)
                && !originalPlayerState.spectatorCommandSent) {
            originalPlayerState.spectatorCommandSent = true;
            BenchmarkCompat.sendCommand(minecraft, "gamemode spectator");
        }
    }

    private void teleportTo(Minecraft minecraft, EditionBenchmarkRoute.RoutePoint point) {
        if (minecraft.player == null) {
            return;
        }
        BenchmarkCompat.sendCommand(minecraft, String.format(Locale.ROOT,
                "tp @s %.6f %.6f %.6f %.3f %.3f",
                point.x, point.y, point.z, point.yaw, point.pitch));
    }

    private void holdAtStart(Minecraft minecraft) {
        EditionBenchmarkRoute.RoutePoint point = startPoint();
        setPlayerPose(minecraft, point.x, point.y, point.z, point.yaw, point.pitch);
    }

    private static void setPlayerPose(
            Minecraft minecraft, double x, double y, double z, float yaw, float pitch
    ) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        player.setDeltaMovement(0.0D, 0.0D, 0.0D);
        BenchmarkCompat.moveLocalPlayer(minecraft, x, y, z, yaw, pitch);
    }

    private EditionBenchmarkRoute.RoutePoint startPoint() {
        return loadedRoute.route().points.get(0);
    }

    private BenchmarkFrameSeries finishFrames() {
        BenchmarkFrameSeries finished = frames == null ? new BenchmarkFrameSeries(0) : frames;
        cancelFrames();
        return finished;
    }

    private void cancelFrames() {
        frames = null;
        previousFrameStartNanos = 0L;
        renderPassTracker.cancelFrameState();
    }

    private void cancelGpuTimer() {
        if (gpuTimer != null) {
            gpuTimer.finish();
        }
        gpuTimer = null;
    }

    private BenchmarkResult.ContextSnapshot context(Minecraft minecraft, long tick) {
        return EditionBenchmarkProbe.context(
                minecraft, tick, currentSegment, currentPhase,
                settings.factoryState, currentPlan(minecraft).speed, allocationState
        );
    }

    private void restorePlayer(Minecraft minecraft) {
        if (originalPlayerState != null) {
            originalPlayerState.restore(minecraft, settings.forceSpectator);
            originalPlayerState = null;
        }
    }

    private TrialPlan currentPlan(Minecraft minecraft) {
        if (plans.isEmpty()) {
            int rd = minecraft == null ? originalRenderDistance : BenchmarkCompat.renderDistance(minecraft);
            return new TrialPlan("standard", settings.speed, rd);
        }
        return plans.get(Math.min(currentTrialIndex, plans.size() - 1));
    }

    private static boolean ladderStepChanged(TrialPlan left, TrialPlan right) {
        return Double.compare(left.speed, right.speed) != 0 || left.renderDistance != right.renderDistance;
    }

    private void applyPlan(Minecraft minecraft, TrialPlan plan) {
        if (plan == null || BenchmarkCompat.renderDistance(minecraft) == plan.renderDistance) {
            return;
        }
        try {
            BenchmarkCompat.setRenderDistance(minecraft, plan.renderDistance);
        } catch (RuntimeException exception) {
            if (result != null) {
                result.metadata.put("renderDistanceApplyError", concise(exception));
            }
        }
    }

    private void restoreRenderDistance(Minecraft minecraft) {
        if (originalRenderDistance <= 0 || BenchmarkCompat.renderDistance(minecraft) == originalRenderDistance) {
            return;
        }
        BenchmarkCompat.setRenderDistance(minecraft, originalRenderDistance);
    }

    private List<BenchmarkResult.Segment> segmentResults(Map<String, long[]> gpuBySegment, boolean trialObserved) {
        List<BenchmarkResult.Segment> out = new ArrayList<>();
        segmentFrames.entrySet().stream()
                .sorted(Map.Entry.comparingByKey((left, right) -> Integer.compare(
                        segmentOrder.getOrDefault(left, Integer.MAX_VALUE),
                        segmentOrder.getOrDefault(right, Integer.MAX_VALUE))))
                .forEach(entry -> {
                    BenchmarkFrameSeries series = entry.getValue();
                    BenchmarkResult.Segment segment = new BenchmarkResult.Segment();
                    segment.order = segmentOrder.getOrDefault(entry.getKey(), out.size() + 1);
                    segment.name = entry.getKey();
                    segment.phase = phaseForSegment(entry.getKey());
                    segment.frames = series.size();
                    segment.frameIntervals = BenchmarkFrameStats.fromNanos(series.intervals());
                    segment.clientCpu = BenchmarkFrameStats.fromNanos(
                            trialObserved ? series.cpuTimes() : new long[0]);
                    segment.gpuFrame = BenchmarkFrameStats.fromNanos(
                            trialObserved ? gpuBySegment.getOrDefault(entry.getKey(), new long[0]) : new long[0]);
                    segment.hitchesOver50Ms = (int) trialHitches.stream()
                            .filter(hitch -> entry.getKey().equals(hitch.segment) && hitch.frameMs > 50.0D).count();
                    EditionBenchmarkRoute.RoutePoint first = loadedRoute.route().points.stream()
                            .filter(point -> entry.getKey().equals(segmentOf(point))).findFirst().orElse(null);
                    EditionBenchmarkRoute.RoutePoint last = loadedRoute.route().points.stream()
                            .filter(point -> entry.getKey().equals(segmentOf(point))).reduce((a, b) -> b).orElse(null);
                    if (first != null) {
                        segment.startX = first.x;
                        segment.startZ = first.z;
                    }
                    if (last != null) {
                        segment.endX = last.x;
                        segment.endZ = last.z;
                    }
                    out.add(segment);
                });
        return out;
    }

    private BenchmarkResult.Hitch recordHitch(Minecraft minecraft, long intervalNanos) {
        BenchmarkResult.Hitch hitch = new BenchmarkResult.Hitch();
        hitch.trial = currentTrialIndex + 1;
        hitch.frame = trialFrameNumber;
        hitch.frameMs = intervalNanos / 1_000_000.0D;
        hitch.segment = currentSegment;
        hitch.phase = currentPhase;
        hitch.speedBlocksPerSecond = currentPlan(minecraft).speed;
        hitch.factoryState = settings.factoryState;
        if (minecraft != null && minecraft.player != null) {
            hitch.x = minecraft.player.getX();
            hitch.y = minecraft.player.getY();
            hitch.z = minecraft.player.getZ();
            hitch.yaw = minecraft.player.getYRot();
            hitch.pitch = minecraft.player.getXRot();
        }
        if (minecraft != null) {
            hitch.loadedChunks = BenchmarkCompat.loadedChunkCount(minecraft);
            hitch.meshQueueDepth = BenchmarkCompat.pendingMeshCount(minecraft);
        }
        hitch.uploadQueueDepth = -1;
        return hitch;
    }

    private String phaseForSegment(String segment) {
        for (EditionBenchmarkRoute.RoutePoint point : loadedRoute.route().points) {
            if (segmentOf(point).equals(segment)) {
                return phaseOf(point);
            }
        }
        return "flight";
    }

    private static String segmentOf(EditionBenchmarkRoute.RoutePoint point) {
        if (point.segment != null && !point.segment.isBlank()) {
            return point.segment;
        }
        return point.label == null || point.label.isBlank() ? "unnamed" : point.label;
    }

    private static String phaseOf(EditionBenchmarkRoute.RoutePoint point) {
        return point.phase == null || point.phase.isBlank() ? "flight" : point.phase;
    }

    private static List<TrialPlan> buildPlans(
            Mode mode, int count, Settings settings, int currentRenderDistance
    ) {
        int runs = mode == Mode.DIAGNOSE ? 1 : count;
        List<Double> speeds = settings.speedLadder.isEmpty() ? List.of(settings.speed) : settings.speedLadder;
        List<Integer> distances = settings.renderDistanceLadder.isEmpty()
                ? List.of(currentRenderDistance) : settings.renderDistanceLadder;
        List<TrialPlan> out = new ArrayList<>();
        boolean ladder = speeds.size() > 1 || distances.size() > 1;
        for (double speed : speeds) {
            for (int distance : distances) {
                String label = ladder
                        ? String.format(Locale.ROOT, "standard @ %.2f bps / RD%d", speed, distance)
                        : "standard";
                for (int index = 0; index < runs; index++) {
                    out.add(new TrialPlan(label, speed, distance));
                }
            }
        }
        return List.copyOf(out);
    }

    private static BenchmarkResult.GcSnapshot gcSnapshot() {
        long count = 0L;
        long time = 0L;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (bean.getCollectionCount() > 0L) {
                count += bean.getCollectionCount();
            }
            if (bean.getCollectionTime() > 0L) {
                time += bean.getCollectionTime();
            }
        }
        return new BenchmarkResult.GcSnapshot(count, time);
    }

    private String statusText() {
        if (state == State.IDLE) {
            return lastResultPath.isBlank()
                    ? "Native CMA benchmark is idle"
                    : "Native CMA benchmark is idle; last result: " + lastResultPath;
        }
        return "Native CMA benchmark " + state.externalName() + ", trial "
                + Math.min(currentTrialIndex + 1, plans.size()) + "/" + plans.size() + ", tick " + runTick;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static float approachAngle(float current, float target, float maximumDelta) {
        float delta = wrapDegrees(target - current);
        return current + Math.max(-maximumDelta, Math.min(maximumDelta, delta));
    }

    private static float wrapDegrees(float value) {
        float wrapped = value % 360.0F;
        if (wrapped >= 180.0F) {
            wrapped -= 360.0F;
        }
        if (wrapped < -180.0F) {
            wrapped += 360.0F;
        }
        return wrapped;
    }

    private static String concise(Throwable throwable) {
        Throwable cause = throwable.getCause() == null ? throwable : throwable.getCause();
        return cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage());
    }

    private record TrialPlan(String condition, double speed, int renderDistance) {
    }

    private enum Mode {
        FLIGHT("flight", false, "mixed-worst-case"),
        RENDER_SWEEP("render-sweep", false, "render-sweep"),
        WARM_STREAMING("warm-streaming", false, "warm-streaming"),
        COLD_GENERATION("cold-generation", false, "cold-generation"),
        BOUNDARY_CHURN("boundary-churn", false, "boundary-churn"),
        CREATE_SIMULATION("create-simulation", false, "create-simulation"),
        MIXED_WORST_CASE("mixed-worst-case", false, "mixed-worst-case"),
        COMPARE("compare", true, "mixed-worst-case"),
        COMPARE_EXACT("compare-exact", true, "mixed-worst-case"),
        DIAGNOSE("diagnose", false, "mixed-worst-case"),
        ROUTE("route", false, "custom-route");

        private final String externalName;
        private final boolean comparison;
        private final String routeProfile;

        Mode(String externalName, boolean comparison, String routeProfile) {
            this.externalName = externalName;
            this.comparison = comparison;
            this.routeProfile = routeProfile;
        }

        static Mode parse(String value) {
            for (Mode mode : values()) {
                if (mode.externalName.equals(value)) {
                    return mode;
                }
            }
            throw new IllegalArgumentException("Unknown benchmark mode: " + value);
        }

        String cacheClassification(int preloadRuns) {
            if (this == COLD_GENERATION) {
                return "cold-generation";
            }
            if (this == WARM_STREAMING || preloadRuns > 0) {
                return "warm-streaming";
            }
            return "hot-memory-or-unclassified";
        }
    }

    private enum State {
        IDLE, PREPARING, WRITING, PRELOAD_WARMUP, PRELOAD_FLYING, TRIAL_WARMUP, SPARK_SETTLE,
        TRIAL_FLYING, FOCUS_WAIT, SPARK_WAIT, REPORT_WAIT;

        String externalName() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    public record Settings(
            double speed,
            int preloadRuns,
            int warmupTicks,
            int maxTrialTicks,
            int compareCycles,
            boolean frameCsv,
            boolean forceSpectator,
            boolean reportScreenshots,
            List<Double> speedLadder,
            List<Integer> renderDistanceLadder,
            String factoryState,
            String worldSnapshotId,
            double hitchThresholdMs,
            int maxHitches
    ) {
        private static final Set<String> FACTORY_STATES = Set.of(
                "unspecified", "stopped", "kinetic", "belts", "fluids", "contraptions", "trains", "mixed");
        private static final Set<String> SETTING_KEYS = Set.of(
                "speed", "preloadRuns", "warmupTicks", "maxTrialTicks",
                "compareCycles", "frameCsv", "forceSpectator", "reportScreenshots",
                "speedLadder", "renderDistanceLadder", "factoryState", "worldSnapshotId",
                "hitchThresholdMs", "maxHitches");

        static Settings defaults() {
            return new Settings(12.0D, 2, 200, 1200, 3, true, true, true,
                    List.of(), List.of(), "unspecified", "", 33.3D, 1000);
        }

        public Settings {
            speedLadder = speedLadder == null ? List.of() : List.copyOf(speedLadder);
            renderDistanceLadder = renderDistanceLadder == null ? List.of() : List.copyOf(renderDistanceLadder);
            factoryState = factoryState == null ? "unspecified" : factoryState.trim().toLowerCase(Locale.ROOT);
            worldSnapshotId = worldSnapshotId == null ? "" : worldSnapshotId.trim();
            if (!FACTORY_STATES.contains(factoryState)) {
                throw new IllegalArgumentException(
                        "factoryState must be unspecified, stopped, kinetic, belts, fluids, contraptions, trains, or mixed");
            }
            if (!worldSnapshotId.isEmpty() && !worldSnapshotId.matches("[A-Za-z0-9._-]{1,128}")) {
                throw new IllegalArgumentException(
                        "worldSnapshotId must use 1-128 letters, numbers, dots, dashes, or underscores");
            }
        }

        Settings updated(Map<String, Object> values) {
            for (String key : values.keySet()) {
                if (!SETTING_KEYS.contains(key)) {
                    throw new IllegalArgumentException("Unknown benchmark setting: " + key);
                }
            }
            return new Settings(
                    decimal(values, "speed", speed, 0.1D, 256.0D),
                    integer(values, "preloadRuns", preloadRuns, 0, 20),
                    integer(values, "warmupTicks", warmupTicks, 0, 72000),
                    integer(values, "maxTrialTicks", maxTrialTicks, 20, 72000),
                    integer(values, "compareCycles", compareCycles, 1, 20),
                    bool(values, "frameCsv", frameCsv),
                    bool(values, "forceSpectator", forceSpectator),
                    bool(values, "reportScreenshots", reportScreenshots),
                    doubles(values, "speedLadder", speedLadder, 0.1D, 256.0D),
                    integers(values, "renderDistanceLadder", renderDistanceLadder, 2, 64),
                    string(values, "factoryState", factoryState),
                    string(values, "worldSnapshotId", worldSnapshotId),
                    decimal(values, "hitchThresholdMs", hitchThresholdMs, 16.0D, 1000.0D),
                    integer(values, "maxHitches", maxHitches, 0, 5000)
            );
        }

        Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("speed", speed);
            out.put("preloadRuns", preloadRuns);
            out.put("warmupTicks", warmupTicks);
            out.put("maxTrialTicks", maxTrialTicks);
            out.put("compareCycles", compareCycles);
            out.put("frameCsv", frameCsv);
            out.put("forceSpectator", forceSpectator);
            out.put("reportScreenshots", reportScreenshots);
            out.put("speedLadder", speedLadder);
            out.put("renderDistanceLadder", renderDistanceLadder);
            out.put("factoryState", factoryState);
            out.put("worldSnapshotId", worldSnapshotId);
            out.put("hitchThresholdMs", hitchThresholdMs);
            out.put("maxHitches", maxHitches);
            return out;
        }

        private static int integer(Map<String, Object> values, String key, int fallback, int minimum, int maximum) {
            Object value = values.get(key);
            if (value == null) {
                return fallback;
            }
            if (!(value instanceof Number number)) {
                throw new IllegalArgumentException(key + " must be numeric");
            }
            int parsed = number.intValue();
            if (parsed < minimum || parsed > maximum) {
                throw new IllegalArgumentException(key + " must be between " + minimum + " and " + maximum);
            }
            return parsed;
        }

        private static double decimal(
                Map<String, Object> values, String key, double fallback, double minimum, double maximum
        ) {
            Object value = values.get(key);
            if (value == null) {
                return fallback;
            }
            if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
                throw new IllegalArgumentException(key + " must be a finite number");
            }
            double parsed = number.doubleValue();
            if (parsed < minimum || parsed > maximum) {
                throw new IllegalArgumentException(key + " must be between " + minimum + " and " + maximum);
            }
            return parsed;
        }

        private static boolean bool(Map<String, Object> values, String key, boolean fallback) {
            Object value = values.get(key);
            if (value == null) {
                return fallback;
            }
            if (!(value instanceof Boolean parsed)) {
                throw new IllegalArgumentException(key + " must be boolean");
            }
            return parsed;
        }

        private static String string(Map<String, Object> values, String key, String fallback) {
            Object value = values.get(key);
            if (value == null) {
                return fallback;
            }
            if (!(value instanceof String parsed)) {
                throw new IllegalArgumentException(key + " must be a string");
            }
            return parsed;
        }

        private static List<Double> doubles(
                Map<String, Object> values, String key, List<Double> fallback, double minimum, double maximum
        ) {
            Object value = values.get(key);
            if (value == null) {
                return fallback;
            }
            if (!(value instanceof List<?> list) || list.size() > 16) {
                throw new IllegalArgumentException(key + " must be an array with at most 16 values");
            }
            List<Double> out = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Number number) || !Double.isFinite(number.doubleValue())
                        || number.doubleValue() < minimum || number.doubleValue() > maximum) {
                    throw new IllegalArgumentException(key + " values must be between " + minimum + " and " + maximum);
                }
                double parsed = number.doubleValue();
                if (!out.contains(parsed)) {
                    out.add(parsed);
                }
            }
            return List.copyOf(out);
        }

        private static List<Integer> integers(
                Map<String, Object> values, String key, List<Integer> fallback, int minimum, int maximum
        ) {
            Object value = values.get(key);
            if (value == null) {
                return fallback;
            }
            if (!(value instanceof List<?> list) || list.size() > 16) {
                throw new IllegalArgumentException(key + " must be an array with at most 16 values");
            }
            List<Integer> out = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Number number)) {
                    throw new IllegalArgumentException(key + " values must be whole integers between "
                            + minimum + " and " + maximum);
                }
                double raw = number.doubleValue();
                if (!Double.isFinite(raw) || raw != Math.rint(raw) || raw < minimum || raw > maximum) {
                    throw new IllegalArgumentException(key + " values must be whole integers between "
                            + minimum + " and " + maximum);
                }
                int parsed = (int) raw;
                if (!out.contains(parsed)) {
                    out.add(parsed);
                }
            }
            return List.copyOf(out);
        }
    }

    /** Pure-Java pairing state for CPU/GPU render-pass hooks and skipped-frame suppression. */
    static final class RenderPassTracker {
        private boolean runObserved;
        private boolean trialObserved;
        private boolean cpuPassOpen;
        private boolean gpuPassOpen;
        private boolean renderPassRecorded;
        private long cpuStartNanos;
        private long lastCpuNanos;

        void resetRun() {
            runObserved = false;
            beginTrial();
        }

        void beginTrial() {
            trialObserved = false;
            cancelFrameState();
        }

        void cancelFrameState() {
            cpuPassOpen = false;
            gpuPassOpen = false;
            renderPassRecorded = false;
            cpuStartNanos = 0L;
            lastCpuNanos = 0L;
        }

        boolean beginCpu(long nowNanos) {
            if (cpuPassOpen) {
                return false;
            }
            cpuPassOpen = true;
            cpuStartNanos = nowNanos;
            return true;
        }

        boolean endCpu(long nowNanos) {
            if (!cpuPassOpen) {
                return false;
            }
            cpuPassOpen = false;
            trialObserved = true;
            runObserved = true;
            if (cpuStartNanos != 0L) {
                lastCpuNanos = Math.max(0L, nowNanos - cpuStartNanos);
                cpuStartNanos = 0L;
                renderPassRecorded = true;
                return true;
            }
            return false;
        }

        void discardOpenCpu() {
            cpuPassOpen = false;
            cpuStartNanos = 0L;
        }

        boolean beginGpu() {
            if (gpuPassOpen) {
                return false;
            }
            gpuPassOpen = true;
            return true;
        }

        boolean endGpu() {
            if (!gpuPassOpen) {
                return false;
            }
            gpuPassOpen = false;
            return true;
        }

        boolean closeOpenGpu() {
            return endGpu();
        }

        /**
         * Returns the CPU duration to record for the completed frame, or {@code -1L} when this trial has observed
         * the render-pass hook but the current frame was skipped (so no spurious {@code 0 ms} sample is emitted).
         */
        long consumeFrameCpuNanos() {
            long value;
            if (!trialObserved) {
                value = 0L;
            } else if (renderPassRecorded) {
                value = lastCpuNanos;
            } else {
                value = -1L;
            }
            lastCpuNanos = 0L;
            renderPassRecorded = false;
            return value;
        }

        boolean runObserved() {
            return runObserved;
        }

        boolean trialObserved() {
            return trialObserved;
        }
    }

    private record PendingScreenshot(String label, String condition, int trial) {
    }

    private static final class PlayerState {
        private final double x;
        private final double y;
        private final double z;
        private final float yaw;
        private final float pitch;
        private final boolean noPhysics;
        private final boolean mayfly;
        private final boolean flying;
        private final boolean invulnerable;
        private final String gameMode;
        private boolean spectatorCommandSent;

        @SuppressWarnings("deprecation") // NeoForge 1.21.1 deprecates Abilities.mayfly
        private PlayerState(LocalPlayer player, String gameMode) {
            x = player.getX();
            y = player.getY();
            z = player.getZ();
            yaw = player.getYRot();
            pitch = player.getXRot();
            noPhysics = player.noPhysics;
            mayfly = player.getAbilities().mayfly;
            flying = player.getAbilities().flying;
            invulnerable = player.getAbilities().invulnerable;
            this.gameMode = gameMode == null ? "" : gameMode;
        }

        static PlayerState capture(Minecraft minecraft) {
            LocalPlayer player = minecraft.player;
            return player == null ? null : new PlayerState(player, BenchmarkCompat.gameModeName(minecraft));
        }

        @SuppressWarnings("deprecation") // NeoForge 1.21.1 deprecates Abilities.mayfly
        void restore(Minecraft minecraft, boolean restoreGameMode) {
            LocalPlayer player = minecraft.player;
            if (player == null) {
                return;
            }
            BenchmarkCompat.moveLocalPlayer(minecraft, x, y, z, yaw, pitch);
            player.noPhysics = noPhysics;
            player.getAbilities().mayfly = mayfly;
            player.getAbilities().flying = flying;
            player.getAbilities().invulnerable = invulnerable;
            BenchmarkCompat.sendCommand(minecraft, String.format(Locale.ROOT,
                    "tp @s %.6f %.6f %.6f %.3f %.3f", x, y, z, yaw, pitch));
            if (restoreGameMode && spectatorCommandSent && !"spectator".equals(gameMode) && !gameMode.isBlank()) {
                BenchmarkCompat.sendCommand(minecraft, "gamemode " + gameMode);
            }
        }
    }
}

package com.hoyin1600p.cma.benchmark;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.control.CommandDispatch;
import com.hoyin1600p.cma.observation.ObservationSnapshot;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.ModList;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * CMA-owned spectator benchmark engine. It performs no sampling or movement while idle.
 */
public final class NativeBenchmarkService {
    private static final int FOCUS_RECOVERY_TICKS = 40;
    private static final int SPARK_SETTLE_TICKS = 40;
    private static final int REPORT_SCREENSHOT_WAIT_TICKS = 100;
    private static final int MAX_REPORT_SCREENSHOTS = 10;
    private static final long MAX_SCREENSHOT_BYTES = 5_242_880L;
    private static final long MAX_TOTAL_SCREENSHOT_BYTES = 20_971_520L;
    private static final java.util.concurrent.ExecutorService FILE_WORK = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "cma-benchmark-files");
        thread.setDaemon(true);
        return thread;
    });
    private java.util.concurrent.CompletableFuture<Map<String, Object>> preparation;
    private java.util.concurrent.CompletableFuture<BenchmarkResultWriter.WrittenArtifacts> writing;

    private final Minecraft minecraft;
    private Settings settings = Settings.defaults();
    private String baselineFile = "";
    private List<String> independentVariables = List.of();
    private State state = State.IDLE;
    private State interruptionOrigin;
    private BenchmarkRoute.Loaded loadedRoute;
    private List<TrialPlan> plans = List.of();
    private BenchmarkResult result;
    private PlayerState originalPlayerState;
    private Boolean originalVroState;
    private BenchmarkFrameSeries frames;
    private final Map<String, BenchmarkFrameSeries> segmentFrames = new LinkedHashMap<>();
    private final Map<String, Integer> segmentOrder = new LinkedHashMap<>();
    private final List<BenchmarkResult.Hitch> trialHitches = new ArrayList<>();
    private BenchmarkGpuTimer gpuTimer;
    private BenchmarkInstrumentation.Snapshot trialInstrumentationStart;
    private BenchmarkProbe.AllocationState allocationState;
    private BenchmarkResult.GcSnapshot runStartGc;
    private BenchmarkResult.GcSnapshot trialStartGc;
    private BenchmarkResult.ContextSnapshot trialStartContext;
    private final List<BenchmarkResult.ContextSnapshot> periodicContext = new ArrayList<>();
    private final Map<String, PendingScreenshot> pendingScreenshots = new LinkedHashMap<>();
    private final Set<String> requestedConditionScreenshots = new HashSet<>();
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
    private long frameStartNanos;
    private long previousFrameStartNanos;
    private long currentFrameIntervalNanos;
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

    public NativeBenchmarkService(Minecraft minecraft) {
        this.minecraft = minecraft;
    }

    public synchronized Map<String, Object> configure(Map<String, Object> requested) {
        if (isRunning()) throw new IllegalStateException("Benchmark settings cannot change during a run");
        Map<String, Object> changes = new LinkedHashMap<>(requested == null ? Map.of() : requested);
        String nextBaseline = changes.containsKey("baselineFile") ? String.valueOf(changes.remove("baselineFile")) : baselineFile;
        if (!nextBaseline.isEmpty() && !nextBaseline.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,200}\\.json")) {
            throw new IllegalArgumentException("baselineFile must be an exact benchmark JSON filename, without directories");
        }
        List<String> nextVariables = changes.containsKey("independentVariables")
                ? BenchmarkBaselinePolicy.validate(changes.remove("independentVariables")) : independentVariables;
        if (!nextVariables.isEmpty() && nextBaseline.isEmpty()) throw new IllegalArgumentException("Declared differences require an explicit baselineFile");
        settings = settings.updated(changes);
        baselineFile = nextBaseline;
        independentVariables = nextVariables;
        return status();
    }

    public synchronized String start(String mode, String profile, int count, String routeFile) {
        if (isRunning()) throw new IllegalStateException("A native CMA benchmark is already running");
        if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
            throw new IllegalStateException("A native CMA benchmark requires a loaded client world");
        }
        Mode requestedMode = Mode.parse(mode);
        if (requestedMode.comparison && (!settings.speedLadder.isEmpty() || !settings.renderDistanceLadder.isEmpty())) {
            throw new IllegalStateException("VRO comparison cannot be combined with speed/render-distance ladders");
        }
        if (requestedMode == Mode.COLD_GENERATION && settings.preloadRuns != 0) {
            throw new IllegalStateException("cold-generation requires preloadRuns=0 and a fresh cloned world");
        }
        if (requestedMode == Mode.COLD_GENERATION && settings.worldSnapshotId.isBlank()) {
            throw new IllegalStateException("cold-generation requires an explicit worldSnapshotId for clone provenance");
        }
        if (requestedMode == Mode.COLD_GENERATION && count != 1) {
            throw new IllegalStateException("cold-generation permits exactly one measured pass per fresh world clone");
        }
        if (requestedMode == Mode.COLD_GENERATION && minecraft.getSingleplayerServer() == null) {
            throw new IllegalStateException("cold-generation requires a local world clone with verifiable one-use provenance");
        }
        if (requestedMode == Mode.WARM_STREAMING && settings.preloadRuns < 1) {
            throw new IllegalStateException("warm-streaming requires at least one preload run");
        }
        if (requestedMode.comparison && !VroBenchmarkCondition.available()) {
            throw new IllegalStateException("VRO comparison requires a VRO build with Compare Mode support");
        }
        try {
            loadedRoute = requestedMode == Mode.ROUTE
                    ? BenchmarkRoute.load(minecraft, routeFile)
                    : BenchmarkRoute.generated(minecraft, requestedMode.routeProfile);
        } catch (IOException exception) {
            throw new IllegalStateException(exception.getMessage(), exception);
        }
        plans = plans(requestedMode, count, settings, minecraft.options.renderDistance);
        if (plans.size() > 100) throw new IllegalArgumentException("Benchmark ladder expands beyond 100 measured trials");
        if (requestedMode == Mode.COLD_GENERATION && plans.size() != 1) {
            throw new IllegalArgumentException("cold-generation requires exactly one expanded trial; use a fresh clone for every ladder step");
        }
        if (CodexMinecraftAugment.sparkMonitor().session().map(session -> session.running()).orElse(false)) {
            throw new IllegalStateException("Stop the existing Spark session before starting a benchmark");
        }
        currentTrialIndex = 0;
        routePointIndex = 1;
        stateTicks = 0;
        trialTicks = 0;
        completedPreloads = 0;
        sparkWaitTicks = 0;
        reportWaitTicks = 0;
        routeHoldTicks = 0;
        runTick = 0L;
        runFrames = 0;
        frameBudgetExceeded = false;
        sparkStarted = false;
        sparkStopInvoked = false;
        interruptionOrigin = null;
        periodicContext.clear();
        pendingScreenshots.clear();
        requestedConditionScreenshots.clear();
        cancelFrames();
        runStartGc = gcSnapshot();
        originalPlayerState = null;
        originalRenderDistance = minecraft.options.renderDistance;
        originalVroState = VroBenchmarkCondition.available() ? VroBenchmarkCondition.enabled() : null;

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
        result.metadata.putAll(BenchmarkProbe.metadata(minecraft, profile, settings.worldSnapshotId));
        result.metadata.put("nativeCmaBenchmark", true);
        result.metadata.put("vroAvailable", VroBenchmarkCondition.available());
        result.metadata.put("vroInitialOptimizationsEnabled", originalVroState);
        result.metadata.put("frameCsvEnabled", settings.frameCsv);
        result.metadata.put("reportScreenshots", settings.reportScreenshots);
        result.metadata.put("forceSpectator", settings.forceSpectator);
        result.metadata.put("sparkEnabled", requestedMode == Mode.DIAGNOSE);
        result.metadata.put("sparkStartInvoked", false);
        result.metadata.put("sparkStopInvoked", false);
        result.metadata.put("suiteProfile", result.suiteProfile);
        result.metadata.put("cacheClassification", result.cacheClassification);
        result.metadata.put("factoryState", result.factoryState);
        result.metadata.put("speedLadder", settings.speedLadder);
        result.metadata.put("renderDistanceLadder", settings.renderDistanceLadder);
        result.metadata.put("observationIsolation", "routine captures, automatic profiling and defense suspended; owned screenshots only outside measurement");
        result.metadata.put("coldGenerationEvidence", requestedMode == Mode.COLD_GENERATION
                ? "operator-declared fresh clone; actual terrain generation timing is unavailable" : "not applicable");
        result.telemetryCapabilities.putAll(BenchmarkProbe.capabilities());

        Path gameDirectory = minecraft.gameDirectory.toPath();
        Path registry = com.hoyin1600p.cma.runtime.CmaRuntimePaths.currentInstance().resolve("benchmarks/cold-clones");
        Path clone = requestedMode == Mode.COLD_GENERATION
                ? minecraft.getSingleplayerServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT) : null;
        preparation = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            Map<String, Object> fingerprints = BenchmarkProbe.fileFingerprints(gameDirectory);
            if (clone != null) {
                try { ColdCloneRegistry.claim(registry, clone); }
                catch (IOException exception) { throw new java.util.concurrent.CompletionException(exception); }
            }
            return fingerprints;
        }, FILE_WORK);
        state = State.PREPARING;
        BenchmarkIsolation.acquire();
        BenchmarkProbe.OsLoadSampler.latest(); // start background OS-load sampling before the first measured tick
        CodexMinecraftAugment.observations().discardRoutineCaptures();
        return "Preparing native CMA " + requestedMode.externalName + " benchmark '" + profile + "' with "
                + plans.size() + " measured trial(s); file fingerprints are collected off the client thread";
    }

    private void tickPreparation() {
        if (!preparation.isDone()) return;
        try {
        result.metadata.putAll(preparation.join());
        originalPlayerState = PlayerState.capture(minecraft);
        CodexMinecraftAugment.control().inputs().releaseAll();
        CodexMinecraftAugment.baritone().stop();
        BenchmarkInstrumentation.setActive(true);
        applyPlan(plans.get(0));

        preparePlayer();
        teleportTo(startPoint());
        holdAtStart();
        requestScreenshot("benchmark start", "", 0);
        state = settings.preloadRuns > 0 ? State.PRELOAD_WARMUP : State.TRIAL_WARMUP;
        if (state == State.TRIAL_WARMUP) beginTrialWarmup();
        } catch (RuntimeException exception) {
            abort("Benchmark setup failed: " + concise(exception));
        }
    }

    public synchronized String abort(String reason) {
        if (!isRunning()) return "Native CMA benchmark is idle";
        if (state == State.WRITING) return "Measurement has stopped; report finalization is still pending";
        if (preparation != null && !preparation.isDone()) preparation.cancel(false);
        if (state == State.REPORT_WAIT || state == State.SPARK_WAIT) {
            pendingScreenshots.clear();
            result.stopReason = reason == null || reason.isBlank() ? "Aborted" : reason;
            result.valid = false;
            result.validityReason = result.stopReason;
            writeFinalResult();
            return "Aborted native CMA benchmark during report finalization";
        }
        cancelFrames();
        completeResult(reason == null || reason.isBlank() ? "Aborted" : reason);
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
        out.put("plannedRenderDistance", state == State.IDLE || state == State.REPORT_WAIT || state == State.SPARK_WAIT || state == State.PREPARING || state == State.WRITING
                ? originalRenderDistance : currentPlan().renderDistance);
        out.put("settings", settings.asMap());
        out.put("baselineFile", baselineFile);
        out.put("independentVariables", independentVariables);
        out.put("vroComparisonAvailable", VroBenchmarkCondition.available());
        return out;
    }

    public synchronized void clientTick() {
        if (state == State.IDLE) return;
        if (state == State.WRITING) { tickWriting(); return; }
        if (state == State.SPARK_WAIT) {
            tickSparkWait();
            return;
        }
        if (state == State.REPORT_WAIT) {
            tickReportWait();
            return;
        }
        if (minecraft.player == null || minecraft.level == null) {
            abort("Client world unloaded");
            return;
        }
        if (state == State.PREPARING) { tickPreparation(); return; }
        runTick++;
        if (frameBudgetExceeded) { abort("Run-level frame memory budget exceeded; reduce duration or trial count"); return; }
        try {
        preparePlayer();

        if (!minecraft.isWindowActive() || minecraft.screen != null) {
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
            holdAtStart();
            if (++stateTicks >= FOCUS_RECOVERY_TICKS) restartAfterInterruption();
            return;
        }
        if (!minecraft.level.dimension().location().toString().equals(startPoint().dimension)) {
            abort("Dimension changed during benchmark");
            return;
        }

            switch (state) {
                case PRELOAD_WARMUP -> tickPreloadWarmup();
                case PRELOAD_FLYING -> tickPreloadFlight();
                case TRIAL_WARMUP -> tickTrialWarmup();
                case SPARK_SETTLE -> tickSparkSettle();
                case TRIAL_FLYING -> tickTrialFlight();
                case PREPARING, WRITING, FOCUS_WAIT, SPARK_WAIT, REPORT_WAIT, IDLE -> {
                }
            }
        } catch (RuntimeException exception) {
            abort("Internal benchmark error: " + concise(exception));
        }
    }

    public synchronized void renderStart() {
        if (state != State.TRIAL_FLYING || frames == null) return;
        if (frameBudgetExceeded) return;
        if (runFrames >= 500_000 || trialFrameNumber >= 250_000) {
            frameBudgetExceeded = true;
            return;
        }
        if (gpuTimer != null && previousFrameStartNanos != 0L) gpuTimer.frameStart(trialFrameNumber, currentSegment);
        long now = System.nanoTime();
        currentFrameIntervalNanos = previousFrameStartNanos == 0L ? 0L : now - previousFrameStartNanos;
        previousFrameStartNanos = now;
        frameStartNanos = now;
    }

    public synchronized void renderEnd() {
        if (state != State.TRIAL_FLYING || frames == null) return;
        if (frameBudgetExceeded) return;
        if (gpuTimer != null) gpuTimer.frameEnd();
        if (frameStartNanos == 0L || currentFrameIntervalNanos == 0L) return;
        long cpu = System.nanoTime() - frameStartNanos;
        frames.add(currentFrameIntervalNanos, cpu);
        segmentFrames.computeIfAbsent(currentSegment, ignored -> new BenchmarkFrameSeries(1024))
                .add(currentFrameIntervalNanos, cpu);
        segmentOrder.computeIfAbsent(currentSegment, ignored -> segmentOrder.size() + 1);
        trialFrameNumber++;
        runFrames++;
        if (currentFrameIntervalNanos / 1_000_000.0D >= settings.hitchThresholdMs
                && trialHitches.size() < settings.maxHitches) {
            trialHitches.add(hitch(currentFrameIntervalNanos));
        }
    }

    private void tickPreloadWarmup() {
        holdAtStart();
        if (++stateTicks >= Math.min(100, settings.warmupTicks)) {
            routePointIndex = 1;
            routeHoldTicks = 0;
            stateTicks = 0;
            state = State.PRELOAD_FLYING;
        }
    }

    private void tickPreloadFlight() {
        if (!advanceRoute()) return;
        completedPreloads++;
        if (completedPreloads >= settings.preloadRuns) {
            beginTrialWarmup();
            return;
        }
        teleportTo(startPoint());
        holdAtStart();
        routePointIndex = 1;
        routeHoldTicks = 0;
        stateTicks = 0;
        state = State.PRELOAD_WARMUP;
    }

    private void beginTrialWarmup() {
        BenchmarkIsolation.measuring(false);
        TrialPlan plan = plans.get(currentTrialIndex);
        applyPlan(plan);
        if ((result.mode.equals(Mode.COMPARE.externalName) || result.mode.equals(Mode.COMPARE_EXACT.externalName))
                && plan.vroOptimizationsEnabled != null) {
            VroBenchmarkCondition.setEnabled(plan.vroOptimizationsEnabled);
        }
        teleportTo(startPoint());
        holdAtStart();
        if (requestedConditionScreenshots.add(plan.condition)) {
            requestScreenshot("condition " + plan.condition, plan.condition, currentTrialIndex + 1);
        }
        routePointIndex = 1;
        routeHoldTicks = 0;
        currentSegment = "warmup";
        currentPhase = "warmup";
        trialTicks = 0;
        stateTicks = 0;
        periodicContext.clear();
        cancelFrames();
        cancelGpuTimer();
        state = State.TRIAL_WARMUP;
    }

    private void tickTrialWarmup() {
        holdAtStart();
        if (++stateTicks < settings.warmupTicks) return;
        if (!CodexMinecraftAugment.observations().isCaptureIdle()) {
            if (stateTicks > settings.warmupTicks + REPORT_SCREENSHOT_WAIT_TICKS) abort("Observation capture did not drain before measurement");
            return;
        }
        if (result.mode.equals(Mode.DIAGNOSE.externalName) && !sparkStarted) {
            startSpark();
            state = State.SPARK_SETTLE;
            stateTicks = 0;
            return;
        }
        beginMeasuredTrial();
    }

    private void tickSparkSettle() {
        holdAtStart();
        if (++stateTicks >= SPARK_SETTLE_TICKS) beginMeasuredTrial();
    }

    private void beginMeasuredTrial() {
        BenchmarkIsolation.measuring(true);
        trialTicks = 0;
        routePointIndex = 1;
        trialStartGc = gcSnapshot();
        trialStartContext = context(runTick);
        periodicContext.clear();
        segmentFrames.clear();
        segmentOrder.clear();
        trialHitches.clear();
        trialFrameNumber = 0L;
        currentSegment = segmentOf(loadedRoute.route().points.get(Math.min(1, loadedRoute.route().points.size() - 1)));
        currentPhase = phaseOf(loadedRoute.route().points.get(Math.min(1, loadedRoute.route().points.size() - 1)));
        allocationState = new BenchmarkProbe.AllocationState();
        trialInstrumentationStart = BenchmarkInstrumentation.snapshot();
        gpuTimer = new BenchmarkGpuTimer();
        gpuTimer.begin();
        frames = new BenchmarkFrameSeries(2048);
        previousFrameStartNanos = 0L;
        frameStartNanos = 0L;
        state = State.TRIAL_FLYING;
    }

    private void tickTrialFlight() {
        trialTicks++;
        if (trialTicks % 20 == 0) periodicContext.add(context(runTick));
        if (trialTicks >= settings.maxTrialTicks) {
            finishTrial(false);
        } else if (advanceRoute()) {
            finishTrial(true);
        }
    }

    private void finishTrial(boolean completedRoute) {
        BenchmarkIsolation.measuring(false);
        BenchmarkFrameSeries finished = finishFrames();
        TrialPlan plan = plans.get(currentTrialIndex);
        BenchmarkGpuTimer.Result gpu = gpuTimer == null
                ? new BenchmarkGpuTimer.Result(false, "not started", new long[0], Map.of()) : gpuTimer.finish();
        gpuTimer = null;
        BenchmarkResult.Trial trial = new BenchmarkResult.Trial();
        trial.index = currentTrialIndex + 1;
        trial.condition = plan.condition;
        trial.vroOptimizationsEnabled = plan.vroOptimizationsEnabled;
        trial.completedRoute = completedRoute;
        trial.elapsedTicks = trialTicks;
        trial.speedBlocksPerSecond = plan.speed;
        trial.renderDistance = plan.renderDistance;
        trial.factoryState = settings.factoryState;
        trial.rawIntervalsNanos = finished.intervals();
        trial.rawCpuNanos = finished.cpuTimes();
        trial.frameIntervals = BenchmarkFrameStats.fromNanos(trial.rawIntervalsNanos);
        trial.clientCpu = BenchmarkFrameStats.fromNanos(trial.rawCpuNanos);
        trial.rawGpuNanos = gpu.nanos();
        trial.rawGpuByFrameNanos = gpu.aligned(trial.rawIntervalsNanos.length);
        trial.instrumentation.put("gpuUnmatchedFrames", trial.rawIntervalsNanos.length - gpu.byFrame().size());
        trial.gpuFrame = BenchmarkFrameStats.fromNanos(trial.rawGpuNanos);
        trial.gcDelta = gcSnapshot().delta(trialStartGc);
        trial.startContext = trialStartContext;
        trial.endContext = context(runTick);
        trial.periodicContext = new ArrayList<>(periodicContext);
        trial.hitches = new ArrayList<>(trialHitches);
        trial.instrumentation.putAll(BenchmarkInstrumentation.snapshot().delta(trialInstrumentationStart).asMap());
        trial.instrumentation.put("gpuTimerSupported", gpu.supported());
        trial.instrumentation.put("gpuTimerUnavailableReason", gpu.unavailableReason());
        trial.segments = segmentResults(gpu.bySegment());
        result.trials.add(trial);

        if (!completedRoute || trial.rawIntervalsNanos.length == 0) {
            completeResult(!completedRoute ? "Route deadline exceeded; measured route is incomplete" : "No rendered frames were measured");
            return;
        }

        TrialPlan finishedPlan = plan;
        currentTrialIndex++;
        if (currentTrialIndex >= plans.size()) {
            completeResult("Completed all measured trials");
        } else if (settings.preloadRuns > 0 && ladderStepChanged(finishedPlan, plans.get(currentTrialIndex))) {
            completedPreloads = 0;
            applyPlan(plans.get(currentTrialIndex));
            teleportTo(startPoint());
            holdAtStart();
            routePointIndex = 1;
            routeHoldTicks = 0;
            stateTicks = 0;
            state = State.PRELOAD_WARMUP;
        } else {
            beginTrialWarmup();
        }
    }

    private boolean advanceRoute() {
        if (routePointIndex >= loadedRoute.route().points.size()) return true;
        BenchmarkRoute.RoutePoint point = loadedRoute.route().points.get(routePointIndex);
        currentSegment = segmentOf(point);
        currentPhase = phaseOf(point);
        if (!moveToward(point)) return false;
        if (routeHoldTicks < point.holdTicks) {
            routeHoldTicks++;
            return false;
        }
        routeHoldTicks = 0;
        if (state == State.PRELOAD_FLYING && completedPreloads == 0) {
            requestScreenshot("route " + routePointIndex + " " + point.label, "preload", 0);
        }
        routePointIndex++;
        return routePointIndex >= loadedRoute.route().points.size();
    }

    private boolean moveToward(BenchmarkRoute.RoutePoint targetPoint) {
        LocalPlayer player = minecraft.player;
        if (player == null) return false;
        Vec3 current = player.position();
        Vec3 target = new Vec3(targetPoint.x, targetPoint.y, targetPoint.z);
        Vec3 delta = target.subtract(current);
        double distance = delta.length();
        double step = currentPlan().speed / 20.0D;
        if (distance <= step) {
            setPlayerPose(targetPoint.x, targetPoint.y, targetPoint.z, targetPoint.yaw, targetPoint.pitch);
            return true;
        }
        Vec3 next = current.add(delta.normalize().scale(step));
        setPlayerPose(next.x, next.y, next.z,
                approachAngle(player.getYRot(), targetPoint.yaw, 12.0F),
                approachAngle(player.getXRot(), targetPoint.pitch, 8.0F));
        return false;
    }

    private void restartAfterInterruption() {
        State previous = interruptionOrigin;
        interruptionOrigin = null;
        stateTicks = 0;
        cancelFrames();
        if (previous == State.PRELOAD_WARMUP || previous == State.PRELOAD_FLYING) {
            teleportTo(startPoint());
            holdAtStart();
            routePointIndex = 1;
            routeHoldTicks = 0;
            state = State.PRELOAD_WARMUP;
        } else {
            beginTrialWarmup();
        }
    }

    private void completeResult(String reason) {
        List<String> cleanupErrors = new ArrayList<>();
        attemptCleanup("frame capture", this::cancelFrames, cleanupErrors);
        attemptCleanup("GPU capture", this::cancelGpuTimer, cleanupErrors);
        BenchmarkInstrumentation.setActive(false);
        BenchmarkIsolation.release();
        attemptCleanup("VRO", this::restoreVro, cleanupErrors);
        attemptCleanup("player", this::restorePlayer, cleanupErrors);
        attemptCleanup("render distance", this::restoreRenderDistance, cleanupErrors);
        if (!cleanupErrors.isEmpty()) {
            result.metadata.put("cleanupErrors", cleanupErrors);
            reason = "Benchmark cleanup incomplete: " + String.join("; ", cleanupErrors);
        }
        result.stopReason = reason;
        result.valid = "Completed all measured trials".equals(reason)
                && result.trials.size() == result.requestedTrials
                && result.trials.stream().allMatch(trial -> trial.completedRoute && trial.frameIntervals.frames() > 0);
        result.validityReason = result.valid ? "All requested routes completed with rendered samples" : reason;
        result.finishedAt = Instant.now().toString();
        result.gcDelta = gcSnapshot().delta(runStartGc);

        if (sparkStarted && !sparkStopInvoked) {
            stopSpark();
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
        if (CodexMinecraftAugment.sparkMonitor().lastReport().isPresent()
                || sparkWaitTicks >= CmaConfig.SPARK_REPORT_TIMEOUT_TICKS.get()) {
            beginReportWait();
        }
    }

    private void beginReportWait() {
        state = State.REPORT_WAIT;
        reportWaitTicks = 0;
        if (pendingScreenshots.isEmpty()) writeFinalResult();
    }

    private void tickReportWait() {
        reportWaitTicks++;
        if (pendingScreenshots.isEmpty() || reportWaitTicks >= REPORT_SCREENSHOT_WAIT_TICKS) {
            if (!pendingScreenshots.isEmpty()) {
                result.metadata.put("incompleteScreenshotRequests", new ArrayList<>(pendingScreenshots.keySet()));
                pendingScreenshots.clear();
            }
            writeFinalResult();
        }
    }

    private void writeFinalResult() {
        if (sparkStarted) CodexMinecraftAugment.sparkMonitor().lastReport().ifPresent(report -> {
            Map<String, Object> spark = new LinkedHashMap<>();
            spark.put("viewerUrl", report.viewerUrl());
            spark.put("key", report.key());
            spark.put("rawDataUrl", report.rawDataUrl());
            spark.put("capturedAt", report.capturedAt().toString());
            spark.put("sessionName", report.sessionName());
            result.sparkReport = spark;
        });
        BenchmarkResult finishedResult = result;
        boolean frameCsv = settings.frameCsv;
        Path benchmarkRoot = com.hoyin1600p.cma.runtime.CmaRuntimePaths.currentInstance().resolve("benchmarks");
        state = State.WRITING;
        writing = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            finishedResult.conditions = aggregateConditions(finishedResult.trials);
            finishedResult.comparison = finishedResult.valid ? comparison(finishedResult.conditions) : null;
            try { return BenchmarkResultWriter.write(benchmarkRoot, finishedResult, frameCsv); }
            catch (IOException exception) { throw new java.util.concurrent.CompletionException(exception); }
        }, FILE_WORK);
    }

    private void tickWriting() {
        if (!writing.isDone()) return;
        try {
            BenchmarkResultWriter.WrittenArtifacts artifacts = writing.join();
            lastResultPath = artifacts.json().toString();
            lastReportPath = artifacts.html().toString();
            lastCompletionError = "";
            message("CMA benchmark report: " + artifacts.html());
        } catch (RuntimeException exception) {
            lastResultPath = "";
            lastReportPath = "";
            lastCompletionError = concise(exception);
            message("CMA benchmark failed to write its result: " + lastCompletionError);
        } finally {
            state = State.IDLE;
            completionSequence++;
        }
    }

    public synchronized void observationCompleted(ObservationSnapshot snapshot, Path observationDirectory) {
        if (snapshot == null || observationDirectory == null || result == null || state == State.IDLE || state == State.WRITING) return;
        for (String reason : snapshot.reasons()) {
            PendingScreenshot pending = pendingScreenshots.remove(reason);
            if (pending == null || result.screenshots.size() >= MAX_REPORT_SCREENSHOTS) continue;
            try {
                Path image = observationDirectory.resolve(snapshot.image().filename()).toAbsolutePath().normalize();
                Path root = observationDirectory.toAbsolutePath().normalize();
                if (!image.startsWith(root) || !Files.isRegularFile(image)) continue;
                long size = Files.size(image);
                if (size <= 0L || size > MAX_SCREENSHOT_BYTES
                        || screenshotBytes() + size > MAX_TOTAL_SCREENSHOT_BYTES) continue;
                byte[] bytes = Files.readAllBytes(image);
                if (!sha256(bytes).equalsIgnoreCase(snapshot.image().sha256())) continue;
                BenchmarkResult.ReportScreenshot screenshot = new BenchmarkResult.ReportScreenshot();
                screenshot.label = pending.label;
                screenshot.capturedAt = snapshot.capturedAt();
                screenshot.condition = pending.condition;
                screenshot.trial = pending.trial;
                screenshot.observationFrameId = snapshot.frameId();
                screenshot.width = snapshot.image().width();
                screenshot.height = snapshot.image().height();
                screenshot.sha256 = snapshot.image().sha256();
                screenshot.jpegBytes = bytes;
                result.screenshots.add(screenshot);
            } catch (IOException ignored) {
                // Screenshots enrich the report but never invalidate benchmark measurements.
            }
        }
    }

    private void requestScreenshot(String label, String condition, int trial) {
        if (!settings.reportScreenshots || result == null || pendingScreenshots.size() >= MAX_REPORT_SCREENSHOTS) return;
        String token = "benchmark:" + UUID.randomUUID().toString().substring(0, 8);
        pendingScreenshots.put(token, new PendingScreenshot(label, condition, trial));
        if (!CodexMinecraftAugment.observations().requestCapture(token)) pendingScreenshots.remove(token);
    }

    private long screenshotBytes() {
        long total = 0L;
        for (BenchmarkResult.ReportScreenshot screenshot : result.screenshots) total += screenshot.jpegBytes.length;
        return total;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void startSpark() {
        String name = "benchmark-" + result.profileName;
        CodexMinecraftAugment.sparkMonitor().begin(name);
        dispatchCommand(CmaConfig.SPARK_START_COMMAND.get());
        sparkStarted = true;
        result.metadata.put("sparkStartInvoked", true);
    }

    private void stopSpark() {
        dispatchCommand(CmaConfig.SPARK_STOP_COMMAND.get());
        CodexMinecraftAugment.sparkMonitor().stopped();
        sparkStopInvoked = true;
        result.metadata.put("sparkStopInvoked", true);
    }

    private void dispatchCommand(String command) {
        if (minecraft.player == null) return;
        CommandDispatch.Result dispatch = CommandDispatch.dispatch(minecraft.player, CommandDispatch.normalize(command));
        if (dispatch.clientError() != null) {
            CodexMinecraftAugment.diagnostics().marker("Benchmark command rejected: " + dispatch.clientError());
        }
    }

    private void preparePlayer() {
        LocalPlayer player = minecraft.player;
        if (player == null) return;
        player.setDeltaMovement(Vec3.ZERO);
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.getAbilities().invulnerable = true;
        player.noPhysics = true;
        if (settings.forceSpectator && originalPlayerState != null
                && originalPlayerState.gameType != GameType.SPECTATOR
                && !originalPlayerState.spectatorCommandSent) {
            originalPlayerState.spectatorCommandSent = true;
            player.chat("/gamemode spectator");
        }
    }

    private void teleportTo(BenchmarkRoute.RoutePoint point) {
        if (minecraft.player == null) return;
        minecraft.player.chat(String.format(Locale.ROOT, "/tp @s %.6f %.6f %.6f %.3f %.3f",
                point.x, point.y, point.z, point.yaw, point.pitch));
    }

    private void holdAtStart() {
        BenchmarkRoute.RoutePoint point = startPoint();
        setPlayerPose(point.x, point.y, point.z, point.yaw, point.pitch);
    }

    private void setPlayerPose(double x, double y, double z, float yaw, float pitch) {
        LocalPlayer player = minecraft.player;
        if (player == null) return;
        player.setDeltaMovement(Vec3.ZERO);
        player.setPos(x, y, z);
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.setYHeadRot(yaw);
        player.yRotO = yaw;
        player.xRotO = pitch;
        player.yHeadRotO = yaw;
    }

    private BenchmarkRoute.RoutePoint startPoint() {
        return loadedRoute.route().points.get(0);
    }

    private BenchmarkFrameSeries finishFrames() {
        BenchmarkFrameSeries finished = frames == null ? new BenchmarkFrameSeries(0) : frames;
        cancelFrames();
        return finished;
    }

    private void cancelFrames() {
        frames = null;
        frameStartNanos = 0L;
        previousFrameStartNanos = 0L;
        currentFrameIntervalNanos = 0L;
    }

    private void cancelGpuTimer() {
        if (gpuTimer != null) gpuTimer.finish();
        gpuTimer = null;
    }

    private BenchmarkResult.ContextSnapshot context(long tick) {
        return BenchmarkProbe.context(
                minecraft, tick, currentSegment, currentPhase,
                settings.factoryState, currentPlan().speed, allocationState
        );
    }

    private void restorePlayer() {
        if (originalPlayerState != null) {
            originalPlayerState.restore(minecraft, settings.forceSpectator);
            originalPlayerState = null;
        }
    }

    private void restoreVro() {
        if (originalVroState == null || !VroBenchmarkCondition.available()) return;
        try {
            VroBenchmarkCondition.setEnabled(originalVroState);
        } catch (RuntimeException exception) {
            result.metadata.put("vroRestoreError", concise(exception));
        }
        originalVroState = null;
    }

    private TrialPlan currentPlan() {
        if (plans.isEmpty()) return new TrialPlan("standard", null, settings.speed, minecraft.options.renderDistance);
        return plans.get(Math.min(currentTrialIndex, plans.size() - 1));
    }

    private static boolean ladderStepChanged(TrialPlan left, TrialPlan right) {
        return Double.compare(left.speed, right.speed) != 0 || left.renderDistance != right.renderDistance;
    }

    private void applyPlan(TrialPlan plan) {
        if (plan == null || minecraft.options.renderDistance == plan.renderDistance) return;
        minecraft.options.renderDistance = plan.renderDistance;
        try {
            minecraft.levelRenderer.allChanged();
        } catch (RuntimeException exception) {
            if (result != null) result.metadata.put("renderDistanceApplyError", concise(exception));
        }
    }

    private void restoreRenderDistance() {
        if (minecraft.options.renderDistance == originalRenderDistance) return;
        minecraft.options.renderDistance = originalRenderDistance;
        try {
            minecraft.levelRenderer.allChanged();
        } catch (RuntimeException exception) {
            if (result != null) result.metadata.put("renderDistanceRestoreError", concise(exception));
        }
    }

    private List<BenchmarkResult.Segment> segmentResults(Map<String, long[]> gpuBySegment) {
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
                    segment.clientCpu = BenchmarkFrameStats.fromNanos(series.cpuTimes());
                    segment.gpuFrame = BenchmarkFrameStats.fromNanos(gpuBySegment.getOrDefault(entry.getKey(), new long[0]));
                    segment.hitchesOver50Ms = (int) trialHitches.stream()
                            .filter(hitch -> entry.getKey().equals(hitch.segment) && hitch.frameMs > 50.0D).count();
                    BenchmarkRoute.RoutePoint first = loadedRoute.route().points.stream()
                            .filter(point -> entry.getKey().equals(segmentOf(point))).findFirst().orElse(null);
                    BenchmarkRoute.RoutePoint last = loadedRoute.route().points.stream()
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

    private BenchmarkResult.Hitch hitch(long intervalNanos) {
        BenchmarkResult.Hitch hitch = new BenchmarkResult.Hitch();
        hitch.trial = currentTrialIndex + 1;
        hitch.frame = trialFrameNumber;
        hitch.frameMs = intervalNanos / 1_000_000.0D;
        hitch.segment = currentSegment;
        hitch.phase = currentPhase;
        hitch.speedBlocksPerSecond = currentPlan().speed;
        hitch.factoryState = settings.factoryState;
        if (minecraft.player != null) {
            hitch.x = minecraft.player.getX();
            hitch.y = minecraft.player.getY();
            hitch.z = minecraft.player.getZ();
            hitch.yaw = minecraft.player.getYRot();
            hitch.pitch = minecraft.player.getXRot();
        }
        if (minecraft.level != null) hitch.loadedChunks = minecraft.level.getChunkSource().getLoadedChunksCount();
        var dispatcher = BenchmarkProbe.chunkDispatcher(minecraft);
        if (dispatcher != null) {
            hitch.meshQueueDepth = dispatcher.getToBatchCount();
            hitch.uploadQueueDepth = dispatcher.getToUpload();
        }
        return hitch;
    }

    private String phaseForSegment(String segment) {
        for (BenchmarkRoute.RoutePoint point : loadedRoute.route().points) {
            if (segmentOf(point).equals(segment)) return phaseOf(point);
        }
        return "flight";
    }

    private static String segmentOf(BenchmarkRoute.RoutePoint point) {
        if (point.segment != null && !point.segment.isBlank()) return point.segment;
        return point.label == null || point.label.isBlank() ? "unnamed" : point.label;
    }

    private static String phaseOf(BenchmarkRoute.RoutePoint point) {
        return point.phase == null || point.phase.isBlank() ? "flight" : point.phase;
    }

    private static List<TrialPlan> plans(Mode mode, int count, Settings settings, int currentRenderDistance) {
        if (mode == Mode.COMPARE) {
            List<TrialPlan> out = new ArrayList<>();
            for (int cycle = 0; cycle < count; cycle++) {
                out.add(new TrialPlan("vro-enabled", true, settings.speed, currentRenderDistance));
                out.add(new TrialPlan("vro-disabled", false, settings.speed, currentRenderDistance));
                out.add(new TrialPlan("vro-disabled", false, settings.speed, currentRenderDistance));
                out.add(new TrialPlan("vro-enabled", true, settings.speed, currentRenderDistance));
            }
            return List.copyOf(out);
        }
        if (mode == Mode.COMPARE_EXACT) {
            List<TrialPlan> out = new ArrayList<>();
            int remaining = count;
            while (remaining >= 2) {
                    out.add(new TrialPlan("vro-enabled", true, settings.speed, currentRenderDistance));
                    out.add(new TrialPlan("vro-disabled", false, settings.speed, currentRenderDistance));
                    out.add(new TrialPlan("vro-disabled", false, settings.speed, currentRenderDistance));
                    out.add(new TrialPlan("vro-enabled", true, settings.speed, currentRenderDistance));
                remaining -= 2;
            }
            if (remaining == 1) {
                if (out.isEmpty()) {
                    out.add(new TrialPlan("vro-enabled", true, settings.speed, currentRenderDistance));
                    out.add(new TrialPlan("vro-disabled", false, settings.speed, currentRenderDistance));
                } else {
                    out.add(new TrialPlan("vro-disabled", false, settings.speed, currentRenderDistance));
                    out.add(new TrialPlan("vro-enabled", true, settings.speed, currentRenderDistance));
                }
            }
            return List.copyOf(out);
        }
        int runs = mode == Mode.DIAGNOSE ? 1 : count;
        Boolean current = VroBenchmarkCondition.available() ? VroBenchmarkCondition.enabled() : null;
        String condition = current == null ? "standard" : "vro-current";
        List<Double> speeds = settings.speedLadder.isEmpty() ? List.of(settings.speed) : settings.speedLadder;
        List<Integer> distances = settings.renderDistanceLadder.isEmpty()
                ? List.of(currentRenderDistance) : settings.renderDistanceLadder;
        List<TrialPlan> out = new ArrayList<>();
        boolean ladder = speeds.size() > 1 || distances.size() > 1;
        for (double speed : speeds) {
            for (int distance : distances) {
                String label = ladder ? String.format(Locale.ROOT, "%s @ %.2f bps / RD%d", condition, speed, distance)
                        : condition;
                for (int index = 0; index < runs; index++) out.add(new TrialPlan(label, current, speed, distance));
            }
        }
        return List.copyOf(out);
    }

    private static List<BenchmarkResult.Condition> aggregateConditions(List<BenchmarkResult.Trial> trials) {
        Map<String, List<BenchmarkResult.Trial>> grouped = new LinkedHashMap<>();
        for (BenchmarkResult.Trial trial : trials) {
            if (!trial.completedRoute || trial.frameIntervals == null || trial.frameIntervals.frames() == 0) continue;
            grouped.computeIfAbsent(trial.condition, ignored -> new ArrayList<>()).add(trial);
        }
        List<BenchmarkResult.Condition> out = new ArrayList<>();
        grouped.forEach((name, group) -> {
            BenchmarkResult.Condition condition = new BenchmarkResult.Condition();
            condition.condition = name;
            condition.vroOptimizationsEnabled = group.get(0).vroOptimizationsEnabled;
            condition.trials = group.size();
            condition.frameIntervals = BenchmarkFrameStats.fromNanos(concatenate(group, true));
            condition.clientCpu = BenchmarkFrameStats.fromNanos(concatenate(group, false));
            condition.gpuFrame = BenchmarkFrameStats.fromNanos(concatenateGpu(group));
            long gcCount = 0L, gcTime = 0L;
            double[] averageFps = new double[group.size()];
            double[] p99 = new double[group.size()];
            double[] cpu = new double[group.size()];
            for (int index = 0; index < group.size(); index++) {
                BenchmarkResult.Trial trial = group.get(index);
                if (trial.gcDelta != null) {
                    gcCount += trial.gcDelta.count();
                    gcTime += trial.gcDelta.timeMs();
                }
                averageFps[index] = trial.frameIntervals.averageFps();
                p99[index] = trial.frameIntervals.p99Ms();
                cpu[index] = trial.clientCpu.averageMs();
            }
            condition.gcDelta = new BenchmarkResult.GcSnapshot(gcCount, gcTime);
            condition.trialAverageFpsMean = mean(averageFps);
            condition.trialAverageFpsStandardDeviation = standardDeviation(averageFps);
            condition.trialAverageFpsCi95 = confidence95(averageFps);
            condition.trialP99MsMean = mean(p99);
            condition.trialP99MsStandardDeviation = standardDeviation(p99);
            condition.trialP99MsCi95 = confidence95(p99);
            condition.trialClientCpuAverageMsMean = mean(cpu);
            condition.trialClientCpuAverageMsStandardDeviation = standardDeviation(cpu);
            condition.trialClientCpuAverageMsCi95 = confidence95(cpu);
            out.add(condition);
        });
        return out;
    }

    private static BenchmarkResult.Comparison comparison(List<BenchmarkResult.Condition> conditions) {
        BenchmarkResult.Condition enabled = null, disabled = null;
        for (BenchmarkResult.Condition condition : conditions) {
            if (condition.condition.equals("vro-enabled")) enabled = condition;
            if (condition.condition.equals("vro-disabled")) disabled = condition;
        }
        if (enabled == null || disabled == null) return null;
        BenchmarkResult.Comparison out = new BenchmarkResult.Comparison();
        out.enabledTrials = enabled.trials;
        out.disabledTrials = disabled.trials;
        out.enabledFrames = enabled.frameIntervals.frames();
        out.disabledFrames = disabled.frameIntervals.frames();
        out.averageFpsDelta = enabled.frameIntervals.averageFps() - disabled.frameIntervals.averageFps();
        out.averageFpsDeltaPercent = percentChange(disabled.frameIntervals.averageFps(), enabled.frameIntervals.averageFps());
        out.onePercentLowDeltaPercent = percentChange(disabled.frameIntervals.onePercentLowFps(), enabled.frameIntervals.onePercentLowFps());
        out.pointOnePercentLowDeltaPercent = percentChange(disabled.frameIntervals.pointOnePercentLowFps(), enabled.frameIntervals.pointOnePercentLowFps());
        out.frameP99ImprovementPercent = lowerIsBetter(disabled.frameIntervals.p99Ms(), enabled.frameIntervals.p99Ms());
        out.frameP999ImprovementPercent = lowerIsBetter(disabled.frameIntervals.p999Ms(), enabled.frameIntervals.p999Ms());
        out.clientCpuAverageImprovementPercent = lowerIsBetter(disabled.clientCpu.averageMs(), enabled.clientCpu.averageMs());
        out.clientCpuP99ImprovementPercent = lowerIsBetter(disabled.clientCpu.p99Ms(), enabled.clientCpu.p99Ms());
        out.enabledGcCount = enabled.gcDelta.count();
        out.disabledGcCount = disabled.gcDelta.count();
        out.enabledGcTimeMs = enabled.gcDelta.timeMs();
        out.disabledGcTimeMs = disabled.gcDelta.timeMs();
        out.gcCountImprovementPercent = lowerIsBetter(disabled.gcDelta.count(), enabled.gcDelta.count());
        out.gcTimeImprovementPercent = lowerIsBetter(disabled.gcDelta.timeMs(), enabled.gcDelta.timeMs());
        return out;
    }

    private static long[] concatenate(List<BenchmarkResult.Trial> trials, boolean intervals) {
        int length = trials.stream().mapToInt(trial -> intervals
                ? trial.rawIntervalsNanos.length : trial.rawCpuNanos.length).sum();
        long[] out = new long[length];
        int offset = 0;
        for (BenchmarkResult.Trial trial : trials) {
            long[] values = intervals ? trial.rawIntervalsNanos : trial.rawCpuNanos;
            System.arraycopy(values, 0, out, offset, values.length);
            offset += values.length;
        }
        return out;
    }

    private static long[] concatenateGpu(List<BenchmarkResult.Trial> trials) {
        int length = trials.stream().mapToInt(trial -> trial.rawGpuNanos.length).sum();
        long[] out = new long[length];
        int offset = 0;
        for (BenchmarkResult.Trial trial : trials) {
            System.arraycopy(trial.rawGpuNanos, 0, out, offset, trial.rawGpuNanos.length);
            offset += trial.rawGpuNanos.length;
        }
        return out;
    }

    private static BenchmarkResult.GcSnapshot gcSnapshot() {
        long count = 0L, time = 0L;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (bean.getCollectionCount() > 0L) count += bean.getCollectionCount();
            if (bean.getCollectionTime() > 0L) time += bean.getCollectionTime();
        }
        return new BenchmarkResult.GcSnapshot(count, time);
    }

    private String statusText() {
        if (state == State.IDLE) return lastResultPath.isBlank()
                ? "Native CMA benchmark is idle" : "Native CMA benchmark is idle; last result: " + lastResultPath;
        return "Native CMA benchmark " + state.externalName() + ", trial "
                + Math.min(currentTrialIndex + 1, plans.size()) + "/" + plans.size() + ", tick " + runTick;
    }

    private void message(String text) {
        if (minecraft.player != null) minecraft.player.displayClientMessage(new TextComponent(text), false);
    }

    private static double mean(double[] values) {
        return values.length == 0 ? 0.0D : Arrays.stream(values).average().orElse(0.0D);
    }

    private static double standardDeviation(double[] values) {
        if (values.length < 2) return 0.0D;
        double mean = mean(values);
        double sum = 0.0D;
        for (double value : values) sum += Math.pow(value - mean, 2.0D);
        return Math.sqrt(sum / (values.length - 1));
    }

    private static double confidence95(double[] values) {
        if (values.length < 2) return 0.0D;
        double critical = BenchmarkStatistics.critical95(values.length - 1);
        return critical * standardDeviation(values) / Math.sqrt(values.length);
    }

    private static double percentChange(double baseline, double candidate) {
        return baseline == 0.0D ? 0.0D : (candidate - baseline) * 100.0D / baseline;
    }

    private static double lowerIsBetter(double baseline, double candidate) {
        return baseline == 0.0D ? 0.0D : (baseline - candidate) * 100.0D / baseline;
    }

    private static float approachAngle(float current, float target, float maximumDelta) {
        float delta = wrapDegrees(target - current);
        return current + Math.max(-maximumDelta, Math.min(maximumDelta, delta));
    }

    private static float wrapDegrees(float value) {
        value %= 360.0F;
        if (value >= 180.0F) value -= 360.0F;
        if (value < -180.0F) value += 360.0F;
        return value;
    }

    private static String concise(Throwable throwable) {
        Throwable cause = throwable.getCause() == null ? throwable : throwable.getCause();
        return cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage());
    }

    private record TrialPlan(String condition, Boolean vroOptimizationsEnabled, double speed, int renderDistance) {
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
            for (Mode mode : values()) if (mode.externalName.equals(value)) return mode;
            throw new IllegalArgumentException("Unknown benchmark mode: " + value);
        }

        String cacheClassification(int preloadRuns) {
            if (this == COLD_GENERATION) return "cold-generation";
            if (this == WARM_STREAMING || preloadRuns > 0) return "warm-streaming";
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
        static Settings defaults() {
            return new Settings(12.0D, 2, 200, 1200, 3, true, true, true,
                    List.of(), List.of(), "unspecified", "", 33.3D, 1000);
        }

        public Settings {
            speedLadder = speedLadder == null ? List.of() : List.copyOf(speedLadder);
            renderDistanceLadder = renderDistanceLadder == null ? List.of() : List.copyOf(renderDistanceLadder);
            factoryState = factoryState == null ? "unspecified" : factoryState.trim().toLowerCase(Locale.ROOT);
            worldSnapshotId = worldSnapshotId == null ? "" : worldSnapshotId.trim();
            if (!Set.of("unspecified", "stopped", "kinetic", "belts", "fluids",
                    "contraptions", "trains", "mixed").contains(factoryState)) {
                throw new IllegalArgumentException("factoryState must be unspecified, stopped, kinetic, belts, fluids, contraptions, trains, or mixed");
            }
            if (!worldSnapshotId.isEmpty() && !worldSnapshotId.matches("[A-Za-z0-9._-]{1,128}")) {
                throw new IllegalArgumentException("worldSnapshotId must use 1-128 letters, numbers, dots, dashes, or underscores");
            }
        }

        Settings updated(Map<String, Object> values) {
            for (String key : values.keySet()) {
                if (!List.of("speed", "preloadRuns", "warmupTicks", "maxTrialTicks",
                        "compareCycles", "frameCsv", "forceSpectator", "reportScreenshots",
                        "speedLadder", "renderDistanceLadder", "factoryState", "worldSnapshotId",
                        "hitchThresholdMs", "maxHitches").contains(key)) {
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
            if (value == null) return fallback;
            if (!(value instanceof Number number)) throw new IllegalArgumentException(key + " must be numeric");
            int parsed = number.intValue();
            if (parsed < minimum || parsed > maximum) {
                throw new IllegalArgumentException(key + " must be between " + minimum + " and " + maximum);
            }
            return parsed;
        }

        private static double decimal(Map<String, Object> values, String key, double fallback,
                                      double minimum, double maximum) {
            Object value = values.get(key);
            if (value == null) return fallback;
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
            if (value == null) return fallback;
            if (!(value instanceof Boolean parsed)) throw new IllegalArgumentException(key + " must be boolean");
            return parsed;
        }

        private static String string(Map<String, Object> values, String key, String fallback) {
            Object value = values.get(key);
            if (value == null) return fallback;
            if (!(value instanceof String parsed)) throw new IllegalArgumentException(key + " must be a string");
            return parsed;
        }

        private static List<Double> doubles(
                Map<String, Object> values, String key, List<Double> fallback, double minimum, double maximum
        ) {
            Object value = values.get(key);
            if (value == null) return fallback;
            if (!(value instanceof List<?> list) || list.size() > 16) {
                throw new IllegalArgumentException(key + " must be an array with at most 16 values");
            }
            List<Double> out = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Number number) || !Double.isFinite(number.doubleValue())
                        || number.doubleValue() < minimum || number.doubleValue() > maximum) {
                    throw new IllegalArgumentException(key + " values must be between " + minimum + " and " + maximum);
                }
                if (!out.contains(number.doubleValue())) out.add(number.doubleValue());
            }
            return List.copyOf(out);
        }

        private static List<Integer> integers(
                Map<String, Object> values, String key, List<Integer> fallback, int minimum, int maximum
        ) {
            Object value = values.get(key);
            if (value == null) return fallback;
            if (!(value instanceof List<?> list) || list.size() > 16) {
                throw new IllegalArgumentException(key + " must be an array with at most 16 values");
            }
            List<Integer> out = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Number number) || number.intValue() < minimum || number.intValue() > maximum) {
                    throw new IllegalArgumentException(key + " values must be between " + minimum + " and " + maximum);
                }
                if (!out.contains(number.intValue())) out.add(number.intValue());
            }
            return List.copyOf(out);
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
        private final GameType gameType;
        private boolean spectatorCommandSent;

        private PlayerState(LocalPlayer player, GameType gameType) {
            x = player.getX();
            y = player.getY();
            z = player.getZ();
            yaw = player.getYRot();
            pitch = player.getXRot();
            noPhysics = player.noPhysics;
            mayfly = player.getAbilities().mayfly;
            flying = player.getAbilities().flying;
            invulnerable = player.getAbilities().invulnerable;
            this.gameType = gameType;
        }

        static PlayerState capture(Minecraft minecraft) {
            LocalPlayer player = minecraft.player;
            MultiPlayerGameMode gameMode = minecraft.gameMode;
            return player == null ? null : new PlayerState(
                    player, gameMode == null ? GameType.SURVIVAL : gameMode.getPlayerMode()
            );
        }

        void restore(Minecraft minecraft, boolean restoreGameMode) {
            LocalPlayer player = minecraft.player;
            if (player == null) return;
            player.setPos(x, y, z);
            player.setYRot(yaw);
            player.setXRot(pitch);
            player.setYHeadRot(yaw);
            player.noPhysics = noPhysics;
            player.getAbilities().mayfly = mayfly;
            player.getAbilities().flying = flying;
            player.getAbilities().invulnerable = invulnerable;
            player.chat(String.format(Locale.ROOT, "/tp @s %.6f %.6f %.6f %.3f %.3f", x, y, z, yaw, pitch));
            if (restoreGameMode && spectatorCommandSent && gameType != GameType.SPECTATOR) {
                player.chat("/gamemode " + gameType.getName());
            }
        }
    }
}

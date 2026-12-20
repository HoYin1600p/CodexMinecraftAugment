package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.api.ControlGateway;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.control.BackgroundInput;
import com.hoyin1600p.cma.control.ControlService;
import com.hoyin1600p.cma.control.MouseGrabPolicy;
import com.hoyin1600p.cma.observation.ObservationService;
import com.hoyin1600p.cma.observation.ObservationSnapshot;
import com.hoyin1600p.cma.plan.PlanService;
import com.hoyin1600p.cma.runtime.CmaRuntimePaths;
import com.hoyin1600p.cma.scenario.ActionCatalog;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;

public final class BridgeService implements AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger("cma/bridge");

    private final ActionCatalog catalog = new ActionCatalog();
    private final BridgeActionSchemas schemas = new BridgeActionSchemas(catalog);
    private final BridgeEventLog events = new BridgeEventLog(2048);

    private volatile boolean armed;
    private volatile boolean multiplayerConnected;
    private volatile LoopbackHttpTransport transport;
    private volatile ControlGateway gateway;
    private volatile BridgeTokenStore tokenStore;
    private volatile BridgeArtifactStore artifactStore;
    private volatile BridgeObservationAccess observationAccess;
    private volatile BridgeRuntimeRegistry runtimeRegistry;
    private volatile PlanService planService;
    private volatile boolean shutdownHookRegistered;
    private final AtomicBoolean closed = new AtomicBoolean();
    private ScheduledExecutorService bindRetryScheduler;
    private ScheduledFuture<?> pendingBindRetry;
    private int failedBindAttempts;
    private long transportEpoch;

    public synchronized void initialize(
            ControlGateway gateway,
            ObservationService observations,
            Path gameDirectory
    ) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        Objects.requireNonNull(observations, "observations");
        Path game = Objects.requireNonNull(gameDirectory, "gameDirectory").toAbsolutePath().normalize();
        Path configDirectory = game.resolve("config").resolve("cma");
        Path runtimeDirectory = CmaRuntimePaths.forGameDirectory(game);
        LOGGER.info("CMA external runtime directory: {}", runtimeDirectory);
        this.tokenStore = new BridgeTokenStore(configDirectory);
        this.artifactStore = new BridgeArtifactStore(
                game,
                runtimeDirectory,
                CmaRuntimePaths.auditLogForGameDirectory(game),
                CmaConfig.BRIDGE_MAX_ARTIFACT_BYTES.get()
        );
        this.observationAccess = new BridgeObservationAccess(
                observations::latestSnapshot,
                observations.outputDirectory(),
                CmaConfig.BRIDGE_MAX_ARTIFACT_BYTES.get()
        );
        this.runtimeRegistry = new BridgeRuntimeRegistry(game, runtimeDirectory);
        this.planService = new PlanService(
                gateway, catalog, schemas.readOnlyActions(), events, runtimeDirectory.resolve("plans"));
        events.setCapacity(CmaConfig.BRIDGE_EVENT_HISTORY_LIMIT.get());
        if (!shutdownHookRegistered) {
            Runtime.getRuntime().addShutdownHook(new Thread(this::close, "cma-bridge-shutdown"));
            shutdownHookRegistered = true;
        }
        events.publish("bridge.initialized", Map.of(
                "configuredEnabled", CmaConfig.BRIDGE_ENABLED.get(),
                "protocolVersion", LoopbackHttpTransport.PROTOCOL_VERSION,
                "runtimeDirectory", runtimeDirectory.toString()
        ));
        MouseGrabPolicy.configure(CmaConfig.BRIDGE_SUPPRESS_MOUSE_GRAB.get());
        if (CmaConfig.BRIDGE_ENABLED.get()) {
            attemptConfiguredStart();
        }
    }

    public synchronized Map<String, Object> start() throws IOException {
        requireInitialized();
        if (transport != null && transport.isRunning()) {
            return status();
        }
        String token = tokenStore.loadOrCreate();
        BridgeSettings settings = configuredSettings();
        LoopbackHttpTransport created = createTransport(settings, token);
        created.start(gateway);
        transport = created;
        armed = false;
        cancelPendingBindRetry();
        failedBindAttempts = 0;
        events.publish("bridge.started", Map.of(
                "address", "127.0.0.1:" + created.boundPort(),
                "protocolVersion", LoopbackHttpTransport.PROTOCOL_VERSION
        ));
        autoArmIfConfigured("bridge startup");
        return status();
    }

    public synchronized int stop() {
        transportEpoch++;
        cancelPendingBindRetry();
        armed = false;
        MouseGrabPolicy.setBridgeArmed(false);
        com.hoyin1600p.cma.control.PrivateClipboard.endAgentOwnership();
        LoopbackHttpTransport current = transport;
        transport = null;
        if (current == null) {
            return 0;
        }
        int cancelled = current.cancelOutstanding();
        current.close();
        events.publish("bridge.stopped", Map.of("cancelled", cancelled));
        return cancelled;
    }

    public synchronized Map<String, Object> arm() {
        requireRunning();
        if (multiplayerConnected && !CmaConfig.BRIDGE_ALLOW_MULTIPLAYER_CONTROL.get()) {
            throw new IllegalStateException("Bridge multiplayer control is disabled by configuration");
        }
        armed = true;
        MouseGrabPolicy.setBridgeArmed(true);
        events.publish("bridge.armed", Map.of("multiplayerConnected", multiplayerConnected));
        return status();
    }

    public synchronized int disarm() {
        armed = false;
        MouseGrabPolicy.setBridgeArmed(false);
        com.hoyin1600p.cma.control.PrivateClipboard.endAgentOwnership();
        LoopbackHttpTransport current = transport;
        int cancelled = current == null ? 0 : current.cancelOutstanding();
        events.publish("bridge.disarmed", Map.of("cancelled", cancelled));
        return cancelled;
    }

    public synchronized Map<String, Object> rotateToken() throws IOException {
        requireInitialized();
        boolean restart = transport != null && transport.isRunning();
        stop();
        tokenStore.rotate();
        events.publish("bridge.token_rotated", Map.of());
        if (restart) {
            start();
        }
        return status();
    }

    public synchronized Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        LoopbackHttpTransport current = transport;
        if (current != null) {
            result.putAll(current.status());
        } else {
            result.put("protocolVersion", LoopbackHttpTransport.PROTOCOL_VERSION);
            result.put("transport", "loopback-http-v1");
            result.put("running", false);
            result.put("address", "");
            result.put("armed", false);
            result.put("multiplayerConnected", multiplayerConnected);
            result.put("allowMultiplayerControl", CmaConfig.BRIDGE_ALLOW_MULTIPLAYER_CONTROL.get());
            result.put("suppressMouseGrab", CmaConfig.BRIDGE_SUPPRESS_MOUSE_GRAB.get());
            result.put("queueDepth", gateway == null ? 0 : gateway.queuedCount());
        }
        result.put("oldestEventSequence", events.oldestSequence());
        result.put("latestEventSequence", events.latestSequence());
        BridgeArtifactStore artifacts = artifactStore;
        result.put("artifactCategories", artifacts == null ? List.of() : artifacts.categories());
        BridgeTokenStore store = tokenStore;
        result.put("configuredEnabled", CmaConfig.BRIDGE_ENABLED.get());
        result.put("configuredAutoArmOnStart", CmaConfig.BRIDGE_AUTO_ARM_ON_START.get());
        result.put("tokenPath", store == null ? "" : store.path().toString());
        BridgeRuntimeRegistry registry = runtimeRegistry;
        result.put("runtimeRegistryPath", registry == null ? "" : registry.path().toString());
        result.put("runtimeDirectory", registry == null ? "" : registry.runtimeDirectory().toString());
        result.put("lifecyclePhase", registry == null ? "starting" : registry.currentPhase());
        PlanService plans = planService;
        result.put("plans", plans == null ? Map.of("nativePlanExecution", false) : plans.capabilities());
        return Collections.unmodifiableMap(result);
    }

    public void clientTick(Minecraft minecraft, ControlService control) {
        MouseGrabPolicy.configure(CmaConfig.BRIDGE_SUPPRESS_MOUSE_GRAB.get());
        MouseGrabPolicy.setBridgeArmed(armed);
        if (minecraft != null
                && minecraft.mouseHandler != null
                && MouseGrabPolicy.shouldSuppress(minecraft.isWindowActive(), BackgroundInput.isolated())
                && minecraft.mouseHandler.isMouseGrabbed()) {
            minecraft.mouseHandler.releaseMouse();
        }
        BridgeRuntimeRegistry registry = runtimeRegistry;
        if (registry != null) {
            registry.tick(minecraft, control, this::status);
        }
    }

    public synchronized void setMultiplayerConnected(boolean multiplayerConnected) {
        boolean changed = this.multiplayerConnected != multiplayerConnected;
        this.multiplayerConnected = multiplayerConnected;
        if (multiplayerConnected && !CmaConfig.BRIDGE_ALLOW_MULTIPLAYER_CONTROL.get()) {
            disarm();
        } else {
            autoArmIfConfigured(multiplayerConnected ? "multiplayer login" : "singleplayer login");
        }
        if (changed) {
            events.publish("client.connection", Map.of("multiplayer", multiplayerConnected));
        }
    }

    static boolean preservesArmAfterLogout(boolean multiplayerConnected, boolean autoArmOnStart,
                                           boolean allowMultiplayerControl, boolean running) {
        return running && autoArmOnStart && (!multiplayerConnected || allowMultiplayerControl);
    }

    public synchronized void onLogout() {
        boolean wasMultiplayer = multiplayerConnected;
        boolean preserveTitleControl = preservesArmAfterLogout(wasMultiplayer,
                CmaConfig.BRIDGE_AUTO_ARM_ON_START.get(),
                CmaConfig.BRIDGE_ALLOW_MULTIPLAYER_CONTROL.get(),
                isRunning());
        multiplayerConnected = false;
        int cancelled;
        if (preserveTitleControl) {
            LoopbackHttpTransport current = transport;
            cancelled = current == null ? 0 : current.cancelOutstanding();
            String reason = wasMultiplayer ? "multiplayer logout with multiplayer control allowed" : "singleplayer logout";
            LOGGER.debug("CMA bridge preserved its explicit auto-arm after a {}", reason);
            events.publish("bridge.arm_preserved", Map.of(
                    "reason", reason,
                    "cancelled", cancelled
            ));
        } else {
            cancelled = disarm();
        }
        events.publish("client.disconnected", Map.of(
                "armedPreserved", preserveTitleControl,
                "cancelled", cancelled
        ));
    }

    public void actionCompleted(ControlResult result) {
        if (result == null) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("cmaRequestId", result.id().toString());
        data.put("source", result.source());
        if (result.source().startsWith("bridge:")) {
            data.put("requestId", result.source().substring("bridge:".length()));
        }
        data.put("actionType", result.actionType());
        data.put("status", result.status().name());
        data.put("submittedAt", instant(result.submittedAt()));
        data.put("startedAt", instant(result.startedAt()));
        data.put("finishedAt", instant(result.finishedAt()));
        data.put("message", bounded(result.message(), 512));
        data.put("resultDataKeys", result.data().keySet().stream().map(String::valueOf).sorted().toList());
        data.put("resultAvailable", true);
        events.publish("control.completed", data);
    }

    public void observationCompleted(ObservationSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("frameId", snapshot.frameId());
        data.put("capturedAt", snapshot.capturedAt());
        data.put("reasons", snapshot.reasons());
        data.put("screen", snapshot.screen());
        data.put("player", snapshot.player());
        data.put("image", snapshot.image());
        events.publish("observation.completed", data);
    }

    public boolean isRunning() {
        LoopbackHttpTransport current = transport;
        return current != null && current.isRunning();
    }

    public boolean isArmed() {
        return armed;
    }

    @Override
    public synchronized void close() {
        close(2000L);
    }

    public synchronized void closeForStop() {
        close(200L);
    }

    private void close(long registryTimeoutMs) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        stop();
        if (bindRetryScheduler != null) {
            bindRetryScheduler.shutdownNow();
            bindRetryScheduler = null;
        }
        BridgeRuntimeRegistry registry = runtimeRegistry;
        if (registry != null) {
            registry.close(
                    Minecraft.getInstance(),
                    gateway instanceof ControlService service ? service : null,
                    status(),
                    registryTimeoutMs
            );
        }
    }

    private synchronized void attemptConfiguredStart() {
        pendingBindRetry = null;
        if (isRunning() || !CmaConfig.BRIDGE_ENABLED.get()) {
            return;
        }
        int previousFailedAttempts = failedBindAttempts;
        try {
            start();
            if (previousFailedAttempts > 0) {
                LOGGER.info("CMA bridge started after {} failed bind attempts", previousFailedAttempts);
            }
        } catch (IOException | RuntimeException exception) {
            if (!BridgeBindRetryPolicy.isPortConflict(exception)) {
                LOGGER.error("Unable to start the configured CMA bridge", exception);
                return;
            }
            scheduleBindRetry();
        }
    }

    private void scheduleBindRetry() {
        failedBindAttempts++;
        int port = CmaConfig.BRIDGE_PORT.get();
        Optional<Duration> delay = BridgeBindRetryPolicy.delayAfterFailedAttempts(failedBindAttempts);
        if (delay.isEmpty()) {
            LOGGER.error("CMA bridge port {} stayed in use after {} attempts. Another process, possibly an outbound"
                    + " connection using it as an ephemeral port, holds it. Choose a bridge port outside the"
                    + " operating system's ephemeral range, or run /cma bridge start once it is free.",
                    port, failedBindAttempts);
            events.publish("bridge.bind_failed", Map.of("port", port, "attempts", failedBindAttempts));
            return;
        }
        LOGGER.warn("CMA bridge port {} is in use; retrying in {} s (attempt {} of {})",
                port, delay.get().toSeconds(), failedBindAttempts, BridgeBindRetryPolicy.RETRY_DELAYS.size());
        events.publish("bridge.bind_retry", Map.of(
                "port", port,
                "failedAttempts", failedBindAttempts,
                "delaySeconds", delay.get().toSeconds()
        ));
        if (bindRetryScheduler == null) {
            bindRetryScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "cma-bridge-bind-retry");
                thread.setDaemon(true);
                return thread;
            });
        }
        pendingBindRetry = bindRetryScheduler.schedule(
                () -> Minecraft.getInstance().execute(this::attemptConfiguredStart),
                delay.get().toMillis(),
                TimeUnit.MILLISECONDS);
    }

    private void cancelPendingBindRetry() {
        if (pendingBindRetry != null) {
            pendingBindRetry.cancel(false);
            pendingBindRetry = null;
        }
    }

    private static BridgeSettings configuredSettings() {
        return new BridgeSettings(
                CmaConfig.BRIDGE_PORT.get(),
                CmaConfig.BRIDGE_MAX_REQUEST_BYTES.get(),
                CmaConfig.BRIDGE_MAX_QUEUE_DEPTH.get(),
                CmaConfig.BRIDGE_REQUESTS_PER_MINUTE.get(),
                CmaConfig.BRIDGE_MAX_TIMEOUT_TICKS.get(),
                CmaConfig.BRIDGE_EVENT_HISTORY_LIMIT.get(),
                CmaConfig.BRIDGE_MAX_EVENT_WAIT_MILLIS.get(),
                CmaConfig.BRIDGE_MAX_ARTIFACT_BYTES.get(),
                CmaConfig.BRIDGE_ALLOW_MULTIPLAYER_CONTROL.get(),
                CmaConfig.BRIDGE_SUPPRESS_MOUSE_GRAB.get()
        );
    }

    private synchronized void autoArmIfConfigured(String reason) {
        if (!CmaConfig.BRIDGE_AUTO_ARM_ON_START.get() || armed || !isRunning()) {
            return;
        }
        if (multiplayerConnected && !CmaConfig.BRIDGE_ALLOW_MULTIPLAYER_CONTROL.get()) {
            LOGGER.warn("CMA bridge autoArmOnStart was blocked by the multiplayer control gate");
            return;
        }
        LOGGER.info("CMA bridge autoArmOnStart armed this client after {}", reason);
        arm();
    }

    private LoopbackHttpTransport createTransport(BridgeSettings settings, String token) {
        long expectedEpoch = ++transportEpoch;
        return new LoopbackHttpTransport(
                settings,
                token,
                catalog,
                schemas,
                events,
                observationAccess,
                artifactStore,
                planService,
                () -> armed,
                () -> multiplayerConnected,
                () -> armForEpoch(expectedEpoch),
                () -> disarmForEpoch(expectedEpoch),
                () -> runtimeRegistry == null ? "starting" : runtimeRegistry.currentPhase()
        );
    }

    private synchronized void armForEpoch(long expectedEpoch) {
        if (expectedEpoch != transportEpoch || !isRunning()) {
            throw new IllegalStateException("Bridge token was rotated or bridge was restarted; re-authenticate");
        }
        arm();
    }

    private synchronized void disarmForEpoch(long expectedEpoch) {
        if (expectedEpoch != transportEpoch || !isRunning()) {
            throw new IllegalStateException("Bridge token was rotated or bridge was restarted; re-authenticate");
        }
        disarm();
    }

    private static String instant(java.time.Instant value) {
        return value == null ? "" : value.toString();
    }

    private static String bounded(String value, int maximumLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maximumLength ? value : value.substring(0, maximumLength);
    }

    private void requireInitialized() {
        if (gateway == null || tokenStore == null) {
            throw new IllegalStateException("CMA bridge has not completed client setup");
        }
    }

    private void requireRunning() {
        if (!isRunning()) {
            throw new IllegalStateException("CMA bridge is not running");
        }
    }
}

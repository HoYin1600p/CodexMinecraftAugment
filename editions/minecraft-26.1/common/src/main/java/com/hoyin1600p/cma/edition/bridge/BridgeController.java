package com.hoyin1600p.cma.edition.bridge;

import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.config.EditionSettings;
import com.hoyin1600p.cma.edition.control.ActionQueue;
import com.hoyin1600p.cma.edition.runtime.EditionRuntimePaths;
import com.hoyin1600p.cma.transport.BridgeArtifactStore;
import com.hoyin1600p.cma.transport.BridgeEventLog;
import com.hoyin1600p.cma.transport.BridgeTokenStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** Owns the bridge lifecycle and arming state; every bridge start or token rotation begins disarmed. */
public final class BridgeController {
    private static final Logger LOGGER = LoggerFactory.getLogger("cma/bridge");

    private final String edition;
    private final EditionSettings settings;
    private final ActionCatalog catalog;
    private final ActionQueue queue;
    private final BridgeEventLog events;
    private final BridgeArtifactStore artifacts;
    private final BridgeTokenStore tokenStore;
    private final Supplier<String> lifecyclePhase;

    private volatile boolean armed;
    private volatile boolean multiplayerConnected;
    private long bridgeEpoch;
    private LoopbackBridge bridge;

    public BridgeController(
            String edition,
            EditionSettings settings,
            EditionRuntimePaths paths,
            ActionCatalog catalog,
            ActionQueue queue,
            BridgeEventLog events,
            Supplier<String> lifecyclePhase
    ) {
        this.edition = edition;
        this.settings = settings;
        this.lifecyclePhase = lifecyclePhase;
        this.catalog = catalog;
        this.queue = queue;
        this.events = events;
        this.artifacts = new BridgeArtifactStore(paths.gameDirectory(), paths.runtimeDirectory(), paths.auditLog(),
                settings.bridge().maxArtifactBytes());
        this.tokenStore = new BridgeTokenStore(paths.configDirectory());
    }

    public synchronized void setMultiplayerConnected(boolean connected) {
        boolean wasMultiplayer = multiplayerConnected;
        multiplayerConnected = connected;
        if (connected && !settings.bridge().allowMultiplayerControl() && (!wasMultiplayer || armed)) {
            disarm();
        }
    }

    public boolean isArmed() {
        return armed;
    }

    public synchronized void start(boolean armOnStart) throws IOException {
        if (bridge != null && bridge.isRunning()) {
            return;
        }
        armed = false;
        long expectedEpoch = ++bridgeEpoch;
        LoopbackBridge created = new LoopbackBridge(edition, settings.bridge(), tokenStore.loadOrCreate(), catalog, events,
                artifacts, () -> armed, () -> multiplayerConnected, lifecyclePhase,
                () -> armForEpoch(expectedEpoch), () -> disarmForEpoch(expectedEpoch));
        created.start(queue);
        bridge = created;
        events.publish("bridge.started", Map.of("port", created.boundPort()));
        if (armOnStart) {
            if (multiplayerConnected && !settings.bridge().allowMultiplayerControl()) {
                LOGGER.info("CMA bridge skipped autoArmOnStart because multiplayer control is disabled by configuration");
            } else {
                armed = true;
                LOGGER.info("CMA bridge was armed automatically by autoArmOnStart; use only in isolated automation instances");
                events.publish("bridge.armed", Map.of("automatic", true));
            }
        }
    }

    public synchronized void stop() {
        bridgeEpoch++;
        if (bridge == null) {
            return;
        }
        armed = false;
        bridge.revokeAuthorization(true);
        bridge.close();
        bridge = null;
        events.publish("bridge.stopped", Map.of());
    }

    public synchronized void close() {
        stop();
    }

    synchronized long currentBridgeEpoch() {
        return bridgeEpoch;
    }

    synchronized void armForEpoch(long expectedEpoch) {
        if (expectedEpoch != bridgeEpoch || bridge == null || !bridge.isRunning()) {
            throw new IllegalStateException("Bridge token was rotated or bridge was restarted; re-authenticate");
        }
        arm();
    }

    synchronized void disarmForEpoch(long expectedEpoch) {
        if (expectedEpoch != bridgeEpoch || bridge == null || !bridge.isRunning()) {
            throw new IllegalStateException("Bridge token was rotated or bridge was restarted; re-authenticate");
        }
        disarm();
    }

    public synchronized void arm() {
        requireRunning();
        if (multiplayerConnected && !settings.bridge().allowMultiplayerControl()) {
            throw new IllegalStateException("Bridge multiplayer control is disabled by configuration");
        }
        armed = true;
        events.publish("bridge.armed", Map.of("automatic", false));
    }

    public synchronized int disarm() {
        armed = false;
        int cancelled = bridge == null ? 0 : bridge.revokeAuthorization();
        events.publish("bridge.disarmed", Map.of("cancelled", cancelled));
        return cancelled;
    }

    public synchronized void rotateToken() throws IOException {
        boolean wasRunning = bridge != null && bridge.isRunning();
        stop();
        tokenStore.rotate();
        if (wasRunning) {
            start(false);
        }
    }

    public synchronized Map<String, Object> status() {
        if (bridge == null) {
            Map<String, Object> stopped = new LinkedHashMap<>();
            stopped.put("protocolVersion", LoopbackBridge.PROTOCOL_VERSION);
            stopped.put("edition", edition);
            stopped.put("running", false);
            stopped.put("armed", false);
            String phase = lifecyclePhase.get();
            stopped.put("lifecyclePhase", phase == null || phase.isBlank() ? "stopped" : phase);
            return stopped;
        }
        return bridge.status();
    }

    private void requireRunning() {
        if (bridge == null || !bridge.isRunning()) {
            throw new IllegalStateException("The CMA bridge is not running; start it with /cma bridge start");
        }
    }
}

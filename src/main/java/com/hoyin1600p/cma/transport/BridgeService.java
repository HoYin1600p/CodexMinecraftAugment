package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.api.ControlGateway;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.scenario.ActionCatalog;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public final class BridgeService implements AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger("cma/bridge");

    private final ActionCatalog catalog = new ActionCatalog();

    private volatile boolean armed;
    private volatile boolean multiplayerConnected;
    private volatile LoopbackHttpTransport transport;
    private volatile ControlGateway gateway;
    private volatile BridgeTokenStore tokenStore;
    private volatile boolean shutdownHookRegistered;

    public synchronized void initialize(ControlGateway gateway, Path configDirectory) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.tokenStore = new BridgeTokenStore(Objects.requireNonNull(configDirectory, "configDirectory"));
        if (!shutdownHookRegistered) {
            Runtime.getRuntime().addShutdownHook(new Thread(this::close, "cma-bridge-shutdown"));
            shutdownHookRegistered = true;
        }
        if (CmaConfig.BRIDGE_ENABLED.get()) {
            try {
                start();
            } catch (IOException | RuntimeException exception) {
                LOGGER.error("Unable to start the configured CMA bridge", exception);
            }
        }
    }

    public synchronized Map<String, Object> start() throws IOException {
        requireInitialized();
        if (transport != null && transport.isRunning()) {
            return status();
        }
        String token = tokenStore.loadOrCreate();
        BridgeSettings settings = configuredSettings();
        LoopbackHttpTransport created = new LoopbackHttpTransport(
                settings,
                token,
                catalog,
                () -> armed,
                () -> multiplayerConnected
        );
        created.start(gateway);
        transport = created;
        armed = false;
        return status();
    }

    public synchronized int stop() {
        armed = false;
        LoopbackHttpTransport current = transport;
        transport = null;
        if (current == null) {
            return 0;
        }
        int cancelled = current.cancelOutstanding();
        current.close();
        return cancelled;
    }

    public synchronized Map<String, Object> arm() {
        requireRunning();
        if (multiplayerConnected && !CmaConfig.BRIDGE_ALLOW_MULTIPLAYER_CONTROL.get()) {
            throw new IllegalStateException("Bridge multiplayer control is disabled by configuration");
        }
        armed = true;
        return status();
    }

    public synchronized int disarm() {
        armed = false;
        LoopbackHttpTransport current = transport;
        return current == null ? 0 : current.cancelOutstanding();
    }

    public synchronized Map<String, Object> rotateToken() throws IOException {
        requireInitialized();
        boolean restart = transport != null && transport.isRunning();
        stop();
        String token = tokenStore.rotate();
        if (restart) {
            LoopbackHttpTransport created = new LoopbackHttpTransport(
                    configuredSettings(),
                    token,
                    catalog,
                    () -> armed,
                    () -> multiplayerConnected
            );
            created.start(gateway);
            transport = created;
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
            result.put("queueDepth", gateway == null ? 0 : gateway.queuedCount());
        }
        BridgeTokenStore store = tokenStore;
        result.put("configuredEnabled", CmaConfig.BRIDGE_ENABLED.get());
        result.put("tokenPath", store == null ? "" : store.path().toString());
        return Collections.unmodifiableMap(result);
    }

    public void setMultiplayerConnected(boolean multiplayerConnected) {
        this.multiplayerConnected = multiplayerConnected;
        if (multiplayerConnected && !CmaConfig.BRIDGE_ALLOW_MULTIPLAYER_CONTROL.get()) {
            disarm();
        }
    }

    public void onLogout() {
        multiplayerConnected = false;
        disarm();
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
        stop();
    }

    private static BridgeSettings configuredSettings() {
        return new BridgeSettings(
                CmaConfig.BRIDGE_PORT.get(),
                CmaConfig.BRIDGE_MAX_REQUEST_BYTES.get(),
                CmaConfig.BRIDGE_MAX_QUEUE_DEPTH.get(),
                CmaConfig.BRIDGE_REQUESTS_PER_MINUTE.get(),
                CmaConfig.BRIDGE_MAX_TIMEOUT_TICKS.get(),
                CmaConfig.BRIDGE_ALLOW_MULTIPLAYER_CONTROL.get()
        );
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

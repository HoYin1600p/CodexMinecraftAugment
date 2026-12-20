package com.hoyin1600p.cma.edition;

import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.control.FrameMonitor;
import com.hoyin1600p.cma.control.MouseGrabPolicy;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.baritone.BaritoneService;
import com.hoyin1600p.cma.edition.benchmark.EditionBenchmarkService;
import com.hoyin1600p.cma.edition.bridge.BridgeController;
import com.hoyin1600p.cma.edition.bridge.RuntimeRegistry;
import com.hoyin1600p.cma.edition.client.BaritoneCommands;
import com.hoyin1600p.cma.edition.client.BridgeCommands;
import com.hoyin1600p.cma.edition.client.PauseOnLostFocusPolicy;
import com.hoyin1600p.cma.edition.config.EditionSettings;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionQueue;
import com.hoyin1600p.cma.edition.control.AuditWriter;
import com.hoyin1600p.cma.edition.control.ChatFeed;
import com.hoyin1600p.cma.edition.control.DisplayedTextCapture;
import com.hoyin1600p.cma.edition.control.HeldKeys;
import com.hoyin1600p.cma.edition.control.ShutdownScheduler;
import com.hoyin1600p.cma.edition.observation.ObservationService;
import com.hoyin1600p.cma.edition.runtime.EditionRuntimePaths;
import com.hoyin1600p.cma.edition.state.IncidentSampler;
import com.hoyin1600p.cma.state.IncidentTracker;
import com.hoyin1600p.cma.transport.BridgeEventLog;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** Loader-independent client wiring; Fabric, Forge and NeoForge launchers forward their events here. */
public final class CmaClientCore {
    private static final Logger LOGGER = LoggerFactory.getLogger("cma/core");

    private final EditionPlatform platform;
    private final EditionRuntimePaths paths;
    private final EditionSettings settings;
    private final AuditWriter audit;
    private final ActionCatalog catalog;
    private final ActionQueue queue;
    private final RuntimeRegistry registry;
    private final BridgeController bridge;
    private final HeldKeys heldKeys = new HeldKeys();
    private final ChatFeed chatFeed = new ChatFeed();
    private final FrameMonitor frameMonitor = new FrameMonitor();
    private final ShutdownScheduler shutdownScheduler = new ShutdownScheduler();
    private long incidentTick;
    private boolean hadLevel;

    public CmaClientCore(EditionPlatform platform) {
        this.platform = platform;
        this.paths = EditionRuntimePaths.forGameDirectory(platform.gameDirectory());
        try {
            this.settings = EditionSettings.loadOrCreate(paths.configDirectory());
        } catch (IOException exception) {
            throw new UncheckedIOException("Unable to read CMA settings in " + paths.configDirectory(), exception);
        }
        this.audit = settings.auditLogEnabled() ? new AuditWriter(paths.auditLog()) : null;
        BridgeEventLog events = new BridgeEventLog(settings.bridge().eventHistoryLimit());
        this.catalog = ActionCatalog.standard();
        this.queue = new ActionQueue(settings.resultHistoryLimit(), settings.maxActionTicks(),
                result -> onCompleted(result, audit, events));
        this.queue.setResetHook(() -> {
            BaritoneService.get().stopIfPresent();
            EditionBenchmarkService.get().onReset();
        });
        EditionBenchmarkService.get().initialize(paths, platform, chatFeed, heldKeys, frameMonitor, null);
        this.registry = new RuntimeRegistry(platform.edition(), paths.gameDirectory(), paths.runtimeDirectory());
        this.bridge = new BridgeController(platform.edition(), settings, paths, catalog, queue, events,
                registry::lastPhase);
        DisplayedTextCapture.attach(chatFeed);
        MouseGrabPolicy.configure(settings.bridge().suppressMouseGrab());
        LOGGER.info("CMA {} edition initialised; runtime directory {}", platform.edition(), paths.runtimeDirectory());
    }

    public void onClientStarted() {
        BaritoneService.get().initialize(settings.baritone(), paths.configDirectory(), platform);
        if (!settings.bridgeEnabled()) {
            return;
        }
        try {
            bridge.start(settings.autoArmOnStart());
        } catch (IOException exception) {
            LOGGER.error("Unable to start the CMA bridge", exception);
        }
    }

    public void onClientTick(Minecraft minecraft) {
        if (PauseOnLostFocusPolicy.enforce(new OptionsPauseSetting(minecraft.options))) {
            LOGGER.info("CMA turned off Pause on Lost Focus so the client keeps running without window focus");
        }
        MouseGrabPolicy.setBridgeArmed(bridge.isArmed());
        if (MouseGrabPolicy.shouldSuppress(minecraft.isWindowActive(), false)
                && minecraft.mouseHandler != null
                && minecraft.mouseHandler.isMouseGrabbed()) {
            minecraft.mouseHandler.releaseMouse();
        }
        bridge.setMultiplayerConnected(minecraft.getConnection() != null && !minecraft.isLocalServer());
        boolean hasLevel = minecraft.level != null;
        if (hadLevel && !hasLevel) {
            heldKeys.releaseAll();
            chatFeed.clear();
            BaritoneService.get().stopIfPresent();
            EditionBenchmarkService.get().onWorldUnload();
        }
        hadLevel = hasLevel;
        EditionBenchmarkService benchmark = EditionBenchmarkService.get();
        benchmark.setObservationService(ObservationService.get(minecraft));
        benchmark.onClientTick(minecraft);
        IncidentTracker.CLIENT.observe(IncidentSampler.sample(minecraft, ++incidentTick));
        queue.tick(new ActionContext(minecraft, platform, heldKeys, chatFeed, paths.screenshotDirectory(), shutdownScheduler));
        shutdownScheduler.tick(minecraft);
        registry.tick(minecraft, queue, bridge::status);
    }

    public void onGameMessage(Component message, boolean overlay) {
        chatFeed.record(message, "game", overlay);
    }

    public void onChatMessage(Component message) {
        chatFeed.record(message, "chat", false);
    }

    public <S> void registerCommands(
            CommandDispatcher<S> dispatcher,
            Function<String, LiteralArgumentBuilder<S>> literal,
            BiConsumer<S, Component> feedback,
            BiConsumer<S, Component> error
    ) {
        LiteralArgumentBuilder<S> cma = literal.apply("cma");
        cma.then(new BridgeCommands<>(bridge, literal, feedback, error).branch());
        cma.then(new BaritoneCommands<>(catalog, queue, literal, feedback, error).branch());
        dispatcher.register(cma);
    }

    public void onClientStopping(Minecraft minecraft) {
        MouseGrabPolicy.setBridgeArmed(false);
        queue.cancelAll();
        heldKeys.releaseAll();
        BaritoneService.get().stopIfPresent();
        EditionBenchmarkService.get().onClientStopping();
        Map<String, Object> finalStatus = bridge.status();
        bridge.stop();
        registry.close(minecraft, queue, finalStatus);
        if (audit != null) {
            audit.close();
        }
    }

    private record OptionsPauseSetting(Options options) implements PauseOnLostFocusPolicy.Setting {
        @Override
        public boolean enabled() {
            return options.pauseOnLostFocus;
        }

        @Override
        public void disable() {
            options.pauseOnLostFocus = false;
        }

        @Override
        public void save() {
            options.save();
        }
    }

    private static void onCompleted(ControlResult result, AuditWriter audit, BridgeEventLog events) {
        if (audit != null) {
            audit.append(result);
        }
        events.publish("control.completed", Map.of(
                "cmaRequestId", result.id().toString(),
                "action", result.actionType(),
                "status", result.status().name()));
    }
}

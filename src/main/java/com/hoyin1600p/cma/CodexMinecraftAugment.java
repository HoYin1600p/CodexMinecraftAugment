package com.hoyin1600p.cma;

import com.hoyin1600p.cma.actor.ActorActions;
import com.hoyin1600p.cma.api.ControlGateway;
import com.hoyin1600p.cma.baritone.BaritoneIntegration;
import com.hoyin1600p.cma.benchmark.NativeBenchmarkService;
import com.hoyin1600p.cma.client.CmaCommands;
import com.hoyin1600p.cma.client.CmaKeys;
import com.hoyin1600p.cma.client.ControlHud;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.control.ControlService;
import com.hoyin1600p.cma.control.ClientFocus;
import com.hoyin1600p.cma.control.ClientShutdown;
import com.hoyin1600p.cma.control.FrameMonitor;
import com.hoyin1600p.cma.control.SparkMonitor;
import com.hoyin1600p.cma.diagnostic.DiagnosticsService;
import com.hoyin1600p.cma.defense.DefenseService;
import com.hoyin1600p.cma.observation.ObservationService;
import com.hoyin1600p.cma.replay.ReplayModAdapter;
import com.hoyin1600p.cma.replay.StalledTickPump;
import com.hoyin1600p.cma.scenario.ScenarioService;
import com.hoyin1600p.cma.state.ClientStateService;
import com.hoyin1600p.cma.state.IncidentSampler;
import com.hoyin1600p.cma.state.IncidentTracker;
import com.hoyin1600p.cma.transport.BridgeService;
import com.hoyin1600p.cma.task.TaskService;
import com.hoyin1600p.cma.world.CheckpointStore;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.TextComponent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(CodexMinecraftAugment.MOD_ID)
public final class CodexMinecraftAugment {
    public static final String MOD_ID = "cma";
    private static final org.apache.logging.log4j.Logger LOGGER =
            org.apache.logging.log4j.LogManager.getLogger(MOD_ID);

    private static final ControlService CONTROL = new ControlService();
    private static final FrameMonitor FRAME_MONITOR = new FrameMonitor();
    private static final SparkMonitor SPARK_MONITOR = new SparkMonitor();
    private static final NativeBenchmarkService BENCHMARK = new NativeBenchmarkService(Minecraft.getInstance());
    private static final ObservationService OBSERVATIONS = new ObservationService();
    private static final BaritoneIntegration BARITONE = new BaritoneIntegration();
    private static final CheckpointStore CHECKPOINTS = new CheckpointStore();
    private static final DiagnosticsService DIAGNOSTICS = new DiagnosticsService();
    private static final ScenarioService SCENARIOS = new ScenarioService();
    private static final BridgeService BRIDGE = new BridgeService();
    private static final TaskService TASKS = new TaskService();
    private static final DefenseService DEFENSE = new DefenseService();
    private static final ClientStateService CLIENT_STATE = new ClientStateService();
    private static final ControlHud CONTROL_HUD = new ControlHud();
    private static final StalledTickPump REPLAY_TICK_PUMP = new StalledTickPump();
    private static final java.util.concurrent.atomic.AtomicBoolean STOPPING = new java.util.concurrent.atomic.AtomicBoolean();
    private static long incidentTick;

    public CodexMinecraftAugment() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, CmaConfig.SPEC, CmaConfig.CLIENT_CONFIG_RELATIVE_PATH);
        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::onConfigLoading);
        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::onConfigReloading);
        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::onClientSetup);
        MinecraftForge.EVENT_BUS.register(this);
        com.hoyin1600p.cma.control.BackgroundInput.install(CONTROL);
        // Post-action captures are for actions that can change the display; read-only reads never trigger one.
        CONTROL.setCompletionListener(result -> {
            if (!CONTROL.readOnlyRequest(result.id())) {
                OBSERVATIONS.actionCompleted(result);
            }
        });
        CONTROL.addCompletionListener(BRIDGE::actionCompleted);
        CONTROL.setEmergencyHook(CodexMinecraftAugment::resetAuxiliaryControl);
        CONTROL.setAuxiliaryBusy(() -> DEFENSE.isActive() || TASKS.isActive() || BENCHMARK.isRunning() || BARITONE.isPathing());
        OBSERVATIONS.addCompletionListener(BRIDGE::observationCompleted);
        OBSERVATIONS.addCompletionListener(snapshot ->
                BENCHMARK.observationCompleted(snapshot, OBSERVATIONS.outputDirectory()));
    }

    public static ControlGateway gateway() {
        return CONTROL;
    }

    public static StalledTickPump replayTickPump() {
        return REPLAY_TICK_PUMP;
    }

    public static ControlService control() {
        return CONTROL;
    }

    public static FrameMonitor frameMonitor() {
        return FRAME_MONITOR;
    }

    public static SparkMonitor sparkMonitor() {
        return SPARK_MONITOR;
    }

    public static NativeBenchmarkService benchmark() {
        return BENCHMARK;
    }

    public static ObservationService observations() {
        return OBSERVATIONS;
    }

    public static BaritoneIntegration baritone() {
        return BARITONE;
    }

    public static CheckpointStore checkpoints() {
        return CHECKPOINTS;
    }

    public static DiagnosticsService diagnostics() {
        return DIAGNOSTICS;
    }

    public static ScenarioService scenarios() {
        return SCENARIOS;
    }

    public static BridgeService bridge() {
        return BRIDGE;
    }

    public static TaskService tasks() {
        return TASKS;
    }

    public static DefenseService defense() {
        return DEFENSE;
    }

    public static ClientStateService clientState() {
        return CLIENT_STATE;
    }

    private void onConfigLoading(ModConfigEvent.Loading event) {
        CmaConfig.bindClientConfig(event.getConfig());
    }

    private void onConfigReloading(ModConfigEvent.Reloading event) {
        CmaConfig.bindClientConfig(event.getConfig());
    }

    public static void onClientStopping(Minecraft minecraft) {
        if (!STOPPING.compareAndSet(false, true)) {
            return;
        }
        try {
            CONTROL.emergencyReset();
        } catch (Exception exception) {
            LOGGER.warn("CMA emergency reset failed during client stop", exception);
        }
        try {
            BRIDGE.closeForStop();
        } catch (Exception exception) {
            LOGGER.warn("CMA bridge shutdown failed during client stop", exception);
        }
        try {
            DIAGNOSTICS.onClientStopping(minecraft);
        } catch (Exception exception) {
            LOGGER.warn("CMA diagnostics shutdown failed during client stop", exception);
        }
        try {
            com.hoyin1600p.cma.control.AuditLog.closeAll(200L);
        } catch (Exception exception) {
            LOGGER.warn("CMA audit flush failed during client stop", exception);
        }
    }

    private void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            CmaKeys.register();
            SPARK_MONITOR.installLogCapture();
            BARITONE.initialize();
            DIAGNOSTICS.initialize(Minecraft.getInstance());
            SCENARIOS.initialize(Minecraft.getInstance());
            BRIDGE.initialize(
                    CONTROL,
                    OBSERVATIONS,
                    Minecraft.getInstance().gameDirectory.toPath()
            );
        });
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        ActorActions.serverStopping(event.getServer());
    }

    @SubscribeEvent
    public void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        CmaCommands.register(event);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        REPLAY_TICK_PUMP.clientTicked(System.nanoTime());
        ClientFocus.tick(Minecraft.getInstance());
        runClientTickWork();
    }

    private void runClientTickWork() {
        while (CmaKeys.EMERGENCY_RESET.consumeClick()) {
            int affected = CONTROL.emergencyReset();
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player != null) {
                minecraft.player.displayClientMessage(new TextComponent("CMA: emergency reset affected " + affected + " item(s)"), false);
            }
        }
        IncidentTracker.CLIENT.observe(IncidentSampler.sample(Minecraft.getInstance(), ++incidentTick));
        CONTROL.clientTick();
        BENCHMARK.clientTick();
        if (!com.hoyin1600p.cma.benchmark.BenchmarkIsolation.owned() && !com.hoyin1600p.cma.control.BackgroundInput.isolated()) {
            DEFENSE.clientTick(Minecraft.getInstance(), CONTROL.inputs());
        }
        OBSERVATIONS.clientTick(Minecraft.getInstance());
        DIAGNOSTICS.clientTick(Minecraft.getInstance());
        BRIDGE.clientTick(Minecraft.getInstance(), CONTROL);
        ClientShutdown.tick(Minecraft.getInstance());
    }

    private static int resetAuxiliaryControl() {
        com.hoyin1600p.cma.observation.HoverCaptureActions.reset();
        ClientShutdown.cancel();
        int affected = BARITONE.stop() ? 1 : 0;
        Minecraft minecraft = Minecraft.getInstance();
        if (DEFENSE.isActive()) {
            DEFENSE.stop(minecraft, CONTROL.inputs(), "emergency reset");
            affected++;
        }
        if (TASKS.isActive()) {
            TASKS.abort(minecraft, "emergency reset");
            affected++;
        }
        if (BENCHMARK.isRunning()) {
            BENCHMARK.abort("Emergency reset");
            affected++;
        }
        return affected;
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            com.hoyin1600p.cma.observation.HoverCaptureActions.renderStart();
            BENCHMARK.renderStart();
        }
        if (event.phase == TickEvent.Phase.END) {
            com.hoyin1600p.cma.control.BackgroundInput.render(Minecraft.getInstance());
            com.hoyin1600p.cma.observation.HoverCaptureActions.renderEnd();
            BENCHMARK.renderEnd();
            FRAME_MONITOR.frameRendered();
            DIAGNOSTICS.renderTickEnd();
            OBSERVATIONS.renderTickEnd(Minecraft.getInstance());
            pumpStalledReplayTick();
        }
    }

    private void pumpStalledReplayTick() {
        long now = System.nanoTime();
        if (!REPLAY_TICK_PUMP.stalled(now) && !REPLAY_TICK_PUMP.pumping()) {
            return;
        }
        if (REPLAY_TICK_PUMP.shouldPump(now, ReplayModAdapter.get().replayActive())) {
            runClientTickWork();
        }
    }

    // Rendered-text capture window for screen.inspect includeText: open before any handler draws the screen and
    // close after every other mod's post-draw overlay (for example JEI) has rendered.
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onScreenDrawStart(net.minecraftforge.client.event.ScreenEvent.DrawScreenEvent.Pre event) {
        com.hoyin1600p.cma.observation.RenderedTextRecorder.screenDrawStart();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public void onScreenContentDrawn(net.minecraftforge.client.event.ScreenEvent.DrawScreenEvent.Post event) {
        com.hoyin1600p.cma.observation.RenderedTextRecorder.screenContentDrawn();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void onScreenDrawEnd(net.minecraftforge.client.event.ScreenEvent.DrawScreenEvent.Post event) {
        com.hoyin1600p.cma.observation.RenderedTextRecorder.screenDrawEnd();
    }

    @SubscribeEvent
    public void onRenderOverlay(RenderGameOverlayEvent.Post event) {
        CONTROL_HUD.render(event);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onKeyInputStart(InputEvent.KeyInputEvent event) {
        DIAGNOSTICS.inputTrace().record(
                event.getKey(), event.getScanCode(), event.getAction(), event.getModifiers(),
                "forge_highest", event.isCanceled()
        );
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onKeyInputEnd(InputEvent.KeyInputEvent event) {
        DIAGNOSTICS.inputTrace().record(
                event.getKey(), event.getScanCode(), event.getAction(), event.getModifiers(),
                "forge_lowest", event.isCanceled()
        );
    }

    @SubscribeEvent
    public void onClientChat(ClientChatReceivedEvent event) {
        SPARK_MONITOR.handleChat(event.getMessage());
        CLIENT_STATE.recordChat(
                event.getMessage(),
                event.getType() == null ? "unknown" : event.getType().name(),
                event.getSenderUUID()
        );
    }

    @SubscribeEvent
    public void onLogout(ClientPlayerNetworkEvent.LoggedOutEvent event) {
        if (event.getPlayer() == null) {
            // a refused or failed connection never had a player or world: nothing to reset, and a screen.connect or
            // wait.world waiting on it reports the disconnect reason itself instead of being cancelled
            return;
        }
        com.hoyin1600p.cma.observation.HoverCaptureActions.reset();
        if (ReplayModAdapter.get().replayActive()) {
            // ReplayMod unloads its replay world itself when it restarts for a backward jump or closes; the replay
            // action that caused it waits for that, so this is not a player leaving a server.
            return;
        }
        CONTROL.emergencyReset();
        CLIENT_STATE.clearChat();
        OBSERVATIONS.overrideHeartbeat(null);
        BARITONE.stop();
        if (DEFENSE.isActive()) {
            DEFENSE.stop(Minecraft.getInstance(), CONTROL.inputs(), "client logout");
        }
        if (TASKS.isActive()) {
            TASKS.abort(Minecraft.getInstance(), "client logout");
        }
        if (BENCHMARK.isRunning()) {
            BENCHMARK.abort("Client logout");
        }
        BRIDGE.onLogout();
    }

    @SubscribeEvent
    public void onLogin(ClientPlayerNetworkEvent.LoggedInEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        BRIDGE.setMultiplayerConnected(!minecraft.hasSingleplayerServer() && !ReplayModAdapter.get().replayActive());
    }
}

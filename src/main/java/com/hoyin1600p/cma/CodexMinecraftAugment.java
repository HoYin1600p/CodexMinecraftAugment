package com.hoyin1600p.cma;

import com.hoyin1600p.cma.api.ControlGateway;
import com.hoyin1600p.cma.baritone.BaritoneIntegration;
import com.hoyin1600p.cma.client.CmaCommands;
import com.hoyin1600p.cma.client.CmaKeys;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.control.ControlService;
import com.hoyin1600p.cma.control.FrameMonitor;
import com.hoyin1600p.cma.control.SparkMonitor;
import com.hoyin1600p.cma.diagnostic.DiagnosticsService;
import com.hoyin1600p.cma.observation.ObservationService;
import com.hoyin1600p.cma.scenario.ScenarioService;
import com.hoyin1600p.cma.transport.BridgeService;
import com.hoyin1600p.cma.world.CheckpointStore;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.TextComponent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(CodexMinecraftAugment.MOD_ID)
public final class CodexMinecraftAugment {
    public static final String MOD_ID = "cma";

    private static final ControlService CONTROL = new ControlService();
    private static final FrameMonitor FRAME_MONITOR = new FrameMonitor();
    private static final SparkMonitor SPARK_MONITOR = new SparkMonitor();
    private static final ObservationService OBSERVATIONS = new ObservationService();
    private static final BaritoneIntegration BARITONE = new BaritoneIntegration();
    private static final CheckpointStore CHECKPOINTS = new CheckpointStore();
    private static final DiagnosticsService DIAGNOSTICS = new DiagnosticsService();
    private static final ScenarioService SCENARIOS = new ScenarioService();
    private static final BridgeService BRIDGE = new BridgeService();

    public CodexMinecraftAugment() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, CmaConfig.SPEC, "cma/cma-client.toml");
        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::onClientSetup);
        MinecraftForge.EVENT_BUS.register(this);
        CONTROL.setCompletionListener(OBSERVATIONS::actionCompleted);
        CONTROL.addCompletionListener(BRIDGE::actionCompleted);
        OBSERVATIONS.addCompletionListener(BRIDGE::observationCompleted);
    }

    public static ControlGateway gateway() {
        return CONTROL;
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

    private void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            CmaKeys.register();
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
    public void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        CmaCommands.register(event);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        while (CmaKeys.EMERGENCY_RESET.consumeClick()) {
            int affected = CONTROL.emergencyReset();
            if (BARITONE.stop()) {
                affected++;
            }
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player != null) {
                minecraft.player.displayClientMessage(new TextComponent("CMA: emergency reset affected " + affected + " item(s)"), false);
            }
        }
        CONTROL.clientTick();
        OBSERVATIONS.clientTick(Minecraft.getInstance());
        DIAGNOSTICS.clientTick(Minecraft.getInstance());
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            FRAME_MONITOR.frameRendered();
            DIAGNOSTICS.renderTickEnd();
            OBSERVATIONS.renderTickEnd(Minecraft.getInstance());
        }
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
    }

    @SubscribeEvent
    public void onLogout(ClientPlayerNetworkEvent.LoggedOutEvent event) {
        CONTROL.emergencyReset();
        BARITONE.stop();
        BRIDGE.onLogout();
    }

    @SubscribeEvent
    public void onLogin(ClientPlayerNetworkEvent.LoggedInEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        BRIDGE.setMultiplayerConnected(!minecraft.hasSingleplayerServer());
    }
}

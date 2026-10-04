package com.hoyin1600p.cma.fabric;

import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.fabric.actions.ActionCatalog;
import com.hoyin1600p.cma.fabric.bridge.BridgeController;
import com.hoyin1600p.cma.fabric.bridge.RuntimeRegistry;
import com.hoyin1600p.cma.fabric.client.BridgeCommands;
import com.hoyin1600p.cma.fabric.config.EditionSettings;
import com.hoyin1600p.cma.fabric.control.ActionContext;
import com.hoyin1600p.cma.fabric.control.ActionQueue;
import com.hoyin1600p.cma.fabric.control.AuditWriter;
import com.hoyin1600p.cma.fabric.control.ChatFeed;
import com.hoyin1600p.cma.fabric.control.HeldKeys;
import com.hoyin1600p.cma.fabric.control.ShutdownScheduler;
import com.hoyin1600p.cma.fabric.runtime.EditionRuntimePaths;
import com.hoyin1600p.cma.transport.BridgeEventLog;
import com.mojang.logging.LogUtils;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

public final class CmaFabricClient implements ClientModInitializer {
    private static final Logger LOGGER = LogUtils.getLogger();

    private final HeldKeys heldKeys = new HeldKeys();
    private final ChatFeed chatFeed = new ChatFeed();
    private final ShutdownScheduler shutdownScheduler = new ShutdownScheduler();

    @Override
    public void onInitializeClient() {
        EditionRuntimePaths paths = EditionRuntimePaths.forGameDirectory(FabricLoader.getInstance().getGameDir());
        EditionSettings settings;
        try {
            settings = EditionSettings.loadOrCreate(paths.configDirectory());
        } catch (IOException exception) {
            throw new UncheckedIOException("Unable to read CMA settings in " + paths.configDirectory(), exception);
        }

        AuditWriter audit = settings.auditLogEnabled() ? new AuditWriter(paths.auditLog()) : null;
        BridgeEventLog events = new BridgeEventLog(settings.bridge().eventHistoryLimit());
        ActionQueue queue = new ActionQueue(settings.resultHistoryLimit(), settings.maxActionTicks(),
                result -> onCompleted(result, audit, events));
        RuntimeRegistry registry = new RuntimeRegistry(paths.gameDirectory(), paths.runtimeDirectory());
        BridgeController bridge = new BridgeController(settings, paths, ActionCatalog.standard(), queue, events,
                registry::lastPhase);

        ClientReceiveMessageEvents.GAME.register((message, overlay) -> chatFeed.record(message, "game", overlay));
        ClientReceiveMessageEvents.CHAT.register((message, signed, sender, type, receivedAt) ->
                chatFeed.record(message, "chat", false));
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) ->
                BridgeCommands.register(dispatcher, bridge));

        ClientTickEvents.END_CLIENT_TICK.register(minecraft -> {
            bridge.setMultiplayerConnected(minecraft.getConnection() != null && !minecraft.isLocalServer());
            if (minecraft.level == null) {
                heldKeys.releaseAll();
            }
            queue.tick(new ActionContext(minecraft, heldKeys, chatFeed, paths.screenshotDirectory(), shutdownScheduler));
            shutdownScheduler.tick(minecraft);
            registry.tick(minecraft, queue, bridge::status);
        });
        ClientLifecycleEvents.CLIENT_STARTED.register(minecraft -> {
            if (settings.bridgeEnabled()) {
                startBridge(bridge, settings.autoArmOnStart());
            }
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(minecraft -> shutdown(minecraft, queue, bridge, registry, audit));
        LOGGER.info("CMA {} edition initialised; runtime directory {}", "fabric-26.1.2", paths.runtimeDirectory());
    }

    private static void startBridge(BridgeController bridge, boolean armOnStart) {
        try {
            bridge.start(armOnStart);
        } catch (IOException exception) {
            LOGGER.error("Unable to start the CMA bridge", exception);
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

    private void shutdown(Minecraft minecraft, ActionQueue queue, BridgeController bridge, RuntimeRegistry registry,
                          AuditWriter audit) {
        queue.cancelAll();
        heldKeys.releaseAll();
        Map<String, Object> finalStatus = bridge.status();
        bridge.stop();
        registry.close(minecraft, queue, finalStatus);
        if (audit != null) {
            audit.close();
        }
    }
}

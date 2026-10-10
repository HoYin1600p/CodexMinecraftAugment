package com.hoyin1600p.cma.edition.fabric;

import net.fabricmc.api.ClientModInitializer;
import com.hoyin1600p.cma.edition.CmaClientCore;
import net.fabricmc.fabric.api.client.command.v1.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v1.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

/** Fabric 1.18.2 lifecycle and local client commands. Chat is captured through vanilla mixins. */
public final class CmaFabricClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        CmaClientCore core = new CmaClientCore(new FabricEditionPlatform());
        com.hoyin1600p.cma.edition.control.PacketChatCapture.attach(core::onChatMessage, core::onGameMessage);
        core.registerCommands(ClientCommandManager.DISPATCHER, ClientCommandManager::literal,
                FabricClientCommandSource::sendFeedback, FabricClientCommandSource::sendError);
        ClientTickEvents.END_CLIENT_TICK.register(core::onClientTick);
        ClientLifecycleEvents.CLIENT_STARTED.register(minecraft -> core.onClientStarted());
        ClientLifecycleEvents.CLIENT_STOPPING.register(core::onClientStopping);
    }
}

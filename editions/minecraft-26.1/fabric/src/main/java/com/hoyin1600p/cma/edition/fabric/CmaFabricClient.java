package com.hoyin1600p.cma.edition.fabric;

import com.hoyin1600p.cma.edition.CmaClientCore;
import com.hoyin1600p.cma.edition.EditionPlatform;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.creativetab.v1.FabricCreativeModeInventoryScreen;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;

import java.nio.file.Path;
import java.util.Optional;

public final class CmaFabricClient implements ClientModInitializer, EditionPlatform {
    @Override
    public void onInitializeClient() {
        CmaClientCore core = new CmaClientCore(this);
        ClientReceiveMessageEvents.GAME.register(core::onGameMessage);
        ClientReceiveMessageEvents.CHAT.register((message, signed, sender, type, receivedAt) -> core.onChatMessage(message));
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) -> core.registerCommands(
                dispatcher, ClientCommands::literal, FabricClientCommandSource::sendFeedback, FabricClientCommandSource::sendError));
        ClientTickEvents.END_CLIENT_TICK.register(core::onClientTick);
        ClientLifecycleEvents.CLIENT_STARTED.register(minecraft -> core.onClientStarted());
        ClientLifecycleEvents.CLIENT_STOPPING.register(core::onClientStopping);
    }

    @Override
    public String loader() {
        return "fabric";
    }

    @Override
    public Path gameDirectory() {
        return FabricLoader.getInstance().getGameDir();
    }

    @Override
    public Optional<String> loadedModVersion(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(container -> container.getMetadata().getVersion().getFriendlyString());
    }

    @Override
    public int selectCreativeTab(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
        FabricCreativeModeInventoryScreen pagedScreen = (FabricCreativeModeInventoryScreen) screen;
        int page = pagedScreen.getPage(tab);
        pagedScreen.switchToPage(page);
        pagedScreen.setSelectedTab(tab);
        if (pagedScreen.getSelectedTab() != tab) {
            throw new IllegalStateException("The creative inventory did not select " + tab.getDisplayName().getString());
        }
        return page;
    }
}

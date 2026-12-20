package com.hoyin1600p.cma.edition.fabric;

import com.hoyin1600p.cma.edition.CmaClientCore;
import com.hoyin1600p.cma.edition.EditionPlatform;
import com.hoyin1600p.cma.edition.control.PacketChatCapture;
import com.hoyin1600p.cma.edition.mixin.screens.CreativeTabAccessor;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.impl.client.item.group.CreativeGuiExtensions;
import net.fabricmc.fabric.impl.client.item.group.FabricCreativeGuiComponents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;

import java.nio.file.Path;
import java.util.Optional;

public final class CmaFabricClient implements ClientModInitializer, EditionPlatform {
    @Override
    public void onInitializeClient() {
        CmaClientCore core = new CmaClientCore(this);
        PacketChatCapture.attach(core::onChatMessage, core::onGameMessage);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) -> core.registerCommands(
                dispatcher, ClientCommandManager::literal, FabricClientCommandSource::sendFeedback, FabricClientCommandSource::sendError));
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
        int targetPage = (tab.getId() < 12 || FabricCreativeGuiComponents.COMMON_GROUPS.contains(tab))
                ? 0
                : 1 + (tab.getId() - 12) / (12 - FabricCreativeGuiComponents.COMMON_GROUPS.size());
        if (screen instanceof CreativeGuiExtensions pagedScreen) {
            int guard = 0;
            while (pagedScreen.fabric_currentPage() < targetPage && guard++ < 64) {
                pagedScreen.fabric_nextPage();
            }
            guard = 0;
            while (pagedScreen.fabric_currentPage() > targetPage && guard++ < 64) {
                pagedScreen.fabric_previousPage();
            }
        }
        ((CreativeTabAccessor) screen).cma$selectTab(tab);
        if (CreativeTabAccessor.cma$selectedTab() != tab.getId()) {
            throw new IllegalStateException("The creative inventory did not select " + tab.getDisplayName().getString());
        }
        return (screen instanceof CreativeGuiExtensions pagedScreen) ? pagedScreen.fabric_currentPage() : targetPage;
    }
}
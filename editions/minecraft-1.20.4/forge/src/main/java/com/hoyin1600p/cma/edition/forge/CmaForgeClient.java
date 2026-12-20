package com.hoyin1600p.cma.edition.forge;

import com.hoyin1600p.cma.edition.CmaClientCore;
import com.hoyin1600p.cma.edition.EditionPlatform;
import com.hoyin1600p.cma.edition.forge.mixin.CreativeModeInventoryScreenAccessor;
import com.hoyin1600p.cma.edition.mixin.screens.CreativeTabAccessor;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.gui.CreativeTabsScreenPage;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

public final class CmaForgeClient implements EditionPlatform {
    private boolean started;

    public static void initialize() {
        new CmaForgeClient();
    }

    @SuppressWarnings("removal") // Forge 49.2 marks TickEvent.phase for removal
    public CmaForgeClient() {
        CmaClientCore core = new CmaClientCore(this);
        com.hoyin1600p.cma.edition.client.ClientLifecycle.attach(core);
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) -> {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            if (!started) {
                started = true;
                core.onClientStarted();
            }
            core.onClientTick(Minecraft.getInstance());
        });
        MinecraftForge.EVENT_BUS.addListener((ClientChatReceivedEvent event) -> {
            if (event instanceof ClientChatReceivedEvent.System system) {
                core.onGameMessage(system.getMessage(), system.isOverlay());
            } else {
                core.onChatMessage(event.getMessage());
            }
        });
        MinecraftForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) -> core.registerCommands(
                event.getDispatcher(),
                Commands::literal,
                (source, message) -> source.sendSuccess(() -> message, false),
                CommandSourceStack::sendFailure));
    }

    @Override
    public String loader() {
        return "forge";
    }

    @Override
    public Path gameDirectory() {
        return FMLPaths.GAMEDIR.get();
    }

    @Override
    public Optional<String> loadedModVersion(String modId) {
        return ModList.get().getModContainerById(modId)
                .map(container -> container.getModInfo().getVersion().toString());
    }

    @Override
    public String keyModifier(KeyMapping mapping) {
        return mapping.getKeyModifier().name().toLowerCase(Locale.ROOT);
    }

    @Override
    public String keyConflictContext(KeyMapping mapping) {
        return mapping.getKeyConflictContext().getClass().getName();
    }

    @Override
    public int selectCreativeTab(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
        CreativeModeInventoryScreenAccessor accessor = (CreativeModeInventoryScreenAccessor) screen;
        List<CreativeTabsScreenPage> pages = accessor.cma$pages();
        for (int index = 0; index < pages.size(); index++) {
            CreativeTabsScreenPage page = pages.get(index);
            if (page.getVisibleTabs().contains(tab)) {
                screen.setCurrentPage(page);
                ((CreativeTabAccessor) screen).cma$selectTab(tab);
                if (CreativeTabAccessor.cma$selectedTab() != tab) {
                    throw new IllegalStateException("The creative inventory did not select " + tab.getDisplayName().getString());
                }
                return index;
            }
        }
        throw new IllegalStateException(tab.getDisplayName().getString() + " is not shown on any creative inventory page");
    }
}

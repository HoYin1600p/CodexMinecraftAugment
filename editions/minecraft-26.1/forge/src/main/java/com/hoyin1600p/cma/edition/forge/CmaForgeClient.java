package com.hoyin1600p.cma.edition.forge;

import com.hoyin1600p.cma.edition.CmaClientCore;
import com.hoyin1600p.cma.edition.EditionPlatform;
import com.hoyin1600p.cma.edition.forge.mixin.CreativeModeInventoryScreenAccessor;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.SystemMessageReceivedEvent;
import net.minecraftforge.client.gui.CreativeTabsScreenPage;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Forge launcher. The mod is declared client-only in {@code mods.toml}; the common core receives Forge's events:
 * the first client tick stands in for "client started", {@link GameShuttingDownEvent} (posted by
 * {@code Minecraft.stop()}) for "client stopping". Mixin configs are listed in the jar manifest.
 */
@Mod("cma")
public final class CmaForgeClient implements EditionPlatform {
    private static volatile CmaClientCore activeCore;
    private boolean started;

    public CmaForgeClient(FMLJavaModLoadingContext context) {
        CmaClientCore core = new CmaClientCore(this);
        activeCore = core;
        TickEvent.ClientTickEvent.Pre.BUS.addListener(event -> {
            if (!started) {
                started = true;
                core.onClientStarted();
            }
        });
        TickEvent.ClientTickEvent.Post.BUS.addListener(event -> core.onClientTick(Minecraft.getInstance()));
        // Cancellable events take a predicate; returning false observes the message without cancelling it.
        // Forge's SystemMessageReceivedEvent.isOverlay() is a misnomer in 26.x: ChatListener.handleSystemMessage's
        // boolean means "sent by the server" (true for command feedback), while real action-bar text goes through
        // handleOverlay, which posts no event. Chat-feed messages are therefore never overlays here, and the
        // overlay itself comes from ChatListenerOverlayMixin.
        SystemMessageReceivedEvent.BUS.addListener(event -> {
            core.onGameMessage(event.getMessage(), false);
            return false;
        });
        ClientChatReceivedEvent.BUS.addListener(event -> {
            core.onChatMessage(event.getMessage());
            return false;
        });
        RegisterClientCommandsEvent.BUS.addListener(event -> core.registerCommands(
                event.getDispatcher(),
                Commands::literal,
                (source, message) -> source.sendSuccess(() -> message, false),
                CommandSourceStack::sendFailure));
        GameShuttingDownEvent.BUS.addListener(event -> core.onClientStopping(Minecraft.getInstance()));
    }

    /** Called by {@code ChatListenerOverlayMixin} for action-bar text, which Forge does not post as an event. */
    public static void onOverlayMessage(Component message) {
        CmaClientCore core = activeCore;
        if (core != null) {
            core.onGameMessage(message, true);
        }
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
        return ModList.getModContainerById(modId)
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
                accessor.cma$selectTab(tab);
                if (CreativeModeInventoryScreenAccessor.cma$selectedTab() != tab) {
                    throw new IllegalStateException("The creative inventory did not select " + tab.getDisplayName().getString());
                }
                return index;
            }
        }
        throw new IllegalStateException(tab.getDisplayName().getString() + " is not shown on any creative inventory page");
    }
}

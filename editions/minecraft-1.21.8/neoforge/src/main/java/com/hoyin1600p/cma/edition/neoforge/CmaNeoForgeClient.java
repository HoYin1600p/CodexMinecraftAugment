package com.hoyin1600p.cma.edition.neoforge;

import com.hoyin1600p.cma.edition.CmaClientCore;
import com.hoyin1600p.cma.edition.EditionPlatform;
import com.hoyin1600p.cma.edition.neoforge.mixin.CreativeModeInventoryScreenAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.TooltipFlag;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.ClientTooltipFlag;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;


import net.neoforged.neoforge.client.gui.CreativeTabsScreenPage;
import net.neoforged.neoforge.client.extensions.IKeyMappingExtension;
import net.neoforged.neoforge.common.NeoForge;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Mod(value = "cma", dist = Dist.CLIENT)
public final class CmaNeoForgeClient implements EditionPlatform {
    private boolean started;
    public CmaNeoForgeClient() {
        CmaClientCore core = new CmaClientCore(this);
        com.hoyin1600p.cma.edition.client.ClientLifecycle.attach(core);
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> {
            if (!started) { started = true; core.onClientStarted(); }
            core.onClientTick(Minecraft.getInstance());
        });
        NeoForge.EVENT_BUS.addListener((ClientChatReceivedEvent event) -> {
            if (event instanceof ClientChatReceivedEvent.System system) {
                core.onGameMessage(event.getMessage(), system.isOverlay());
            } else {
                core.onChatMessage(event.getMessage());
            }
        });
        NeoForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) -> core.registerCommands(
                event.getDispatcher(),
                Commands::literal,
                (source, message) -> source.sendSuccess(() -> message, false),
                CommandSourceStack::sendFailure));
    }

    @Override
    public String loader() {
        return "neoforge";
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
        return ((IKeyMappingExtension) mapping).getKeyModifier().name().toLowerCase(Locale.ROOT);
    }

    @Override
    public String keyConflictContext(KeyMapping mapping) {
        return ((IKeyMappingExtension) mapping).getKeyConflictContext().getClass().getName();
    }

    @Override
    public boolean mayFly(Player player) {
        return player.mayFly();
    }

    @Override
    public TooltipFlag tooltipFlag(boolean advanced) {
        return ClientTooltipFlag.of(advanced ? TooltipFlag.Default.ADVANCED : TooltipFlag.Default.NORMAL);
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

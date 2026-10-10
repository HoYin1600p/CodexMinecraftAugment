package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.edition.screens.LanServerEntryBridge;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.server.LanServer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(ServerSelectionList.NetworkServerEntry.class)
public abstract class LanServerEntryMixin implements LanServerEntryBridge {
    @Shadow @Final protected LanServer serverData;
    @Override public String cma$motd() { return serverData.getMotd(); }
    @Override public String cma$address() { return serverData.getAddress(); }
}

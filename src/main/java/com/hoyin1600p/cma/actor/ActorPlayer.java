package com.hoyin1600p.cma.actor;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * A scripted player on the integrated server. The level ticks it like any player; because no client sends movement
 * packets, it then runs its own controller and physics step ({@code doTick}) every tick.
 */
public final class ActorPlayer extends ServerPlayer {
    private final ActorController controller = new ActorController();

    ActorPlayer(MinecraftServer server, ServerLevel level, GameProfile profile) {
        super(server, level, profile);
    }

    ActorController controller() {
        return controller;
    }

    @Override
    public void tick() {
        super.tick();
        controller.apply(this);
        doTick();
    }
}

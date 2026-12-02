package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.actor.ActorPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerList.class)
abstract class PlayerListActorMixin {
    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void cma$skipActorPlayerData(ServerPlayer player, CallbackInfo callback) {
        if (player instanceof ActorPlayer) {
            callback.cancel();
        }
    }

    /**
     * Vanilla keeps a mount ridden by one leaving player inside that player's data, which actors never save; every
     * removal path (logout, kick, the integrated server's halt) dismounts the actor first so the mount stays in the
     * world.
     */
    @Inject(method = "remove", at = @At("HEAD"))
    private void cma$dismountLeavingActor(ServerPlayer player, CallbackInfo callback) {
        if (player instanceof ActorPlayer) {
            player.stopRiding();
        }
    }
}

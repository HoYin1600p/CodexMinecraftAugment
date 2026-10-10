package com.hoyin1600p.cma.edition.actions;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.HitResult;

/**
 * The block or entity the game targets for the current view, computed the way the crosshair is every frame
 * ({@code LocalPlayer.raycastHitResult}), so entities in the way and mods that retarget the crosshair count.
 * A plain {@code player.pick} ignores both.
 */
final class GameTarget {
    private GameTarget() {
    }

    static HitResult current(Minecraft minecraft, LocalPlayer player) {
        Entity cameraEntity = minecraft.getCameraEntity() == null ? player : minecraft.getCameraEntity();
        return player.raycastHitResult(1.0F, cameraEntity);
    }
}

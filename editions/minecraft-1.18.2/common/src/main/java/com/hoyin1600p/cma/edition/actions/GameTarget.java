package com.hoyin1600p.cma.edition.actions;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.HitResult;

/**
 * The block or entity the game targets for the current view, computed the way the crosshair is every frame
 * ({@code GameRenderer.pick and Minecraft.hitResult}), so entities in the way and mods that retarget the crosshair count.
 * A plain {@code player.pick} ignores both.
 */
final class GameTarget {
    private GameTarget() {
    }

    static HitResult current(Minecraft minecraft, LocalPlayer player) {
        minecraft.gameRenderer.pick(1.0F);
        return minecraft.hitResult;
    }
}

package com.hoyin1600p.cma.edition.state;

import com.hoyin1600p.cma.edition.mixin.screens.DisconnectedScreenAccessor;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;

/**
 * Minecraft 1.18.2 player and level readings whose names differ between editions (dimension location, world bottom,
 * ground flag, fall distance, effect ids, disconnect reason). {@link PlayerSafety} and {@link IncidentSampler} read
 * the client only through this class.
 */
public final class PlayerCompat {
    private PlayerCompat() {
    }

    public static String dimensionId(Level level) {
        return level.dimension().location().toString();
    }

    public static int minBuildHeight(LevelHeightAccessor level) {
        return level.getMinBuildHeight();
    }

    public static boolean onGround(Entity entity) {
        return entity.isOnGround();
    }

    public static double fallDistance(Entity entity) {
        return entity.fallDistance;
    }

    public static String effectId(MobEffectInstance instance) {
        ResourceLocation id = Registry.MOB_EFFECT.getKey(instance.getEffect());
        return id == null ? "unknown" : id.toString();
    }

    public static Component disconnectReason(DisconnectedScreen screen) {
        return ((DisconnectedScreenAccessor) screen).cma$reason();
    }
}

package com.hoyin1600p.cma.state;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Whether the local player is safe where they are: on the ground, falling, flying, what is below them, effects. */
public final class PlayerSafety {
    // how far down the floor is looked for; more open air than this counts as a long drop
    public static final int FLOOR_SEARCH_BLOCKS = 64;

    private PlayerSafety() {
    }

    public static Map<String, Object> describe(ClientLevel level, LocalPlayer player) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("onGround", player.isOnGround());
        value.put("fallDistance", player.fallDistance);
        value.put("velocity", Map.of(
                "x", player.getDeltaMovement().x, "y", player.getDeltaMovement().y, "z", player.getDeltaMovement().z));
        value.put("flying", player.getAbilities().flying);
        value.put("mayFly", player.getAbilities().mayfly);
        value.put("invulnerable", player.getAbilities().invulnerable);
        value.put("alive", player.isAlive() && !player.isDeadOrDying());
        value.putAll(floorBelow(level, player.blockPosition()));
        value.put("effects", effects(player));
        return value;
    }

    /**
     * Open (non-colliding) blocks between the feet and the first solid block below: {@code airBelow}, and
     * {@code overVoid} when nothing solid is found down to the bottom of the world.
     */
    public static Map<String, Object> floorBelow(ClientLevel level, BlockPos feet) {
        int minY = level.getMinBuildHeight();
        int open = 0;
        BlockPos.MutableBlockPos cursor = feet.mutable();
        while (open < FLOOR_SEARCH_BLOCKS && cursor.getY() > minY) {
            cursor.move(0, -1, 0);
            if (!level.isLoaded(cursor)) {
                return Map.of("airBelow", open, "floorKnown", false, "overVoid", false);
            }
            if (!level.getBlockState(cursor).getCollisionShape(level, cursor).isEmpty()) {
                return Map.of("airBelow", open, "floorKnown", true, "overVoid", false);
            }
            open++;
        }
        boolean overVoid = cursor.getY() <= minY;
        return Map.of("airBelow", open, "floorKnown", !overVoid, "overVoid", overVoid);
    }

    private static List<Map<String, Object>> effects(LocalPlayer player) {
        return player.getActiveEffects().stream().map(PlayerSafety::effect).toList();
    }

    private static Map<String, Object> effect(MobEffectInstance instance) {
        ResourceLocation id = ForgeRegistries.MOB_EFFECTS.getKey(instance.getEffect());
        return Map.of(
                "id", id == null ? "unknown" : id.toString(),
                "amplifier", instance.getAmplifier(),
                "durationTicks", instance.getDuration()
        );
    }
}

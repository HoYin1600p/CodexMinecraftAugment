package com.hoyin1600p.cma.edition.state;

import com.hoyin1600p.cma.control.SafeTeleportRules;
import com.hoyin1600p.cma.edition.EditionPlatform;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.effect.MobEffectInstance;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Whether the local player is safe where they are: on the ground, falling, flying, what is below them, effects. The
 * same fields as the Forge edition's {@code PlayerSafety}; version-specific reads go through {@link PlayerCompat}.
 */
public final class PlayerSafety {
    private PlayerSafety() {
    }

    public static Map<String, Object> describe(EditionPlatform platform, ClientLevel level, LocalPlayer player) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("onGround", PlayerCompat.onGround(player));
        value.put("fallDistance", PlayerCompat.fallDistance(player));
        value.put("velocity", Map.of(
                "x", player.getDeltaMovement().x, "y", player.getDeltaMovement().y, "z", player.getDeltaMovement().z));
        value.put("flying", player.getAbilities().flying);
        value.put("mayFly", platform.mayFly(player));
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
        int minY = PlayerCompat.minBuildHeight(level);
        int open = 0;
        BlockPos.MutableBlockPos cursor = feet.mutable();
        while (open < SafeTeleportRules.FLOOR_SEARCH_BLOCKS && cursor.getY() > minY) {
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
        return Map.of(
                "id", PlayerCompat.effectId(instance),
                "amplifier", instance.getAmplifier(),
                "durationTicks", instance.getDuration()
        );
    }
}

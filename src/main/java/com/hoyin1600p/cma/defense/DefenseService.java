package com.hoyin1600p.cma.defense;

import com.hoyin1600p.cma.control.InputController;
import com.hoyin1600p.cma.config.CmaConfig;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class DefenseService {
    private Config config;
    private String startedAt = "";
    private long ticks;
    private long lastAttackTick = Long.MIN_VALUE / 2;
    private long lastAbilityTick = Long.MIN_VALUE / 2;
    private Threat latestThreat;

    public synchronized Map<String, Object> start(Minecraft minecraft, InputController inputs, Config requested) {
        if (!CmaConfig.DEFENSE_ENABLED.get()) {
            throw new IllegalStateException("Survival defense is disabled in cma-client.toml");
        }
        if (minecraft.player == null || minecraft.level == null) {
            throw new IllegalStateException("A playable world is required to arm survival defense");
        }
        validate(requested);
        for (String key : requested.abilityKeys()) {
            KeyMapping mapping = inputs.find(key)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown ability key mapping: " + key));
            if (mapping.isUnbound()) {
                throw new IllegalArgumentException("Ability key mapping is unbound: " + key);
            }
        }
        config = requested;
        startedAt = Instant.now().toString();
        latestThreat = null;
        return status(minecraft);
    }

    public synchronized Map<String, Object> stop(Minecraft minecraft, InputController inputs, String reason) {
        if (minecraft.options != null) {
            inputs.set(minecraft.options.keyUse, false);
        }
        Map<String, Object> result = status(minecraft);
        result = new LinkedHashMap<>(result);
        result.put("stopReason", reason == null ? "" : reason);
        config = null;
        latestThreat = null;
        return result;
    }

    public synchronized void clientTick(Minecraft minecraft, InputController inputs) {
        ticks++;
        if (config == null) {
            return;
        }
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null || !player.isAlive()) {
            stop(minecraft, inputs, "player unavailable or dead");
            return;
        }
        if (minecraft.screen != null) {
            inputs.set(minecraft.options.keyUse, false);
            return;
        }

        LivingEntity threat = nearestThreat(minecraft, player, config.radius());
        latestThreat = threat == null ? null : Threat.from(player, threat);
        boolean shield = threat != null && config.useShield() && hasShield(player);
        inputs.set(minecraft.options.keyUse, shield);

        if (threat != null
                && player.getHealth() <= config.abilityHealthThreshold()
                && !config.abilityKeys().isEmpty()
                && ticks - lastAbilityTick >= config.abilityCooldownTicks()) {
            for (String key : config.abilityKeys()) {
                inputs.find(key).ifPresent(inputs::click);
            }
            lastAbilityTick = ticks;
        }

        if (threat != null && config.attack()
                && player.hasLineOfSight(threat)
                && player.distanceTo(threat) <= config.attackReach()
                && ticks - lastAttackTick >= config.attackCooldownTicks()) {
            aimAt(player, threat.getBoundingBox().getCenter());
            inputs.click(minecraft.options.keyAttack);
            lastAttackTick = ticks;
        }
    }

    public synchronized Map<String, Object> panic(Minecraft minecraft, InputController inputs) {
        if (config == null) {
            throw new IllegalStateException("Survival defense is not active");
        }
        for (String key : config.abilityKeys()) {
            inputs.find(key).ifPresent(inputs::click);
        }
        lastAbilityTick = ticks;
        if (minecraft.player != null && hasShield(minecraft.player)) {
            inputs.set(minecraft.options.keyUse, true);
        }
        Map<String, Object> result = status(minecraft);
        result = new LinkedHashMap<>(result);
        result.put("panicTriggered", true);
        return result;
    }

    public synchronized Map<String, Object> status(Minecraft minecraft) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("active", config != null);
        data.put("startedAt", startedAt);
        data.put("config", config == null ? Map.of() : config);
        data.put("threat", latestThreat == null ? Map.of() : latestThreat.data());
        if (minecraft.player != null) {
            data.put("health", minecraft.player.getHealth());
            data.put("food", minecraft.player.getFoodData().getFoodLevel());
        }
        return data;
    }

    public synchronized boolean isActive() {
        return config != null;
    }

    private static LivingEntity nearestThreat(Minecraft minecraft, LocalPlayer player, double radius) {
        double radiusSquared = radius * radius;
        LivingEntity nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || living == player
                    || !living.isAlive() || !(living instanceof Enemy)) {
                continue;
            }
            double distance = living.distanceToSqr(player);
            if (distance <= radiusSquared && distance < nearestDistance) {
                nearest = living;
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    private static boolean hasShield(LocalPlayer player) {
        return player.getItemInHand(InteractionHand.MAIN_HAND).getItem() instanceof ShieldItem
                || player.getItemInHand(InteractionHand.OFF_HAND).getItem() instanceof ShieldItem;
    }

    private static void aimAt(LocalPlayer player, Vec3 target) {
        Vec3 delta = target.subtract(player.getEyePosition());
        double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        float yaw = (float) (Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90.0D);
        float pitch = (float) -Math.toDegrees(Math.atan2(delta.y, horizontal));
        pitch = Math.max(-90.0F, Math.min(90.0F, pitch));
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.setYHeadRot(yaw);
        player.yRotO = yaw;
        player.xRotO = pitch;
        player.yHeadRotO = yaw;
    }

    private static void validate(Config value) {
        if (value.radius() < 1.0D || value.radius() > 32.0D) {
            throw new IllegalArgumentException("Defense radius must be between 1 and 32 blocks");
        }
        if (value.attackReach() < 1.0D || value.attackReach() > 6.0D) {
            throw new IllegalArgumentException("Defense attack reach must be between 1 and 6 blocks");
        }
        if (value.abilityHealthThreshold() < 0.0D || value.abilityHealthThreshold() > 40.0D) {
            throw new IllegalArgumentException("Ability health threshold must be between 0 and 40");
        }
        if (value.attackCooldownTicks() < 1 || value.attackCooldownTicks() > 200
                || value.abilityCooldownTicks() < 1 || value.abilityCooldownTicks() > 72000) {
            throw new IllegalArgumentException("Defense cooldown is outside the allowed range");
        }
        if (value.abilityKeys().size() > 8) {
            throw new IllegalArgumentException("Defense accepts at most eight ability key mappings");
        }
    }

    public record Config(
            double radius,
            boolean attack,
            boolean useShield,
            double attackReach,
            int attackCooldownTicks,
            double abilityHealthThreshold,
            int abilityCooldownTicks,
            List<String> abilityKeys
    ) {
        public Config {
            abilityKeys = abilityKeys == null ? List.of() : List.copyOf(new ArrayList<>(abilityKeys));
        }
    }

    private record Threat(String id, String uuid, String name, double distance, float health) {
        private static Threat from(LocalPlayer player, LivingEntity entity) {
            var key = ForgeRegistries.ENTITIES.getKey(entity.getType());
            return new Threat(
                    key == null ? "unknown" : key.toString(),
                    entity.getUUID().toString(),
                    entity.getDisplayName().getString(),
                    player.distanceTo(entity),
                    entity.getHealth()
            );
        }

        private Map<String, Object> data() {
            return Map.of("id", id, "uuid", uuid, "name", name, "distance", distance, "health", health);
        }
    }
}

package com.hoyin1600p.cma.edition.observation;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Copies the current crosshair result on the client thread, without refreshing the pick. */
final class CrosshairObservation {
    private CrosshairObservation() {
    }

    static Map<String, Object> inspect(Minecraft minecraft) {
        var player = minecraft.player;
        var level = minecraft.level;
        var hit = minecraft.hitResult;
        if (player == null || level == null || minecraft.gameMode == null || hit == null) {
            return Map.of("type", "unavailable");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", hit.getType().name().toLowerCase(Locale.ROOT));
        data.put("distance", player.getEyePosition().distanceTo(hit.getLocation()));
        data.put("location", vector(hit.getLocation()));
        if (hit instanceof BlockHitResult blockHit) {
            var pos = blockHit.getBlockPos();
            BlockState state = level.getBlockState(pos);
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("id", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
            block.put("x", pos.getX()); block.put("y", pos.getY()); block.put("z", pos.getZ());
            Map<String, String> properties = new TreeMap<>();
            for (Property<?> property : state.getProperties()) properties.put(property.getName(), propertyValue(state, property));
            block.put("properties", properties);
            block.put("distance", player.position().distanceTo(Vec3.atCenterOf(pos)));
            var shape = state.getShape(level, pos);
            Vec3 target = Vec3.atCenterOf(pos);
            if (!shape.isEmpty()) {
                var bounds = shape.bounds();
                target = new Vec3(pos.getX() + (bounds.minX + bounds.maxX) * 0.5,
                        pos.getY() + (bounds.minY + bounds.maxY) * 0.5, pos.getZ() + (bounds.minZ + bounds.maxZ) * 0.5);
            }
            var visibleHit = level.clip(new ClipContext(player.getEyePosition(), target,
                    ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
            block.put("visible", visibleHit.getType() != net.minecraft.world.phys.HitResult.Type.MISS
                    && visibleHit.getBlockPos().equals(pos));
            var blockEntity = level.getBlockEntity(pos);
            if (blockEntity != null) block.put("blockEntity", Map.of("id",
                    BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType()).toString()));
            var fluid = state.getFluidState();
            if (!fluid.isEmpty()) block.put("fluid", Map.of("id", BuiltInRegistries.FLUID.getKey(fluid.getType()).toString(),
                    "source", fluid.isSource(), "amount", fluid.getAmount()));
            data.put("block", Map.copyOf(block));
            data.put("face", blockHit.getDirection().getSerializedName());
            data.put("inside", blockHit.isInside());
        } else if (hit instanceof EntityHitResult entityHit) {
            Entity entity = entityHit.getEntity();
            Map<String, Object> description = new LinkedHashMap<>();
            description.put("id", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
            description.put("uuid", entity.getUUID().toString()); description.put("entityId", entity.getId());
            description.put("name", entity.getDisplayName().getString());
            description.put("x", entity.getX()); description.put("y", entity.getY()); description.put("z", entity.getZ());
            description.put("distance", player.distanceTo(entity)); description.put("alive", entity.isAlive());
            description.put("visible", player.hasLineOfSight(entity));
            var bounds = entity.getBoundingBox();
            description.put("bounds", Map.of("minX", bounds.minX, "minY", bounds.minY, "minZ", bounds.minZ,
                    "maxX", bounds.maxX, "maxY", bounds.maxY, "maxZ", bounds.maxZ));
            if (entity instanceof LivingEntity living) {
                description.put("health", living.getHealth()); description.put("maxHealth", living.getMaxHealth());
            }
            data.put("entity", Map.copyOf(description));
        }
        return Map.copyOf(data);
    }

    private static Map<String, Double> vector(Vec3 value) {
        return Map.of("x", value.x, "y", value.y, "z", value.z);
    }

    private static <T extends Comparable<T>> String propertyValue(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }
}

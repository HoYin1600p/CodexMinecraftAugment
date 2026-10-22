package com.hoyin1600p.cma.edition.world;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Forge-compatible descriptions for world interactions. Reads only loaded client data. */
public final class WorldInspection {
    private WorldInspection() {
    }

    public static Map<String, Object> vector(Vec3 vector) {
        return Map.of("x", vector.x, "y", vector.y, "z", vector.z);
    }

    public static Map<String, Object> position(BlockPos pos) {
        return Map.of("x", pos.getX(), "y", pos.getY(), "z", pos.getZ());
    }

    public static Optional<Entity> findEntity(ClientLevel level, UUID uuid) {
        for (Entity entity : level.entitiesForRendering()) {
            if (entity.getUUID().equals(uuid)) {
                return Optional.of(entity);
            }
        }
        return Optional.empty();
    }

    public static String entityId(Entity entity) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
    }

    public static Map<String, Object> entity(LocalPlayer player, Entity entity) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", entityId(entity));
        data.put("uuid", entity.getUUID().toString());
        data.put("entityId", entity.getId());
        data.put("name", entity.getDisplayName().getString());
        data.putAll(vector(entity.position()));
        data.put("distance", player.distanceTo(entity));
        data.put("alive", entity.isAlive());
        data.put("visible", player.hasLineOfSight(entity));
        var bounds = entity.getBoundingBox();
        data.put("bounds", Map.of("minX", bounds.minX, "minY", bounds.minY, "minZ", bounds.minZ,
                "maxX", bounds.maxX, "maxY", bounds.maxY, "maxZ", bounds.maxZ));
        if (entity instanceof LivingEntity living) {
            data.put("health", living.getHealth());
            data.put("maxHealth", living.getMaxHealth());
        }
        return data;
    }

    public static Map<String, Object> block(ClientLevel level, BlockPos pos, LocalPlayer player) {
        Map<String, Object> data = new LinkedHashMap<>(position(pos));
        if (!level.isLoaded(pos)) {
            data.put("loaded", false);
            return data;
        }
        BlockState state = level.getBlockState(pos);
        data.put("id", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        Map<String, String> properties = new java.util.TreeMap<>();
        for (Property<?> property : state.getProperties()) {
            properties.put(property.getName(), propertyValue(state, property));
        }
        data.put("properties", properties);
        data.put("distance", player.position().distanceTo(Vec3.atCenterOf(pos)));
        var shape = state.getShape(level, pos);
        Vec3 target = shape.isEmpty() ? Vec3.atCenterOf(pos) : shape.bounds().move(pos).getCenter();
        HitResult ray = level.clip(new ClipContext(player.getEyePosition(), target,
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        data.put("visible", ray.getType() == HitResult.Type.BLOCK
                && ray instanceof BlockHitResult blockHit && blockHit.getBlockPos().equals(pos));
        var blockEntity = level.getBlockEntity(pos);
        if (blockEntity != null) {
            data.put("blockEntity", Map.of("id", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType()).toString()));
        }
        var fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            data.put("fluid", Map.of("id", BuiltInRegistries.FLUID.getKey(fluid.getType()).toString(),
                    "source", fluid.isSource(), "amount", fluid.getAmount()));
        }
        return data;
    }

    public static Map<String, Object> crosshair(Minecraft minecraft, HitResult hit) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (hit == null || minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
            data.put("type", "unavailable");
            return data;
        }
        data.put("type", hit.getType().name().toLowerCase(Locale.ROOT));
        data.put("distance", minecraft.player.getEyePosition().distanceTo(hit.getLocation()));
        data.put("location", vector(hit.getLocation()));
        if (hit instanceof BlockHitResult blockHit) {
            data.put("block", block(minecraft.level, blockHit.getBlockPos(), minecraft.player));
            data.put("face", blockHit.getDirection().getSerializedName());
            data.put("inside", blockHit.isInside());
        } else if (hit instanceof EntityHitResult entityHit) {
            data.put("entity", entity(minecraft.player, entityHit.getEntity()));
        }
        return data;
    }

    private static <T extends Comparable<T>> String propertyValue(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }
}

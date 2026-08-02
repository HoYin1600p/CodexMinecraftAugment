package com.hoyin1600p.cma.world;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;

public final class WorldInspector {
    private WorldInspector() {
    }

    public static Map<String, Object> crosshair(Minecraft minecraft, boolean refresh) {
        Map<String, Object> data = new LinkedHashMap<>();
        LocalPlayer player = minecraft.player;
        ClientLevel level = minecraft.level;
        if (player == null || level == null || minecraft.gameMode == null) {
            data.put("type", "unavailable");
            return data;
        }
        if (refresh) {
            minecraft.gameRenderer.pick(1.0F);
        }

        HitResult hit = minecraft.hitResult;
        if (hit == null) {
            data.put("type", "unavailable");
            return data;
        }

        data.put("type", hit.getType().name().toLowerCase());
        data.put("distance", player.getEyePosition().distanceTo(hit.getLocation()));
        data.put("location", vectorData(hit.getLocation()));
        if (hit instanceof BlockHitResult blockHit) {
            BlockPos pos = blockHit.getBlockPos();
            BlockState state = level.getBlockState(pos);
            data.put("block", blockData(level, pos, state, player));
            data.put("face", blockHit.getDirection().getName());
            data.put("inside", blockHit.isInside());
        } else if (hit instanceof EntityHitResult entityHit) {
            data.put("entity", entityData(player, entityHit.getEntity()));
        }
        return data;
    }

    public static Map<String, Object> blockData(
            ClientLevel level,
            BlockPos pos,
            BlockState state,
            LocalPlayer player
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(state.getBlock());
        data.put("id", id == null ? "unknown" : id.toString());
        data.put("x", pos.getX());
        data.put("y", pos.getY());
        data.put("z", pos.getZ());
        data.put("properties", stateProperties(state));
        data.put("distance", player.position().distanceTo(Vec3.atCenterOf(pos)));
        data.put("visible", isBlockVisible(level, player, pos, targetPoint(level, pos, state)));
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity != null) {
            ResourceLocation blockEntityId = ForgeRegistries.BLOCK_ENTITIES.getKey(blockEntity.getType());
            data.put("blockEntity", Map.of("id", blockEntityId == null ? "unknown" : blockEntityId.toString()));
        }
        if (!state.getFluidState().isEmpty()) {
            ResourceLocation fluidId = ForgeRegistries.FLUIDS.getKey(state.getFluidState().getType());
            data.put("fluid", Map.of(
                    "id", fluidId == null ? "unknown" : fluidId.toString(),
                    "source", state.getFluidState().isSource(),
                    "amount", state.getFluidState().getAmount()
            ));
        }
        return data;
    }

    public static Map<String, Object> entityData(LocalPlayer player, Entity entity) {
        Map<String, Object> data = new LinkedHashMap<>();
        ResourceLocation id = ForgeRegistries.ENTITIES.getKey(entity.getType());
        data.put("id", id == null ? "unknown" : id.toString());
        data.put("uuid", entity.getUUID().toString());
        data.put("entityId", entity.getId());
        data.put("name", entity.getDisplayName().getString());
        data.put("x", entity.getX());
        data.put("y", entity.getY());
        data.put("z", entity.getZ());
        data.put("distance", player.distanceTo(entity));
        data.put("alive", entity.isAlive());
        data.put("visible", player.hasLineOfSight(entity));
        var bounds = entity.getBoundingBox();
        data.put("bounds", Map.of(
                "minX", bounds.minX,
                "minY", bounds.minY,
                "minZ", bounds.minZ,
                "maxX", bounds.maxX,
                "maxY", bounds.maxY,
                "maxZ", bounds.maxZ
        ));
        if (entity instanceof LivingEntity living) {
            data.put("health", living.getHealth());
            data.put("maxHealth", living.getMaxHealth());
        }
        return data;
    }

    public static List<Map<String, Object>> entities(
            Minecraft minecraft,
            String selector,
            double radius,
            int limit
    ) {
        LocalPlayer player = requirePlayer(minecraft);
        ClientLevel level = requireLevel(minecraft);
        ResourceLocation requested = parseSelector(selector);
        double radiusSquared = radius * radius;
        List<Entity> matches = new ArrayList<>();
        for (Entity entity : level.entitiesForRendering()) {
            if (entity == player || entity.distanceToSqr(player) > radiusSquared) {
                continue;
            }
            ResourceLocation id = ForgeRegistries.ENTITIES.getKey(entity.getType());
            if (requested != null && !requested.equals(id)) {
                continue;
            }
            matches.add(entity);
        }
        matches.sort(Comparator.comparingDouble(player::distanceToSqr));

        List<Map<String, Object>> result = new ArrayList<>();
        for (int index = 0; index < Math.min(limit, matches.size()); index++) {
            result.add(entityData(player, matches.get(index)));
        }
        return result;
    }

    public static Optional<Entity> findEntity(ClientLevel level, UUID uuid) {
        for (Entity entity : level.entitiesForRendering()) {
            if (entity.getUUID().equals(uuid)) {
                return Optional.of(entity);
            }
        }
        return Optional.empty();
    }

    public static Optional<BlockPos> nearestBlock(Minecraft minecraft, String selector, int radius) {
        LocalPlayer player = requirePlayer(minecraft);
        ClientLevel level = requireLevel(minecraft);
        BlockPos origin = player.blockPosition();
        BlockPos nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if ((long) dx * dx + (long) dy * dy + (long) dz * dz > (long) radius * radius) {
                        continue;
                    }
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (level.isOutsideBuildHeight(pos)
                            || !level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
                            || !matchesSelector(level.getBlockState(pos), selector)) {
                        continue;
                    }
                    double distance = player.position().distanceToSqr(Vec3.atCenterOf(pos));
                    if (distance < nearestDistance) {
                        nearestDistance = distance;
                        nearest = pos.immutable();
                    }
                }
            }
        }
        return Optional.ofNullable(nearest);
    }

    public static Optional<BlockPos> nearestSupportedBlock(
            Minecraft minecraft,
            String selector,
            int radius,
            int maximumVerticalDelta
    ) {
        LocalPlayer player = requirePlayer(minecraft);
        ClientLevel level = requireLevel(minecraft);
        BlockPos origin = player.blockPosition();
        BlockPos nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        int verticalRadius = Math.min(radius, Math.max(0, maximumVerticalDelta));
        for (int dy = -verticalRadius; dy <= verticalRadius; dy++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if ((long) dx * dx + (long) dy * dy + (long) dz * dz > (long) radius * radius) {
                        continue;
                    }
                    BlockPos pos = origin.offset(dx, dy, dz);
                    BlockPos supportPos = pos.below();
                    if (level.isOutsideBuildHeight(pos)
                            || !level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
                            || !matchesSelector(level.getBlockState(pos), selector)
                            || matchesSelector(level.getBlockState(supportPos), selector)
                            || !level.getBlockState(supportPos).isFaceSturdy(level, supportPos, Direction.UP)) {
                        continue;
                    }
                    double distance = player.position().distanceToSqr(Vec3.atCenterOf(pos));
                    if (distance < nearestDistance) {
                        nearestDistance = distance;
                        nearest = pos.immutable();
                    }
                }
            }
        }
        return Optional.ofNullable(nearest);
    }

    public static List<BlockPos> connectedBlocks(
            ClientLevel level,
            BlockPos start,
            String selector,
            int maximumBlocks,
            int maximumDistance
    ) {
        if (!matchesSelector(level.getBlockState(start), selector)) {
            return List.of();
        }
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> visited = new HashSet<>();
        List<BlockPos> result = new ArrayList<>();
        queue.add(start.immutable());
        visited.add(start.immutable());
        while (!queue.isEmpty() && result.size() < maximumBlocks) {
            BlockPos current = queue.removeFirst();
            if (!matchesSelector(level.getBlockState(current), selector)) {
                continue;
            }
            result.add(current);
            for (Direction direction : Direction.values()) {
                BlockPos next = current.relative(direction).immutable();
                if (Math.abs(next.getX() - start.getX()) > maximumDistance
                        || Math.abs(next.getY() - start.getY()) > maximumDistance
                        || Math.abs(next.getZ() - start.getZ()) > maximumDistance
                        || !visited.add(next)) {
                    continue;
                }
                queue.addLast(next);
            }
        }
        result.sort(Comparator.comparingInt((BlockPos pos) -> pos.getY())
                .thenComparingInt(BlockPos::getX)
                .thenComparingInt(BlockPos::getZ));
        return List.copyOf(result);
    }

    public static boolean matchesSelector(BlockState state, String selector) {
        if (selector == null || selector.isBlank() || selector.equals("*")) {
            return !state.isAir();
        }
        if (selector.startsWith("#")) {
            ResourceLocation id = ResourceLocation.parse(selector.substring(1));
            return state.is(TagKey.create(Registry.BLOCK_REGISTRY, id));
        }
        ResourceLocation id = ResourceLocation.parse(selector);
        return id.equals(ForgeRegistries.BLOCKS.getKey(state.getBlock()));
    }

    public static Vec3 targetPoint(ClientLevel level, BlockPos pos, BlockState state) {
        VoxelShape shape = state.getShape(level, pos);
        if (shape.isEmpty()) {
            return Vec3.atCenterOf(pos);
        }
        var bounds = shape.bounds();
        return new Vec3(
                pos.getX() + (bounds.minX + bounds.maxX) * 0.5D,
                pos.getY() + (bounds.minY + bounds.maxY) * 0.5D,
                pos.getZ() + (bounds.minZ + bounds.maxZ) * 0.5D
        );
    }

    public static ResourceLocation parseSelector(String selector) {
        if (selector == null || selector.isBlank() || selector.equals("*")) {
            return null;
        }
        return ResourceLocation.parse(selector);
    }

    public static Map<String, String> stateProperties(BlockState state) {
        Map<String, String> properties = new LinkedHashMap<>();
        state.getValues().entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().getName()))
                .forEach(entry -> properties.put(entry.getKey().getName(), propertyValue(entry.getKey(), entry.getValue())));
        return properties;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static String propertyValue(Property property, Comparable value) {
        return property.getName(value);
    }

    public static boolean isBlockVisible(ClientLevel level, LocalPlayer player, BlockPos pos, Vec3 target) {
        return firstBlockingBlock(level, player, target).filter(pos::equals).isPresent();
    }

    public static Optional<BlockPos> firstBlockingBlock(ClientLevel level, LocalPlayer player, Vec3 target) {
        HitResult hit = level.clip(new net.minecraft.world.level.ClipContext(
                player.getEyePosition(),
                target,
                net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                player
        ));
        if (hit instanceof BlockHitResult blockHit) {
            return Optional.of(blockHit.getBlockPos());
        }
        return Optional.empty();
    }

    private static Map<String, Object> vectorData(Vec3 vector) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("x", vector.x);
        data.put("y", vector.y);
        data.put("z", vector.z);
        return data;
    }

    private static LocalPlayer requirePlayer(Minecraft minecraft) {
        if (minecraft.player == null) {
            throw new IllegalStateException("No client player is loaded");
        }
        return minecraft.player;
    }

    private static ClientLevel requireLevel(Minecraft minecraft) {
        if (minecraft.level == null) {
            throw new IllegalStateException("No client world is loaded");
        }
        return minecraft.level;
    }
}

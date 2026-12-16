package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.edition.world.BoundedCluster;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;

/**
 * Shared Minecraft 1.18.2–26.x raycast, reach, corridor-leaf, trunk-search and drop-count helpers
 * for {@link TreeHarvestAction}. Uses only version-stable Mojang APIs.
 */
public final class HarvestGeometry {
    public static final double REACH = 4.75D;
    public static final int MAIN_INVENTORY_SLOTS = 36;
    static final int MAX_CLUSTER_DISTANCE = 16;

    private HarvestGeometry() {
    }

    static Vec3 targetPoint(ClientLevel level, BlockPos pos, BlockState state) {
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

    static Optional<BlockPos> firstBlockingBlock(ClientLevel level, LocalPlayer player, Vec3 target) {
        HitResult hit = level.clip(new ClipContext(
                player.getEyePosition(),
                target,
                ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE,
                player
        ));
        if (hit.getType() == HitResult.Type.BLOCK && hit instanceof BlockHitResult blockHit) {
            return Optional.of(blockHit.getBlockPos());
        }
        return Optional.empty();
    }

    static boolean isBlockVisible(ClientLevel level, LocalPlayer player, BlockPos pos, Vec3 target) {
        return firstBlockingBlock(level, player, target).filter(pos::equals).isPresent();
    }

    static boolean isWithinReach(LocalPlayer player, Vec3 target) {
        return player.getEyePosition().distanceTo(target) <= REACH;
    }

    static BlockPos visibleLeafInCorridor(ClientLevel level, LocalPlayer player, BlockPos target) {
        BlockPos playerPos = player.blockPosition();
        int minX = Math.min(playerPos.getX(), target.getX()) - 1;
        int maxX = Math.max(playerPos.getX(), target.getX()) + 1;
        int minY = Math.min(playerPos.getY(), target.getY()) + 1;
        int maxY = Math.max(playerPos.getY(), target.getY()) + 2;
        int minZ = Math.min(playerPos.getZ(), target.getZ()) - 1;
        int maxZ = Math.max(playerPos.getZ(), target.getZ()) + 1;
        BlockPos nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (!state.is(BlockTags.LEAVES)) {
                        continue;
                    }
                    Vec3 point = targetPoint(level, pos, state);
                    double distance = player.getEyePosition().distanceToSqr(point);
                    if (distance > REACH * REACH
                            || distance >= nearestDistance
                            || !isBlockVisible(level, player, pos, point)) {
                        continue;
                    }
                    nearest = pos;
                    nearestDistance = distance;
                }
            }
        }
        return nearest;
    }

    static Optional<BlockPos> nearestSupportedLog(
            ClientLevel level,
            LocalPlayer player,
            int radius,
            int maximumVerticalDelta
    ) {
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
                    if (!level.isLoaded(pos) || !level.isLoaded(supportPos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    BlockState supportState = level.getBlockState(supportPos);
                    if (!state.is(BlockTags.LOGS)
                            || supportState.is(BlockTags.LOGS)
                            || !supportState.isFaceSturdy(level, supportPos, Direction.UP)) {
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

    static List<BlockPos> connectedLogs(ClientLevel level, BlockPos start, int maximumLogs) {
        List<BlockPos> positions = new ArrayList<>(BoundedCluster.collect(
                start.immutable(),
                maximumLogs,
                pos -> Math.abs((long) pos.getX() - start.getX()) <= MAX_CLUSTER_DISTANCE
                        && Math.abs((long) pos.getY() - start.getY()) <= MAX_CLUSTER_DISTANCE
                        && Math.abs((long) pos.getZ() - start.getZ()) <= MAX_CLUSTER_DISTANCE
                        && level.isLoaded(pos),
                pos -> level.getBlockState(pos).is(BlockTags.LOGS),
                pos -> {
                    List<BlockPos> neighbors = new ArrayList<>(6);
                    for (Direction direction : Direction.values()) {
                        neighbors.add(pos.relative(direction).immutable());
                    }
                    return neighbors;
                }
        ));
        positions.sort(Comparator.comparingInt((BlockPos pos) -> pos.getY())
                .thenComparingInt(pos -> pos.getX())
                .thenComparingInt(pos -> pos.getZ()));
        return List.copyOf(positions);
    }

    static BlockPos nearestLogDrop(ClientLevel level, LocalPlayer player, BlockPos treeBase) {
        ItemEntity nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        Vec3 baseCenter = Vec3.atCenterOf(treeBase);
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof ItemEntity itemEntity)
                    || !itemEntity.isAlive()
                    || !isLogStack(itemEntity.getItem())
                    || itemEntity.distanceToSqr(baseCenter) > 64.0D) {
                continue;
            }
            double distance = player.distanceToSqr(itemEntity);
            if (distance < nearestDistance) {
                nearest = itemEntity;
                nearestDistance = distance;
            }
        }
        return nearest == null ? null : floorBlockPos(nearest.getX(), nearest.getY(), nearest.getZ());
    }

    static BlockPos floorBlockPos(double x, double y, double z) {
        return new BlockPos(Mth.floor(x), Mth.floor(y), Mth.floor(z));
    }

    static boolean isLogStack(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.is(ItemTags.LOGS);
    }

    static int countMainInventoryLogs(LocalPlayer player) {
        var inventory = player.getInventory();
        return countMainSlots(
                inventory.getContainerSize(),
                slot -> isLogStack(inventory.getItem(slot)),
                slot -> inventory.getItem(slot).getCount()
        );
    }

    /** Pure slot-bounded counter so unit tests can verify the 36-slot main-inventory cap without MC bootstrap. */
    public static int countMainSlots(int containerSize, IntPredicate isLogSlot, IntUnaryOperator slotCount) {
        int limit = Math.min(MAIN_INVENTORY_SLOTS, Math.max(0, containerSize));
        int total = 0;
        for (int slot = 0; slot < limit; slot++) {
            if (isLogSlot.test(slot)) {
                total += Math.max(0, slotCount.applyAsInt(slot));
            }
        }
        return total;
    }
}

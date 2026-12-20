package com.hoyin1600p.cma.world;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.baritone.BaritoneActions;
import com.hoyin1600p.cma.baritone.BaritoneIntegration;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.control.ControlContext;
import com.hoyin1600p.cma.observation.GuiProbe;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.UUID;

public final class WorldActions {
    private static final double WALK_TOLERANCE = 0.12D;
    private static final double MOVEMENT_EPSILON_SQUARED = 0.000025D;
    private static final double FACE_INSET = 0.02D;

    private WorldActions() {
    }

    public static ControlAction saveCheckpoint(CheckpointStore store, String name) {
        return immediate("world.checkpoint.save", "Save checkpoint " + name, context -> {
            CheckpointStore.Checkpoint checkpoint = store.save(name, requirePlayer(context.minecraft()));
            return ActionOutcome.success("Saved checkpoint " + checkpoint.name(), checkpoint.data());
        });
    }

    public static ControlAction listCheckpoints(CheckpointStore store) {
        return immediate("world.checkpoint.list", "List checkpoints", context -> {
            List<Map<String, Object>> checkpoints = store.list().stream()
                    .map(CheckpointStore.Checkpoint::data)
                    .toList();
            return ActionOutcome.success(
                    "Found " + checkpoints.size() + " checkpoint(s)",
                    Map.of("count", checkpoints.size(), "checkpoints", checkpoints)
            );
        });
    }

    public static ControlAction deleteCheckpoint(CheckpointStore store, String name) {
        return immediate("world.checkpoint.delete", "Delete checkpoint " + name, context -> store.remove(name)
                .map(checkpoint -> ActionOutcome.success("Deleted checkpoint " + checkpoint.name(), checkpoint.data()))
                .orElseGet(() -> ActionOutcome.failure("Unknown checkpoint: " + name)));
    }

    public static ControlAction clearCheckpoints(CheckpointStore store) {
        return immediate("world.checkpoint.clear", "Clear checkpoints", context -> {
            int count = store.clear();
            return ActionOutcome.success("Cleared " + count + " checkpoint(s)", Map.of("cleared", count));
        });
    }

    public static ControlAction returnToCheckpoint(
            CheckpointStore store,
            BaritoneIntegration integration,
            String name,
            int radius
    ) {
        return new DescribedAction(
                "world.checkpoint.return",
                "Return to checkpoint " + name + " within " + radius + " block(s)",
                context -> {
                    CheckpointStore.Checkpoint checkpoint = store.get(name)
                            .orElseThrow(() -> new IllegalArgumentException("Unknown checkpoint: " + name));
                    LocalPlayer player = requirePlayer(context.minecraft());
                    String currentDimension = player.level.dimension().location().toString();
                    if (!checkpoint.dimension().equals(currentDimension)) {
                        throw new IllegalStateException(
                                "Checkpoint is in " + checkpoint.dimension() + ", current dimension is " + currentDimension
                        );
                    }

                    BlockPos target = new BlockPos(checkpoint.x(), checkpoint.y(), checkpoint.z());
                    ControlAction navigate = BaritoneActions.navigateTo(integration, target, radius);
                    ActionExecution navigation = navigate.start(context);
                    return new ActionExecution() {
                        @Override
                        public ActionOutcome tick(ControlContext tickContext) throws Exception {
                            ActionOutcome outcome = navigation.tick(tickContext);
                            if (outcome == null) {
                                return null;
                            }
                            if (!outcome.success()) {
                                return outcome;
                            }
                            LocalPlayer current = requirePlayer(tickContext.minecraft());
                            setView(current, checkpoint.yaw(), checkpoint.pitch());
                            Map<String, Object> data = new LinkedHashMap<>(outcome.data());
                            data.put("checkpoint", checkpoint.data());
                            data.put("positionError", current.position().distanceTo(
                                    new Vec3(checkpoint.x(), checkpoint.y(), checkpoint.z())
                            ));
                            return ActionOutcome.success("Returned to checkpoint " + checkpoint.name(), data);
                        }

                        @Override
                        public void cancel(ControlContext cancelContext) {
                            navigation.cancel(cancelContext);
                        }
                    };
                }
        );
    }

    public static ControlAction turnRelative(float yawDelta, float pitchDelta) {
        return immediate(
                "world.turn",
                String.format(Locale.ROOT, "Turn by yaw %.3f pitch %.3f", yawDelta, pitchDelta),
                context -> {
                    LocalPlayer player = requirePlayer(context.minecraft());
                    float yaw = player.getYRot() + yawDelta;
                    float pitch = clampPitch(player.getXRot() + pitchDelta);
                    setView(player, yaw, pitch);
                    return ActionOutcome.success("Turned player view", Map.of("yaw", yaw, "pitch", pitch));
                }
        );
    }

    public static ControlAction lookAt(double x, double y, double z) {
        Vec3 target = new Vec3(x, y, z);
        return immediate(
                "world.look",
                String.format(Locale.ROOT, "Look at %.3f %.3f %.3f", x, y, z),
                context -> aimAt(context.minecraft(), target, "Aimed at world position")
        );
    }

    /**
     * Aims at an exact point, lets the view settle for two ticks and reports what the crosshair really hits.
     * It never fails on a different hit; callers compare {@code hitResult} with their intent before using anything.
     */
    public static ControlAction aimAtPoint(double x, double y, double z) {
        Vec3 target = new Vec3(x, y, z);
        return new DescribedAction("world.aim.point",
                String.format(Locale.ROOT, "Aim at %.3f %.3f %.3f and report the crosshair hit", x, y, z), context -> {
            requireLevel(context.minecraft());
            aimAt(context.minecraft(), target, "Aimed at world position");
            return new ActionExecution() {
                private int elapsedTicks;

                @Override
                public ActionOutcome tick(ControlContext tickContext) {
                    elapsedTicks++;
                    if (elapsedTicks < 2) {
                        return null;
                    }
                    Minecraft current = tickContext.minecraft();
                    Map<String, Object> hit = WorldInspector.crosshair(current, true);
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("target", Map.of("x", x, "y", y, "z", z));
                    data.put("hitResult", hit);
                    data.put("hitType", hit.get("type"));
                    data.put("elapsedTicks", elapsedTicks);
                    LocalPlayer player = requirePlayer(current);
                    data.put("yaw", player.getYRot());
                    data.put("pitch", player.getXRot());
                    return ActionOutcome.success("Aimed at point; inspect hitResult before using", data);
                }
            };
        });
    }

    public static ControlAction aimAtBlock(BlockPos pos) {
        return new DescribedAction("world.aim.block", "Aim and verify block " + pos.toShortString(), context -> {
            Minecraft minecraft = context.minecraft();
            ClientLevel level = requireLevel(minecraft);
            if (!level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                throw new IllegalStateException("Target block is not loaded: " + pos.toShortString());
            }
            BlockState state = level.getBlockState(pos);
            Vec3 target = WorldInspector.targetPoint(level, pos, state);
            aimAt(minecraft, target, "Aimed at block");
            return new ActionExecution() {
                private int elapsedTicks;

                @Override
                public ActionOutcome tick(ControlContext tickContext) {
                    elapsedTicks++;
                    Minecraft current = tickContext.minecraft();
                    if (elapsedTicks < 2) {
                        return null;
                    }
                    current.gameRenderer.pick(1.0F);
                    HitResult hit = current.hitResult;
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("target", WorldInspector.blockData(
                            requireLevel(current), pos, requireLevel(current).getBlockState(pos), requirePlayer(current)));
                    data.put("crosshair", WorldInspector.crosshair(current, false));
                    data.put("elapsedTicks", elapsedTicks);
                    if (!(hit instanceof BlockHitResult blockHit) || !blockHit.getBlockPos().equals(pos)) {
                        return new ActionOutcome(false,
                                "Aiming did not acquire requested block " + pos.toShortString(), data);
                    }
                    data.put("verified", true);
                    return ActionOutcome.success("Aimed at and verified block", data);
                }
            };
        });
    }

    public static ControlAction mineBlock(BlockPos pos, String expectedSelector, int maximumTicks) {
        if (maximumTicks < 1 || maximumTicks > 1200) {
            throw new IllegalArgumentException("maximumTicks must be between 1 and 1200");
        }
        String selector = expectedSelector == null || expectedSelector.isBlank() ? "*" : expectedSelector;
        return new DescribedAction("world.mine.block", "Mine verified block " + pos.toShortString(), context -> {
            Minecraft minecraft = context.minecraft();
            LocalPlayer player = requirePlayer(minecraft);
            ClientLevel level = requireLevel(minecraft);
            if (minecraft.screen != null) {
                throw new IllegalStateException("Close the current screen before mining");
            }
            if (!level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                throw new IllegalStateException("Target block is not loaded: " + pos.toShortString());
            }
            BlockState original = level.getBlockState(pos);
            if (!WorldInspector.matchesSelector(original, selector)) {
                throw new IllegalStateException("Target block does not match " + selector + ": "
                        + blockId(original));
            }
            String originalId = blockId(original);
            String requiredTool = itemId(player.getMainHandItem());
            Vec3 target = WorldInspector.targetPoint(level, pos, original);
            KeyMapping attack = minecraft.options.keyAttack;

            return new ActionExecution() {
                private int elapsedTicks;
                private int settleTicks;

                @Override
                public ActionOutcome tick(ControlContext tickContext) {
                    elapsedTicks++;
                    Minecraft current = tickContext.minecraft();
                    LocalPlayer currentPlayer = current.player;
                    ClientLevel currentLevel = current.level;
                    if (currentPlayer == null || currentLevel == null || !currentPlayer.isAlive()) {
                        return finish(tickContext, false, "Player or world became unavailable while mining");
                    }
                    if (current.screen != null) {
                        return finish(tickContext, false, "A screen opened while mining");
                    }
                    BlockState state = currentLevel.getBlockState(pos);
                    if (!WorldInspector.matchesSelector(state, selector) || !blockId(state).equals(originalId)) {
                        tickContext.inputs().set(attack, false);
                        settleTicks++;
                        if (settleTicks >= 3) {
                            return finish(tickContext, true, "Mined verified block");
                        }
                        return null;
                    }
                    if (elapsedTicks > maximumTicks) {
                        return finish(tickContext, false, "Verified block mining timed out");
                    }
                    if (!requiredTool.isBlank()
                            && !requiredTool.equals(itemId(currentPlayer.getMainHandItem()))) {
                        return finish(tickContext, false, "Selected mining tool was lost or changed: " + requiredTool);
                    }
                    if (currentPlayer.getEyePosition().distanceTo(target) > 5.25D) {
                        return finish(tickContext, false, "Target block is outside normal interaction reach");
                    }

                    if (!tryAimBlock(current, pos, state)) {
                        return finish(tickContext, false, "Crosshair could not acquire requested mining target");
                    }
                    tickContext.inputs().set(attack, true);
                    return null;
                }

                @Override
                public void cancel(ControlContext cancelContext) {
                    cancelContext.inputs().set(attack, false);
                }

                private ActionOutcome finish(ControlContext finishContext, boolean success, String message) {
                    finishContext.inputs().set(attack, false);
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("x", pos.getX());
                    data.put("y", pos.getY());
                    data.put("z", pos.getZ());
                    data.put("expectedSelector", selector);
                    data.put("originalId", originalId);
                    data.put("requiredTool", requiredTool);
                    data.put("currentId", finishContext.minecraft().level == null
                            ? "unavailable" : blockId(finishContext.minecraft().level.getBlockState(pos)));
                    data.put("elapsedTicks", elapsedTicks);
                    data.put("verified", success);
                    return new ActionOutcome(success, message, data);
                }
            };
        });
    }

    static List<Vec3> candidateAimPoints(ClientLevel level, BlockPos pos, BlockState state, Vec3 eye) {
        VoxelShape shape = state.getShape(level, pos);
        AABB bounds = shape.isEmpty() ? new AABB(pos) : shape.bounds().move(pos);
        List<Direction> faces = new ArrayList<>(List.of(Direction.values()));
        faces.sort(Comparator.comparingDouble(direction -> -faceDot(bounds, direction, eye)));
        List<Vec3> points = new ArrayList<>(7);
        points.add(WorldInspector.targetPoint(level, pos, state));
        for (Direction direction : faces) {
            points.add(facePoint(bounds, direction));
        }
        return points;
    }

    static boolean tryAimBlock(Minecraft current, BlockPos pos, BlockState state) {
        if (current.player == null || current.level == null) {
            return false;
        }
        Vec3 eye = current.player.getEyePosition();
        for (Vec3 point : candidateAimPoints(current.level, pos, state, eye)) {
            aimAt(current, point, "Tracking mining target");
            current.gameRenderer.pick(1.0F);
            if (current.hitResult instanceof BlockHitResult blockHit
                    && blockHit.getType() == HitResult.Type.BLOCK
                    && blockHit.getBlockPos().equals(pos)) {
                return true;
            }
        }
        return false;
    }

    private static double faceDot(AABB bounds, Direction direction, Vec3 eye) {
        Vec3 point = facePoint(bounds, direction);
        Vec3 normal = Vec3.atLowerCornerOf(direction.getNormal());
        return eye.subtract(point).normalize().dot(normal);
    }

    private static Vec3 facePoint(AABB bounds, Direction direction) {
        double x = (bounds.minX + bounds.maxX) * 0.5D;
        double y = (bounds.minY + bounds.maxY) * 0.5D;
        double z = (bounds.minZ + bounds.maxZ) * 0.5D;
        return switch (direction) {
            case DOWN -> new Vec3(x, bounds.minY + FACE_INSET, z);
            case UP -> new Vec3(x, bounds.maxY - FACE_INSET, z);
            case NORTH -> new Vec3(x, y, bounds.minZ + FACE_INSET);
            case SOUTH -> new Vec3(x, y, bounds.maxZ - FACE_INSET);
            case WEST -> new Vec3(bounds.minX + FACE_INSET, y, z);
            case EAST -> new Vec3(bounds.maxX - FACE_INSET, y, z);
        };
    }

    public static ControlAction aimAtEntity(UUID uuid) {
        return immediate("world.aim.entity", "Aim at entity " + uuid, context -> {
            Minecraft minecraft = context.minecraft();
            Entity entity = WorldInspector.findEntity(requireLevel(minecraft), uuid)
                    .orElseThrow(() -> new IllegalArgumentException("Loaded entity not found: " + uuid));
            Vec3 target = entity.getBoundingBox().getCenter();
            ActionOutcome outcome = aimAt(minecraft, target, "Aimed at entity");
            Map<String, Object> data = new LinkedHashMap<>(outcome.data());
            data.put("target", WorldInspector.entityData(requirePlayer(minecraft), entity));
            return ActionOutcome.success(outcome.message(), data);
        });
    }

    public static ControlAction walkForward(double distance) {
        return walk(distance, null);
    }

    public static ControlAction walkCardinal(double distance, CardinalDirection direction) {
        return walk(distance, direction);
    }

    private static ControlAction walk(double requestedDistance, CardinalDirection cardinal) {
        if (!Double.isFinite(requestedDistance) || requestedDistance < 0.0D) {
            throw new IllegalArgumentException("Walk distance must be a finite non-negative number");
        }
        if (requestedDistance > CmaConfig.WORLD_MAX_WALK_DISTANCE.get()) {
            throw new IllegalArgumentException(
                    "Walk distance exceeds configured maximum of " + CmaConfig.WORLD_MAX_WALK_DISTANCE.get()
            );
        }
        String directionName = cardinal == null ? "forward" : cardinal.name().toLowerCase(Locale.ROOT);
        return new DescribedAction(
                cardinal == null ? "world.walk.forward" : "world.walk.cardinal",
                String.format(Locale.ROOT, "Walk %s %.3f block(s)", directionName, requestedDistance),
                context -> {
                    Minecraft minecraft = context.minecraft();
                    LocalPlayer player = requirePlayer(minecraft);
                    if (minecraft.screen != null) {
                        throw new IllegalStateException("Close the current screen before walking");
                    }
                    ResourceKey<Level> dimension = requireLevel(minecraft).dimension();
                    float originalPitch = player.getXRot();
                    float yaw = cardinal == null ? player.getYRot() : cardinal.yaw();
                    boolean flattenedFlightPitch = cardinal != null && player.getAbilities().flying;
                    setView(player, yaw, flattenedFlightPitch ? 0.0F : player.getXRot());

                    double radians = Math.toRadians(yaw);
                    double directionX = -Math.sin(radians);
                    double directionZ = Math.cos(radians);
                    Vec3 start = player.position();
                    Vec3[] last = {start};
                    KeyMapping forward = minecraft.options.keyUp;
                    context.inputs().set(forward, requestedDistance > WALK_TOLERANCE);

                    return new ActionExecution() {
                        private int elapsedTicks;
                        private int stalledTicks;

                        @Override
                        public ActionOutcome tick(ControlContext tickContext) {
                            elapsedTicks++;
                            Minecraft currentMinecraft = tickContext.minecraft();
                            LocalPlayer current = currentMinecraft.player;
                            ClientLevel level = currentMinecraft.level;
                            String safetyFailure = movementSafetyFailure(currentMinecraft, current, level, dimension);
                            if (safetyFailure != null) {
                                release(tickContext, current, forward, flattenedFlightPitch, originalPitch);
                                return ActionOutcome.failure(safetyFailure);
                            }

                            Vec3 position = current.position();
                            double deltaX = position.x - start.x;
                            double deltaZ = position.z - start.z;
                            double progress = deltaX * directionX + deltaZ * directionZ;
                            double lateralError = Math.abs(deltaX * directionZ - deltaZ * directionX);
                            double traveled = Math.sqrt(deltaX * deltaX + deltaZ * deltaZ);

                            if (progress >= requestedDistance - WALK_TOLERANCE) {
                                release(tickContext, current, forward, flattenedFlightPitch, originalPitch);
                                return ActionOutcome.success("Completed closed-loop walk", walkData(
                                        directionName, requestedDistance, progress, traveled, lateralError, elapsedTicks, position
                                ));
                            }
                            if (elapsedTicks > CmaConfig.WORLD_MOVEMENT_TIMEOUT_TICKS.get()) {
                                release(tickContext, current, forward, flattenedFlightPitch, originalPitch);
                                return new ActionOutcome(false, "Walk timed out", walkData(
                                        directionName, requestedDistance, progress, traveled, lateralError, elapsedTicks, position
                                ));
                            }
                            if (lateralError > Math.max(1.5D, requestedDistance * 0.35D)) {
                                release(tickContext, current, forward, flattenedFlightPitch, originalPitch);
                                return new ActionOutcome(false, "Walk deviated too far from its requested line", walkData(
                                        directionName, requestedDistance, progress, traveled, lateralError, elapsedTicks, position
                                ));
                            }

                            if (elapsedTicks > 5 && position.distanceToSqr(last[0]) < MOVEMENT_EPSILON_SQUARED) {
                                stalledTicks++;
                            } else {
                                stalledTicks = 0;
                            }
                            last[0] = position;
                            if (stalledTicks >= CmaConfig.WORLD_MOVEMENT_STALL_TICKS.get()) {
                                release(tickContext, current, forward, flattenedFlightPitch, originalPitch);
                                return new ActionOutcome(false, "Walk stalled against terrain or server correction", walkData(
                                        directionName, requestedDistance, progress, traveled, lateralError, elapsedTicks, position
                                ));
                            }
                            return null;
                        }

                        @Override
                        public void cancel(ControlContext cancelContext) {
                            release(cancelContext, cancelContext.minecraft().player, forward, flattenedFlightPitch, originalPitch);
                        }
                    };
                }
        );
    }

    public static ControlAction inspectCrosshair() {
        return immediate("world.inspect.crosshair", "Inspect crosshair target", context -> ActionOutcome.success(
                "Inspected crosshair target",
                WorldInspector.crosshair(context.minecraft(), true)
        ));
    }

    /** Reads the block state, its properties and block-entity data (as SNBT) at one exact loaded position. */
    public static ControlAction inspectBlock(BlockPos pos) {
        return immediate("world.inspect.block", "Inspect block " + pos.toShortString(), context -> {
            ClientLevel level = context.minecraft().level;
            if (context.minecraft().player == null || level == null) {
                return ActionOutcome.failure("No playable client world is loaded");
            }
            if (!level.isLoaded(pos)) {
                return ActionOutcome.success("Block position is not loaded", GuiProbe.blockData(
                        pos.getX(), pos.getY(), pos.getZ(), false, null, Map.of(), null, null));
            }
            BlockState state = level.getBlockState(pos);
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(state.getBlock());
            net.minecraft.world.level.block.entity.BlockEntity blockEntity = level.getBlockEntity(pos);
            String entityType = null;
            String snbt = null;
            if (blockEntity != null) {
                ResourceLocation typeId = ForgeRegistries.BLOCK_ENTITIES.getKey(blockEntity.getType());
                entityType = typeId == null ? "unknown" : typeId.toString();
                snbt = blockEntity.saveWithFullMetadata().toString();
            }
            return ActionOutcome.success("Block read", GuiProbe.blockData(pos.getX(), pos.getY(), pos.getZ(), true,
                    id == null ? "unknown" : id.toString(), WorldInspector.stateProperties(state), entityType, snbt));
        });
    }

    /**
     * Middle-click pick-block on the current crosshair target, through the game's own code. {@code sneak} holds the
     * sneak key until the player really sneaks (some blocks read it); {@code control} makes Screen.hasControlDown
     * true for the pick, which copies the block entity's data in creative mode.
     */
    public static ControlAction pickBlock(boolean sneak, boolean control) {
        return new DescribedAction("world.pick_block", "Pick block under the crosshair", context -> {
            Minecraft minecraft = context.minecraft();
            requirePlayer(minecraft);
            requireLevel(minecraft);
            KeyMapping sneakKey = null;
            if (sneak) {
                sneakKey = context.inputs().find(minecraft.options.keyShift.getName())
                        .orElseThrow(() -> new IllegalStateException("The sneak key mapping was not found"));
                context.inputs().set(sneakKey, true);
            }
            final KeyMapping held = sneakKey;
            return new ActionExecution() {
                private int elapsedTicks;

                @Override
                public ActionOutcome tick(ControlContext tickContext) {
                    Minecraft current = tickContext.minecraft();
                    LocalPlayer player = requirePlayer(current);
                    if (sneak && (++elapsedTicks < 3 || !player.isShiftKeyDown())) {
                        if (elapsedTicks < 10) {
                            return null;
                        }
                        release(tickContext);
                        return ActionOutcome.failure("The player did not start sneaking");
                    }
                    try {
                        current.gameRenderer.pick(1.0F);
                        HitResult hit = current.hitResult;
                        String hitType = GuiProbe.hitTypeName(hit == null ? null : hit.getType().name());
                        if (hit == null || hit.getType() == HitResult.Type.MISS) {
                            return new ActionOutcome(false, "Nothing is under the crosshair to pick",
                                    GuiProbe.pickData(hitType, null, player.isShiftKeyDown(), control, "minecraft:air", 0, "",
                                            player.getInventory().selected));
                        }
                        String target = null;
                        if (hit instanceof BlockHitResult blockHit) {
                            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(
                                    requireLevel(current).getBlockState(blockHit.getBlockPos()).getBlock());
                            target = id == null ? "unknown" : id.toString();
                        } else if (hit instanceof EntityHitResult entityHit) {
                            ResourceLocation id = ForgeRegistries.ENTITIES.getKey(entityHit.getEntity().getType());
                            target = id == null ? "unknown" : id.toString();
                        }
                        boolean sneaking = player.isShiftKeyDown();
                        com.hoyin1600p.cma.control.SyntheticScreenModifiers.withModifiers(
                                control ? com.hoyin1600p.cma.control.SyntheticScreenModifiers.CONTROL : 0, () -> {
                                    ((com.hoyin1600p.cma.mixin.MinecraftPickBlockInvoker) current).cma$pickBlock();
                                    return null;
                                });
                        ItemStack stack = player.getInventory().getSelected();
                        ResourceLocation item = ForgeRegistries.ITEMS.getKey(stack.getItem());
                        return ActionOutcome.success("Picked block", GuiProbe.pickData(hitType, target, sneaking, control,
                                item == null ? "unknown" : item.toString(), stack.getCount(),
                                stack.hasTag() ? stack.getTag().toString() : "", player.getInventory().selected));
                    } finally {
                        release(tickContext);
                    }
                }

                @Override
                public void cancel(ControlContext cancelContext) {
                    release(cancelContext);
                }

                private void release(ControlContext releaseContext) {
                    if (held != null) {
                        releaseContext.inputs().set(held, false);
                    }
                }
            };
        });
    }

    /**
     * Whether the integrated server has a block tick and a fluid tick queued at one exact position, plus the sizes of
     * the level's queues. Needs a singleplayer world: a dedicated server's queues are not visible to the client.
     */
    public static ControlAction inspectTicks(BlockPos pos, String blockId, String fluidId) {
        ResourceLocation blockKey = blockId == null ? null : ResourceLocation.tryParse(blockId);
        ResourceLocation fluidKey = fluidId == null ? null : ResourceLocation.tryParse(fluidId);
        if (blockId != null && (blockKey == null || !ForgeRegistries.BLOCKS.containsKey(blockKey))
                || fluidId != null && (fluidKey == null || !ForgeRegistries.FLUIDS.containsKey(fluidKey))) {
            throw new IllegalArgumentException("Unknown block or fluid id: " + (blockId != null ? blockId : "") + " " + (fluidId != null ? fluidId : ""));
        }
        return new DescribedAction("world.inspect.ticks", "Inspect scheduled ticks at " + pos.toShortString(), context -> {
            Minecraft minecraft = context.minecraft();
            ClientLevel level = requireLevel(minecraft);
            net.minecraft.client.server.IntegratedServer server = minecraft.getSingleplayerServer();
            if (server == null) {
                throw new IllegalStateException(GuiProbe.NO_INTEGRATED_SERVER);
            }
            ResourceKey<Level> dimension = level.dimension();
            java.util.concurrent.CompletableFuture<ActionOutcome> future = server.submit(() -> {
                net.minecraft.server.level.ServerLevel serverLevel = server.getLevel(dimension);
                if (serverLevel == null || !serverLevel.isLoaded(pos)) {
                    return ActionOutcome.failure("The position is not loaded on the integrated server: " + pos.toShortString());
                }
                Block block = blockKey == null ? serverLevel.getBlockState(pos).getBlock() : ForgeRegistries.BLOCKS.getValue(blockKey);
                net.minecraft.world.level.material.Fluid fluid = fluidKey == null
                        ? serverLevel.getFluidState(pos).getType() : ForgeRegistries.FLUIDS.getValue(fluidKey);
                ResourceLocation blockName = ForgeRegistries.BLOCKS.getKey(block);
                ResourceLocation fluidName = ForgeRegistries.FLUIDS.getKey(fluid);
                return ActionOutcome.success("Scheduled ticks read", GuiProbe.tickData(pos.getX(), pos.getY(), pos.getZ(),
                        blockName == null ? "unknown" : blockName.toString(), fluidName == null ? "unknown" : fluidName.toString(),
                        serverLevel.getBlockTicks().hasScheduledTick(pos, block),
                        serverLevel.getFluidTicks().hasScheduledTick(pos, fluid),
                        serverLevel.getBlockTicks().count(), serverLevel.getFluidTicks().count()));
            });
            return tickContext -> {
                if (!future.isDone()) {
                    return null;
                }
                try {
                    return future.join();
                } catch (RuntimeException exception) {
                    return ActionOutcome.failure("Reading the scheduled ticks failed: " + exception.getMessage());
                }
            };
        });
    }

    public static ControlAction inspectEntities(String selector, double radius, int limit) {
        validateInspection(radius, limit, CmaConfig.WORLD_MAX_ENTITY_RADIUS.get());
        WorldInspector.parseSelector(selector);
        return immediate("world.inspect.entities", "Inspect entities " + selector, context -> {
            List<Map<String, Object>> entities = WorldInspector.entities(context.minecraft(), selector, radius, limit);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("selector", selector);
            data.put("radius", radius);
            data.put("limit", limit);
            data.put("returned", entities.size());
            data.put("entities", entities);
            return ActionOutcome.success("Inspected " + entities.size() + " nearby entity(s)", data);
        });
    }

    public static ControlAction inspectBlocks(String selector, int radius, int limit) {
        validateInspection(radius, limit, CmaConfig.WORLD_MAX_BLOCK_SCAN_RADIUS.get());
        int diameter = radius * 2 + 1;
        BlockScanSpace sphere = new BlockScanSpace() {
            @Override
            public long total() {
                return (long) diameter * diameter * diameter;
            }

            @Override
            public BlockPos at(long index, BlockPos origin) {
                int dx = (int) (index % diameter) - radius;
                long remainder = index / diameter;
                int dz = (int) (remainder % diameter) - radius;
                int dy = (int) (remainder / diameter) - radius;
                if ((long) dx * dx + (long) dy * dy + (long) dz * dz > (long) radius * radius) {
                    return null;
                }
                return origin.offset(dx, dy, dz);
            }

            @Override
            public void describe(Map<String, Object> data) {
                data.put("radius", radius);
            }
        };
        return scanBlocks("world.inspect.blocks", "Inspect blocks " + selector + " within " + radius + " block(s)", selector, limit, sphere);
    }

    /**
     * Scans an axis-aligned box of absolute block positions (corners in any order, both inclusive), for checks such as the open air
     * in a column above the player. The box may hold at most as many positions as the largest radius scan.
     */
    public static ControlAction inspectBox(String selector, BlockPos first, BlockPos second, int limit) {
        int maximumRadius = CmaConfig.WORLD_MAX_BLOCK_SCAN_RADIUS.get();
        validateInspection(0, limit, maximumRadius);
        BlockPos min = new BlockPos(Math.min(first.getX(), second.getX()), Math.min(first.getY(), second.getY()), Math.min(first.getZ(), second.getZ()));
        BlockPos max = new BlockPos(Math.max(first.getX(), second.getX()), Math.max(first.getY(), second.getY()), Math.max(first.getZ(), second.getZ()));
        long sizeX = (long) max.getX() - min.getX() + 1;
        long sizeY = (long) max.getY() - min.getY() + 1;
        long sizeZ = (long) max.getZ() - min.getZ() + 1;
        long maximumVolume = boxVolumeLimit(maximumRadius);
        // Divide before multiplying: arbitrary integer corners can overflow even a long product.
        if (sizeX > maximumVolume || sizeY > maximumVolume / sizeX || sizeZ > maximumVolume / (sizeX * sizeY)) {
            throw new IllegalArgumentException("Box exceeds " + maximumVolume + " positions (the volume of a radius "
                    + maximumRadius + " scan, worldInteraction.maxBlockScanRadius)");
        }
        long volume = sizeX * sizeY * sizeZ;
        BlockScanSpace box = new BlockScanSpace() {
            @Override
            public long total() {
                return volume;
            }

            @Override
            public BlockPos at(long index, BlockPos origin) {
                long x = index % sizeX;
                long remainder = index / sizeX;
                long z = remainder % sizeZ;
                long y = remainder / sizeZ;
                return min.offset((int) x, (int) y, (int) z);
            }

            @Override
            public void describe(Map<String, Object> data) {
                data.put("min", Map.of("x", min.getX(), "y", min.getY(), "z", min.getZ()));
                data.put("max", Map.of("x", max.getX(), "y", max.getY(), "z", max.getZ()));
            }
        };
        return scanBlocks("world.inspect.box", "Inspect blocks " + selector + " in the box " + min.toShortString() + " to " + max.toShortString(),
                selector, limit, box);
    }

    static long boxVolumeLimit(int maximumRadius) {
        long diameter = (long) maximumRadius * 2 + 1;
        return diameter * diameter * diameter;
    }

    /** The positions a block scan visits: {@code total} indexes, each a position or null when it lies outside the space. */
    private interface BlockScanSpace {
        long total();

        BlockPos at(long index, BlockPos origin);

        void describe(Map<String, Object> data);
    }

    private static ControlAction scanBlocks(String actionName, String description, String selector, int limit, BlockScanSpace space) {
        BlockScanSelector compiled = BlockScanSelector.parse(selector);
        if (compiled.kind() == BlockScanSelector.Kind.EXACT && !ForgeRegistries.BLOCKS.containsKey(compiled.id())) {
            throw new IllegalArgumentException("Unknown block ID: " + compiled.id());
        }
        var requestedTag = compiled.kind() == BlockScanSelector.Kind.TAG
                ? net.minecraft.tags.TagKey.create(net.minecraft.core.Registry.BLOCK_REGISTRY, compiled.id()) : null;

        return new DescribedAction(
                actionName,
                description,
                context -> {
                    Minecraft minecraft = context.minecraft();
                    LocalPlayer player = requirePlayer(minecraft);
                    ClientLevel level = requireLevel(minecraft);
                    ResourceKey<Level> dimension = level.dimension();
                    BlockPos origin = player.blockPosition();
                    long total = space.total();
                    PriorityQueue<BlockMatch> nearest = new PriorityQueue<>(
                            Comparator.comparingDouble(BlockMatch::distanceSquared).reversed()
                    );

                    return new ActionExecution() {
                        private long cursor;
                        private long scanned;
                        private long skippedUnloaded;
                        private long matchesFound;

                        @Override
                        public ActionOutcome tick(ControlContext tickContext) {
                            Minecraft currentMinecraft = tickContext.minecraft();
                            ClientLevel currentLevel = currentMinecraft.level;
                            LocalPlayer currentPlayer = currentMinecraft.player;
                            if (currentLevel == null || currentPlayer == null) {
                                return ActionOutcome.failure("Player or world became unavailable during block scan");
                            }
                            if (!currentLevel.dimension().equals(dimension)) {
                                return ActionOutcome.failure("Dimension changed during block scan");
                            }

                            int budget = CmaConfig.WORLD_BLOCK_SCAN_BUDGET_PER_TICK.get();
                            int consumed = 0;
                            while (cursor < total && consumed < budget) {
                                long index = cursor++;
                                consumed++;
                                BlockPos pos = space.at(index, origin);
                                if (pos == null || currentLevel.isOutsideBuildHeight(pos)) {
                                    continue;
                                }
                                if (!currentLevel.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                                    skippedUnloaded++;
                                    continue;
                                }
                                scanned++;
                                BlockState state = currentLevel.getBlockState(pos);
                                boolean matches = switch (compiled.kind()) {
                                    case NON_AIR -> !state.isAir();
                                    case TAG -> state.is(requestedTag);
                                    case EXACT, NAMESPACE -> compiled.matchesId(ForgeRegistries.BLOCKS.getKey(state.getBlock()));
                                };
                                if (!matches) {
                                    continue;
                                }

                                matchesFound++;
                                double distanceSquared = currentPlayer.position().distanceToSqr(Vec3.atCenterOf(pos));
                                BlockMatch match = new BlockMatch(pos.immutable(), state, distanceSquared);
                                if (nearest.size() < limit) {
                                    nearest.add(match);
                                } else if (distanceSquared < nearest.peek().distanceSquared()) {
                                    nearest.poll();
                                    nearest.add(match);
                                }
                            }

                            if (cursor < total) {
                                return null;
                            }

                            List<BlockMatch> sorted = new ArrayList<>(nearest);
                            sorted.sort(Comparator.comparingDouble(BlockMatch::distanceSquared));
                            List<Map<String, Object>> blocks = new ArrayList<>();
                            for (BlockMatch match : sorted) {
                                blocks.add(WorldInspector.blockData(
                                        currentLevel,
                                        match.pos(),
                                        match.state(),
                                        currentPlayer
                                ));
                            }
                            Map<String, Object> data = new LinkedHashMap<>();
                            data.put("selector", selector);
                            data.put("origin", Map.of("x", origin.getX(), "y", origin.getY(), "z", origin.getZ()));
                            space.describe(data);
                            data.put("limit", limit);
                            data.put("candidatePositions", total);
                            data.put("scannedLoadedPositions", scanned);
                            data.put("skippedUnloadedPositions", skippedUnloaded);
                            data.put("matchesFound", matchesFound);
                            data.put("returned", blocks.size());
                            data.put("blocks", blocks);
                            return ActionOutcome.success("Completed bounded block inspection", data);
                        }
                    };
                }
        );
    }

    public static ControlAction verifiedUseBlock(String expectedId, BlockPos expectedPos) {
        ResourceLocation expected = ResourceLocation.parse(expectedId);
        return verifiedInteraction(
                "world.use.block",
                "Use expected block " + expected,
                expected.toString(),
                expectedPos,
                null,
                InteractionKind.USE_BLOCK
        );
    }

    public static ControlAction verifiedUseEntity(String expectedId, UUID expectedUuid) {
        ResourceLocation expected = ResourceLocation.parse(expectedId);
        return verifiedInteraction(
                "world.use.entity",
                "Use expected entity " + expected,
                expected.toString(),
                null,
                expectedUuid,
                InteractionKind.USE_ENTITY
        );
    }

    public static ControlAction verifiedAttackEntity(String expectedId, UUID expectedUuid) {
        ResourceLocation expected = ResourceLocation.parse(expectedId);
        return verifiedInteraction(
                "world.attack.entity",
                "Attack expected entity " + expected,
                expected.toString(),
                null,
                expectedUuid,
                InteractionKind.ATTACK_ENTITY
        );
    }

    private static ControlAction verifiedInteraction(
            String type,
            String description,
            String expectedId,
            BlockPos expectedPos,
            UUID expectedUuid,
            InteractionKind kind
    ) {
        return new DescribedAction(type, description, context -> {
            Minecraft minecraft = context.minecraft();
            LocalPlayer player = requirePlayer(minecraft);
            ClientLevel level = requireLevel(minecraft);
            if (minecraft.screen != null) {
                throw new IllegalStateException("Close the current screen before world interaction");
            }
            minecraft.gameRenderer.pick(1.0F);
            HitResult hit = minecraft.hitResult;
            Map<String, Object> before = validateHit(player, level, hit, expectedId, expectedPos, expectedUuid, kind);
            BlockPos interactedBlock = hit instanceof BlockHitResult blockHit ? blockHit.getBlockPos() : null;
            UUID interactedEntity = hit instanceof EntityHitResult entityHit ? entityHit.getEntity().getUUID() : null;
            KeyMapping key = kind == InteractionKind.ATTACK_ENTITY
                    ? minecraft.options.keyAttack
                    : minecraft.options.keyUse;
            context.inputs().click(key);

            return new ActionExecution() {
                private int elapsedTicks;

                @Override
                public ActionOutcome tick(ControlContext tickContext) {
                    elapsedTicks++;
                    if (elapsedTicks < CmaConfig.WORLD_INTERACTION_SETTLE_TICKS.get()) {
                        return null;
                    }
                    Minecraft current = tickContext.minecraft();
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("expectedId", expectedId);
                    data.put("interaction", kind.name().toLowerCase(Locale.ROOT));
                    data.put("key", key.getName());
                    data.put("before", before);
                    data.put("settleTicks", elapsedTicks);
                    data.put("screenOpened", current.screen == null ? "" : current.screen.getClass().getName());

                    if (current.level == null || current.player == null) {
                        data.put("after", Map.of("available", false));
                    } else if (interactedBlock != null && current.level.getChunkSource().hasChunk(
                            interactedBlock.getX() >> 4,
                            interactedBlock.getZ() >> 4
                    )) {
                        BlockState state = current.level.getBlockState(interactedBlock);
                        Map<String, Object> after = WorldInspector.blockData(
                                current.level,
                                interactedBlock,
                                state,
                                current.player
                        );
                        data.put("after", after);
                        data.put("stateChanged", !before.get("properties").equals(after.get("properties"))
                                || !before.get("id").equals(after.get("id")));
                    } else if (interactedEntity != null) {
                        Optional<Entity> entity = WorldInspector.findEntity(current.level, interactedEntity);
                        data.put("after", entity
                                .map(value -> WorldInspector.entityData(current.player, value))
                                .orElseGet(() -> Map.of("present", false, "uuid", interactedEntity.toString())));
                    }
                    return ActionOutcome.success("Dispatched verified world interaction", data);
                }
            };
        });
    }

    private static Map<String, Object> validateHit(
            LocalPlayer player,
            ClientLevel level,
            HitResult hit,
            String expectedId,
            BlockPos expectedPos,
            UUID expectedUuid,
            InteractionKind kind
    ) {
        if (hit == null || hit.getType() == HitResult.Type.MISS) {
            throw new IllegalStateException("Crosshair is not targeting an interactable object");
        }
        if (kind == InteractionKind.USE_BLOCK) {
            if (!(hit instanceof BlockHitResult blockHit)) {
                throw new IllegalStateException("Expected a block crosshair target, found " + hit.getType());
            }
            BlockPos pos = blockHit.getBlockPos();
            BlockState state = level.getBlockState(pos);
            ResourceLocation actual = ForgeRegistries.BLOCKS.getKey(state.getBlock());
            if (actual == null || !actual.toString().equals(expectedId)) {
                throw new IllegalStateException("Expected block " + expectedId + ", found " + actual);
            }
            if (expectedPos != null && !expectedPos.equals(pos)) {
                throw new IllegalStateException("Expected block at " + expectedPos.toShortString()
                        + ", crosshair is on " + pos.toShortString());
            }
            return WorldInspector.blockData(level, pos, state, player);
        }

        if (!(hit instanceof EntityHitResult entityHit)) {
            throw new IllegalStateException("Expected an entity crosshair target, found " + hit.getType());
        }
        Entity entity = entityHit.getEntity();
        ResourceLocation actual = ForgeRegistries.ENTITIES.getKey(entity.getType());
        if (actual == null || !actual.toString().equals(expectedId)) {
            throw new IllegalStateException("Expected entity " + expectedId + ", found " + actual);
        }
        if (expectedUuid != null && !expectedUuid.equals(entity.getUUID())) {
            throw new IllegalStateException("Expected entity UUID " + expectedUuid
                    + ", crosshair is on " + entity.getUUID());
        }
        return WorldInspector.entityData(player, entity);
    }

    private static ActionOutcome aimAt(Minecraft minecraft, Vec3 target, String message) {
        LocalPlayer player = requirePlayer(minecraft);
        Vec3 eye = player.getEyePosition();
        Vec3 delta = target.subtract(eye);
        double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        float yaw = (float) (Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90.0D);
        float pitch = clampPitch((float) -Math.toDegrees(Math.atan2(delta.y, horizontal)));
        setView(player, yaw, pitch);
        minecraft.gameRenderer.pick(1.0F);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("target", Map.of("x", target.x, "y", target.y, "z", target.z));
        data.put("yaw", yaw);
        data.put("pitch", pitch);
        data.put("crosshair", WorldInspector.crosshair(minecraft, false));
        return ActionOutcome.success(message, data);
    }

    private static String blockId(BlockState state) {
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(state.getBlock());
        return id == null ? "unknown" : id.toString();
    }

    private static String itemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return id == null ? "" : id.toString();
    }

    private static String movementSafetyFailure(
            Minecraft minecraft,
            LocalPlayer player,
            ClientLevel level,
            ResourceKey<Level> expectedDimension
    ) {
        if (player == null || level == null) {
            return "Player or world became unavailable during walk";
        }
        if (!player.isAlive()) {
            return "Player died during walk";
        }
        if (minecraft.screen != null) {
            return "A screen opened during walk";
        }
        if (!level.dimension().equals(expectedDimension)) {
            return "Dimension changed during walk";
        }
        return null;
    }

    private static void release(
            ControlContext context,
            LocalPlayer player,
            KeyMapping forward,
            boolean restorePitch,
            float originalPitch
    ) {
        context.inputs().set(forward, false);
        if (restorePitch && player != null) {
            setView(player, player.getYRot(), originalPitch);
        }
    }

    private static Map<String, Object> walkData(
            String direction,
            double requested,
            double progress,
            double traveled,
            double lateralError,
            int elapsedTicks,
            Vec3 position
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("direction", direction);
        data.put("requestedDistance", requested);
        data.put("forwardProgress", progress);
        data.put("traveledDistance", traveled);
        data.put("lateralError", lateralError);
        data.put("elapsedTicks", elapsedTicks);
        data.put("x", position.x);
        data.put("y", position.y);
        data.put("z", position.z);
        return data;
    }

    private static void validateInspection(double radius, int limit, double maximumRadius) {
        if (!Double.isFinite(radius) || radius < 0.0D || radius > maximumRadius) {
            throw new IllegalArgumentException("Inspection radius must be between 0 and " + maximumRadius);
        }
        if (limit < 1 || limit > CmaConfig.WORLD_MAX_INSPECTION_RESULTS.get()) {
            throw new IllegalArgumentException(
                    "Inspection result limit must be between 1 and " + CmaConfig.WORLD_MAX_INSPECTION_RESULTS.get()
            );
        }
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

    private static void setView(LocalPlayer player, float yaw, float pitch) {
        float boundedPitch = clampPitch(pitch);
        player.setYRot(yaw);
        player.setXRot(boundedPitch);
        player.setYHeadRot(yaw);
        player.yRotO = yaw;
        player.xRotO = boundedPitch;
        player.yHeadRotO = yaw;
    }

    private static float clampPitch(float pitch) {
        return Math.max(-90.0F, Math.min(90.0F, pitch));
    }

    private static ControlAction immediate(String type, String description, ImmediateOperation operation) {
        return new DescribedAction(type, description, context -> tickContext -> operation.run(tickContext));
    }

    public enum CardinalDirection {
        NORTH(180.0F),
        EAST(-90.0F),
        SOUTH(0.0F),
        WEST(90.0F);

        private final float yaw;

        CardinalDirection(float yaw) {
            this.yaw = yaw;
        }

        public float yaw() {
            return yaw;
        }
    }

    private enum InteractionKind {
        USE_BLOCK,
        USE_ENTITY,
        ATTACK_ENTITY
    }

    private record BlockMatch(BlockPos pos, BlockState state, double distanceSquared) {
    }

    private record DescribedAction(String type, String describe, Starter starter) implements ControlAction {
        @Override
        public ActionExecution start(ControlContext context) throws Exception {
            return starter.start(context);
        }
    }

    @FunctionalInterface
    private interface Starter {
        ActionExecution start(ControlContext context) throws Exception;
    }

    @FunctionalInterface
    private interface ImmediateOperation {
        ActionOutcome run(ControlContext context) throws Exception;
    }
}

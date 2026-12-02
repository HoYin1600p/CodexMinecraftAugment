package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.world.WorldInspection;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import com.hoyin1600p.cma.observation.GuiProbe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

final class WorldActions {
    private static final int MAX_SCAN_RADIUS = 32;
    private static final double FACE_INSET = 0.002;
    private static final int AIM_SETTLE_TICKS = 100;

    private WorldActions() {
    }

    /** world.inspect.block: id, properties and block-entity SNBT in the one shape every edition answers with. */
    private static java.util.Map<String, Object> inspectBlock(net.minecraft.client.multiplayer.ClientLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return GuiProbe.blockData(pos.getX(), pos.getY(), pos.getZ(), false, null, java.util.Map.of(), null, null);
        }
        net.minecraft.world.level.block.state.BlockState state = level.getBlockState(pos);
        @SuppressWarnings("unchecked")
        java.util.Map<String, String> properties = (java.util.Map<String, String>) Describe.blockState(state).get("properties");
        net.minecraft.world.level.block.entity.BlockEntity blockEntity = level.getBlockEntity(pos);
        String entityType = null;
        String snbt = null;
        if (blockEntity != null) {
            entityType = net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType()).toString();
            snbt = blockEntity.saveWithFullMetadata(level.registryAccess()).toString();
        }
        return GuiProbe.blockData(pos.getX(), pos.getY(), pos.getZ(), true, Describe.blockId(state), properties, entityType, snbt);
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("world.aim.point", "world", false,
                "Aim at an exact world point, wait two ticks and report the actual crosshair hit.",
                WorldActions::aimPoint,
                required("x", "number", "World X."),
                required("y", "number", "World Y."),
                required("z", "number", "World Z."));
        builder.add("world.inspect.block", "world", true, "Read the block state at one exact loaded position.",
                arguments -> {
                    BlockPos pos = new BlockPos(arguments.integer("x"), arguments.integer("y"), arguments.integer("z"));
                    return SimpleAction.immediate("world.inspect.block", "Inspect " + pos.toShortString(), context -> {
                        Describe.requirePlayer(context.minecraft());
                        return ActionOutcome.success("Block read", inspectBlock(context.minecraft().level, pos));
                    });
                },
                required("x", "integer", "Block X."),
                required("y", "integer", "Block Y."),
                required("z", "integer", "Block Z."));
        builder.add("world.inspect.crosshair", "world", true, "Inspect the block or entity the game targets, including mods that retarget the crosshair.",
                arguments -> SimpleAction.immediate("world.inspect.crosshair", "Inspect crosshair", context -> {
                    LocalPlayer player = Describe.requirePlayer(context.minecraft());
                    HitResult hit = GameTarget.current(context.minecraft(), player);
                    return ActionOutcome.success("Crosshair read", Describe.hit(context.minecraft(), hit));
                }));
        builder.add("world.inspect.blocks", "world", true,
                "Scan loaded blocks in a cube around the player, or around centerX/centerY/centerZ when all three are given.",
                WorldActions::scan,
                optional("selector", "string", "*",
                        "Exact block ID, #namespace:tag, namespace:* or * for non-air blocks."),
                required("radius", "integer", "Cube radius.").range(0, MAX_SCAN_RADIUS),
                optional("limit", "integer", 256, "Maximum records, nearest first.").range(1, 4096),
                optional("centerX", "integer", null, "Optional scan center X."),
                optional("centerY", "integer", null, "Optional scan center Y."),
                optional("centerZ", "integer", null, "Optional scan center Z."));
        builder.add("world.aim.block", "world", false,
                "Aim at a loaded block and verify the ray hits it. Targets the block's actual shape, so slabs and "
                        + "lowered paths are hit on their real faces.",
                WorldActions::aim,
                required("x", "integer", "Block X."),
                required("y", "integer", "Block Y."),
                required("z", "integer", "Block Z."),
                optional("face", "string", null, "Optional face to hit.")
                        .oneOf("down", "up", "north", "south", "west", "east"),
                optional("verticalFraction", "number", 0.5,
                        "Height on a side face from 0 (bottom of the shape) to 1 (top); 0.75 targets the upper half.")
                        .range(0.02, 0.98));
        builder.add("world.use.block", "world", false,
                "Use the held item on the block under the crosshair after verifying its ID (and position when given). "
                        + "With a block item this places against the targeted face exactly like a right-click.",
                WorldActions::use,
                required("expectedId", "string", "Expected targeted block registry ID."),
                optional("x", "integer", null, "Optional exact block X."),
                optional("y", "integer", null, "Optional exact block Y."),
                optional("z", "integer", null, "Optional exact block Z."),
                optional("settleTicks", "integer", 3, "Ticks to wait before reading the resulting states.").range(0, 40));
        builder.add("world.mine.block", "world", false,
                "Aim at and mine one exact loaded block with normal attack input and verify that it changed.",
                WorldActions::mine,
                required("x", "integer", "Block X."),
                required("y", "integer", "Block Y."),
                required("z", "integer", "Block Z."),
                optional("expectedSelector", "string", "*", "Expected block ID, #tag, namespace:* or *."),
                optional("maximumTicks", "integer", 300, "Maximum mining ticks.").range(1, 1200));
    }

    private static SimpleAction aimPoint(Arguments arguments) {
        Vec3 target = new Vec3(arguments.number("x"), arguments.number("y"), arguments.number("z"));
        return new SimpleAction("world.aim.point", "Aim at " + target, context -> {
            LocalPlayer player = Describe.requirePlayer(context.minecraft());
            ViewActions.lookAt(player, target);
            return new ActionRun() {
                private int elapsedTicks;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    if (++elapsedTicks < 2) {
                        return null;
                    }
                    Minecraft current = tickContext.minecraft();
                    LocalPlayer currentPlayer = Describe.requirePlayer(current);
                    Map<String, Object> hit = WorldInspection.crosshair(current, GameTarget.current(current, currentPlayer));
                    return ActionOutcome.success("Aimed at point; inspect hitResult before using", Map.of(
                            "target", WorldInspection.vector(target), "hitResult", hit, "hitType", hit.get("type"),
                            "elapsedTicks", elapsedTicks, "yaw", currentPlayer.getYRot(), "pitch", currentPlayer.getXRot()));
                }
            };
        });
    }

    private static SimpleAction scan(Arguments arguments) {
        BlockSelector selector = BlockSelector.parse(arguments.string("selector"));
        int radius = arguments.integer("radius");
        int limit = arguments.integer("limit");
        boolean centered = arguments.has("centerX") || arguments.has("centerY") || arguments.has("centerZ");
        if (centered && !(arguments.has("centerX") && arguments.has("centerY") && arguments.has("centerZ"))) {
            throw new IllegalArgumentException("centerX, centerY and centerZ must be given together");
        }
        BlockPos fixedCenter = centered
                ? new BlockPos(arguments.integer("centerX"), arguments.integer("centerY"), arguments.integer("centerZ"))
                : null;
        return SimpleAction.immediate("world.inspect.blocks", "Scan " + selector + " r=" + radius, context -> {
            LocalPlayer player = Describe.requirePlayer(context.minecraft());
            ClientLevel level = context.minecraft().level;
            BlockPos center = fixedCenter == null ? player.blockPosition() : fixedCenter;
            List<BlockPos> matches = new ArrayList<>();
            for (BlockPos pos : BlockPos.betweenClosed(center.offset(-radius, -radius, -radius), center.offset(radius, radius, radius))) {
                if (level.isLoaded(pos) && selector.matches(level.getBlockState(pos))) {
                    matches.add(pos.immutable());
                }
            }
            matches.sort(Comparator.comparingDouble(pos -> pos.distSqr(center)));
            List<Map<String, Object>> blocks = new ArrayList<>();
            for (BlockPos pos : matches.subList(0, Math.min(limit, matches.size()))) {
                blocks.add(Describe.blockAt(level, pos));
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("center", Describe.position(center));
            data.put("matched", matches.size());
            data.put("truncated", matches.size() > limit);
            data.put("blocks", blocks);
            return ActionOutcome.success("Scanned " + matches.size() + " matching blocks", data);
        });
    }

    private static SimpleAction aim(Arguments arguments) {
        BlockPos pos = new BlockPos(arguments.integer("x"), arguments.integer("y"), arguments.integer("z"));
        String faceName = arguments.string("face");
        Direction face = faceName == null ? null : Direction.byName(faceName);
        double verticalFraction = arguments.number("verticalFraction");
        return new SimpleAction("world.aim.block", "Aim at " + pos.toShortString(), context -> new ActionRun() {
            private int elapsed;

            @Override
            public ActionOutcome tick(ActionContext tickContext) {
                Minecraft minecraft = tickContext.minecraft();
                BlockHitResult hit = tryAim(minecraft, pos, face, verticalFraction);
                if (hit != null) {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("yaw", minecraft.player.getYRot());
                    data.put("pitch", minecraft.player.getXRot());
                    data.put("settleTicks", elapsed);
                    data.put("hit", Describe.hit(minecraft, hit));
                    return ActionOutcome.success("Aimed at block", data);
                }
                if (++elapsed >= AIM_SETTLE_TICKS) {
                    return unreachable(minecraft, pos, face);
                }
                return null;
            }
        });
    }

    /**
     * Server command feedback reaches the client before the matching block update, and a teleport finishes
     * before its destination chunks arrive, so a target can still be air or unloaded client-side. Aiming
     * therefore retries for a settle window.
     */
    private static ActionOutcome unreachable(Minecraft minecraft, BlockPos pos, Direction requiredFace) {
        return new ActionOutcome(false, "No visible face of " + pos.toShortString()
                + (requiredFace == null ? "" : " on side " + requiredFace.getSerializedName())
                + " was reachable within " + AIM_SETTLE_TICKS + " ticks",
                Map.of("block", Describe.blockAt(minecraft.level, pos),
                        "player", Describe.player(minecraft)));
    }

    static BlockHitResult tryAim(Minecraft minecraft, BlockPos pos, Direction requiredFace, double verticalFraction) {
        LocalPlayer player = Describe.requirePlayer(minecraft);
        ClientLevel level = minecraft.level;
        if (!level.isLoaded(pos)) {
            return null;
        }
        BlockState state = level.getBlockState(pos);
        VoxelShape shape = state.getShape(level, pos);
        AABB bounds = shape.isEmpty() ? new AABB(pos) : shape.bounds().move(pos);
        Vec3 eye = player.getEyePosition();
        List<Direction> faces = new ArrayList<>();
        for (Direction direction : Direction.values()) {
            if (requiredFace == null || requiredFace == direction) {
                faces.add(direction);
            }
        }
        faces.sort(Comparator.comparingDouble(direction -> -facing(bounds, direction, verticalFraction, eye)));
        for (Direction direction : faces) {
            Vec3 point = facePoint(bounds, direction, verticalFraction);
            ViewActions.lookAt(player, point);
            HitResult hit = GameTarget.current(minecraft, player);
            if (hit instanceof BlockHitResult blockHit
                    && hit.getType() == HitResult.Type.BLOCK
                    && blockHit.getBlockPos().equals(pos)
                    && (requiredFace == null || blockHit.getDirection() == requiredFace)) {
                return blockHit;
            }
        }
        return null;
    }

    private static double facing(AABB bounds, Direction direction, double verticalFraction, Vec3 eye) {
        Vec3 point = facePoint(bounds, direction, verticalFraction);
        Vec3 normal = Vec3.atLowerCornerOf(direction.getNormal());
        return eye.subtract(point).normalize().dot(normal);
    }

    private static Vec3 facePoint(AABB bounds, Direction direction, double verticalFraction) {
        double x = (bounds.minX + bounds.maxX) / 2.0;
        double y = bounds.minY + (bounds.maxY - bounds.minY) * verticalFraction;
        double z = (bounds.minZ + bounds.maxZ) / 2.0;
        return switch (direction) {
            case DOWN -> new Vec3(x, bounds.minY + FACE_INSET, z);
            case UP -> new Vec3(x, bounds.maxY - FACE_INSET, z);
            case NORTH -> new Vec3(x, y, bounds.minZ + FACE_INSET);
            case SOUTH -> new Vec3(x, y, bounds.maxZ - FACE_INSET);
            case WEST -> new Vec3(bounds.minX + FACE_INSET, y, z);
            case EAST -> new Vec3(bounds.maxX - FACE_INSET, y, z);
        };
    }

    private static SimpleAction use(Arguments arguments) {
        String expectedId = arguments.string("expectedId");
        boolean positioned = arguments.has("x") || arguments.has("y") || arguments.has("z");
        if (positioned && !(arguments.has("x") && arguments.has("y") && arguments.has("z"))) {
            throw new IllegalArgumentException("x, y and z must be given together");
        }
        BlockPos expectedPos = positioned
                ? new BlockPos(arguments.integer("x"), arguments.integer("y"), arguments.integer("z"))
                : null;
        int settleTicks = arguments.integer("settleTicks");
        return new SimpleAction("world.use.block", "Use item on " + expectedId, context -> {
            Minecraft minecraft = context.minecraft();
            LocalPlayer player = Describe.requirePlayer(minecraft);
            HitResult pick = GameTarget.current(minecraft, player);
            if (!(pick instanceof BlockHitResult hit) || pick.getType() != HitResult.Type.BLOCK) {
                throw new IllegalStateException("The crosshair is not on a block");
            }
            BlockPos pos = hit.getBlockPos();
            String actualId = Describe.blockId(minecraft.level.getBlockState(pos));
            if (!actualId.equals(expectedId)) {
                throw new IllegalStateException("Crosshair block is " + actualId + ", expected " + expectedId);
            }
            if (expectedPos != null && !expectedPos.equals(pos)) {
                throw new IllegalStateException("Crosshair block is at " + pos.toShortString()
                        + ", expected " + expectedPos.toShortString());
            }
            Map<String, Object> before = Describe.hit(minecraft, hit);
            String heldItem = Describe.item(player.getMainHandItem()).get("item").toString();
            if (minecraft.gameMode == null) {
                throw new IllegalStateException("No game mode is active");
            }
            InteractionResult result = minecraft.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
            if (result.consumesAction()) {
                ClientCompat.swingMainHand(player);
            }
            BlockPos adjacent = pos.relative(hit.getDirection());
            return new ActionRun() {
                private int elapsed;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    Minecraft current = tickContext.minecraft();
                    if (current.level == null || current.gameMode == null || current.player == null) {
                        return ActionOutcome.failure("Disconnected while using item on block");
                    }
                    if (elapsed++ < settleTicks) {
                        return null;
                    }
                    ClientLevel level = current.level;
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("interactionResult", result.name());
                    data.put("consumedAction", result.consumesAction());
                    data.put("heldItem", heldItem);
                    data.put("target", before);
                    data.put("clickedAfter", Describe.blockAt(level, pos));
                    data.put("adjacentAfter", Describe.blockAt(level, adjacent));
                    return ActionOutcome.success("Used held item on block", data);
                }
            };
        });
    }

    private static SimpleAction mine(Arguments arguments) {
        BlockPos pos = new BlockPos(arguments.integer("x"), arguments.integer("y"), arguments.integer("z"));
        BlockSelector selector = BlockSelector.parse(arguments.string("expectedSelector"));
        int maximumTicks = arguments.integer("maximumTicks");
        return new SimpleAction("world.mine.block", "Mine " + pos.toShortString(), context -> {
            Describe.requirePlayer(context.minecraft());
            return new ActionRun() {
                private int settleTicks;
                private int elapsed;
                private BlockState original;
                private Direction face;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    Minecraft current = tickContext.minecraft();
                    if (current.level == null || current.gameMode == null || current.player == null) {
                        return ActionOutcome.failure("Disconnected while mining block");
                    }
                    if (original == null) {
                        return startMining(current);
                    }
                    BlockState now = current.level.getBlockState(pos);
                    if (now != original) {
                        current.gameMode.stopDestroyBlock();
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("before", Describe.blockState(original));
                        data.put("after", Describe.blockState(now));
                        data.put("ticks", elapsed);
                        return ActionOutcome.success("Block changed", data);
                    }
                    if (++elapsed >= maximumTicks) {
                        current.gameMode.stopDestroyBlock();
                        return ActionOutcome.failure(String.format(Locale.ROOT,
                                "Block at %s did not change within %d ticks", pos.toShortString(), maximumTicks));
                    }
                    current.gameMode.continueDestroyBlock(pos, face);
                    ClientCompat.swingMainHand(current.player);
                    return null;
                }

                private ActionOutcome startMining(Minecraft current) {
                    boolean loaded = current.level.isLoaded(pos);
                    BlockState candidate = current.level.getBlockState(pos);
                    BlockHitResult hit = loaded && selector.matches(candidate) ? tryAim(current, pos, null, 0.5) : null;
                    if (hit == null) {
                        if (++settleTicks < AIM_SETTLE_TICKS) {
                            return null;
                        }
                        return !loaded || selector.matches(candidate)
                                ? unreachable(current, pos, null)
                                : ActionOutcome.failure("Block at " + pos.toShortString() + " is "
                                        + Describe.blockId(candidate) + ", which does not match " + selector);
                    }
                    original = candidate;
                    face = hit.getDirection();
                    current.gameMode.startDestroyBlock(pos, face);
                    ClientCompat.swingMainHand(current.player);
                    return null;
                }

                @Override
                public void cancel(ActionContext cancelContext) {
                    if (cancelContext.minecraft().gameMode != null) {
                        cancelContext.minecraft().gameMode.stopDestroyBlock();
                    }
                }
            };
        });
    }
}

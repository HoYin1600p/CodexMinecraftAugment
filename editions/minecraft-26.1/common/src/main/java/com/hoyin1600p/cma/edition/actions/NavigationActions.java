package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.control.MoveProgress;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.state.PlayerCompat;
import com.hoyin1600p.cma.edition.world.BoundedCluster;
import com.hoyin1600p.cma.edition.world.MovementMath;
import com.hoyin1600p.cma.edition.world.WorldInspection;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/** Walking, movement tracks, block finding and tree harvesting. Tier-1 parity with the Forge line; registered from {@link ActionCatalog#standard()}. */
public final class NavigationActions {
    private NavigationActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        builder.add("world.walk.forward", "world", false, "Walk using normal forward input.",
                arguments -> walk(arguments.number("distance"), null),
                required("distance", "number", "Distance in blocks.").atLeast(0));
        builder.add("world.walk.cardinal", "world", false, "Walk in a cardinal direction.",
                arguments -> walk(arguments.number("distance"), arguments.string("direction")),
                required("distance", "number", "Distance in blocks.").atLeast(0),
                required("direction", "string", "Cardinal direction.").oneOf("north", "east", "south", "west"));
        builder.add("move", "movement", false, "Move directly along a deterministic local spectator test track.",
                NavigationActions::move,
                required("x", "number", "X coordinate."), required("y", "number", "Y coordinate."),
                required("z", "number", "Z coordinate."), required("yaw", "number", "Final yaw."),
                required("pitch", "number", "Final pitch.").range(-90, 90),
                required("blocksPerSecond", "number", "Requested movement speed.").atLeast(0));
        builder.add("world.find.nearest", "world", true, "Find the nearest loaded block matching an ID or tag.",
                NavigationActions::nearest,
                optional("selector", "string", "#minecraft:logs", "Block ID, tag prefixed with #, or wildcard."),
                optional("radius", "integer", 16, "Loaded search radius.").range(1, 128));
        builder.add("world.find.connected", "world", true, "Find one bounded connected block cluster.",
                NavigationActions::connected,
                required("x", "integer", "Starting block X."), required("y", "integer", "Starting block Y."),
                required("z", "integer", "Starting block Z."),
                optional("selector", "string", "#minecraft:logs", "Block ID or tag prefixed with #."),
                optional("maximumBlocks", "integer", 256, "Maximum returned blocks.").range(1, 4096),
                optional("maximumDistance", "integer", 16, "Maximum distance from start.").range(1, 128));
    }

    private static SimpleAction walk(double distance, String cardinal) {
        if (distance > 256) {
            throw new IllegalArgumentException("Walk distance exceeds maximum of 256 blocks");
        }
        String direction = cardinal == null ? "forward" : cardinal;
        String action = cardinal == null ? "world.walk.forward" : "world.walk.cardinal";
        return new SimpleAction(action, "Walk " + direction + " " + distance, context -> {
            Minecraft minecraft = context.minecraft();
            LocalPlayer player = Describe.requirePlayer(minecraft);
            if (ClientCompat.screen(minecraft) != null) {
                throw new IllegalStateException("Close the current screen before walking");
            }
            var level = minecraft.level;
            float originalPitch = player.getXRot();
            float yaw = cardinal == null ? player.getYRot() : MovementMath.cardinalYaw(cardinal);
            boolean flattened = cardinal != null && player.getAbilities().flying;
            ViewActions.setRotation(player, yaw, flattened ? 0 : originalPitch);
            Vec3 start = player.position();
            var forward = minecraft.options.keyUp;
            if (distance > 0.12) {
                context.heldKeys().press(forward);
            } else {
                context.heldKeys().release(forward);
            }
            return new ActionRun() {
                private int elapsedTicks;
                private int stalledTicks;
                private Vec3 last = start;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    elapsedTicks++;
                    Minecraft current = tickContext.minecraft();
                    String safety = safetyFailure(current, player, level);
                    if (safety != null) {
                        release(tickContext);
                        return ActionOutcome.failure(safety);
                    }
                    Vec3 position = player.position();
                    var progress = MovementMath.progress(position.x - start.x, position.z - start.z, yaw);
                    String failure = null;
                    if (progress.forward() >= distance - 0.12) {
                        release(tickContext);
                        return ActionOutcome.success("Completed closed-loop walk", data(progress, position));
                    }
                    if (elapsedTicks > 2400) {
                        failure = "Walk timed out";
                    } else if (progress.lateral() > Math.max(1.5, distance * 0.35)) {
                        failure = "Walk deviated too far from its requested line";
                    }
                    if (elapsedTicks > 5 && position.distanceToSqr(last) < 0.000025) {
                        stalledTicks++;
                    } else {
                        stalledTicks = 0;
                    }
                    last = position;
                    if (failure == null && stalledTicks >= 40) {
                        failure = "Walk stalled against terrain or server correction";
                    }
                    if (failure != null) {
                        release(tickContext);
                        return new ActionOutcome(false, failure, data(progress, position));
                    }
                    return null;
                }

                private Map<String, Object> data(MovementMath.Progress progress, Vec3 position) {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("direction", direction);
                    data.put("requestedDistance", distance);
                    data.put("forwardProgress", progress.forward());
                    data.put("traveledDistance", progress.traveled());
                    data.put("lateralError", progress.lateral());
                    data.put("elapsedTicks", elapsedTicks);
                    data.putAll(WorldInspection.vector(position));
                    return data;
                }

                private void release(ActionContext releaseContext) {
                    releaseContext.heldKeys().release(forward);
                    if (flattened && releaseContext.minecraft().player == player) {
                        ViewActions.setRotation(player, player.getYRot(), originalPitch);
                    }
                }

                @Override
                public void cancel(ActionContext cancelContext) {
                    release(cancelContext);
                }
            };
        });
    }

    private static String safetyFailure(Minecraft minecraft, LocalPlayer player,
                                        net.minecraft.client.multiplayer.ClientLevel level) {
        if (minecraft.player == null || minecraft.level == null) {
            return "Player or world became unavailable during movement";
        }
        if (minecraft.level != level || minecraft.player != player) {
            return "Player or dimension changed during movement";
        }
        if (!player.isAlive()) {
            return "Player died during movement";
        }
        if (ClientCompat.screen(minecraft) != null) {
            return "A screen opened during movement";
        }
        return null;
    }

    /**
     * The Forge edition's move stop rules ({@link MoveProgress}: left_world, died, dimension_changed, stalled,
     * timed_out) with its result data, plus this edition's stops on a replaced player or world and an opened screen.
     */
    private static ActionOutcome moveStop(Minecraft minecraft, LocalPlayer player, ClientLevel level,
                                          MoveProgress progress, String startDimension, Vec3 target) {
        LocalPlayer current = minecraft.player;
        boolean inWorld = current != null && minecraft.level != null;
        String dimension = inWorld ? PlayerCompat.dimensionId(minecraft.level) : "";
        double remaining = inWorld ? current.position().distanceTo(target) : Double.NaN;
        MoveProgress.Stop stop = progress.check(inWorld, inWorld && current.isDeadOrDying(), startDimension, dimension, remaining);
        if (stop == null && inWorld && (current != player || minecraft.level != level)) {
            stop = new MoveProgress.Stop("left_world", "The player or world was replaced during the move");
        }
        if (stop == null && ClientCompat.screen(minecraft) != null) {
            stop = new MoveProgress.Stop("screen_opened", "A screen opened during the move");
        }
        if (stop == null) {
            return null;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reason", stop.reason());
        data.put("startDimension", startDimension);
        data.put("dimension", dimension);
        if (inWorld) {
            data.put("position", Map.of("x", current.getX(), "y", current.getY(), "z", current.getZ()));
            data.put("remainingBlocks", remaining);
        }
        data.put("elapsedTicks", progress.elapsedTicks());
        return new ActionOutcome(false, stop.message(), data);
    }

    private static SimpleAction move(Arguments arguments) {
        Vec3 target = new Vec3(arguments.number("x"), arguments.number("y"), arguments.number("z"));
        float yaw = (float) arguments.number("yaw");
        float pitch = (float) arguments.number("pitch");
        double speed = Math.max(0.1, arguments.number("blocksPerSecond"));
        return new SimpleAction("move", "Move to " + target, context -> {
            LocalPlayer player = Describe.requirePlayer(context.minecraft());
            var level = context.minecraft().level;
            String startDimension = PlayerCompat.dimensionId(level);
            MoveProgress progress = new MoveProgress(player.position().distanceTo(target), speed / 20.0);
            return new ActionRun() {
                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    ActionOutcome stopped = moveStop(tickContext.minecraft(), player, level, progress, startDimension, target);
                    if (stopped != null) {
                        player.setDeltaMovement(Vec3.ZERO);
                        return stopped;
                    }
                    Vec3 delta = target.subtract(player.position());
                    double step = speed / 20.0;
                    boolean arrived = delta.length() <= step;
                    Vec3 next = arrived ? target : player.position().add(delta.normalize().scale(step));
                    player.setPos(next.x, next.y, next.z);
                    player.setDeltaMovement(Vec3.ZERO);
                    ViewActions.setRotation(player, yaw, pitch);
                    if (!arrived) {
                        return null;
                    }
                    Map<String, Object> data = new LinkedHashMap<>(WorldInspection.vector(target));
                    data.put("yaw", yaw);
                    data.put("pitch", pitch);
                    data.put("blocksPerSecond", speed);
                    return ActionOutcome.success("Reached movement target", data);
                }

                @Override
                public void cancel(ActionContext cancelContext) {
                    player.setDeltaMovement(Vec3.ZERO);
                }
            };
        });
    }

    private static SimpleAction nearest(Arguments arguments) {
        String text = arguments.string("selector");
        BlockSelector selector = BlockSelector.parse(text);
        int radius = arguments.integer("radius");
        return new SimpleAction("world.find.nearest", "Find nearest " + text, context -> {
            LocalPlayer player = Describe.requirePlayer(context.minecraft());
            var level = context.minecraft().level;
            BlockPos origin = player.blockPosition();
            int diameter = radius * 2 + 1;
            long total = (long) diameter * diameter * diameter;
            Vec3 start = player.position();
            return new ActionRun() {
                private long cursor;
                private BlockPos best;
                private double bestDistance = Double.MAX_VALUE;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    Minecraft current = tickContext.minecraft();
                    if (current.level != level || current.player != player) {
                        return ActionOutcome.failure("Player or world changed during nearest-block scan");
                    }
                    int budget = 4096;
                    while (cursor < total && budget-- > 0) {
                        long index = cursor++;
                        int dx = (int) (index % diameter) - radius;
                        int dz = (int) (index / diameter % diameter) - radius;
                        int dy = (int) (index / diameter / diameter) - radius;
                        if ((long) dx * dx + (long) dy * dy + (long) dz * dz > (long) radius * radius) {
                            continue;
                        }
                        BlockPos pos = origin.offset(dx, dy, dz);
                        if (!level.isLoaded(pos) || !selector.matches(level.getBlockState(pos))) {
                            continue;
                        }
                        double squared = start.distanceToSqr(Vec3.atCenterOf(pos));
                        if (squared < bestDistance) {
                            best = pos;
                            bestDistance = squared;
                        }
                    }
                    if (cursor < total) {
                        return null;
                    }
                    if (best == null) {
                        return ActionOutcome.failure("No loaded block matched " + text + " within " + radius + " blocks");
                    }
                    if (!level.isLoaded(best) || !selector.matches(level.getBlockState(best))) {
                        return ActionOutcome.failure("Nearest matching block changed or unloaded during scan");
                    }
                    return ActionOutcome.success("Found nearest matching block", Map.of("selector", text,
                            "radius", radius, "block", WorldInspection.block(level, best, player)));
                }
            };
        });
    }

    private static SimpleAction connected(Arguments arguments) {
        BlockPos start = new BlockPos(arguments.integer("x"), arguments.integer("y"), arguments.integer("z"));
        String text = arguments.string("selector");
        BlockSelector selector = BlockSelector.parse(text);
        int maximum = arguments.integer("maximumBlocks");
        int distance = arguments.integer("maximumDistance");
        return SimpleAction.immediate("world.find.connected", "Find connected " + text, context -> {
            LocalPlayer player = Describe.requirePlayer(context.minecraft());
            var level = context.minecraft().level;
            List<BlockPos> positions = new ArrayList<>(BoundedCluster.collect(start, maximum,
                    pos -> Math.abs((long) pos.getX() - start.getX()) <= distance
                            && Math.abs((long) pos.getY() - start.getY()) <= distance
                            && Math.abs((long) pos.getZ() - start.getZ()) <= distance && level.isLoaded(pos),
                    pos -> selector.matches(level.getBlockState(pos)),
                    pos -> {
                        List<BlockPos> neighbors = new ArrayList<>(6);
                        for (Direction direction : Direction.values()) {
                            neighbors.add(pos.relative(direction));
                        }
                        return neighbors;
                    }));
            positions.sort(Comparator.comparingInt((BlockPos pos) -> pos.getY())
                    .thenComparingInt(BlockPos::getX).thenComparingInt(BlockPos::getZ));
            var blocks = positions.stream().map(pos -> WorldInspection.block(level, pos, player)).toList();
            return ActionOutcome.success("Found connected block cluster", Map.of("selector", text,
                    "start", WorldInspection.position(start), "count", blocks.size(),
                    "truncated", blocks.size() >= maximum, "blocks", blocks));
        });
    }
}

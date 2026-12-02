package com.hoyin1600p.cma.actor;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Factories for the {@code actor.*} actions: scripted players on the integrated server of a singleplayer or LAN world
 * hosted by this client. Arguments are validated here, before an action is queued; each operation then runs on the
 * server thread through {@code MinecraftServer.execute} and the action completes once that task has run.
 */
public final class ActorActions {
    public static final String NO_INTEGRATED_SERVER =
            "actors require a singleplayer or LAN world hosted by this client";
    public static final int MAX_WAIT_SECONDS = 600;
    public static final float MAX_TURN_DEGREES_PER_TICK = 180.0F;
    static final int SERVER_TIMEOUT_TICKS = 200;

    @FunctionalInterface
    private interface ServerOperation {
        ActionOutcome run(MinecraftServer server, UUID ownerId);
    }

    private ActorActions() {
    }

    public static ControlAction list() {
        return serverAction("actor.list", "List actors", (server, owner) -> {
            List<Map<String, Object>> actors = ActorDirector.list(server);
            return ActionOutcome.success("Listed " + actors.size() + " actors", Map.of("actors", actors));
        });
    }

    public static ControlAction spawn(String name, Double x, Double y, Double z, Double yaw, Double pitch,
                                      String gameMode) {
        ActorArguments.name(name);
        ActorArguments.Point position = ActorArguments.optionalPoint(x, y, z);
        String mode = ActorArguments.oneOf(gameMode, ActorArguments.GAME_MODES, "gameMode");
        ActorArguments.angle(yaw, ActorArguments.MAX_YAW, "yaw");
        ActorArguments.angle(pitch, ActorArguments.MAX_PITCH, "pitch");
        Float spawnYaw = yaw == null ? null : yaw.floatValue();
        Float spawnPitch = pitch == null ? null : pitch.floatValue();
        return serverAction("actor.spawn", "Spawn actor " + name, (server, owner) -> ActionOutcome.success(
                "Spawned actor " + name,
                ActorDirector.spawn(server, owner, name, position, spawnYaw, spawnPitch, mode)));
    }

    public static ControlAction remove(String name, boolean all) {
        if (all == (name != null)) {
            throw new IllegalArgumentException("give either name or all=true");
        }
        if (name != null) {
            ActorArguments.name(name);
        }
        return serverAction("actor.remove", all ? "Remove every actor" : "Remove actor " + name, (server, owner) -> {
            List<String> removed = ActorDirector.remove(server, name);
            return ActionOutcome.success("Removed " + removed.size() + " actors", Map.of("removed", removed));
        });
    }

    public static ControlAction move(String name, String path, String gait, boolean wait, int timeoutSeconds) {
        ActorArguments.name(name);
        List<ActorArguments.Point> route = ActorArguments.path(path);
        ActorArguments.Gait parsedGait = ActorArguments.gait(gait);
        requireTimeout(timeoutSeconds);
        return action("actor.move", "Move actor " + name + " through " + route.size() + " waypoints",
                ignored -> new ActionExecution() {
                    private ServerTask<Integer> start;
                    private ServerTask<Map<String, Object>> check;
                    private long deadline;

                    @Override
                    public ActionOutcome tick(ControlContext context) {
                        MinecraftServer server = context.minecraft().getSingleplayerServer();
                        if (server == null) {
                            return ActionOutcome.failure(NO_INTEGRATED_SERVER);
                        }
                        if (start == null) {
                            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
                            start = ServerTask.submit(server, () -> ActorDirector.move(server, name, route, parsedGait));
                            return null;
                        }
                        if (!start.done()) {
                            return start.timedOut() ? start.timeoutFailure() : null;
                        }
                        if (start.error() != null) {
                            return ActionOutcome.failure(start.error());
                        }
                        if (!wait) {
                            return ActionOutcome.success(name + " is moving", Map.of("waypoints", route.size()));
                        }
                        return awaitArrival(server);
                    }

                    private ActionOutcome awaitArrival(MinecraftServer server) {
                        if (check != null && check.done()) {
                            if (check.error() != null) {
                                return ActionOutcome.failure(check.error());
                            }
                            Map<String, Object> result = check.value();
                            check = null;
                            if (result != null) {
                                return "arrived".equals(result.get("task"))
                                        ? ActionOutcome.success(name + " arrived", result)
                                        : new ActionOutcome(false, name + " did not arrive: " + result.get("task")
                                        + " " + result.getOrDefault("taskDetail", ""), result);
                            }
                        }
                        if (System.nanoTime() > deadline) {
                            return ActionOutcome.failure(name + " did not arrive within " + timeoutSeconds
                                    + " s; it keeps moving");
                        }
                        if (check == null) {
                            int generation = start.value();
                            check = ServerTask.submit(server, () -> ActorDirector.moveResult(server, name, generation));
                        }
                        return null;
                    }
                });
    }

    public static ControlAction stop(String name) {
        ActorArguments.name(name);
        return serverAction("actor.stop", "Stop actor " + name, (server, owner) ->
                ActionOutcome.success("Stopped " + name, ActorDirector.stop(server, name)));
    }

    public static ControlAction look(String name, Double yaw, Double pitch, Double x, Double y, Double z, UUID entity,
                                     boolean clear, double turnDegreesPerTick) {
        ActorArguments.name(name);
        ActorArguments.Point position = ActorArguments.optionalPoint(x, y, z);
        ActorArguments.angle(yaw, ActorArguments.MAX_YAW, "yaw");
        ActorArguments.angle(pitch, ActorArguments.MAX_PITCH, "pitch");
        int targets = (yaw != null ? 1 : 0) + (position != null ? 1 : 0) + (entity != null ? 1 : 0) + (clear ? 1 : 0);
        if (targets != 1) {
            throw new IllegalArgumentException("give exactly one of yaw (with optional pitch), x/y/z, uuid or clear=true");
        }
        if (pitch != null && yaw == null) {
            throw new IllegalArgumentException("pitch needs yaw");
        }
        if (turnDegreesPerTick <= 0 || turnDegreesPerTick > MAX_TURN_DEGREES_PER_TICK) {
            throw new IllegalArgumentException("turnDegreesPerTick must be above 0 and at most " + MAX_TURN_DEGREES_PER_TICK);
        }
        Float lookYaw = yaw == null ? null : yaw.floatValue();
        Float lookPitch = pitch == null ? null : pitch.floatValue();
        float turnRate = (float) turnDegreesPerTick;
        return serverAction("actor.look", "Point actor " + name + "'s gaze", (server, owner) ->
                ActionOutcome.success(name + " looks", ActorDirector.look(server, name, lookYaw, lookPitch, position,
                        entity, clear, turnRate)));
    }

    public static ControlAction equip(String name, String slot, String item, int count) {
        ActorArguments.name(name);
        String equipmentSlot = ActorArguments.oneOf(slot, ActorArguments.SLOTS, "slot");
        if (item == null || item.isBlank()) {
            throw new IllegalArgumentException("item is required (use air to clear the slot)");
        }
        if (count < 1 || count > 64) {
            throw new IllegalArgumentException("count must be 1..64");
        }
        return serverAction("actor.equip", "Equip actor " + name, (server, owner) ->
                ActionOutcome.success("Equipped " + name, ActorDirector.equip(server, name, equipmentSlot, item, count)));
    }

    public static ControlAction swing(String name, String hand) {
        ActorArguments.name(name);
        ActorArguments.Hand parsedHand = ActorArguments.hand(hand);
        return serverAction("actor.swing", "Swing actor " + name + "'s arm", (server, owner) ->
                ActionOutcome.success(name + " swung", ActorDirector.swing(server, name, parsedHand)));
    }

    public static ControlAction use(String name, String hand, Integer x, Integer y, Integer z, String face) {
        ActorArguments.name(name);
        ActorArguments.Hand parsedHand = ActorArguments.hand(hand);
        if ((x == null) != (y == null) || (y == null) != (z == null)) {
            throw new IllegalArgumentException("x, y and z must be given together");
        }
        BlockPos block = x == null ? null : new BlockPos(x, y, z);
        Direction direction = Direction.byName(face == null ? "" : face.toLowerCase(java.util.Locale.ROOT));
        if (direction == null) {
            throw new IllegalArgumentException("face must be one of down, up, north, south, west, east");
        }
        return serverAction("actor.use", "Use an item as actor " + name, (server, owner) ->
                ActionOutcome.success(name + " used " + (block == null ? "the held item" : "block " + block.toShortString()),
                        ActorDirector.use(server, name, parsedHand, block, direction)));
    }

    public static ControlAction attack(String name, UUID target) {
        ActorArguments.name(name);
        if (target == null) {
            throw new IllegalArgumentException("uuid is required");
        }
        return serverAction("actor.attack", "Attack as actor " + name, (server, owner) ->
                ActionOutcome.success(name + " attacked " + target, ActorDirector.attack(server, name, target)));
    }

    public static ControlAction pose(String name, Boolean sneak, UUID ride, boolean dismount) {
        ActorArguments.name(name);
        if (sneak == null && ride == null && !dismount) {
            throw new IllegalArgumentException("give sneak, ride or dismount=true");
        }
        if (ride != null && dismount) {
            throw new IllegalArgumentException("ride and dismount exclude each other");
        }
        return serverAction("actor.pose", "Pose actor " + name, (server, owner) ->
                ActionOutcome.success("Posed " + name, ActorDirector.pose(server, name, sneak, ride, dismount)));
    }

    public static ControlAction chat(String name, String message) {
        ActorArguments.name(name);
        String text = ActorArguments.chat(message);
        return serverAction("actor.chat", "Chat as actor " + name, (server, owner) ->
                ActionOutcome.success(name + " said " + text, ActorDirector.chat(server, name, text)));
    }

    /** Server thread, from {@code ServerStoppingEvent}: logs actors out before the server saves and kicks players. */
    public static void serverStopping(MinecraftServer server) {
        ActorDirector.serverStopping(server);
    }

    private static void requireTimeout(int timeoutSeconds) {
        if (timeoutSeconds < 1 || timeoutSeconds > MAX_WAIT_SECONDS) {
            throw new IllegalArgumentException("timeoutSeconds must be 1.." + MAX_WAIT_SECONDS);
        }
    }

    private static ControlAction serverAction(String type, String describe, ServerOperation operation) {
        return action(type, describe, ignored -> new ActionExecution() {
            private ServerTask<ActionOutcome> task;

            @Override
            public ActionOutcome tick(ControlContext context) {
                if (task == null) {
                    Minecraft minecraft = context.minecraft();
                    MinecraftServer server = minecraft.getSingleplayerServer();
                    if (server == null) {
                        return ActionOutcome.failure(NO_INTEGRATED_SERVER);
                    }
                    LocalPlayer player = minecraft.player;
                    if (player == null) {
                        return ActionOutcome.failure("no local player");
                    }
                    UUID ownerId = player.getUUID();
                    task = ServerTask.submit(server, () -> operation.run(server, ownerId));
                    return null;
                }
                if (!task.done()) {
                    return task.timedOut() ? task.timeoutFailure() : null;
                }
                return task.error() != null ? ActionOutcome.failure(task.error()) : task.value();
            }
        });
    }

    /** One server-thread task, polled from client ticks. */
    private static final class ServerTask<T> {
        private final CompletableFuture<T> future = new CompletableFuture<>();
        private int waited;

        @FunctionalInterface
        interface Body<T> {
            T run();
        }

        static <T> ServerTask<T> submit(MinecraftServer server, Body<T> body) {
            ServerTask<T> task = new ServerTask<>();
            if (!server.isRunning()) {
                task.future.completeExceptionally(new IllegalStateException("the integrated server is stopping"));
                return task;
            }
            server.execute(() -> {
                try {
                    task.future.complete(body.run());
                } catch (RuntimeException | LinkageError exception) {
                    task.future.completeExceptionally(exception);
                }
            });
            return task;
        }

        boolean done() {
            return future.isDone();
        }

        boolean timedOut() {
            return ++waited > SERVER_TIMEOUT_TICKS;
        }

        ActionOutcome timeoutFailure() {
            return ActionOutcome.failure("the integrated server did not run the actor operation within "
                    + SERVER_TIMEOUT_TICKS + " ticks; it may still run later (is the game paused?)");
        }

        T value() {
            return future.join();
        }

        String error() {
            if (!future.isCompletedExceptionally()) {
                return null;
            }
            try {
                future.join();
                return null;
            } catch (RuntimeException exception) {
                Throwable cause = exception.getCause() == null ? exception : exception.getCause();
                String message = cause.getMessage();
                return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
            }
        }
    }

    @FunctionalInterface
    private interface Starter {
        ActionExecution start(ControlContext context);
    }

    private static ControlAction action(String type, String describe, Starter starter) {
        return new ControlAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return describe;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return starter.start(context);
            }
        };
    }
}

package com.hoyin1600p.cma.actor;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * An actor's movement and gaze, applied on the server thread every tick before the actor's physics step. It turns the
 * actor at a limited rate, walks it through its waypoints and reports progress for {@code actor.move wait=true}.
 */
final class ActorController {
    static final float DEFAULT_TURN_DEGREES_PER_TICK = 15.0F;
    private static final double ARRIVAL_DISTANCE = 0.35;
    private static final double PROGRESS_EPSILON = 0.05;
    private static final int STUCK_TICKS = 100;
    private static final float SNEAK_SPEED = 0.3F;

    enum Task {
        IDLE, MOVING, ARRIVED, STUCK, STOPPED
    }

    private sealed interface LookTarget permits FixedLook, PositionLook, EntityLook {
    }

    private record FixedLook(float yaw, float pitch) implements LookTarget {
    }

    private record PositionLook(Vec3 position) implements LookTarget {
    }

    private record EntityLook(UUID uuid) implements LookTarget {
    }

    private final Deque<Vec3> waypoints = new ArrayDeque<>();
    private ActorArguments.Gait gait = ActorArguments.Gait.WALK;
    private LookTarget lookTarget;
    private float turnDegreesPerTick = DEFAULT_TURN_DEGREES_PER_TICK;
    private boolean crouching;
    private double bestDistance = Double.MAX_VALUE;
    private int ticksWithoutProgress;
    private int moveGeneration;
    private volatile Task task = Task.IDLE;
    private volatile String taskDetail = "";

    /** Replaces the current route; returns the generation that identifies this move for waiters. */
    int move(List<Vec3> route, ActorArguments.Gait newGait) {
        waypoints.clear();
        waypoints.addAll(route);
        gait = newGait;
        resetProgress();
        moveGeneration++;
        setTask(Task.MOVING, waypoints.size() + " waypoints left");
        return moveGeneration;
    }

    void stop() {
        if (!waypoints.isEmpty()) {
            waypoints.clear();
            setTask(Task.STOPPED, "stopped by actor.stop");
        }
    }

    void lookAt(float yaw, float pitch) {
        lookTarget = new FixedLook(yaw, pitch);
    }

    void lookAt(Vec3 position) {
        lookTarget = new PositionLook(position);
    }

    void lookAt(UUID entity) {
        lookTarget = new EntityLook(entity);
    }

    void clearLook() {
        lookTarget = null;
    }

    void crouch(boolean enabled) {
        crouching = enabled;
    }

    void turnRate(float degreesPerTick) {
        turnDegreesPerTick = degreesPerTick;
    }

    int moveGeneration() {
        return moveGeneration;
    }

    Task task() {
        return task;
    }

    /** Server thread, once per tick, before {@code doTick}. */
    void apply(ActorPlayer actor) {
        Vec3 destination = nextDestination(actor);
        float travelYaw = actor.getYRot();
        double directionX = 0;
        double directionZ = 0;
        if (destination != null) {
            double deltaX = destination.x - actor.getX();
            double deltaZ = destination.z - actor.getZ();
            double distance = Math.sqrt(deltaX * deltaX + deltaZ * deltaZ);
            directionX = deltaX / distance;
            directionZ = deltaZ / distance;
            travelYaw = ActorSteering.yawTowards(deltaX, deltaZ);
            trackProgress(actor, distance);
        }
        turn(actor, destination != null, travelYaw);
        steer(actor, destination != null && task == Task.MOVING, directionX, directionZ, destination);
    }

    Map<String, Object> describe() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("task", task.name().toLowerCase(Locale.ROOT));
        data.put("taskDetail", taskDetail);
        data.put("waypointsLeft", waypoints.size());
        data.put("gait", gait.name().toLowerCase(Locale.ROOT));
        data.put("crouching", crouching);
        data.put("turnDegreesPerTick", turnDegreesPerTick);
        data.put("look", describeLook());
        return data;
    }

    private String describeLook() {
        if (lookTarget instanceof FixedLook fixed) {
            return "yaw " + fixed.yaw() + ", pitch " + fixed.pitch();
        }
        if (lookTarget instanceof PositionLook position) {
            return "position " + format(position.position());
        }
        if (lookTarget instanceof EntityLook entity) {
            return "entity " + entity.uuid();
        }
        return "travel direction";
    }

    private Vec3 nextDestination(ActorPlayer actor) {
        while (!waypoints.isEmpty()) {
            Vec3 next = waypoints.peekFirst();
            double deltaX = next.x - actor.getX();
            double deltaZ = next.z - actor.getZ();
            if (deltaX * deltaX + deltaZ * deltaZ > ARRIVAL_DISTANCE * ARRIVAL_DISTANCE) {
                return next;
            }
            waypoints.removeFirst();
            resetProgress();
            if (waypoints.isEmpty()) {
                setTask(Task.ARRIVED, "arrived at " + format(actor.position()));
            } else {
                setTask(Task.MOVING, waypoints.size() + " waypoints left");
            }
        }
        return null;
    }

    private void trackProgress(ActorPlayer actor, double distance) {
        if (distance < bestDistance - PROGRESS_EPSILON) {
            bestDistance = distance;
            ticksWithoutProgress = 0;
            return;
        }
        if (++ticksWithoutProgress >= STUCK_TICKS) {
            waypoints.clear();
            setTask(Task.STUCK, "no progress for " + STUCK_TICKS + " ticks at " + format(actor.position()));
        }
    }

    private void turn(ActorPlayer actor, boolean travelling, float travelYaw) {
        float targetYaw = actor.getYRot();
        float targetPitch = actor.getXRot();
        Vec3 eyes = actor.getEyePosition();
        Vec3 lookPosition = null;
        if (lookTarget instanceof FixedLook fixed) {
            targetYaw = fixed.yaw();
            targetPitch = fixed.pitch();
        } else if (lookTarget instanceof PositionLook position) {
            lookPosition = position.position();
        } else if (lookTarget instanceof EntityLook entityLook) {
            Entity entity = actor.getLevel().getEntity(entityLook.uuid());
            lookPosition = entity == null ? null : entity.getEyePosition();
        } else if (travelling) {
            targetYaw = travelYaw;
            targetPitch = 0;
        }
        if (lookPosition != null) {
            targetYaw = ActorSteering.yawTowards(lookPosition.x - eyes.x, lookPosition.z - eyes.z);
            targetPitch = ActorSteering.pitchTowards(lookPosition.x - eyes.x, lookPosition.y - eyes.y,
                    lookPosition.z - eyes.z);
        }
        float yaw = ActorSteering.approach(actor.getYRot(), targetYaw, turnDegreesPerTick);
        float pitch = actor.getXRot() + Math.max(-turnDegreesPerTick, Math.min(turnDegreesPerTick,
                Math.max(-90.0F, Math.min(90.0F, targetPitch)) - actor.getXRot()));
        actor.setYRot(yaw);
        actor.setXRot(pitch);
        actor.setYHeadRot(yaw);
    }

    private void steer(ActorPlayer actor, boolean moving, double directionX, double directionZ, Vec3 destination) {
        if (!moving) {
            actor.xxa = 0;
            actor.zza = 0;
            actor.setJumping(false);
            actor.setSprinting(false);
            actor.setShiftKeyDown(crouching);
            return;
        }
        ActorSteering.Input input = ActorSteering.inputFor(actor.getYRot(), directionX, directionZ);
        boolean sneaking = crouching || gait == ActorArguments.Gait.SNEAK;
        float scale = sneaking ? SNEAK_SPEED : 1.0F;
        actor.xxa = input.strafe() * scale;
        actor.zza = input.forward() * scale;
        actor.setSprinting(!sneaking && gait == ActorArguments.Gait.SPRINT && input.forward() > 0.8F);
        actor.setShiftKeyDown(sneaking);
        boolean blocked = actor.horizontalCollision && actor.isOnGround();
        boolean swimmingUp = actor.isInWater() && destination.y > actor.getY();
        actor.setJumping(blocked || swimmingUp);
    }

    private void resetProgress() {
        bestDistance = Double.MAX_VALUE;
        ticksWithoutProgress = 0;
    }

    private void setTask(Task newTask, String detail) {
        taskDetail = detail;
        task = newTask;
    }

    private static String format(Vec3 position) {
        return String.format(Locale.ROOT, "%.2f %.2f %.2f", position.x, position.y, position.z);
    }
}

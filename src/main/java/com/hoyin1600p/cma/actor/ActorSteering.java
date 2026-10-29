package com.hoyin1600p.cma.actor;

/**
 * Minecraft yaw and movement-input math for actors. Yaw is in degrees, 0 facing +Z and 90 facing -X; movement input
 * is the entity's strafe ({@code xxa}) and forward ({@code zza}) impulse relative to its yaw.
 */
public final class ActorSteering {
    public record Input(float strafe, float forward) {
    }

    private ActorSteering() {
    }

    public static float yawTowards(double deltaX, double deltaZ) {
        return (float) (Math.toDegrees(Math.atan2(deltaZ, deltaX)) - 90.0);
    }

    public static float pitchTowards(double deltaX, double deltaY, double deltaZ) {
        double horizontal = Math.sqrt(deltaX * deltaX + deltaZ * deltaZ);
        return (float) -Math.toDegrees(Math.atan2(deltaY, horizontal));
    }

    public static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360.0F;
        if (wrapped >= 180.0F) {
            wrapped -= 360.0F;
        }
        if (wrapped < -180.0F) {
            wrapped += 360.0F;
        }
        return wrapped;
    }

    /** Turns {@code current} toward {@code target} along the shorter way by at most {@code maximumStep} degrees. */
    public static float approach(float current, float target, float maximumStep) {
        float difference = wrapDegrees(target - current);
        if (Math.abs(difference) <= maximumStep) {
            return current + difference;
        }
        return current + Math.copySign(maximumStep, difference);
    }

    /**
     * The input that moves an entity facing {@code yaw} along the world direction ({@code directionX},
     * {@code directionZ}), which must be normalised. Inverts the rotation in {@code Entity.getInputVector}.
     */
    public static Input inputFor(float yaw, double directionX, double directionZ) {
        double radians = Math.toRadians(yaw);
        double sin = Math.sin(radians);
        double cos = Math.cos(radians);
        return new Input((float) (directionX * cos + directionZ * sin), (float) (directionZ * cos - directionX * sin));
    }
}

package com.hoyin1600p.cma.edition.world;

/** Horizontal walk measurements, independent of game state. */
public final class MovementMath {
    private MovementMath() {
    }

    public static float cardinalYaw(String direction) {
        return switch (direction) {
            case "north" -> 180.0F;
            case "east" -> -90.0F;
            case "south" -> 0.0F;
            case "west" -> 90.0F;
            default -> throw new IllegalArgumentException("Unknown cardinal direction: " + direction);
        };
    }

    public static Progress progress(double deltaX, double deltaZ, float yaw) {
        double radians = Math.toRadians(yaw);
        double directionX = -Math.sin(radians);
        double directionZ = Math.cos(radians);
        return new Progress(deltaX * directionX + deltaZ * directionZ,
                Math.hypot(deltaX, deltaZ), Math.abs(deltaX * directionZ - deltaZ * directionX));
    }

    public record Progress(double forward, double traveled, double lateral) {
    }
}

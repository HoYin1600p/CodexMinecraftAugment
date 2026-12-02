package com.hoyin1600p.cma.control;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The Minecraft-independent rules of {@code teleport.safe}: which protection to use, the commands it sends, the argument
 * bounds and the warnings about where the player ended up. Shared with the editions, which drive their own clients.
 */
public final class SafeTeleportRules {
    public static final String AUTO = "auto";
    public static final String FLY = "fly";
    public static final String SLOW_FALLING = "slow_falling";
    public static final String NONE = "none";
    // Slow Falling lasts this long; scripts that stay longer re-run the teleport or give it themselves
    public static final int SLOW_FALLING_SECONDS = 60;
    public static final double ARRIVAL_DISTANCE = 1.5D;
    // a settled player more than this far below the target has fallen
    public static final double FALL_TOLERANCE_BLOCKS = 2.0D;
    // how far down the floor is looked for; more open air than this counts as a long drop
    public static final int FLOOR_SEARCH_BLOCKS = 64;
    // ResourceLocation namespace:path without surrounding whitespace or command syntax
    private static final Pattern DIMENSION_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    private SafeTeleportRules() {
    }

    /**
     * The protection actually used: {@code auto} flies only where the game mode flies (creative or spectator) and
     * slow-falls elsewhere, so a survival player whose server lets them fly arrives with ground physics (step-up).
     */
    public static String chooseSafety(String requested, boolean mayFly, boolean flyingGameMode) {
        String value = requested == null ? AUTO : requested.toLowerCase(Locale.ROOT);
        return switch (value) {
            case AUTO -> mayFly && flyingGameMode ? FLY : SLOW_FALLING;
            case FLY -> {
                if (!mayFly) {
                    throw new IllegalArgumentException("safety=fly needs a player who may fly (creative or spectator); use slow_falling or auto");
                }
                yield FLY;
            }
            case SLOW_FALLING, NONE -> value;
            default -> throw new IllegalArgumentException("safety must be auto, fly, slow_falling or none, got " + requested);
        };
    }

    /**
     * Whether the teleport goes on without protection when the server refuses the Slow Falling effect (a permission
     * plugin can deny {@code /effect give} while {@code /tp} is allowed). Only {@code auto} goes on; an explicit
     * {@code slow_falling} request fails instead.
     */
    public static boolean continuesWithoutSlowFalling(String requested) {
        return requested == null || AUTO.equals(requested.toLowerCase(Locale.ROOT));
    }

    public static String slowFallingRefusedWarning(String reason) {
        return "the server refused Slow Falling (" + reason + "): teleported without fall protection";
    }

    /** Whether a game mode flies by itself (creative or spectator), by its {@code GameType} name. */
    public static boolean isFlyingGameMode(String gameModeName) {
        return "creative".equals(gameModeName) || "spectator".equals(gameModeName);
    }

    /**
     * Whether the Slow Falling protection ends a flight the player already had (an earlier {@code safety=fly}, or flight
     * they turned on): outside creative or spectator it would leave them without step-up and off the ground.
     */
    public static boolean shouldEndFlight(String safety, boolean flyingGameMode, boolean flying) {
        return SLOW_FALLING.equals(safety) && !flyingGameMode && flying;
    }

    /**
     * What the agent should know about where the player ended up; empty when nothing is wrong.
     *
     * @param leftFlying the player is still flying at the end outside creative or spectator
     */
    public static List<String> warnings(
            String safety, boolean leftFlying, boolean overVoid, boolean floorKnown, int airBelow, double fellBlocks,
            double damage
    ) {
        List<String> warnings = new ArrayList<>();
        if (leftFlying) {
            warnings.add("left flying outside creative or spectator: no step-up and not on the ground until the flight ends");
        }
        if (overVoid) {
            warnings.add("nothing solid below down to the bottom of the world (void)");
        }
        else if (!floorKnown && airBelow >= FLOOR_SEARCH_BLOCKS) {
            warnings.add("no floor within " + FLOOR_SEARCH_BLOCKS + " blocks below");
        }
        else if (!floorKnown) {
            warnings.add("the blocks below are not loaded yet");
        }
        if (airBelow > 0 && !FLY.equals(safety)) {
            warnings.add(airBelow + " open blocks below the feet: the player will drop when the protection ends");
        }
        if (fellBlocks > FALL_TOLERANCE_BLOCKS) {
            warnings.add(String.format(Locale.ROOT, "fell %.1f blocks below the target", fellBlocks));
        }
        if (damage > 0.0D) {
            warnings.add(String.format(Locale.ROOT, "took %.1f damage", damage));
        }
        return warnings;
    }

    public static String validateDimension(String dimension) {
        if (dimension == null || dimension.isEmpty()) {
            return "";
        }
        if (!DIMENSION_ID.matcher(dimension).matches()) {
            throw new IllegalArgumentException(
                    "dimension must be a valid resource location (namespace:path), got " + dimension);
        }
        return dimension;
    }

    public static String teleportCommand(String dimension, double x, double y, double z, float yaw, float pitch) {
        String tp = String.format(Locale.ROOT, "tp @s %.6f %.6f %.6f %.3f %.3f", x, y, z, yaw, pitch);
        String validated = validateDimension(dimension);
        return validated.isEmpty() ? "/" + tp : "/execute in " + validated + " run " + tp;
    }

    public static String slowFallingCommand() {
        return String.format(Locale.ROOT, "/effect give @s minecraft:slow_falling %d 0 true", SLOW_FALLING_SECONDS);
    }

    public static int settleTicks(int requested) {
        return Math.max(0, Math.min(200, requested));
    }

    public static int timeoutTicks(int requested) {
        return Math.max(20, Math.min(1200, requested));
    }

    public static String description(double x, double y, double z, String dimension) {
        return String.format(Locale.ROOT, "Teleport safely to %.2f %.2f %.2f%s", x, y, z,
                dimension == null || dimension.isBlank() ? "" : " in " + dimension);
    }

    /** Whether the player is at the target: within {@link #ARRIVAL_DISTANCE} and, when one was given, in its dimension. */
    public static boolean arrived(String targetDimension, String currentDimension, double distanceToTarget) {
        boolean rightDimension = targetDimension == null || targetDimension.isBlank()
                || targetDimension.trim().equals(currentDimension);
        return rightDimension && distanceToTarget <= ARRIVAL_DISTANCE;
    }
}

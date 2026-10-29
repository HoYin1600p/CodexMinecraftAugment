package com.hoyin1600p.cma.actor;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validation of {@code actor.*} arguments; runs before an action is queued, without Minecraft. */
public final class ActorArguments {
    public static final int MAX_ACTORS = 64;
    public static final int MAX_WAYPOINTS = 64;
    public static final int MAX_CHAT_LENGTH = 256;
    public static final double MAX_COORDINATE = 30_000_000;
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

    public enum Gait {
        WALK, SPRINT, SNEAK
    }

    public enum Hand {
        MAIN, OFF
    }

    public record Point(double x, double y, double z) {
    }

    private ActorArguments() {
    }

    public static String name(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("actor name must be 3 to 16 letters, digits or underscores");
        }
        return name;
    }

    /** The offline-mode UUID vanilla derives from a player name ({@code Player.createPlayerUUID}). */
    public static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /** Parses {@code "x y z; x y z"} (commas also separate numbers) into at most {@link #MAX_WAYPOINTS} points. */
    public static List<Point> path(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("path needs at least one waypoint: \"x y z; x y z\"");
        }
        List<Point> points = new ArrayList<>();
        for (String waypoint : path.split(";")) {
            if (waypoint.isBlank()) {
                continue;
            }
            String[] parts = waypoint.trim().split("[\\s,]+");
            if (parts.length != 3) {
                throw new IllegalArgumentException("waypoint \"" + waypoint.trim() + "\" needs exactly x, y and z");
            }
            points.add(point(number(parts[0]), number(parts[1]), number(parts[2])));
        }
        if (points.isEmpty()) {
            throw new IllegalArgumentException("path needs at least one waypoint: \"x y z; x y z\"");
        }
        if (points.size() > MAX_WAYPOINTS) {
            throw new IllegalArgumentException("path has " + points.size() + " waypoints; the limit is " + MAX_WAYPOINTS);
        }
        return List.copyOf(points);
    }

    public static Point point(double x, double y, double z) {
        for (double value : new double[]{x, y, z}) {
            if (!Double.isFinite(value) || Math.abs(value) > MAX_COORDINATE) {
                throw new IllegalArgumentException("coordinates must be finite and within " + (long) MAX_COORDINATE);
            }
        }
        return new Point(x, y, z);
    }

    /** All three coordinates or none. */
    public static Point optionalPoint(Double x, Double y, Double z) {
        if (x == null && y == null && z == null) {
            return null;
        }
        if (x == null || y == null || z == null) {
            throw new IllegalArgumentException("x, y and z must be given together");
        }
        return point(x, y, z);
    }

    public static final List<String> GAME_MODES = List.of("survival", "creative", "adventure", "spectator");
    public static final List<String> SLOTS = List.of("mainhand", "offhand", "head", "chest", "legs", "feet");

    public static final double MAX_YAW = 360;
    public static final double MAX_PITCH = 90;

    /** Null passes; otherwise the angle must be finite and within plus or minus {@code limit} degrees. */
    public static void angle(Double degrees, double limit, String field) {
        if (degrees != null && (!Double.isFinite(degrees) || Math.abs(degrees) > limit)) {
            throw new IllegalArgumentException(field + " must be between -" + (int) limit + " and " + (int) limit);
        }
    }

    public static String oneOf(String value, List<String> options, String field) {
        String normalized = value == null ? "" : value.toLowerCase(Locale.ROOT);
        if (!options.contains(normalized)) {
            throw new IllegalArgumentException(field + " must be one of " + options);
        }
        return normalized;
    }

    public static Gait gait(String gait) {
        return parse(Gait.class, gait, "gait");
    }

    public static Hand hand(String hand) {
        return parse(Hand.class, hand, "hand");
    }

    public static String chat(String message) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message must not be empty");
        }
        if (message.length() > MAX_CHAT_LENGTH) {
            throw new IllegalArgumentException("message is longer than " + MAX_CHAT_LENGTH + " characters");
        }
        for (int index = 0; index < message.length(); index++) {
            if (Character.isISOControl(message.charAt(index))) {
                throw new IllegalArgumentException("message contains control characters");
            }
        }
        return message;
    }

    private static double number(String text) {
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("\"" + text + "\" is not a number");
        }
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        try {
            return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException exception) {
            List<String> options = new ArrayList<>();
            for (E option : type.getEnumConstants()) {
                options.add(option.name().toLowerCase(Locale.ROOT));
            }
            throw new IllegalArgumentException(field + " must be one of " + options);
        }
    }
}

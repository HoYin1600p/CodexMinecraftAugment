package com.hoyin1600p.cma.vault;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure Vault Hunters arithmetic with no Vault or Minecraft types, so it is unit-testable: region grid math (the
 * Vault's {@code RegionPos.ofBlockPos} floor division and {@code GridGenerator} block bounds), clock time-left and
 * time edits, the cake objective state and the vault portal frame built around a player.
 */
public final class VaultMath {
    public static final int TICKS_PER_SECOND = 20;
    public static final int MAX_TIME_SECONDS = 86_400;

    private VaultMath() {
    }

    /** Region coordinate of a block coordinate, floor division as {@code RegionPos.ofBlockPos} does it. */
    public static int regionOf(int block, int cellSize) {
        requireCell(cellSize);
        return Math.floorDiv(block, cellSize);
    }

    /** Inclusive block bounds of a region on both horizontal axes; every Y belongs to the region. */
    public static Bounds bounds(int regionX, int regionZ, int cellX, int cellZ) {
        requireCell(cellX);
        requireCell(cellZ);
        long minX = (long) regionX * cellX;
        long minZ = (long) regionZ * cellZ;
        long maxX = minX + cellX - 1L;
        long maxZ = minZ + cellZ - 1L;
        if (minX < Integer.MIN_VALUE || maxX > Integer.MAX_VALUE || minZ < Integer.MIN_VALUE || maxZ > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Region is outside the integer block range");
        }
        return new Bounds((int) minX, (int) minZ, (int) maxX, (int) maxZ);
    }

    /** Block column at the centre of a region (lower middle for even cell sizes). */
    public static int centre(int region, int cellSize) {
        requireCell(cellSize);
        return region * cellSize + cellSize / 2;
    }

    private static void requireCell(int cellSize) {
        if (cellSize <= 0) {
            throw new IllegalArgumentException("Vault cell size must be positive: " + cellSize);
        }
    }

    public record Bounds(int minX, int minZ, int maxX, int maxZ) {
        public boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }

        public Map<String, Object> data() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("minX", minX);
            data.put("maxX", maxX);
            data.put("minZ", minZ);
            data.put("maxZ", maxZ);
            data.put("allY", true);
            return data;
        }
    }

    public enum ClockKind {
        /** {@code TickTimer} (and {@code TimeTrialTimer}): counts DISPLAY_TIME down. */
        TIMER,
        /** {@code TickStopwatch}: counts up to LIMIT. */
        STOPWATCH,
        /** Any other clock implementation; time edits are refused. */
        OTHER;

        public String label() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /**
     * Ticks left before the clock runs out: DISPLAY_TIME for a timer, LIMIT - LOGICAL_TIME for a stopwatch (the formula
     * {@code DeathObjective} uses). {@code null} when the value cannot be derived.
     */
    public static Integer timeLeft(ClockKind kind, Integer displayTime, Integer logicalTime, Integer limit) {
        return switch (kind) {
            case TIMER -> displayTime;
            case STOPWATCH -> limit == null || logicalTime == null ? null : saturate((long) limit - logicalTime);
            case OTHER -> null;
        };
    }

    /**
     * Plans a time edit. {@code add} changes the time left by {@code seconds} (may be negative); otherwise the time left
     * becomes {@code seconds}. The new time left never goes below zero. Timers write DISPLAY_TIME; stopwatches write
     * LIMIT so that LIMIT - LOGICAL_TIME equals the new time left.
     */
    public static TimeEdit planTimeEdit(ClockKind kind, Integer displayTime, Integer logicalTime, Integer limit,
                                        boolean add, int seconds) {
        if (Math.abs((long) seconds) > MAX_TIME_SECONDS) {
            throw new IllegalArgumentException("seconds must be within -" + MAX_TIME_SECONDS + ".." + MAX_TIME_SECONDS);
        }
        if (!add && seconds < 0) {
            throw new IllegalArgumentException("A set time cannot be negative");
        }
        Integer oldLeft = timeLeft(kind, displayTime, logicalTime, limit);
        if (oldLeft == null) {
            throw new IllegalStateException(kind == ClockKind.OTHER
                    ? "unsupported vault clock type"
                    : "vault clock is missing the value needed to compute time left");
        }
        long requested = add ? (long) oldLeft + (long) seconds * TICKS_PER_SECOND : (long) seconds * TICKS_PER_SECOND;
        boolean clamped = requested < 0;
        int newLeft = saturate(Math.max(0L, requested));
        return switch (kind) {
            case TIMER -> new TimeEdit("display_time", displayTime, newLeft, oldLeft, newLeft, clamped);
            case STOPWATCH -> {
                int newLimit = saturate((long) logicalTime + newLeft);
                yield new TimeEdit("limit", limit, newLimit, oldLeft, newLimit - logicalTime, clamped);
            }
            case OTHER -> throw new IllegalStateException("unsupported vault clock type");
        };
    }

    public record TimeEdit(String field, int oldValue, int newValue, int oldTimeLeftTicks, int newTimeLeftTicks,
                           boolean clamped) {
        public Map<String, Object> data() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("field", field);
            data.put("oldValue", oldValue);
            data.put("newValue", newValue);
            data.put("oldTimeLeftTicks", oldTimeLeftTicks);
            data.put("oldTimeLeftSeconds", seconds(oldTimeLeftTicks));
            data.put("newTimeLeftTicks", newTimeLeftTicks);
            data.put("newTimeLeftSeconds", seconds(newTimeLeftTicks));
            data.put("clampedAtZero", clamped);
            return data;
        }
    }

    public static double seconds(int ticks) {
        return ticks / (double) TICKS_PER_SECOND;
    }

    static int saturate(long value) {
        return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, value));
    }

    /**
     * Cake objective state from client-synced values: complete once COUNT reaches a finite TARGET, ready while
     * CAKE_POS is set, generating while only the next cake region is known (PENDING_CAKE_REGION_*, W/R builds), and
     * none otherwise.
     */
    public static String cakeState(boolean hasObjective, boolean hasCakePos, boolean hasPendingRegion,
                                   Integer count, Integer target) {
        if (!hasObjective) {
            return "none";
        }
        if (target != null && count != null && count >= target) {
            return "complete";
        }
        if (hasCakePos) {
            return "ready";
        }
        return hasPendingRegion ? "generating" : "none";
    }

    /** Main-objective completion rule, chosen from the objective's type and the allowlisted keys it declares. */
    public enum CompletionRule {
        COUNT_TO_TARGET("set COUNT to TARGET"),
        INFINITE_CAKE("set TARGET to COUNT and add every runner to the crake pedestal COMPLETED_PLAYERS"),
        COMPLETED_PLAYERS("add every runner to COMPLETED_PLAYERS"),
        BOSS_DEAD("set BOSS_DEAD"),
        GOALS("set every goal CURRENT to its TOTAL/TARGET"),
        TILES("set every scavenger bingo tile CURRENT to its TOTAL"),
        BINGO_BOARD("settle every square and line of the bingo board"),
        UNSUPPORTED("unsupported");

        private final String description;

        CompletionRule(String description) {
            this.description = description;
        }

        public String description() {
            return description;
        }
    }

    public static CompletionRule completionRule(String typeId, java.util.Set<String> declaredKeys, boolean targetPresent) {
        String type = typeId == null ? "" : typeId;
        if (type.equals("the_vault:cake")) {
            return targetPresent ? CompletionRule.COUNT_TO_TARGET : CompletionRule.INFINITE_CAKE;
        }
        if (declaredKeys.contains("COUNT") && declaredKeys.contains("TARGET") && targetPresent) {
            return CompletionRule.COUNT_TO_TARGET;
        }
        if (declaredKeys.contains("COMPLETED_PLAYERS")) {
            return CompletionRule.COMPLETED_PLAYERS;
        }
        if (declaredKeys.contains("BOSS_DEAD")) {
            return CompletionRule.BOSS_DEAD;
        }
        if (declaredKeys.contains("GOALS") && (type.equals("the_vault:scavenger") || type.equals("the_vault:elixir"))) {
            return CompletionRule.GOALS;
        }
        if (declaredKeys.contains("TILES") && type.equals("the_vault:scavenger_bingo")) {
            return CompletionRule.TILES;
        }
        if (declaredKeys.contains("TASK") && type.equals("the_vault:bingo")) {
            return CompletionRule.BINGO_BOARD;
        }
        return CompletionRule.UNSUPPORTED;
    }

    /** A block position, kept as plain integers so the portal geometry stays testable without Minecraft. */
    public record Cell(int x, int y, int z) {
    }

    /**
     * A vault portal frame built around a player standing at {@code feet}: a two-wide, three-tall opening holding the feet
     * cell and the cell to the player's right, closed by a one-block border whose bottom bar is under the player's feet.
     * {@code axis} is the horizontal axis the opening runs along ({@code x} or {@code z}).
     */
    public record PortalFrame(Cell feet, Cell below, String axis, List<Cell> frame, List<Cell> opening) {
    }

    public static final int PORTAL_OPENING_WIDTH = 2;
    public static final int PORTAL_OPENING_HEIGHT = 3;

    /**
     * Plans the frame for a player at the given block facing {@code yaw} (Minecraft degrees: 0 south, 90 west, 180 north,
     * 270 east). The opening extends to the player's right, so the player stands in its left column looking through it.
     */
    public static PortalFrame portalFrame(int x, int y, int z, float yaw) {
        int quadrant = Math.floorMod(Math.round(yaw / 90.0F), 4);
        int[][] facings = {{0, 1}, {-1, 0}, {0, -1}, {1, 0}};
        int facingX = facings[quadrant][0];
        int facingZ = facings[quadrant][1];
        int rightX = -facingZ;
        int rightZ = facingX;
        List<Cell> frame = new ArrayList<>();
        List<Cell> opening = new ArrayList<>();
        for (int column = -1; column <= PORTAL_OPENING_WIDTH; column++) {
            for (int row = -1; row <= PORTAL_OPENING_HEIGHT; row++) {
                Cell cell = new Cell(x + rightX * column, y + row, z + rightZ * column);
                boolean border = column == -1 || column == PORTAL_OPENING_WIDTH || row == -1 || row == PORTAL_OPENING_HEIGHT;
                (border ? frame : opening).add(cell);
            }
        }
        return new PortalFrame(new Cell(x, y, z), new Cell(x, y - 1, z), rightX != 0 ? "x" : "z", List.copyOf(frame),
                List.copyOf(opening));
    }
}

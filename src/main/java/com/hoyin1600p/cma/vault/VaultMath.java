package com.hoyin1600p.cma.vault;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure Vault Hunters arithmetic with no Vault or Minecraft types, so it is unit-testable: region grid math (the
 * Vault's {@code RegionPos.ofBlockPos} floor division and {@code GridGenerator} block bounds), clock time-left and
 * time edits, and the cake objective state.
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
        return CompletionRule.UNSUPPORTED;
    }
}

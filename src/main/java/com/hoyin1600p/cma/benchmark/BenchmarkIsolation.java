package com.hoyin1600p.cma.benchmark;

/** A scoped lease, not a persistent change to the user's observation/defense settings. */
public final class BenchmarkIsolation {
    private static volatile boolean owned;
    private static volatile boolean measuring;
    private BenchmarkIsolation() { }
    public static void acquire() { owned = true; measuring = false; }
    public static void measuring(boolean value) { measuring = value; }
    public static void release() { measuring = false; owned = false; }
    public static boolean owned() { return owned; }
    public static boolean measuring() { return measuring; }
    public static boolean allowsCapture(String reason) {
        return !owned || (!measuring && reason != null && reason.startsWith("benchmark:"));
    }
}

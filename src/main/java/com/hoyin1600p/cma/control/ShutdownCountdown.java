package com.hoyin1600p.cma.control;

/** Pure monotonic-clock state used by the client shutdown acknowledgement window. */
final class ShutdownCountdown {
    static final long CRASH_RETRY_NANOS = 5_000_000_000L;
    static final int MAX_CRASH_RETRIES = 3;

    private boolean armed;
    private long deadline;
    private boolean stopping;
    private long stopRequestedAt;
    private int retries;

    void arm(long now) { deadline = now + 2_000_000_000L; armed = true; stopping = false; retries = 0; }
    void cancel() { armed = false; stopping = false; }
    boolean poll(long now, boolean worldPresent) {
        if (!armed) return false;
        if (worldPresent) { cancel(); return false; }
        if (now - deadline < 0) return false;
        armed = false;
        stopping = true;
        stopRequestedAt = now;
        return true;
    }

    /**
     * A crash while the integrated server stops can leave the client open on a crash-handler screen (for example
     * NotEnoughCrashes) after shutdown was requested. Request normal shutdown again, a bounded number of times.
     */
    boolean retryAfterCrash(long now, boolean crashScreen) {
        if (!stopping || !crashScreen || retries >= MAX_CRASH_RETRIES) return false;
        if (now - stopRequestedAt - CRASH_RETRY_NANOS < 0) return false;
        retries++;
        stopRequestedAt = now;
        return true;
    }

    int retries() { return retries; }

    static boolean isCrashScreen(String className) {
        if (className == null || className.isEmpty()) return false;
        return className.substring(className.lastIndexOf('.') + 1).contains("Crash");
    }
}

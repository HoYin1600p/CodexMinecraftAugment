package com.hoyin1600p.cma.control;

/** Pure monotonic-clock state used by the client shutdown acknowledgement window. */
final class ShutdownCountdown {
    private boolean armed;
    private long deadline;

    void arm(long now) { deadline = now + 2_000_000_000L; armed = true; }
    void cancel() { armed = false; }
    boolean poll(long now, boolean worldPresent) {
        if (!armed) return false;
        if (worldPresent) { cancel(); return false; }
        if (now - deadline < 0) return false;
        cancel();
        return true;
    }
}

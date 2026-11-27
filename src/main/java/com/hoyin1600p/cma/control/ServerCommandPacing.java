package com.hoyin1600p.cma.control;

/**
 * Keeps commands sent to a remote server at least {@link #MIN_SPACING_NANOS} apart. Velocity (3.3 and later) drops a
 * player's command that arrives within {@code command-rate-limit} (50 ms by default) of the previous one without any
 * reply, so two commands sent in one client tick through a proxy run only the first. The integrated server has no
 * proxy and is not paced. Minecraft-independent: every edition compiles this one source.
 */
public final class ServerCommandPacing {
    /** Twice Velocity's default limit, so client tick jitter cannot bring two commands closer than 50 ms. */
    public static final long MIN_SPACING_NANOS = 100_000_000L;

    private static long lastSentNanos;
    private static boolean sentAny;

    private ServerCommandPacing() {
    }

    /** Whether a command may be sent to a remote server now. */
    public static synchronized boolean ready(long nowNanos) {
        return !sentAny || spacingElapsed(lastSentNanos, nowNanos);
    }

    /** Records a command packet sent to the server. */
    public static synchronized void recordSent(long nowNanos) {
        lastSentNanos = nowNanos;
        sentAny = true;
    }

    static boolean spacingElapsed(long lastSent, long now) {
        return now - lastSent >= MIN_SPACING_NANOS;
    }

    static synchronized void resetForTests() {
        sentAny = false;
        lastSentNanos = 0L;
    }
}

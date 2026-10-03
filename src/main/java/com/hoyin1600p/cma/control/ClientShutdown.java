package com.hoyin1600p.cma.control;

import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** A short acknowledgement window before Minecraft's normal shutdown. Never kills the JVM. */
public final class ClientShutdown {
    private static final Logger LOGGER = LogManager.getLogger("cma/shutdown");
    private static final ShutdownCountdown COUNTDOWN = new ShutdownCountdown();

    private ClientShutdown() { }

    public static void schedule() { COUNTDOWN.arm(System.nanoTime()); }

    public static void cancel() { COUNTDOWN.cancel(); }

    public static void tick(Minecraft minecraft) {
        long now = System.nanoTime();
        if (COUNTDOWN.poll(now, minecraft.level != null || minecraft.player != null
                || minecraft.getSingleplayerServer() != null)) {
            minecraft.stop();
            return;
        }
        String screen = minecraft.screen == null ? "" : minecraft.screen.getClass().getName();
        if (COUNTDOWN.retryAfterCrash(now, ShutdownCountdown.isCrashScreen(screen))) {
            LOGGER.warn("Client shutdown was interrupted by crash screen {}; requesting normal shutdown again (retry {} of {}). "
                    + "Check crash-reports for the cause.", screen, COUNTDOWN.retries(), ShutdownCountdown.MAX_CRASH_RETRIES);
            minecraft.stop();
        }
    }
}

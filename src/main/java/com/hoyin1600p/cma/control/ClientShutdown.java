package com.hoyin1600p.cma.control;

import net.minecraft.client.Minecraft;

/** A short acknowledgement window before Minecraft's normal shutdown. Never kills the JVM. */
public final class ClientShutdown {
    private static final ShutdownCountdown COUNTDOWN = new ShutdownCountdown();

    private ClientShutdown() { }

    public static void schedule() { COUNTDOWN.arm(System.nanoTime()); }

    public static void cancel() { COUNTDOWN.cancel(); }

    public static void tick(Minecraft minecraft) {
        if (COUNTDOWN.poll(System.nanoTime(), minecraft.level != null || minecraft.player != null
                || minecraft.getSingleplayerServer() != null)) {
            minecraft.stop();
        }
    }
}

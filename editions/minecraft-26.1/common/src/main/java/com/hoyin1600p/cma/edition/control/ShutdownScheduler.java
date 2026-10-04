package com.hoyin1600p.cma.edition.control;

import net.minecraft.client.Minecraft;

/** Defers {@link Minecraft#stop()} so a client.quit result can reach the caller before the process exits. */
public final class ShutdownScheduler {
    private int ticksUntilStop = -1;

    public void requestStop(int delayTicks) {
        if (delayTicks < 0) {
            throw new IllegalArgumentException("delayTicks must not be negative");
        }
        ticksUntilStop = delayTicks;
    }

    public boolean pending() {
        return ticksUntilStop >= 0;
    }

    public void tick(Minecraft minecraft) {
        if (ticksUntilStop < 0) {
            return;
        }
        if (ticksUntilStop-- == 0) {
            minecraft.stop();
        }
    }
}

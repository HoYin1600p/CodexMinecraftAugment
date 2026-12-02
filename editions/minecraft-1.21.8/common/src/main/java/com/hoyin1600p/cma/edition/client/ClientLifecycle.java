package com.hoyin1600p.cma.edition.client;

import com.hoyin1600p.cma.edition.CmaClientCore;
import net.minecraft.client.Minecraft;

/** Shutdown callback for loaders without Fabric's client lifecycle events. */
public final class ClientLifecycle {
    private static CmaClientCore core;
    private ClientLifecycle() { }
    public static void attach(CmaClientCore client) { core = client; }
    public static void stop(Minecraft minecraft) {
        CmaClientCore current = core;
        core = null;
        if (current != null) current.onClientStopping(minecraft);
    }
}

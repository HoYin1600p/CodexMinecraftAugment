package com.hoyin1600p.cma.fabric.control;

import net.minecraft.client.Minecraft;

import java.nio.file.Path;
import java.util.Objects;

public record ActionContext(
        Minecraft minecraft,
        HeldKeys heldKeys,
        ChatFeed chatFeed,
        Path screenshotDirectory,
        ShutdownScheduler shutdownScheduler
) {
    public ActionContext {
        Objects.requireNonNull(minecraft, "minecraft");
        Objects.requireNonNull(heldKeys, "heldKeys");
        Objects.requireNonNull(chatFeed, "chatFeed");
        Objects.requireNonNull(screenshotDirectory, "screenshotDirectory");
        Objects.requireNonNull(shutdownScheduler, "shutdownScheduler");
    }
}

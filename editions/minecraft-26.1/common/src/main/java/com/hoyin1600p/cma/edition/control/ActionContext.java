package com.hoyin1600p.cma.edition.control;

import com.hoyin1600p.cma.edition.EditionPlatform;
import net.minecraft.client.Minecraft;

import java.nio.file.Path;
import java.util.Objects;

public record ActionContext(
        Minecraft minecraft,
        EditionPlatform platform,
        HeldKeys heldKeys,
        ChatFeed chatFeed,
        Path screenshotDirectory,
        ShutdownScheduler shutdownScheduler
) {
    public ActionContext {
        Objects.requireNonNull(minecraft, "minecraft");
        Objects.requireNonNull(platform, "platform");
        Objects.requireNonNull(heldKeys, "heldKeys");
        Objects.requireNonNull(chatFeed, "chatFeed");
        Objects.requireNonNull(screenshotDirectory, "screenshotDirectory");
        Objects.requireNonNull(shutdownScheduler, "shutdownScheduler");
    }
}

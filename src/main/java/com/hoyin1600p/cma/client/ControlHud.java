package com.hoyin1600p.cma.client;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.config.CmaConfig;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RenderGameOverlayEvent;

public final class ControlHud {
    private static final int ACTIVE_GREEN = 0x55FF55;

    public void render(RenderGameOverlayEvent.Post event) {
        if (event.getType() != RenderGameOverlayEvent.ElementType.ALL) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (!CmaConfig.CONTROL_HUD_ENABLED.get() || minecraft.options.hideGui || !isControlling()) {
            return;
        }
        String detail = CodexMinecraftAugment.control().activeActionType();
        if (detail.isBlank() && CodexMinecraftAugment.control().ownership().occupied()) {
            detail = CodexMinecraftAugment.control().ownership().releasing() ? "cleanup pending" : "background owner; click/key to take over";
        }
        if (detail.isBlank()) {
            detail = CodexMinecraftAugment.tasks().activeName();
        }
        if (detail.isBlank() && CodexMinecraftAugment.defense().isActive()) {
            detail = "defense";
        }
        String text = detail.isBlank() ? "CMA CONTROL" : "CMA CONTROL: " + detail;
        int x = event.getWindow().getGuiScaledWidth() - minecraft.font.width(text) - 4;
        minecraft.font.drawShadow(event.getMatrixStack(), text, Math.max(4, x), 4, ACTIVE_GREEN);
    }

    private static boolean isControlling() {
        return CodexMinecraftAugment.control().isControlling()
                || CodexMinecraftAugment.control().ownership().occupied()
                || CodexMinecraftAugment.tasks().isActive()
                || CodexMinecraftAugment.defense().isActive()
                || CodexMinecraftAugment.baritone().status().pathing();
    }
}

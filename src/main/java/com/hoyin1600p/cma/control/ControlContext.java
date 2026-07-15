package com.hoyin1600p.cma.control;

import net.minecraft.client.Minecraft;

public record ControlContext(Minecraft minecraft, InputController inputs) {
    public ControlContext {
        if (minecraft == null || inputs == null) {
            throw new IllegalArgumentException("Control context values cannot be null");
        }
    }
}

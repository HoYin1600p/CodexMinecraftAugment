package com.hoyin1600p.cma.control;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The Minecraft-independent rules of {@code client.gui_scale}: 0 is Auto and any other scale must not exceed the largest
 * one the current framebuffer allows, which is the top of vanilla's GUI Scale option. Shared with the editions.
 */
public final class GuiScaleRules {
    public static final int AUTO = 0;
    public static final String DESCRIPTION = "Set and persist the GUI scale and resize the GUI at once, like the vanilla "
            + "GUI Scale option, also when a mod (Sodium, Embeddium) replaces Video Settings. A scale above the largest one "
            + "the framebuffer allows is rejected with that maximum. Returns before, scale, maxScale and viewport "
            + "(the keys screen.inspect returns).";
    public static final String SCALE_DESCRIPTION = "GUI scale; 0 is Auto.";

    private GuiScaleRules() {
    }

    public static Optional<String> rejection(int requestedScale, int maximumScale, int framebufferWidth, int framebufferHeight) {
        if (requestedScale < AUTO) {
            return Optional.of("GUI scale must be 0 (Auto) or 1.." + maximumScale + ", got " + requestedScale);
        }
        if (requestedScale > maximumScale) {
            return Optional.of("GUI scale " + requestedScale + " is above the maximum " + maximumScale + " for the "
                    + framebufferWidth + "x" + framebufferHeight + " framebuffer; use 0 (Auto) or 1.." + maximumScale);
        }
        return Optional.empty();
    }

    /** The same keys {@code screen.inspect} returns in {@code viewport}. */
    public static Map<String, Object> viewport(int framebufferWidth, int framebufferHeight, int guiWidth, int guiHeight,
                                               Number guiScale) {
        Map<String, Object> viewport = new LinkedHashMap<>();
        viewport.put("framebufferWidth", framebufferWidth);
        viewport.put("framebufferHeight", framebufferHeight);
        viewport.put("guiWidth", guiWidth);
        viewport.put("guiHeight", guiHeight);
        viewport.put("guiScale", guiScale);
        return viewport;
    }
}

package com.hoyin1600p.cma.edition.mixin.observation;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Placeholder for the window-space xpos()/ypos() hover hooks of Minecraft 26.1-26.3. Minecraft 26.4 removed xpos() and
 * ypos() from MouseHandler; {@link HoverPointerMixin} already overrides getScaledXPos/getScaledYPos.
 */
@Mixin(MouseHandler.class)
public abstract class MouseObservationInputMixin {
}

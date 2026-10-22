package com.hoyin1600p.cma.edition.mixin.observation;

import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Text, position and colour of a submitted GUI text state (public in 26.1.2, private since 26.2). */
@Mixin(GuiTextRenderState.class)
public interface GuiTextRenderStateAccessor {
    @Accessor("text")
    FormattedCharSequence cma$text();

    @Accessor("x")
    int cma$x();

    @Accessor("y")
    int cma$y();

    @Accessor("color")
    int cma$color();
}

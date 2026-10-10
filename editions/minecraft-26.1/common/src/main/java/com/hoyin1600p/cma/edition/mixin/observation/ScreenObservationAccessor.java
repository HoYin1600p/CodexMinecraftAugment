package com.hoyin1600p.cma.edition.mixin.observation;

import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(Screen.class)
public interface ScreenObservationAccessor {
    @Accessor("renderables")
    List<Renderable> cma$observationRenderables();
}

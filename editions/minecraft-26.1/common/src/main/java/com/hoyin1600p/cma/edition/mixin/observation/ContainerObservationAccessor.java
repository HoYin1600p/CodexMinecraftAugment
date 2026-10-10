package com.hoyin1600p.cma.edition.mixin.observation;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AbstractContainerScreen.class)
public interface ContainerObservationAccessor {
    @Accessor("leftPos") int cma$observationLeft();
    @Accessor("topPos") int cma$observationTop();
}

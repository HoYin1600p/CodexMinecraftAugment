package com.hoyin1600p.cma.edition.mixin.observation;

import net.minecraft.client.gui.components.EditBox;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(EditBox.class)
public interface EditBoxObservationAccessor {
    @Invoker("applyFormat")
    FormattedCharSequence cma$formatObservationText(String value, int offset);
}

package com.hoyin1600p.cma.edition.mixin.screens;

import net.minecraft.client.gui.components.EditBox;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.function.BiFunction;

@Mixin(EditBox.class)
public interface EditBoxAccessor {
    @Accessor("isEditable") boolean cma$isEditable();
    @Accessor("formatter") BiFunction<String, Integer, FormattedCharSequence> cma$textFormatter();
}

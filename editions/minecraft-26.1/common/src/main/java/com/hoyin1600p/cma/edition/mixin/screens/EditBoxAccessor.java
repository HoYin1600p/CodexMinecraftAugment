package com.hoyin1600p.cma.edition.mixin.screens;

import net.minecraft.client.gui.components.EditBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.List;

@Mixin(EditBox.class)
public interface EditBoxAccessor {
    @Accessor("isEditable") boolean cma$isEditable();
    @Accessor("formatters") List<?> cma$formatters();
}

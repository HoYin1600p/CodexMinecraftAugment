package com.hoyin1600p.cma.edition.screens;

import com.hoyin1600p.cma.edition.mixin.screens.EditBoxAccessor;
import net.minecraft.client.gui.components.EditBox;

/** Text-formatter inspection for edit boxes in Minecraft 1.21.9+. */
public final class EditBoxFormatting {
    private EditBoxFormatting() {
    }

    /** True when the box carries any custom formatter (for example a masking formatter). */
    public static boolean hasCustomFormatter(EditBox box) {
        try {
            return !((EditBoxAccessor) box).cma$formatters().isEmpty();
        } catch (RuntimeException exception) {
            return true;
        }
    }
}

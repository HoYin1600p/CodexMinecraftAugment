package com.hoyin1600p.cma.edition.screens;

import com.hoyin1600p.cma.edition.mixin.screens.EditBoxAccessor;
import net.minecraft.client.gui.components.EditBox;

/** Text-formatter inspection for edit boxes; helpers live outside the mixin package (interface mixins cannot hold them). */
public final class EditBoxFormatting {
    private EditBoxFormatting() {
    }

    /** True when the box renders its value differently from the stored text (for example a masking formatter). */
    public static boolean hasCustomFormatter(EditBox box) {
        String value = box.getValue();
        try {
            StringBuilder rendered = new StringBuilder();
            ((EditBoxAccessor) box).cma$textFormatter().apply(value, 0).accept((index, style, codepoint) -> {
                rendered.appendCodePoint(codepoint);
                return true;
            });
            return !value.contentEquals(rendered);
        } catch (RuntimeException exception) {
            return true;
        }
    }
}

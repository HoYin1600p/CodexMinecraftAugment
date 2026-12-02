package com.hoyin1600p.cma.edition.screens;

import com.hoyin1600p.cma.edition.mixin.observation.EditBoxObservationAccessor;
import net.minecraft.client.gui.components.EditBox;

/** Text-formatter inspection for edit boxes in Minecraft 1.21.9+. */
public final class EditBoxFormatting {
    private EditBoxFormatting() {
    }

    /** True when the box renders its value differently from the stored text (for example a masking or obfuscating formatter). */
    public static boolean hasCustomFormatter(EditBox box) {
        String value = box.getValue();
        try {
            StringBuilder rendered = new StringBuilder();
            boolean[] obfuscated = {false};
            ((EditBoxObservationAccessor) box).cma$formatObservationText(value, 0).accept((index, style, codepoint) -> {
                if (style != null && style.isObfuscated()) {
                    obfuscated[0] = true;
                    return false;
                }
                rendered.appendCodePoint(codepoint);
                return true;
            });
            return obfuscated[0] || !value.contentEquals(rendered);
        } catch (RuntimeException exception) {
            return true;
        }
    }
}

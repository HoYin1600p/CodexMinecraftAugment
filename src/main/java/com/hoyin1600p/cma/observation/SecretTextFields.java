package com.hoyin1600p.cma.observation;

import com.hoyin1600p.cma.mixin.EditBoxAccessor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.util.FormattedCharSequence;

import java.util.function.BiFunction;

/** Applies {@link SecretFieldPolicy} to a live EditBox. */
public final class SecretTextFields {
    public static final String REDACTED = SecretFieldPolicy.REDACTED;

    private SecretTextFields() {
    }

    public static boolean isSecret(EditBox box) {
        return SecretFieldPolicy.isSecret(box.getClass() != EditBox.class, box.getClass().getName(),
                WidgetLabels.text(box.getMessage()), box.getValue(), renderedText(box));
    }

    private static String renderedText(EditBox box) {
        BiFunction<String, Integer, FormattedCharSequence> formatter = ((EditBoxAccessor) box).cma$formatter();
        if (formatter == null) {
            return null;
        }
        try {
            StringBuilder text = new StringBuilder();
            formatter.apply(box.getValue(), 0).accept((index, style, codePoint) -> {
                text.appendCodePoint(codePoint);
                return true;
            });
            return text.toString();
        } catch (RuntimeException exception) {
            return null;
        }
    }
}

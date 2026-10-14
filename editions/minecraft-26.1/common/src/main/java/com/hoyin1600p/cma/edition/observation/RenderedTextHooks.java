package com.hoyin1600p.cma.edition.observation;

import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3x2fc;
import org.joml.Vector2f;

/**
 * Feeds the GUI extraction hooks of Minecraft 26.x into {@link RenderedTextLog}; callers check {@code recording()} first.
 * In 26.x screens do not draw directly: they submit text and item states with a 2D pose (already in GUI space)
 * that the GUI renderer draws later in the same frame.
 */
public final class RenderedTextHooks {
    private RenderedTextHooks() {
    }

    public static void text(FormattedCharSequence sequence, int x, int y, int color, Matrix3x2fc pose) {
        if (sequence == null) {
            return;
        }
        StringBuilder text = new StringBuilder();
        sequence.accept((index, style, codePoint) -> {
            text.appendCodePoint(codePoint);
            return true;
        });
        Vector2f position = place(x, y, pose);
        RenderedTextLog.text(text.toString(), position.x, position.y, color);
    }

    public static void item(ItemStack stack, int x, int y, Matrix3x2fc pose) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        Vector2f position = place(x, y, pose);
        RenderedTextLog.item(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), position.x, position.y);
    }

    private static Vector2f place(int x, int y, Matrix3x2fc pose) {
        Vector2f position = new Vector2f(x, y);
        return pose == null ? position : pose.transformPosition(position);
    }
}

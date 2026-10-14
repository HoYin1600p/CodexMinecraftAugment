package com.hoyin1600p.cma.edition.observation;

import com.hoyin1600p.cma.observation.RenderedTextLog;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Matrix4f;
import com.mojang.math.Vector4f;
import net.minecraft.core.Registry;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

/** Feeds the render hooks of this version into {@link RenderedTextLog}; callers check {@code recording()} first. */
public final class RenderedTextHooks {
    private RenderedTextHooks() {
    }

    public static void text(String text, float x, float y, int color, Matrix4f pose) {
        Vector4f position = place(x, y, pose);
        RenderedTextLog.text(text, position.x(), position.y(), color);
    }

    public static void text(FormattedCharSequence sequence, float x, float y, int color, Matrix4f pose) {
        if (sequence == null) {
            return;
        }
        StringBuilder text = new StringBuilder();
        sequence.accept((index, style, codePoint) -> {
            text.appendCodePoint(codePoint);
            return true;
        });
        text(text.toString(), x, y, color, pose);
    }

    public static void item(ItemStack stack, int x, int y) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        Vector4f position = place(x, y, null);
        RenderedTextLog.item(Registry.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), position.x(), position.y());
    }

    /** GUI position of a draw call: the call's own pose, then the model-view stack (renderers such as JEI translate there). */
    private static Vector4f place(float x, float y, Matrix4f pose) {
        Vector4f position = new Vector4f(x, y, 0.0F, 1.0F);
        if (pose != null) {
            position.transform(pose);
        }
        position.transform(RenderSystem.getModelViewStack().last().pose());
        return position;
    }
}

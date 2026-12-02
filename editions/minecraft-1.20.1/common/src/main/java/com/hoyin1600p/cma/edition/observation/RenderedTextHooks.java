package com.hoyin1600p.cma.edition.observation;

import com.hoyin1600p.cma.observation.RenderedTextLog;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.joml.Vector4f;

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

    public static void item(ItemStack stack, int x, int y, Matrix4f pose) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        Vector4f position = place(x, y, pose);
        RenderedTextLog.item(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(),
                position.x(), position.y());
    }

    /** GUI position of a draw call: the call's own pose, then the model-view stack (renderers such as JEI translate there). */
    private static Vector4f place(float x, float y, Matrix4f pose) {
        Vector4f position = new Vector4f(x, y, 0.0F, 1.0F);
        if (pose != null) {
            pose.transform(position);
        }
        RenderSystem.getModelViewStack().last().pose().transform(position);
        return position;
    }
}

package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.observation.RenderedTextRecorder;
import com.mojang.math.Matrix4f;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Every public Font draw path converges on these two methods. HEAD-only observation; nothing is changed. */
@Mixin(Font.class)
abstract class FontTextCaptureMixin {
    @Inject(method = "drawInternal(Ljava/lang/String;FFIZLcom/mojang/math/Matrix4f;Lnet/minecraft/client/renderer/MultiBufferSource;ZIIZ)I",
            at = @At("HEAD"), require = 0)
    private void cma$captureString(String text, float x, float y, int color, boolean shadow, Matrix4f pose,
                                   MultiBufferSource buffer, boolean seeThrough, int background, int light,
                                   boolean bidirectional, CallbackInfoReturnable<Integer> callback) {
        if (RenderedTextRecorder.recording()) RenderedTextRecorder.font(text, x, y, color, pose);
    }

    @Inject(method = "drawInternal(Lnet/minecraft/util/FormattedCharSequence;FFIZLcom/mojang/math/Matrix4f;Lnet/minecraft/client/renderer/MultiBufferSource;ZII)I",
            at = @At("HEAD"), require = 0)
    private void cma$captureSequence(FormattedCharSequence text, float x, float y, int color, boolean shadow,
                                     Matrix4f pose, MultiBufferSource buffer, boolean seeThrough, int background,
                                     int light, CallbackInfoReturnable<Integer> callback) {
        if (RenderedTextRecorder.recording()) RenderedTextRecorder.font(text, x, y, color, pose);
    }
}

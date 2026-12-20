package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.RenderedTextHooks;
import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Every public Font draw path in 1.21.4 converges on these two 11-arg methods. HEAD-only observation. */
@Mixin(Font.class)
public abstract class FontTextCaptureMixin {
    @Inject(method = "drawInternal(Ljava/lang/String;FFIZLorg/joml/Matrix4f;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/client/gui/Font$DisplayMode;IIZ)I",
            at = @At("HEAD"))
    private void cma$captureString(String text, float x, float y, int color, boolean shadow, Matrix4f pose,
                                   MultiBufferSource buffer, Font.DisplayMode mode, int background, int light,
                                   boolean bidirectional, CallbackInfoReturnable<Integer> callback) {
        if (RenderedTextLog.recording()) RenderedTextHooks.text(text, x, y, color, pose);
    }

    @Inject(method = "drawInternal(Lnet/minecraft/util/FormattedCharSequence;FFIZLorg/joml/Matrix4f;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/client/gui/Font$DisplayMode;IIZ)I",
            at = @At("HEAD"))
    private void cma$captureSequence(FormattedCharSequence text, float x, float y, int color, boolean shadow,
                                     Matrix4f pose, MultiBufferSource buffer, Font.DisplayMode mode, int background,
                                     int light, boolean bidirectional, CallbackInfoReturnable<Integer> callback) {
        if (RenderedTextLog.recording()) RenderedTextHooks.text(text, x, y, color, pose);
    }
}

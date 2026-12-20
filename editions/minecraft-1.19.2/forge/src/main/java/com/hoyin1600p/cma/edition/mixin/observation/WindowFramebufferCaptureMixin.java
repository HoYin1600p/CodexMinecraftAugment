package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.ObservationService;
import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Forge 1.19.2 remaps {@code RenderSystem.flipFrame} to SRG {@code m_69495_(J)V}. */
@Mixin(RenderSystem.class)
public abstract class WindowFramebufferCaptureMixin {
    @Inject(method = "flipFrame", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V", remap = false))
    private static void cma$captureCompositedFrame(long window, CallbackInfo callback) {
        ObservationService.beforeBufferSwap();
    }
}

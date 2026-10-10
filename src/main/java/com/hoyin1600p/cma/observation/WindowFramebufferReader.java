package com.hoyin1600p.cma.observation;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

/**
 * Reads the window's composited back buffer (everything drawn this frame, including overlays outside the main render target).
 * The size comes from GLFW because mods such as Axiom resize Minecraft's Window framebuffer fields to an editor viewport.
 */
final class WindowFramebufferReader {
    private static final int OPAQUE_ALPHA = 0xFF000000;

    private WindowFramebufferReader() {
    }

    static NativeImage readBackBuffer(Window window) {
        RenderSystem.assertOnRenderThread();
        int[] framebufferWidth = new int[1];
        int[] framebufferHeight = new int[1];
        GLFW.glfwGetFramebufferSize(window.getWindow(), framebufferWidth, framebufferHeight);
        int width = framebufferWidth[0];
        int height = framebufferHeight[0];
        if (width <= 0 || height <= 0) {
            throw new IllegalStateException("Window framebuffer has no size (" + width + "x" + height + ")");
        }
        int previousReadFramebuffer = GlStateManager._getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int previousReadBuffer = GlStateManager._getInteger(GL11.GL_READ_BUFFER);
        int previousPackAlignment = GlStateManager._getInteger(GL11.GL_PACK_ALIGNMENT);
        ByteBuffer pixels = MemoryUtil.memAlloc(width * height * 4);
        try {
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
            GL11.glReadBuffer(GL11.GL_BACK);
            GlStateManager._pixelStore(GL11.GL_PACK_ALIGNMENT, 4);
            GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            return toTopDownImage(pixels.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer(), width, height);
        } finally {
            GlStateManager._pixelStore(GL11.GL_PACK_ALIGNMENT, previousPackAlignment);
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousReadFramebuffer);
            if (previousReadFramebuffer == 0) {
                GL11.glReadBuffer(previousReadBuffer);
            }
            MemoryUtil.memFree(pixels);
        }
    }

    /** OpenGL rows run bottom-up; NativeImage's packed RGBA int has the same byte order as GL_RGBA read little-endian. */
    private static NativeImage toTopDownImage(IntBuffer bottomUpPixels, int width, int height) {
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, width, height, false);
        try {
            for (int row = 0; row < height; row++) {
                int sourceRowStart = (height - 1 - row) * width;
                for (int column = 0; column < width; column++) {
                    image.setPixelRGBA(column, row, bottomUpPixels.get(sourceRowStart + column) | OPAQUE_ALPHA);
                }
            }
            return image;
        } catch (RuntimeException exception) {
            image.close();
            throw exception;
        }
    }
}

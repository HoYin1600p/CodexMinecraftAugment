package com.hoyin1600p.cma.edition.observation;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Reads the complete composited OpenGL back buffer, before presentation. */
public final class WindowFramebufferReader {
    private WindowFramebufferReader() {
    }

    public static NativeImage readBackBuffer(Window window) {
        if (GLFW.glfwGetCurrentContext() == 0) {
            throw new IllegalStateException("source=window requires an OpenGL default framebuffer; Vulkan is unsupported");
        }
        int[] widths = new int[1], heights = new int[1];
        GLFW.glfwGetFramebufferSize(window.getWindow(), widths, heights);
        int width = widths[0], height = heights[0];
        long length = (long) width * height * 4;
        if (width <= 0 || height <= 0 || length > 128L * 1024 * 1024) {
            throw new IllegalStateException("Window framebuffer has invalid or excessive dimensions: " + width + 'x' + height);
        }
        int framebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int alignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        int rowLength = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH);
        int skipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS);
        int skipPixels = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS);
        ByteBuffer pixels = MemoryUtil.memAlloc((int) length);
        NativeImage image = null;
        int defaultReadBuffer = -1;
        try {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
            defaultReadBuffer = GL11.glGetInteger(GL11.GL_READ_BUFFER);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            GL11.glReadBuffer(GL11.GL_BACK);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            pixels.order(ByteOrder.LITTLE_ENDIAN);
            image = new NativeImage(NativeImage.Format.RGBA, width, height, false);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int abgr = pixels.getInt(((height - 1 - y) * width + x) * 4);
                    image.setPixel(x, y, 0xFF000000 | (abgr & 255) << 16 | abgr & 0xFF00 | abgr >>> 16 & 255);
                }
            }
            return image;
        } catch (RuntimeException | Error exception) {
            if (image != null) image.close();
            throw exception;
        } finally {
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, alignment);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, rowLength);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, skipRows);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, skipPixels);
            if (defaultReadBuffer != -1) GL11.glReadBuffer(defaultReadBuffer);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer);
            MemoryUtil.memFree(pixels);
        }
    }
}

package com.hoyin1600p.cma.edition.observation;

/** Compile-time presentation hook for Minecraft 26.2, shared by both loaders. */
public final class ObservationCompat {
    public static final String WINDOW_PRESENTATION_CLASS = "com.mojang.blaze3d.opengl.GlSurface";
    public static final String WINDOW_PRESENTATION_METHOD = "present";
    public static final String WINDOW_PRESENTATION_TARGET = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V";
    private ObservationCompat() {
    }
}

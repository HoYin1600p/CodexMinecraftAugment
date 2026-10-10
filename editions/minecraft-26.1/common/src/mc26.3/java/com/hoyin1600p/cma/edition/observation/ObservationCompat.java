package com.hoyin1600p.cma.edition.observation;

/** Compile-time presentation hook for Minecraft 26.3, shared by every loader: SDL swaps the OpenGL back buffer. */
public final class ObservationCompat {
    public static final String WINDOW_PRESENTATION_CLASS = "com.mojang.renderpearl.backend.opengl.GlSurface";
    public static final String WINDOW_PRESENTATION_METHOD = "present";
    public static final String WINDOW_PRESENTATION_TARGET = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_SwapWindow(J)Z";
    private ObservationCompat() {
    }
}

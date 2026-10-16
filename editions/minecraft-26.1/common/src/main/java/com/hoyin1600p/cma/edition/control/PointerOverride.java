package com.hoyin1600p.cma.edition.control;

import net.minecraft.client.gui.screens.Screen;

/**
 * A GUI-scaled cursor position that screen rendering reads instead of the OS pointer, so hover states and tooltips
 * render without moving the real cursor. It belongs to one screen and ends as soon as another screen (or none) shows.
 * Read and written only on the client thread.
 */
public final class PointerOverride {
    private static Screen boundScreen;
    private static double guiX;
    private static double guiY;

    private PointerOverride() {
    }

    public static void hold(Screen screen, double x, double y) {
        boundScreen = screen;
        guiX = x;
        guiY = y;
    }

    public static void release() {
        boundScreen = null;
    }

    public static boolean isHeldFor(Screen currentScreen) {
        if (boundScreen != null && boundScreen != currentScreen) {
            release();
        }
        return boundScreen != null;
    }

    public static double guiX() {
        return guiX;
    }

    public static double guiY() {
        return guiY;
    }
}

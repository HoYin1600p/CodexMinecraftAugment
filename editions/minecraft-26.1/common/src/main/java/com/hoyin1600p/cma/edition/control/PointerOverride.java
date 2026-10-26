package com.hoyin1600p.cma.edition.control;

import net.minecraft.client.gui.screens.Screen;
import com.hoyin1600p.cma.edition.screens.GuiGesture;
import java.util.function.BooleanSupplier;

/**
 * A GUI-scaled cursor position that screen rendering reads instead of the OS pointer, so hover states and tooltips
 * render without moving the real cursor. It belongs to one screen and ends as soon as another screen (or none) shows.
 * Read and written only on the client thread.
 */
public final class PointerOverride {
    private static Screen boundScreen;
    private static double guiX;
    private static double guiY;
    private static BooleanSupplier valid;

    private PointerOverride() {
    }

    public static void hold(Screen screen, double x, double y, BooleanSupplier stillValid) {
        boundScreen = screen;
        guiX = x;
        guiY = y;
        valid = stillValid;
    }

    public static void release() {
        boundScreen = null;
        valid = null;
    }

    public static boolean isHeldFor(Screen currentScreen) {
        if (boundScreen != null && (boundScreen != currentScreen || valid == null || !valid.getAsBoolean())) {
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

    public static GuiGesture.Point point(Screen currentScreen) {
        return isHeldFor(currentScreen) ? new GuiGesture.Point(guiX, guiY) : null;
    }
}

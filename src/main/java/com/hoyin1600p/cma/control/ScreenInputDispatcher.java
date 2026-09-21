package com.hoyin1600p.cma.control;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;

/** Mirror Forge's screen input pre/vanilla/post ordering, including overlay consumers. */
public final class ScreenInputDispatcher {
    private ScreenInputDispatcher() { }

    public static boolean click(Screen screen, double x, double y, int button, boolean pressed) {
        if (pressed) {
            screen.afterMouseAction();
            return ScreenEventRoute.mouse(() -> ForgeHooksClient.onScreenMouseClickedPre(screen, x, y, button),
                    () -> screen.mouseClicked(x, y, button),
                    handled -> ForgeHooksClient.onScreenMouseClickedPost(screen, x, y, button, handled));
        }
        return ScreenEventRoute.mouse(() -> ForgeHooksClient.onScreenMouseReleasedPre(screen, x, y, button),
                () -> screen.mouseReleased(x, y, button),
                handled -> ForgeHooksClient.onScreenMouseReleasedPost(screen, x, y, button, handled));
    }

    static boolean key(Screen screen, int key, int scan, int modifiers, boolean pressed) {
        if (pressed) {
            screen.afterKeyboardAction();
            return ScreenEventRoute.dispatch(() -> ForgeHooksClient.onScreenKeyPressedPre(screen, key, scan, modifiers),
                    () -> screen.keyPressed(key, scan, modifiers),
                    () -> ForgeHooksClient.onScreenKeyPressedPost(screen, key, scan, modifiers));
        }
        return ScreenEventRoute.dispatch(() -> ForgeHooksClient.onScreenKeyReleasedPre(screen, key, scan, modifiers),
                () -> screen.keyReleased(key, scan, modifiers),
                () -> ForgeHooksClient.onScreenKeyReleasedPost(screen, key, scan, modifiers));
    }
    static boolean drag(Screen screen, double x, double y, int button, double dx, double dy) {
        return ScreenEventRoute.dispatch(() -> ForgeHooksClient.onScreenMouseDragPre(screen,x,y,button,dx,dy),
                () -> screen.mouseDragged(x,y,button,dx,dy),
                () -> ForgeHooksClient.onScreenMouseDragPost(screen,x,y,button,dx,dy));
    }

    static boolean character(Screen screen, char character) {
        return ScreenEventRoute.dispatch(() -> ForgeHooksClient.onScreenCharTypedPre(screen, character, 0),
                () -> screen.charTyped(character, 0),
                () -> ForgeHooksClient.onScreenCharTypedPost(screen, character, 0));
    }

    static boolean scroll(Screen screen, double x, double y, double amount) {
        screen.afterMouseAction();
        return ScreenEventRoute.dispatch(() -> MinecraftForge.EVENT_BUS.post(new ScreenEvent.MouseScrollEvent.Pre(screen, x, y, amount)),
                () -> screen.mouseScrolled(x, y, amount),
                () -> MinecraftForge.EVENT_BUS.post(new ScreenEvent.MouseScrollEvent.Post(screen, x, y, amount)));
    }

    static Screen releaseTarget(Minecraft minecraft, Screen original) {
        // A press can open a JEI screen; release to the current screen, never a removed one.
        return minecraft.screen;
    }
}

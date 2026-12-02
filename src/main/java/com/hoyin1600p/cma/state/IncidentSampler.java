package com.hoyin1600p.cma.state;

import com.hoyin1600p.cma.mixin.DisconnectedScreenAccessor;
import com.hoyin1600p.cma.observation.WidgetLabels;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.gui.ModMismatchDisconnectedScreen;

/** Reads the client into an {@link IncidentTracker.Sample}; runs on the client thread once per tick. */
public final class IncidentSampler {
    private IncidentSampler() {
    }

    public static IncidentTracker.Sample sample(Minecraft minecraft, long tick) {
        Screen screen = minecraft.screen;
        String screenName = screen == null ? "none" : screen.getClass().getName();
        String screenText = screenText(screen);
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            return new IncidentTracker.Sample(tick, false, "", 0, 0, 0, 0, 0, false, false, 0, screenName, screenText);
        }
        return new IncidentTracker.Sample(
                tick, true, minecraft.level.dimension().location().toString(),
                player.getX(), player.getY(), player.getZ(), player.getHealth(), player.fallDistance,
                player.isOnGround(), player.getAbilities().flying, minecraft.level.getMinBuildHeight(),
                screenName, screenText
        );
    }

    /** The title and reason of a disconnect screen, empty for any other screen. */
    public static String disconnectText(Screen screen) {
        if (screen instanceof DisconnectedScreen disconnected) {
            return screenText(disconnected);
        }
        if (screen instanceof ModMismatchDisconnectedScreen) {
            return formatModMismatch(screen.getTitle());
        }
        return "";
    }

    // a disconnect names its reason ("logging in too fast"); other screens only their title
    private static String screenText(Screen screen) {
        if (screen == null) {
            return "";
        }
        if (screen instanceof DisconnectedScreen disconnected) {
            return formatDisconnect(disconnected.getTitle(), ((DisconnectedScreenAccessor) disconnected).cma$reason());
        }
        return WidgetLabels.text(screen.getTitle());
    }

    static String formatDisconnect(Component title, Component reason) {
        return WidgetLabels.text(title) + ": " + WidgetLabels.text(reason);
    }

    static String formatModMismatch(Component title) {
        return WidgetLabels.text(title) + ": the server and client mods do not match";
    }
}

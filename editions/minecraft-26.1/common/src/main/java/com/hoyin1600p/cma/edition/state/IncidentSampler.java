package com.hoyin1600p.cma.edition.state;

import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.observation.WidgetLabels;
import com.hoyin1600p.cma.state.IncidentTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;

/** Reads the client into an {@link IncidentTracker.Sample}; runs on the client thread once per tick. */
public final class IncidentSampler {
    private static final String MOD_MISMATCH_SCREEN = "ModMismatchDisconnectedScreen";

    private IncidentSampler() {
    }

    public static IncidentTracker.Sample sample(Minecraft minecraft, long tick) {
        Screen screen = ClientCompat.screen(minecraft);
        String screenName = screen == null ? "none" : screen.getClass().getName();
        String screenText = screenText(screen);
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            return new IncidentTracker.Sample(tick, false, "", 0, 0, 0, 0, 0, false, false, 0, screenName, screenText);
        }
        return new IncidentTracker.Sample(
                tick, true, PlayerCompat.dimensionId(minecraft.level),
                player.getX(), player.getY(), player.getZ(), player.getHealth(), (float) PlayerCompat.fallDistance(player),
                PlayerCompat.onGround(player), player.getAbilities().flying, PlayerCompat.minBuildHeight(minecraft.level),
                screenName, screenText
        );
    }

    /** The title and reason of a disconnect screen, empty for any other screen. */
    public static String disconnectText(Screen screen) {
        if (screen instanceof DisconnectedScreen disconnected) {
            return screenText(disconnected);
        }
        // Forge and NeoForge show their own screen when the server's mod list differs
        if (screen != null && screen.getClass().getSimpleName().equals(MOD_MISMATCH_SCREEN)) {
            return WidgetLabels.text(screen.getTitle()) + ": the server and client mods do not match";
        }
        return "";
    }

    // a disconnect names its reason ("logging in too fast"); other screens only their title
    private static String screenText(Screen screen) {
        if (screen == null) {
            return "";
        }
        if (screen instanceof DisconnectedScreen disconnected) {
            return WidgetLabels.text(disconnected.getTitle()) + ": " + WidgetLabels.text(PlayerCompat.disconnectReason(disconnected));
        }
        return WidgetLabels.text(screen.getTitle());
    }
}

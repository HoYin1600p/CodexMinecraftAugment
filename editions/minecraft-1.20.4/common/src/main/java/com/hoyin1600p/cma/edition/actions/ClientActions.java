package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.edition.client.ClientCompat;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

final class ClientActions {
    private static final int QUIT_ACKNOWLEDGEMENT_TICKS = 40;
    private static final int DISCONNECT_TIMEOUT_TICKS = 600;
    private static final int RESIZE_TIMEOUT_TICKS = 100;

    private ClientActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("client.hud", "client", false, "Set HUD visibility (F1).",
                arguments -> {
                    boolean hidden = arguments.bool("hidden");
                    return SimpleAction.immediate("client.hud", "Set HUD hidden=" + hidden, context -> {
                        ClientCompat.setHudHidden(context.minecraft(), hidden);
                        return ActionOutcome.success("HUD " + (hidden ? "hidden" : "shown"), Map.of("hidden", hidden));
                    });
                },
                required("hidden", "boolean", "Whether the HUD is hidden."));
        builder.add("client.resize", "client", false,
                "Resize the window while windowed and wait until the framebuffer reports the new size.",
                arguments -> resize(arguments.integer("width"), arguments.integer("height")),
                required("width", "integer", "Window width.").range(320, 16384),
                required("height", "integer", "Window height.").range(240, 16384));
        builder.add("client.disconnect", "client", false,
                "Save and leave the current world, then wait for the title screen.",
                arguments -> new SimpleAction("client.disconnect", "Leave world", context -> leave(context, false)));
        builder.add("client.quit", "client", false,
                "Save and leave the world, then schedule normal shutdown after a two-second acknowledgement window. "
                        + "Verify process exit separately.",
                arguments -> new SimpleAction("client.quit", "Quit client", context -> leave(context, true)));
    }

    private static SimpleAction resize(int width, int height) {
        return new SimpleAction("client.resize", "Resize window to " + width + "x" + height, context -> {
            Window window = context.minecraft().getWindow();
            if (window.isFullscreen()) {
                throw new IllegalStateException("The window is fullscreen; leave fullscreen before resizing");
            }
            window.setWindowed(width, height);
            return new ActionRun() {
                private int elapsed;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    Window current = tickContext.minecraft().getWindow();
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("width", current.getWidth());
                    data.put("height", current.getHeight());
                    if (current.getWidth() == width && current.getHeight() == height) {
                        return ActionOutcome.success("Window resized", data);
                    }
                    if (++elapsed >= RESIZE_TIMEOUT_TICKS) {
                        return new ActionOutcome(false, "The window manager did not apply " + width + "x" + height, data);
                    }
                    return null;
                }
            };
        });
    }

    private static ActionRun leave(ActionContext context, boolean quitAfterwards) {
        Minecraft minecraft = context.minecraft();
        boolean wasInWorld = minecraft.level != null;
        if (wasInWorld) {
            // Mirror PauseScreen: close the connection first so the integrated server halts. Minecraft.disconnect
            // then waits for that shutdown; without level.disconnect() it waits forever behind a black screen.
            boolean localServer = minecraft.isLocalServer();
            minecraft.level.disconnect();
            if (localServer) {
                minecraft.disconnect(new GenericDirtMessageScreen(Component.translatable("menu.savingLevel")));
            } else {
                minecraft.disconnect();
            }
            ClientCompat.setScreen(minecraft, new TitleScreen());
        }
        return new ActionRun() {
            private int elapsed;

            @Override
            public ActionOutcome tick(ActionContext tickContext) {
                if (tickContext.minecraft().level != null) {
                    if (++elapsed >= DISCONNECT_TIMEOUT_TICKS) {
                        return ActionOutcome.failure("World was still loaded after " + DISCONNECT_TIMEOUT_TICKS + " ticks");
                    }
                    return null;
                }
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("leftWorld", wasInWorld);
                if (quitAfterwards) {
                    tickContext.shutdownScheduler().requestStop(QUIT_ACKNOWLEDGEMENT_TICKS);
                    data.put("shutdownRequested", true);
                    data.put("processExitVerified", false);
                    return ActionOutcome.success("Shutdown scheduled", data);
                }
                return ActionOutcome.success("Returned to the title screen", data);
            }
        };
    }
}

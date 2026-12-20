package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.control.GuiScaleRules;
import com.hoyin1600p.cma.edition.clientsettings.ClientSettingsCompat;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;

import java.util.Map;
import java.util.Optional;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/** Client video settings, render distance, fullscreen and resource reload. Tier-1 parity with the Forge line; registered from {@link ActionCatalog#standard()}. */
public final class ClientSettingsActions {
    private ClientSettingsActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        builder.add("client.fullscreen", "client", false, "Set fullscreen state.", arguments -> {
            boolean enabled = arguments.bool("enabled");
            return new SimpleAction("client.fullscreen", "Set fullscreen=" + enabled, context -> {
                var minecraft = context.minecraft();
                boolean before = minecraft.getWindow().isFullscreen();
                minecraft.options.fullscreen().set(enabled);
                if (minecraft.getWindow().isFullscreen() != enabled) {
                    minecraft.getWindow().toggleFullScreen();
                }
                minecraft.options.save();
                return new ActionRun() {
                    private int ticks;

                    @Override
                    public ActionOutcome tick(ActionContext current) {
                        boolean actual = current.minecraft().getWindow().isFullscreen();
                        Map<String, Object> data = Map.of("before", before, "fullscreen", actual);
                        if (++ticks >= 2 && actual == enabled) {
                            return ActionOutcome.success("Updated fullscreen state", data);
                        }
                        if (ticks >= 100) {
                            return new ActionOutcome(false, "Window did not apply the requested fullscreen state", data);
                        }
                        return null;
                    }
                };
            });
        }, required("enabled", "boolean", "Desired fullscreen state."));
        builder.add("client.render_distance", "client", false, "Set vanilla render distance.", arguments -> {
            int chunks = arguments.integer("chunks");
            return SimpleAction.immediate("client.render_distance", "Set render distance to " + chunks, context -> {
                var options = context.minecraft().options;
                int before = options.renderDistance().get();
                options.renderDistance().set(chunks);
                options.save();
                if (context.minecraft().level != null) ClientSettingsCompat.rebuildRenderer(context.minecraft());
                int actual = options.renderDistance().get();
                Map<String, Object> data = Map.of("before", before, "renderDistance", actual);
                return new ActionOutcome(actual == chunks, actual == chunks ? "Updated vanilla render distance"
                        : "Vanilla rejected the requested render distance " + chunks + "; current value is " + actual, data);
            });
        }, required("chunks", "integer", "Render-distance chunks.").range(2, 64));
        builder.add("client.gui_scale", "client", false, GuiScaleRules.DESCRIPTION,
                arguments -> guiScale(arguments.integer("scale")),
                required("scale", "integer", GuiScaleRules.SCALE_DESCRIPTION).atLeast(GuiScaleRules.AUTO));
        builder.add("client.video_settings", "client", false, "Set and persist VSync and the frame limiter.", arguments -> {
            boolean vsync = arguments.bool("vsync");
            int limit = arguments.integer("frameLimit");
            return SimpleAction.immediate("client.video_settings", "Set video limits", context -> {
                var minecraft = context.minecraft();
                var options = minecraft.options;
                boolean beforeVsync = options.enableVsync().get();
                int beforeLimit = options.framerateLimit().get();
                // Option callbacks apply the setting to the renderer in both versions.
                options.enableVsync().set(vsync);
                options.framerateLimit().set(limit);
                minecraft.getFramerateLimitTracker().setFramerateLimit(options.framerateLimit().get());
                options.save();
                Map<String, Object> data = Map.of("beforeVsync", beforeVsync, "beforeFrameLimit", beforeLimit,
                        "vsync", options.enableVsync().get(), "frameLimit", options.framerateLimit().get());
                boolean applied = options.enableVsync().get() == vsync && options.framerateLimit().get() == limit;
                return new ActionOutcome(applied, applied ? "Updated deterministic video settings"
                        : "Vanilla rejected the requested video settings", data);
            });
        }, required("vsync", "boolean", "Requested VSync state."),
                required("frameLimit", "integer", "Requested FPS limit; 260 is unlimited.").range(10, 260));
        builder.add("client.reload_resources", "client", false, "Reload client resources.", arguments ->
                new SimpleAction("client.reload_resources", "Reload resource packs", context -> {
                    var reload = context.minecraft().reloadResourcePacks();
                    return current -> {
                        if (!reload.isDone()) {
                            return null;
                        }
                        return reload.isCompletedExceptionally() || reload.isCancelled()
                                ? ActionOutcome.failure("Resource reload failed")
                                : ActionOutcome.success("Resource reload completed");
                    };
                }));
    }

    private static SimpleAction guiScale(int scale) {
        String label = scale == GuiScaleRules.AUTO ? "Auto" : Integer.toString(scale);
        return SimpleAction.immediate("client.gui_scale", "Set GUI scale to " + label, context -> {
            Minecraft minecraft = context.minecraft();
            Window window = minecraft.getWindow();
            int maximumScale = window.calculateScale(GuiScaleRules.AUTO, minecraft.isEnforceUnicode());
            Optional<String> rejection = GuiScaleRules.rejection(scale, maximumScale, window.getWidth(), window.getHeight());
            if (rejection.isPresent()) {
                return new ActionOutcome(false, rejection.get(),
                        Map.of("requestedScale", scale, "maxScale", maximumScale, "viewport", viewport(window)));
            }
            int before = minecraft.options.guiScale().get();
            minecraft.options.guiScale().set(scale);
            int expectedGuiScale = window.calculateScale(scale, minecraft.isEnforceUnicode());
            if (window.getGuiScale() != expectedGuiScale) {
                minecraft.resizeDisplay();
            }
            minecraft.options.save();
            return ActionOutcome.success("Updated GUI scale", Map.of(
                    "before", before, "scale", minecraft.options.guiScale().get(), "maxScale", maximumScale, "viewport", viewport(window)));
        });
    }

    private static Map<String, Object> viewport(Window window) {
        return GuiScaleRules.viewport(window.getWidth(), window.getHeight(),
                window.getGuiScaledWidth(), window.getGuiScaledHeight(), window.getGuiScale());
    }
}

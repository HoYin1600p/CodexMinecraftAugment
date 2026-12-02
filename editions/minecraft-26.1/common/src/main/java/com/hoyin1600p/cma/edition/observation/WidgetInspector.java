package com.hoyin1600p.cma.edition.observation;

import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.mixin.observation.EditBoxObservationAccessor;
import com.hoyin1600p.cma.edition.mixin.observation.ScreenObservationAccessor;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Public widget traversal; identity and values have the same shape as Forge observations. */
public final class WidgetInspector {
    private static final int MAX_WIDGETS = 512;

    public Inspection inspect(Minecraft minecraft) {
        Window window = minecraft.getWindow();
        Screen screen = ClientCompat.screen(minecraft);
        double guiX = scale(minecraft.mouseHandler.xpos(), window.getScreenWidth(), window.getGuiScaledWidth());
        double guiY = scale(minecraft.mouseHandler.ypos(), window.getScreenHeight(), window.getGuiScaledHeight());
        Viewport viewport = new Viewport(window.getWidth(), window.getHeight(), window.getGuiScaledWidth(),
                window.getGuiScaledHeight(), window.getGuiScale());
        Mouse mouse = new Mouse(minecraft.mouseHandler.xpos(), minecraft.mouseHandler.ypos(),
                scale(minecraft.mouseHandler.xpos(), window.getScreenWidth(), window.getWidth()),
                scale(minecraft.mouseHandler.ypos(), window.getScreenHeight(), window.getHeight()),
                guiX, guiY, minecraft.mouseHandler.isMouseGrabbed());
        ScreenInfo screenInfo = screen == null
                ? new ScreenInfo("none", "", viewport.guiWidth(), viewport.guiHeight(), false)
                : new ScreenInfo(screen.getClass().getName(), WidgetLabels.text(screen.getTitle()), screen.width, screen.height,
                        screen.isPauseScreen());
        List<WidgetInfo> widgets = new ArrayList<>();
        Map<String, Target> targets = new LinkedHashMap<>();
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        if (screen != null) {
            collect(screen, screen.children(), "children", guiX, guiY, visited, widgets, targets, 0);
            var renderables = ((ScreenObservationAccessor) screen).cma$observationRenderables();
            for (int index = 0; index < renderables.size() && widgets.size() < MAX_WIDGETS; index++) {
                if (renderables.get(index) instanceof GuiEventListener listener) {
                    inspectListener(screen, listener, "renderables/" + index, guiX, guiY, visited, widgets, targets, 0);
                }
            }
        }
        PlayerInfo player = minecraft.player == null
                ? new PlayerInfo(false, "none", "none", 0, 0, 0, 0, 0)
                : new PlayerInfo(true, minecraft.level == null ? "none" : minecraft.level.dimension().identifier().toString(),
                        minecraft.gameMode == null ? "unknown" : minecraft.gameMode.getPlayerMode().getName(),
                        minecraft.player.getX(), minecraft.player.getY(), minecraft.player.getZ(),
                        minecraft.player.getYRot(), minecraft.player.getXRot());
        StringBuilder fingerprint = new StringBuilder(screenInfo.toString()).append('|').append(viewport)
                .append('|').append(player.present()).append('|').append(player.dimension()).append('|').append(player.gameMode());
        for (WidgetInfo widget : widgets) {
            fingerprint.append('\n').append(widget.id()).append('|').append(widget.text())
                    .append('|').append(widget.visible()).append('|').append(widget.active())
                    .append('|').append(widget.focused()).append('|').append(widget.attributes());
        }
        InventoryObservation.Snapshot inventory = InventoryObservation.inspect(minecraft);
        if (screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) {
            fingerprint.append('|').append(inventory.fingerprint());
        }
        return new Inspection(screen, viewport, mouse, screenInfo, player, CrosshairObservation.inspect(minecraft), inventory, List.copyOf(widgets),
                Collections.unmodifiableMap(targets), WidgetIdentity.hash(fingerprint.toString()));
    }

    private void collect(Screen screen, List<? extends GuiEventListener> listeners, String prefix, double mouseX,
                         double mouseY, Set<Object> visited, List<WidgetInfo> widgets, Map<String, Target> targets, int depth) {
        for (int index = 0; index < listeners.size() && widgets.size() < MAX_WIDGETS; index++) {
            inspectListener(screen, listeners.get(index), prefix + '/' + index, mouseX, mouseY, visited, widgets, targets, depth);
        }
    }

    private void inspectListener(Screen screen, GuiEventListener listener, String path, double mouseX, double mouseY,
                                 Set<Object> visited, List<WidgetInfo> widgets, Map<String, Target> targets, int depth) {
        if (depth > 32 || widgets.size() >= MAX_WIDGETS || !visited.add(listener)) {
            return;
        }
        String type = classify(listener);
        String text = "";
        Integer x = null, y = null, width = null, height = null;
        boolean visible = true, active = true;
        boolean focused = screen.getFocused() == listener;
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (listener instanceof AbstractWidget widget) {
            text = WidgetLabels.text(widget.getMessage());
            x = widget.getX(); y = widget.getY(); width = widget.getWidth(); height = widget.getHeight();
            visible = widget.visible; active = widget.isActive(); focused |= widget.isFocused();
        }
        if (listener instanceof EditBox box) {
            boolean secret = isSecret(box);
            attributes.put("value", secret ? SecretFieldPolicy.REDACTED : box.getValue());
            attributes.put("highlighted", secret ? SecretFieldPolicy.REDACTED : box.getHighlighted());
            if (secret) {
                attributes.put("redacted", true);
                attributes.put("valueLength", box.getValue().length());
            }
            attributes.put("cursor", box.getCursorPosition());
            attributes.put("acceptsInput", box.canConsumeInput());
        } else if (listener instanceof CycleButton<?> cycle) {
            attributes.put("value", String.valueOf(cycle.getValue()));
        }
        if (listener instanceof AbstractSelectionList<?> list) {
            attributes.put("entries", list.children().size());
            attributes.put("scroll", list.scrollAmount());
            attributes.put("maxScroll", list.maxScrollAmount());
            // The entry type can be a non-public nested class; read it as Object so getClass() is accessible.
            Object selected = list.getSelected();
            attributes.put("selectedClass", selected == null ? "none" : selected.getClass().getName());
            attributes.put("selectedIndex", selected == null ? -1 : list.children().indexOf(selected));
        }
        boolean actionable = x != null && y != null && width != null && height != null && width > 0 && height > 0;
        String id = WidgetIdentity.elementId(screen.getClass().getName(), type, text, path,
                listener.getClass().getName(), x, y, width, height);
        WidgetInfo info = new WidgetInfo(id, path, listener.getClass().getName(), type, text, x, y, width, height,
                visible, active, focused, listener.isMouseOver(mouseX, mouseY), actionable,
                Collections.unmodifiableMap(attributes));
        widgets.add(info);
        if (actionable) {
            targets.put(id, new Target(listener, info));
        }
        if (listener instanceof ContainerEventHandler container) {
            collect(screen, container.children(), path + "/children", mouseX, mouseY, visited, widgets, targets, depth + 1);
        }
    }

    private static boolean isSecret(EditBox box) {
        String rendered;
        try {
            StringBuilder text = new StringBuilder();
            ((EditBoxObservationAccessor) box).cma$formatObservationText(box.getValue(), 0)
                    .accept((index, style, codepoint) -> { text.appendCodePoint(codepoint); return true; });
            rendered = text.toString();
        } catch (RuntimeException exception) {
            // A formatter that cannot be inspected must never expose its stored value.
            return true;
        }
        return SecretFieldPolicy.isSecret(box.getClass() != EditBox.class, box.getClass().getName(),
                WidgetLabels.text(box.getMessage()), box.getValue(), rendered);
    }

    private static String classify(GuiEventListener listener) {
        if (listener instanceof EditBox) return "text_field";
        if (listener instanceof CycleButton<?>) return "cycle_button";
        if (listener instanceof AbstractSliderButton) return "slider";
        if (listener instanceof Button) return "button";
        if (listener instanceof AbstractSelectionList<?>) return "selection_list";
        return listener instanceof AbstractWidget ? "widget" : "listener";
    }

    private static double scale(double coordinate, int source, int target) {
        return source <= 0 ? 0 : coordinate * target / source;
    }

    public record Inspection(Screen screenIdentity, Viewport viewport, Mouse mouse, ScreenInfo screen, PlayerInfo player,
                             Map<String, Object> crosshair, InventoryObservation.Snapshot inventory,
                             List<WidgetInfo> widgets, Map<String, Target> targets, String fingerprint) {
    }
    public record Target(GuiEventListener listener, WidgetInfo info) {
    }
    public record Viewport(int framebufferWidth, int framebufferHeight, int guiWidth, int guiHeight, double guiScale) {
    }
    public record Mouse(double windowX, double windowY, double framebufferX, double framebufferY, double guiX,
                        double guiY, boolean grabbed) {
    }
    public record ScreenInfo(String className, String title, int width, int height, boolean pauseScreen) {
    }
    public record PlayerInfo(boolean present, String dimension, String gameMode, double x, double y, double z,
                             float yaw, float pitch) {
    }
    public record WidgetInfo(String id, String path, String className, String type, String text, Integer x, Integer y,
                             Integer width, Integer height, boolean visible, boolean active, boolean focused,
                             boolean hovered, boolean actionable, Map<String, Object> attributes) {
    }
}

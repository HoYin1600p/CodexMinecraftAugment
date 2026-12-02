package com.hoyin1600p.cma.observation;

import com.hoyin1600p.cma.observation.ObservationSnapshot.Mouse;
import com.hoyin1600p.cma.observation.ObservationSnapshot.PlayerInfo;
import com.hoyin1600p.cma.observation.ObservationSnapshot.ScreenInfo;
import com.hoyin1600p.cma.observation.ObservationSnapshot.Viewport;
import com.hoyin1600p.cma.observation.ObservationSnapshot.WidgetInfo;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Widget;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class WidgetInspector {
    public Inspection inspect(Minecraft minecraft) {
        Window window = minecraft.getWindow();
        double guiX = scaleCoordinate(minecraft.mouseHandler.xpos(), window.getScreenWidth(), window.getGuiScaledWidth());
        double guiY = scaleCoordinate(minecraft.mouseHandler.ypos(), window.getScreenHeight(), window.getGuiScaledHeight());
        Screen screen = minecraft.screen;

        Viewport viewport = new Viewport(
                window.getWidth(),
                window.getHeight(),
                window.getGuiScaledWidth(),
                window.getGuiScaledHeight(),
                window.getGuiScale()
        );
        Mouse mouse = new Mouse(
                minecraft.mouseHandler.xpos(),
                minecraft.mouseHandler.ypos(),
                scaleCoordinate(minecraft.mouseHandler.xpos(), window.getScreenWidth(), window.getWidth()),
                scaleCoordinate(minecraft.mouseHandler.ypos(), window.getScreenHeight(), window.getHeight()),
                guiX,
                guiY,
                minecraft.mouseHandler.isMouseGrabbed()
        );
        ScreenInfo screenInfo = screen == null
                ? new ScreenInfo("none", "", window.getGuiScaledWidth(), window.getGuiScaledHeight(), false)
                : new ScreenInfo(
                        screen.getClass().getName(),
                        WidgetLabels.text(screen.getTitle()),
                        screen.width,
                        screen.height,
                        screen.isPauseScreen()
                );

        List<WidgetInfo> widgets = new ArrayList<>();
        Map<String, ElementTarget> targets = new LinkedHashMap<>();
        if (screen != null) {
            Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            List<? extends GuiEventListener> children = screen.children();
            for (int index = 0; index < children.size(); index++) {
                inspectListener(screen, children.get(index), "children/" + index, guiX, guiY, visited, widgets, targets);
            }
            for (int index = 0; index < screen.renderables.size(); index++) {
                Widget renderable = screen.renderables.get(index);
                if (renderable instanceof GuiEventListener listener && !visited.contains(listener)) {
                    inspectListener(screen, listener, "renderables/" + index, guiX, guiY, visited, widgets, targets);
                }
            }
        }

        PlayerInfo player = inspectPlayer(minecraft);
        String fingerprint = fingerprint(screenInfo, viewport, player, widgets);
        return new Inspection(
                screen,
                viewport,
                mouse,
                screenInfo,
                player,
                Collections.unmodifiableList(widgets),
                Collections.unmodifiableMap(targets),
                fingerprint
        );
    }

    private void inspectListener(
            Screen screen,
            GuiEventListener listener,
            String path,
            double mouseX,
            double mouseY,
            Set<Object> visited,
            List<WidgetInfo> widgets,
            Map<String, ElementTarget> targets
    ) {
        if (!visited.add(listener)) {
            return;
        }

        WidgetInfo info = describe(screen, listener, path, mouseX, mouseY);
        widgets.add(info);
        if (info.actionable()) {
            targets.put(info.id(), new ElementTarget(listener, info));
        }

        if (listener instanceof ContainerEventHandler container) {
            List<? extends GuiEventListener> children = container.children();
            for (int index = 0; index < children.size(); index++) {
                inspectListener(
                        screen,
                        children.get(index),
                        path + "/children/" + index,
                        mouseX,
                        mouseY,
                        visited,
                        widgets,
                        targets
                );
            }
        }
    }

    private WidgetInfo describe(Screen screen, GuiEventListener listener, String path, double mouseX, double mouseY) {
        String type = classify(listener);
        String text = "";
        Integer x = null;
        Integer y = null;
        Integer width = null;
        Integer height = null;
        boolean visible = true;
        boolean active = true;
        boolean focused = screen.getFocused() == listener
                || listener instanceof AbstractWidget widget && widget.isFocused();
        boolean hovered = listener.isMouseOver(mouseX, mouseY);
        Map<String, Object> attributes = new LinkedHashMap<>();

        if (listener instanceof AbstractWidget widget) {
            text = WidgetLabels.text(widget.getMessage());
            x = widget.x;
            y = widget.y;
            width = widget.getWidth();
            height = widget.getHeight();
            visible = widget.visible;
            active = widget.active;
            float[] transform = WidgetPoses.transform(widget);
            if (transform != null) {
                // The screen draws this widget on its own scaled/translated canvas; report GUI coordinates for clicks.
                attributes.put("canvasX", x);
                attributes.put("canvasY", y);
                attributes.put("canvasWidth", width);
                attributes.put("canvasHeight", height);
                attributes.put("canvasScale", transform[2]);
                x = Math.round(transform[0] + x * transform[2]);
                y = Math.round(transform[1] + y * transform[3]);
                width = Math.round(width * transform[2]);
                height = Math.round(height * transform[3]);
            }
        } else if (listener instanceof AbstractSelectionList<?> list) {
            x = list.getLeft();
            y = list.getTop();
            width = list.getWidth();
            height = list.getBottom() - list.getTop();
            attributes.put("entries", list.children().size());
            attributes.put("scroll", list.getScrollAmount());
            attributes.put("maxScroll", list.getMaxScroll());
            attributes.put("selectedClass", list.getSelected() == null ? "none" : list.getSelected().getClass().getName());
            attributes.put("selectedIndex", list.getSelected() == null ? -1 : list.children().indexOf(list.getSelected()));
        }

        if (listener instanceof EditBox editBox) {
            if (SecretTextFields.isSecret(editBox)) {
                attributes.put("value", SecretTextFields.REDACTED);
                attributes.put("highlighted", SecretTextFields.REDACTED);
                attributes.put("redacted", true);
                attributes.put("valueLength", editBox.getValue().length());
            } else {
                attributes.put("value", editBox.getValue());
                attributes.put("highlighted", editBox.getHighlighted());
            }
            attributes.put("cursor", editBox.getCursorPosition());
            attributes.put("acceptsInput", editBox.canConsumeInput());
        } else if (listener instanceof CycleButton<?> cycleButton) {
            attributes.put("value", String.valueOf(cycleButton.getValue()));
        }

        String id = elementId(screen, type, text, path, listener.getClass().getName(), x, y, width, height);
        boolean actionable = x != null && y != null && width != null && height != null && width > 0 && height > 0;
        return new WidgetInfo(
                id,
                path,
                listener.getClass().getName(),
                type,
                text,
                x,
                y,
                width,
                height,
                visible,
                active,
                focused,
                hovered,
                actionable,
                Collections.unmodifiableMap(attributes)
        );
    }

    private static String classify(GuiEventListener listener) {
        if (listener instanceof EditBox) {
            return "text_field";
        }
        if (listener instanceof CycleButton<?>) {
            return "cycle_button";
        }
        if (listener instanceof AbstractSliderButton) {
            return "slider";
        }
        if (listener instanceof Button) {
            return "button";
        }
        if (listener instanceof AbstractSelectionList<?>) {
            return "selection_list";
        }
        if (listener instanceof AbstractWidget) {
            return "widget";
        }
        return "listener";
    }

    private static String elementId(
            Screen screen,
            String type,
            String text,
            String path,
            String className,
            Integer x,
            Integer y,
            Integer width,
            Integer height
    ) {
        String screenName = screen.getClass().getSimpleName();
        String label = slug(text.isBlank() ? simpleClassName(className) : text);
        String identity = screen.getClass().getName() + '|' + type + '|' + text + '|' + path + '|'
                + className + '|' + x + '|' + y + '|' + width + '|' + height;
        return slug(screenName) + '.' + type + '.' + label + '.' + sha256(identity).substring(0, 12);
    }

    private static PlayerInfo inspectPlayer(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return new PlayerInfo(false, "none", "none", 0.0D, 0.0D, 0.0D, 0.0F, 0.0F);
        }
        String dimension = minecraft.level == null ? "none" : minecraft.level.dimension().location().toString();
        String gameMode = minecraft.gameMode == null ? "unknown" : minecraft.gameMode.getPlayerMode().getName();
        return new PlayerInfo(
                true,
                dimension,
                gameMode,
                player.getX(),
                player.getY(),
                player.getZ(),
                player.getYRot(),
                player.getXRot()
        );
    }

    private static String fingerprint(ScreenInfo screen, Viewport viewport, PlayerInfo player, List<WidgetInfo> widgets) {
        StringBuilder value = new StringBuilder(screen.className())
                .append('|').append(screen.title())
                .append('|').append(viewport.framebufferWidth()).append('x').append(viewport.framebufferHeight())
                .append('|').append(viewport.guiWidth()).append('x').append(viewport.guiHeight())
                .append('|').append(viewport.guiScale())
                .append('|').append(player.present())
                .append('|').append(player.dimension())
                .append('|').append(player.gameMode());
        for (WidgetInfo widget : widgets) {
            value.append('\n')
                    .append(widget.id()).append('|')
                    .append(widget.text()).append('|')
                    .append(widget.visible()).append('|')
                    .append(widget.active()).append('|')
                    .append(widget.focused()).append('|')
                    .append(widget.attributes());
        }
        return sha256(value.toString());
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte item : bytes) {
                hex.append(String.format(Locale.ROOT, "%02x", item));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String slug(String value) {
        String normalized = value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
        normalized = normalized.replaceAll("^_+|_+$", "");
        if (normalized.isBlank()) {
            normalized = "element";
        }
        return normalized.length() > 32 ? normalized.substring(0, 32) : normalized;
    }

    private static String simpleClassName(String className) {
        int separator = className.lastIndexOf('.');
        String simple = separator < 0 ? className : className.substring(separator + 1);
        return simple.isBlank() ? "element" : simple;
    }

    private static double scaleCoordinate(double value, int sourceSize, int targetSize) {
        return sourceSize <= 0 ? 0.0D : value * targetSize / sourceSize;
    }

    public record Inspection(
            Screen screenIdentity,
            Viewport viewport,
            Mouse mouse,
            ScreenInfo screen,
            PlayerInfo player,
            List<WidgetInfo> widgets,
            Map<String, ElementTarget> targets,
            String fingerprint
    ) {
    }

    public record ElementTarget(GuiEventListener listener, WidgetInfo info) {
    }
}

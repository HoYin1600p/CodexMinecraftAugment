package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.edition.client.ClientCompat;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.mixin.screens.EditBoxAccessor;
import com.hoyin1600p.cma.edition.screens.ScreenEpochs;
import com.hoyin1600p.cma.edition.screens.ScreenEpochTracker;
import com.hoyin1600p.cma.edition.screens.ScreenModifiers;
import com.hoyin1600p.cma.edition.screens.TextReplacementOptions;
import com.hoyin1600p.cma.edition.screens.TextFieldPrivacy;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.CreativeModeTab;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

final class ScreenActions {
    private static final int MAX_LISTED_WIDGETS = 512;

    private ScreenActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("screen.enter_world", "screen", false,
                "From a menu or disconnected screen, request one exact or sole singleplayer world; follow with wait.world.",
                WorldScreenActions::enterWorld,
                optional("folderId", "string", null, "Exact save folder ID; use alone."),
                optional("name", "string", "", "Exact world display name."),
                optional("index", "integer", null, "Current list index.").atLeast(0));
        builder.add("screen.close", "screen", false, "Close the current screen and verify world control returns.",
                arguments -> new SimpleAction("screen.close", "Close screen", ScreenActions::close));
        builder.add("screen.inspect", "observation", true,
                "Read the open screen's widgets (class, text, bounds, state) without a framebuffer capture.",
                arguments -> SimpleAction.immediate("screen.inspect", "Inspect screen",
                        context -> ActionOutcome.success("Screen read", inspect(context.minecraft()))));
        builder.add("screen.creative_tab", "screen", false,
                "Select a creative inventory tab by registry ID while the creative inventory is open.",
                arguments -> creativeTab(arguments.string("tab")),
                required("tab", "string", "Creative tab registry ID, for example minecraft:building_blocks."));
        builder.add("ui.click", "ui", false, "Click the current screen at GUI-scaled coordinates.",
                arguments -> click(arguments.number("x"), arguments.number("y"),
                        arguments.integer("button"), arguments.integer("modifiers")),
                required("x", "number", "GUI X coordinate."),
                required("y", "number", "GUI Y coordinate."),
                optional("button", "integer", 0, "Mouse button.").range(0, 7),
                optional("modifiers", "integer", 0, "GLFW modifier mask: Shift=1, Control=2, Alt=4, Super=8.").range(0, 15));
        builder.add("ui.scroll", "ui", false, "Scroll the current screen at GUI-scaled coordinates.",
                arguments -> {
                    double x = arguments.number("x");
                    double y = arguments.number("y");
                    double amount = arguments.number("amount");
                    int modifiers = arguments.integer("modifiers");
                    return SimpleAction.immediate("ui.scroll", "Scroll " + amount, context -> {
                        Screen screen = requireScreen(context.minecraft());
                        boolean handled = ScreenModifiers.with(modifiers, () -> screen.mouseScrolled(x, y, 0.0, amount));
                        return ActionOutcome.success("Dispatched screen scroll", Map.of("x", x, "y", y, "amount", amount,
                                "modifiers", modifiers, "handled", handled, "screen", screen.getClass().getName()));
                    });
                },
                required("x", "number", "GUI X coordinate."),
                required("y", "number", "GUI Y coordinate."),
                required("amount", "number", "Scroll amount; positive scrolls up."),
                optional("modifiers", "integer", 0, "Shift=1, Control=2, Alt=4, Super=8.").range(0, 15));
        builder.add("ui.key", "ui", false, "Dispatch a GLFW key press and release to the current screen.",
                arguments -> {
                    KeyEvent event = new KeyEvent(arguments.integer("keyCode"), arguments.integer("scanCode"),
                            arguments.integer("modifiers"));
                    return SimpleAction.immediate("ui.key", "Key " + event.key(), context -> {
                        Screen screen = requireScreen(context.minecraft());
                        boolean pressed = screen.keyPressed(event);
                        boolean released = screen.keyReleased(event);
                        return ActionOutcome.success("Key dispatched", Map.of("pressedHandled", pressed, "releasedHandled", released));
                    });
                },
                required("keyCode", "integer", "GLFW key code.").range(32, 348),
                optional("scanCode", "integer", 0, "Platform scan code."),
                optional("modifiers", "integer", 0, "GLFW modifier mask.").range(0, 63));
        builder.add("ui.type", "ui", false, "Type text into the focused element of the current screen.",
                arguments -> {
                    String text = arguments.string("text");
                    return SimpleAction.immediate("ui.type", "Type " + text.length() + " characters", context -> {
                        Screen screen = requireScreen(context.minecraft());
                        int accepted = 0;
                        for (int codepoint : text.codePoints().toArray()) {
                            if (screen.charTyped(new CharacterEvent(codepoint))) {
                                accepted++;
                            }
                        }
                        return ActionOutcome.success("Text typed", Map.of("characters", text.length(), "accepted", accepted));
                    });
                },
                required("text", "string", "Text to type."));
    }

    private static Screen requireScreen(Minecraft minecraft) {
        Screen screen = ClientCompat.screen(minecraft);
        if (screen == null) {
            throw new IllegalStateException("No screen is open");
        }
        return screen;
    }

    static SimpleAction replaceText(String text, long epoch, Integer x, Integer y) {
        TextReplacementOptions options = new TextReplacementOptions(text, epoch, x, y);
        return new SimpleAction("ui.replace_text", "Replace focused text", context -> {
            Minecraft minecraft = context.minecraft();
            ScreenEpochTracker.requireCurrent(options.screenEpoch(), ScreenEpochs.current(minecraft));
            if (ClientCompat.overlay(minecraft) != null) throw new IllegalStateException("A covering overlay is open");
            Screen screen = requireScreen(minecraft);
            if (options.x() != null) {
                EditBox target = screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                        .filter(box -> box.isVisible() && box.isMouseOver(options.x(), options.y())).findFirst()
                        .orElseThrow(() -> new IllegalStateException("No visible EditBox at the GUI point"));
                for (GuiEventListener child : screen.children()) {
                    if (child instanceof EditBox other && other != target) other.setFocused(false);
                }
                screen.setFocused(target);
                target.setFocused(true);
            }
            if (!(screen.getFocused() instanceof EditBox box) || !box.isVisible()
                    || !((EditBoxAccessor) box).cma$isEditable()) {
                throw new IllegalStateException("Focused widget is not an editable visible EditBox; use a typed adapter");
            }
            box.setValue(options.text());
            return current -> {
                if (ClientCompat.screen(minecraft) != screen || ClientCompat.overlay(minecraft) != null
                        || ScreenEpochs.current(minecraft) != options.screenEpoch()) {
                    return ActionOutcome.failure("Text replacement target changed; observe the screen again");
                }
                boolean redacted = TextFieldPrivacy.redact(box.getClass() != EditBox.class,
                        !((EditBoxAccessor) box).cma$formatters().isEmpty(), box.getMessage().getString());
                return ActionOutcome.success("Focused text replaced", Map.of("dispatch", "completed",
                        "verified", box.getValue().equals(options.text()), "actualText", redacted ? TextFieldPrivacy.REDACTED : box.getValue(),
                        "redacted", redacted));
            };
        });
    }

    private static ActionRun close(ActionContext context) {
        Minecraft minecraft = context.minecraft();
        Screen screen = requireScreen(minecraft);
        if (screen instanceof AbstractContainerScreen<?> && minecraft.player != null) {
            minecraft.player.closeContainer();
        } else {
            screen.onClose();
        }
        return tickContext -> ClientCompat.screen(tickContext.minecraft()) == null
                ? ActionOutcome.success("Screen closed")
                : new ActionOutcome(false, "A screen is still open after closing",
                        Map.of("screen", Describe.screen(tickContext.minecraft())));
    }

    private static SimpleAction creativeTab(String tabId) {
        Identifier id = Identifier.tryParse(tabId);
        if (id == null || !BuiltInRegistries.CREATIVE_MODE_TAB.containsKey(id)) {
            throw new IllegalArgumentException("Unknown creative tab: " + tabId);
        }
        return SimpleAction.immediate("screen.creative_tab", "Select creative tab " + tabId, context -> {
            if (!(ClientCompat.screen(context.minecraft()) instanceof CreativeModeInventoryScreen screen)) {
                throw new IllegalStateException("The creative inventory is not open; tap key.inventory in creative mode first");
            }
            CreativeModeTab tab = BuiltInRegistries.CREATIVE_MODE_TAB.getValue(id);
            int page = context.platform().selectCreativeTab(screen, tab);
            return ActionOutcome.success("Creative tab selected",
                    Map.of("tab", tabId, "title", tab.getDisplayName().getString(), "page", page));
        });
    }

    private static SimpleAction click(double x, double y, int button, int modifiers) {
        MouseButtonEvent event = new MouseButtonEvent(x, y, new MouseButtonInfo(button, modifiers));
        return SimpleAction.immediate("ui.click", "Click " + x + "," + y, context -> {
            Screen screen = requireScreen(context.minecraft());
            return ScreenModifiers.with(modifiers, () -> {
                boolean clicked = false;
                boolean released;
                try { clicked = screen.mouseClicked(event, false); }
                finally {
                    Screen target = ClientCompat.screen(context.minecraft());
                    released = target != null && target.mouseReleased(event);
                }
                return ActionOutcome.success("Click dispatched", Map.of("clickHandled", clicked, "releaseHandled", released));
            });
        });
    }

    private static Map<String, Object> inspect(Minecraft minecraft) {
        Map<String, Object> data = new LinkedHashMap<>(Describe.screen(minecraft));
        data.put("screenEpoch", ScreenEpochs.current(minecraft));
        Screen screen = ClientCompat.screen(minecraft);
        if (screen == null) {
            return data;
        }
        List<Map<String, Object>> widgets = new ArrayList<>();
        collectWidgets(screen, widgets);
        data.put("widgets", widgets);
        data.put("truncated", widgets.size() >= MAX_LISTED_WIDGETS);
        return data;
    }

    private static void collectWidgets(ContainerEventHandler container, List<Map<String, Object>> widgets) {
        for (GuiEventListener child : container.children()) {
            if (widgets.size() >= MAX_LISTED_WIDGETS) {
                return;
            }
            if (child instanceof AbstractWidget widget) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", widgets.size());
                entry.put("class", widget.getClass().getName());
                entry.put("text", widget.getMessage().getString());
                entry.put("x", widget.getX());
                entry.put("y", widget.getY());
                entry.put("width", widget.getWidth());
                entry.put("height", widget.getHeight());
                entry.put("active", widget.isActive());
                entry.put("visible", widget.visible);
                widgets.add(entry);
            }
            if (child instanceof ContainerEventHandler nested) {
                collectWidgets(nested, widgets);
            }
        }
    }
}

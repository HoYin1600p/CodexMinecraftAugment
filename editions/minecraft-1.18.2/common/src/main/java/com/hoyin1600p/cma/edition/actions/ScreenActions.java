package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.edition.client.ClientCompat;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.mixin.screens.EditBoxAccessor;
import com.hoyin1600p.cma.edition.screens.ScreenEpochs;
import com.hoyin1600p.cma.edition.screens.GuiGesture;
import com.hoyin1600p.cma.edition.screens.GesturePointer;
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
import com.hoyin1600p.cma.edition.input.CharacterEvent;
import com.hoyin1600p.cma.edition.input.KeyEvent;
import com.hoyin1600p.cma.edition.input.MouseButtonEvent;
import com.hoyin1600p.cma.edition.input.MouseButtonInfo;
import com.hoyin1600p.cma.edition.observation.WidgetLabels;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import com.hoyin1600p.cma.observation.GuiProbe;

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
                optional("index", "integer", null, "Current list index.").atLeast(0),
                optional("confirmExperimental", "boolean", true, "Press I know what I'm doing! on the experimental-settings load warning that mod worldgen can raise; result reports experimentalConfirmed."),
                optional("overlayWaitTicks", "integer", WorldScreenActions.IDLE_MENU_WAIT_TICKS,
                        "Ticks to wait for startup resource-loading/splash overlays to clear before failing.").range(20, 6000));
        builder.add("screen.close", "screen", false, "Close the current screen and verify world control returns.",
                arguments -> new SimpleAction("screen.close", "Close screen", ScreenActions::close));
        builder.add("screen.inspect", "observation", true,
                "Read the open screen's widgets (class, text, bounds, state) without a framebuffer capture. "
                        + "includeText also returns the text, item icons and tooltip lines the screen draws without widgets.",
                arguments -> new SimpleAction("screen.inspect", "Inspect screen",
                        context -> ScreenTextInspect.start(context, ClientCompat.screen(context.minecraft()) != null,
                                ctx -> inspect(ctx.minecraft()), arguments.bool("actionableOnly"),
                                arguments.bool("includeText"), arguments.integer("frames"))),
                optional("actionableOnly", "boolean", false, "Return only widgets with clickable bounds."),
                optional("includeText", "boolean", false, "Also return text, item icons and tooltips drawn by the screen "
                        + "(labels, tabs and panels that mod screens draw without widgets), with GUI positions. "
                        + "Waits for the next rendered frame(s). Appearance still needs observe.capture."),
                optional("frames", "integer", 1, "Rendered frames to merge when includeText is true.").range(1, 5),
                optional("overlays", "boolean", false, "Accepted for the Forge 1.18.2 argument set; with includeText "
                        + "this edition records every frame draw of the open screen, and has no item-list overlay to omit."));
        builder.add("screen.creative_tab", "screen", false,
                "Select a creative inventory tab by registry ID while the creative inventory is open.",
                arguments -> creativeTab(arguments.string("tab"), arguments.integer("limit")),
                required("tab", "string", "Creative tab ID, for example minecraft:building_blocks or examplemod:example_tab. "
                        + "1.18.2 tabs have no registry id: namespace:key matches the tab's language key."),
                optional("limit", "integer", 256, "Maximum items returned in data.items (data.itemCount is the full count).").range(1, 4096));
        builder.add("ui.click", "ui", false, "Click the current screen at GUI-scaled coordinates.",
                arguments -> click(arguments.number("x"), arguments.number("y"),
                        arguments.integer("button"), arguments.integer("modifiers")),
                required("x", "number", "GUI X coordinate."),
                required("y", "number", "GUI Y coordinate."),
                optional("button", "integer", 0, "Mouse button.").range(0, 7),
                optional("modifiers", "integer", 0, "GLFW modifier mask: Shift=1, Control=2, Alt=4, Super=8.").range(0, 15));
        builder.add("ui.gesture", "screen", false,
                "Bounded hover/click/double_click/drag, independent of the host cursor; inspect resulting pixels/state.",
                arguments -> gesture(GuiGesture.parse(arguments.string("kind"), arguments.array("points"),
                        arguments.integer("button"), arguments.integer("modifiers"), arguments.integer("ticks"),
                        arguments.integer("screenEpoch"))),
                required("kind", "string", "hover, click, double_click or drag."),
                required("points", "array", "1..40 GUI x/y points."),
                required("screenEpoch", "integer", "Current control observation screen epoch."),
                optional("ticks", "integer", 2, "Hold ticks.").range(1, 40),
                optional("button", "integer", 0, "Mouse button.").range(0, 2),
                optional("modifiers", "integer", 0, "Shift=1, Control=2, Alt=4.").range(0, 7));
        builder.add("ui.scroll", "ui", false, "Scroll the current screen at GUI-scaled coordinates.",
                arguments -> {
                    double x = arguments.number("x");
                    double y = arguments.number("y");
                    double amount = arguments.number("amount");
                    int modifiers = arguments.integer("modifiers");
                    return SimpleAction.immediate("ui.scroll", "Scroll " + amount, context -> {
                        Screen screen = requireScreen(context.minecraft());
                        boolean handled = ScreenModifiers.with(modifiers, () -> screen.mouseScrolled(x, y, amount));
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
                        boolean pressed = screen.keyPressed(event.key(), event.scancode(), event.modifiers());
                        boolean released = screen.keyReleased(event.key(), event.scancode(), event.modifiers());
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
                            boolean handled = true;
                            for (char character : Character.toChars(codepoint)) {
                                handled &= screen.charTyped(character, 0);
                            }
                            if (handled) accepted++;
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

    private static SimpleAction gesture(GuiGesture spec) {
        return new SimpleAction("ui.gesture", "Bounded " + spec.kind() + " GUI gesture", context -> {
            Minecraft minecraft = context.minecraft();
            ScreenEpochTracker.requireCurrent(spec.screenEpoch(), ScreenEpochs.current(minecraft));
            Screen screen = requireScreen(minecraft);
            if (ClientCompat.overlay(minecraft) != null) throw new IllegalStateException("A covering overlay is open");
            spec.requireInside(screen.width, screen.height);
            return new ActionRun() {
                private final long deadline = System.nanoTime() + 2_000_000_000L;
                private final int width = screen.width, height = screen.height;
                private int elapsed;
                private boolean down;
                private GesturePointer hover;
                private GuiGesture.Point last = spec.points().get(0);

                private boolean valid() {
                    return ClientCompat.overlay(minecraft) == null && ClientCompat.screen(minecraft) == screen
                            && width == screen.width && height == screen.height
                            && ScreenEpochs.current(minecraft) == spec.screenEpoch() && System.nanoTime() < deadline;
                }

                private MouseButtonEvent event(GuiGesture.Point point) {
                    return new MouseButtonEvent(point.x(), point.y(), new MouseButtonInfo(spec.button(), spec.modifiers()));
                }

                @Override public ActionOutcome tick(ActionContext current) {
                    if (!valid()) {
                        cancel(current);
                        return ActionOutcome.failure("Gesture target changed or deadline expired");
                    }
                    GuiGesture.Point point = spec.points().get(Math.min(spec.points().size() - 1, elapsed));
                    if (hover != null) hover.close();
                    hover = GesturePointer.acquire(point, spec.modifiers(), this::valid);
                    GuiGesture.Point previous = last;
                    last = point; // Cleanup uses the last dispatched point even when a handler throws.
                    ScreenModifiers.with(spec.modifiers(), () -> {
                        screen.mouseMoved(point.x(), point.y());
                        if (elapsed == 0 && !spec.kind().equals("hover")) {
                            down = true;
                            screen.mouseClicked(point.x(), point.y(), spec.button());
                        } else if (down && spec.kind().equals("drag")) {
                            screen.mouseDragged(point.x(), point.y(), spec.button(), point.x() - previous.x(), point.y() - previous.y());
                        }
                        return true;
                    });
                    if (++elapsed < spec.ticks() && ClientCompat.screen(minecraft) == screen) return null;
                    cancel(current);
                    if (spec.kind().equals("double_click") && ClientCompat.screen(minecraft) == screen) {
                        ScreenModifiers.with(spec.modifiers(), () -> {
                            try { screen.mouseClicked(point.x(), point.y(), spec.button()); }
                            finally {
                                Screen target = ClientCompat.screen(minecraft);
                                if (target != null) target.mouseReleased(point.x(), point.y(), spec.button());
                            }
                            return true;
                        });
                    }
                    return ActionOutcome.success("Gesture dispatched and input released", Map.of(
                            "dispatch", "completed", "verification", "required", "screenChanged", ClientCompat.screen(minecraft) != screen));
                }

                @Override public void cancel(ActionContext current) {
                    try {
                        if (down) {
                            down = false;
                            Screen target = ClientCompat.screen(minecraft);
                            if (target != null) ScreenModifiers.with(spec.modifiers(), () -> target.mouseReleased(last.x(), last.y(), spec.button()));
                        }
                    } finally {
                        if (hover != null) { hover.close(); hover = null; }
                    }
                }
            };
        });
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
                    if (child instanceof EditBox other && other != target) other.setFocus(false);
                }
                screen.setFocused(target);
                target.setFocus(true);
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
                        hasFormatter(box), WidgetLabels.text(box.getMessage()));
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

    /** 1.18.2 tabs have no registry id: match the language key (see GuiProbe.legacyTabMatches). */
    private static CreativeModeTab creativeTabById(String id) {
        for (CreativeModeTab tab : CreativeModeTab.TABS) {
            if (GuiProbe.legacyTabMatches(id, tab.getRecipeFolderName())) {
                return tab;
            }
        }
        return null;
    }

    private static SimpleAction creativeTab(String tabId, int limit) {
        if (creativeTabById(tabId) == null) {
            throw new IllegalArgumentException("Unknown creative tab: " + tabId);
        }
        return SimpleAction.immediate("screen.creative_tab", "Select creative tab " + tabId, context -> {
            if (!(ClientCompat.screen(context.minecraft()) instanceof CreativeModeInventoryScreen screen)) {
                throw new IllegalStateException("The creative inventory is not open; open it in creative mode first (key.raw key.keyboard.e)");
            }
            CreativeModeTab tab = creativeTabById(tabId);
            int page = context.platform().selectCreativeTab(screen, tab);
            List<GuiProbe.TabItem> items = new ArrayList<>();
            for (ItemStack stack : screen.getMenu().items) {
                if (!stack.isEmpty()) {
                    items.add(new GuiProbe.TabItem(Registry.ITEM.getKey(stack.getItem()).toString(),
                            stack.getHoverName().getString(), stack.getCount()));
                }
            }
            return ActionOutcome.success("Creative tab selected",
                    GuiProbe.creativeTabData(tabId, tab.getDisplayName().getString(), page, items, limit));
        });
    }

    private static SimpleAction click(double x, double y, int button, int modifiers) {
        MouseButtonEvent event = new MouseButtonEvent(x, y, new MouseButtonInfo(button, modifiers));
        return SimpleAction.immediate("ui.click", "Click " + x + "," + y, context -> {
            Screen screen = requireScreen(context.minecraft());
            return ScreenModifiers.with(modifiers, () -> {
                boolean clicked = false;
                boolean released;
                try { clicked = screen.mouseClicked(event.x(), event.y(), event.button()); }
                finally {
                    Screen target = ClientCompat.screen(context.minecraft());
                    released = target != null && target.mouseReleased(event.x(), event.y(), event.button());
                }
                return ActionOutcome.success("Click dispatched", Map.of("clickHandled", clicked, "releaseHandled", released));
            });
        });
    }

    private static Map<String, Object> inspect(Minecraft minecraft) {
        Map<String, Object> data = new LinkedHashMap<>(Describe.screenInspectMap(minecraft));
        data.put("screenEpoch", ScreenEpochs.current(minecraft));
        com.mojang.blaze3d.platform.Window window = minecraft.getWindow();
        Map<String, Object> viewport = new LinkedHashMap<>();
        viewport.put("framebufferWidth", window.getWidth());
        viewport.put("framebufferHeight", window.getHeight());
        viewport.put("guiWidth", window.getGuiScaledWidth());
        viewport.put("guiHeight", window.getGuiScaledHeight());
        viewport.put("guiScale", window.getGuiScale());
        data.put("viewport", viewport);
        Screen screen = ClientCompat.screen(minecraft);
        if (screen == null) {
            putClosedWidgets(data);
            return data;
        }
        List<Map<String, Object>> widgets = new ArrayList<>();
        collectWidgets(screen, widgets);
        data.put("widgetCount", widgets.size());
        data.put("widgets", widgets);
        data.put("truncated", widgets.size() >= MAX_LISTED_WIDGETS);
        return data;
    }

    public static void putClosedWidgets(Map<String, Object> data) {
        data.put("widgetCount", 0);
        data.put("widgets", List.of());
        data.put("truncated", false);
    }

    public static Map<String, Object> widgetEntry(
            int id,
            String className,
            String text,
            int x,
            int y,
            int width,
            int height,
            boolean active,
            boolean visible
    ) {
        String safeClass = className == null ? "" : className;
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", id);
        entry.put("class", safeClass);
        entry.put("className", safeClass);
        entry.put("text", text == null ? "" : text);
        entry.put("x", x);
        entry.put("y", y);
        entry.put("width", width);
        entry.put("height", height);
        entry.put("active", active);
        entry.put("visible", visible);
        entry.put("actionable", width > 0 && height > 0 && active && visible);
        return entry;
    }

    private static void collectWidgets(ContainerEventHandler container, List<Map<String, Object>> widgets) {
        for (GuiEventListener child : container.children()) {
            if (widgets.size() >= MAX_LISTED_WIDGETS) {
                return;
            }
            if (child instanceof AbstractWidget widget) {
                widgets.add(widgetEntry(
                        widgets.size(),
                        widget.getClass().getName(),
                        WidgetLabels.text(widget.getMessage()),
                        widget.x,
                        widget.y,
                        widget.getWidth(),
                        widget.getHeight(),
                        widget.active,
                        widget.visible));
            }
            if (child instanceof ContainerEventHandler nested) {
                collectWidgets(nested, widgets);
            }
        }
    }

    private static boolean hasFormatter(EditBox box) {
        String value = box.getValue();
        StringBuilder formatted = new StringBuilder();
        ((EditBoxAccessor) box).cma$formatter().apply(value, 0)
                .accept((index, style, codepoint) -> { formatted.appendCodePoint(codepoint); return true; });
        return !value.contentEquals(formatted);
    }
}

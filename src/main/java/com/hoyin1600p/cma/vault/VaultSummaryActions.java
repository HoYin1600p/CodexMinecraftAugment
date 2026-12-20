package com.hoyin1600p.cma.vault;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import com.hoyin1600p.cma.control.ScreenInputDispatcher;
import com.hoyin1600p.cma.observation.RenderedTextRecorder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToIntFunction;

/**
 * vault.claim_summaries: Vault Hunters opens one run summary per finished vault, a few seconds after the run ends and a
 * moment apart from each other; the screen ignores Escape and blocks input. This presses each one's Claim button until
 * none has shown for a while, so a script does not hard-code GUI coordinates or stop between two of them.
 */
public final class VaultSummaryActions {
    static final String SUMMARY_SCREEN = "VaultEndScreen";
    static final String CLAIM = "Claim";
    // VH 22 labels the button Close when the run pays nothing; pressing it also sends the claim
    static final List<String> CLAIM_LABELS = List.of(CLAIM, "Close");
    static final String BUTTON_ELEMENT = "iskallia.vault.client.gui.framework.element.ButtonElement";
    // a summary still open this long after its Claim was pressed is pressed again; on VH 22 the first press on a
    // summary whose reveal animation still runs only skips the animation
    static final int REPRESS_TICKS = 40;
    static final int TEXT_CAPTURE_TICKS = 20;

    private enum PressRoute { FRAMEWORK_BUTTON, WIDGET, DRAWN_LABEL }

    private VaultSummaryActions() {
    }

    /**
     * VH 3.x draws the summary with its own GUI framework: its one ButtonElement (Claim) has no text and is not a
     * vanilla widget, so its bounds come from the framework's public x()/y()/width()/height() and it gets a real
     * mouse press and release at its centre.
     */
    static boolean pressFrameworkButton(Screen screen) {
        for (GuiEventListener child : screen.children()) {
            if (!isFrameworkButton(child.getClass())) {
                continue;
            }
            double[] centre = centre(child);
            if (centre == null) {
                continue;
            }
            return click(screen, centre[0], centre[1]);
        }
        return false;
    }

    /**
     * The GUI point at the centre of the drawn Claim (or Close) label. VH 22 draws the summary as an immediate-mode
     * canvas whose buttons are hit areas registered while rendering, so only the label's drawn position locates it.
     *
     * @return {x, y}, or null when no label was drawn
     */
    static double[] labelCentre(List<RenderedTextRecorder.Entry> entries, ToIntFunction<String> textWidth, int lineHeight) {
        for (String label : CLAIM_LABELS) {
            for (RenderedTextRecorder.Entry entry : entries) {
                if (entry.source().equals("font") && entry.text().equalsIgnoreCase(label)) {
                    return new double[]{entry.x() + textWidth.applyAsInt(entry.text()) / 2.0D, entry.y() + lineHeight / 2.0D};
                }
            }
        }
        return null;
    }

    private static boolean click(Screen screen, double x, double y) {
        boolean pressed = ScreenInputDispatcher.click(screen, x, y, 0, true);
        Screen current = Minecraft.getInstance().screen;
        if (current != null) {
            ScreenInputDispatcher.click(current, x, y, 0, false);
        }
        return pressed;
    }

    private static boolean isFrameworkButton(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (current.getName().equals(BUTTON_ELEMENT)) {
                return true;
            }
        }
        return false;
    }

    private static double[] centre(Object element) {
        try {
            int x = (Integer) element.getClass().getMethod("x").invoke(element);
            int y = (Integer) element.getClass().getMethod("y").invoke(element);
            int width = (Integer) element.getClass().getMethod("width").invoke(element);
            int height = (Integer) element.getClass().getMethod("height").invoke(element);
            return new double[]{x + width / 2.0D, y + height / 2.0D};
        }
        catch (ReflectiveOperationException | ClassCastException exception) {
            return null;
        }
    }

    /** Whether nothing more is to be claimed: no summary for {@code quietTicks} after the last one. */
    static boolean isDone(int ticksWithoutSummary, int quietTicks) {
        return ticksWithoutSummary >= quietTicks;
    }

    public static ControlAction claimSummaries(int quietTicks, int timeoutTicks) {
        int quiet = Math.max(1, Math.min(600, quietTicks));
        int timeout = Math.max(quiet, Math.min(6000, timeoutTicks));
        return new ControlAction() {
            @Override
            public String type() {
                return "vault.claim_summaries";
            }

            @Override
            public String describe() {
                return "Claim every Vault Hunters run summary until none has shown for " + quiet + " ticks";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return new ClaimExecution(quiet, timeout);
            }
        };
    }

    private static final class ClaimExecution implements ActionExecution {
        private final int quiet;
        private final int timeout;
        private int elapsed;
        private int ticksWithoutSummary;
        private int claimed;
        private int presses;
        // the button is pressed once per summary; the next one appears after a short delay
        private Screen lastAttemptScreen;
        private int lastAttemptTick;
        private Screen lastCountedScreen;
        private int captureStartTick = -1;
        private PressRoute lastRoute;
        private String lastMiss;

        private ClaimExecution(int quiet, int timeout) {
            this.quiet = quiet;
            this.timeout = timeout;
        }

        @Override
        public ActionOutcome tick(ControlContext context) {
            elapsed++;
            Screen screen = context.minecraft().screen;
            boolean summaryOpen = screen != null && screen.getClass().getSimpleName().equals(SUMMARY_SCREEN);
            if (!summaryOpen) {
                cancelCapture();
                ticksWithoutSummary++;
                if (isDone(ticksWithoutSummary, quiet)) {
                    return ActionOutcome.success(claimed == 0 ? "No run summary to claim" : "Claimed the run summaries",
                            data(false));
                }
            }
            else {
                ticksWithoutSummary = 0;
                boolean pressDue = screen != lastAttemptScreen || elapsed - lastAttemptTick >= REPRESS_TICKS;
                if ((pressDue || captureStartTick >= 0) && press(context.minecraft(), screen)) {
                    if (screen != lastCountedScreen) {
                        claimed++;
                        lastCountedScreen = screen;
                    }
                    presses++;
                    lastAttemptScreen = screen;
                    lastAttemptTick = elapsed;
                }
            }
            if (elapsed >= timeout) {
                cancelCapture();
                return new ActionOutcome(false, "Run summaries were still open after " + timeout + " ticks"
                        + (lastMiss == null ? "" : ": " + lastMiss), data(summaryOpen));
            }
            return null;
        }

        @Override
        public void cancel(ControlContext context) {
            cancelCapture();
        }

        /** Presses Claim by the first route that finds it; the drawn-label route takes a rendered frame to read. */
        private boolean press(Minecraft minecraft, Screen screen) {
            if (captureStartTick < 0) {
                if (pressFrameworkButton(screen)) {
                    lastRoute = PressRoute.FRAMEWORK_BUTTON;
                    return true;
                }
                Optional<Map<String, Object>> widget = CodexMinecraftAugment.observations().clickCurrentElementByText(CLAIM, 0);
                if (widget.isPresent()) {
                    lastRoute = PressRoute.WIDGET;
                    return true;
                }
                RenderedTextRecorder.arm(1);
                captureStartTick = elapsed;
                return false;
            }
            if (!RenderedTextRecorder.complete()) {
                if (elapsed - captureStartTick > TEXT_CAPTURE_TICKS) {
                    cancelCapture();
                    lastMiss = "no frame of the summary rendered within " + TEXT_CAPTURE_TICKS + " ticks to locate Claim";
                    lastAttemptTick = elapsed;
                    lastAttemptScreen = screen;
                }
                return false;
            }
            List<RenderedTextRecorder.Entry> entries = RenderedTextRecorder.take().entries();
            captureStartTick = -1;
            double[] point = labelCentre(entries, minecraft.font::width, minecraft.font.lineHeight);
            if (point == null) {
                lastMiss = "the summary drew no Claim or Close label";
                lastAttemptTick = elapsed;
                lastAttemptScreen = screen;
                return false;
            }
            lastRoute = PressRoute.DRAWN_LABEL;
            click(screen, point[0], point[1]);
            return true;
        }

        private void cancelCapture() {
            if (captureStartTick >= 0) {
                RenderedTextRecorder.cancel();
                captureStartTick = -1;
            }
        }

        private Map<String, Object> data(boolean summaryOpen) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("claimed", claimed);
            data.put("presses", presses);
            data.put("elapsedTicks", elapsed);
            data.put("summaryOpen", summaryOpen);
            if (lastRoute != null) {
                data.put("route", lastRoute.name().toLowerCase(Locale.ROOT));
            }
            return data;
        }
    }
}

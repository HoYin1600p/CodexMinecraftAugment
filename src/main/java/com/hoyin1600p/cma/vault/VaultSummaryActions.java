package com.hoyin1600p.cma.vault;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;

import java.util.Map;
import java.util.Optional;

/**
 * vault.claim_summaries: Vault Hunters opens one run summary per finished vault, a few seconds after the run ends and a
 * moment apart from each other; the screen ignores Escape and blocks input. This presses each one's Claim button until
 * none has shown for a while, so a script does not hard-code GUI coordinates or stop between two of them.
 */
public final class VaultSummaryActions {
    static final String SUMMARY_SCREEN = "VaultEndScreen";
    static final String CLAIM = "Claim";
    static final String BUTTON_ELEMENT = "iskallia.vault.client.gui.framework.element.ButtonElement";
    // a summary still open this long after its Claim was pressed is pressed again
    static final int REPRESS_TICKS = 40;

    private VaultSummaryActions() {
    }

    /**
     * The summary is drawn with Vault Hunters' own GUI framework: its one ButtonElement (Claim) has no text and is not a
     * vanilla widget, so its bounds come from the framework's public x()/y()/width()/height() and it gets a real
     * mouse press and release at its centre. A vanilla button labelled Claim is the fallback.
     */
    static boolean pressClaim(Screen screen) {
        for (GuiEventListener child : screen.children()) {
            if (!isFrameworkButton(child.getClass())) {
                continue;
            }
            double[] centre = centre(child);
            if (centre == null) {
                continue;
            }
            boolean pressed = screen.mouseClicked(centre[0], centre[1], 0);
            screen.mouseReleased(centre[0], centre[1], 0);
            return pressed;
        }
        Optional<Map<String, Object>> click = CodexMinecraftAugment.observations().clickCurrentElementByText(CLAIM, 0);
        return click.isPresent();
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
                return "vault_claim_summaries";
            }

            @Override
            public String describe() {
                return "Claim every Vault Hunters run summary until none has shown for " + quiet + " ticks";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return new ActionExecution() {
                    private int elapsed;
                    private int ticksWithoutSummary;
                    private int claimed;
                    // the button is pressed once per summary; the next one appears after a short delay
                    private Screen lastClaimedScreen;
                    private int lastPressTick;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        elapsed++;
                        Screen screen = tickContext.minecraft().screen;
                        boolean summaryOpen = screen != null && screen.getClass().getSimpleName().equals(SUMMARY_SCREEN);
                        if (!summaryOpen) {
                            ticksWithoutSummary++;
                            if (isDone(ticksWithoutSummary, quiet)) {
                                return ActionOutcome.success(claimed == 0 ? "No run summary to claim" : "Claimed the run summaries",
                                        Map.of("claimed", claimed, "elapsedTicks", elapsed));
                            }
                        }
                        else {
                            ticksWithoutSummary = 0;
                            boolean newSummary = screen != lastClaimedScreen;
                            if ((newSummary || elapsed - lastPressTick >= REPRESS_TICKS) && pressClaim(screen)) {
                                if (newSummary) {
                                    claimed++;
                                }
                                lastClaimedScreen = screen;
                                lastPressTick = elapsed;
                            }
                        }
                        if (elapsed >= timeout) {
                            return new ActionOutcome(false, "Run summaries were still open after " + timeout + " ticks",
                                    Map.of("claimed", claimed, "summaryOpen", summaryOpen));
                        }
                        return null;
                    }
                };
            }
        };
    }
}

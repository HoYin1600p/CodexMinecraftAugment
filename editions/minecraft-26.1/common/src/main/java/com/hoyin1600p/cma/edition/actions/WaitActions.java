package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.edition.client.ClientCompat;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.observation.WidgetLabels;
import com.hoyin1600p.cma.edition.state.IncidentSampler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

final class WaitActions {
    private WaitActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("wait", "wait", true, "Wait for client ticks.",
                arguments -> {
                    int ticks = arguments.integer("ticks");
                    return new SimpleAction("wait", "Wait " + ticks + " ticks", context -> new ActionRun() {
                        private int elapsed;

                        @Override
                        public ActionOutcome tick(ActionContext tickContext) {
                            return ++elapsed >= ticks ? ActionOutcome.success("Waited " + ticks + " ticks") : null;
                        }
                    });
                },
                required("ticks", "integer", "Client ticks to wait.").range(0, 72000));
        builder.add("wait.world", "wait", true,
                "Wait for a playable client world; fails at once with the reason when a disconnect screen shows.",
                arguments -> world(arguments.integer("timeoutTicks")),
                optional("timeoutTicks", "integer", 1200, "Wait timeout.").range(1, 144000));
        builder.add("wait.screen", "wait", true, "Wait for a screen whose class or title contains the text.",
                arguments -> {
                    String contains = arguments.string("contains");
                    return until("wait.screen", "Wait for screen " + contains, arguments.integer("timeoutTicks"),
                            minecraft -> screenMatches(minecraft, contains),
                            "No matching screen: " + contains, minecraft -> "");
                },
                required("contains", "string", "Screen class/title substring."),
                optional("timeoutTicks", "integer", 1200, "Wait timeout.").range(1, 144000));
        builder.add("wait.chunks", "wait", true,
                "Wait until the level renderer reports every visible section compiled for consecutive ticks; "
                        + "use after teleports and block changes before capturing screenshots.",
                arguments -> chunks(arguments.integer("stableTicks"), arguments.integer("timeoutTicks")),
                optional("stableTicks", "integer", 10, "Consecutive ticks with all sections rendered.").range(1, 200),
                optional("timeoutTicks", "integer", 600, "Wait timeout.").range(1, 144000));
    }

    static boolean screenMatches(Minecraft minecraft, String contains) {
        Screen screen = ClientCompat.screen(minecraft);
        if (screen == null) {
            return false;
        }
        String needle = contains.toLowerCase(Locale.ROOT);
        return screen.getClass().getName().toLowerCase(Locale.ROOT).contains(needle)
                || WidgetLabels.text(screen.getTitle()).toLowerCase(Locale.ROOT).contains(needle);
    }

    /** wait.world; a refused or lost connection does not turn into a world, so it fails at once with the reason. */
    static SimpleAction world(int timeoutTicks) {
        return until("wait.world", "Wait for world", timeoutTicks,
                minecraft -> minecraft.player != null && minecraft.level != null && ClientCompat.screen(minecraft) == null,
                "No playable world without an open screen",
                minecraft -> IncidentSampler.disconnectText(ClientCompat.screen(minecraft)));
    }

    private static SimpleAction until(
            String type,
            String describe,
            int timeoutTicks,
            Predicate<Minecraft> condition,
            String failure,
            Function<Minecraft, String> disconnect
    ) {
        return new SimpleAction(type, describe, context -> new ActionRun() {
            private int elapsed;

            @Override
            public ActionOutcome tick(ActionContext tickContext) {
                if (condition.test(tickContext.minecraft())) {
                    return ActionOutcome.success("Condition met after " + elapsed + " ticks",
                            Map.of("elapsedTicks", elapsed));
                }
                String disconnectText = disconnect.apply(tickContext.minecraft());
                if (!disconnectText.isEmpty()) {
                    return new ActionOutcome(false, "Disconnected instead of reaching a world: " + disconnectText,
                            Map.of("elapsedTicks", elapsed, "disconnect", disconnectText));
                }
                if (++elapsed >= timeoutTicks) {
                    return new ActionOutcome(false, failure + " after " + timeoutTicks + " ticks",
                            Map.of("screen", Describe.screen(tickContext.minecraft())));
                }
                return null;
            }
        });
    }

    private static SimpleAction chunks(int stableTicks, int timeoutTicks) {
        return new SimpleAction("wait.chunks", "Wait for rendered sections", context -> {
            Describe.requirePlayer(context.minecraft());
            return new ActionRun() {
                private int elapsed;
                private int stable;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    boolean rendered = tickContext.minecraft().levelRenderer.hasRenderedAllSections();
                    stable = rendered ? stable + 1 : 0;
                    elapsed++;
                    if (stable >= stableTicks) {
                        return ActionOutcome.success("All sections rendered", Map.of("elapsedTicks", elapsed));
                    }
                    if (elapsed >= timeoutTicks) {
                        return new ActionOutcome(false, "Sections were still compiling after " + timeoutTicks + " ticks",
                                Map.of("renderedSections", ClientCompat.renderedSections(tickContext.minecraft())));
                    }
                    return null;
                }
            };
        });
    }
}

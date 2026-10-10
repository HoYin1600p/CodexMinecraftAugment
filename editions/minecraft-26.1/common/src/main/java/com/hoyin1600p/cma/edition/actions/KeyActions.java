package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.HeldKeys;
import net.minecraft.client.KeyMapping;

import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

final class KeyActions {
    private KeyActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("key.press", "input", false, "Press and hold a Minecraft key mapping until key.release.",
                arguments -> {
                    String name = arguments.string("key");
                    return SimpleAction.immediate("key.press", "Press " + name, context -> {
                        KeyMapping mapping = HeldKeys.resolve(name);
                        context.heldKeys().press(mapping);
                        HeldKeys.click(mapping);
                        return ActionOutcome.success("Pressed key binding", Map.of("key", mapping.getName(), "down", true));
                    });
                },
                required("key", "string", "Key mapping translation key, for example key.inventory."));
        builder.add("key.release", "input", false, "Release a Minecraft key mapping.",
                arguments -> {
                    String name = arguments.string("key");
                    return SimpleAction.immediate("key.release", "Release " + name, context -> {
                        context.heldKeys().release(HeldKeys.resolve(name));
                        return ActionOutcome.success("Released key binding", Map.of("key", name, "down", false));
                    });
                },
                required("key", "string", "Key mapping translation key."));
        builder.add("key.tap", "input", false,
                "Tap a Minecraft key mapping: one click plus a held state for the given ticks.",
                arguments -> tap(arguments.string("key"), arguments.integer("ticks")),
                required("key", "string", "Key mapping translation key."),
                optional("ticks", "integer", 1, "Ticks to hold.").range(1, 1200));
        builder.add("key.release_all", "input", false, "Release all CMA-owned input.",
                arguments -> SimpleAction.immediate("key.release_all", "Release all keys", context -> {
                    int released = context.heldKeys().releaseAll();
                    return ActionOutcome.success("Released CMA-controlled inputs", Map.of("released", released));
                }));
    }

    private static SimpleAction tap(String name, int ticks) {
        return new SimpleAction("key.tap", "Tap " + name + " for " + ticks + " ticks", context -> {
            KeyMapping mapping = HeldKeys.resolve(name);
            context.heldKeys().press(mapping);
            HeldKeys.click(mapping);
            return new ActionRun() {
                private int elapsed;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    if (++elapsed < ticks) {
                        return null;
                    }
                    tickContext.heldKeys().release(mapping);
                    return ActionOutcome.success("Tapped key binding", Map.of("key", mapping.getName(), "holdTicks", ticks));
                }

                @Override
                public void cancel(ActionContext cancelContext) {
                    cancelContext.heldKeys().release(mapping);
                }
            };
        });
    }
}

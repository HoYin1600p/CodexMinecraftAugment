package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.HeldKeys;
import com.mojang.blaze3d.platform.InputConstants;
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
                        context.heldKeys().press(HeldKeys.resolve(name));
                        return ActionOutcome.success("Key held", Map.of("key", name));
                    });
                },
                required("key", "string", "Key mapping translation key, for example key.inventory."));
        builder.add("key.release", "input", false, "Release a Minecraft key mapping.",
                arguments -> {
                    String name = arguments.string("key");
                    return SimpleAction.immediate("key.release", "Release " + name, context -> {
                        context.heldKeys().release(HeldKeys.resolve(name));
                        return ActionOutcome.success("Key released", Map.of("key", name));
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
                    context.heldKeys().releaseAll();
                    return ActionOutcome.success("All CMA-held keys released");
                }));
    }

    private static SimpleAction tap(String name, int ticks) {
        return new SimpleAction("key.tap", "Tap " + name + " for " + ticks + " ticks", context -> {
            KeyMapping mapping = HeldKeys.resolve(name);
            if (mapping.isUnbound()) {
                throw new IllegalStateException("Key mapping " + name + " is unbound");
            }
            context.heldKeys().press(mapping);
            KeyMapping.click(InputConstants.getKey(mapping.saveString()));
            return new ActionRun() {
                private int elapsed;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    if (++elapsed < ticks) {
                        return null;
                    }
                    tickContext.heldKeys().release(mapping);
                    return ActionOutcome.success("Key tapped", Map.of("key", name, "ticks", ticks));
                }

                @Override
                public void cancel(ActionContext cancelContext) {
                    cancelContext.heldKeys().release(mapping);
                }
            };
        });
    }
}

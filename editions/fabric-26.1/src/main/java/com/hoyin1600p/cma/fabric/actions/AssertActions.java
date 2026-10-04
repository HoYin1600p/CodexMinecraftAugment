package com.hoyin1600p.cma.fabric.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import net.fabricmc.loader.api.FabricLoader;

import java.util.Map;

import static com.hoyin1600p.cma.fabric.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.fabric.actions.ArgumentSchema.required;

final class AssertActions {
    private AssertActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("assert.mod", "assertion", true, "Assert whether a mod is loaded.",
                arguments -> {
                    String modId = arguments.string("modId");
                    boolean expected = arguments.bool("loaded");
                    return SimpleAction.immediate("assert.mod", "Assert mod " + modId, context -> {
                        boolean loaded = FabricLoader.getInstance().isModLoaded(modId);
                        String version = FabricLoader.getInstance().getModContainer(modId)
                                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                                .orElse("");
                        Map<String, Object> data = Map.of("modId", modId, "loaded", loaded, "version", version);
                        return loaded == expected
                                ? ActionOutcome.success("Mod state matches", data)
                                : new ActionOutcome(false, modId + (loaded ? " is loaded" : " is not loaded"), data);
                    });
                },
                required("modId", "string", "Fabric mod ID."),
                optional("loaded", "boolean", true, "Expected state."));
        builder.add("assert.dimension", "assertion", true, "Assert the current dimension.",
                arguments -> {
                    String expected = arguments.string("dimension");
                    return SimpleAction.immediate("assert.dimension", "Assert dimension " + expected, context -> {
                        Describe.requirePlayer(context.minecraft());
                        String actual = context.minecraft().level.dimension().identifier().toString();
                        return actual.equals(expected)
                                ? ActionOutcome.success("Dimension matches", Map.of("dimension", actual))
                                : new ActionOutcome(false, "Dimension is " + actual, Map.of("dimension", actual));
                    });
                },
                required("dimension", "string", "Expected dimension registry ID."));
        builder.add("assert.screen", "assertion", true, "Assert the current screen class or title contains the text.",
                arguments -> {
                    String contains = arguments.string("contains");
                    return SimpleAction.immediate("assert.screen", "Assert screen " + contains, context -> {
                        Map<String, Object> screen = Describe.screen(context.minecraft());
                        return WaitActions.screenMatches(context.minecraft(), contains)
                                ? ActionOutcome.success("Screen matches", screen)
                                : new ActionOutcome(false, "Screen does not contain " + contains, screen);
                    });
                },
                required("contains", "string", "Screen class/title substring."));
    }
}

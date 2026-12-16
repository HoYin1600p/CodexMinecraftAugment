package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.baritone.BaritoneService;
import net.minecraft.core.BlockPos;

import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/**
 * Registers the four Baritone navigation actions ({@code baritone.goto}, {@code baritone.stop},
 * {@code baritone.policy}, {@code baritone.status}) with root-identical schemas and zero direct
 * {@code baritone.*} imports.
 */
public final class BaritoneActions {
    private BaritoneActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        builder.add("baritone.goto", "navigation", false,
                "Navigate with the embedded conservative Baritone.",
                arguments -> {
                    BlockPos target = new BlockPos(
                            arguments.integer("x"),
                            arguments.integer("y"),
                            arguments.integer("z"));
                    int radius = arguments.integer("radius");
                    int maximumFallbackRadius = Math.max(radius, arguments.integer("maximumFallbackRadius"));
                    return BaritoneNavigation.navigateTo(BaritoneService.get(), target, radius, maximumFallbackRadius);
                },
                required("x", "integer", "Block X."),
                required("y", "integer", "Block Y."),
                required("z", "integer", "Block Z."),
                optional("radius", "integer", 0, "Goal radius.").range(0, 128),
                optional("maximumFallbackRadius", "integer", 2,
                        "Maximum near-goal radius if the exact goal is unreachable.").range(0, 128));

        builder.add("baritone.stop", "navigation", false,
                "Stop active Baritone navigation.",
                arguments -> SimpleAction.immediate("baritone.stop", "Stop all Baritone pathing", context ->
                        ActionOutcome.success(BaritoneService.get().stopIfPresent()
                                ? "Stopped Baritone pathing"
                                : "Baritone had no active path")));

        builder.add("baritone.policy", "navigation", false,
                "Reapply the configured Baritone safety policy.",
                arguments -> SimpleAction.immediate("baritone.policy", "Apply CMA Baritone policy", context -> {
                    Map<String, Object> applied = BaritoneService.get().reloadAndApplyPolicy();
                    return ActionOutcome.success("Applied CMA Baritone policy", applied);
                }));

        builder.add("baritone.status", "navigation", true,
                "Read embedded Baritone runtime, pathing and policy state.",
                arguments -> SimpleAction.immediate("baritone.status", "Read Baritone status", context ->
                        ActionOutcome.success("Read Baritone status", BaritoneService.get().status())));
    }
}

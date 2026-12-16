package com.hoyin1600p.cma.edition.actions;

import com.google.gson.JsonObject;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.baritone.BaritoneService;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;
import com.hoyin1600p.cma.edition.state.PlayerCompat;
import com.hoyin1600p.cma.edition.world.CheckpointStore;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/**
 * Registers Baritone-backed world actions ({@code world.checkpoint.return} and
 * {@code world.harvest.tree}) with root-identical schemas and zero direct {@code baritone.*} imports.
 */
public final class BaritoneWorldActions {
    private BaritoneWorldActions() {
    }

    public static void registerCheckpointReturn(ActionCatalog.Builder builder, CheckpointStore store) {
        builder.add("world.checkpoint.return", "world", false,
                "Navigate to a saved checkpoint.",
                arguments -> returnToCheckpoint(store, arguments.string("name"), arguments.integer("radius")),
                required("name", "string", "Checkpoint name."),
                optional("radius", "integer", 0, "Goal radius.").range(0, 128));
    }

    public static void registerTreeHarvest(ActionCatalog.Builder builder) {
        Function<JsonObject, EditionAction> mineDelegate = builder.delegate("world.mine.block");
        builder.add("world.harvest.tree", "world", false,
                "Navigate to and harvest one bounded connected tree with verified normal attack input.",
                arguments -> TreeHarvestAction.create(
                        BaritoneService.get(),
                        mineDelegate,
                        arguments.integer("searchRadius"),
                        arguments.integer("maximumLogs"),
                        arguments.integer("minimumDrops")),
                optional("searchRadius", "integer", 16, "Nearest-tree search radius.").range(1, 128),
                optional("maximumLogs", "integer", 64, "Maximum connected logs.").range(1, 256),
                optional("minimumDrops", "integer", 1, "Minimum collected log-item delta.").range(0, 256));
    }

    private static EditionAction returnToCheckpoint(CheckpointStore store, String name, int radius) {
        return new SimpleAction(
                "world.checkpoint.return",
                "Return to checkpoint " + name + " within " + radius + " block(s)",
                context -> {
                    CheckpointStore.Checkpoint checkpoint = store.get(name)
                            .orElseThrow(() -> new IllegalArgumentException("Unknown checkpoint: " + name));
                    Describe.requirePlayer(context.minecraft());
                    String currentDimension = PlayerCompat.dimensionId(context.minecraft().level);
                    if (!checkpoint.dimension().equals(currentDimension)) {
                        throw new IllegalStateException(
                                "Checkpoint is in " + checkpoint.dimension()
                                        + ", current dimension is " + currentDimension);
                    }
                    BlockPos target = new BlockPos(
                            Mth.floor(checkpoint.x()),
                            Mth.floor(checkpoint.y()),
                            Mth.floor(checkpoint.z()));
                    ActionRun navigation = BaritoneNavigation.navigateTo(BaritoneService.get(), target, radius)
                            .start(context);
                    return new ActionRun() {
                        @Override
                        public ActionOutcome tick(ActionContext tickContext) throws Exception {
                            ActionOutcome outcome = navigation.tick(tickContext);
                            if (outcome == null) {
                                return null;
                            }
                            if (!outcome.success()) {
                                return outcome;
                            }
                            LocalPlayer current = Describe.requirePlayer(tickContext.minecraft());
                            ViewActions.setRotation(current, checkpoint.yaw(), checkpoint.pitch());
                            Map<String, Object> data = new LinkedHashMap<>(outcome.data());
                            data.put("checkpoint", checkpoint.data());
                            data.put("positionError", current.position().distanceTo(
                                    new Vec3(checkpoint.x(), checkpoint.y(), checkpoint.z())));
                            return ActionOutcome.success("Returned to checkpoint " + checkpoint.name(), data);
                        }

                        @Override
                        public void cancel(ActionContext cancelContext) {
                            navigation.cancel(cancelContext);
                        }
                    };
                }
        );
    }
}

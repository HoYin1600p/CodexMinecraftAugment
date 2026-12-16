package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.world.CheckpointStore;

import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/** Saved player positions (checkpoints). Tier-1 parity with the Forge line; registered from {@link ActionCatalog#standard()}. */
public final class CheckpointActions {
    private CheckpointActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        CheckpointStore store = new CheckpointStore();
        builder.add("world.checkpoint.save", "world", false, "Save a process-local player checkpoint.",
                arguments -> SimpleAction.immediate("world.checkpoint.save", "Save checkpoint " + arguments.string("name"), context -> {
                    var player = Describe.requirePlayer(context.minecraft());
                    var checkpoint = store.save(arguments.string("name"), context.minecraft().level.dimension().identifier().toString(),
                            player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
                    return ActionOutcome.success("Saved checkpoint " + checkpoint.name(), checkpoint.data());
                }), required("name", "string", "Checkpoint name."));
        builder.add("world.checkpoint.list", "world", true, "List process-local checkpoints.",
                arguments -> SimpleAction.immediate("world.checkpoint.list", "List checkpoints", context -> {
                    var checkpoints = store.list().stream().map(CheckpointStore.Checkpoint::data).toList();
                    return ActionOutcome.success("Found " + checkpoints.size() + " checkpoint(s)",
                            Map.of("count", checkpoints.size(), "checkpoints", checkpoints));
                }));
        builder.add("world.checkpoint.delete", "world", false, "Delete one checkpoint.",
                arguments -> SimpleAction.immediate("world.checkpoint.delete", "Delete checkpoint " + arguments.string("name"),
                        context -> store.remove(arguments.string("name"))
                                .map(checkpoint -> ActionOutcome.success("Deleted checkpoint " + checkpoint.name(), checkpoint.data()))
                                .orElseGet(() -> ActionOutcome.failure("Unknown checkpoint: " + arguments.string("name")))),
                required("name", "string", "Checkpoint name."));
        builder.add("world.checkpoint.clear", "world", false, "Delete all checkpoints.",
                arguments -> SimpleAction.immediate("world.checkpoint.clear", "Clear checkpoints", context -> {
                    int count = store.clear();
                    return ActionOutcome.success("Cleared " + count + " checkpoint(s)", Map.of("cleared", count));
                }));
        BaritoneWorldActions.registerCheckpointReturn(builder, store);
    }
}

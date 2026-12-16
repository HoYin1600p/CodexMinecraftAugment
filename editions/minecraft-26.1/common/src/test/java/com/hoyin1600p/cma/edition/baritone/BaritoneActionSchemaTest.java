package com.hoyin1600p.cma.edition.baritone;

import com.google.gson.JsonObject;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.actions.ActionSchema;
import com.hoyin1600p.cma.edition.actions.ArgumentSchema;
import com.hoyin1600p.cma.edition.actions.BaritoneActions;
import com.hoyin1600p.cma.edition.actions.BaritoneWorldActions;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;
import com.hoyin1600p.cma.edition.world.CheckpointStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BaritoneActionSchemaTest {
    @Test
    void registersBaritoneAndWorldActionsWithExpectedSchemas() {
        ActionCatalog.Builder builder = new ActionCatalog.Builder();
        builder.add("world.mine.block", "world", false, "Mine block.",
                args -> stubAction("world.mine.block"),
                ArgumentSchema.required("x", "integer", "X"),
                ArgumentSchema.required("y", "integer", "Y"),
                ArgumentSchema.required("z", "integer", "Z"),
                ArgumentSchema.optional("expectedSelector", "string", "*", "Selector"),
                ArgumentSchema.optional("maximumTicks", "integer", 300, "Ticks").range(1, 1200));
        BaritoneActions.register(builder);
        BaritoneWorldActions.registerCheckpointReturn(builder, new CheckpointStore());
        BaritoneWorldActions.registerTreeHarvest(builder);
        ActionCatalog catalog = builder.build();

        ActionSchema gotoSchema = catalog.schema("baritone.goto");
        assertNotNull(gotoSchema);
        assertEquals("navigation", gotoSchema.category());
        assertFalse(gotoSchema.readOnly());
        assertEquals(List.of("x", "y", "z", "radius", "maximumFallbackRadius"),
                gotoSchema.arguments().stream().map(ArgumentSchema::name).toList());

        ActionSchema statusSchema = catalog.schema("baritone.status");
        assertNotNull(statusSchema);
        assertEquals("navigation", statusSchema.category());
        assertTrue(statusSchema.readOnly());
        assertTrue(statusSchema.arguments().isEmpty());

        ActionSchema stopSchema = catalog.schema("baritone.stop");
        assertNotNull(stopSchema);
        assertFalse(stopSchema.readOnly());

        ActionSchema policySchema = catalog.schema("baritone.policy");
        assertNotNull(policySchema);
        assertFalse(policySchema.readOnly());

        ActionSchema checkpointReturn = catalog.schema("world.checkpoint.return");
        assertNotNull(checkpointReturn);
        assertEquals("world", checkpointReturn.category());
        assertEquals(List.of("name", "radius"),
                checkpointReturn.arguments().stream().map(ArgumentSchema::name).toList());

        ActionSchema harvestTree = catalog.schema("world.harvest.tree");
        assertNotNull(harvestTree);
        assertEquals("world", harvestTree.category());
        assertEquals(List.of("searchRadius", "maximumLogs", "minimumDrops"),
                harvestTree.arguments().stream().map(ArgumentSchema::name).toList());

        // Radius > default maximumFallbackRadius (2) is accepted without failing argument validation.
        JsonObject gotoArgs = new JsonObject();
        gotoArgs.addProperty("x", 10);
        gotoArgs.addProperty("y", 64);
        gotoArgs.addProperty("z", -5);
        gotoArgs.addProperty("radius", 6);
        assertNotNull(catalog.create("baritone.goto", gotoArgs));
    }

    @Test
    void builderDelegateValidatesArgumentsAndRejectsUnregisteredTargets() {
        ActionCatalog.Builder builder = new ActionCatalog.Builder();
        assertThrows(IllegalStateException.class, () -> builder.delegate("world.mine.block"));

        builder.add("world.mine.block", "world", false, "Mine block.",
                args -> stubAction("mine:" + args.integer("x") + ":" + args.string("expectedSelector")),
                ArgumentSchema.required("x", "integer", "X"),
                ArgumentSchema.optional("expectedSelector", "string", "*", "Selector"),
                ArgumentSchema.optional("maximumTicks", "integer", 300, "Ticks").range(1, 1200));

        Function<JsonObject, EditionAction> delegate = builder.delegate("world.mine.block");

        JsonObject valid = new JsonObject();
        valid.addProperty("x", 42);
        valid.addProperty("expectedSelector", "#minecraft:logs");
        EditionAction action = delegate.apply(valid);
        assertEquals("mine:42:#minecraft:logs", action.type());

        // Missing required argument fails schema validation.
        assertThrows(IllegalArgumentException.class, () -> delegate.apply(new JsonObject()));

        // Out-of-range optional argument fails schema validation.
        JsonObject outOfRange = new JsonObject();
        outOfRange.addProperty("x", 1);
        outOfRange.addProperty("maximumTicks", 5000);
        assertThrows(IllegalArgumentException.class, () -> delegate.apply(outOfRange));

        // Unknown argument fails schema validation.
        JsonObject unknown = new JsonObject();
        unknown.addProperty("x", 1);
        unknown.addProperty("unexpected", true);
        assertThrows(IllegalArgumentException.class, () -> delegate.apply(unknown));
    }

    private static EditionAction stubAction(String type) {
        return new EditionAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return type;
            }

            @Override
            public ActionRun start(com.hoyin1600p.cma.edition.control.ActionContext context) {
                return ActionRun.completed(com.hoyin1600p.cma.api.ActionOutcome.success("ok"));
            }
        };
    }
}

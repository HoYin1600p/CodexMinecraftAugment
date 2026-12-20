package com.hoyin1600p.cma.scenario;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.baritone.BaritoneActions;
import com.hoyin1600p.cma.replay.ReplayActions;
import com.hoyin1600p.cma.transport.BridgeActionSchemas;
import com.hoyin1600p.cma.world.HarvestActions;
import com.hoyin1600p.cma.world.WorldActions;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionTypeCanonicalParityTest {
    private static final String SAMPLE_UUID = new UUID(0L, 1L).toString();
    // These ActionCatalog cases dereference CodexMinecraftAugment.<clinit> (which requires FMLPaths + Minecraft.getInstance()).
    private static final Set<String> MOD_SINGLETON_ACTIONS = Set.of(
            "baritone.goto",
            "baritone.stop",
            "baritone.policy",
            "baritone.status",
            "world.checkpoint.save",
            "world.checkpoint.list",
            "world.checkpoint.delete",
            "world.checkpoint.clear",
            "world.checkpoint.return",
            "world.harvest.tree",
            "replay.status"
    );

    @Test
    void everyCatalogActionReportsItsCanonicalSchemaName() {
        ActionCatalog catalog = new ActionCatalog();
        Map<String, BridgeActionSchemas.ActionSchema> schemas = BridgeActionSchemas.definitionsByName();
        assertTrue(schemas.size() >= 190, "Expected full action catalog, found " + schemas.size());

        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, BridgeActionSchemas.ActionSchema> entry : schemas.entrySet()) {
            String name = entry.getKey();
            if (MOD_SINGLETON_ACTIONS.contains(name)) {
                ControlAction direct = createDirectSingletonAction(name);
                if (!name.equals(direct.type())) {
                    failures.add(name + " (direct) -> returned '" + direct.type() + "'");
                }
                continue;
            }
            BridgeActionSchemas.ActionSchema schema = entry.getValue();
            JsonObject args = minimalArguments(name, schema);
            try {
                ControlAction action = catalog.create(name, args);
                if (!name.equals(action.type())) {
                    failures.add(name + " -> returned '" + action.type() + "'");
                }
            } catch (RuntimeException exception) {
                failures.add(name + " -> threw " + exception.getClass().getSimpleName() + ": " + exception.getMessage());
            }
        }
        assertTrue(failures.isEmpty(), "Action type parity failures:\n" + String.join("\n", failures));
        assertEquals(schemas.size(), catalog.actionNames().size());
    }

    private static ControlAction createDirectSingletonAction(String name) {
        return switch (name) {
            case "baritone.goto" -> BaritoneActions.navigateTo(null, BlockPos.ZERO, 0, 0);
            case "baritone.stop" -> BaritoneActions.stop(null);
            case "baritone.policy" -> BaritoneActions.applyPolicy(null);
            case "baritone.status" -> BaritoneActions.status(null);
            case "world.checkpoint.save" -> WorldActions.saveCheckpoint(null, "test");
            case "world.checkpoint.list" -> WorldActions.listCheckpoints(null);
            case "world.checkpoint.delete" -> WorldActions.deleteCheckpoint(null, "test");
            case "world.checkpoint.clear" -> WorldActions.clearCheckpoints(null);
            case "world.checkpoint.return" -> WorldActions.returnToCheckpoint(null, null, "test", 0);
            case "world.harvest.tree" -> HarvestActions.harvestTree(null, 16, 64, 1);
            case "replay.status" -> ReplayActions.status(null);
            default -> throw new IllegalArgumentException("Unexpected singleton action: " + name);
        };
    }

    private static JsonObject minimalArguments(String actionName, BridgeActionSchemas.ActionSchema schema) {
        JsonObject args = new JsonObject();
        for (BridgeActionSchemas.ArgumentSchema arg : schema.arguments()) {
            if (!arg.required()) {
                continue;
            }
            addMinimalValue(args, actionName, arg);
        }
        // observe.hover_capture has no required fields individually, but requires menuId+slotIndex OR x+y.
        if (actionName.equals("observe.hover_capture")) {
            args.addProperty("menuId", 0);
            args.addProperty("slotIndex", 0);
        } else if (actionName.equals("inventory.tooltip")) {
            args.addProperty("slot", 0);
        } else if (actionName.equals("actor.remove")) {
            args.addProperty("all", true);
        } else if (actionName.equals("actor.look")) {
            args.addProperty("clear", true);
        } else if (actionName.equals("actor.pose")) {
            args.addProperty("dismount", true);
        }
        return args;
    }

    private static void addMinimalValue(JsonObject args, String actionName, BridgeActionSchemas.ArgumentSchema arg) {
        String name = arg.name();
        if (!arg.enumValues().isEmpty()) {
            args.addProperty(name, arg.enumValues().get(0));
            return;
        }
        switch (arg.type()) {
            case "boolean" -> args.addProperty(name, false);
            case "integer" -> {
                long value = arg.minimum() != null ? Math.round(Math.ceil(arg.minimum())) : 0L;
                if (actionName.equals("vault.time.add") && value == 0L) {
                    value = 10L;
                }
                if (arg.maximum() != null && value > arg.maximum().longValue()) {
                    value = arg.maximum().longValue();
                }
                args.addProperty(name, value);
            }
            case "number" -> {
                double value = arg.minimum() != null ? Math.max(0.0D, arg.minimum()) : 0.0D;
                if (actionName.equals("replay.speed")) {
                    value = 1.0D;
                }
                if (arg.maximum() != null && value > arg.maximum()) {
                    value = arg.maximum();
                }
                args.addProperty(name, value);
            }
            case "uuid" -> args.addProperty(name, SAMPLE_UUID);
            case "array" -> args.add(name, minimalArray(actionName, name));
            default -> args.addProperty(name, minimalString(actionName, name));
        }
    }

    private static JsonArray minimalArray(String actionName, String field) {
        JsonArray array = new JsonArray();
        if (actionName.equals("input.pulse") && field.equals("keys")) {
            array.add("key.forward");
            return array;
        }
        if (actionName.equals("ui.gesture") && field.equals("points")) {
            JsonObject point = new JsonObject();
            point.addProperty("x", 10);
            point.addProperty("y", 10);
            array.add(point);
            return array;
        }
        array.add("value");
        return array;
    }

    private static String minimalString(String actionName, String field) {
        if (actionName.equals("screen.connect") && field.equals("address")) {
            return "127.0.0.1:25565";
        }
        if (actionName.equals("key.raw") && field.equals("key")) {
            return "SPACE";
        }
        if (actionName.equals("actor.move") && field.equals("path")) {
            return "0 64 0; 1 64 0";
        }
        if (actionName.equals("actor.spawn") && field.equals("name")) {
            return "TestActor";
        }
        if (actionName.equals("replay.cast.set") && field.equals("name")) {
            return "TestPlayer";
        }
        if (actionName.equals("ui.gesture") && field.equals("kind")) {
            return "click";
        }
        if (field.equals("item") || field.equals("expectedId") || field.equals("id")) {
            return "minecraft:stone";
        }
        if (field.equals("dimension")) {
            return "minecraft:overworld";
        }
        if (field.equals("tab")) {
            return "minecraft:building_blocks";
        }
        if (field.equals("modId")) {
            return "minecraft";
        }
        if (field.equals("command")) {
            return "help";
        }
        if (field.equals("key")) {
            return "key.forward";
        }
        if (field.equals("profile")) {
            return "smoke";
        }
        if (field.equals("category")) {
            return "minecraft:crafting";
        }
        return "test";
    }
}

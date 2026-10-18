package com.hoyin1600p.cma.transport;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.scenario.ActionCatalog;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionArgumentValidatorTest {
    private static BridgeActionSchemas.ActionSchema schema(String name) {
        return BridgeActionSchemas.definitionsByName().get(name);
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static String rejection(String action, String arguments) {
        return assertThrows(IllegalArgumentException.class,
                () -> ActionArgumentValidator.validate(schema(action), json(arguments))).getMessage();
    }

    @Test
    void rejectsMisspeltArguments() {
        String message = rejection("world.inspect.blocks", "{\"radius\":4,\"limt\":5}");
        assertTrue(message.contains("Unknown argument 'limt'"), message);
        assertTrue(message.contains("limit"), message);
    }

    @Test
    void rejectsTheKeyPressTicksMistakeFoundInRetainedPlans() {
        assertTrue(rejection("key.press", "{\"key\":\"key.jump\",\"ticks\":5}").contains("'ticks'"));
    }

    @Test
    void rejectsMissingRequiredWrongTypesAndRanges() {
        assertTrue(rejection("world.inspect.blocks", "{}").contains("Missing required argument 'radius'"));
        assertTrue(rejection("world.inspect.blocks", "{\"radius\":\"4\"}").contains("must be an integer"));
        assertTrue(rejection("world.inspect.blocks", "{\"radius\":4.5}").contains("must be an integer"));
        assertTrue(rejection("world.inspect.blocks", "{\"radius\":-1}").contains("at least 0"));
        assertTrue(rejection("command", "{\"command\":\"/time query day\",\"allowUnverified\":\"yes\"}")
                .contains("true or false"));
        assertTrue(rejection("world.walk.cardinal", "{\"distance\":1,\"direction\":\"up\"}").contains("one of"));
    }

    @Test
    void boxInspectionNeedsBothCornersAndFillsDefaults() {
        assertTrue(rejection("world.inspect.box", "{\"x1\":0,\"y1\":64,\"z1\":0,\"x2\":0,\"y2\":80}").contains("Missing required argument 'z2'"));
        assertTrue(rejection("world.inspect.box", "{\"x1\":0,\"y1\":64.5,\"z1\":0,\"x2\":0,\"y2\":80,\"z2\":0}").contains("must be an integer"));
        JsonObject result = ActionArgumentValidator.validate(schema("world.inspect.box"),
                json("{\"x1\":3,\"y1\":80,\"z1\":-2,\"x2\":3,\"y2\":64,\"z2\":-2}"));
        assertEquals(256, result.get("limit").getAsInt());
        assertEquals("*", result.get("selector").getAsString());
    }

    @Test
    void acceptsIntegralNumbersCaseInsensitiveEnumsAndFillsDefaults() {
        JsonObject result = ActionArgumentValidator.validate(schema("world.inspect.blocks"), json("{\"radius\":4.0}"));
        assertEquals(256, result.get("limit").getAsInt());
        assertEquals("*", result.get("selector").getAsString());
        ActionArgumentValidator.validate(schema("world.walk.cardinal"), json("{\"distance\":1,\"direction\":\"NORTH\"}"));
    }

    @Test
    void enforcesVaultActionRangesAndDefaults() {
        assertTrue(rejection("vault.room.scan", "{\"radiusRegions\":3}").contains("at most 2"));
        assertTrue(rejection("vault.time.add", "{\"seconds\":-86401}").contains("at least -86400"));
        assertTrue(rejection("vault.time.set", "{}").contains("Missing required argument 'seconds'"));
        assertTrue(rejection("vault.teleport", "{\"target\":\"home\"}").contains("one of"));
        assertTrue(rejection("vault.modifier.add", "{\"id\":\"the_vault:speed\",\"stacks\":101}").contains("at most 100"));
        assertTrue(rejection("vault.objective.complete", "{\"type\":\"cake\"}").contains("takes no arguments"));
        JsonObject scan = ActionArgumentValidator.validate(schema("vault.room.scan"), json("{}"));
        assertEquals(128, scan.get("limit").getAsInt());
        assertEquals(0, scan.get("radiusRegions").getAsInt());
        assertFalse(scan.has("regionX"));
        JsonObject exit = ActionArgumentValidator.validate(schema("vault.exit"), json("{}"));
        assertTrue(exit.get("complete").getAsBoolean());
        JsonObject portal = ActionArgumentValidator.validate(schema("vault.portal.enter"), json("{}"));
        assertTrue(portal.get("build").getAsBoolean());
        assertTrue(portal.get("giveCrystal").getAsBoolean());
        assertEquals(300, portal.get("timeoutTicks").getAsInt());
        assertTrue(rejection("vault.portal.enter", "{\"timeoutTicks\":20}").contains("at least 60"));
    }

    @Test
    void guiActionsAcceptScreenEpochForBackgroundPlans() {
        ActionArgumentValidator.validate(schema("ui.click"), json("{\"x\":10,\"y\":20,\"screenEpoch\":3}"));
        assertFalse(schema("ui.click").additionalArgumentsIgnored());
    }

    @Test
    void everySchemaActionHasAnImplementation() {
        ActionCatalog catalog = new ActionCatalog();
        for (BridgeActionSchemas.ActionSchema schema : BridgeActionSchemas.definitionsByName().values()) {
            JsonObject sample = new JsonObject();
            for (BridgeActionSchemas.ArgumentSchema argument : schema.arguments()) {
                if (!argument.required()) continue;
                double low = argument.minimum() == null ? 0 : argument.minimum();
                switch (argument.type()) {
                    case "integer", "number" -> sample.addProperty(argument.name(), Math.max(1, (long) Math.ceil(low)));
                    case "boolean" -> sample.addProperty(argument.name(), false);
                    case "uuid" -> sample.addProperty(argument.name(), UUID.randomUUID().toString());
                    case "object" -> sample.add(argument.name(), new JsonObject());
                    case "array" -> sample.add(argument.name(), new JsonArray());
                    default -> sample.addProperty(argument.name(),
                            argument.enumValues().isEmpty() ? "minecraft:stone" : argument.enumValues().get(0));
                }
            }
            try {
                catalog.create(schema.name(), sample);
            } catch (IllegalArgumentException exception) {
                assertFalse(String.valueOf(exception.getMessage()).startsWith("Unknown scenario action"),
                        schema.name() + " has a schema but no implementation");
            } catch (Throwable ignored) {
                // Client-state dependent construction is outside this unit test.
            }
        }
    }
}

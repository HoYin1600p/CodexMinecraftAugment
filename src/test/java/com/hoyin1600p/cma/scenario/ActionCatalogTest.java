package com.hoyin1600p.cma.scenario;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.transport.BridgeActionSchemas;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionCatalogTest {
    @Test
    void publishesCoreDiagnosticAndControlActions() {
        ActionCatalog catalog = new ActionCatalog();
        assertTrue(catalog.actionNames().contains("profile.timed"));
        assertTrue(catalog.actionNames().contains("diagnostics.bundle"));
        assertTrue(catalog.actionNames().contains("shader.set"));
        assertTrue(catalog.actionNames().contains("dh.rebuild"));
        assertTrue(catalog.actionNames().contains("assert.not_frozen"));
        assertTrue(catalog.actionNames().contains("benchmark.run"));
        assertTrue(catalog.actionNames().contains("benchmark.status"));
        assertTrue(catalog.actionNames().contains("inventory.inspect"));
        assertTrue(catalog.actionNames().contains("inventory.click"));
        assertTrue(catalog.actionNames().contains("observe.click_current"));
        assertTrue(catalog.actionNames().contains("agent.context"));
        assertTrue(catalog.actionNames().contains("inventory.select"));
        assertTrue(catalog.actionNames().contains("screen.close"));
        assertTrue(catalog.actionNames().contains("screen.respawn"));
        assertTrue(catalog.actionNames().contains("screen.connect"));
        assertTrue(catalog.actionNames().contains("screen.enter_world"));
        assertTrue(catalog.actionNames().contains("world.mine.block"));
        assertTrue(catalog.actionNames().contains("input.apply"));
        assertTrue(catalog.actionNames().contains("state.full"));
        assertTrue(catalog.actionNames().contains("mouse.scroll"));
    }

    @Test
    void clipboardSetIsBoundedAndPrivate() {
        ActionCatalog catalog = new ActionCatalog();
        JsonObject code = new JsonObject();
        code.addProperty("text", "VH1:eyJuIjoiSW1wbG9kZSJ9");
        assertTrue(catalog.create("clipboard.set", code).describe().contains("host clipboard untouched"));
        assertTrue(catalog.create("clipboard.get", new JsonObject()).describe().contains("private in-game clipboard"));

        JsonObject tooLong = new JsonObject();
        tooLong.addProperty("text", "x".repeat(com.hoyin1600p.cma.control.PrivateClipboard.MAXIMUM_LENGTH + 1));
        assertThrows(IllegalArgumentException.class, () -> catalog.create("clipboard.set", tooLong));
    }

    @Test
    void replaceTextFocusesByPointOnlyWithBothCoordinates() {
        ActionCatalog catalog = new ActionCatalog();
        JsonObject focused = new JsonObject();
        focused.addProperty("text", "hello");
        focused.addProperty("screenEpoch", 3);
        assertTrue(catalog.create("ui.replace_text", focused).describe().contains("focused EditBox"));

        JsonObject atPoint = focused.deepCopy();
        atPoint.addProperty("x", 120);
        atPoint.addProperty("y", 40);
        assertTrue(catalog.create("ui.replace_text", atPoint).describe().contains("GUI point"));

        JsonObject onlyX = focused.deepCopy();
        onlyX.addProperty("x", 120);
        assertThrows(IllegalArgumentException.class, () -> catalog.create("ui.replace_text", onlyX));
    }

    @Test
    void directConnectRejectsPublicAddressesAtCreation() {
        ActionCatalog catalog = new ActionCatalog();
        JsonObject local = new JsonObject();
        local.addProperty("address", "127.0.0.1:25590");
        assertTrue(catalog.create("screen.connect", local).describe().contains("private-network"));

        JsonObject publicServer = new JsonObject();
        publicServer.addProperty("address", "play.example.com");
        assertThrows(IllegalArgumentException.class, () -> catalog.create("screen.connect", publicServer));
    }

    @Test
    void validatesAtomicInputShapeBeforeQueueing() {
        ActionCatalog catalog = new ActionCatalog();
        JsonObject valid = new JsonObject();
        JsonObject keys = new JsonObject();
        keys.addProperty("key.forward", true);
        keys.addProperty("key.sprint", false);
        valid.add("keys", keys);
        valid.addProperty("yaw", 45.0F);
        valid.addProperty("pitch", -20.0F);
        valid.addProperty("hotbarSlot", 2);
        assertTrue(catalog.create("input.apply", valid).describe().contains("Atomically"));

        JsonObject invalid = new JsonObject();
        invalid.addProperty("keys", "key.forward");
        assertThrows(IllegalArgumentException.class, () -> catalog.create("input.apply", invalid));
    }

    @Test
    void createsNormalMouseWheelInput() {
        ActionCatalog catalog = new ActionCatalog();
        JsonObject values = new JsonObject();
        values.addProperty("vertical", -1.0D);
        values.addProperty("horizontal", 0.0D);

        assertTrue(catalog.create("mouse.scroll", values).describe().contains("mouse wheel"));
    }

    @Test
    void acceptsExplicitCommandFeedbackPolicy() {
        ActionCatalog catalog = new ActionCatalog();
        JsonObject values = new JsonObject();
        values.addProperty("command", "/time set noon");
        values.addProperty("feedbackTicks", 40);
        values.addProperty("allowUnverified", true);

        assertTrue(catalog.create("command", values).describe().contains("acknowledgement"));
    }

    @Test
    void guiScaleAcceptsAutoAndRejectsNegativeScalesBeforeQueueing() {
        ActionCatalog catalog = new ActionCatalog();
        JsonObject auto = new JsonObject();
        auto.addProperty("scale", 0);
        assertTrue(catalog.create("client.gui_scale", auto).describe().contains("Auto"));

        JsonObject three = new JsonObject();
        three.addProperty("scale", 3);
        assertTrue(catalog.create("client.gui_scale", three).describe().contains("3"));

        JsonObject negative = new JsonObject();
        negative.addProperty("scale", -1);
        assertThrows(IllegalArgumentException.class, () -> catalog.create("client.gui_scale", negative));
        assertThrows(IllegalArgumentException.class, () -> catalog.create("client.gui_scale", new JsonObject()));
    }

    @Test
    void rejectsUnknownActions() {
        ActionCatalog catalog = new ActionCatalog();
        assertThrows(IllegalArgumentException.class, () -> catalog.create("runtime.exec", null));
    }

    @Test
    void validatesBenchmarkRunBeforeItTouchesTheOptionalMod() {
        ActionCatalog catalog = new ActionCatalog();
        JsonObject valid = new JsonObject();
        valid.addProperty("mode", "compare");
        valid.addProperty("profile", "vro-on-vs-off");
        valid.addProperty("count", 3);
        assertTrue(catalog.create("benchmark.run", valid).describe().contains("compare"));

        JsonObject badMode = valid.deepCopy();
        badMode.addProperty("mode", "unknown");
        assertThrows(IllegalArgumentException.class, () -> catalog.create("benchmark.run", badMode));

        JsonObject badProfile = valid.deepCopy();
        badProfile.addProperty("profile", "contains spaces");
        assertThrows(IllegalArgumentException.class, () -> catalog.create("benchmark.run", badProfile));

        JsonObject tooManyCycles = valid.deepCopy();
        tooManyCycles.addProperty("count", 21);
        assertThrows(IllegalArgumentException.class, () -> catalog.create("benchmark.run", tooManyCycles));

        JsonObject exact = valid.deepCopy();
        exact.addProperty("mode", "compare-exact");
        exact.addProperty("count", 5);
        assertTrue(catalog.create("benchmark.run", exact).describe().contains("compare-exact"));

        JsonObject tooManyExactTrials = exact.deepCopy();
        tooManyExactTrials.addProperty("count", 21);
        assertThrows(IllegalArgumentException.class, () -> catalog.create("benchmark.run", tooManyExactTrials));

        JsonObject missingRoute = valid.deepCopy();
        missingRoute.addProperty("mode", "route");
        assertThrows(IllegalArgumentException.class, () -> catalog.create("benchmark.run", missingRoute));
    }

    @Test
    void validatesVaultArgumentsBeforeTheOptionalModIsTouched() {
        ActionCatalog catalog = new ActionCatalog();
        JsonObject cake = new JsonObject();
        cake.addProperty("target", "cake");
        assertTrue(catalog.create("vault.teleport", cake).describe().contains("cake"));

        JsonObject partialPos = new JsonObject();
        partialPos.addProperty("target", "pos");
        partialPos.addProperty("x", 1.0D);
        assertThrows(IllegalArgumentException.class, () -> catalog.create("vault.teleport", partialPos));

        JsonObject zeroTime = new JsonObject();
        zeroTime.addProperty("seconds", 0);
        assertThrows(IllegalArgumentException.class, () -> catalog.create("vault.time.add", zeroTime));

        JsonObject tooMuchTime = new JsonObject();
        tooMuchTime.addProperty("seconds", 90000);
        assertThrows(IllegalArgumentException.class, () -> catalog.create("vault.time.set", tooMuchTime));

        JsonObject badKinds = new JsonObject();
        badKinds.addProperty("kinds", "chests,ores");
        assertThrows(IllegalArgumentException.class, () -> catalog.create("vault.room.scan", badKinds));

        JsonObject halfRegion = new JsonObject();
        halfRegion.addProperty("regionX", 2);
        assertThrows(IllegalArgumentException.class, () -> catalog.create("vault.room.scan", halfRegion));

        JsonObject tooWide = new JsonObject();
        tooWide.addProperty("radiusRegions", 3);
        assertThrows(IllegalArgumentException.class, () -> catalog.create("vault.room.scan", tooWide));

        JsonObject badModifier = new JsonObject();
        badModifier.addProperty("id", "not valid");
        assertThrows(IllegalArgumentException.class, () -> catalog.create("vault.modifier.add", badModifier));

        JsonObject modifier = new JsonObject();
        modifier.addProperty("id", "the_vault:speed");
        modifier.addProperty("stacks", 3);
        assertTrue(catalog.create("vault.modifier.add", modifier).describe().contains("the_vault:speed"));
    }

    @Test
    void protocolSchemaDocumentsEveryScenarioAction() throws IOException {
        Path schemaPath = Path.of("protocol/actions-root-1.18.2.json");
        JsonObject root = JsonParser.parseString(Files.readString(schemaPath)).getAsJsonObject();

        Set<String> documentedActions = new LinkedHashSet<>();
        JsonArray actionsArray = root.getAsJsonArray("actions");
        assertNotNull(actionsArray, "protocol/actions-root-1.18.2.json must contain an 'actions' array");
        for (JsonElement element : actionsArray) {
            documentedActions.add(element.getAsString());
        }

        Map<String, JsonObject> schemaByAction = new LinkedHashMap<>();
        JsonArray schemasArray = root.getAsJsonArray("schemas");
        assertNotNull(schemasArray, "protocol/actions-root-1.18.2.json must contain a 'schemas' array");
        for (JsonElement element : schemasArray) {
            JsonObject schemaObj = element.getAsJsonObject();
            schemaByAction.put(schemaObj.get("name").getAsString(), schemaObj);
        }

        ActionCatalog catalog = new ActionCatalog();
        Map<String, BridgeActionSchemas.ActionSchema> definitions = BridgeActionSchemas.definitionsByName();

        assertEquals(catalog.actionNames(), documentedActions,
                "protocol/actions-root-1.18.2.json 'actions' set must match ActionCatalog.actionNames()");
        assertEquals(catalog.actionNames(), schemaByAction.keySet(),
                "protocol/actions-root-1.18.2.json 'schemas' set must match ActionCatalog.actionNames()");

        for (String action : catalog.actionNames()) {
            assertTrue(documentedActions.contains(action),
                    () -> "protocol/actions-root-1.18.2.json does not document scenario action: " + action);

            JsonObject jsonSchema = schemaByAction.get(action);
            assertNotNull(jsonSchema,
                    () -> "Missing schema object in protocol/actions-root-1.18.2.json for action: " + action);

            BridgeActionSchemas.ActionSchema definition = definitions.get(action);
            assertNotNull(definition, () -> "Missing BridgeActionSchemas definition for action: " + action);

            Set<String> expectedArgs = definition.arguments().stream()
                    .map(BridgeActionSchemas.ArgumentSchema::name)
                    .collect(Collectors.toCollection(LinkedHashSet::new));

            JsonArray jsonArgs = jsonSchema.getAsJsonArray("arguments");
            assertNotNull(jsonArgs,
                    () -> "Missing 'arguments' array in protocol/actions-root-1.18.2.json for action: " + action);
            Set<String> documentedArgs = new LinkedHashSet<>();
            for (JsonElement argElement : jsonArgs) {
                documentedArgs.add(argElement.getAsJsonObject().get("name").getAsString());
            }

            assertEquals(expectedArgs, documentedArgs,
                    () -> "protocol/actions-root-1.18.2.json arguments for " + action + " do not match BridgeActionSchemas");
        }
    }
}

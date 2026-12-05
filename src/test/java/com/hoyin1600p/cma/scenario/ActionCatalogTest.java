package com.hoyin1600p.cma.scenario;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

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
    void agentHandbookDocumentsEveryScenarioAction() throws IOException {
        String chapter06 = Files.readString(Path.of("docs/handbook/06-action-catalog-and-scenarios.md"));
        int sectionStart = chapter06.indexOf("### 9.5 ");
        int sectionEnd = chapter06.indexOf("### Action areas");
        assertTrue(sectionStart >= 0 && sectionEnd > sectionStart,
                "Expected ### 9.5 catalog before ### Action areas in docs/handbook/06-action-catalog-and-scenarios.md");
        String section95 = chapter06.substring(sectionStart, sectionEnd);
        ActionCatalog catalog = new ActionCatalog();

        java.util.Map<String, String> rowArgsByAction = new java.util.LinkedHashMap<>();
        for (String line : section95.split("\\R")) {
            if (!line.startsWith("| `")) {
                continue;
            }
            String[] parts = line.split("\\|");
            if (parts.length < 4) {
                continue;
            }
            String actionCell = parts[1].trim();
            if (actionCell.startsWith("`") && actionCell.endsWith("`")) {
                rowArgsByAction.put(actionCell.substring(1, actionCell.length() - 1), parts[2].trim());
            }
        }

        var schemas = com.hoyin1600p.cma.transport.BridgeActionSchemas.definitionsByName();
        var backtickPattern = java.util.regex.Pattern.compile("`([^`]+)`");

        for (String action : catalog.actionNames()) {
            assertTrue(section95.contains("`" + action + "`"),
                    () -> "docs/handbook/06-action-catalog-and-scenarios.md (§9.5) does not document scenario action: " + action);

            if (action.startsWith("jei.") || action.startsWith("replay.")
                    || action.startsWith("actor.") || action.startsWith("vault.")) {
                String argsCell = rowArgsByAction.get(action);
                assertNotNull(argsCell, () -> "Missing explicit §9.5 table row for action: " + action);
                var expectedArgs = schemas.get(action).arguments().stream()
                        .map(com.hoyin1600p.cma.transport.BridgeActionSchemas.ArgumentSchema::name)
                        .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
                if (expectedArgs.isEmpty()) {
                    assertEquals("none", argsCell, () -> "§9.5 arguments cell for " + action + " must be 'none'");
                } else {
                    var documentedArgs = new java.util.LinkedHashSet<String>();
                    var matcher = backtickPattern.matcher(argsCell);
                    while (matcher.find()) {
                        documentedArgs.add(matcher.group(1));
                    }
                    assertEquals(expectedArgs, documentedArgs,
                            () -> "§9.5 arguments cell for " + action + " does not match BridgeActionSchemas");
                }
            }
        }
    }
}

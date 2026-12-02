package com.hoyin1600p.cma.edition.actions;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlayerSafetyActionSchemaTest {
    private static final ActionCatalog CATALOG = ActionCatalog.standard();

    @Test
    void teleportSafeKeepsTheForgeArgumentsAndDefaults() {
        ActionSchema schema = CATALOG.schema("teleport.safe");
        assertEquals("movement", schema.category());
        assertFalse(CATALOG.isReadOnly("teleport.safe"));

        Arguments arguments = Arguments.validate(schema, json("{\"x\": 1, \"y\": 64, \"z\": 2, \"yaw\": 0, \"pitch\": 0}"));
        assertEquals("", arguments.string("dimension"));
        assertEquals("auto", arguments.string("safety"));
        assertEquals(20, arguments.integer("settleTicks"));
        assertEquals(200, arguments.integer("timeoutTicks"));

        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(schema,
                json("{\"x\": 1, \"y\": 64, \"z\": 2, \"yaw\": 0, \"pitch\": 0, \"safety\": \"jump\"}")));
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(schema,
                json("{\"x\": 1, \"y\": 64, \"z\": 2, \"yaw\": 0, \"pitch\": 0, \"settleTicks\": 201}")));
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(schema,
                json("{\"x\": 1, \"y\": 64, \"z\": 2, \"yaw\": 0, \"pitch\": 0, \"timeoutTicks\": 19}")));
    }

    @Test
    void clickTextNeedsTheTextAndDefaultsToTheLeftButton() {
        ActionSchema schema = CATALOG.schema("observe.click_text");
        assertEquals("observation", schema.category());
        assertFalse(CATALOG.isReadOnly("observe.click_text"));
        assertEquals(0, Arguments.validate(schema, json("{\"text\": \"Done\"}")).integer("button"));
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(schema, new JsonObject()));
    }

    @Test
    void respawnAndConnectTakeTheirWaitArguments() {
        Arguments respawn = Arguments.validate(CATALOG.schema("screen.respawn"), new JsonObject());
        assertEquals(0, respawn.integer("waitForDeathTicks"));
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(CATALOG.schema("screen.respawn"),
                json("{\"waitForDeathTicks\": 1201}")));

        Arguments connect = Arguments.validate(CATALOG.schema("screen.connect"), json("{\"address\": \"127.0.0.1\"}"));
        assertFalse(connect.bool("waitForWorld"));
        assertEquals(1200, connect.integer("timeoutTicks"));
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(CATALOG.schema("screen.connect"),
                json("{\"address\": \"127.0.0.1\", \"timeoutTicks\": 10}")));
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }
}

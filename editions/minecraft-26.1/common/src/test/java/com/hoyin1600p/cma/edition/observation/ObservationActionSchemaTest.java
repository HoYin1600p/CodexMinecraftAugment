package com.hoyin1600p.cma.edition.observation;

import com.google.gson.JsonObject;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.actions.Arguments;
import com.hoyin1600p.cma.edition.actions.ObservationActions;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObservationActionSchemaTest {
    private static ActionCatalog catalog() {
        var builder = new ActionCatalog.Builder();
        ObservationActions.register(builder);
        return builder.build();
    }

    @Test
    void registersAllActionsAndPreservesMutationGates() {
        ActionCatalog catalog = catalog();
        assertEquals(Set.of("observe.capture", "observe.status", "observe.heartbeat", "observe.sounds", "observe.click",
                "observe.click_current", "observe.click_text", "observe.hover_capture", "observe.particles", "wait.stable_frames",
                "assert.not_frozen"), catalog.actionNames());
        assertTrue(catalog.isReadOnly("observe.particles"));
        assertTrue(catalog.isReadOnly("observe.capture"));
        assertTrue(catalog.isReadOnly("observe.heartbeat"));
        assertTrue(catalog.isReadOnly("observe.sounds"));
        assertFalse(catalog.isReadOnly("observe.click"));
        assertFalse(catalog.isReadOnly("observe.click_current"));
        assertFalse(catalog.isReadOnly("observe.click_text"));
        assertFalse(catalog.isReadOnly("observe.hover_capture"));
    }

    @Test
    void preservesForgeCaptureAndHeartbeatDefaults() {
        ActionCatalog catalog = catalog();
        Arguments capture = Arguments.validate(catalog.schema("observe.capture"), new JsonObject());
        assertEquals("scenario", capture.string("reason"));
        assertEquals("world", capture.string("source"));
        assertEquals(600, capture.integer("timeoutTicks"));
        assertFalse(Arguments.validate(catalog.schema("observe.heartbeat"), new JsonObject()).has("intervalTicks"));
        JsonObject invalid = new JsonObject();
        invalid.addProperty("source", "game");
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(catalog.schema("observe.capture"), invalid));
        JsonObject tooShort = new JsonObject();
        tooShort.addProperty("timeoutTicks", 10);
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(catalog.schema("observe.capture"), tooShort));
        JsonObject tooLong = new JsonObject();
        tooLong.addProperty("timeoutTicks", 7201);
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(catalog.schema("observe.capture"), tooLong));
    }

    @Test
    void soundRecorderActionDefaultsToReadAndRejectsUnknownModes() {
        ActionCatalog catalog = catalog();
        Arguments defaults = Arguments.validate(catalog.schema("observe.sounds"), new JsonObject());
        assertEquals("read", defaults.string("mode"));
        assertFalse(defaults.has("since"));
        assertFalse(defaults.has("contains"));
        JsonObject start = new JsonObject();
        start.addProperty("mode", "start");
        assertEquals("start", Arguments.validate(catalog.schema("observe.sounds"), start).string("mode"));
        JsonObject invalid = new JsonObject();
        invalid.addProperty("mode", "listen");
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(catalog.schema("observe.sounds"), invalid));
    }

    @Test
    void preservesHoverAndFrameWaitDefaults() {
        ActionCatalog catalog = catalog();
        Arguments hover = Arguments.validate(catalog.schema("observe.hover_capture"), new JsonObject());
        assertEquals(1, hover.integer("modifiers"));
        assertEquals(2, hover.integer("settleFrames"));
        assertNull(catalog.schema("observe.hover_capture").arguments().getFirst().defaultValue());
        Arguments frames = Arguments.validate(catalog.schema("wait.stable_frames"), new JsonObject());
        assertEquals(33.4, frames.number("maximumMilliseconds"));
        assertEquals(20, frames.integer("consecutiveFrames"));
        assertEquals(1200, frames.integer("timeoutTicks"));
    }
}

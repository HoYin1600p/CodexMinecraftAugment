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
        assertEquals(Set.of("observe.capture", "observe.status", "observe.heartbeat", "observe.click",
                "observe.click_current", "observe.hover_capture", "wait.stable_frames", "assert.not_frozen"), catalog.actionNames());
        assertTrue(catalog.isReadOnly("observe.capture"));
        assertTrue(catalog.isReadOnly("observe.heartbeat"));
        assertFalse(catalog.isReadOnly("observe.click"));
        assertFalse(catalog.isReadOnly("observe.click_current"));
        assertFalse(catalog.isReadOnly("observe.hover_capture"));
    }

    @Test
    void preservesForgeCaptureAndHeartbeatDefaults() {
        ActionCatalog catalog = catalog();
        Arguments capture = Arguments.validate(catalog.schema("observe.capture"), new JsonObject());
        assertEquals("scenario", capture.string("reason"));
        assertEquals("world", capture.string("source"));
        assertFalse(Arguments.validate(catalog.schema("observe.heartbeat"), new JsonObject()).has("intervalTicks"));
        JsonObject invalid = new JsonObject();
        invalid.addProperty("source", "game");
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(catalog.schema("observe.capture"), invalid));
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

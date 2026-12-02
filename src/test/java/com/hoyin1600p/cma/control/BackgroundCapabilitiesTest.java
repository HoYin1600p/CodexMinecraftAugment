package com.hoyin1600p.cma.control;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BackgroundCapabilitiesTest {
    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    void wronglyTypedFieldsThrowIllegalArgumentExceptionInsteadOfRuntimeConversionErrors() {
        for (String payload : List.of(
                "{\"keyCode\":{},\"modifiers\":2}",
                "{\"keyCode\":[],\"modifiers\":2}",
                "{\"keyCode\":[67],\"modifiers\":2}",
                "{\"keyCode\":true,\"modifiers\":2}",
                "{\"keyCode\":\"67\",\"modifiers\":2}",
                "{\"keyCode\":67.5,\"modifiers\":2}",
                "{\"keyCode\":67,\"modifiers\":{}}",
                "{\"keyCode\":67,\"modifiers\":[]}",
                "{\"keyCode\":67,\"modifiers\":true}",
                "{\"keyCode\":67,\"modifiers\":\"2\"}"
        )) {
            assertThrows(IllegalArgumentException.class,
                    () -> BackgroundCapabilities.validate("ui.key", json(payload)),
                    () -> "Expected IllegalArgumentException for ui.key " + payload);
        }

        for (String payload : List.of(
                "{\"key\":{},\"modifiers\":2}",
                "{\"key\":[],\"modifiers\":2}",
                "{\"key\":[\"c\"],\"modifiers\":2}",
                "{\"key\":123,\"modifiers\":2}",
                "{\"key\":true,\"modifiers\":2}",
                "{\"key\":\"a\",\"modifiers\":{}}",
                "{\"key\":\"a\",\"modifiers\":[]}",
                "{\"key\":\"a\",\"modifiers\":\"2\"}",
                "{\"key\":\"a\",\"ticks\":{}}",
                "{\"key\":\"a\",\"ticks\":[]}",
                "{\"key\":\"a\",\"ticks\":[5]}",
                "{\"key\":\"a\",\"ticks\":true}",
                "{\"key\":\"a\",\"ticks\":1.5}",
                "{\"key\":\"a\",\"ticks\":9999999999999}"
        )) {
            assertThrows(IllegalArgumentException.class,
                    () -> BackgroundCapabilities.validate("key.raw", json(payload)),
                    () -> "Expected IllegalArgumentException for key.raw " + payload);
        }

        for (String payload : List.of(
                "{\"ticks\":{}}",
                "{\"ticks\":[]}",
                "{\"ticks\":[5]}",
                "{\"ticks\":true}",
                "{\"ticks\":1.5}",
                "{\"ticks\":\"10\"}",
                "{\"ticks\":0}",
                "{\"ticks\":41}"
        )) {
            assertThrows(IllegalArgumentException.class,
                    () -> BackgroundCapabilities.validate("key.tap", json(payload)),
                    () -> "Expected IllegalArgumentException for key.tap " + payload);
        }
    }

    @Test
    void clipboardShortcutsStillRejectedAndValidOrNullOptionalFieldsPass() {
        assertThrows(IllegalArgumentException.class,
                () -> BackgroundCapabilities.validate("ui.key", json("{\"keyCode\":67,\"modifiers\":2}")));
        assertThrows(IllegalArgumentException.class,
                () -> BackgroundCapabilities.validate("key.raw", json("{\"key\":\"key.keyboard.v\",\"modifiers\":2}")));

        assertDoesNotThrow(() -> BackgroundCapabilities.validate("ui.key", json("{\"keyCode\":65,\"modifiers\":0}")));
        assertDoesNotThrow(() -> BackgroundCapabilities.validate("ui.key", json("{\"keyCode\":65,\"modifiers\":null}")));
        assertDoesNotThrow(() -> BackgroundCapabilities.validate("key.raw", json("{\"key\":\"a\",\"modifiers\":null,\"ticks\":null}")));
        assertDoesNotThrow(() -> BackgroundCapabilities.validate("key.tap", json("{\"ticks\":20}")));
        assertDoesNotThrow(() -> BackgroundCapabilities.validate("key.tap", json("{\"ticks\":null}")));
        assertDoesNotThrow(() -> BackgroundCapabilities.validate("wait", null));
    }

    @Test
    void exactPlanVariablePlaceholdersDeferKeyAndModifierChecksButStillRejectDynamicTicks() {
        assertDoesNotThrow(() -> BackgroundCapabilities.validate("ui.key", json("{\"keyCode\":\"${key_code}\",\"modifiers\":\"${mod.mask}\"}")));
        assertDoesNotThrow(() -> BackgroundCapabilities.validate("ui.key", json("{\"keyCode\":\"${key_code}\",\"modifiers\":2}")));
        assertDoesNotThrow(() -> BackgroundCapabilities.validate("key.raw", json("{\"key\":\"${raw_key}\",\"modifiers\":\"${mod-mask}\"}")));
        assertDoesNotThrow(() -> BackgroundCapabilities.validate("key.raw", json("{\"key\":\"${raw_key}\",\"modifiers\":2}")));

        assertThrows(IllegalArgumentException.class,
                () -> BackgroundCapabilities.validate("ui.key", json("{\"keyCode\":\"${bad space}\",\"modifiers\":0}")));
        assertThrows(IllegalArgumentException.class,
                () -> BackgroundCapabilities.validate("ui.key", json("{\"keyCode\":\"prefix${key_code}\",\"modifiers\":0}")));
        assertThrows(IllegalArgumentException.class,
                () -> BackgroundCapabilities.validate("key.tap", json("{\"ticks\":\"${duration}\"}")));
        assertThrows(IllegalArgumentException.class,
                () -> BackgroundCapabilities.validate("key.raw", json("{\"key\":\"a\",\"ticks\":\"${duration}\"}")));
    }
}

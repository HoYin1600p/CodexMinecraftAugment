package com.hoyin1600p.cma.edition.actions;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArgumentsTest {
    private static final ActionSchema SCHEMA = new ActionSchema("test.action", "test", false, "Test", List.of(
            ArgumentSchema.required("x", "integer", "X").range(-10, 10),
            ArgumentSchema.optional("face", "string", null, "Face").oneOf("up", "down"),
            ArgumentSchema.optional("fraction", "number", 0.5, "Fraction").range(0, 1),
            ArgumentSchema.optional("flag", "boolean", false, "Flag")
    ), false, "none");

    @Test
    void appliesDefaultsAndReadsValues() {
        Arguments arguments = Arguments.validate(SCHEMA, json("{\"x\": 3}"));

        assertEquals(3, arguments.integer("x"));
        assertEquals(0.5, arguments.number("fraction"));
        assertFalse(arguments.bool("flag"));
        assertNull(arguments.string("face"));
        assertFalse(arguments.has("face"));
    }

    @Test
    void rejectsUnknownArguments() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> Arguments.validate(SCHEMA, json("{\"x\": 1, \"path\": \"/etc\"}")));
        assertTrue(failure.getMessage().contains("path"));
    }

    @Test
    void rejectsMissingRequiredArgument() {
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(SCHEMA, json("{}")));
    }

    @Test
    void rejectsFractionalInteger() {
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(SCHEMA, json("{\"x\": 1.5}")));
    }

    @Test
    void rejectsOutOfRangeAndOffEnumValues() {
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(SCHEMA, json("{\"x\": 11}")));
        assertThrows(IllegalArgumentException.class,
                () -> Arguments.validate(SCHEMA, json("{\"x\": 1, \"face\": \"sideways\"}")));
    }

    @Test
    void rejectsWrongPrimitiveTypes() {
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(SCHEMA, json("{\"x\": \"1\"}")));
        assertThrows(IllegalArgumentException.class,
                () -> Arguments.validate(SCHEMA, json("{\"x\": 1, \"flag\": \"true\"}")));
        assertThrows(IllegalArgumentException.class, () -> Arguments.validate(SCHEMA, json("{\"x\": [1]}")));
    }

    @Test
    void standardCatalogSchemasAreSelfConsistent() {
        ActionCatalog catalog = ActionCatalog.standard();

        assertTrue(catalog.actionNames().containsAll(List.of(
                "command", "screenshot", "world.aim.block", "world.use.block", "world.inspect.block",
                "screen.enter_world", "screen.creative_tab", "client.quit", "wait.chunks")));
        for (ActionSchema schema : catalog.schemas()) {
            for (ArgumentSchema argument : schema.arguments()) {
                assertFalse(argument.required() && argument.defaultValue() != null,
                        schema.name() + "." + argument.name() + " is required but declares a default");
            }
        }
        assertTrue(catalog.isReadOnly("screenshot"));
        assertFalse(catalog.isReadOnly("command"));
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }
}

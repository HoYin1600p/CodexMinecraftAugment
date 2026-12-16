package com.hoyin1600p.cma.edition.baritone;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.actions.ActionSchema;
import com.hoyin1600p.cma.edition.actions.BaritoneWorldActions;
import com.hoyin1600p.cma.edition.world.CheckpointStore;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Compares all 6 Baritone / Baritone-backed edition action schemas against {@code protocol/actions-root-1.18.2.json},
 * explicitly documenting the single expected difference: root {@code world.harvest.tree} requires
 * {@code focusRequirement="focused"} while editions emit {@code "none"}.
 */
class BaritoneRootSchemaParityTest {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final List<String> SHARED_BARITONE_ACTIONS = List.of(
            "baritone.goto",
            "baritone.stop",
            "baritone.policy",
            "baritone.status",
            "world.checkpoint.return",
            "world.harvest.tree"
    );

    @Test
    void allSixBaritoneSchemasMatchRootGoldenWithDocumentedHarvestFocusDifference() throws IOException {
        Path rootGolden = resolveProtocolDir().resolve("actions-root-1.18.2.json");
        assertTrue(Files.isRegularFile(rootGolden), () -> "Missing root golden schema file: " + rootGolden);

        JsonObject rootJson = JsonParser.parseString(Files.readString(rootGolden, StandardCharsets.UTF_8))
                .getAsJsonObject();
        Map<String, JsonObject> rootSchemas = new LinkedHashMap<>();
        for (JsonElement element : rootJson.getAsJsonArray("schemas")) {
            JsonObject schema = element.getAsJsonObject();
            rootSchemas.put(schema.get("name").getAsString(), schema);
        }

        ActionCatalog standard = ActionCatalog.standard();
        for (String name : SHARED_BARITONE_ACTIONS) {
            ActionSchema editionSchema = resolveEditionSchema(standard, name);
            assertNotNull(editionSchema, () -> "Edition catalog missing action " + name);

            JsonObject rootSchema = rootSchemas.get(name);
            if ("baritone.status".equals(name) && rootSchema == null) {
                // Root golden is regenerated in M4; assert exact edition contract until then.
                assertEquals("navigation", editionSchema.category());
                assertTrue(editionSchema.readOnly());
                assertEquals("Read embedded Baritone runtime, pathing and policy state.", editionSchema.summary());
                assertTrue(editionSchema.arguments().isEmpty());
                assertEquals("none", editionSchema.focusRequirement());
                continue;
            }
            assertNotNull(rootSchema, () -> "Root golden missing expected action " + name);

            JsonObject editionObj = GSON.toJsonTree(editionSchema).getAsJsonObject();
            assertEquals(rootSchema.get("name"), editionObj.get("name"), () -> name + ": name mismatch");
            assertEquals(rootSchema.get("category"), editionObj.get("category"), () -> name + ": category mismatch");
            assertEquals(rootSchema.get("readOnly"), editionObj.get("readOnly"), () -> name + ": readOnly mismatch");
            assertEquals(rootSchema.get("summary"), editionObj.get("summary"), () -> name + ": summary mismatch");
            assertEquals(rootSchema.get("additionalArgumentsIgnored"), editionObj.get("additionalArgumentsIgnored"),
                    () -> name + ": additionalArgumentsIgnored mismatch");
            assertEquals(normalizeArguments(rootSchema), normalizeArguments(editionObj),
                    () -> name + ": arguments schema mismatch");

            if ("world.harvest.tree".equals(name)) {
                // Explicitly documented parity difference: root Forge enforces window focus for tree harvest,
                // whereas edition action schemas always declare focusRequirement="none".
                assertEquals("focused", rootSchema.get("focusRequirement").getAsString());
                assertEquals("none", editionObj.get("focusRequirement").getAsString());
            } else {
                assertEquals(rootSchema.get("focusRequirement"), editionObj.get("focusRequirement"),
                        () -> name + ": focusRequirement mismatch");
            }
        }
    }

    private static ActionSchema resolveEditionSchema(ActionCatalog standard, String name) {
        ActionSchema schema = standard.schema(name);
        if (schema != null || !"world.checkpoint.return".equals(name)) {
            return schema;
        }
        // Before M4 hooks CheckpointActions.register to call BaritoneWorldActions.registerCheckpointReturn,
        // verify the shared registration method directly.
        ActionCatalog.Builder builder = new ActionCatalog.Builder();
        BaritoneWorldActions.registerCheckpointReturn(builder, new CheckpointStore());
        return builder.build().schema(name);
    }

    private static List<JsonObject> normalizeArguments(JsonObject schema) {
        List<JsonObject> normalized = new ArrayList<>();
        for (JsonElement element : schema.getAsJsonArray("arguments")) {
            JsonObject copy = element.getAsJsonObject().deepCopy();
            // Normalize absent vs explicit null optional metadata fields so JSON serialization aligns.
            copy.entrySet().removeIf(entry -> entry.getValue().isJsonNull());
            normalized.add(copy);
        }
        return normalized;
    }

    private static Path resolveProtocolDir() {
        String configured = System.getProperty("cma.protocolDir", "").trim();
        if (!configured.isEmpty()) {
            return Path.of(configured);
        }
        Path current = Path.of("").toAbsolutePath().normalize();
        for (Path dir = current; dir != null; dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve("editions")) && Files.isDirectory(dir.resolve("src"))) {
                return dir.resolve("protocol");
            }
        }
        throw new IllegalStateException("Unable to locate repository root protocol/ directory from: " + current);
    }
}

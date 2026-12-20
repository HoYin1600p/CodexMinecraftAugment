package com.hoyin1600p.cma.edition.benchmark;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.actions.ActionSchema;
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
 * Compares all 5 edition {@code benchmark.*} action schemas against {@code protocol/actions-root-1.18.2.json},
 * explicitly documenting the single expected edition difference: root schemas declare
 * {@code focusRequirement="focused"} while edition schemas always declare {@code "none"}
 * (runtime focus enforcement is performed by {@code EditionBenchmarkGuard} and {@code EditionBenchmarkService}).
 */
class BenchmarkSchemaParityTest {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final List<String> BENCHMARK_ACTIONS = List.of(
            "benchmark.status",
            "benchmark.configure",
            "benchmark.preflight",
            "benchmark.run",
            "benchmark.abort"
    );

    @Test
    void allFiveBenchmarkSchemasMatchRootGoldenWithDocumentedFocusRequirementDifference() throws IOException {
        Path rootGolden = resolveProtocolDir().resolve("actions-root-1.18.2.json");
        assertTrue(Files.isRegularFile(rootGolden), () -> "Missing root golden schema file: " + rootGolden);

        JsonObject rootJson = JsonParser.parseString(Files.readString(rootGolden, StandardCharsets.UTF_8))
                .getAsJsonObject();
        Map<String, JsonObject> rootSchemas = new LinkedHashMap<>();
        for (JsonElement element : rootJson.getAsJsonArray("schemas")) {
            JsonObject schema = element.getAsJsonObject();
            rootSchemas.put(schema.get("name").getAsString(), schema);
        }

        ActionCatalog catalog = ActionCatalog.standard();
        for (String name : BENCHMARK_ACTIONS) {
            ActionSchema editionSchema = catalog.schema(name);
            assertNotNull(editionSchema, () -> "Edition catalog missing action " + name);
            JsonObject rootSchema = rootSchemas.get(name);
            assertNotNull(rootSchema, () -> "Root golden missing action " + name);

            JsonObject editionObj = GSON.toJsonTree(editionSchema).getAsJsonObject();
            assertEquals(rootSchema.get("name"), editionObj.get("name"), () -> name + ": name mismatch");
            assertEquals(rootSchema.get("category"), editionObj.get("category"), () -> name + ": category mismatch");
            assertEquals(rootSchema.get("readOnly"), editionObj.get("readOnly"), () -> name + ": readOnly mismatch");
            assertEquals(rootSchema.get("summary"), editionObj.get("summary"), () -> name + ": summary mismatch");
            assertEquals(rootSchema.get("additionalArgumentsIgnored"), editionObj.get("additionalArgumentsIgnored"),
                    () -> name + ": additionalArgumentsIgnored mismatch");
            assertEquals(normalizeArguments(rootSchema), normalizeArguments(editionObj),
                    () -> name + ": arguments schema mismatch");

            // Documented edition parity difference (matching BaritoneRootSchemaParityTest):
            // root Forge marks benchmark actions focusRequirement="focused"; editions declare "none"
            // and enforce window focus inside EditionBenchmarkGuard/EditionBenchmarkService.
            assertEquals("focused", rootSchema.get("focusRequirement").getAsString(),
                    () -> name + ": unexpected root focusRequirement");
            assertEquals("none", editionObj.get("focusRequirement").getAsString(),
                    () -> name + ": unexpected edition focusRequirement");
        }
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

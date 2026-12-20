package com.hoyin1600p.cma.edition.actions;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.edition.bridge.LoopbackBridge;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exports and drift-checks {@code protocol/actions-<edition>.json} using the exact payload
 * shape returned by {@code GET /v1/actions} on each multi-version CMA edition bridge.
 */
class ActionSchemaGoldenTest {
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .setPrettyPrinting()
            .create();

    @Test
    void actionSchemasMatchGoldenFile() throws IOException {
        String editionId = resolveEditionId();
        ActionCatalog catalog = ActionCatalog.standard();
        List<String> sortedActions = catalog.actionNames().stream().sorted().toList();
        List<String> sortedReadOnly = catalog.readOnlyActions().stream().sorted().toList();
        List<ActionSchema> sortedSchemas = catalog.schemas();

        assertEquals(sortedActions, sortedSchemas.stream().map(ActionSchema::name).toList());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("protocolVersion", LoopbackBridge.PROTOCOL_VERSION);
        payload.put("edition", editionId);
        payload.put("actions", sortedActions);
        payload.put("readOnlyActions", sortedReadOnly);
        payload.put("schemas", sortedSchemas);

        String rendered = normalizeLf(GSON.toJson(payload)) + "\n";
        JsonObject parsed = JsonParser.parseString(rendered).getAsJsonObject();
        assertEquals(LoopbackBridge.PROTOCOL_VERSION, parsed.get("protocolVersion").getAsInt());
        assertEquals(editionId, parsed.get("edition").getAsString());
        assertEquals(sortedActions.size(), parsed.getAsJsonArray("actions").size());
        assertEquals(sortedActions.size(), parsed.getAsJsonArray("schemas").size());

        Path goldenPath = resolveProtocolDir().resolve("actions-" + editionId + ".json");
        if (Boolean.parseBoolean(System.getProperty("cma.updateSchemas", "false"))) {
            Path parent = goldenPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(goldenPath, rendered, StandardCharsets.UTF_8);
            assertTrue(Files.isRegularFile(goldenPath), () -> "Failed to write golden schema file: " + goldenPath);
            return;
        }

        assertTrue(Files.isRegularFile(goldenPath),
                () -> "Missing golden action schema file " + goldenPath
                        + "; run `./gradlew :fabric:test -Dcma.updateSchemas=true` (or `-PupdateSchemas`) in this edition to generate it.");
        String existing = Files.readString(goldenPath, StandardCharsets.UTF_8);
        assertFalse(existing.contains("\r"),
                () -> "Golden action schema file must use LF line endings: " + goldenPath);
        assertEquals(rendered, existing,
                () -> "Action schema drift detected in " + goldenPath
                        + "; run `./gradlew :fabric:test -Dcma.updateSchemas=true` (or `-PupdateSchemas`) in this edition to regenerate.");
    }

    private static String resolveEditionId() {
        String configured = System.getProperty("cma.schemaEdition", "").trim();
        if (!configured.isEmpty()) {
            return configured;
        }
        Path current = Path.of("").toAbsolutePath().normalize();
        for (Path dir = current; dir != null; dir = dir.getParent()) {
            Path name = dir.getFileName();
            if (name == null) {
                continue;
            }
            String folder = name.toString();
            switch (folder) {
                case "minecraft-1.18.2" -> {
                    return "1.18.2-fabric";
                }
                case "minecraft-1.19.2" -> {
                    return "1.19.2";
                }
                case "minecraft-1.20.1" -> {
                    return "1.20.1";
                }
                case "minecraft-1.20.4" -> {
                    return "1.20.4";
                }
                case "minecraft-1.20.6" -> {
                    return "1.20.6";
                }
                case "minecraft-1.21.1" -> {
                    return "1.21.1";
                }
                case "minecraft-1.21.4" -> {
                    return "1.21.4";
                }
                case "minecraft-1.21.8" -> {
                    return "1.21.8";
                }
                case "minecraft-1.21.9" -> {
                    return "1.21.9";
                }
                case "minecraft-26.1" -> {
                    return "26.1";
                }
                default -> {
                    // Continue walking up to locate the edition directory.
                }
            }
        }
        throw new IllegalStateException("Unable to determine cma.schemaEdition from working directory: " + current);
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

    private static String normalizeLf(String text) {
        return text.replace("\r\n", "\n").replace("\r", "\n");
    }
}

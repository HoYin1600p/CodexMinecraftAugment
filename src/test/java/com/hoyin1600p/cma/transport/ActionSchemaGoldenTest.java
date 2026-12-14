package com.hoyin1600p.cma.transport;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.scenario.ActionCatalog;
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
 * Exports and drift-checks {@code protocol/actions-root-1.18.2.json} using the exact payload
 * shape returned by {@code GET /v1/actions} on the root Forge 1.18.2 bridge.
 */
class ActionSchemaGoldenTest {
    private static final String GOLDEN_FILENAME = "actions-root-1.18.2.json";
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .setPrettyPrinting()
            .create();

    @Test
    void actionSchemasMatchGoldenFile() throws IOException {
        ActionCatalog catalog = new ActionCatalog();
        BridgeActionSchemas schemas = new BridgeActionSchemas(catalog);
        List<String> sortedActions = catalog.actionNames().stream().sorted().toList();
        List<String> sortedReadOnly = schemas.readOnlyActions().stream().sorted().toList();
        List<BridgeActionSchemas.ActionSchema> sortedSchemas = schemas.all();

        assertEquals(sortedActions, sortedSchemas.stream().map(BridgeActionSchemas.ActionSchema::name).toList());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("protocolVersion", LoopbackHttpTransport.PROTOCOL_VERSION);
        payload.put("actions", sortedActions);
        payload.put("readOnlyActions", sortedReadOnly);
        payload.put("schemas", sortedSchemas);

        String rendered = normalizeLf(GSON.toJson(payload)) + "\n";
        JsonObject parsed = JsonParser.parseString(rendered).getAsJsonObject();
        assertEquals(LoopbackHttpTransport.PROTOCOL_VERSION, parsed.get("protocolVersion").getAsInt());
        assertEquals(sortedActions.size(), parsed.getAsJsonArray("actions").size());
        assertEquals(sortedActions.size(), parsed.getAsJsonArray("schemas").size());

        Path goldenPath = resolveProtocolDir().resolve(GOLDEN_FILENAME);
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
                        + "; run `./gradlew test -Dcma.updateSchemas=true` (or `-PupdateSchemas`) to generate it.");
        String existing = Files.readString(goldenPath, StandardCharsets.UTF_8);
        assertFalse(existing.contains("\r"),
                () -> "Golden action schema file must use LF line endings: " + goldenPath);
        assertEquals(rendered, existing,
                () -> "Action schema drift detected in " + goldenPath
                        + "; run `./gradlew test -Dcma.updateSchemas=true` (or `-PupdateSchemas`) to regenerate.");
    }

    private static Path resolveProtocolDir() {
        String configured = System.getProperty("cma.protocolDir", "").trim();
        if (!configured.isEmpty()) {
            return Path.of(configured);
        }
        return Path.of("protocol").toAbsolutePath().normalize();
    }

    private static String normalizeLf(String text) {
        return text.replace("\r\n", "\n").replace("\r", "\n");
    }
}

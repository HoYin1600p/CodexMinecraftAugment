package com.hoyin1600p.cma.transport;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeDocumentationTest {
    @Test
    void repositoryDocumentsAndShipsBridgeClient() throws IOException {
        assertTrue(Files.isRegularFile(Path.of("scripts/cma-cli.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/cma-controller.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/cma-plan.ps1")));
        assertTrue(Files.isRegularFile(Path.of("cma_cli/bridge.py")));
        assertTrue(Files.isRegularFile(Path.of("protocol/endpoints.json")));
        assertTrue(Files.isRegularFile(Path.of("cma_cli/guides.py")));

        String readme = Files.readString(Path.of("README.md"));
        assertTrue(readme.contains("install-cli.ps1"), "README.md must mention install-cli.ps1");
        assertTrue(readme.contains("AGENTS.md"), "README.md must mention AGENTS.md");

        String endpointsText = Files.readString(Path.of("protocol/endpoints.json"));
        JsonObject endpointsRoot = JsonParser.parseString(endpointsText).getAsJsonObject();
        Set<String> routes = new LinkedHashSet<>();
        for (JsonElement element : endpointsRoot.getAsJsonArray("endpoints")) {
            JsonObject endpoint = element.getAsJsonObject();
            routes.add(endpoint.get("method").getAsString() + " " + endpoint.get("path").getAsString());
        }

        assertTrue(routes.contains("POST /v1/actions"), "protocol/endpoints.json must document POST /v1/actions");
        assertTrue(routes.contains("POST /v1/auth/arm"), "protocol/endpoints.json must document POST /v1/auth/arm");
        assertTrue(routes.contains("POST /v1/auth/disarm"), "protocol/endpoints.json must document POST /v1/auth/disarm");
        assertTrue(routes.contains("GET /v1/events"), "protocol/endpoints.json must document GET /v1/events");
        assertTrue(routes.contains("GET /v1/observations/latest/image"),
                "protocol/endpoints.json must document GET /v1/observations/latest/image");
        assertTrue(routes.contains("GET /v1/artifacts/{artifactId}"),
                "protocol/endpoints.json must document GET /v1/artifacts/{artifactId}");
        assertTrue(endpointsText.contains("Authorization: Bearer"),
                "protocol/endpoints.json must document Authorization: Bearer");
        assertTrue(endpointsText.contains("idempotent"), "protocol/endpoints.json must document idempotent requests");
        assertTrue(endpointsText.contains("cursor"), "protocol/endpoints.json must document cursor polling");

        String guides = Files.readString(Path.of("cma_cli/guides.py"));
        assertTrue(guides.contains("allowMultiplayerControl"),
                "cma_cli/guides.py must document allowMultiplayerControl");
        assertTrue(guides.contains("/cma bridge arm") || guides.contains("cma auth arm"),
                "cma_cli/guides.py must document /cma bridge arm or cma auth arm");
    }
}

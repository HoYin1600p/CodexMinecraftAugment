package com.hoyin1600p.cma.transport;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeDocumentationTest {
    @Test
    void repositoryDocumentsAndShipsBridgeClient() throws IOException {
        String readme = Files.readString(Path.of("README.md"));
        String handbook = com.hoyin1600p.cma.HandbookTestSupport.readFullHandbook();
        String bridge = Files.readString(Path.of("docs/BRIDGE.md"));

        assertTrue(Files.isRegularFile(Path.of("scripts/cma-cli.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/cma-controller.ps1")));
        assertTrue(Files.isRegularFile(Path.of("scripts/cma-plan.ps1")));
        assertTrue(readme.contains("docs/BRIDGE.md"));
        assertTrue(readme.contains("controller-runtime/"));
        assertTrue(handbook.contains("/cma bridge arm"));
        assertTrue(handbook.contains("allowMultiplayerControl"));
        assertTrue(bridge.contains("POST /v1/actions"));
        assertTrue(bridge.contains("GET /v1/events"));
        assertTrue(bridge.contains("GET /v1/observations/latest/image"));
        assertTrue(bridge.contains("GET /v1/artifacts/{artifactId}"));
        assertTrue(bridge.contains("Authorization: Bearer"));
        assertTrue(bridge.contains("idempotent"));
        assertTrue(bridge.contains("cursor"));
    }
}

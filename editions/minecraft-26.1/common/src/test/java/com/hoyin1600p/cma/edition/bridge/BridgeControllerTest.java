package com.hoyin1600p.cma.edition.bridge;

import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.config.EditionSettings;
import com.hoyin1600p.cma.edition.control.ActionQueue;
import com.hoyin1600p.cma.edition.runtime.EditionRuntimePaths;
import com.hoyin1600p.cma.transport.BridgeEventLog;
import com.hoyin1600p.cma.transport.BridgeSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeControllerTest {

    @Test
    void refusesArmOnMultiplayerAndAutoDisarmsWhenDisabled(@TempDir Path tempDir) throws Exception {
        Path gameDir = tempDir.resolve("game");
        Path runtimeDir = tempDir.resolve("runtime");
        Files.createDirectories(gameDir);
        Files.createDirectories(runtimeDir);

        BridgeSettings bridgeSettings = new BridgeSettings(0, 65536, 16, 10000, 1000, 64, 1000, 1_048_576, false);
        EditionSettings settings = new EditionSettings(true, false, bridgeSettings, false, 64, 1000);
        EditionRuntimePaths paths = new EditionRuntimePaths(gameDir, runtimeDir, runtimeDir.resolve("audit.jsonl"));
        ActionQueue queue = new ActionQueue(64, 1000, result -> { });
        BridgeEventLog events = new BridgeEventLog(64);
        BridgeController controller = new BridgeController(
                "test-26.1.2", settings, paths, ActionCatalog.standard(), queue, events, () -> "in_world");

        controller.start(false);
        try {
            String token = Files.readString(paths.configDirectory().resolve("bridge-token.txt"), StandardCharsets.UTF_8).trim();
            Map<String, Object> status = controller.status();
            String address = String.valueOf(status.get("address"));
            int port = Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));

            // Singleplayer arming succeeds.
            controller.arm();
            assertTrue(controller.isArmed());

            // Entering multiplayer with allowMultiplayerControl=false immediately auto-disarms.
            controller.setMultiplayerConnected(true);
            assertFalse(controller.isArmed());

            // Direct arm() throws IllegalStateException and HTTP POST /v1/auth/arm returns 403.
            assertThrows(IllegalStateException.class, controller::arm);
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest armReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/auth/arm"))
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> response = client.send(armReq, HttpResponse.BodyHandlers.ofString());
            assertEquals(403, response.statusCode());
            assertFalse(controller.isArmed());

            // Leaving multiplayer allows arming again.
            controller.setMultiplayerConnected(false);
            HttpResponse<String> allowed = client.send(armReq, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, allowed.statusCode());
            assertTrue(controller.isArmed());
        } finally {
            controller.stop();
        }
    }

    @Test
    void allowsArmOnMultiplayerWhenExplicitlyEnabled(@TempDir Path tempDir) throws Exception {
        Path gameDir = tempDir.resolve("game");
        Path runtimeDir = tempDir.resolve("runtime");
        Files.createDirectories(gameDir);
        Files.createDirectories(runtimeDir);

        BridgeSettings bridgeSettings = new BridgeSettings(0, 65536, 16, 10000, 1000, 64, 1000, 1_048_576, true);
        EditionSettings settings = new EditionSettings(true, false, bridgeSettings, false, 64, 1000);
        EditionRuntimePaths paths = new EditionRuntimePaths(gameDir, runtimeDir, runtimeDir.resolve("audit.jsonl"));
        ActionQueue queue = new ActionQueue(64, 1000, result -> { });
        BridgeEventLog events = new BridgeEventLog(64);
        BridgeController controller = new BridgeController(
                "test-26.1.2", settings, paths, ActionCatalog.standard(), queue, events, () -> "in_world");

        controller.start(false);
        try {
            controller.setMultiplayerConnected(true);
            controller.arm();
            assertTrue(controller.isArmed());
        } finally {
            controller.stop();
        }
    }
}

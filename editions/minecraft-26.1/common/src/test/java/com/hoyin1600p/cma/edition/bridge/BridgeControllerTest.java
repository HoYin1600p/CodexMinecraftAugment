package com.hoyin1600p.cma.edition.bridge;

import com.google.gson.JsonParser;
import com.hoyin1600p.cma.api.ActionStatus;
import com.hoyin1600p.cma.baritone.BaritonePolicy;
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
import java.util.UUID;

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
        EditionSettings settings = new EditionSettings(true, false, bridgeSettings, false, 64, 1000, BaritonePolicy.defaults());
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
    void enteringRestrictedMultiplayerCancelsAdmittedMutationAllowsReadsAndDoesNotRepeatDisarm(@TempDir Path tempDir) throws Exception {
        Path gameDir = tempDir.resolve("game");
        Path runtimeDir = tempDir.resolve("runtime");
        Files.createDirectories(gameDir);
        Files.createDirectories(runtimeDir);

        BridgeSettings bridgeSettings = new BridgeSettings(0, 65536, 16, 10000, 1000, 64, 1000, 1_048_576, false);
        EditionSettings settings = new EditionSettings(true, false, bridgeSettings, false, 64, 1000, BaritonePolicy.defaults());
        EditionRuntimePaths paths = new EditionRuntimePaths(gameDir, runtimeDir, runtimeDir.resolve("audit.jsonl"));
        ActionQueue queue = new ActionQueue(64, 1000, result -> { });
        BridgeEventLog events = new BridgeEventLog(64);
        BridgeController controller = new BridgeController(
                "test-26.1.2", settings, paths, ActionCatalog.standard(), queue, events, () -> "in_world");

        controller.start(false);
        try {
            String token = Files.readString(paths.configDirectory().resolve("bridge-token.txt"), StandardCharsets.UTF_8).trim();
            String address = String.valueOf(controller.status().get("address"));
            int port = Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));
            HttpClient client = HttpClient.newHttpClient();

            // Arm in singleplayer and submit BOTH an admitted mutation and an in-flight read-only action.
            controller.arm();
            String mutationId = UUID.randomUUID().toString();
            String mutationBody = "{\"protocolVersion\":1,\"requestId\":\"" + mutationId + "\",\"action\":\"client.hud\",\"arguments\":{\"hidden\":true},\"timeoutTicks\":100}";
            HttpResponse<String> mutSubmit = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/actions"))
                            .header("Authorization", "Bearer " + token)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(mutationBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(202, mutSubmit.statusCode());

            String inFlightReadId = UUID.randomUUID().toString();
            String inFlightReadBody = "{\"protocolVersion\":1,\"requestId\":\"" + inFlightReadId + "\",\"action\":\"wait\",\"arguments\":{\"ticks\":1},\"timeoutTicks\":100}";
            HttpResponse<String> inFlightReadSubmit = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/actions"))
                            .header("Authorization", "Bearer " + token)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(inFlightReadBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(202, inFlightReadSubmit.statusCode());

            // Transition into restricted multiplayer: disarms once, cancels the admitted mutation, and preserves in-flight read-only work.
            controller.setMultiplayerConnected(true);
            assertFalse(controller.isArmed());
            HttpResponse<String> mutLookup = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/requests/" + mutationId))
                            .header("Authorization", "Bearer " + token)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(ActionStatus.CANCELLED.name(),
                    JsonParser.parseString(mutLookup.body()).getAsJsonObject().getAsJsonObject("result").get("status").getAsString());
            HttpResponse<String> inFlightReadLookup = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/requests/" + inFlightReadId))
                            .header("Authorization", "Bearer " + token)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(ActionStatus.QUEUED.name(),
                    JsonParser.parseString(inFlightReadLookup.body()).getAsJsonObject().getAsJsonObject("result").get("status").getAsString());
            // Drain the preserved in-flight read so the subsequent read test starts with an empty queue.
            queue.tick(null);
            queue.tick(null);
            HttpResponse<String> inFlightReadDone = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/requests/" + inFlightReadId))
                            .header("Authorization", "Bearer " + token)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(ActionStatus.SUCCEEDED.name(),
                    JsonParser.parseString(inFlightReadDone.body()).getAsJsonObject().getAsJsonObject("result").get("status").getAsString());
            long disarmCountAfterEntry = events.awaitAfter(0L, 64, 0L).events().stream()
                    .filter(e -> "bridge.disarmed".equals(e.type())).count();
            assertEquals(1L, disarmCountAfterEntry);

            // Submit a permitted read-only action while in restricted multiplayer, then simulate 5 client ticks.
            String readId = UUID.randomUUID().toString();
            String readBody = "{\"protocolVersion\":1,\"requestId\":\"" + readId + "\",\"action\":\"wait\",\"arguments\":{\"ticks\":1},\"timeoutTicks\":100}";
            HttpResponse<String> readSubmit = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/actions"))
                            .header("Authorization", "Bearer " + token)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(readBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(202, readSubmit.statusCode());

            for (int tick = 0; tick < 5; tick++) {
                controller.setMultiplayerConnected(true);
            }

            // Permitted read remains QUEUED (not cancelled by repeated ticks) and can execute cleanly.
            HttpResponse<String> readLookup = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/requests/" + readId))
                            .header("Authorization", "Bearer " + token)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(ActionStatus.QUEUED.name(),
                    JsonParser.parseString(readLookup.body()).getAsJsonObject().getAsJsonObject("result").get("status").getAsString());

            // Tick the action queue so the read-only action completes cleanly.
            queue.tick(null);
            queue.tick(null);
            HttpResponse<String> readDone = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/requests/" + readId))
                            .header("Authorization", "Bearer " + token)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(ActionStatus.SUCCEEDED.name(),
                    JsonParser.parseString(readDone.body()).getAsJsonObject().getAsJsonObject("result").get("status").getAsString());

            // No further bridge.disarmed events emitted on repeated multiplayer ticks.
            long disarmCountAfterTicks = events.awaitAfter(0L, 64, 0L).events().stream()
                    .filter(e -> "bridge.disarmed".equals(e.type())).count();
            assertEquals(1L, disarmCountAfterTicks);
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
        EditionSettings settings = new EditionSettings(true, false, bridgeSettings, false, 64, 1000, BaritonePolicy.defaults());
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

    @Test
    void rotateTokenDisarmsAndRejectsOldTokenOnRestartedBridge(@TempDir Path tempDir) throws Exception {
        Path gameDir = tempDir.resolve("game");
        Path runtimeDir = tempDir.resolve("runtime");
        Files.createDirectories(gameDir);
        Files.createDirectories(runtimeDir);

        BridgeSettings bridgeSettings = new BridgeSettings(0, 65536, 16, 10000, 1000, 64, 1000, 1_048_576, false);
        EditionSettings settings = new EditionSettings(true, false, bridgeSettings, false, 64, 1000, BaritonePolicy.defaults());
        EditionRuntimePaths paths = new EditionRuntimePaths(gameDir, runtimeDir, runtimeDir.resolve("audit.jsonl"));
        ActionQueue queue = new ActionQueue(64, 1000, result -> { });
        BridgeEventLog events = new BridgeEventLog(64);
        BridgeController controller = new BridgeController(
                "test-26.1.2", settings, paths, ActionCatalog.standard(), queue, events, () -> "in_world");

        controller.start(false);
        try {
            long oldEpoch = controller.currentBridgeEpoch();
            String oldToken = Files.readString(paths.configDirectory().resolve("bridge-token.txt"), StandardCharsets.UTF_8).trim();
            controller.arm();
            assertTrue(controller.isArmed());

            controller.rotateToken();
            assertFalse(controller.isArmed());
            assertTrue(controller.currentBridgeEpoch() > oldEpoch);
            String newToken = Files.readString(paths.configDirectory().resolve("bridge-token.txt"), StandardCharsets.UTF_8).trim();
            assertFalse(oldToken.equals(newToken));

            // Directly exercise the epoch guard: stale callbacks bound to the pre-rotation bridge must fail
            // and must never arm the newly restarted bridge.
            assertThrows(IllegalStateException.class, () -> controller.armForEpoch(oldEpoch));
            assertFalse(controller.isArmed());
            assertThrows(IllegalStateException.class, () -> controller.disarmForEpoch(oldEpoch));

            String address = String.valueOf(controller.status().get("address"));
            int port = Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> oldArm = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/auth/arm"))
                            .header("Authorization", "Bearer " + oldToken)
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, oldArm.statusCode());
            assertFalse(controller.isArmed());

            HttpResponse<String> newArm = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/auth/arm"))
                            .header("Authorization", "Bearer " + newToken)
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, newArm.statusCode());
            assertTrue(controller.isArmed());
        } finally {
            controller.stop();
        }
    }

    @Test
    void statusIncludesLifecyclePhaseWhenStoppedAndRunningAndCloseIsIdempotent(@TempDir Path tempDir) throws Exception {
        Path gameDir = tempDir.resolve("game");
        Path runtimeDir = tempDir.resolve("runtime");
        Files.createDirectories(gameDir);
        Files.createDirectories(runtimeDir);

        java.util.concurrent.atomic.AtomicReference<String> phase = new java.util.concurrent.atomic.AtomicReference<>("title_screen");
        BridgeSettings bridgeSettings = new BridgeSettings(0, 65536, 16, 10000, 1000, 64, 1000, 1_048_576, false);
        EditionSettings settings = new EditionSettings(true, false, bridgeSettings, false, 64, 1000, BaritonePolicy.defaults());
        EditionRuntimePaths paths = new EditionRuntimePaths(gameDir, runtimeDir, runtimeDir.resolve("audit.jsonl"));
        ActionQueue queue = new ActionQueue(64, 1000, result -> { });
        BridgeEventLog events = new BridgeEventLog(64);
        BridgeController controller = new BridgeController(
                "test-26.1.2", settings, paths, ActionCatalog.standard(), queue, events, phase::get);

        // Stopped fallback includes lifecyclePhase
        Map<String, Object> stoppedBefore = controller.status();
        assertEquals(false, stoppedBefore.get("running"));
        assertEquals("title_screen", stoppedBefore.get("lifecyclePhase"));

        // Blank supplier falls back to "stopped" when stopped
        phase.set("");
        assertEquals("stopped", controller.status().get("lifecyclePhase"));

        // Running status reflects live supplier
        phase.set("in_world");
        controller.start(false);
        try {
            assertEquals("in_world", controller.status().get("lifecyclePhase"));
            phase.set("screen:PauseScreen");
            assertEquals("screen:PauseScreen", controller.status().get("lifecyclePhase"));
        } finally {
            controller.close();
            controller.close();
        }
        assertEquals(false, controller.status().get("running"));
        assertEquals("screen:PauseScreen", controller.status().get("lifecyclePhase"));
    }
}

package com.hoyin1600p.cma.edition.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.api.ActionStatus;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.control.BridgeGateway;
import com.hoyin1600p.cma.edition.control.EditionAction;
import com.hoyin1600p.cma.transport.BridgeEventLog;
import com.hoyin1600p.cma.transport.BridgeSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoopbackBridgeTest {
    private static final String TOKEN = "A".repeat(43);

    private final HttpClient client = HttpClient.newHttpClient();
    private final AtomicBoolean armed = new AtomicBoolean();
    private final AtomicBoolean multiplayer = new AtomicBoolean();
    private final RecordingGateway gateway = new RecordingGateway();
    private BridgeEventLog events;
    private LoopbackBridge bridge;

    @BeforeEach
    void startBridge() throws IOException {
        startBridge(new BridgeSettings(0, 65536, 16, 10000, 1000, 64, 1000, 1_048_576, false));
    }

    private void startBridge(BridgeSettings settings) throws IOException {
        events = new BridgeEventLog(settings.eventHistoryLimit());
        bridge = new LoopbackBridge("test-26.1.2", settings, TOKEN, ActionCatalog.standard(), events, null,
                armed::get, multiplayer::get, () -> "title_screen",
                () -> {
                    armed.set(true);
                    events.publish("bridge.armed", Map.of("automatic", false));
                },
                () -> {
                    armed.set(false);
                    int cancelled = bridge == null ? 0 : bridge.revokeAuthorization();
                    events.publish("bridge.disarmed", Map.of("cancelled", cancelled));
                });
        bridge.start(gateway);
    }

    private void restart(BridgeSettings settings) throws IOException {
        bridge.close();
        startBridge(settings);
    }

    @AfterEach
    void stopBridge() {
        bridge.close();
    }

    @Test
    void rejectsMissingAndWrongTokens() throws Exception {
        assertEquals(401, get("/v1/health", null).statusCode());
        assertEquals(401, get("/v1/health", "B".repeat(43)).statusCode());
        HttpResponse<String> health = get("/v1/health", TOKEN);
        assertEquals(200, health.statusCode());
        assertEquals("test-26.1.2", json(health).get("edition").getAsString());
    }

    @Test
    void unauthenticatedPostFloodCannotExhaustRateLimit() throws Exception {
        restart(new BridgeSettings(0, 65536, 16, 2, 1000, 64, 1000, 1_048_576, false));
        String wrongToken = "B".repeat(43);

        for (int index = 0; index < 5; index++) {
            assertEquals(401, post("/v1/reset", "{}", null).statusCode());
            assertEquals(401, post("/v1/reset", "{}", wrongToken).statusCode());
        }

        assertEquals(200, get("/v1/health", TOKEN).statusCode());
        assertEquals(202, post("/v1/reset", "{}").statusCode());
        assertEquals(202, post("/v1/reset", "{}").statusCode());
        assertEquals(429, post("/v1/reset", "{}").statusCode());
        assertEquals(200, get("/v1/health", TOKEN).statusCode());

        assertEquals(401, post("/v1/reset", "{}", null).statusCode());
        assertEquals(401, post("/v1/reset", "{}", wrongToken).statusCode());
    }

    @Test
    void readOnlyActionIsAcceptedWhileDisarmedAndReplayIsIdempotent() throws Exception {
        String requestId = UUID.randomUUID().toString();
        String body = submission(requestId, "wait", "{\"ticks\": 5}");

        HttpResponse<String> first = post("/v1/actions", body);
        HttpResponse<String> replay = post("/v1/actions", body);

        assertEquals(202, first.statusCode());
        assertEquals(202, replay.statusCode());
        assertTrue(json(replay).get("idempotentReplay").getAsBoolean());
        assertEquals(1, gateway.submitted.size());

        HttpResponse<String> lookup = get("/v1/requests/" + requestId, TOKEN);
        assertEquals(200, lookup.statusCode());
        assertEquals("QUEUED", json(lookup).getAsJsonObject("result").get("status").getAsString());
    }

    @Test
    void mutationRequiresArming() throws Exception {
        String body = submission(UUID.randomUUID().toString(), "client.hud", "{\"hidden\": true}");
        assertEquals(423, post("/v1/actions", body).statusCode());

        armed.set(true);
        assertEquals(202, post("/v1/actions", submission(UUID.randomUUID().toString(), "client.hud", "{\"hidden\": true}"))
                .statusCode());
    }

    @Test
    void authEndpointsRequireAuthenticationAndPostMethod() throws Exception {
        assertEquals(401, post("/v1/auth/arm", "", null).statusCode());
        assertEquals(401, post("/v1/auth/arm", "", "B".repeat(43)).statusCode());
        assertEquals(401, post("/v1/auth/disarm", "", null).statusCode());
        assertEquals(405, get("/v1/auth/arm", TOKEN).statusCode());
        assertEquals(405, get("/v1/auth/disarm", TOKEN).statusCode());
        assertFalse(armed.get());
    }

    @Test
    void httpAuthArmAndDisarmControlMutationsAndPreserveMultiplayerGate() throws Exception {
        assertFalse(json(get("/v1/status", TOKEN)).get("armed").getAsBoolean());
        assertEquals(423, post("/v1/actions", submission(UUID.randomUUID().toString(), "client.hud", "{\"hidden\": true}"))
                .statusCode());

        HttpResponse<String> disarmInitial = post("/v1/auth/disarm", "");
        assertEquals(200, disarmInitial.statusCode());
        JsonObject disarmedInitial = json(disarmInitial);
        assertEquals(1, disarmedInitial.get("protocolVersion").getAsInt());
        assertFalse(disarmedInitial.get("armed").getAsBoolean());
        assertFalse(disarmedInitial.get("allowMultiplayerControl").getAsBoolean());
        assertEquals("Bridge disarmed", disarmedInitial.get("message").getAsString());

        HttpResponse<String> armResponse = post("/v1/auth/arm", "");
        assertEquals(200, armResponse.statusCode());
        JsonObject armedJson = json(armResponse);
        assertEquals(1, armedJson.get("protocolVersion").getAsInt());
        assertTrue(armedJson.get("armed").getAsBoolean());
        assertFalse(armedJson.get("allowMultiplayerControl").getAsBoolean());
        assertEquals("Bridge armed", armedJson.get("message").getAsString());
        assertTrue(json(get("/v1/status", TOKEN)).get("armed").getAsBoolean());

        assertEquals(202, post("/v1/actions", submission(UUID.randomUUID().toString(), "client.hud", "{\"hidden\": true}"))
                .statusCode());

        multiplayer.set(true);
        assertEquals(403, post("/v1/actions", submission(UUID.randomUUID().toString(), "client.hud", "{\"hidden\": false}"))
                .statusCode());
        multiplayer.set(false);

        HttpResponse<String> disarmResponse = post("/v1/auth/disarm", "");
        assertEquals(200, disarmResponse.statusCode());
        JsonObject disarmedJson = json(disarmResponse);
        assertEquals(1, disarmedJson.get("protocolVersion").getAsInt());
        assertFalse(disarmedJson.get("armed").getAsBoolean());
        assertFalse(disarmedJson.get("allowMultiplayerControl").getAsBoolean());
        assertEquals("Bridge disarmed", disarmedJson.get("message").getAsString());
        assertFalse(json(get("/v1/status", TOKEN)).get("armed").getAsBoolean());

        assertEquals(423, post("/v1/actions", submission(UUID.randomUUID().toString(), "client.hud", "{\"hidden\": true}"))
                .statusCode());

        String eventsBody = get("/v1/events?after=0&limit=64&waitMillis=0", TOKEN).body();
        assertTrue(eventsBody.contains("\"type\":\"bridge.armed\""), eventsBody);
        assertTrue(eventsBody.contains("\"type\":\"bridge.disarmed\""), eventsBody);
    }

    @Test
    void rejectsInvalidArgumentsUnknownActionsAndUnsupportedFields() throws Exception {
        assertEquals(400, post("/v1/actions", submission(UUID.randomUUID().toString(), "wait", "{\"ticks\": -1}"))
                .statusCode());
        assertEquals(400, post("/v1/actions", submission(UUID.randomUUID().toString(), "shell.exec", "{}"))
                .statusCode());
        String withLease = "{\"protocolVersion\":1,\"requestId\":\"" + UUID.randomUUID()
                + "\",\"action\":\"wait\",\"arguments\":{\"ticks\":1},\"leaseToken\":\"x\"}";
        assertEquals(400, post("/v1/actions", withLease).statusCode());
        assertTrue(gateway.submitted.isEmpty());
    }

    @Test
    void unsupportedActionReturnsStructuredErrorCodeAndEditionMetadata() throws Exception {
        HttpResponse<String> submitResponse = post("/v1/actions",
                submission(UUID.randomUUID().toString(), "vault.status", "{}"));
        assertEquals(400, submitResponse.statusCode());
        JsonObject submitError = json(submitResponse);
        assertEquals("unsupported_action", submitError.get("errorCode").getAsString());
        assertEquals("vault.status", submitError.get("action").getAsString());
        assertEquals("test-26.1.2", submitError.get("edition").getAsString());
        assertTrue(submitError.get("message").getAsString().contains("vault.status"));
        assertTrue(submitError.get("message").getAsString().contains("test-26.1.2"));

        HttpResponse<String> schemaResponse = get("/v1/actions/vault.status", TOKEN);
        assertEquals(404, schemaResponse.statusCode());
        JsonObject schemaError = json(schemaResponse);
        assertEquals("unsupported_action", schemaError.get("errorCode").getAsString());
        assertEquals("vault.status", schemaError.get("action").getAsString());
        assertEquals("test-26.1.2", schemaError.get("edition").getAsString());

        LoopbackBridge.HttpResponse guarded = LoopbackBridge.error(400, "real message", "unsupported_action",
                Map.of("status", 999, "error", "spoofed", "message", "spoofed", "action", "vault.status"));
        JsonObject guardedJson = JsonParser.parseString(new String(guarded.body(), java.nio.charset.StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(400, guardedJson.get("status").getAsInt());
        assertEquals("Bad Request", guardedJson.get("error").getAsString());
        assertEquals("real message", guardedJson.get("message").getAsString());
        assertEquals("vault.status", guardedJson.get("action").getAsString());
    }

    @Test
    void statusCarriesThePlayerSnapshotAndRecentIncidentsWithoutQueueing() throws Exception {
        var status = json(get("/v1/status", TOKEN));
        assertTrue(status.getAsJsonObject("player").has("worldReady"));
        assertTrue(status.get("latestIncidentSequence").getAsLong() >= 0);
        assertTrue(status.getAsJsonArray("recentIncidents").size() <= 5);
    }

    @Test
    void reportsUnavailableForgeOnlyEndpoints() throws Exception {
        assertEquals(200, get("/v1/plans", TOKEN).statusCode());
        assertTrue(json(get("/v1/status", TOKEN)).get("nativePlanExecutionAvailable").getAsBoolean());
        assertEquals(503, get("/v1/observations/latest", TOKEN).statusCode());
        assertEquals(404, get("/v1/nothing", TOKEN).statusCode());
    }

    @Test
    void listsSchemasInForgeEditionShape() throws Exception {
        JsonObject index = json(get("/v1/actions?index=true", TOKEN));
        assertTrue(index.getAsJsonArray("actions").size() > 20);

        JsonObject schema = json(get("/v1/actions/world.use.block", TOKEN)).getAsJsonObject("schema");
        assertEquals("world.use.block", schema.get("name").getAsString());
        assertTrue(schema.has("arguments") && schema.has("readOnly") && schema.has("focusRequirement"));
    }

    @Test
    void planSubmissionReplayListingEventsAndCancellationUseForgeShape() throws Exception {
        armed.set(true);
        String id = UUID.randomUUID().toString();
        String body = planSubmission(id, "{\"id\":\"L1\",\"action\":\"command\","
                + "\"arguments\":{\"command\":\"say hello\",\"feedbackTicks\":3},\"onFailure\":\"continue\"}");
        HttpResponse<String> accepted = post("/v1/plans", body);
        assertEquals(202, accepted.statusCode());
        assertEquals(id, json(accepted).getAsJsonObject("plan").get("planId").getAsString());
        assertEquals("native_plan", gateway.submitted.getFirst().type());
        assertTrue(json(post("/v1/plans", body)).get("idempotentReplay").getAsBoolean());
        assertEquals(1, gateway.submitted.size());
        assertEquals(409, post("/v1/plans", planSubmission(id, "{\"action\":\"wait\"}")).statusCode());
        assertEquals(409, post("/v1/plans",
                planSubmission(UUID.randomUUID().toString(), "{\"action\":\"wait\"}")).statusCode());
        assertEquals(1, json(get("/v1/plans?limit=1", TOKEN)).getAsJsonArray("plans").size());
        JsonObject snapshot = json(get("/v1/plans/" + id + "?waitMillis=0", TOKEN)).getAsJsonObject("plan");
        assertEquals("ACCEPTED", snapshot.get("status").getAsString());
        assertEquals(0, snapshot.getAsJsonObject("variables").size());
        JsonObject events = json(get("/v1/plans/" + id + "/events?after=0&limit=512", TOKEN));
        assertEquals("plan.accepted", events.getAsJsonArray("events").get(0)
                .getAsJsonObject().get("type").getAsString());
        assertEquals(events, json(get("/v1/plans/" + id + "/events?afterSequence=0&limit=512", TOKEN)));
        assertTrue(json(post("/v1/plans/" + id + "/cancel", "{}")).get("cancellationAccepted").getAsBoolean());
    }

    @Test
    void planEndpointsRejectUnboundedWaitsInvalidCursorsAndWrongMethods() throws Exception {
        armed.set(true);
        String id = UUID.randomUUID().toString();
        assertEquals(202, post("/v1/plans", planSubmission(id,
                "{\"action\":\"wait\",\"arguments\":{\"ticks\":1}}")).statusCode());
        assertEquals(400, get("/v1/plans/" + id + "?waitMillis=1001", TOKEN).statusCode());
        assertEquals(400, get("/v1/plans/" + id + "/events?waitMillis=1001", TOKEN).statusCode());
        assertEquals(400, get("/v1/plans/" + id + "/events?afterSequence=-1", TOKEN).statusCode());
        assertEquals(400, get("/v1/plans/" + id + "/events?after=0&afterSequence=0", TOKEN).statusCode());
        assertEquals(400, get("/v1/plans/" + id + "/events?limit=513", TOKEN).statusCode());
        assertEquals(405, get("/v1/plans/" + id + "/cancel", TOKEN).statusCode());
        assertEquals(405, post("/v1/plans/" + id + "/events", "{}").statusCode());
        assertEquals(404, get("/v1/plans/" + UUID.randomUUID(), TOKEN).statusCode());
    }

    @Test
    void planAdmissionChecksArmingSchemaAndRequestSize() throws Exception {
        String body = planSubmission(UUID.randomUUID().toString(),
                "{\"action\":\"wait\",\"arguments\":{\"ticks\":1}}");
        assertEquals(423, post("/v1/plans", body).statusCode());
        armed.set(true);
        assertEquals(400, post("/v1/plans", planSubmission(UUID.randomUUID().toString(),
                "{\"action\":\"command\",\"arguments\":{\"command\":\"say hello\"},"
                        + "\"retry\":{\"maxAttempts\":2}}")).statusCode());
        assertEquals(400, post("/v1/plans", planSubmission(UUID.randomUUID().toString(),
                "{\"action\":\"wait\",\"arguments\":{\"ticks\":-1}}")).statusCode());
        assertEquals(413, post("/v1/plans", " ".repeat(65537)).statusCode());
        assertTrue(gateway.submitted.isEmpty());
    }

    @Test
    void closeInterruptsActiveLongPollAndIdleSocketAndIsIdempotent() throws Exception {
        restart(new BridgeSettings(0, 65536, 16, 10000, 1000, 64, 30000, 1_048_576, false));
        int port = bridge.boundPort();
        java.util.concurrent.CountDownLatch longPollReturned = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean idleClosed = new java.util.concurrent.atomic.AtomicBoolean();

        // Start a 25s long-poll request
        Thread pollThread = new Thread(() -> {
            try {
                get("/v1/events?after=0&waitMillis=25000", TOKEN);
            } catch (Exception ignored) {
                // Expected when bridge.close() interrupts the active long-poll.
            } finally {
                longPollReturned.countDown();
            }
        });
        pollThread.setDaemon(true);
        pollThread.start();

        // Open a raw idle socket sending incomplete headers (would otherwise wait 5000ms SO_TIMEOUT)
        java.net.Socket idleSocket = new java.net.Socket("127.0.0.1", port);
        idleSocket.setSoTimeout(2000);
        idleSocket.getOutputStream().write("GET /v1/health HTTP/1.1\r\nHost: 127.0.0.1\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        idleSocket.getOutputStream().flush();
        Thread idleReader = new Thread(() -> {
            try {
                int read = idleSocket.getInputStream().read();
                idleClosed.set(read == -1);
            } catch (IOException expected) {
                idleClosed.set(true);
            }
        });
        idleReader.setDaemon(true);
        idleReader.start();

        // Give the server a brief moment to accept both connections
        Thread.sleep(150L);

        long startNanos = System.nanoTime();
        bridge.close();
        long elapsedMillis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        // Second close must be an instant idempotent no-op
        bridge.close();

        assertTrue(elapsedMillis < 1500L, "close() took too long: " + elapsedMillis + "ms");
        assertTrue(longPollReturned.await(1500L, java.util.concurrent.TimeUnit.MILLISECONDS),
                "long-poll request did not terminate promptly on close()");
        idleReader.join(1500L);
        assertTrue(idleClosed.get(), "idle socket did not EOF/close on bridge.close()");
        idleSocket.close();
    }

    private String planSubmission(String id, String step) {
        return "{\"protocolVersion\":1,\"planId\":\"" + id
                + "\",\"plan\":{\"schemaVersion\":1,\"name\":\"test\",\"steps\":[" + step + "]}}";
    }

    private String submission(String requestId, String action, String arguments) {
        return "{\"protocolVersion\":1,\"requestId\":\"" + requestId + "\",\"action\":\"" + action
                + "\",\"arguments\":" + arguments + ",\"timeoutTicks\":100}";
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return post(path, body, TOKEN);
    }

    private HttpResponse<String> post(String path, String body, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + bridge.boundPort() + path);
    }

    private static JsonObject json(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static final class RecordingGateway implements BridgeGateway {
        private final Map<UUID, ControlResult> results = new LinkedHashMap<>();
        private final List<EditionAction> submitted = new ArrayList<>();

        @Override
        public synchronized UUID submit(String source, EditionAction action) {
            UUID id = UUID.randomUUID();
            submitted.add(action);
            results.put(id, new ControlResult(id, source, action.type(), action.describe(), ActionStatus.QUEUED,
                    Instant.now(), null, null, "", Map.of()));
            return id;
        }

        @Override
        public synchronized Optional<ControlResult> result(UUID id) {
            return Optional.ofNullable(results.get(id));
        }

        @Override
        public synchronized List<ControlResult> recentResults(int limit) {
            return List.copyOf(results.values());
        }

        @Override
        public boolean cancel(UUID id) {
            return false;
        }

        @Override
        public int cancelAll() {
            return 0;
        }

        @Override
        public int emergencyReset() {
            return 0;
        }

        @Override
        public boolean resetPending() {
            return false;
        }

        @Override
        public synchronized int queuedCount() {
            return results.size();
        }

        @Override
        public Optional<ControlResult> active() {
            return Optional.empty();
        }
    }
}

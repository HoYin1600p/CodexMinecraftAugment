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
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoopbackBridgeTest {
    private static final String TOKEN = "A".repeat(43);

    private final HttpClient client = HttpClient.newHttpClient();
    private final AtomicBoolean armed = new AtomicBoolean();
    private final RecordingGateway gateway = new RecordingGateway();
    private LoopbackBridge bridge;

    @BeforeEach
    void startBridge() throws IOException {
        BridgeSettings settings = new BridgeSettings(0, 65536, 16, 10000, 1000, 64, 1000, 1_048_576, false);
        bridge = new LoopbackBridge("test-26.1.2", settings, TOKEN, ActionCatalog.standard(), new BridgeEventLog(64), null,
                armed::get, () -> false, () -> "title_screen");
        bridge.start(gateway);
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
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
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

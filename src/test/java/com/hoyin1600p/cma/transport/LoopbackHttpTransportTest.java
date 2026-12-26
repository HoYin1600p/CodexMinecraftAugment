package com.hoyin1600p.cma.transport;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.api.ActionStatus;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.api.ControlGateway;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.observation.ObservationSnapshot;
import com.hoyin1600p.cma.plan.PlanService;
import com.hoyin1600p.cma.scenario.ActionCatalog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoopbackHttpTransportTest {
    private static final String TOKEN = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    private final FakeGateway gateway = new FakeGateway();
    private final AtomicBoolean armed = new AtomicBoolean();
    private final AtomicBoolean multiplayer = new AtomicBoolean();
    private final HttpClient client = HttpClient.newHttpClient();
    @TempDir
    Path gameDirectory;
    private LoopbackHttpTransport transport;
    private BridgeEventLog events;
    private String baseUrl;

    @BeforeEach
    void startTransport() throws Exception {
        startTransport(new BridgeSettings(0, 65536, 16, 1000, 1200, false));
    }

    private void startTransport(BridgeSettings settings) throws Exception {
        ActionCatalog catalog = new ActionCatalog();
        events = new BridgeEventLog(settings.eventHistoryLimit());
        transport = new LoopbackHttpTransport(
                settings,
                TOKEN,
                catalog,
                new BridgeActionSchemas(catalog),
                events,
                null,
                null,
                null,
                armed::get,
                multiplayer::get,
                this::armFromHttp,
                this::disarmFromHttp
        );
        transport.start(gateway);
        baseUrl = "http://127.0.0.1:" + transport.boundPort();
    }

    private void armFromHttp() {
        armed.set(true);
        events.publish("bridge.armed", Map.of("multiplayerConnected", multiplayer.get()));
    }

    private void disarmFromHttp() {
        armed.set(false);
        int cancelled = transport == null ? 0 : transport.cancelOutstanding();
        events.publish("bridge.disarmed", Map.of("cancelled", cancelled));
    }

    @AfterEach
    void stopTransport() throws Exception {
        transport.close();
        java.lang.reflect.Field writerField = PlanService.class.getDeclaredField("JOURNAL_WRITER");
        writerField.setAccessible(true);
        ((java.util.concurrent.ExecutorService) writerField.get(null))
                .submit(() -> {})
                .get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test
    void requiresAuthentication() throws Exception {
        HttpResponse<String> response = send("GET", "/v1/health", null, false);

        assertEquals(401, response.statusCode());
        assertEquals("Unauthorized", json(response).get("error").getAsString());
    }

    @Test
    void acceptsReportedNamespaceBlockScanWithoutTouchingTheWorld() throws Exception {
        var response = send("POST", "/v1/actions", actionBody(UUID.randomUUID(), "world.inspect.blocks",
                "{\"selector\":\"ae2:*\",\"radius\":32,\"limit\":80}"), true);
        assertEquals(202, response.statusCode(), response.body());
        assertEquals(1, gateway.submissionCount());
    }

    @Test
    void returnsStructuredUnsupportedActionErrorWhenDisarmed() throws Exception {
        assertFalse(armed.get());
        HttpResponse<String> submitResponse = send(
                "POST",
                "/v1/actions",
                actionBody(UUID.randomUUID(), "nonexistent.action", "{}"),
                true
        );
        assertEquals(400, submitResponse.statusCode(), submitResponse.body());
        JsonObject submitBody = json(submitResponse);
        assertEquals("unsupported_action", submitBody.get("errorCode").getAsString());
        assertEquals("nonexistent.action", submitBody.get("action").getAsString());
        assertEquals("root-1.18.2", submitBody.get("edition").getAsString());
        assertEquals(0, gateway.submissionCount());

        HttpResponse<String> schemaResponse = send("GET", "/v1/actions/nonexistent.action", null, true);
        assertEquals(404, schemaResponse.statusCode(), schemaResponse.body());
        JsonObject schemaBody = json(schemaResponse);
        assertEquals("unsupported_action", schemaBody.get("errorCode").getAsString());
        assertEquals("nonexistent.action", schemaBody.get("action").getAsString());
        assertEquals("root-1.18.2", schemaBody.get("edition").getAsString());
    }

    @Test
    void invalidBlockGlobIsValidationErrorNotInternalFailure() throws Exception {
        var response = send("POST", "/v1/actions", actionBody(UUID.randomUUID(), "world.inspect.blocks",
                "{\"selector\":\"ae2:term*\",\"radius\":32,\"limit\":80}"), true);
        assertEquals(400, response.statusCode(), response.body());
        assertEquals(0, gateway.submissionCount());
    }

    @Test
    void minecraftResourceLocationExceptionIsNormalizedAtCatalogBoundary() throws Exception {
        var response = send("POST", "/v1/actions", actionBody(UUID.randomUUID(), "world.inspect.entities",
                "{\"selector\":\"bad namespace:entity\",\"radius\":4,\"limit\":2}"), true);
        assertEquals(400, response.statusCode(), response.body());
        assertTrue(response.body().contains("Invalid registry identifier"));
        assertEquals(0, gateway.submissionCount());
    }

    @Test
    void wronglyTypedArgumentIsValidationErrorNotInternalFailure() throws Exception {
        var response = send("POST", "/v1/actions", actionBody(UUID.randomUUID(), "world.inspect.blocks",
                "{\"selector\":\"*\",\"radius\":{\"value\":4},\"limit\":2}"), true);
        assertEquals(400, response.statusCode(), response.body());
        assertTrue(response.body().contains("Argument 'radius' for world.inspect.blocks must be an integer"),
                response.body());
        assertEquals(0, gateway.submissionCount());
    }

    @Test
    void servesCompactActionIndexAndSmallStatus() throws Exception {
        var index = send("GET", "/v1/actions?index=true", null, true);
        var full = send("GET", "/v1/actions", null, true);
        assertEquals(200, index.statusCode(), index.body());
        assertTrue(index.body().contains("\"name\":\"state.full\""), index.body());
        assertFalse(index.body().contains("\"schemas\""));
        assertTrue(index.body().length() * 3 < full.body().length(),
                "index " + index.body().length() + " vs full " + full.body().length());
        assertFalse(send("GET", "/v1/status", null, true).body().contains("readOnlyActions"));
        assertEquals(400, send("GET", "/v1/actions?bogus=1", null, true).statusCode());
    }

    @Test
    void rejectsInvalidAuthentication() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/health"))
                .header("Authorization", "Bearer BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB")
                .GET()
                .build();

        assertEquals(401, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void permitsReadOnlyActionWhileDisarmedAndReplaysIdempotently() throws Exception {
        UUID requestId = UUID.randomUUID();
        String body = actionBody(requestId, "diagnostics.snapshot", "{}");

        HttpResponse<String> accepted = send("POST", "/v1/actions", body, true);
        HttpResponse<String> replay = send("POST", "/v1/actions", body, true);

        assertEquals(202, accepted.statusCode());
        assertFalse(json(accepted).get("idempotentReplay").getAsBoolean());
        assertEquals(202, replay.statusCode());
        assertTrue(json(replay).get("idempotentReplay").getAsBoolean());
        assertEquals(1, gateway.submissionCount());

        HttpResponse<String> result = send("GET", "/v1/requests/" + requestId, null, true);
        assertEquals(200, result.statusCode());
        assertEquals("QUEUED", json(result).getAsJsonObject("result").get("status").getAsString());
    }

    @Test
    void rejectsMutationUntilLocallyArmed() throws Exception {
        UUID requestId = UUID.randomUUID();
        String body = actionBody(requestId, "look", "{\"yaw\":45,\"pitch\":0}");

        assertEquals(423, send("POST", "/v1/actions", body, true).statusCode());
        armed.set(true);
        assertEquals(202, send("POST", "/v1/actions", body, true).statusCode());
    }

    @Test
    void rejectsArmedMutationInMultiplayerWhenDisabled() throws Exception {
        armed.set(true);
        multiplayer.set(true);

        HttpResponse<String> response = send(
                "POST",
                "/v1/actions",
                actionBody(UUID.randomUUID(), "look", "{\"yaw\":90,\"pitch\":10}"),
                true
        );

        assertEquals(403, response.statusCode());
        assertEquals(0, gateway.submissionCount());
    }

    @Test
    void authEndpointsRequireAuthenticationAndPostMethod() throws Exception {
        assertEquals(401, send("POST", "/v1/auth/arm", "", false).statusCode());
        assertEquals(401, send("POST", "/v1/auth/disarm", "", false).statusCode());
        HttpRequest wrongToken = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/auth/arm"))
                .header("Authorization", "Bearer BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB")
                .POST(HttpRequest.BodyPublishers.ofString(""))
                .build();
        assertEquals(401, client.send(wrongToken, HttpResponse.BodyHandlers.ofString()).statusCode());

        assertEquals(405, send("GET", "/v1/auth/arm", null, true).statusCode());
        assertEquals(405, send("GET", "/v1/auth/disarm", null, true).statusCode());
        assertFalse(armed.get());
    }

    @Test
    void httpAuthArmAndDisarmControlMutationsAndPreserveMultiplayerGate() throws Exception {
        assertFalse(json(send("GET", "/v1/status", null, true)).get("armed").getAsBoolean());
        assertEquals(423, send(
                "POST", "/v1/actions", actionBody(UUID.randomUUID(), "look", "{\"yaw\":45,\"pitch\":0}"), true
        ).statusCode());

        HttpResponse<String> disarmWhileDisarmed = send("POST", "/v1/auth/disarm", "", true);
        assertEquals(200, disarmWhileDisarmed.statusCode());
        JsonObject disarmedInitial = json(disarmWhileDisarmed);
        assertEquals(1, disarmedInitial.get("protocolVersion").getAsInt());
        assertFalse(disarmedInitial.get("armed").getAsBoolean());
        assertFalse(disarmedInitial.get("allowMultiplayerControl").getAsBoolean());
        assertEquals("Bridge disarmed", disarmedInitial.get("message").getAsString());

        HttpResponse<String> armResponse = send("POST", "/v1/auth/arm", "", true);
        assertEquals(200, armResponse.statusCode());
        JsonObject armedJson = json(armResponse);
        assertEquals(1, armedJson.get("protocolVersion").getAsInt());
        assertTrue(armedJson.get("armed").getAsBoolean());
        assertFalse(armedJson.get("allowMultiplayerControl").getAsBoolean());
        assertEquals("Bridge armed", armedJson.get("message").getAsString());
        assertTrue(json(send("GET", "/v1/status", null, true)).get("armed").getAsBoolean());

        assertEquals(202, send(
                "POST", "/v1/actions", actionBody(UUID.randomUUID(), "look", "{\"yaw\":45,\"pitch\":0}"), true
        ).statusCode());

        multiplayer.set(true);
        assertEquals(403, send(
                "POST", "/v1/actions", actionBody(UUID.randomUUID(), "look", "{\"yaw\":90,\"pitch\":10}"), true
        ).statusCode());
        multiplayer.set(false);

        HttpResponse<String> disarmResponse = send("POST", "/v1/auth/disarm", "", true);
        assertEquals(200, disarmResponse.statusCode());
        JsonObject disarmedJson = json(disarmResponse);
        assertEquals(1, disarmedJson.get("protocolVersion").getAsInt());
        assertFalse(disarmedJson.get("armed").getAsBoolean());
        assertFalse(disarmedJson.get("allowMultiplayerControl").getAsBoolean());
        assertEquals("Bridge disarmed", disarmedJson.get("message").getAsString());
        assertFalse(json(send("GET", "/v1/status", null, true)).get("armed").getAsBoolean());

        assertEquals(423, send(
                "POST", "/v1/actions", actionBody(UUID.randomUUID(), "look", "{\"yaw\":15,\"pitch\":0}"), true
        ).statusCode());

        String eventsBody = send("GET", "/v1/events?after=0&limit=64&waitMillis=0", null, true).body();
        assertTrue(eventsBody.contains("\"type\":\"bridge.armed\""), eventsBody);
        assertTrue(eventsBody.contains("\"type\":\"bridge.disarmed\""), eventsBody);
    }

    @Test
    void rejectsConflictingIdempotencyKey() throws Exception {
        UUID requestId = UUID.randomUUID();
        assertEquals(202, send(
                "POST", "/v1/actions", actionBody(requestId, "diagnostics.snapshot", "{}"), true
        ).statusCode());

        HttpResponse<String> conflict = send(
                "POST", "/v1/actions", actionBody(requestId, "render.status", "{}"), true
        );
        assertEquals(409, conflict.statusCode());
        assertEquals(1, gateway.submissionCount());
    }

    @Test
    void cancelsByClientRequestId() throws Exception {
        UUID requestId = UUID.randomUUID();
        send("POST", "/v1/actions", actionBody(requestId, "diagnostics.snapshot", "{}"), true);

        HttpResponse<String> cancelled = send("POST", "/v1/requests/" + requestId + "/cancel", "", true);

        assertEquals(200, cancelled.statusCode());
        assertTrue(json(cancelled).get("cancellationAccepted").getAsBoolean());
    }

    @Test
    void acceptsWaitsObservesAndCancelsNativePlans() throws Exception {
        transport.close();
        ActionCatalog catalog = new ActionCatalog();
        BridgeActionSchemas schemas = new BridgeActionSchemas(catalog);
        BridgeEventLog events = new BridgeEventLog(64);
        PlanService plans = new PlanService(
                gateway, catalog, schemas.readOnlyActions(), events, gameDirectory.resolve("config/cma/plans"));
        transport = new LoopbackHttpTransport(
                new BridgeSettings(0, 65536, 16, 1000, 1200, false),
                TOKEN, catalog, schemas, events, null, null, plans, armed::get, multiplayer::get);
        transport.start(gateway);
        baseUrl = "http://127.0.0.1:" + transport.boundPort();
        armed.set(true);

        UUID planId = UUID.randomUUID();
        String body = """
                {"protocolVersion":1,"planId":"%s","plan":{
                  "schemaVersion":1,"name":"bridge-plan-test",
                  "steps":[{"id":"wait","action":"wait","arguments":{"ticks":2}}],
                  "cleanup":[{"id":"release","action":"key.release_all"}]
                }}
                """.formatted(planId);
        HttpResponse<String> accepted = send("POST", "/v1/plans", body, true);
        assertEquals(202, accepted.statusCode());
        assertFalse(json(accepted).get("idempotentReplay").getAsBoolean());
        assertEquals(202, send("POST", "/v1/plans", body, true).statusCode());

        JsonObject status = json(send("GET", "/v1/plans/" + planId + "?waitMillis=5", null, true));
        assertEquals("ACCEPTED", status.getAsJsonObject("plan").get("status").getAsString());
        JsonObject eventBatch = json(send(
                "GET", "/v1/plans/" + planId + "/events?after=0&limit=10", null, true));
        assertEquals("plan.accepted", eventBatch.getAsJsonArray("events")
                .get(0).getAsJsonObject().get("type").getAsString());

        JsonObject cancelled = json(send("POST", "/v1/plans/" + planId + "/cancel", "", true));
        assertTrue(cancelled.get("cancellationAccepted").getAsBoolean());
        JsonObject terminal = json(send("GET", "/v1/plans/" + planId, null, true));
        assertEquals("CANCELLED", terminal.getAsJsonObject("plan").get("status").getAsString());
    }

    @Test
    void rejectsUnknownTopLevelRequestFields() throws Exception {
        UUID requestId = UUID.randomUUID();
        String body = actionBody(requestId, "diagnostics.snapshot", "{}");
        body = body.substring(0, body.length() - 1) + ",\"unexpected\":true}";

        assertEquals(400, send("POST", "/v1/actions", body, true).statusCode());
        assertEquals(0, gateway.submissionCount());
    }

    @Test
    void resetRemainsAvailableWhileDisarmed() throws Exception {
        send("POST", "/v1/actions", actionBody(UUID.randomUUID(), "diagnostics.snapshot", "{}"), true);

        HttpResponse<String> response = send("POST", "/v1/reset", "{}", true);

        assertEquals(202, response.statusCode());
        assertFalse(json(response).get("completed").getAsBoolean());
        assertEquals(1, json(response).get("cancelled").getAsInt());
    }

    @Test
    void enforcesBridgeQueueLimit() throws Exception {
        restart(new BridgeSettings(0, 65536, 1, 1000, 1200, false));
        assertEquals(202, send(
                "POST", "/v1/actions", actionBody(UUID.randomUUID(), "diagnostics.snapshot", "{}"), true
        ).statusCode());

        assertEquals(429, send(
                "POST", "/v1/actions", actionBody(UUID.randomUUID(), "render.status", "{}"), true
        ).statusCode());
    }

    @Test
    void enforcesRequestRateLimit() throws Exception {
        restart(new BridgeSettings(0, 65536, 16, 1, 1200, false));

        assertEquals(200, send("GET", "/v1/health", null, true).statusCode());
        assertEquals(200, send("GET", "/v1/health", null, true).statusCode());
        assertEquals(202, send("POST", "/v1/reset", "{}", true).statusCode());
        assertEquals(429, send("POST", "/v1/reset", "{}", true).statusCode());
    }

    @Test
    void unauthenticatedPostFloodCannotExhaustRateLimit() throws Exception {
        restart(new BridgeSettings(0, 65536, 16, 2, 1200, false));
        String wrongToken = "B".repeat(43);

        for (int index = 0; index < 5; index++) {
            assertEquals(401, send("POST", "/v1/reset", "{}", false).statusCode());
            assertEquals(401, sendWithToken("POST", "/v1/reset", "{}", wrongToken).statusCode());
        }

        assertEquals(202, send("POST", "/v1/reset", "{}", true).statusCode());
        assertEquals(202, send("POST", "/v1/reset", "{}", true).statusCode());
        assertEquals(429, send("POST", "/v1/reset", "{}", true).statusCode());

        assertEquals(401, send("POST", "/v1/reset", "{}", false).statusCode());
        assertEquals(401, sendWithToken("POST", "/v1/reset", "{}", wrongToken).statusCode());
    }

    @Test
    void longPollWaitsForTerminalResultWithoutSubmissionPollingPressure() throws Exception {
        UUID requestId = UUID.randomUUID();
        JsonObject accepted = json(send(
                "POST", "/v1/actions", actionBody(requestId, "diagnostics.snapshot", "{}"), true));
        UUID cmaRequestId = UUID.fromString(accepted.get("cmaRequestId").getAsString());

        Thread completion = new Thread(() -> {
            try {
                Thread.sleep(100L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            gateway.complete(cmaRequestId);
        });
        completion.start();
        JsonObject response = json(send(
                "GET", "/v1/requests/" + requestId + "?waitMillis=1000", null, true));
        completion.join();

        assertEquals("SUCCEEDED", response.getAsJsonObject("result").get("status").getAsString());
    }

    @Test
    void concurrentLongPollsDoNotDelayOtherRequests() throws Exception {
        List<java.util.concurrent.CompletableFuture<HttpResponse<String>>> polls = new ArrayList<>();
        for (int index = 0; index < 3; index++) {
            HttpRequest poll = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/events?after=1000000&waitMillis=3000"))
                    .header("Authorization", "Bearer " + TOKEN)
                    .GET()
                    .build();
            polls.add(client.sendAsync(poll, HttpResponse.BodyHandlers.ofString()));
        }
        Thread.sleep(200L);
        long started = System.nanoTime();
        var health = send("GET", "/v1/health", null, true);
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;
        assertEquals(200, health.statusCode());
        assertTrue(elapsedMillis < 1500L, "health waited " + elapsedMillis + " ms behind long-polls");
        for (var poll : polls) {
            assertEquals(200, poll.get().statusCode());
        }
    }

    @Test
    void enforcesRequestBodyLimit() throws Exception {
        restart(new BridgeSettings(0, 1024, 16, 1000, 1200, false));
        int[] paddingSizes = {2048, 2048, 65536, 65536, 2048};
        for (int paddingSize : paddingSizes) {
            String oversized = "{\"padding\":\"" + "x".repeat(paddingSize) + "\"}";
            assertEquals(413, send("POST", "/v1/actions", oversized, true).statusCode(),
                    "Expected clean HTTP 413 for oversized body with padding=" + paddingSize);
        }
    }

    @Test
    void rejectsMalformedQueryEncodingAsBadRequest() throws Exception {
        try (Socket socket = new Socket("127.0.0.1", transport.boundPort())) {
            String request = "GET /v1/results?limit=% HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\n"
                    + "Authorization: Bearer " + TOKEN + "\r\n"
                    + "Connection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

            assertTrue(response.startsWith("HTTP/1.1 400 Bad Request\r\n"));
        }
    }

    @Test
    void exposesMachineReadableSchemasAndAcceptedEvents() throws Exception {
        JsonObject actions = json(send("GET", "/v1/actions", null, true));
        assertEquals(
                actions.getAsJsonArray("actions").size(),
                actions.getAsJsonArray("schemas").size()
        );

        UUID requestId = UUID.randomUUID();
        assertEquals(202, send(
                "POST", "/v1/actions", actionBody(requestId, "diagnostics.snapshot", "{}"), true
        ).statusCode());
        JsonObject eventBatch = json(send("GET", "/v1/events?after=0&limit=64&waitMillis=0", null, true));

        assertEquals(
                "control.accepted",
                eventBatch.getAsJsonArray("events").get(0).getAsJsonObject().get("type").getAsString()
        );
    }

    @Test
    void servesCorrelatedObservationAndApprovedArtifactBytes() throws Exception {
        Path observationDirectory = Files.createDirectories(gameDirectory.resolve("config/cma/observations"));
        byte[] imageBytes = {9, 8, 7, 6, 5};
        String imageHash = sha256(imageBytes);
        Files.write(observationDirectory.resolve("latest.jpg"), imageBytes);
        AtomicReference<ObservationSnapshot> latest = new AtomicReference<>(new ObservationSnapshot(
                4, 42, "2026-07-23T00:00:00Z", 1L, List.of("test"),
                null, null, null, null, Map.of(), null, List.of(),
                new ObservationSnapshot.ImageInfo("latest.jpg", imageHash, imageHash, imageBytes.length, 1, 1, "jpeg"),
                null
        ));
        Path screenshots = Files.createDirectories(gameDirectory.resolve("external-runtime/screenshots"));
        byte[] screenshotBytes = {1, 3, 3, 7};
        Files.write(screenshots.resolve("test.png"), screenshotBytes);

        transport.close();
        ActionCatalog catalog = new ActionCatalog();
        transport = new LoopbackHttpTransport(
                new BridgeSettings(0, 65536, 16, 1000, 1200, false),
                TOKEN,
                catalog,
                new BridgeActionSchemas(catalog),
                new BridgeEventLog(64),
                new BridgeObservationAccess(latest::get, observationDirectory, 1024),
                new BridgeArtifactStore(gameDirectory, gameDirectory.resolve("external-runtime"), 1024),
                armed::get,
                multiplayer::get
        );
        transport.start(gateway);
        baseUrl = "http://127.0.0.1:" + transport.boundPort();

        JsonObject observation = json(send("GET", "/v1/observations/latest", null, true));
        assertEquals(42, observation.getAsJsonObject("observation").get("frameId").getAsLong());
        assertArrayEquals(imageBytes, sendBytes("/v1/observations/latest/image").body());

        JsonObject artifactList = json(send(
                "GET", "/v1/artifacts?category=screenshots&limit=10", null, true
        ));
        String id = artifactList.getAsJsonArray("artifacts")
                .get(0).getAsJsonObject().get("id").getAsString();
        assertArrayEquals(screenshotBytes, sendBytes("/v1/artifacts/" + id).body());
    }

    @Test
    void statusIncludesLiveLifecyclePhaseAndFallback() throws Exception {
        transport.close();
        AtomicReference<String> phase = new AtomicReference<>("title_screen");
        ActionCatalog catalog = new ActionCatalog();
        events = new BridgeEventLog(64);
        transport = new LoopbackHttpTransport(
                new BridgeSettings(0, 65536, 16, 1000, 1200, false),
                TOKEN,
                catalog,
                new BridgeActionSchemas(catalog),
                events,
                null,
                null,
                null,
                armed::get,
                multiplayer::get,
                this::armFromHttp,
                this::disarmFromHttp,
                phase::get
        );
        transport.start(gateway);
        baseUrl = "http://127.0.0.1:" + transport.boundPort();

        assertEquals("title_screen", json(send("GET", "/v1/status", null, true)).get("lifecyclePhase").getAsString());
        phase.set("in_world");
        assertEquals("in_world", json(send("GET", "/v1/status", null, true)).get("lifecyclePhase").getAsString());
        phase.set("");
        assertEquals("starting", json(send("GET", "/v1/status", null, true)).get("lifecyclePhase").getAsString());
    }

    @Test
    void closeTerminatesActiveLongPollAndIdleSocketQuickly() throws Exception {
        int port = transport.boundPort();
        CompletableFuture<HttpResponse<String>> longPoll = client.sendAsync(
                HttpRequest.newBuilder(URI.create(baseUrl + "/v1/events?after=1000000&waitMillis=25000"))
                        .header("Authorization", "Bearer " + TOKEN)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        try (Socket idleSocket = new Socket("127.0.0.1", port)) {
            idleSocket.setSoTimeout(1000);
            idleSocket.getOutputStream().write(
                    "GET /v1/health HTTP/1.1\r\nHost: 127.0.0.1\r\n".getBytes(StandardCharsets.US_ASCII)
            );
            idleSocket.getOutputStream().flush();
            Thread.sleep(150L);

            long started = System.nanoTime();
            transport.close();
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

            assertTrue(elapsedMillis < 500L, "close() took " + elapsedMillis + " ms");

            boolean idleClosed = false;
            try {
                idleClosed = idleSocket.getInputStream().read() == -1;
            } catch (java.io.IOException expected) {
                idleClosed = true;
            }
            assertTrue(idleClosed, "idle client socket was not closed on transport.close()");

            boolean pollTerminated = false;
            try {
                longPoll.get(1, TimeUnit.SECONDS);
                pollTerminated = true;
            } catch (ExecutionException expected) {
                pollTerminated = true;
            }
            assertTrue(pollTerminated, "long-poll did not terminate promptly on transport.close()");
        }
    }

    @Test
    void closeIsIdempotent() {
        transport.close();
        transport.close();
        assertFalse(transport.isRunning());
    }

    private HttpResponse<String> send(String method, String path, String body, boolean authenticated)
            throws Exception {
        return sendWithToken(method, path, body, authenticated ? TOKEN : null);
    }

    private HttpResponse<String> sendWithToken(String method, String path, String body, String bearerToken)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if (method.equals("POST")) {
            builder.header("Content-Type", "application/json");
            builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        } else {
            builder.GET();
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void restart(BridgeSettings settings) throws Exception {
        transport.close();
        startTransport(settings);
    }

    private HttpResponse<byte[]> sendBytes(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Authorization", "Bearer " + TOKEN)
                .GET()
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private static JsonObject json(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static String actionBody(UUID requestId, String action, String arguments) {
        return "{\"protocolVersion\":1,\"requestId\":\"" + requestId + "\",\"action\":\""
                + action + "\",\"arguments\":" + arguments + ",\"timeoutTicks\":200}";
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().withUpperCase().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes)
            );
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static final class FakeGateway implements ControlGateway {
        private final Map<UUID, ControlResult> results = new LinkedHashMap<>();
        private final List<ControlAction> submissions = new ArrayList<>();

        @Override
        public synchronized UUID submit(String source, ControlAction action) {
            UUID id = UUID.randomUUID();
            submissions.add(action);
            results.put(id, new ControlResult(
                    id,
                    source,
                    action.type(),
                    action.describe(),
                    ActionStatus.QUEUED,
                    Instant.now(),
                    null,
                    null,
                    "",
                    Map.of()
            ));
            return id;
        }

        @Override
        public synchronized List<UUID> submitBatch(String source, List<? extends ControlAction> actions) {
            return actions.stream().map(action -> submit(source, action)).toList();
        }

        @Override
        public synchronized Optional<ControlResult> result(UUID id) {
            return Optional.ofNullable(results.get(id));
        }

        @Override
        public synchronized List<ControlResult> recentResults(int limit) {
            return results.values().stream().limit(limit).toList();
        }

        @Override
        public synchronized boolean cancel(UUID id) {
            ControlResult result = results.get(id);
            if (result == null || result.status() != ActionStatus.QUEUED) {
                return false;
            }
            results.put(id, new ControlResult(
                    result.id(), result.source(), result.actionType(), result.description(), ActionStatus.CANCELLED,
                    result.submittedAt(), result.startedAt(), Instant.now(), "Cancelled", Map.of()
            ));
            return true;
        }

        @Override
        public synchronized int cancelAll() {
            int cancelled = 0;
            for (UUID id : List.copyOf(results.keySet())) {
                if (cancel(id)) {
                    cancelled++;
                }
            }
            return cancelled;
        }

        @Override
        public synchronized int queuedCount() {
            return (int) results.values().stream().filter(value -> value.status() == ActionStatus.QUEUED).count();
        }

        @Override
        public synchronized Optional<ControlResult> active() {
            return Optional.empty();
        }

        private synchronized int submissionCount() {
            return submissions.size();
        }

        private synchronized void complete(UUID id) {
            ControlResult result = results.get(id);
            if (result != null) {
                results.put(id, new ControlResult(
                        result.id(), result.source(), result.actionType(), result.description(), ActionStatus.SUCCEEDED,
                        result.submittedAt(), Instant.now(), Instant.now(), "Complete", Map.of("verified", true)
                ));
            }
        }
    }
}

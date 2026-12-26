package com.hoyin1600p.cma.transport;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.api.ControlGateway;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.state.IncidentTracker;
import com.hoyin1600p.cma.api.ActionStatus;
import com.hoyin1600p.cma.scenario.ActionCatalog;
import com.hoyin1600p.cma.plan.PlanDefinition;
import com.hoyin1600p.cma.plan.PlanEventLog;
import com.hoyin1600p.cma.plan.PlanService;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class LoopbackHttpTransport implements ControlTransport {
    public static final int PROTOCOL_VERSION = 1;
    private static final String EDITION = "root-1.18.2";

    private static final Logger LOGGER = LogManager.getLogger("cma/bridge-http");
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .registerTypeAdapter(Instant.class,
                    (JsonSerializer<Instant>) (value, type, context) -> new JsonPrimitive(value.toString()))
            .create();
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int WORKER_THREADS = 8;
    private static final int MAX_IDEMPOTENCY_RECORDS = 4096;
    private static final Set<String> ACTION_REQUEST_FIELDS = Set.of(
            "protocolVersion", "requestId", "action", "arguments", "timeoutTicks", "leaseToken", "expectedScreenEpoch"
    );
    private static final Set<String> PLAN_REQUEST_FIELDS = Set.of(
            "protocolVersion", "planId", "plan", "leaseToken"
    );

    private final BridgeSettings settings;
    private final String token;
    private final ActionCatalog catalog;
    private final BridgeActionSchemas schemas;
    private final BridgeEventLog events;
    private final BridgeObservationAccess observations;
    private final BridgeArtifactStore artifacts;
    private final PlanService plans;
    private final BooleanSupplier armed;
    private final java.util.concurrent.atomic.AtomicLong authorizationEpoch = new java.util.concurrent.atomic.AtomicLong();
    private final BooleanSupplier multiplayerConnected;
    private final Runnable armHandler;
    private final Runnable disarmHandler;
    private final Supplier<String> lifecyclePhase;
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Submission> submissions = new LinkedHashMap<>();
    private final FixedWindowRateLimiter rateLimiter;

    private volatile boolean running;
    private volatile int boundPort;
    private volatile ServerSocket serverSocket;
    private volatile ExecutorService workers;
    private volatile Thread acceptThread;
    private volatile ControlGateway gateway;

    public LoopbackHttpTransport(
            BridgeSettings settings,
            String token,
            ActionCatalog catalog,
            BooleanSupplier armed,
            BooleanSupplier multiplayerConnected
    ) {
        this(
                settings,
                token,
                catalog,
                armed,
                multiplayerConnected,
                null,
                null
        );
    }

    public LoopbackHttpTransport(
            BridgeSettings settings,
            String token,
            ActionCatalog catalog,
            BooleanSupplier armed,
            BooleanSupplier multiplayerConnected,
            Runnable armHandler,
            Runnable disarmHandler
    ) {
        this(
                settings,
                token,
                catalog,
                new BridgeActionSchemas(catalog),
                new BridgeEventLog(settings.eventHistoryLimit()),
                null,
                null,
                null,
                armed,
                multiplayerConnected,
                armHandler,
                disarmHandler
        );
    }

    public LoopbackHttpTransport(
            BridgeSettings settings,
            String token,
            ActionCatalog catalog,
            BridgeActionSchemas schemas,
            BridgeEventLog events,
            BridgeObservationAccess observations,
            BridgeArtifactStore artifacts,
            BooleanSupplier armed,
            BooleanSupplier multiplayerConnected
    ) {
        this(settings, token, catalog, schemas, events, observations, artifacts, null,
                armed, multiplayerConnected, null, null);
    }

    public LoopbackHttpTransport(
            BridgeSettings settings,
            String token,
            ActionCatalog catalog,
            BridgeActionSchemas schemas,
            BridgeEventLog events,
            BridgeObservationAccess observations,
            BridgeArtifactStore artifacts,
            PlanService plans,
            BooleanSupplier armed,
            BooleanSupplier multiplayerConnected
    ) {
        this(settings, token, catalog, schemas, events, observations, artifacts, plans,
                armed, multiplayerConnected, null, null);
    }

    public LoopbackHttpTransport(
            BridgeSettings settings,
            String token,
            ActionCatalog catalog,
            BridgeActionSchemas schemas,
            BridgeEventLog events,
            BridgeObservationAccess observations,
            BridgeArtifactStore artifacts,
            PlanService plans,
            BooleanSupplier armed,
            BooleanSupplier multiplayerConnected,
            Runnable armHandler,
            Runnable disarmHandler
    ) {
        this(
                settings,
                token,
                catalog,
                schemas,
                events,
                observations,
                artifacts,
                plans,
                armed,
                multiplayerConnected,
                armHandler,
                disarmHandler,
                () -> ""
        );
    }

    public LoopbackHttpTransport(
            BridgeSettings settings,
            String token,
            ActionCatalog catalog,
            BridgeActionSchemas schemas,
            BridgeEventLog events,
            BridgeObservationAccess observations,
            BridgeArtifactStore artifacts,
            PlanService plans,
            BooleanSupplier armed,
            BooleanSupplier multiplayerConnected,
            Runnable armHandler,
            Runnable disarmHandler,
            Supplier<String> lifecyclePhase
    ) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.token = Objects.requireNonNull(token, "token");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.schemas = Objects.requireNonNull(schemas, "schemas");
        this.events = Objects.requireNonNull(events, "events");
        this.observations = observations;
        this.artifacts = artifacts;
        this.plans = plans;
        this.armed = Objects.requireNonNull(armed, "armed");
        this.multiplayerConnected = Objects.requireNonNull(multiplayerConnected, "multiplayerConnected");
        this.armHandler = armHandler;
        this.disarmHandler = disarmHandler;
        this.lifecyclePhase = lifecyclePhase == null ? () -> "" : lifecyclePhase;
        this.rateLimiter = new FixedWindowRateLimiter(settings.requestsPerMinute());
    }

    @Override
    public String name() {
        return "loopback-http-v1";
    }

    @Override
    public synchronized void start(ControlGateway gateway) throws IOException {
        if (running) {
            return;
        }
        this.gateway = Objects.requireNonNull(gateway, "gateway");

        // ThreadPoolExecutor only grows past its core size once the queue is full, so core must equal max.
        // Otherwise two long-polls (up to maxEventWaitMillis) would queue health, reset and every other request.
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                WORKER_THREADS,
                WORKER_THREADS,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32),
                runnable -> {
                    Thread thread = new Thread(runnable, "cma-bridge-worker");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
        executor.allowCoreThreadTimeOut(true);

        ServerSocket server = new ServerSocket();
        try {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), settings.port()), 32);
        } catch (IOException exception) {
            executor.shutdownNow();
            try {
                server.close();
            } catch (IOException ignored) {
                // Preserve the bind failure.
            }
            throw exception;
        }

        workers = executor;
        serverSocket = server;
        boundPort = server.getLocalPort();
        running = true;
        Thread thread = new Thread(this::acceptLoop, "cma-bridge-accept");
        thread.setDaemon(true);
        acceptThread = thread;
        thread.start();
        LOGGER.info("CMA bridge listening on 127.0.0.1:{}", boundPort);
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    public int boundPort() {
        return boundPort;
    }

    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", PROTOCOL_VERSION);
        result.put("transport", name());
        result.put("running", running);
        result.put("address", running ? "127.0.0.1:" + boundPort : "");
        String phase = lifecyclePhase.get();
        result.put("lifecyclePhase", phase == null || phase.isBlank() ? (running ? "starting" : "stopped") : phase);
        result.put("armed", armed.getAsBoolean());
        result.put("multiplayerConnected", multiplayerConnected.getAsBoolean());
        result.put("allowMultiplayerControl", settings.allowMultiplayerControl());
        result.put("suppressMouseGrab", settings.suppressMouseGrab());
        result.put("queueDepth", gateway == null ? 0 : gateway.queuedCount());
        result.put("maxQueueDepth", settings.maxQueueDepth());
        result.put("maxRequestBytes", settings.maxRequestBytes());
        result.put("requestsPerMinute", settings.requestsPerMinute());
        result.put("maxTimeoutTicks", settings.maxTimeoutTicks());
        result.put("eventHistoryLimit", settings.eventHistoryLimit());
        result.put("maxEventWaitMillis", settings.maxEventWaitMillis());
        result.put("maxArtifactBytes", settings.maxArtifactBytes());
        result.put("oldestEventSequence", events.oldestSequence());
        result.put("latestEventSequence", events.latestSequence());
        result.put("tokenFingerprint", BridgeTokenStore.fingerprint(token));
        // readOnlyActions lives in GET /v1/actions (and ?index=true); status stays small for frequent polling.
        result.put("observationTransferAvailable", observations != null);
        result.put("artifactTransferAvailable", artifacts != null);
        result.put("nativePlanExecutionAvailable", plans != null);
        // the player as of the last client tick, answered without queueing an action (fast while a world loads)
        result.put("player", IncidentTracker.CLIENT.snapshot());
        result.put("latestIncidentSequence", IncidentTracker.CLIENT.latestSequence());
        result.put("recentIncidents", IncidentTracker.CLIENT.recent(5));
        if (gateway != null) {
            result.put("controlSession", gateway.controlSession());
            gateway.active().ifPresent(active -> result.put("active", resultMap(active)));
        }
        return Collections.unmodifiableMap(result);
    }

    public synchronized int cancelOutstanding() {
        authorizationEpoch.incrementAndGet();
        if (gateway == null) {
            return 0;
        }
        if (Boolean.TRUE.equals(gateway.controlSession().get("supported"))) gateway.emergencyReset();
        int cancelled = 0;
        if (plans != null) {
            cancelled += plans.cancelActive();
        }
        synchronized (submissions) {
            for (Submission submission : submissions.values()) {
                Optional<ControlResult> result = gateway.result(submission.cmaRequestId());
                if (result.isPresent()
                        && !isTerminal(result.get().status())
                        && gateway.cancel(submission.cmaRequestId())) {
                    cancelled++;
                }
            }
        }
        return cancelled;
    }

    @Override
    public synchronized void close() {
        running = false;
        ServerSocket server = serverSocket;
        serverSocket = null;
        if (server != null) {
            try {
                server.close();
            } catch (IOException exception) {
                LOGGER.debug("Unable to close CMA bridge server socket", exception);
            }
        }
        for (Socket active : activeSockets) {
            try {
                active.close();
            } catch (IOException exception) {
                LOGGER.debug("Unable to close active CMA bridge client socket", exception);
            }
        }
        activeSockets.clear();
        ExecutorService executor = workers;
        workers = null;
        if (executor != null) {
            executor.shutdownNow();
        }
        Thread thread = acceptThread;
        acceptThread = null;
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(1000L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
        boundPort = 0;
        gateway = null;
    }

    private void acceptLoop() {
        while (running) {
            try {
                ServerSocket server = serverSocket;
                if (server == null) {
                    return;
                }
                Socket socket = server.accept();
                if (!socket.getInetAddress().isLoopbackAddress()) {
                    socket.close();
                    continue;
                }
                socket.setSoTimeout(5000);
                socket.setTcpNoDelay(true);
                ExecutorService executor = workers;
                if (executor == null) {
                    socket.close();
                    continue;
                }
                activeSockets.add(socket);
                if (!running) {
                    activeSockets.remove(socket);
                    socket.close();
                    return;
                }
                try {
                    executor.execute(() -> handle(socket));
                } catch (RuntimeException exception) {
                    activeSockets.remove(socket);
                    socket.close();
                    LOGGER.debug("CMA bridge worker queue rejected a connection", exception);
                }
            } catch (SocketException exception) {
                if (running) {
                    LOGGER.warn("CMA bridge accept loop stopped unexpectedly", exception);
                }
                return;
            } catch (IOException exception) {
                if (running) {
                    LOGGER.warn("CMA bridge failed to accept a connection", exception);
                }
            }
        }
    }

    private void handle(Socket socket) {
        try (socket;
             BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
             BufferedOutputStream output = new BufferedOutputStream(socket.getOutputStream())) {
            HttpResponse response;
            long unreadBodyBytes = 0L;
            try {
                HttpRequest request = readRequest(input);
                authenticate(request);
                if (request.method().equals("POST") && !rateLimiter.tryAcquire()) {
                    throw new HttpFailure(429, "Bridge rate limit exceeded");
                }
                response = route(request);
            } catch (HttpFailure failure) {
                response = error(failure.status(), failure.getMessage(), failure.errorCode(), failure.extraFields());
                unreadBodyBytes = failure.unreadBodyBytes();
            } catch (RuntimeException exception) {
                LOGGER.warn("CMA bridge request failed", exception);
                response = error(500, "Internal bridge error");
            }
            writeResponse(output, response);
            if (unreadBodyBytes > 0L) {
                drainRejectedBody(socket, input, output, unreadBodyBytes);
            }
        } catch (IOException exception) {
            LOGGER.debug("CMA bridge connection closed with an I/O error", exception);
        } finally {
            activeSockets.remove(socket);
        }
    }

    /** At most this much of a rejected request body is read and discarded. */
    private static final long MAX_REJECTED_BODY_DRAIN_BYTES = 8L * 1024L * 1024L;

    /**
     * After an early rejection (413), the client may still be sending the declared body. Closing with unread bytes
     * makes the OS reset the connection, and the client can lose the response it was sent. Half-close our side,
     * then read and discard what the client still sends (bounded in bytes and time) before the socket closes.
     */
    private static void drainRejectedBody(Socket socket, BufferedInputStream input, BufferedOutputStream output, long declared)
            throws IOException {
        output.flush();
        socket.shutdownOutput();
        socket.setSoTimeout(2000);
        long remaining = Math.min(declared, MAX_REJECTED_BODY_DRAIN_BYTES);
        byte[] buffer = new byte[8192];
        try {
            while (remaining > 0L) {
                int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) {
                    break;
                }
                remaining -= read;
            }
        } catch (java.net.SocketTimeoutException timeout) {
            // The client stopped sending; close now.
        }
    }

    private HttpResponse route(HttpRequest request) throws HttpFailure {
        String path = request.path();
        if (request.method().equals("GET") && path.equals("/v1/health")) {
            return json(200, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "status", "ok",
                    "running", running,
                    "serverTime", Instant.now().toString()
            ));
        }
        if (request.method().equals("GET") && path.equals("/v1/status")) {
            return json(200, status());
        }
        if (path.equals("/v1/auth/arm") || path.equals("/v1/auth/disarm")) {
            return authRoute(request);
        }
        if (path.equals("/v1/control") && request.method().equals("GET")) return json(200, gateway.controlSession());
        if (path.startsWith("/v1/control/") && request.method().equals("POST")) return controlRoute(request);
        if (request.method().equals("GET") && path.equals("/v1/actions")) {
            Map<String, String> parameters = queryParameters(request.query(), Set.of("index"));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("protocolVersion", PROTOCOL_VERSION);
            if ("true".equalsIgnoreCase(parameters.getOrDefault("index", "false"))) {
                // Compact discovery: one line per action; fetch /v1/actions/{name} for argument detail.
                result.put("actions", schemas.all().stream().map(schema -> {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("name", schema.name());
                    entry.put("category", schema.category());
                    entry.put("readOnly", schema.readOnly());
                    entry.put("required", schema.arguments().stream()
                            .filter(BridgeActionSchemas.ArgumentSchema::required)
                            .map(BridgeActionSchemas.ArgumentSchema::name).toList());
                    entry.put("summary", schema.summary());
                    return entry;
                }).toList());
                return json(200, result);
            }
            result.put("actions", catalog.actionNames().stream().sorted().toList());
            result.put("readOnlyActions", schemas.readOnlyActions().stream().sorted().toList());
            result.put("schemas", schemas.all());
            return json(200, result);
        }
        if (request.method().equals("GET") && path.startsWith("/v1/actions/")) {
            String actionName = path.substring("/v1/actions/".length()).toLowerCase(Locale.ROOT);
            BridgeActionSchemas.ActionSchema schema = schemas.get(actionName);
            if (schema == null) {
                throw new HttpFailure(
                        404,
                        "Action '" + actionName + "' is not supported by edition '" + EDITION + "'",
                        "unsupported_action",
                        Map.of("action", actionName, "edition", EDITION)
                );
            }
            return json(200, Map.of("protocolVersion", PROTOCOL_VERSION, "schema", schema));
        }
        if (request.method().equals("POST") && path.equals("/v1/actions")) {
            return submit(request.body());
        }
        if (path.equals("/v1/plans") || path.startsWith("/v1/plans/")) {
            return planRoute(request);
        }
        if (request.method().equals("GET") && path.equals("/v1/events")) {
            return events(request.query());
        }
        if (request.method().equals("GET") && path.equals("/v1/observations/latest")) {
            return latestObservation();
        }
        if (request.method().equals("GET") && path.equals("/v1/observations/latest/image")) {
            return latestObservationImage();
        }
        if (request.method().equals("GET") && path.equals("/v1/artifacts")) {
            return artifacts(request.query());
        }
        if (request.method().equals("GET") && path.startsWith("/v1/artifacts/")) {
            return artifact(path.substring("/v1/artifacts/".length()));
        }
        if (request.method().equals("GET") && path.equals("/v1/results")) {
            int limit = integerQuery(request.query(), "limit", 64, 1, 256);
            List<Map<String, Object>> results = gateway.recentResults(limit).stream()
                    .map(LoopbackHttpTransport::resultMap)
                    .toList();
            return json(200, Map.of("protocolVersion", PROTOCOL_VERSION, "results", results));
        }
        if (request.method().equals("POST") && path.equals("/v1/reset")) {
            int cancelled = cancelOutstanding() + gateway.emergencyReset();
            events.publish("control.reset", Map.of("cancelled", cancelled));
            return json(202, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "accepted", true,
                    "completed", false,
                    "cancelled", cancelled,
                    "message", "Emergency cancellation requested; client-thread cleanup is pending"
            ));
        }
        if (path.startsWith("/v1/requests/")) {
            return requestRoute(request);
        }
        throw new HttpFailure(404, "Unknown bridge endpoint");
    }

    private HttpResponse authRoute(HttpRequest request) throws HttpFailure {
        if (!request.method().equals("POST")) {
            throw new HttpFailure(405, "Bridge auth endpoints require POST");
        }
        boolean arming = request.path().equals("/v1/auth/arm");
        Runnable handler = arming ? armHandler : disarmHandler;
        if (handler == null) {
            throw new HttpFailure(503, "Bridge arming over HTTP is unavailable");
        }
        try {
            handler.run();
        } catch (IllegalStateException exception) {
            if (arming && multiplayerConnected.getAsBoolean() && !settings.allowMultiplayerControl()) {
                throw new HttpFailure(403, exception.getMessage());
            }
            if (!running) {
                throw new HttpFailure(503, exception.getMessage());
            }
            throw new HttpFailure(409, exception.getMessage());
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("protocolVersion", PROTOCOL_VERSION);
        response.put("armed", armed.getAsBoolean());
        response.put("allowMultiplayerControl", settings.allowMultiplayerControl());
        response.put("message", arming ? "Bridge armed" : "Bridge disarmed");
        return json(200, response);
    }

    private HttpResponse planRoute(HttpRequest request) throws HttpFailure {
        if (plans == null) {
            throw new HttpFailure(503, "Native plan execution is unavailable");
        }
        if (request.path().equals("/v1/plans")) {
            if (request.method().equals("POST")) {
                return submitPlan(request.body());
            }
            if (request.method().equals("GET")) {
                Map<String, String> parameters = queryParameters(request.query(), Set.of("limit"));
                int limit = integerParameter(parameters, "limit", 32, 1, 256);
                return json(200, Map.of(
                        "protocolVersion", PROTOCOL_VERSION,
                        "plans", plans.recent(limit),
                        "capabilities", plans.capabilities()
                ));
            }
            throw new HttpFailure(405, "Plan collection requires GET or POST");
        }

        String relative = request.path().substring("/v1/plans/".length());
        boolean eventsRoute = relative.endsWith("/events");
        boolean cancelRoute = relative.endsWith("/cancel");
        String idText = eventsRoute
                ? relative.substring(0, relative.length() - "/events".length())
                : cancelRoute ? relative.substring(0, relative.length() - "/cancel".length()) : relative;
        UUID planId;
        try {
            planId = UUID.fromString(idText);
        } catch (IllegalArgumentException exception) {
            throw new HttpFailure(400, "Invalid plan UUID");
        }

        if (eventsRoute) {
            if (!request.method().equals("GET")) {
                throw new HttpFailure(405, "Plan events require GET");
            }
            Map<String, String> parameters = queryParameters(request.query(), Set.of("after", "limit", "waitMillis"));
            long after = longParameter(parameters, "after", 0L, 0L, Long.MAX_VALUE);
            int limit = integerParameter(parameters, "limit", 64, 1, 512);
            int waitMillis = integerParameter(parameters, "waitMillis", 0, 0, settings.maxEventWaitMillis());
            PlanEventLog.EventBatch batch = plans.events(planId, after, limit, waitMillis)
                    .orElseThrow(() -> new HttpFailure(404, "Unknown planId"));
            return json(200, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "planId", planId.toString(),
                    "oldestSequence", batch.oldestSequence(),
                    "latestSequence", batch.latestSequence(),
                    "truncated", batch.truncated(),
                    "events", batch.events()
            ));
        }
        if (cancelRoute) {
            if (!request.method().equals("POST")) {
                throw new HttpFailure(405, "Plan cancellation requires POST");
            }
            boolean accepted = plans.cancel(planId);
            return json(200, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "planId", planId.toString(),
                    "cancellationAccepted", accepted
            ));
        }
        if (!request.method().equals("GET")) {
            throw new HttpFailure(405, "Plan lookup requires GET");
        }
        Map<String, String> parameters = queryParameters(request.query(), Set.of("waitMillis"));
        int waitMillis = integerParameter(parameters, "waitMillis", 0, 0, settings.maxEventWaitMillis());
        PlanService.Snapshot snapshot = plans.awaitSnapshot(planId, waitMillis)
                .orElseThrow(() -> new HttpFailure(404, "Unknown planId"));
        return json(200, Map.of("protocolVersion", PROTOCOL_VERSION, "plan", snapshot));
    }

    private HttpResponse controlRoute(HttpRequest request) throws HttpFailure {
        JsonObject body = parseObject(request.body());
        String operation = request.path().substring("/v1/control/".length());
        rejectUnknownFields(body, operation.equals("claim") ? Set.of("protocolVersion", "ownerId", "requestId")
                : Set.of("protocolVersion", "leaseToken"));
        if (requiredInt(body, "protocolVersion") != PROTOCOL_VERSION) throw new HttpFailure(400, "Unsupported protocolVersion");
        if (!operation.equals("release") && !mutationAuthorized(authorizationEpoch.get())) throw new HttpFailure(423, "Bridge mutation authorization is unavailable");
        try {
            return switch (operation) {
                case "claim" -> json(200, gateway.claimControl(requiredUuid(body, "ownerId").toString(), requiredUuid(body, "requestId").toString()));
                case "renew" -> json(200, gateway.renewControl(requiredString(body, "leaseToken")));
                case "release" -> json(202, gateway.releaseControl(requiredString(body, "leaseToken")));
                default -> throw new HttpFailure(404, "Unknown control operation");
            };
        } catch (IllegalStateException | UnsupportedOperationException exception) {
            throw new HttpFailure(409, exception.getMessage());
        }
    }

    private void validateBackgroundAction(String action, JsonObject arguments, String leaseToken) throws HttpFailure {
        if (leaseToken == null || schemas.readOnlyActions().contains(action)) return;
        try { com.hoyin1600p.cma.control.BackgroundCapabilities.validate(action, arguments); }
        catch (IllegalArgumentException exception) { throw new HttpFailure(400, exception.getMessage()); }
    }

    private boolean mutationAuthorized(long epoch) {
        return authorizationEpoch.get() == epoch && running && armed.getAsBoolean()
                && gateway != null && !gateway.resetPending()
                && (!multiplayerConnected.getAsBoolean() || settings.allowMultiplayerControl());
    }

    private HttpResponse submitPlan(String body) throws HttpFailure {
        long epoch = authorizationEpoch.get();
        if (gateway.resetPending()) throw new HttpFailure(409, "Client reset cleanup is pending");
        JsonObject request = parseObject(body);
        rejectUnknownFields(request, PLAN_REQUEST_FIELDS);
        int version = requiredInt(request, "protocolVersion");
        if (version != PROTOCOL_VERSION) {
            throw new HttpFailure(400, "Unsupported protocolVersion: " + version);
        }
        if (!armed.getAsBoolean()) {
            throw new HttpFailure(423, "Bridge is disarmed; arm it with POST /v1/auth/arm or /cma bridge arm");
        }
        if (multiplayerConnected.getAsBoolean() && !settings.allowMultiplayerControl()) {
            throw new HttpFailure(403, "Bridge multiplayer control is disabled by configuration");
        }
        UUID planId = requiredUuid(request, "planId");
        String leaseToken = request.has("leaseToken") ? requiredString(request, "leaseToken") : null;
        if (!gateway.controlLeaseValid(leaseToken)) throw new HttpFailure(409, "Exclusive controller lease is missing, expired or revoked");
        JsonObject planObject = request.has("plan")
                ? requireObject(request.get("plan"), "plan") : new JsonObject();
        try {
            PlanDefinition definition = PlanDefinition.parse(planObject);
            for (PlanDefinition.Step step : definition.steps()) validateBackgroundAction(step.action(), step.arguments(), leaseToken);
            for (PlanDefinition.Step step : definition.cleanup()) validateBackgroundAction(step.action(), step.arguments(), leaseToken);
            PlanService.Submission submission = plans.submit(planId, definition, GSON.toJson(planObject),
                    () -> mutationAuthorized(epoch) && gateway.controlLeaseValid(leaseToken), leaseToken);
            return json(202, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "accepted", true,
                    "idempotentReplay", submission.idempotentReplay(),
                    "plan", submission.snapshot()
            ));
        } catch (PlanService.PlanConflictException | PlanService.PlanBusyException exception) {
            throw new HttpFailure(409, exception.getMessage());
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new HttpFailure(400, exception.getMessage());
        } catch (UnsupportedOperationException | ClassCastException | net.minecraft.ResourceLocationException exception) {
            throw new HttpFailure(400, invalidArgumentsMessage("plan", exception));
        }
    }

    static String invalidArgumentsMessage(String subject, RuntimeException exception) {
        String detail = exception.getMessage() == null || exception.getMessage().isBlank()
                ? exception.getClass().getSimpleName() : exception.getMessage();
        if (exception instanceof IllegalArgumentException || exception instanceof IllegalStateException) {
            return detail;
        }
        return "Invalid arguments for " + subject + " (" + exception.getClass().getSimpleName() + "): " + detail;
    }

    private HttpResponse events(String query) throws HttpFailure {
        Map<String, String> parameters = queryParameters(query, Set.of("after", "limit", "waitMillis"));
        long after = longParameter(parameters, "after", 0L, 0L, Long.MAX_VALUE);
        int limit = integerParameter(parameters, "limit", 64, 1, 512);
        int waitMillis = integerParameter(
                parameters,
                "waitMillis",
                0,
                0,
                settings.maxEventWaitMillis()
        );
        BridgeEventLog.EventBatch batch = events.awaitAfter(after, limit, waitMillis);
        return json(200, Map.of(
                "protocolVersion", PROTOCOL_VERSION,
                "oldestSequence", batch.oldestSequence(),
                "latestSequence", batch.latestSequence(),
                "truncated", batch.truncated(),
                "events", batch.events()
        ));
    }

    private HttpResponse latestObservation() throws HttpFailure {
        if (observations == null) {
            throw new HttpFailure(503, "Observation transfer is unavailable");
        }
        return observations.latest()
                .map(snapshot -> json(200, Map.of(
                        "protocolVersion", PROTOCOL_VERSION,
                        "observation", snapshot
                )))
                .orElseThrow(() -> new HttpFailure(404, "No completed observation is available"));
    }

    private HttpResponse latestObservationImage() throws HttpFailure {
        if (observations == null) {
            throw new HttpFailure(503, "Observation transfer is unavailable");
        }
        try {
            BridgeObservationAccess.ObservationImage image = observations.readLatestImage()
                    .orElseThrow(() -> new HttpFailure(404, "No completed observation image is available"));
            return binary(
                    200,
                    "image/jpeg",
                    image.bytes(),
                    Map.of(
                            "ETag", "\"" + image.sha256() + "\"",
                            "X-CMA-Frame-ID", Long.toString(image.frameId()),
                            "X-CMA-Image-SHA256", image.sha256()
                    )
            );
        } catch (BridgeArtifactStore.ArtifactTooLargeException exception) {
            throw new HttpFailure(413, exception.getMessage());
        } catch (IOException exception) {
            throw new HttpFailure(500, "Unable to read the latest observation image");
        }
    }

    private HttpResponse artifacts(String query) throws HttpFailure {
        if (artifacts == null) {
            throw new HttpFailure(503, "Artifact transfer is unavailable");
        }
        Map<String, String> parameters = queryParameters(query, Set.of("category", "limit"));
        String category = parameters.getOrDefault("category", "");
        if (category.isBlank()) {
            return json(200, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "categories", artifacts.categories()
            ));
        }
        int limit = integerParameter(parameters, "limit", 128, 1, 512);
        try {
            return json(200, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "category", category,
                    "artifacts", artifacts.list(category, limit)
            ));
        } catch (IllegalArgumentException exception) {
            throw new HttpFailure(400, exception.getMessage());
        } catch (IOException exception) {
            throw new HttpFailure(500, "Unable to list approved artifacts");
        }
    }

    private HttpResponse artifact(String id) throws HttpFailure {
        if (artifacts == null) {
            throw new HttpFailure(503, "Artifact transfer is unavailable");
        }
        try {
            BridgeArtifactStore.ArtifactContent content = artifacts.read(id)
                    .orElseThrow(() -> new HttpFailure(404, "Unknown or unavailable artifact ID"));
            return binary(
                    200,
                    content.metadata().contentType(),
                    content.bytes(),
                    Map.of(
                            "X-CMA-Artifact-ID", content.metadata().id(),
                            "X-CMA-Artifact-Category", content.metadata().category()
                    )
            );
        } catch (BridgeArtifactStore.ArtifactTooLargeException exception) {
            throw new HttpFailure(413, exception.getMessage());
        } catch (IllegalArgumentException exception) {
            throw new HttpFailure(400, exception.getMessage());
        } catch (IOException exception) {
            throw new HttpFailure(500, "Unable to read approved artifact");
        }
    }

    private HttpResponse submit(String body) throws HttpFailure {
        long epoch = authorizationEpoch.get();
        JsonObject request = parseObject(body);
        rejectUnknownFields(request, ACTION_REQUEST_FIELDS);
        int version = requiredInt(request, "protocolVersion");
        if (version != PROTOCOL_VERSION) {
            throw new HttpFailure(400, "Unsupported protocolVersion: " + version);
        }
        UUID requestId = requiredUuid(request, "requestId");
        String actionName = requiredString(request, "action").toLowerCase(Locale.ROOT);
        if (schemas.get(actionName) == null) {
            throw new HttpFailure(
                    400,
                    "Action '" + actionName + "' is not supported by edition '" + EDITION + "'",
                    "unsupported_action",
                    Map.of("action", actionName, "edition", EDITION)
            );
        }
        JsonObject arguments = request.has("arguments")
                ? requireObject(request.get("arguments"), "arguments")
                : new JsonObject();
        int timeoutTicks = request.has("timeoutTicks")
                ? requiredInt(request, "timeoutTicks")
                : settings.maxTimeoutTicks();
        if (timeoutTicks < 1 || timeoutTicks > settings.maxTimeoutTicks()) {
            throw new HttpFailure(400, "timeoutTicks must be between 1 and " + settings.maxTimeoutTicks());
        }

        boolean readOnly = schemas.readOnlyActions().contains(actionName);
        String leaseToken = request.has("leaseToken") ? requiredString(request, "leaseToken") : null;
        if (!readOnly && !gateway.controlLeaseValid(leaseToken)) throw new HttpFailure(409, "Exclusive controller lease is missing, expired or revoked");
        validateBackgroundAction(actionName, arguments, leaseToken);
        Long screenEpoch = request.has("expectedScreenEpoch") ? (long) requiredInt(request,"expectedScreenEpoch") : null;
        if(leaseToken!=null && actionName.startsWith("ui.") && screenEpoch==null) throw new HttpFailure(400,"Background GUI actions require expectedScreenEpoch");
        if (!readOnly && gateway.resetPending()) throw new HttpFailure(409, "Client reset cleanup is pending");
        if (!readOnly && !armed.getAsBoolean()) {
            throw new HttpFailure(423, "Bridge is disarmed; arm it with POST /v1/auth/arm or /cma bridge arm");
        }
        if (!readOnly && multiplayerConnected.getAsBoolean() && !settings.allowMultiplayerControl()) {
            throw new HttpFailure(403, "Bridge multiplayer control is disabled by configuration");
        }

        String signature = actionName + '\n' + GSON.toJson(arguments) + '\n' + timeoutTicks + '\n' + screenEpoch;
        synchronized (submissions) {
            Submission existing = submissions.get(requestId);
            if (existing != null) {
                if (!existing.signature().equals(signature)) {
                    throw new HttpFailure(409, "requestId was already used with different content");
                }
                return submissionResponse(existing, true);
            }
            if (gateway.queuedCount() >= settings.maxQueueDepth()) {
                throw new HttpFailure(429, "CMA action queue is at the bridge limit");
            }

            ControlAction action;
            try {
                action = catalog.create(actionName, arguments);
            } catch (RuntimeException exception) {
                // Argument construction is validation: malformed IDs (ResourceLocationException) or wrongly
                // typed JSON values (UnsupportedOperationException, ClassCastException) are caller errors.
                throw new HttpFailure(400, invalidArgumentsMessage(actionName, exception));
            }
            if (!readOnly) action = new AuthorizedControlAction(action, () -> mutationAuthorized(epoch) && gateway.controlLeaseValid(leaseToken));
            if(screenEpoch!=null) action=new com.hoyin1600p.cma.control.TargetEpochAction(action,screenEpoch);
            UUID cmaRequestId;
            try { cmaRequestId = gateway.submitOwned("bridge:" + requestId, new TimedControlAction(action, timeoutTicks), leaseToken, readOnly); }
            catch (IllegalStateException exception) { throw new HttpFailure(409, exception.getMessage()); }
            Submission submission = new Submission(
                    requestId,
                    cmaRequestId,
                    actionName,
                    signature,
                    timeoutTicks,
                    Instant.now()
            );
            submissions.put(requestId, submission);
            trimSubmissions();
            events.publish("control.accepted", Map.of(
                    "requestId", requestId.toString(),
                    "cmaRequestId", cmaRequestId.toString(),
                    "action", actionName,
                    "timeoutTicks", timeoutTicks,
                    "readOnly", readOnly
            ));
            return submissionResponse(submission, false);
        }
    }

    private HttpResponse requestRoute(HttpRequest request) throws HttpFailure {
        String relative = request.path().substring("/v1/requests/".length());
        boolean cancel = relative.endsWith("/cancel");
        String idText = cancel ? relative.substring(0, relative.length() - "/cancel".length()) : relative;
        UUID requestId;
        try {
            requestId = UUID.fromString(idText);
        } catch (IllegalArgumentException exception) {
            throw new HttpFailure(400, "Invalid request UUID");
        }
        Submission submission;
        synchronized (submissions) {
            submission = submissions.get(requestId);
        }
        if (submission == null) {
            throw new HttpFailure(404, "Unknown bridge requestId");
        }

        if (cancel) {
            if (!request.method().equals("POST")) {
                throw new HttpFailure(405, "Cancellation requires POST");
            }
            boolean accepted = gateway.cancel(submission.cmaRequestId());
            events.publish("control.cancel_requested", Map.of(
                    "requestId", requestId.toString(),
                    "cmaRequestId", submission.cmaRequestId().toString(),
                    "accepted", accepted
            ));
            return json(200, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "requestId", requestId.toString(),
                    "cmaRequestId", submission.cmaRequestId().toString(),
                    "cancellationAccepted", accepted
            ));
        }
        if (!request.method().equals("GET")) {
            throw new HttpFailure(405, "Request lookup requires GET");
        }
        Map<String, String> parameters = queryParameters(request.query(), Set.of("waitMillis"));
        int waitMillis = integerParameter(
                parameters, "waitMillis", 0, 0, settings.maxEventWaitMillis());
        Optional<ControlResult> result = awaitResult(submission.cmaRequestId(), waitMillis);
        if (result.isEmpty()) {
            throw new HttpFailure(410, "CMA result was evicted from retained history");
        }
        Map<String, Object> response = submissionMap(submission, false);
        Map<String, Object> resultValue = resultMap(result.get());
        if (isTerminal(result.get().status())) {
            // what happened to the player up to this action's end and not yet reported (falls, deaths, screens)
            resultValue.put("incidents", IncidentTracker.CLIENT.takeUnreported(
                    result.get().finishedAt() == null ? Instant.now() : result.get().finishedAt()));
        }
        response.put("result", resultValue);
        return json(200, response);
    }

    private Optional<ControlResult> awaitResult(UUID cmaRequestId, int waitMillis) throws HttpFailure {
        Optional<ControlResult> result = gateway.result(cmaRequestId);
        if (waitMillis <= 0 || result.isEmpty() || isTerminal(result.get().status())) {
            return result;
        }
        long deadline = System.nanoTime() + waitMillis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            try {
                Thread.sleep(Math.min(25L, Math.max(1L, waitMillis)));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new HttpFailure(503, "Request wait was interrupted");
            }
            result = gateway.result(cmaRequestId);
            if (result.isEmpty() || isTerminal(result.get().status())) {
                return result;
            }
        }
        return result;
    }

    private HttpResponse submissionResponse(Submission submission, boolean replay) {
        return json(202, submissionMap(submission, replay));
    }

    private static Map<String, Object> submissionMap(Submission submission, boolean replay) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("protocolVersion", PROTOCOL_VERSION);
        response.put("requestId", submission.requestId().toString());
        response.put("cmaRequestId", submission.cmaRequestId().toString());
        response.put("action", submission.action());
        response.put("timeoutTicks", submission.timeoutTicks());
        response.put("submittedAt", submission.submittedAt().toString());
        response.put("accepted", true);
        response.put("idempotentReplay", replay);
        return response;
    }

    private static Map<String, Object> resultMap(ControlResult result) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("id", result.id().toString());
        value.put("source", result.source());
        value.put("actionType", result.actionType());
        value.put("description", result.description());
        value.put("status", result.status().name());
        value.put("submittedAt", instant(result.submittedAt()));
        value.put("startedAt", instant(result.startedAt()));
        value.put("finishedAt", instant(result.finishedAt()));
        value.put("message", result.message());
        value.put("data", result.data());
        return value;
    }

    private void authenticate(HttpRequest request) throws HttpFailure {
        String value = request.headers().getOrDefault("authorization", "");
        String prefix = "Bearer ";
        if (!value.startsWith(prefix)) {
            throw new HttpFailure(401, "Missing bearer token");
        }
        byte[] expected = token.getBytes(StandardCharsets.UTF_8);
        byte[] actual = value.substring(prefix.length()).getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, actual)) {
            throw new HttpFailure(401, "Invalid bearer token");
        }
    }

    private HttpRequest readRequest(InputStream input) throws IOException, HttpFailure {
        int[] consumed = {0};
        String requestLine = readLine(input, consumed);
        if (requestLine == null || requestLine.isBlank()) {
            throw new HttpFailure(400, "Missing HTTP request line");
        }
        String[] parts = requestLine.split(" ");
        if (parts.length != 3 || (!parts[2].equals("HTTP/1.1") && !parts[2].equals("HTTP/1.0"))) {
            throw new HttpFailure(400, "Malformed HTTP request line");
        }
        String method = parts[0].toUpperCase(Locale.ROOT);
        if (!method.equals("GET") && !method.equals("POST")) {
            throw new HttpFailure(405, "Only GET and POST are supported");
        }
        String target = parts[1];
        if (!target.startsWith("/") || target.length() > 2048) {
            throw new HttpFailure(400, "Invalid HTTP request target");
        }

        Map<String, String> headers = new LinkedHashMap<>();
        while (true) {
            String line = readLine(input, consumed);
            if (line == null) {
                throw new HttpFailure(400, "Unexpected end of HTTP headers");
            }
            if (line.isEmpty()) {
                break;
            }
            int separator = line.indexOf(':');
            if (separator <= 0) {
                throw new HttpFailure(400, "Malformed HTTP header");
            }
            String name = line.substring(0, separator).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(separator + 1).trim();
            if (headers.putIfAbsent(name, value) != null) {
                throw new HttpFailure(400, "Duplicate HTTP header: " + name);
            }
        }
        if (headers.containsKey("transfer-encoding")) {
            throw new HttpFailure(400, "Transfer-Encoding is not supported");
        }
        if (headers.containsKey("expect")) {
            throw new HttpFailure(417, "Expect is not supported");
        }

        int contentLength = 0;
        String contentLengthValue = headers.get("content-length");
        if (contentLengthValue != null) {
            try {
                contentLength = Integer.parseInt(contentLengthValue);
            } catch (NumberFormatException exception) {
                throw new HttpFailure(400, "Invalid Content-Length");
            }
        }
        if (contentLength < 0 || contentLength > settings.maxRequestBytes()) {
            throw new HttpFailure(413, "HTTP request body exceeds the configured limit", contentLength);
        }
        byte[] body = input.readNBytes(contentLength);
        if (body.length != contentLength) {
            throw new HttpFailure(400, "Unexpected end of HTTP request body");
        }
        String decodedBody;
        try {
            decodedBody = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(body))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new HttpFailure(400, "HTTP request body is not valid UTF-8");
        }

        int queryIndex = target.indexOf('?');
        String path = queryIndex >= 0 ? target.substring(0, queryIndex) : target;
        String query = queryIndex >= 0 ? target.substring(queryIndex + 1) : "";
        return new HttpRequest(method, path, query, Collections.unmodifiableMap(headers), decodedBody);
    }

    private static String readLine(InputStream input, int[] consumed) throws IOException, HttpFailure {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean carriageReturn = false;
        while (true) {
            int value = input.read();
            if (value < 0) {
                return bytes.size() == 0 && !carriageReturn ? null : decodeAscii(bytes);
            }
            consumed[0]++;
            if (consumed[0] > MAX_HEADER_BYTES) {
                throw new HttpFailure(431, "HTTP headers exceed the bridge limit");
            }
            if (carriageReturn) {
                if (value == '\n') {
                    return decodeAscii(bytes);
                }
                bytes.write('\r');
                carriageReturn = false;
            }
            if (value == '\r') {
                carriageReturn = true;
            } else if (value == '\n') {
                throw new HttpFailure(400, "HTTP lines must use CRLF");
            } else {
                bytes.write(value);
            }
        }
    }

    private static String decodeAscii(ByteArrayOutputStream bytes) throws HttpFailure {
        byte[] value = bytes.toByteArray();
        for (byte item : value) {
            if ((item & 0x80) != 0) {
                throw new HttpFailure(400, "HTTP headers must be ASCII");
            }
        }
        return new String(value, StandardCharsets.US_ASCII);
    }

    private static void writeResponse(BufferedOutputStream output, HttpResponse response) throws IOException {
        byte[] body = response.body();
        String headers = "HTTP/1.1 " + response.status() + " " + reason(response.status()) + "\r\n"
                + "Content-Type: " + response.contentType() + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n"
                + "Cache-Control: no-store\r\n"
                + "X-Content-Type-Options: nosniff\r\n";
        StringBuilder headerBuilder = new StringBuilder(headers);
        response.headers().forEach((name, value) ->
                headerBuilder.append(name).append(": ").append(value).append("\r\n")
        );
        headerBuilder.append("\r\n");
        output.write(headerBuilder.toString().getBytes(StandardCharsets.US_ASCII));
        output.write(body);
        output.flush();
    }

    private static String reason(int status) {
        return switch (status) {
            case 200 -> "OK";
            case 202 -> "Accepted";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 409 -> "Conflict";
            case 410 -> "Gone";
            case 413 -> "Payload Too Large";
            case 417 -> "Expectation Failed";
            case 423 -> "Locked";
            case 429 -> "Too Many Requests";
            case 431 -> "Request Header Fields Too Large";
            case 503 -> "Service Unavailable";
            default -> "Internal Server Error";
        };
    }

    private static HttpResponse json(int status, Object value) {
        return binary(
                status,
                "application/json; charset=utf-8",
                GSON.toJson(value).getBytes(StandardCharsets.UTF_8),
                Map.of()
        );
    }

    private static HttpResponse binary(
            int status,
            String contentType,
            byte[] body,
            Map<String, String> headers
    ) {
        return new HttpResponse(
                status,
                contentType,
                body.clone(),
                Collections.unmodifiableMap(new LinkedHashMap<>(headers))
        );
    }

    private static HttpResponse error(int status, String message) {
        return error(status, message, null, Map.of());
    }

    private static HttpResponse error(int status, String message, String errorCode, Map<String, Object> extraFields) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("protocolVersion", PROTOCOL_VERSION);
        value.put("error", reason(status));
        if (errorCode != null && !errorCode.isBlank()) {
            value.put("errorCode", errorCode);
        }
        value.put("message", message == null ? "" : message);
        value.put("status", status);
        if (extraFields != null) {
            extraFields.forEach(value::putIfAbsent);
        }
        return json(status, value);
    }

    private static JsonObject parseObject(String body) throws HttpFailure {
        try {
            JsonElement value = JsonParser.parseString(body);
            return requireObject(value, "request body");
        } catch (RuntimeException exception) {
            throw new HttpFailure(400, "Request body must be one valid JSON object");
        }
    }

    private static JsonObject requireObject(JsonElement value, String name) throws HttpFailure {
        if (value == null || !value.isJsonObject()) {
            throw new HttpFailure(400, name + " must be a JSON object");
        }
        return value.getAsJsonObject();
    }

    private static void rejectUnknownFields(JsonObject object, Set<String> accepted) throws HttpFailure {
        Set<String> unknown = new LinkedHashSet<>(object.keySet());
        unknown.removeAll(accepted);
        if (!unknown.isEmpty()) {
            throw new HttpFailure(400, "Unknown request fields: " + unknown);
        }
    }

    private static int requiredInt(JsonObject object, String name) throws HttpFailure {
        try {
            if (!object.has(name) || !object.get(name).isJsonPrimitive()) {
                throw new IllegalArgumentException();
            }
            return object.get(name).getAsInt();
        } catch (RuntimeException exception) {
            throw new HttpFailure(400, "Missing or invalid integer field: " + name);
        }
    }

    private static String requiredString(JsonObject object, String name) throws HttpFailure {
        try {
            if (!object.has(name) || !object.get(name).isJsonPrimitive()) {
                throw new IllegalArgumentException();
            }
            String value = object.get(name).getAsString();
            if (value.isBlank() || value.length() > 128) {
                throw new IllegalArgumentException();
            }
            return value;
        } catch (RuntimeException exception) {
            throw new HttpFailure(400, "Missing or invalid string field: " + name);
        }
    }

    private static UUID requiredUuid(JsonObject object, String name) throws HttpFailure {
        try {
            return UUID.fromString(requiredString(object, name));
        } catch (IllegalArgumentException exception) {
            throw new HttpFailure(400, "Missing or invalid UUID field: " + name);
        }
    }

    private static Map<String, String> queryParameters(String query, Set<String> accepted) throws HttpFailure {
        Map<String, String> result = new LinkedHashMap<>();
        if (query == null || query.isBlank()) {
            return result;
        }
        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2);
            String key = decodeQueryComponent(parts[0]);
            if (!accepted.contains(key)) {
                throw new HttpFailure(400, "Unknown query parameter: " + key);
            }
            if (parts.length != 2) {
                throw new HttpFailure(400, "Missing query value: " + key);
            }
            String previous = result.putIfAbsent(key, decodeQueryComponent(parts[1]));
            if (previous != null) {
                throw new HttpFailure(400, "Duplicate query parameter: " + key);
            }
        }
        return result;
    }

    private static int integerParameter(
            Map<String, String> parameters,
            String name,
            int fallback,
            int minimum,
            int maximum
    ) throws HttpFailure {
        String value = parameters.get(name);
        if (value == null) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < minimum || parsed > maximum) {
                throw new NumberFormatException();
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw new HttpFailure(400, name + " must be between " + minimum + " and " + maximum);
        }
    }

    private static long longParameter(
            Map<String, String> parameters,
            String name,
            long fallback,
            long minimum,
            long maximum
    ) throws HttpFailure {
        String value = parameters.get(name);
        if (value == null) {
            return fallback;
        }
        try {
            long parsed = Long.parseLong(value);
            if (parsed < minimum || parsed > maximum) {
                throw new NumberFormatException();
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw new HttpFailure(400, name + " must be between " + minimum + " and " + maximum);
        }
    }

    private static int integerQuery(String query, String name, int fallback, int minimum, int maximum)
            throws HttpFailure {
        if (query == null || query.isBlank()) {
            return fallback;
        }
        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2);
            String key = decodeQueryComponent(parts[0]);
            if (!key.equals(name)) {
                throw new HttpFailure(400, "Unknown query parameter: " + key);
            }
            if (parts.length != 2) {
                throw new HttpFailure(400, "Missing query value: " + name);
            }
            try {
                int value = Integer.parseInt(decodeQueryComponent(parts[1]));
                if (value < minimum || value > maximum) {
                    throw new NumberFormatException();
                }
                return value;
            } catch (NumberFormatException exception) {
                throw new HttpFailure(400, name + " must be between " + minimum + " and " + maximum);
            }
        }
        return fallback;
    }

    private static String decodeQueryComponent(String value) throws HttpFailure {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            throw new HttpFailure(400, "Malformed query encoding");
        }
    }

    private void trimSubmissions() {
        while (submissions.size() > MAX_IDEMPOTENCY_RECORDS) {
            UUID removable = submissions.entrySet().stream()
                    .filter(entry -> gateway.result(entry.getValue().cmaRequestId())
                            .map(result -> isTerminal(result.status()))
                            .orElse(true))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElse(null);
            if (removable == null) {
                return;
            }
            submissions.remove(removable);
        }
    }

    private static String instant(Instant value) {
        return value == null ? "" : value.toString();
    }

    private static boolean isTerminal(ActionStatus status) {
        return status != ActionStatus.QUEUED && status != ActionStatus.RUNNING;
    }

    private record Submission(
            UUID requestId,
            UUID cmaRequestId,
            String action,
            String signature,
            int timeoutTicks,
            Instant submittedAt
    ) {
    }

    private record HttpRequest(
            String method,
            String path,
            String query,
            Map<String, String> headers,
            String body
    ) {
    }

    private record HttpResponse(
            int status,
            String contentType,
            byte[] body,
            Map<String, String> headers
    ) {
        private HttpResponse {
            body = body.clone();
        }

        @Override
        public byte[] body() {
            return body.clone();
        }
    }

    private static final class HttpFailure extends Exception {
        private final int status;
        private final String errorCode;
        private final Map<String, Object> extraFields;
        private final long unreadBodyBytes;

        private HttpFailure(int status, String message) {
            this(status, message, null, Map.of(), 0L);
        }

        private HttpFailure(int status, String message, long unreadBodyBytes) {
            this(status, message, null, Map.of(), unreadBodyBytes);
        }

        private HttpFailure(int status, String message, String errorCode, Map<String, Object> extraFields) {
            this(status, message, errorCode, extraFields, 0L);
        }

        private HttpFailure(int status, String message, String errorCode, Map<String, Object> extraFields, long unreadBodyBytes) {
            super(message);
            this.status = status;
            this.errorCode = errorCode;
            this.extraFields = extraFields == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(extraFields));
            this.unreadBodyBytes = unreadBodyBytes;
        }

        private int status() {
            return status;
        }

        private String errorCode() {
            return errorCode;
        }

        private Map<String, Object> extraFields() {
            return extraFields;
        }

        private long unreadBodyBytes() {
            return unreadBodyBytes;
        }
    }

    private static final class FixedWindowRateLimiter {
        private final int limit;
        private long window = -1L;
        private int requests;

        private FixedWindowRateLimiter(int limit) {
            this.limit = limit;
        }

        private synchronized boolean tryAcquire() {
            long current = System.currentTimeMillis() / 60_000L;
            if (current != window) {
                window = current;
                requests = 0;
            }
            if (requests >= limit) {
                return false;
            }
            requests++;
            return true;
        }
    }
}

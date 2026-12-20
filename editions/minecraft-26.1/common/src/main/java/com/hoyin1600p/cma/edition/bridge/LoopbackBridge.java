package com.hoyin1600p.cma.edition.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import com.hoyin1600p.cma.api.ActionStatus;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.actions.ActionSchema;
import com.hoyin1600p.cma.edition.actions.ArgumentSchema;
import com.hoyin1600p.cma.edition.control.BridgeGateway;
import com.hoyin1600p.cma.edition.control.EditionAction;
import com.hoyin1600p.cma.edition.plan.PlanService;
import com.hoyin1600p.cma.state.IncidentTracker;
import com.hoyin1600p.cma.transport.BridgeArtifactStore;
import com.hoyin1600p.cma.transport.BridgeEventLog;
import com.hoyin1600p.cma.transport.BridgeSettings;
import com.hoyin1600p.cma.transport.BridgeTokenStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Protocol v1 authenticated HTTP/1.1 bridge on IPv4 loopback, wire-compatible with the Forge edition's
 * LoopbackHttpTransport for health, status, actions, requests, results, reset, events and artifacts.
 * Native plans use the same queue and mutation gates as individual actions.
 */
public final class LoopbackBridge implements AutoCloseable {
    public static final int PROTOCOL_VERSION = 1;

    private static final Logger LOGGER = LoggerFactory.getLogger("cma/bridge-http");
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .registerTypeAdapter(Instant.class,
                    (JsonSerializer<Instant>) (value, type, context) -> new JsonPrimitive(value.toString()))
            .create();
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int WORKER_THREADS = 8;
    private static final int MAX_IDEMPOTENCY_RECORDS = 4096;
    private static final Set<String> ACTION_REQUEST_FIELDS = Set.of(
            "protocolVersion", "requestId", "action", "arguments", "timeoutTicks"
    );
    private static final Set<String> UNSUPPORTED_REQUEST_FIELDS = Set.of("leaseToken", "expectedScreenEpoch");

    private final String edition;
    private final BridgeSettings settings;
    private final String token;
    private final ActionCatalog catalog;
    private final BridgeEventLog events;
    private final BridgeArtifactStore artifacts;
    private final BooleanSupplier armed;
    private final BooleanSupplier multiplayerConnected;
    private final Supplier<String> lifecyclePhase;
    private final Runnable armHandler;
    private final Runnable disarmHandler;
    private final AtomicLong authorizationEpoch = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Submission> submissions = new LinkedHashMap<>();
    private final FixedWindowRateLimiter rateLimiter;

    private volatile boolean running;
    private volatile int boundPort;
    private volatile ServerSocket serverSocket;
    private volatile ExecutorService workers;
    private volatile Thread acceptThread;
    private volatile BridgeGateway gateway;
    private volatile PlanService plans;

    public LoopbackBridge(
            String edition,
            BridgeSettings settings,
            String token,
            ActionCatalog catalog,
            BridgeEventLog events,
            BridgeArtifactStore artifacts,
            BooleanSupplier armed,
            BooleanSupplier multiplayerConnected,
            Supplier<String> lifecyclePhase
    ) {
        this(edition, settings, token, catalog, events, artifacts, armed, multiplayerConnected, lifecyclePhase, null, null);
    }

    public LoopbackBridge(
            String edition,
            BridgeSettings settings,
            String token,
            ActionCatalog catalog,
            BridgeEventLog events,
            BridgeArtifactStore artifacts,
            BooleanSupplier armed,
            BooleanSupplier multiplayerConnected,
            Supplier<String> lifecyclePhase,
            Runnable armHandler,
            Runnable disarmHandler
    ) {
        this.edition = Objects.requireNonNull(edition, "edition");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.lifecyclePhase = Objects.requireNonNull(lifecyclePhase, "lifecyclePhase");
        this.token = Objects.requireNonNull(token, "token");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.events = Objects.requireNonNull(events, "events");
        this.artifacts = artifacts;
        this.armed = Objects.requireNonNull(armed, "armed");
        this.multiplayerConnected = Objects.requireNonNull(multiplayerConnected, "multiplayerConnected");
        this.armHandler = armHandler;
        this.disarmHandler = disarmHandler;
        this.rateLimiter = new FixedWindowRateLimiter(settings.requestsPerMinute());
    }

    public synchronized void start(BridgeGateway bridgeGateway) throws IOException {
        if (running) {
            return;
        }
        this.gateway = Objects.requireNonNull(bridgeGateway, "gateway");
        this.plans = new PlanService(bridgeGateway, catalog, catalog.readOnlyActions(), events);
        // Core size equals maximum because ThreadPoolExecutor only grows once its queue is full.
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                WORKER_THREADS, WORKER_THREADS, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32),
                runnable -> {
                    Thread thread = new Thread(runnable, "cma-bridge-worker");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);

        ServerSocket server = new ServerSocket();
        try {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), settings.port()), 32);
        } catch (IOException exception) {
            executor.shutdownNow();
            try {
                server.close();
            } catch (IOException closeFailure) {
                exception.addSuppressed(closeFailure);
            }
            throw exception;
        }

        workers = executor;
        serverSocket = server;
        boundPort = server.getLocalPort();
        closed.set(false);
        running = true;
        Thread thread = new Thread(this::acceptLoop, "cma-bridge-accept");
        thread.setDaemon(true);
        acceptThread = thread;
        thread.start();
        LOGGER.info("CMA bridge listening on 127.0.0.1:{}", boundPort);
    }

    public boolean isRunning() {
        return running;
    }

    public int boundPort() {
        return boundPort;
    }

    /** Invalidates every admitted mutation and cancels outstanding mutating bridge work (preserving read-only work). */
    public synchronized int revokeAuthorization() {
        return revokeAuthorization(false);
    }

    /** Invalidates every admitted mutation and cancels outstanding mutating (or all) bridge work. */
    public synchronized int revokeAuthorization(boolean cancelReadOnly) {
        authorizationEpoch.incrementAndGet();
        BridgeGateway current = gateway;
        if (current == null) {
            return 0;
        }
        int cancelled = plans == null ? 0 : plans.cancelActive();
        synchronized (submissions) {
            for (Submission submission : submissions.values()) {
                if (!cancelReadOnly && catalog.isReadOnly(submission.action())) {
                    continue;
                }
                Optional<ControlResult> result = current.result(submission.cmaRequestId());
                if (result.isPresent() && !isTerminal(result.get().status()) && current.cancel(submission.cmaRequestId())) {
                    cancelled++;
                }
            }
        }
        return cancelled;
    }

    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", PROTOCOL_VERSION);
        result.put("edition", edition);
        result.put("transport", "loopback-http-v1");
        result.put("running", running);
        result.put("address", running ? "127.0.0.1:" + boundPort : "");
        result.put("armed", armed.getAsBoolean());
        result.put("lifecyclePhase", lifecyclePhase.get());
        result.put("multiplayerConnected", multiplayerConnected.getAsBoolean());
        result.put("allowMultiplayerControl", settings.allowMultiplayerControl());
        result.put("suppressMouseGrab", settings.suppressMouseGrab());
        BridgeGateway current = gateway;
        result.put("queueDepth", current == null ? 0 : current.queuedCount());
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
        result.put("observationTransferAvailable", false);
        result.put("artifactTransferAvailable", artifacts != null);
        result.put("nativePlanExecutionAvailable", true);
        if (plans != null) result.put("plans", plans.capabilities());
        result.put("controlSession", Map.of("supported", false));
        // the player as of the last client tick, answered without queueing an action (fast while a world loads)
        result.put("player", IncidentTracker.CLIENT.snapshot());
        result.put("latestIncidentSequence", IncidentTracker.CLIENT.latestSequence());
        result.put("recentIncidents", IncidentTracker.CLIENT.recent(5));
        if (current != null) {
            current.active().ifPresent(active -> result.put("active", resultMap(active)));
        }
        return Collections.unmodifiableMap(result);
    }

    @Override
    public synchronized void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        revokeAuthorization(true);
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
                LOGGER.debug("Unable to close active CMA bridge socket", exception);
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
                    continue;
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

    HttpResponse route(HttpRequest request) throws HttpFailure {
        String path = request.path();
        String method = request.method();
        if (method.equals("GET") && path.equals("/v1/health")) {
            return json(200, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "status", "ok",
                    "running", running,
                    "edition", edition,
                    "serverTime", Instant.now().toString()));
        }
        if (method.equals("GET") && path.equals("/v1/status")) {
            return json(200, status());
        }
        if (path.equals("/v1/auth/arm") || path.equals("/v1/auth/disarm")) {
            return authRoute(request);
        }
        if (method.equals("GET") && path.equals("/v1/actions")) {
            return actions(request.query());
        }
        if (method.equals("GET") && path.startsWith("/v1/actions/")) {
            String actionName = path.substring("/v1/actions/".length()).toLowerCase(Locale.ROOT);
            ActionSchema schema = catalog.schema(actionName);
            if (schema == null) {
                throw new HttpFailure(404,
                        "Action '" + actionName + "' is not supported by edition '" + edition + "'",
                        "unsupported_action",
                        Map.of("action", actionName, "edition", edition));
            }
            return json(200, Map.of("protocolVersion", PROTOCOL_VERSION, "schema", schema));
        }
        if (method.equals("POST") && path.equals("/v1/actions")) {
            return submit(request.body());
        }
        if (method.equals("GET") && path.equals("/v1/events")) {
            return events(request.query());
        }
        if (method.equals("GET") && path.equals("/v1/artifacts")) {
            return artifacts(request.query());
        }
        if (method.equals("GET") && path.startsWith("/v1/artifacts/")) {
            return artifact(path.substring("/v1/artifacts/".length()));
        }
        if (method.equals("GET") && path.equals("/v1/results")) {
            Map<String, String> parameters = queryParameters(request.query(), Set.of("limit"));
            int limit = integerParameter(parameters, "limit", 64, 1, 256);
            List<Map<String, Object>> results = requireGateway().recentResults(limit).stream()
                    .map(LoopbackBridge::resultMap)
                    .toList();
            return json(200, Map.of("protocolVersion", PROTOCOL_VERSION, "results", results));
        }
        if (method.equals("POST") && path.equals("/v1/reset")) {
            int cancelled = revokeAuthorization(true) + requireGateway().emergencyReset();
            events.publish("control.reset", Map.of("cancelled", cancelled));
            return json(202, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "accepted", true,
                    "completed", false,
                    "cancelled", cancelled,
                    "message", "Emergency cancellation requested; client-thread cleanup is pending"));
        }
        if (path.startsWith("/v1/requests/")) {
            return requestRoute(request);
        }
        if (path.equals("/v1/plans") || path.startsWith("/v1/plans/")) {
            return PlanRoutes.handle(this, request, edition);
        }
        if (path.equals("/v1/control") || path.startsWith("/v1/control/")) {
            throw new HttpFailure(503, "Background control sessions are not available in the " + edition + " edition");
        }
        if (path.startsWith("/v1/observations/")) {
            return ObservationRoutes.handle(this, request, edition);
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

    private HttpResponse actions(String query) throws HttpFailure {
        Map<String, String> parameters = queryParameters(query, Set.of("index"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", PROTOCOL_VERSION);
        result.put("edition", edition);
        if ("true".equalsIgnoreCase(parameters.getOrDefault("index", "false"))) {
            result.put("actions", catalog.schemas().stream().map(schema -> {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", schema.name());
                entry.put("category", schema.category());
                entry.put("readOnly", schema.readOnly());
                entry.put("required", schema.arguments().stream()
                        .filter(ArgumentSchema::required)
                        .map(ArgumentSchema::name)
                        .toList());
                entry.put("summary", schema.summary());
                return entry;
            }).toList());
            return json(200, result);
        }
        result.put("actions", catalog.actionNames().stream().sorted().toList());
        result.put("readOnlyActions", catalog.readOnlyActions().stream().sorted().toList());
        result.put("schemas", catalog.schemas());
        return json(200, result);
    }

    boolean mutationAuthorized(long epoch) {
        BridgeGateway current = gateway;
        return authorizationEpoch.get() == epoch && running && armed.getAsBoolean()
                && current != null && !current.resetPending()
                && (!multiplayerConnected.getAsBoolean() || settings.allowMultiplayerControl());
    }

    private synchronized HttpResponse submit(String body) throws HttpFailure {
        long epoch = authorizationEpoch.get();
        BridgeGateway current = requireGateway();
        JsonObject request = parseObject(body);
        for (String field : UNSUPPORTED_REQUEST_FIELDS) {
            if (request.has(field)) {
                throw new HttpFailure(400, field + " is not supported by the " + edition + " edition");
            }
        }
        rejectUnknownFields(request, ACTION_REQUEST_FIELDS);
        int version = requiredInt(request, "protocolVersion");
        if (version != PROTOCOL_VERSION) {
            throw new HttpFailure(400, "Unsupported protocolVersion: " + version);
        }
        UUID requestId = requiredUuid(request, "requestId");
        String actionName = requiredString(request, "action").toLowerCase(Locale.ROOT);
        JsonObject arguments = request.has("arguments") ? requireObject(request.get("arguments"), "arguments") : new JsonObject();
        int timeoutTicks = request.has("timeoutTicks") ? requiredInt(request, "timeoutTicks") : settings.maxTimeoutTicks();
        if (timeoutTicks < 1 || timeoutTicks > settings.maxTimeoutTicks()) {
            throw new HttpFailure(400, "timeoutTicks must be between 1 and " + settings.maxTimeoutTicks());
        }

        if (catalog.schema(actionName) == null) {
            throw new HttpFailure(400,
                    "Action '" + actionName + "' is not supported by edition '" + edition + "'",
                    "unsupported_action",
                    Map.of("action", actionName, "edition", edition));
        }
        boolean readOnly = catalog.isReadOnly(actionName);
        if (!readOnly && current.resetPending()) {
            throw new HttpFailure(409, "Client reset cleanup is pending");
        }
        if (!readOnly && !armed.getAsBoolean()) {
            throw new HttpFailure(423, "Bridge is disarmed; arm it with POST /v1/auth/arm or /cma bridge arm");
        }
        if (!readOnly && multiplayerConnected.getAsBoolean() && !settings.allowMultiplayerControl()) {
            throw new HttpFailure(403, "Bridge multiplayer control is disabled by configuration");
        }

        String signature = actionName + '\n' + GSON.toJson(arguments) + '\n' + timeoutTicks;
        synchronized (submissions) {
            Submission existing = submissions.get(requestId);
            if (existing != null) {
                if (!existing.signature().equals(signature)) {
                    throw new HttpFailure(409, "requestId was already used with different content");
                }
                return json(202, submissionMap(existing, true));
            }
            if (current.queuedCount() >= settings.maxQueueDepth()) {
                throw new HttpFailure(429, "CMA action queue is at the bridge limit");
            }
            if (plans != null && plans.hasActivePlan()) {
                throw new HttpFailure(409, "A native plan owns the CMA controller lease");
            }
            EditionAction action;
            try {
                action = catalog.create(actionName, arguments);
            } catch (RuntimeException exception) {
                throw new HttpFailure(400, invalidArgumentsMessage(actionName, exception));
            }
            BooleanSupplier authorization = readOnly ? null : () -> mutationAuthorized(epoch);
            UUID cmaRequestId = current.submit("bridge:" + requestId, new GuardedAction(action, timeoutTicks, authorization));
            Submission submission = new Submission(requestId, cmaRequestId, actionName, signature, timeoutTicks, Instant.now());
            submissions.put(requestId, submission);
            trimSubmissions(current);
            events.publish("control.accepted", Map.of(
                    "requestId", requestId.toString(),
                    "cmaRequestId", cmaRequestId.toString(),
                    "action", actionName,
                    "timeoutTicks", timeoutTicks,
                    "readOnly", readOnly));
            return json(202, submissionMap(submission, false));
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
        int waitMillis = integerParameter(parameters, "waitMillis", 0, 0, settings.maxEventWaitMillis());
        BridgeEventLog.EventBatch batch = events.awaitAfter(after, limit, waitMillis);
        return json(200, Map.of(
                "protocolVersion", PROTOCOL_VERSION,
                "oldestSequence", batch.oldestSequence(),
                "latestSequence", batch.latestSequence(),
                "truncated", batch.truncated(),
                "events", batch.events()));
    }

    private HttpResponse artifacts(String query) throws HttpFailure {
        if (artifacts == null) {
            throw new HttpFailure(503, "Artifact transfer is unavailable");
        }
        Map<String, String> parameters = queryParameters(query, Set.of("category", "limit"));
        String category = parameters.getOrDefault("category", "");
        if (category.isBlank()) {
            return json(200, Map.of("protocolVersion", PROTOCOL_VERSION, "categories", artifacts.categories()));
        }
        int limit = integerParameter(parameters, "limit", 128, 1, 512);
        try {
            return json(200, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "category", category,
                    "artifacts", artifacts.list(category, limit)));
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
            return binary(200, content.metadata().contentType(), content.bytes(), Map.of(
                    "X-CMA-Artifact-ID", content.metadata().id(),
                    "X-CMA-Artifact-Category", content.metadata().category()));
        } catch (BridgeArtifactStore.ArtifactTooLargeException exception) {
            throw new HttpFailure(413, exception.getMessage());
        } catch (IllegalArgumentException exception) {
            throw new HttpFailure(400, exception.getMessage());
        } catch (IOException exception) {
            throw new HttpFailure(500, "Unable to read approved artifact");
        }
    }

    private HttpResponse requestRoute(HttpRequest request) throws HttpFailure {
        BridgeGateway current = requireGateway();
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
            boolean accepted = current.cancel(submission.cmaRequestId());
            events.publish("control.cancel_requested", Map.of(
                    "requestId", requestId.toString(),
                    "cmaRequestId", submission.cmaRequestId().toString(),
                    "accepted", accepted));
            return json(200, Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "requestId", requestId.toString(),
                    "cmaRequestId", submission.cmaRequestId().toString(),
                    "cancellationAccepted", accepted));
        }
        if (!request.method().equals("GET")) {
            throw new HttpFailure(405, "Request lookup requires GET");
        }
        Map<String, String> parameters = queryParameters(request.query(), Set.of("waitMillis"));
        int waitMillis = integerParameter(parameters, "waitMillis", 0, 0, settings.maxEventWaitMillis());
        Optional<ControlResult> result = awaitResult(current, submission.cmaRequestId(), waitMillis);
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

    private static Optional<ControlResult> awaitResult(BridgeGateway current, UUID cmaRequestId, int waitMillis)
            throws HttpFailure {
        Optional<ControlResult> result = current.result(cmaRequestId);
        if (waitMillis <= 0 || result.isEmpty() || isTerminal(result.get().status())) {
            return result;
        }
        long deadline = System.nanoTime() + waitMillis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            try {
                Thread.sleep(25L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new HttpFailure(503, "Request wait was interrupted");
            }
            result = current.result(cmaRequestId);
            if (result.isEmpty() || isTerminal(result.get().status())) {
                return result;
            }
        }
        return result;
    }

    BridgeGateway requireGateway() throws HttpFailure {
        BridgeGateway current = gateway;
        if (current == null) {
            throw new HttpFailure(503, "Bridge is stopping");
        }
        return current;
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

    HttpRequest readRequest(InputStream input) throws IOException, HttpFailure {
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
        if ((target.equals("/v1/plans") || target.startsWith("/v1/plans?")) && contentLength > 65536) {
            throw new HttpFailure(413, "Native plan request exceeds the 64 KiB request limit", contentLength);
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
        StringBuilder headers = new StringBuilder()
                .append("HTTP/1.1 ").append(response.status()).append(' ').append(reason(response.status())).append("\r\n")
                .append("Content-Type: ").append(response.contentType()).append("\r\n")
                .append("Content-Length: ").append(response.body().length).append("\r\n")
                .append("Connection: close\r\n")
                .append("Cache-Control: no-store\r\n")
                .append("X-Content-Type-Options: nosniff\r\n");
        response.headers().forEach((name, value) -> headers.append(name).append(": ").append(value).append("\r\n"));
        headers.append("\r\n");
        output.write(headers.toString().getBytes(StandardCharsets.US_ASCII));
        output.write(response.body());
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

    static HttpResponse json(int status, Object value) {
        return binary(status, "application/json; charset=utf-8", GSON.toJson(value).getBytes(StandardCharsets.UTF_8), Map.of());
    }

    private static HttpResponse binary(int status, String contentType, byte[] body, Map<String, String> headers) {
        return new HttpResponse(status, contentType, body, Collections.unmodifiableMap(new LinkedHashMap<>(headers)));
    }

    static HttpResponse error(int status, String message) {
        return error(status, message, null, Map.of());
    }

    static HttpResponse error(int status, String message, String errorCode, Map<String, Object> extraFields) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("protocolVersion", PROTOCOL_VERSION);
        value.put("error", reason(status));
        value.put("message", message == null ? "" : message);
        value.put("status", status);
        if (errorCode != null && !errorCode.isBlank()) {
            value.put("errorCode", errorCode);
        }
        if (extraFields != null && !extraFields.isEmpty()) {
            extraFields.forEach(value::putIfAbsent);
        }
        return json(status, value);
    }

    static JsonObject parseObject(String body) throws HttpFailure {
        try {
            return requireObject(JsonParser.parseString(body), "request body");
        } catch (RuntimeException exception) {
            throw new HttpFailure(400, "Request body must be one valid JSON object");
        }
    }

    static JsonObject requireObject(JsonElement value, String name) throws HttpFailure {
        if (value == null || !value.isJsonObject()) {
            throw new HttpFailure(400, name + " must be a JSON object");
        }
        return value.getAsJsonObject();
    }

    static void rejectUnknownFields(JsonObject object, Set<String> accepted) throws HttpFailure {
        Set<String> unknown = new LinkedHashSet<>(object.keySet());
        unknown.removeAll(accepted);
        if (!unknown.isEmpty()) {
            throw new HttpFailure(400, "Unknown request fields: " + unknown);
        }
    }

    static int requiredInt(JsonObject object, String name) throws HttpFailure {
        try {
            if (!object.has(name) || !object.get(name).isJsonPrimitive()) {
                throw new IllegalArgumentException(name);
            }
            return object.get(name).getAsInt();
        } catch (RuntimeException exception) {
            throw new HttpFailure(400, "Missing or invalid integer field: " + name);
        }
    }

    private static String requiredString(JsonObject object, String name) throws HttpFailure {
        try {
            if (!object.has(name) || !object.get(name).isJsonPrimitive()) {
                throw new IllegalArgumentException(name);
            }
            String value = object.get(name).getAsString();
            if (value.isBlank() || value.length() > 128) {
                throw new IllegalArgumentException(name);
            }
            return value;
        } catch (RuntimeException exception) {
            throw new HttpFailure(400, "Missing or invalid string field: " + name);
        }
    }

    static UUID requiredUuid(JsonObject object, String name) throws HttpFailure {
        try {
            return UUID.fromString(requiredString(object, name));
        } catch (IllegalArgumentException exception) {
            throw new HttpFailure(400, "Missing or invalid UUID field: " + name);
        }
    }

    static Map<String, String> queryParameters(String query, Set<String> accepted) throws HttpFailure {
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
            if (result.putIfAbsent(key, decodeQueryComponent(parts[1])) != null) {
                throw new HttpFailure(400, "Duplicate query parameter: " + key);
            }
        }
        return result;
    }

    static int integerParameter(Map<String, String> parameters, String name, int fallback, int minimum, int maximum)
            throws HttpFailure {
        String value = parameters.get(name);
        if (value == null) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < minimum || parsed > maximum) {
                throw new NumberFormatException(value);
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw new HttpFailure(400, name + " must be between " + minimum + " and " + maximum);
        }
    }

    static long longParameter(Map<String, String> parameters, String name, long fallback, long minimum, long maximum)
            throws HttpFailure {
        String value = parameters.get(name);
        if (value == null) {
            return fallback;
        }
        try {
            long parsed = Long.parseLong(value);
            if (parsed < minimum || parsed > maximum) {
                throw new NumberFormatException(value);
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw new HttpFailure(400, name + " must be between " + minimum + " and " + maximum);
        }
    }

    private static String decodeQueryComponent(String value) throws HttpFailure {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            throw new HttpFailure(400, "Malformed query encoding");
        }
    }

    private void trimSubmissions(BridgeGateway current) {
        while (submissions.size() > MAX_IDEMPOTENCY_RECORDS) {
            UUID removable = submissions.entrySet().stream()
                    .filter(entry -> current.result(entry.getValue().cmaRequestId())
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

    PlanService requirePlans() throws HttpFailure {
        requireGateway();
        if (plans == null) throw new HttpFailure(503, "Native plan execution is unavailable");
        return plans;
    }

    BridgeSettings settings() {
        return settings;
    }

    long authorizationEpoch() {
        return authorizationEpoch.get();
    }

    void checkPlanAdmission() throws HttpFailure {
        BridgeGateway current = requireGateway();
        if (current.resetPending()) throw new HttpFailure(409, "Client reset cleanup is pending");
        if (!armed.getAsBoolean()) throw new HttpFailure(423, "Bridge is disarmed; arm it with POST /v1/auth/arm or /cma bridge arm");
        if (multiplayerConnected.getAsBoolean() && !settings.allowMultiplayerControl()) {
            throw new HttpFailure(403, "Bridge multiplayer control is disabled by configuration");
        }
        if (current.queuedCount() >= settings.maxQueueDepth()) {
            throw new HttpFailure(429, "CMA action queue is at the bridge limit");
        }
    }

    private static boolean isTerminal(ActionStatus status) {
        return status != ActionStatus.QUEUED && status != ActionStatus.RUNNING;
    }

    private record Submission(UUID requestId, UUID cmaRequestId, String action, String signature, int timeoutTicks,
                              Instant submittedAt) {
    }

    record HttpRequest(String method, String path, String query, Map<String, String> headers, String body) {
    }

    record HttpResponse(int status, String contentType, byte[] body, Map<String, String> headers) {
        HttpResponse {
            body = body.clone();
        }

        @Override
        public byte[] body() {
            return body.clone();
        }
    }

    static final class HttpFailure extends Exception {
        private static final long serialVersionUID = 1L;
        private final int status;
        /** Declared request-body bytes left unread when the request was rejected; drained after the response. */
        private final long unreadBodyBytes;
        private final String errorCode;
        private final transient Map<String, Object> extraFields;

        HttpFailure(int status, String message) {
            this(status, message, 0L, null, Map.of());
        }

        HttpFailure(int status, String message, long unreadBodyBytes) {
            this(status, message, unreadBodyBytes, null, Map.of());
        }

        HttpFailure(int status, String message, String errorCode, Map<String, Object> extraFields) {
            this(status, message, 0L, errorCode, extraFields);
        }

        private HttpFailure(int status, String message, long unreadBodyBytes, String errorCode,
                            Map<String, Object> extraFields) {
            super(message);
            this.status = status;
            this.unreadBodyBytes = Math.max(0L, unreadBodyBytes);
            this.errorCode = errorCode;
            this.extraFields = extraFields == null || extraFields.isEmpty()
                    ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(extraFields));
        }

        int status() {
            return status;
        }

        long unreadBodyBytes() {
            return unreadBodyBytes;
        }

        String errorCode() {
            return errorCode;
        }

        Map<String, Object> extraFields() {
            return extraFields == null ? Map.of() : extraFields;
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

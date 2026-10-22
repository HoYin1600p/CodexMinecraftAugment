package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ActionStatus;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.api.ControlGateway;
import com.hoyin1600p.cma.api.ControlRequest;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.config.CmaConfig;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Instant;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

public final class ControlService implements ControlGateway {
    private static final Logger LOGGER = LogManager.getLogger("cma/control");
    /** Constant for the process lifetime; querying ProcessHandle.info() is an OS call. */
    private static final String PROCESS_STARTED_AT =
            ProcessHandle.current().info().startInstant().map(Instant::toString).orElse("");

    public static String processStartedAt() {
        return PROCESS_STARTED_AT;
    }

    private static final java.util.Set<String> CONCURRENT_WITH_BENCHMARK = java.util.Set.of("benchmark_status", "benchmark_abort");

    private final ConcurrentLinkedQueue<ControlRequest> queue = new ConcurrentLinkedQueue<>();
    private final Map<UUID, MutableResult> results = new LinkedHashMap<>();
    private final InputController inputs = new InputController();
    private final ControlOwnership ownership = new ControlOwnership();
    private boolean ownershipCleanupStarted;
    private volatile String ownershipCleanupFailure = "";
    private volatile java.util.function.BooleanSupplier auxiliaryBusy = () -> false;
    private final AuditLog auditLog = new AuditLog();
    private final List<Consumer<ControlResult>> completionListeners = new CopyOnWriteArrayList<>();
    private volatile IntSupplier emergencyHook = () -> 0;

    private volatile ActiveRequest active;
    private final java.util.concurrent.atomic.AtomicBoolean resetPending = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean releasePending = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean resetting;
    private boolean ticking;
    private ControlRequest startingRequest;
    private volatile UUID protectedLogoutRequest;

    public void requireStandaloneClientLifecycle() {
        ControlRequest request = startingRequest != null ? startingRequest : active == null ? null : active.request;
        if (request == null || !(request.action().type().equals("client_disconnect")
                || request.action().type().equals("client_quit"))) {
            throw new IllegalStateException("Client disconnect/quit must be a standalone action, not a nested plan or scenario step");
        }
    }

    /** Logout must cancel other work, but not the action performing the safe logout itself. */
    public void runClientLogout(Runnable logout) {
        requireStandaloneClientLifecycle();
        UUID previous = protectedLogoutRequest;
        protectedLogoutRequest = startingRequest != null ? startingRequest.id()
                : active == null ? null : active.request.id();
        try {
            logout.run();
        } finally {
            protectedLogoutRequest = previous;
        }
    }

    @Override
    public synchronized UUID submit(String source, ControlAction action) {
        return submitOwned(source, action, null, false);
    }

    @Override
    public synchronized UUID submitOwned(String source, ControlAction action, String leaseToken, boolean readOnly) {
        ownership.require(leaseToken, readOnly);
        action = new OwnedControlAction(action, ownership, leaseToken, readOnly);
        ControlRequest request = ControlRequest.create(source, action);
        results.put(request.id(), MutableResult.queued(request));
        queue.add(request);
        trimHistory();
        return request.id();
    }

    @Override
    public synchronized List<UUID> submitBatch(String source, List<? extends ControlAction> actions) {
        ownership.require(null, false);
        if (actions == null || actions.isEmpty()) {
            return Collections.emptyList();
        }
        List<UUID> ids = new ArrayList<>(actions.size());
        for (ControlAction action : actions) {
            ControlRequest request = ControlRequest.create(source, new OwnedControlAction(action, ownership, null, false));
            results.put(request.id(), MutableResult.queued(request));
            queue.add(request);
            ids.add(request.id());
        }
        trimHistory();
        return Collections.unmodifiableList(ids);
    }

    public void clientTick() {
        Minecraft minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) {
            minecraft.execute(this::clientTick);
            return;
        }
        if (ticking) {
            return;
        }
        ticking = true;
        try {
            tickOnClientThread(minecraft);
        } finally {
            ticking = false;
        }
    }

    private void tickOnClientThread(Minecraft minecraft) {
        ControlContext context = new ControlContext(minecraft, inputs);
        BackgroundInput.tick(minecraft);
        if (ownership.releasing() && !ownershipCleanupStarted) {
            ownershipCleanupStarted = true;
            cancelAll();
            try { inputs.releaseAll(); emergencyHook.getAsInt(); }
            catch (RuntimeException exception) {
                ownershipCleanupFailure = exception.getClass().getSimpleName();
                LOGGER.warn("Background ownership cleanup failed", exception);
            }
        }
        if (ownership.releasing() && active == null && queue.isEmpty() && ownershipCleanupFailure.isEmpty()) {
            BackgroundInput.cleanup(minecraft);
            ownership.cleanupComplete(); ownershipCleanupStarted = false;
        }
        if (resetPending.get()) {
            resetting = true;
            resetPending.set(false);
            try {
                inputs.releaseAll();
                emergencyHook.getAsInt();
            } catch (RuntimeException exception) {
                LOGGER.warn("Emergency reset cleanup failed", exception);
            } finally { resetting = false; }
        }
        if (releasePending.getAndSet(false)) inputs.releaseAll();
        if (active == null) {
            startNext(context);
        }
        if (active == null) {
            return;
        }
        runConcurrentRequests(context);

        if (active.cancelRequested || active.failure != null) {
            tickCleanup(context);
            return;
        }

        active.elapsedTicks++;
        if (active.elapsedTicks > CmaConfig.MAX_ACTION_TICKS.get()) {
            active.failure = new IllegalStateException("Action exceeded the global timeout of "
                    + CmaConfig.MAX_ACTION_TICKS.get() + " ticks");
            tickCleanup(context);
            return;
        }

        try {
            ActionOutcome outcome = active.execution.tick(context);
            if (outcome != null) {
                if (!outcome.success()) {
                    active.failure = new IllegalStateException(outcome.message());
                    active.outcomeFailure = true;
                    active.failureData.putAll(outcome.data());
                    tickCleanup(context);
                    return;
                }
                finish(
                        active.request.id(),
                        outcome.success() ? ActionStatus.SUCCEEDED : ActionStatus.FAILED,
                        outcome.message(),
                        outcome.data()
                );
                active = null;
            }
        } catch (Exception exception) {
            logActionFailure("CMA action {} failed", active.request.action().type(), exception);
            active.failure = exception;
            tickCleanup(context);
        }
    }

    private void tickCleanup(ControlContext context) {
        ActiveRequest request = active;
        boolean complete = false;
        try {
            if (!request.cleanupStarted) {
                request.cleanupStarted = true;
                request.execution.cancel(context);
            }
            ActionOutcome cleanup = request.execution.cancellationTick(context);
            complete = cleanup != null;
            if (cleanup != null) {
                if (!cleanup.success() && ownership.releasing()) ownershipCleanupFailure = "Action cleanup failed";
                request.failureData.put("cleanup", Map.of("success", cleanup.success(),
                        "message", cleanup.message(), "data", cleanup.data()));
            }
        } catch (Exception exception) {
            if (ownership.releasing()) ownershipCleanupFailure = "Action cleanup threw an exception";
            request.failureData.put("cleanupError", exception.toString());
            complete = true;
        } finally {
            inputs.releaseAll();
        }
        if (!complete && ++request.cleanupTicks < 1200) return;
        if (!complete) {
            if (ownership.releasing()) ownershipCleanupFailure = "Action cleanup deadline exceeded";
            request.failureData.put("cleanupIncomplete", true);
            request.failureData.put("cleanupError", "Cleanup exceeded its 1200 tick safety deadline");
        }
        // An action that returned a failed outcome is an ordinary result, not a crash: report its own message and
        // data. Only real exceptions carry the exception type and stack trace.
        if (request.failure != null && !request.outcomeFailure) request.failureData.putAll(exceptionData(request.failure));
        String message = request.failure == null ? "Cancelled after cleanup"
                : request.outcomeFailure ? request.failure.getMessage() : request.failure.toString();
        finish(request.request.id(), request.failure == null ? ActionStatus.CANCELLED : ActionStatus.FAILED,
                message, request.failureData);
        active = null;
    }

    /**
     * A running benchmark.run can last minutes; its one-tick status and abort requests must not queue behind it, or
     * the caller cannot observe or stop a stuck run.
     */
    private void runConcurrentRequests(ControlContext context) {
        if (!"benchmark_run".equals(active.request.action().type())) return;
        for (ControlRequest request : queue) {
            if (!CONCURRENT_WITH_BENCHMARK.contains(request.action().type()) || !queue.remove(request)) continue;
            synchronized (this) {
                MutableResult state = results.get(request.id());
                if (state == null || state.status == ActionStatus.CANCELLED) continue;
                state.status = ActionStatus.RUNNING;
                state.startedAt = Instant.now();
            }
            try {
                ActionOutcome outcome = request.action().start(context).tick(context);
                if (outcome == null) outcome = ActionOutcome.failure("Concurrent benchmark action did not complete in one tick");
                finish(request.id(), outcome.success() ? ActionStatus.SUCCEEDED : ActionStatus.FAILED,
                        outcome.message(), outcome.data());
            } catch (Exception exception) {
                LOGGER.warn("Concurrent CMA action {} failed", request.action().type(), exception);
                finish(request.id(), ActionStatus.FAILED, exception.toString(), exceptionData(exception));
            }
        }
    }

    private void startNext(ControlContext context) {
        ControlRequest request;
        while ((request = queue.poll()) != null) {
            MutableResult state;
            synchronized (this) {
                state = results.get(request.id());
                if (state == null || state.status == ActionStatus.CANCELLED) {
                    continue;
                }
                state.status = ActionStatus.RUNNING;
                state.startedAt = Instant.now();
                active = new ActiveRequest(request, null);
            }
            try {
                startingRequest = request;
                ActionExecution execution = request.action().start(context);
                active.execution = java.util.Objects.requireNonNull(execution, "Action returned no execution");
                return;
            } catch (Exception exception) {
                logActionFailure("Unable to start CMA action {}", request.action().type(), exception);
                Map<String, Object> data = new LinkedHashMap<>(exceptionData(exception));
                inputs.releaseAll();
                try { emergencyHook.getAsInt(); }
                catch (RuntimeException cleanup) { data.put("cleanupError", cleanup.toString()); }
                finish(request.id(), ActionStatus.FAILED, exception.toString(), data);
                active = null;
            } finally {
                startingRequest = null;
            }
        }
    }

    /**
     * Argument or state validation failures are expected rejections: the caller already receives the same
     * message in the action result, so they log one INFO line without a stack trace. Anything else keeps WARN
     * with the trace.
     */
    private static void logActionFailure(String format, String actionType, Exception exception) {
        if (exception instanceof IllegalStateException || exception instanceof IllegalArgumentException) {
            LOGGER.info(format + ": {}", actionType, exception.getMessage());
        } else {
            LOGGER.warn(format, actionType, exception);
        }
    }

    private static Map<String, Object> exceptionData(Exception exception) {
        StringWriter stack = new StringWriter();
        exception.printStackTrace(new PrintWriter(stack));
        String value = stack.toString();
        if (value.length() > 16_384) {
            value = value.substring(0, 16_384) + "\n... stack trace truncated";
        }
        return Map.of(
                "exceptionType", exception.getClass().getName(),
                "stackTrace", value
        );
    }

    private void finish(UUID id, ActionStatus status, String message, Map<String, Object> data) {
        if (BackgroundInput.onGameThread()) BackgroundInput.refresh(Minecraft.getInstance());
        ControlResult snapshot;
        synchronized (this) {
            MutableResult state = results.get(id);
            if (state == null) {
                return;
            }
            state.status = status;
            state.finishedAt = Instant.now();
            state.message = message == null ? "" : message;
            state.data = data == null ? Collections.emptyMap() : new LinkedHashMap<>(data);
            snapshot = state.snapshot();
        }
        if (CmaConfig.AUDIT_LOG_ENABLED.get()) {
            auditLog.append(snapshot);
        }
        notifyCompletion(snapshot);
    }

    @Override
    public synchronized Optional<ControlResult> result(UUID id) {
        MutableResult result = results.get(id);
        return result == null ? Optional.empty() : Optional.of(result.snapshot());
    }

    @Override
    public synchronized List<ControlResult> recentResults(int limit) {
        int bounded = Math.max(0, Math.min(limit, results.size()));
        List<MutableResult> values = new ArrayList<>(results.values());
        List<ControlResult> snapshots = new ArrayList<>(bounded);
        for (int i = values.size() - 1; i >= values.size() - bounded; i--) {
            snapshots.add(values.get(i).snapshot());
        }
        return Collections.unmodifiableList(snapshots);
    }

    @Override
    public synchronized boolean cancel(UUID id) {
        if (id.equals(protectedLogoutRequest)) return false;
        if (active != null && active.request.id().equals(id)) {
            active.cancelRequested = true;
            return true;
        }
        MutableResult state = results.get(id);
        if (state == null || state.status != ActionStatus.QUEUED) {
            return false;
        }
        state.status = ActionStatus.CANCELLED;
        state.finishedAt = Instant.now();
        state.message = "Cancelled before execution";
        queue.removeIf(request -> request.id().equals(id));
        if (CmaConfig.AUDIT_LOG_ENABLED.get()) {
            auditLog.append(state.snapshot());
        }
        notifyCompletion(state.snapshot());
        return true;
    }

    @Override
    public synchronized int cancelAll() {
        int cancelled = 0;
        if (active != null && !active.cancelRequested && cancel(active.request.id())) {
            cancelled++;
        }
        List<UUID> queued = new ArrayList<>();
        for (ControlRequest request : queue) {
            queued.add(request.id());
        }
        for (UUID id : queued) {
            if (cancel(id)) {
                cancelled++;
            }
        }
        releasePending.set(true);
        return cancelled;
    }

    @Override
    public synchronized int emergencyReset() {
        ownershipCleanupFailure = ""; ownershipCleanupStarted = false;
        ownership.revoke("emergency_reset");
        int cancelled = cancelAll();
        resetPending.set(true);
        return cancelled;
    }

    @Override
    public boolean resetPending() { return resetPending.get() || resetting; }

    @Override
    public int queuedCount() {
        return queue.size();
    }

    @Override
    public synchronized Optional<ControlResult> active() {
        if (active == null) {
            return Optional.empty();
        }
        MutableResult result = results.get(active.request.id());
        return result == null ? Optional.empty() : Optional.of(result.snapshot());
    }

    /** True when the request was submitted as a read-only bridge action (it cannot change what is displayed). */
    public synchronized boolean readOnlyRequest(UUID id) {
        MutableResult result = results.get(id);
        return result != null && result.request.action() instanceof OwnedControlAction owned && owned.readOnly();
    }

    public synchronized boolean isControlling() {
        return active != null || !queue.isEmpty();
    }

    public synchronized String activeActionType() {
        return active == null ? "" : active.request.action().type();
    }

    public InputController inputs() {
        return inputs;
    }

    public ControlOwnership ownership() { return ownership; }

    @Override public synchronized Map<String,Object> controlSession() {
        Map<String,Object> value = ownership.snapshot();
        value.put("supported", true);
        value.put("enabled", CmaConfig.BACKGROUND_CONTROL_ENABLED.get());
        value.put("mode", "background-functional");
        value.put("processId", ProcessHandle.current().pid());
        value.put("processStartedAt", processStartedAt());
        value.put("capabilities", BackgroundCapabilities.all());
        value.put("observation", BackgroundInput.observation());
        value.put("cleanupFailure", ownershipCleanupFailure);
        return value;
    }
    @Override public synchronized Map<String,Object> claimControl(String ownerId, String requestId) {
        if (!CmaConfig.BACKGROUND_CONTROL_ENABLED.get()) throw new IllegalStateException("Background control is disabled; enable control.allowBackgroundControl locally");
        if (resetPending() || (!ownership.occupied() && (isControlling() || auxiliaryBusy.getAsBoolean()))) throw new IllegalStateException("Existing client work must finish before claiming control");
        return ownership.claim(ownerId, requestId);
    }
    @Override public synchronized Map<String,Object> renewControl(String token) { return ownership.renew(token); }
    @Override public synchronized Map<String,Object> releaseControl(String token) {
        ownership.release(token, "owner_release"); return ownership.snapshot();
    }
    @Override public boolean controlLeaseValid(String token) {
        if (token == null || token.isEmpty()) return !ownership.occupied();
        return ownership.valid(token);
    }

    public void setCompletionListener(Consumer<ControlResult> listener) {
        completionListeners.clear();
        addCompletionListener(listener);
    }

    public void addCompletionListener(Consumer<ControlResult> listener) {
        if (listener != null) {
            completionListeners.add(listener);
        }
    }

    public void setEmergencyHook(IntSupplier hook) {
        emergencyHook = hook == null ? () -> 0 : hook;
    }
    public void setAuxiliaryBusy(java.util.function.BooleanSupplier busy) { auxiliaryBusy = busy; }

    private void notifyCompletion(ControlResult result) {
        for (Consumer<ControlResult> listener : completionListeners) {
            try {
                listener.accept(result);
            } catch (RuntimeException exception) {
                LOGGER.warn("CMA completion listener failed", exception);
            }
        }
    }

    private synchronized void trimHistory() {
        int limit = CmaConfig.RESULT_HISTORY_LIMIT.get();
        while (results.size() > limit) {
            UUID removable = null;
            for (Map.Entry<UUID, MutableResult> entry : results.entrySet()) {
                ActionStatus status = entry.getValue().status;
                if (status != ActionStatus.QUEUED && status != ActionStatus.RUNNING) {
                    removable = entry.getKey();
                    break;
                }
            }
            if (removable == null) {
                return;
            }
            results.remove(removable);
        }
    }

    private static final class ActiveRequest {
        private final ControlRequest request;
        private ActionExecution execution;
        private volatile boolean cancelRequested;
        private Exception failure;
        private boolean outcomeFailure;
        private final Map<String, Object> failureData = new LinkedHashMap<>();
        private boolean cleanupStarted;
        private int cleanupTicks;
        private int elapsedTicks;

        private ActiveRequest(ControlRequest request, ActionExecution execution) {
            this.request = request;
            this.execution = execution;
        }
    }

    private static final class MutableResult {
        private final ControlRequest request;
        private ActionStatus status;
        private Instant startedAt;
        private Instant finishedAt;
        private String message = "";
        private Map<String, Object> data = Collections.emptyMap();

        private MutableResult(ControlRequest request, ActionStatus status) {
            this.request = request;
            this.status = status;
        }

        private static MutableResult queued(ControlRequest request) {
            return new MutableResult(request, ActionStatus.QUEUED);
        }

        private ControlResult snapshot() {
            return new ControlResult(
                    request.id(),
                    request.source(),
                    request.action().type(),
                    request.action().describe(),
                    status,
                    request.submittedAt(),
                    startedAt,
                    finishedAt,
                    message,
                    Collections.unmodifiableMap(new LinkedHashMap<>(data))
            );
        }
    }
}

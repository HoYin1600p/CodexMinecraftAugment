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

    private final ConcurrentLinkedQueue<ControlRequest> queue = new ConcurrentLinkedQueue<>();
    private final Map<UUID, MutableResult> results = new LinkedHashMap<>();
    private final InputController inputs = new InputController();
    private final AuditLog auditLog = new AuditLog();
    private final List<Consumer<ControlResult>> completionListeners = new CopyOnWriteArrayList<>();
    private volatile IntSupplier emergencyHook = () -> 0;

    private ActiveRequest active;

    @Override
    public synchronized UUID submit(String source, ControlAction action) {
        ControlRequest request = ControlRequest.create(source, action);
        results.put(request.id(), MutableResult.queued(request));
        queue.add(request);
        trimHistory();
        return request.id();
    }

    @Override
    public synchronized List<UUID> submitBatch(String source, List<? extends ControlAction> actions) {
        if (actions == null || actions.isEmpty()) {
            return Collections.emptyList();
        }
        List<UUID> ids = new ArrayList<>(actions.size());
        for (ControlAction action : actions) {
            ControlRequest request = ControlRequest.create(source, action);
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

        ControlContext context = new ControlContext(minecraft, inputs);
        if (active == null) {
            startNext(context);
        }
        if (active == null) {
            return;
        }

        if (active.cancelRequested) {
            try {
                active.execution.cancel(context);
            } catch (RuntimeException exception) {
                LOGGER.debug("CMA action cancellation cleanup failed", exception);
            }
            finish(active.request.id(), ActionStatus.CANCELLED, "Cancelled", Collections.emptyMap());
            active = null;
            return;
        }

        active.elapsedTicks++;
        if (active.elapsedTicks > CmaConfig.MAX_ACTION_TICKS.get()) {
            try {
                active.execution.cancel(context);
            } catch (RuntimeException exception) {
                LOGGER.debug("CMA action timeout cleanup failed", exception);
            }
            finish(
                    active.request.id(),
                    ActionStatus.FAILED,
                    "Action exceeded the global timeout of " + CmaConfig.MAX_ACTION_TICKS.get() + " ticks",
                    Map.of("elapsedTicks", active.elapsedTicks)
            );
            active = null;
            return;
        }

        try {
            ActionOutcome outcome = active.execution.tick(context);
            if (outcome != null) {
                finish(
                        active.request.id(),
                        outcome.success() ? ActionStatus.SUCCEEDED : ActionStatus.FAILED,
                        outcome.message(),
                        outcome.data()
                );
                active = null;
            }
        } catch (Exception exception) {
            LOGGER.warn("CMA action {} failed", active.request.action().type(), exception);
            finish(active.request.id(), ActionStatus.FAILED, exception.toString(), exceptionData(exception));
            active = null;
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
            }
            try {
                ActionExecution execution = request.action().start(context);
                active = new ActiveRequest(request, execution);
                return;
            } catch (Exception exception) {
                LOGGER.warn("Unable to start CMA action {}", request.action().type(), exception);
                finish(request.id(), ActionStatus.FAILED, exception.toString(), exceptionData(exception));
            }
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
        if (active != null && !active.cancelRequested) {
            active.cancelRequested = true;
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
        inputs.releaseAll();
        return cancelled;
    }

    @Override
    public synchronized int emergencyReset() {
        int cancelled = cancelAll();
        int released = inputs.releaseAll();
        return cancelled + released + emergencyHook.getAsInt();
    }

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

    public synchronized boolean isControlling() {
        return active != null || !queue.isEmpty();
    }

    public synchronized String activeActionType() {
        return active == null ? "" : active.request.action().type();
    }

    public InputController inputs() {
        return inputs;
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
        private final ActionExecution execution;
        private boolean cancelRequested;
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

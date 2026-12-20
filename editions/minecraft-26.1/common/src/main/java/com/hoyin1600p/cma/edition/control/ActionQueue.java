package com.hoyin1600p.cma.edition.control;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ActionStatus;
import com.hoyin1600p.cma.api.ControlResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Runs one action at a time on the client thread, retaining bounded result history for bridge polling. */
public final class ActionQueue implements BridgeGateway {
    private static final Logger LOGGER = LoggerFactory.getLogger("cma/control");
    private static final int STACK_TRACE_LIMIT = 16_384;
    private static final Set<String> BENCHMARK_BYPASS_ACTIONS = Set.of("benchmark.status", "benchmark.abort");

    private final Deque<UUID> queued = new ArrayDeque<>();
    private final Map<UUID, Entry> entries = new LinkedHashMap<>();
    private final List<Entry> concurrentActive = new ArrayList<>();
    private final AtomicBoolean resetPending = new AtomicBoolean();
    private final int resultHistoryLimit;
    private final int maxActionTicks;
    private final Consumer<ControlResult> completionListener;

    private Entry active;
    private volatile Runnable resetHook;

    public ActionQueue(int resultHistoryLimit, int maxActionTicks, Consumer<ControlResult> completionListener) {
        if (resultHistoryLimit < 1) {
            throw new IllegalArgumentException("resultHistoryLimit must be positive");
        }
        if (maxActionTicks < 1) {
            throw new IllegalArgumentException("maxActionTicks must be positive");
        }
        this.resultHistoryLimit = resultHistoryLimit;
        this.maxActionTicks = maxActionTicks;
        this.completionListener = completionListener;
    }

    public void setResetHook(Runnable resetHook) {
        this.resetHook = resetHook;
    }

    @Override
    public synchronized UUID submit(String source, EditionAction action) {
        Entry entry = new Entry(UUID.randomUUID(), source, action, Instant.now());
        entries.put(entry.id, entry);
        queued.addLast(entry.id);
        trimHistory();
        return entry.id;
    }

    /** Advances the queue; must be called once per client tick on the client thread. */
    public void tick(ActionContext context) {
        if (resetPending.getAndSet(false)) {
            if (context != null && context.heldKeys() != null) {
                context.heldKeys().releaseAll();
            }
            Runnable hook = this.resetHook;
            if (hook != null) {
                try {
                    hook.run();
                } catch (RuntimeException exception) {
                    LOGGER.warn("CMA action queue reset hook failed", exception);
                }
            }
        }
        tickConcurrentBypass(context);
        Entry current = currentOrStartNext(context);
        if (current == null) {
            return;
        }
        if (current.stoppingStatus != null) {
            pollCleanup(current, context);
            return;
        }
        if (current.cancelRequested) {
            stop(current, context, ActionStatus.CANCELLED, "Cancelled", Map.of());
            return;
        }
        if (++current.elapsedTicks > maxActionTicks && !current.run.managesTimeout()) {
            stop(current, context, ActionStatus.FAILED,
                    "Action exceeded the global timeout of " + maxActionTicks + " ticks", Map.of());
            return;
        }
        try {
            ActionOutcome outcome = current.run.tick(context);
            if (outcome == null) {
                return;
            }
            if (outcome.success()) {
                finish(current, ActionStatus.SUCCEEDED, outcome.message(), outcome.data());
            } else {
                stop(current, context, ActionStatus.FAILED, outcome.message(), outcome.data());
            }
        } catch (Exception exception) {
            logActionFailure("CMA action {} failed", current.action.type(), exception);
            stop(current, context, ActionStatus.FAILED, exception.toString(), exceptionData(exception));
        }
    }

    private void tickConcurrentBypass(ActionContext context) {
        List<Entry> startedNow = new ArrayList<>();
        List<Entry> toTick;
        synchronized (this) {
            if (active != null && "benchmark.run".equals(active.action.type()) && !queued.isEmpty()) {
                Deque<UUID> remaining = new ArrayDeque<>(queued.size());
                while (!queued.isEmpty()) {
                    UUID id = queued.pollFirst();
                    Entry entry = entries.get(id);
                    if (entry != null && entry.status == ActionStatus.QUEUED
                            && BENCHMARK_BYPASS_ACTIONS.contains(entry.action.type())) {
                        entry.status = ActionStatus.RUNNING;
                        entry.startedAt = Instant.now();
                        concurrentActive.add(entry);
                        startedNow.add(entry);
                    } else if (id != null) {
                        remaining.addLast(id);
                    }
                }
                queued.addAll(remaining);
            }
            if (concurrentActive.isEmpty()) {
                return;
            }
            toTick = new ArrayList<>(concurrentActive);
        }
        for (Entry entry : startedNow) {
            try {
                entry.run = Objects.requireNonNull(entry.action.start(context), "Action returned no run");
            } catch (Exception exception) {
                logActionFailure("Unable to start concurrent CMA action {}", entry.action.type(), exception);
                finish(entry, ActionStatus.FAILED, exception.toString(), exceptionData(exception));
                toTick.remove(entry);
            }
        }
        for (Entry entry : toTick) {
            if (entry.stoppingStatus != null) {
                pollCleanup(entry, context, false);
                continue;
            }
            if (entry.cancelRequested) {
                stop(entry, context, ActionStatus.CANCELLED, "Cancelled", Map.of(), false);
                continue;
            }
            if (++entry.elapsedTicks > maxActionTicks && !entry.run.managesTimeout()) {
                stop(entry, context, ActionStatus.FAILED,
                        "Action exceeded the global timeout of " + maxActionTicks + " ticks", Map.of(), false);
                continue;
            }
            try {
                ActionOutcome outcome = entry.run.tick(context);
                if (outcome == null) {
                    continue;
                }
                if (outcome.success()) {
                    finish(entry, ActionStatus.SUCCEEDED, outcome.message(), outcome.data());
                } else {
                    stop(entry, context, ActionStatus.FAILED, outcome.message(), outcome.data(), false);
                }
            } catch (Exception exception) {
                logActionFailure("Concurrent CMA action {} failed", entry.action.type(), exception);
                stop(entry, context, ActionStatus.FAILED, exception.toString(), exceptionData(exception), false);
            }
        }
    }

    private Entry currentOrStartNext(ActionContext context) {
        while (true) {
            Entry next;
            synchronized (this) {
                if (active != null) {
                    return active;
                }
                UUID id = queued.pollFirst();
                if (id == null) {
                    return null;
                }
                next = entries.get(id);
                if (next == null || next.status != ActionStatus.QUEUED) {
                    continue;
                }
                next.status = ActionStatus.RUNNING;
                next.startedAt = Instant.now();
                active = next;
            }
            try {
                next.run = Objects.requireNonNull(next.action.start(context), "Action returned no run");
                return next;
            } catch (Exception exception) {
                logActionFailure("Unable to start CMA action {}", next.action.type(), exception);
                if (context != null && context.heldKeys() != null) {
                    context.heldKeys().releaseAll();
                }
                finish(next, ActionStatus.FAILED, exception.toString(), exceptionData(exception));
            }
        }
    }

    private void stop(Entry entry, ActionContext context, ActionStatus status, String message, Map<String, Object> data) {
        stop(entry, context, status, message, data, true);
    }

    private void stop(Entry entry, ActionContext context, ActionStatus status, String message,
                      Map<String, Object> data, boolean releaseHeldKeys) {
        Map<String, Object> resultData = new LinkedHashMap<>(data);
        entry.stoppingStatus = status;
        entry.stoppingMessage = message;
        entry.stoppingData = resultData;
        try {
            if (entry.run != null) {
                entry.run.cancel(context);
            }
        } catch (RuntimeException exception) {
            resultData.put("cleanupError", exception.toString());
        } finally {
            if (releaseHeldKeys && context != null && context.heldKeys() != null) {
                context.heldKeys().releaseAll();
            }
        }
        pollCleanup(entry, context, releaseHeldKeys);
    }

    private void pollCleanup(Entry entry, ActionContext context) {
        pollCleanup(entry, context, true);
    }

    private void pollCleanup(Entry entry, ActionContext context, boolean releaseHeldKeys) {
        try {
            ActionOutcome cleanup = entry.run == null ? ActionOutcome.success("No cleanup")
                    : entry.run.cancellationTick(context);
            if (cleanup == null && ++entry.cleanupTicks <= 1000) {
                return;
            }
            if (cleanup == null || !cleanup.success()) {
                entry.stoppingData.put("cleanupError", cleanup == null
                        ? "Cleanup exceeded 1000 ticks" : cleanup.message());
            }
        } catch (Exception exception) {
            entry.stoppingData.put("cleanupError", exception.toString());
        }
        if (releaseHeldKeys && context != null && context.heldKeys() != null) {
            context.heldKeys().releaseAll();
        }
        finish(entry, entry.stoppingStatus, entry.stoppingMessage, entry.stoppingData);
    }

    private void finish(Entry entry, ActionStatus status, String message, Map<String, Object> data) {
        ControlResult snapshot;
        synchronized (this) {
            entry.status = status;
            entry.finishedAt = Instant.now();
            entry.message = message == null ? "" : message;
            entry.data = data == null ? Map.of() : new LinkedHashMap<>(data);
            if (active == entry) {
                active = null;
            }
            concurrentActive.remove(entry);
            snapshot = entry.snapshot();
        }
        notifyCompletion(snapshot);
    }

    @Override
    public synchronized Optional<ControlResult> result(UUID id) {
        Entry entry = entries.get(id);
        return entry == null ? Optional.empty() : Optional.of(entry.snapshot());
    }

    @Override
    public synchronized List<ControlResult> recentResults(int limit) {
        List<Entry> values = new ArrayList<>(entries.values());
        int bounded = Math.max(0, Math.min(limit, values.size()));
        List<ControlResult> snapshots = new ArrayList<>(bounded);
        for (int index = values.size() - 1; index >= values.size() - bounded; index--) {
            snapshots.add(values.get(index).snapshot());
        }
        return Collections.unmodifiableList(snapshots);
    }

    @Override
    public boolean cancel(UUID id) {
        ControlResult cancelledSnapshot;
        synchronized (this) {
            Entry entry = entries.get(id);
            if (entry == null) {
                return false;
            }
            if (entry == active || concurrentActive.contains(entry)) {
                entry.cancelRequested = true;
                return true;
            }
            if (entry.status != ActionStatus.QUEUED) {
                return false;
            }
            queued.remove(id);
            entry.status = ActionStatus.CANCELLED;
            entry.finishedAt = Instant.now();
            entry.message = "Cancelled before execution";
            cancelledSnapshot = entry.snapshot();
        }
        notifyCompletion(cancelledSnapshot);
        return true;
    }

    @Override
    public int cancelAll() {
        List<UUID> targets = new ArrayList<>();
        synchronized (this) {
            if (active != null && !active.cancelRequested) {
                targets.add(active.id);
            }
            for (Entry entry : concurrentActive) {
                if (!entry.cancelRequested) {
                    targets.add(entry.id);
                }
            }
            targets.addAll(queued);
        }
        int cancelled = 0;
        for (UUID id : targets) {
            if (cancel(id)) {
                cancelled++;
            }
        }
        return cancelled;
    }

    @Override
    public int emergencyReset() {
        int cancelled = cancelAll();
        resetPending.set(true);
        return cancelled;
    }

    @Override
    public boolean resetPending() {
        return resetPending.get();
    }

    @Override
    public synchronized int queuedCount() {
        return queued.size();
    }

    @Override
    public synchronized Optional<ControlResult> active() {
        return active == null ? Optional.empty() : Optional.of(active.snapshot());
    }

    public synchronized boolean isControlling() {
        return active != null || !concurrentActive.isEmpty() || !queued.isEmpty();
    }

    public synchronized String activeActionType() {
        return active == null ? "" : active.action.type();
    }

    private void notifyCompletion(ControlResult result) {
        if (completionListener == null) {
            return;
        }
        try {
            completionListener.accept(result);
        } catch (RuntimeException exception) {
            LOGGER.warn("CMA completion listener failed", exception);
        }
    }

    private void trimHistory() {
        while (entries.size() > resultHistoryLimit) {
            UUID removable = null;
            for (Entry entry : entries.values()) {
                if (entry.status != ActionStatus.QUEUED && entry.status != ActionStatus.RUNNING) {
                    removable = entry.id;
                    break;
                }
            }
            if (removable == null) {
                return;
            }
            entries.remove(removable);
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
        if (value.length() > STACK_TRACE_LIMIT) {
            value = value.substring(0, STACK_TRACE_LIMIT) + "\n... stack trace truncated";
        }
        return Map.of("exceptionType", exception.getClass().getName(), "stackTrace", value);
    }

    private static final class Entry {
        private final UUID id;
        private final String source;
        private final EditionAction action;
        private final Instant submittedAt;
        private ActionStatus status = ActionStatus.QUEUED;
        private Instant startedAt;
        private Instant finishedAt;
        private String message = "";
        private Map<String, Object> data = Map.of();
        private ActionRun run;
        private volatile boolean cancelRequested;
        private int elapsedTicks;
        private ActionStatus stoppingStatus;
        private String stoppingMessage;
        private Map<String, Object> stoppingData;
        private int cleanupTicks;

        private Entry(UUID id, String source, EditionAction action, Instant submittedAt) {
            this.id = id;
            this.source = source == null || source.isBlank() ? "unknown" : source;
            this.action = action;
            this.submittedAt = submittedAt;
        }

        private ControlResult snapshot() {
            return new ControlResult(id, source, action.type(), action.describe(), status, submittedAt,
                    startedAt, finishedAt, message, Collections.unmodifiableMap(new LinkedHashMap<>(data)));
        }
    }
}

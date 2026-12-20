package com.hoyin1600p.cma.edition.benchmark;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ActionStatus;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionQueue;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchmarkActionQueueConcurrencyTest {
    @Test
    void statusAndAbortExecuteWhileBenchmarkRunIsActiveAndOtherActionsWait() {
        List<String> completedOrder = new ArrayList<>();
        ActionQueue queue = new ActionQueue(32, 1000, result -> completedOrder.add(result.actionType()));
        AtomicBoolean benchmarkAborted = new AtomicBoolean();
        AtomicBoolean otherStarted = new AtomicBoolean();

        UUID runId = queue.submit("test", new StubAction("benchmark.run", context -> new ActionRun() {
            @Override
            public ActionOutcome tick(ActionContext tickContext) {
                return benchmarkAborted.get() ? ActionOutcome.success("Benchmark stopped") : null;
            }
        }));

        // First tick starts benchmark.run and keeps it active.
        queue.tick(null);
        assertEquals(ActionStatus.RUNNING, queue.result(runId).orElseThrow().status());

        UUID otherId = queue.submit("test", new StubAction("state.get", context -> {
            otherStarted.set(true);
            return ActionRun.completed(ActionOutcome.success("state"));
        }));
        UUID statusId = queue.submit("test", new StubAction("benchmark.status", context ->
                ActionRun.completed(ActionOutcome.success("status ok", Map.of("running", true)))));
        UUID abortId = queue.submit("test", new StubAction("benchmark.abort", context -> {
            benchmarkAborted.set(true);
            return ActionRun.completed(ActionOutcome.success("aborted"));
        }));

        // Next tick runs benchmark.status and benchmark.abort concurrently while keeping state.get queued.
        queue.tick(null);

        assertEquals(ActionStatus.SUCCEEDED, queue.result(statusId).orElseThrow().status());
        assertEquals(ActionStatus.SUCCEEDED, queue.result(abortId).orElseThrow().status());
        assertTrue(benchmarkAborted.get());
        assertEquals(ActionStatus.SUCCEEDED, queue.result(runId).orElseThrow().status());
        assertFalse(otherStarted.get());
        assertEquals(ActionStatus.QUEUED, queue.result(otherId).orElseThrow().status());
        assertEquals(List.of("benchmark.status", "benchmark.abort", "benchmark.run"), completedOrder);

        // Following tick now executes the normal queued action.
        queue.tick(null);
        assertTrue(otherStarted.get());
        assertEquals(ActionStatus.SUCCEEDED, queue.result(otherId).orElseThrow().status());
    }

    @Test
    void statusRunsAndCompletesEvenWhenBenchmarkRunNeverStops() {
        ActionQueue queue = new ActionQueue(32, 1000, null);
        UUID runId = queue.submit("test", new StubAction("benchmark.run", context -> tickContext -> null));
        queue.tick(null);
        assertEquals(ActionStatus.RUNNING, queue.result(runId).orElseThrow().status());

        UUID statusId = queue.submit("test", new StubAction("benchmark.status", context ->
                ActionRun.completed(ActionOutcome.success("live"))));
        queue.tick(null);

        assertEquals(ActionStatus.SUCCEEDED, queue.result(statusId).orElseThrow().status());
        assertEquals(ActionStatus.RUNNING, queue.result(runId).orElseThrow().status());
        assertTrue(queue.active().isPresent());
        assertEquals("benchmark.run", queue.active().get().actionType());
    }

    @Test
    void cancelAllCancelsActiveAndInFlightConcurrentActions() {
        ActionQueue queue = new ActionQueue(32, 1000, null);
        UUID runId = queue.submit("test", new StubAction("benchmark.run", context -> tickContext -> null));
        queue.tick(null);

        UUID slowStatusId = queue.submit("test", new StubAction("benchmark.status", context -> tickContext -> null));
        UUID queuedId = queue.submit("test", new StubAction("state.get", context ->
                ActionRun.completed(ActionOutcome.success("queued"))));
        queue.tick(null);

        assertEquals(ActionStatus.RUNNING, queue.result(runId).orElseThrow().status());
        assertEquals(ActionStatus.RUNNING, queue.result(slowStatusId).orElseThrow().status());
        assertEquals(ActionStatus.QUEUED, queue.result(queuedId).orElseThrow().status());

        int cancelled = queue.cancelAll();
        assertEquals(3, cancelled);

        queue.tick(null);
        assertEquals(ActionStatus.CANCELLED, statusOf(queue, runId));
        assertEquals(ActionStatus.CANCELLED, statusOf(queue, slowStatusId));
        assertEquals(ActionStatus.CANCELLED, statusOf(queue, queuedId));
        assertFalse(queue.isControlling());
    }

    private static ActionStatus statusOf(ActionQueue queue, UUID id) {
        return queue.result(id).map(ControlResult::status).orElseThrow();
    }

    private record StubAction(String type, Starter starter) implements EditionAction {
        @FunctionalInterface
        interface Starter {
            ActionRun start(ActionContext context);
        }

        @Override
        public String describe() {
            return type;
        }

        @Override
        public ActionRun start(ActionContext context) {
            return starter.start(context);
        }
    }
}

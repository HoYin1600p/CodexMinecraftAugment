package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SequentialActionTest {
    private final List<String> started = new ArrayList<>();

    private EditionAction step(String name, ActionOutcome outcome, int ticks) {
        return new SimpleAction(name, name, context -> {
            started.add(name);
            return new ActionRun() {
                private int elapsed;

                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    return ++elapsed >= ticks ? outcome : null;
                }
            };
        });
    }

    @Test
    void stepsRunInOrderAndEachKeepsItsDataUnderItsKey() throws Exception {
        SequentialAction action = new SequentialAction("screen.connect", "Connect and wait", List.of(
                new SequentialAction.Step("screen_connect", step("connect", ActionOutcome.success("Requested", Map.of("port", 25565)), 1)),
                new SequentialAction.Step("wait_world", step("wait", ActionOutcome.success("Ready", Map.of("elapsedTicks", 2)), 2))));

        ActionRun run = action.start(null);
        assertNull(run.tick(null));
        assertEquals(List.of("connect", "wait"), started);
        assertNull(run.tick(null));
        ActionOutcome outcome = run.tick(null);

        assertTrue(outcome.success());
        assertEquals("Ready", outcome.message());
        assertEquals(Map.of("screen_connect", Map.of("port", 25565), "wait_world", Map.of("elapsedTicks", 2)), outcome.data());
    }

    @Test
    void theFirstFailureEndsTheSequence() throws Exception {
        SequentialAction action = new SequentialAction("screen.connect", "Connect and wait", List.of(
                new SequentialAction.Step("screen_connect", step("connect", ActionOutcome.failure("Refused"), 1)),
                new SequentialAction.Step("wait_world", step("wait", ActionOutcome.success("Ready"), 1))));

        ActionOutcome outcome = action.start(null).tick(null);

        assertFalse(outcome.success());
        assertEquals("Refused", outcome.message());
        assertEquals(List.of("connect"), started);
    }

    @Test
    void aThrowingSecondStepStartDoesNotCancelTheCompletedFirstStep() throws Exception {
        AtomicBoolean firstCancelled = new AtomicBoolean();
        EditionAction first = new SimpleAction("first", "first", context -> new ActionRun() {
            @Override
            public ActionOutcome tick(ActionContext tickContext) {
                return ActionOutcome.success("First done");
            }

            @Override
            public void cancel(ActionContext cancelContext) {
                firstCancelled.set(true);
            }
        });
        EditionAction second = new SimpleAction("second", "second", context -> {
            throw new IllegalStateException("Cannot start second step");
        });
        SequentialAction action = new SequentialAction("seq", "Sequence", List.of(
                new SequentialAction.Step("first", first),
                new SequentialAction.Step("second", second)));

        ActionRun run = action.start(null);
        assertThrows(IllegalStateException.class, () -> run.tick(null));
        assertFalse(run.managesTimeout());
        run.cancel(null);
        assertFalse(firstCancelled.get());
        assertTrue(run.cancellationTick(null).success());
    }

    @Test
    void managesTimeoutDelegatesToTheCurrentStep() throws Exception {
        EditionAction unmanaged = step("first", ActionOutcome.success("Done"), 1);
        EditionAction managed = new SimpleAction("second", "second", context -> new ActionRun() {
            @Override
            public ActionOutcome tick(ActionContext tickContext) {
                return ActionOutcome.success("Done");
            }

            @Override
            public boolean managesTimeout() {
                return true;
            }
        });
        SequentialAction action = new SequentialAction("seq", "Sequence", List.of(
                new SequentialAction.Step("first", unmanaged),
                new SequentialAction.Step("second", managed)));

        ActionRun run = action.start(null);
        assertFalse(run.managesTimeout());
        assertNull(run.tick(null));
        assertTrue(run.managesTimeout());
    }
}

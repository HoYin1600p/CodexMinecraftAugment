package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.api.*;
import com.hoyin1600p.cma.control.ControlContext;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AuthorizedControlActionTest {
    @Test void revokedQueuedActionNeverStartsAndRearmingDoesNotRestoreOldEpoch() throws Exception {
        AtomicInteger epoch = new AtomicInteger(1), starts = new AtomicInteger();
        ControlAction delegate = action(starts, new AtomicInteger());
        ControlAction authorized = new AuthorizedControlAction(delegate, () -> epoch.get() == 1);
        epoch.set(3); // disarm and re-arm happened after admission
        assertFalse(authorized.start(null).tick(null).success());
        assertEquals(0, starts.get());
    }
    @Test void activeRevocationFailsAndCleanupCanTakeMultipleTicksThroughWrappers() throws Exception {
        AtomicInteger epoch = new AtomicInteger(1), starts = new AtomicInteger(), polls = new AtomicInteger();
        ActionExecution execution = new TimedControlAction(
                new AuthorizedControlAction(action(starts, polls), () -> epoch.get() == 1), 100).start(null);
        assertNull(execution.tick(null));
        epoch.incrementAndGet();
        assertThrows(IllegalStateException.class, () -> execution.tick(null));
        execution.cancel(null);
        assertNull(execution.cancellationTick(null));
        assertNull(execution.cancellationTick(null));
        assertTrue(execution.cancellationTick(null).success());
    }
    private ControlAction action(AtomicInteger starts, AtomicInteger polls) {
        return new ControlAction() {
            public String type() { return "test"; }
            public String describe() { return "test"; }
            public ActionExecution start(ControlContext context) {
                starts.incrementAndGet();
                return new ActionExecution() {
                    public ActionOutcome tick(ControlContext ctx) { return null; }
                    public ActionOutcome cancellationTick(ControlContext ctx) {
                        return polls.incrementAndGet() < 3 ? null : ActionOutcome.success("clean");
                    }
                };
            }
        };
    }
}

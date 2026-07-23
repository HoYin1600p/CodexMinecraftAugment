package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimedControlActionTest {
    @Test
    void cancelsDelegateAndFailsAfterRequestTimeout() throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean();
        ControlAction delegate = new ControlAction() {
            @Override
            public String type() {
                return "test";
            }

            @Override
            public String describe() {
                return "never completes";
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return new ActionExecution() {
                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        return null;
                    }

                    @Override
                    public void cancel(ControlContext cancelContext) {
                        cancelled.set(true);
                    }
                };
            }
        };
        ActionExecution execution = new TimedControlAction(delegate, 2).start(null);

        assertNull(execution.tick(null));
        assertNull(execution.tick(null));
        ActionOutcome timeout = execution.tick(null);

        assertFalse(timeout.success());
        assertTrue(cancelled.get());
        assertEquals(2, timeout.data().get("timeoutTicks"));
    }
}

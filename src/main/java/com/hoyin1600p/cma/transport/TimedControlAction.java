package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;

import java.util.Map;
import java.util.Objects;

final class TimedControlAction implements ControlAction {
    private final ControlAction delegate;
    private final int timeoutTicks;

    TimedControlAction(ControlAction delegate, int timeoutTicks) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        if (timeoutTicks < 1) {
            throw new IllegalArgumentException("timeoutTicks must be positive");
        }
        this.timeoutTicks = timeoutTicks;
    }

    @Override
    public String type() {
        return delegate.type();
    }

    @Override
    public String describe() {
        return delegate.describe() + " [bridge timeout=" + timeoutTicks + " ticks]";
    }

    @Override
    public ActionExecution start(ControlContext context) throws Exception {
        ActionExecution execution = delegate.start(context);
        return new ActionExecution() {
            private int elapsedTicks;
            private boolean cancellationStarted;

            @Override
            public ActionOutcome tick(ControlContext tickContext) throws Exception {
                if (elapsedTicks++ >= timeoutTicks) {
                    cancel(tickContext);
                    return new ActionOutcome(
                            false,
                            "Bridge request exceeded its timeout",
                            Map.of("timeoutTicks", timeoutTicks, "elapsedTicks", elapsedTicks)
                    );
                }
                return execution.tick(tickContext);
            }

            @Override
            public void cancel(ControlContext cancelContext) {
                if (!cancellationStarted) {
                    cancellationStarted = true;
                    execution.cancel(cancelContext);
                }
            }

            @Override
            public ActionOutcome cancellationTick(ControlContext context) throws Exception {
                return execution.cancellationTick(context);
            }
        };
    }
}

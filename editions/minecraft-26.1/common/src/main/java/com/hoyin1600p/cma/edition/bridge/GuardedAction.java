package com.hoyin1600p.cma.edition.bridge;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;

import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Applies the bridge request timeout and, for mutations, re-checks bridge authorization on the client thread
 * so disarming or resetting revokes work that was already admitted.
 */
final class GuardedAction implements EditionAction {
    private final EditionAction delegate;
    private final int timeoutTicks;
    private final BooleanSupplier authorized;

    GuardedAction(EditionAction delegate, int timeoutTicks, BooleanSupplier authorized) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        if (timeoutTicks < 1) {
            throw new IllegalArgumentException("timeoutTicks must be positive");
        }
        this.timeoutTicks = timeoutTicks;
        this.authorized = authorized;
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
    public ActionRun start(ActionContext context) throws Exception {
        if (authorized != null && !authorized.getAsBoolean()) {
            return ActionRun.completed(ActionOutcome.failure("Bridge authorization was revoked"));
        }
        ActionRun run = delegate.start(context);
        boolean savingLifecycle = delegate.type().equals("client.quit") || delegate.type().equals("client.disconnect");
        return new ActionRun() {
            private int elapsedTicks;

            @Override
            public ActionOutcome tick(ActionContext tickContext) throws Exception {
                if (elapsedTicks++ >= timeoutTicks) {
                    return new ActionOutcome(false, "Bridge request exceeded its timeout",
                            Map.of("timeoutTicks", timeoutTicks, "elapsedTicks", elapsedTicks));
                }
                if (authorized != null && !savingLifecycle && !authorized.getAsBoolean()) {
                    return ActionOutcome.failure("Bridge authorization was revoked");
                }
                return run.tick(tickContext);
            }

            @Override
            public void cancel(ActionContext cancelContext) {
                run.cancel(cancelContext);
            }

            @Override
            public ActionOutcome cancellationTick(ActionContext cancelContext) throws Exception {
                return run.cancellationTick(cancelContext);
            }

            @Override
            public boolean managesTimeout() {
                return run.managesTimeout();
            }
        };
    }
}

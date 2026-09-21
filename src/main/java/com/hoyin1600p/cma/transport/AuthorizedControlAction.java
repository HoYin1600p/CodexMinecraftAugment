package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.api.*;
import com.hoyin1600p.cma.control.ControlContext;
import java.util.function.BooleanSupplier;

/** Revalidates an admission lease on the client thread, including after disarm/re-arm. */
final class AuthorizedControlAction implements ControlAction {
    private final ControlAction delegate;
    private final BooleanSupplier authorized;
    AuthorizedControlAction(ControlAction delegate, BooleanSupplier authorized) {
        this.delegate = delegate;
        this.authorized = authorized;
    }
    public String type() { return delegate.type(); }
    public String describe() { return delegate.describe(); }
    public ActionExecution start(ControlContext context) throws Exception {
        if (!authorized.getAsBoolean()) return ignored -> ActionOutcome.failure("Bridge authorization was revoked");
        ActionExecution execution = delegate.start(context);
        return new ActionExecution() {
            public ActionOutcome tick(ControlContext ctx) throws Exception {
                // A standalone lifecycle action already admitted at start may finish saving after
                // its own logout revokes the bridge epoch. Explicit cancellation still applies.
                boolean savingLifecycle = delegate.type().equals("client_quit") || delegate.type().equals("client_disconnect");
                if (!savingLifecycle && !authorized.getAsBoolean()) throw new IllegalStateException("Bridge authorization was revoked");
                return execution.tick(ctx);
            }
            public void cancel(ControlContext ctx) { execution.cancel(ctx); }
            public ActionOutcome cancellationTick(ControlContext ctx) throws Exception {
                return execution.cancellationTick(ctx);
            }
        };
    }
}

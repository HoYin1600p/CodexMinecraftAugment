package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.api.*;

/** Owner metadata is never part of the action description or persisted result. */
final class OwnedControlAction implements ControlAction {
    private final ControlAction delegate;
    private final ControlOwnership ownership;
    private final String token;
    private final boolean readOnly;
    OwnedControlAction(ControlAction delegate, ControlOwnership ownership, String token, boolean readOnly) {
        this.delegate=delegate; this.ownership=ownership; this.token=token; this.readOnly=readOnly;
    }
    public String type() { return delegate.type(); }
    boolean readOnly() { return readOnly; }
    public String describe() { return delegate.describe(); }
    public ActionExecution start(ControlContext context) throws Exception {
        ownership.require(token,readOnly);
        ActionExecution execution=delegate.start(context);
        return new ActionExecution() {
            public ActionOutcome tick(ControlContext ctx) throws Exception {
                if (!type().equals("client.quit") && !type().equals("client.disconnect")) ownership.require(token,readOnly);
                return execution.tick(ctx);
            }
            public void cancel(ControlContext ctx) { execution.cancel(ctx); }
            public ActionOutcome cancellationTick(ControlContext ctx) throws Exception { return execution.cancellationTick(ctx); }
        };
    }
}

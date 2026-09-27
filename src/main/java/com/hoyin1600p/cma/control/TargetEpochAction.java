package com.hoyin1600p.cma.control;
import com.hoyin1600p.cma.api.*;
/** Admission snapshots are not authority: validate the target again on the client thread. */
public record TargetEpochAction(ControlAction delegate, long screenEpoch) implements ControlAction {
    public String type() {return delegate.type();}
    public String describe() {return delegate.describe();}
    public ActionExecution start(ControlContext context) throws Exception {
        if(BackgroundInput.currentScreenEpoch(context.minecraft())!=screenEpoch || context.minecraft().getOverlay()!=null) throw new IllegalStateException("Stale screen epoch or covering overlay; observe again before acting");
        return delegate.start(context);
    }
}

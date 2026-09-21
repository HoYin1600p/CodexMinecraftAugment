package com.hoyin1600p.cma.api;

import com.hoyin1600p.cma.control.ControlContext;

public interface ActionExecution {
    /** Returns null while the action is still running. */
    ActionOutcome tick(ControlContext context) throws Exception;

    default void cancel(ControlContext context) {
    }

    /** Poll bounded cleanup after cancel has been called once. Null means cleanup is still running. */
    default ActionOutcome cancellationTick(ControlContext context) throws Exception {
        return ActionOutcome.success("Cleanup completed");
    }
}

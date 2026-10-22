package com.hoyin1600p.cma.edition.control;

import com.hoyin1600p.cma.api.ActionOutcome;

public interface ActionRun {
    /** Returns null while the action is still running. */
    ActionOutcome tick(ActionContext context) throws Exception;

    /** Releases anything the action owns; called once when it is cancelled, fails or times out. */
    default void cancel(ActionContext context) {
    }

    /** Polls declared cleanup after cancel; ordinary actions finish immediately. */
    default ActionOutcome cancellationTick(ActionContext context) throws Exception {
        return ActionOutcome.success("Cleanup complete");
    }

    /** Bounded composite runs enforce their own per-step deadlines. */
    default boolean managesTimeout() {
        return false;
    }

    static ActionRun completed(ActionOutcome outcome) {
        return context -> outcome;
    }
}

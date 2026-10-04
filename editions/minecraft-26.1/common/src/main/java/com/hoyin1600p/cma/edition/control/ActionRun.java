package com.hoyin1600p.cma.edition.control;

import com.hoyin1600p.cma.api.ActionOutcome;

public interface ActionRun {
    /** Returns null while the action is still running. */
    ActionOutcome tick(ActionContext context) throws Exception;

    /** Releases anything the action owns; called once when it is cancelled, fails or times out. */
    default void cancel(ActionContext context) {
    }

    static ActionRun completed(ActionOutcome outcome) {
        return context -> outcome;
    }
}

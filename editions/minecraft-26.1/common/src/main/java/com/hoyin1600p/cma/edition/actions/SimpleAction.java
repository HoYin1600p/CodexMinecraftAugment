package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;

record SimpleAction(String type, String describe, Starter starter) implements EditionAction {
    @FunctionalInterface
    interface Starter {
        ActionRun start(ActionContext context) throws Exception;
    }

    @FunctionalInterface
    interface Immediate {
        ActionOutcome run(ActionContext context) throws Exception;
    }

    static SimpleAction immediate(String type, String describe, Immediate body) {
        return new SimpleAction(type, describe, context -> ActionRun.completed(body.run(context)));
    }

    @Override
    public ActionRun start(ActionContext context) throws Exception {
        return starter.start(context);
    }
}

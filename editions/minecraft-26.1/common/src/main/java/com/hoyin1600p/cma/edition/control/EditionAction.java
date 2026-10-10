package com.hoyin1600p.cma.edition.control;

/** One queued unit of client work. {@link #start} and every {@link ActionRun} call run on the client thread. */
public interface EditionAction {
    String type();

    String describe();

    ActionRun start(ActionContext context) throws Exception;
}

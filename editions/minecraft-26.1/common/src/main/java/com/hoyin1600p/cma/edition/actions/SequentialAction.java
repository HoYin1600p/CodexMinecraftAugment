package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs actions one after the other as one action and stops at the first failure, which becomes the result. Each
 * step's data is kept under its result key, the Forge edition's step type (for example {@code wait_world}).
 */
final class SequentialAction implements EditionAction {
    record Step(String resultKey, EditionAction action) {
    }

    private final String type;
    private final String description;
    private final List<Step> steps;

    SequentialAction(String type, String description, List<Step> steps) {
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("A sequential action needs at least one step");
        }
        this.type = type;
        this.description = description;
        this.steps = List.copyOf(steps);
    }

    @Override
    public String type() {
        return type;
    }

    @Override
    public String describe() {
        return description;
    }

    @Override
    public ActionRun start(ActionContext context) throws Exception {
        ActionRun first = steps.get(0).action().start(context);
        return new ActionRun() {
            private final Map<String, Object> data = new LinkedHashMap<>();
            private int index;
            private ActionRun current = first;

            @Override
            public ActionOutcome tick(ActionContext tickContext) throws Exception {
                ActionOutcome outcome = current.tick(tickContext);
                if (outcome == null) {
                    return null;
                }
                data.put(steps.get(index).resultKey(), outcome.data());
                if (!outcome.success() || index == steps.size() - 1) {
                    return new ActionOutcome(outcome.success(), outcome.message(), data);
                }
                index++;
                current = null;
                current = steps.get(index).action().start(tickContext);
                return null;
            }

            @Override
            public void cancel(ActionContext cancelContext) {
                if (current != null) {
                    current.cancel(cancelContext);
                }
            }

            @Override
            public ActionOutcome cancellationTick(ActionContext cancelContext) throws Exception {
                return current == null ? ActionOutcome.success("Cleanup complete") : current.cancellationTick(cancelContext);
            }

            @Override
            public boolean managesTimeout() {
                return current != null && current.managesTimeout();
            }
        };
    }
}

package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Runs actions one after the other as one action; stops at the first failure, which becomes the result. */
public final class SequentialAction implements ControlAction {
    private final String type;
    private final String description;
    private final List<ControlAction> steps;

    public SequentialAction(String type, String description, List<ControlAction> steps) {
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
    public ActionExecution start(ControlContext context) throws Exception {
        return new ActionExecution() {
            private final Map<String, Object> data = new LinkedHashMap<>();
            private int index;
            private ActionExecution current = steps.get(0).start(context);

            @Override
            public ActionOutcome tick(ControlContext tickContext) throws Exception {
                ActionOutcome outcome = current.tick(tickContext);
                if (outcome == null) {
                    return null;
                }
                data.put(steps.get(index).type(), outcome.data());
                if (!outcome.success() || index == steps.size() - 1) {
                    return new ActionOutcome(outcome.success(), outcome.message(), data);
                }
                index++;
                current = steps.get(index).start(tickContext);
                return null;
            }

            @Override
            public void cancel(ControlContext cancelContext) {
                current.cancel(cancelContext);
            }

            @Override
            public ActionOutcome cancellationTick(ControlContext cancelContext) throws Exception {
                return current.cancellationTick(cancelContext);
            }
        };
    }
}

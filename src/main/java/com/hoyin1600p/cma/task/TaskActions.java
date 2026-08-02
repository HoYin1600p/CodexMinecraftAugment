package com.hoyin1600p.cma.task;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;

public final class TaskActions {
    private TaskActions() {
    }

    public static ControlAction begin(TaskContract contract) {
        return immediate("task_begin", "Begin guarded task " + contract.name(), context ->
                ActionOutcome.success("Task preflight passed", CodexMinecraftAugment.tasks().begin(
                        context.minecraft(), contract)));
    }

    public static ControlAction status() {
        return immediate("task_status", "Inspect active task contract", context ->
                ActionOutcome.success("Inspected task status", CodexMinecraftAugment.tasks().status(context.minecraft())));
    }

    public static ControlAction complete() {
        return immediate("task_complete", "Verify and complete active task", context ->
                ActionOutcome.success("Task completion contract passed", CodexMinecraftAugment.tasks().complete(
                        context.minecraft())));
    }

    public static ControlAction abort(String reason) {
        return immediate("task_abort", "Abort active task", context ->
                ActionOutcome.success("Aborted active task", CodexMinecraftAugment.tasks().abort(
                        context.minecraft(), reason)));
    }

    private static ControlAction immediate(String type, String description, Operation operation) {
        return new ControlAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return description;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> operation.run(tickContext);
            }
        };
    }

    @FunctionalInterface
    private interface Operation {
        ActionOutcome run(ControlContext context);
    }
}

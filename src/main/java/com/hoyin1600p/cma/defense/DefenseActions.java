package com.hoyin1600p.cma.defense;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;

public final class DefenseActions {
    private DefenseActions() {
    }

    public static ControlAction start(DefenseService.Config config) {
        return immediate("defense.start", "Arm bounded survival defense", context ->
                ActionOutcome.success("Armed bounded survival defense", CodexMinecraftAugment.defense().start(
                        context.minecraft(), context.inputs(), config)));
    }

    public static ControlAction status() {
        return immediate("defense.status", "Inspect survival defense", context ->
                ActionOutcome.success("Inspected survival defense", CodexMinecraftAugment.defense().status(
                        context.minecraft())));
    }

    public static ControlAction panic() {
        return immediate("defense.panic", "Trigger configured emergency defense", context ->
                ActionOutcome.success("Triggered emergency defense", CodexMinecraftAugment.defense().panic(
                        context.minecraft(), context.inputs())));
    }

    public static ControlAction stop(String reason) {
        return immediate("defense.stop", "Disarm survival defense", context ->
                ActionOutcome.success("Disarmed survival defense", CodexMinecraftAugment.defense().stop(
                        context.minecraft(), context.inputs(), reason)));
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

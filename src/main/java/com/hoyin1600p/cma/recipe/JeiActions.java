package com.hoyin1600p.cma.recipe;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;

import java.util.Map;

/** No JEI types here: the optional plugin installs the backend when JEI is ready. */
public final class JeiActions {
    private static volatile Backend backend;

    private JeiActions() { }

    public interface Backend {
        Map<String, Object> execute(String operation, String category, String item, String role,
                                    String filter, int offset, int limit, boolean includeHidden);
    }

    static void install(Backend value) { backend = value; }

    public static ControlAction action(String operation, String category, String item, String role,
                                       String filter, int offset, int limit, boolean includeHidden) {
        if (offset < 0 || offset > 1_000_000 || limit < 1 || limit > 512) {
            throw new IllegalArgumentException("JEI offset must be 0..1000000 and limit 1..512");
        }
        if (!role.equals("input") && !role.equals("output") && !role.equals("catalyst")) {
            throw new IllegalArgumentException("JEI role must be input, output, or catalyst");
        }
        return new ControlAction() {
            public String type() { return "jei_" + operation; }
            public String describe() { return "JEI runtime " + operation; }
            public ActionExecution start(ControlContext context) {
                return current -> {
                    Backend available = backend;
                    if (available == null) {
                        if (operation.equals("status")) {
                            return ActionOutcome.success("JEI runtime unavailable", Map.of("available", false));
                        }
                        return ActionOutcome.failure("JEI runtime is unavailable; install a compatible JEI and load a world");
                    }
                    try {
                        return ActionOutcome.success("JEI runtime " + operation,
                                available.execute(operation, category, item, role, filter, offset, limit, includeHidden));
                    } catch (LinkageError incompatibleApi) {
                        return ActionOutcome.failure("Installed JEI API is incompatible with this CMA adapter: "
                                + incompatibleApi.getClass().getSimpleName());
                    }
                };
            }
        };
    }
}

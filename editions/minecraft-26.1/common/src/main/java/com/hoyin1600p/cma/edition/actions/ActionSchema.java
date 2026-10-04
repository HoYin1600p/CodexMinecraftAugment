package com.hoyin1600p.cma.edition.actions;

import java.util.List;

/** Serialized by the bridge exactly like the Forge edition's BridgeActionSchemas.ActionSchema. */
public record ActionSchema(
        String name,
        String category,
        boolean readOnly,
        String summary,
        List<ArgumentSchema> arguments,
        boolean additionalArgumentsIgnored,
        String focusRequirement
) {
    public ActionSchema {
        arguments = List.copyOf(arguments);
    }
}

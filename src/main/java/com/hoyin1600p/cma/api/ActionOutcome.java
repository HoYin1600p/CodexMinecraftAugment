package com.hoyin1600p.cma.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record ActionOutcome(boolean success, String message, Map<String, Object> data) {
    public ActionOutcome {
        message = message == null ? "" : message;
        data = data == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(data));
    }

    public static ActionOutcome success(String message) {
        return new ActionOutcome(true, message, Collections.emptyMap());
    }

    public static ActionOutcome success(String message, Map<String, Object> data) {
        return new ActionOutcome(true, message, data);
    }

    public static ActionOutcome failure(String message) {
        return new ActionOutcome(false, message, Collections.emptyMap());
    }
}

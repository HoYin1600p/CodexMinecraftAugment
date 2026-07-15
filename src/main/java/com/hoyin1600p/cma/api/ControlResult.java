package com.hoyin1600p.cma.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record ControlResult(
        UUID id,
        String source,
        String actionType,
        String description,
        ActionStatus status,
        Instant submittedAt,
        Instant startedAt,
        Instant finishedAt,
        String message,
        Map<String, Object> data
) {
}

package com.hoyin1600p.cma.api;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record ControlRequest(UUID id, String source, Instant submittedAt, ControlAction action) {
    public ControlRequest {
        Objects.requireNonNull(id, "id");
        source = source == null || source.isBlank() ? "unknown" : source;
        Objects.requireNonNull(submittedAt, "submittedAt");
        Objects.requireNonNull(action, "action");
    }

    public static ControlRequest create(String source, ControlAction action) {
        return new ControlRequest(UUID.randomUUID(), source, Instant.now(), action);
    }
}

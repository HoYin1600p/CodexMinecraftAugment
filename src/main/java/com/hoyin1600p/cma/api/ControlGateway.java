package com.hoyin1600p.cma.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Stable entry point for future local transports. Implementations must be thread-safe. */
public interface ControlGateway {
    UUID submit(String source, ControlAction action);

    List<UUID> submitBatch(String source, List<? extends ControlAction> actions);

    Optional<ControlResult> result(UUID id);

    List<ControlResult> recentResults(int limit);

    boolean cancel(UUID id);

    int cancelAll();

    default int emergencyReset() {
        return cancelAll();
    }

    int queuedCount();

    Optional<ControlResult> active();
}

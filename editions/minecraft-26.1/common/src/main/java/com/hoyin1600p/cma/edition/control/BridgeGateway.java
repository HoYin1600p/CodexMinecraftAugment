package com.hoyin1600p.cma.edition.control;

import com.hoyin1600p.cma.api.ControlResult;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The thread-safe boundary between bridge worker threads and the client-thread action queue. */
public interface BridgeGateway {
    UUID submit(String source, EditionAction action);

    Optional<ControlResult> result(UUID id);

    List<ControlResult> recentResults(int limit);

    boolean cancel(UUID id);

    int cancelAll();

    /** Cancels everything and asks the client thread to release all held input on its next tick. */
    int emergencyReset();

    boolean resetPending();

    int queuedCount();

    Optional<ControlResult> active();
}

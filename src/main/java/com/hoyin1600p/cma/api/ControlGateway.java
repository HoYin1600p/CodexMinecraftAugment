package com.hoyin1600p.cma.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Stable entry point for future local transports. Implementations must be thread-safe. */
public interface ControlGateway {
    UUID submit(String source, ControlAction action);

    default UUID submitOwned(String source, ControlAction action, String leaseToken, boolean readOnly) {
        return submit(source, action);
    }

    default java.util.Map<String,Object> controlSession() { return java.util.Map.of("supported", false); }
    default java.util.Map<String,Object> claimControl(String ownerId, String requestId) { throw new IllegalStateException("Background control unsupported"); }
    default java.util.Map<String,Object> renewControl(String token) { throw new IllegalStateException("Background control unsupported"); }
    default java.util.Map<String,Object> releaseControl(String token) { throw new IllegalStateException("Background control unsupported"); }
    default boolean controlLeaseValid(String token) { return token == null || token.isEmpty(); }

    List<UUID> submitBatch(String source, List<? extends ControlAction> actions);

    Optional<ControlResult> result(UUID id);

    List<ControlResult> recentResults(int limit);

    boolean cancel(UUID id);

    int cancelAll();

    default int emergencyReset() {
        return cancelAll();
    }

    default boolean resetPending() { return false; }

    int queuedCount();

    Optional<ControlResult> active();
}

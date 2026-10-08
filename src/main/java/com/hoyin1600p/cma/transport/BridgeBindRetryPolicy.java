package com.hoyin1600p.cma.transport;

import java.net.BindException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

final class BridgeBindRetryPolicy {
    static final List<Duration> RETRY_DELAYS = List.of(
            Duration.ofSeconds(2),
            Duration.ofSeconds(5),
            Duration.ofSeconds(10),
            Duration.ofSeconds(20),
            Duration.ofSeconds(30),
            Duration.ofSeconds(60)
    );

    private BridgeBindRetryPolicy() {
    }

    static boolean isPortConflict(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof BindException) {
                return true;
            }
        }
        return false;
    }

    static Optional<Duration> delayAfterFailedAttempts(int failedAttempts) {
        if (failedAttempts < 1 || failedAttempts > RETRY_DELAYS.size()) {
            return Optional.empty();
        }
        return Optional.of(RETRY_DELAYS.get(failedAttempts - 1));
    }
}

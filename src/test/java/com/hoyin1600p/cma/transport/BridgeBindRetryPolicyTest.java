package com.hoyin1600p.cma.transport;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.BindException;
import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeBindRetryPolicyTest {
    @Test
    void recognisesADirectOrWrappedBindException() {
        assertTrue(BridgeBindRetryPolicy.isPortConflict(new BindException("Address already in use")));
        assertTrue(BridgeBindRetryPolicy.isPortConflict(
                new UncheckedIOException(new BindException("Address already in use"))));
    }

    @Test
    void doesNotRetryOtherStartupFailures() {
        assertFalse(BridgeBindRetryPolicy.isPortConflict(new IOException("token unreadable")));
        assertFalse(BridgeBindRetryPolicy.isPortConflict(new IllegalStateException("not initialized")));
        assertFalse(BridgeBindRetryPolicy.isPortConflict(null));
    }

    @Test
    void backsOffThenGivesUpAfterTheLastDelay() {
        assertEquals(Optional.of(Duration.ofSeconds(2)), BridgeBindRetryPolicy.delayAfterFailedAttempts(1));
        assertEquals(Optional.of(Duration.ofSeconds(60)),
                BridgeBindRetryPolicy.delayAfterFailedAttempts(BridgeBindRetryPolicy.RETRY_DELAYS.size()));
        assertTrue(BridgeBindRetryPolicy.delayAfterFailedAttempts(BridgeBindRetryPolicy.RETRY_DELAYS.size() + 1).isEmpty());
        assertTrue(BridgeBindRetryPolicy.delayAfterFailedAttempts(0).isEmpty());
    }
}

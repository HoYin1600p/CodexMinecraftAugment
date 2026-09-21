package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class RenderHoverLeaseTest {
    @AfterEach void cleanup() { RenderHoverLease.clear(); }

    @Test void holdsAcrossEventDispatchAndRestoresNestedModifiers() {
        try (var lease = RenderHoverLease.acquire(1, 100, 200, () -> true)) {
            assertTrue(SyntheticScreenModifiers.shiftDown());
            SyntheticScreenModifiers.withModifiers(2, () -> {
                assertTrue(SyntheticScreenModifiers.shiftDown());
                assertTrue(SyntheticScreenModifiers.controlDown());
                return true;
            });
            assertTrue(SyntheticScreenModifiers.shiftDown());
            assertFalse(SyntheticScreenModifiers.controlDown());
            assertEquals(100.0, RenderHoverLease.mouseX());
            assertEquals(200.0, RenderHoverLease.mouseY());
        }
        assertFalse(SyntheticScreenModifiers.shiftDown());
        assertNull(RenderHoverLease.mouseX());
        assertNull(RenderHoverLease.mouseY());
    }

    @Test void guardInvalidationImmediatelyReleasesAllOverrides() {
        AtomicBoolean valid = new AtomicBoolean(true);
        var lease = RenderHoverLease.acquire(7, 1, 2, valid::get);
        valid.set(false);
        assertEquals(0, RenderHoverLease.modifiers());
        assertFalse(lease.valid());
        assertNull(RenderHoverLease.mouseX());
    }

    @Test void deadlineExpiresWithoutAnActionTick() {
        AtomicLong time = new AtomicLong(50);
        var lease = RenderHoverLease.acquire(1, 1, 2, () -> true, time::get, 10);
        time.set(59); assertTrue(lease.valid());
        time.set(60); assertEquals(0, RenderHoverLease.modifiers());
        assertFalse(lease.valid());
    }

    @Test void workerThreadsCannotSeeRenderOverrides() throws Exception {
        try (var lease = RenderHoverLease.acquire(7, 1, 2, () -> true)) {
            AtomicBoolean clean = new AtomicBoolean();
            Thread worker = new Thread(() -> clean.set(RenderHoverLease.modifiers() == 0
                    && RenderHoverLease.mouseX() == null && !lease.valid()));
            worker.start(); worker.join();
            assertTrue(clean.get()); assertTrue(lease.valid());
        }
    }

    @Test void ownershipAndStaleCleanupCannotReleaseNewOwner() {
        var old = RenderHoverLease.acquire(1, 1, 2, () -> true);
        assertThrows(IllegalStateException.class, () -> RenderHoverLease.acquire(2, 3, 4, () -> true));
        RenderHoverLease.clear();
        try (var next = RenderHoverLease.acquire(2, 3, 4, () -> true)) {
            old.close(); assertTrue(next.valid()); assertEquals(2, RenderHoverLease.modifiers());
        }
    }

    @Test void badModGuardFailsClosedInsteadOfCrashingRendering() {
        var lease = RenderHoverLease.acquire(1, 1, 2, () -> { throw new IllegalStateException("mod error"); });
        assertNull(RenderHoverLease.mouseY()); assertFalse(lease.valid());
    }

    @Test void rejectsUnsupportedMasksAndNonFiniteCoordinates() {
        assertThrows(IllegalArgumentException.class, () -> RenderHoverLease.acquire(8, 1, 2, () -> true));
        assertThrows(IllegalArgumentException.class, () -> RenderHoverLease.acquire(-1, 1, 2, () -> true));
        assertThrows(IllegalArgumentException.class, () -> RenderHoverLease.acquire(1, Double.NaN, 2, () -> true));
        assertThrows(IllegalArgumentException.class, () -> RenderHoverLease.acquire(1, 1, Double.POSITIVE_INFINITY, () -> true));
    }
}

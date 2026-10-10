package com.hoyin1600p.cma.edition.world;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class BoundedClusterTest {
    @Test
    void neverReadsAnUnloadedOrOutOfBoundsNodeIncludingTheStart() {
        AtomicInteger reads = new AtomicInteger();
        var result = BoundedCluster.collect(0, 10, n -> n >= 0 && n < 3,
                n -> { assertTrue(n >= 0 && n < 3); reads.incrementAndGet(); return true; },
                n -> List.of(n - 1, n + 1));
        assertEquals(List.of(0, 1, 2), result);
        assertEquals(3, reads.get());
        assertEquals(List.of(), BoundedCluster.collect(-1, 10, n -> false,
                n -> { fail("Unloaded start must not be inspected"); return true; }, n -> List.of()));
    }

    @Test
    void avoidsCyclesStopsAtNonmatchesAndHonorsTheBlockCap() {
        AtomicInteger expansions = new AtomicInteger();
        var capped = BoundedCluster.collect(0, 3, n -> true, n -> true,
                n -> { expansions.incrementAndGet(); return List.of(n, n - 1, n + 1); });
        assertEquals(List.of(0, -1, 1), capped);
        assertEquals(2, expansions.get());
        assertThrows(UnsupportedOperationException.class, () -> capped.clear());
        assertEquals(List.of(0), BoundedCluster.collect(0, 10, n -> n >= 0 && n < 10,
                n -> n != 1, n -> List.of(n + 1)));
        assertThrows(IllegalArgumentException.class, () -> BoundedCluster.collect(0, 0,
                n -> true, n -> true, n -> List.of()));
    }

    @Test
    void retainsBreadthFirstDiscoveryOrderAcrossBranches() {
        assertEquals(List.of(0, 1, 2, 3, 4), BoundedCluster.collect(0, 10, n -> n <= 4,
                n -> true, n -> List.of(n * 2 + 1, n * 2 + 2)));
    }
}

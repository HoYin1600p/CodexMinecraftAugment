package com.hoyin1600p.cma.edition.diagnostic;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class DiagnosticLogicTest {
    @Test
    void bundleLabelsAreBoundedAndConfigSelectionExcludesSecretsAndGeneratedTrees() {
        assertEquals("diagnostic", DiagnosticBundle.safeName(" "));
        assertFalse(DiagnosticBundle.safeName("../../escape").contains("/"));
        assertEquals(80, DiagnosticBundle.safeName("x".repeat(100)).length());
        assertTrue(DiagnosticBundle.selectedConfig("iris.properties"));
        assertFalse(DiagnosticBundle.selectedConfig("cma/bridge-token.txt"));
        assertFalse(DiagnosticBundle.selectedConfig("cma/diagnostics/old.json"));
        assertFalse(DiagnosticBundle.selectedConfig("cma/runtime/old.json"));
        assertFalse(DiagnosticBundle.selectedConfig("iris/credentials.json"));
    }

    @Test
    void frameHistoryRetainsOrderAndHitchStatisticsAcrossWraparound() {
        FrameMetrics frames = new FrameMetrics();
        long now = 1_000_000_000L;
        frames.frameRendered(now);
        for (int i = 0; i < 2401; i++) {
            now += 10_000_000L;
            frames.frameRendered(now);
        }
        frames.frameRendered(now + 100_000_000L);
        assertEquals(2400, frames.snapshot().retainedSamples());
        assertEquals(List.of(10.0, 100.0), frames.recentFrameTimes(2));
        assertEquals(1, frames.snapshot().hitchCount());
        assertEquals(100.0, frames.snapshot().worstFrameMilliseconds());
        assertEquals(10.0, frames.snapshot().medianFrameMilliseconds());
    }
}

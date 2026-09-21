package com.hoyin1600p.cma.benchmark;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BenchmarkAuditRegressionTest {
    @TempDir Path directory;

    @Test void confidenceUsesActualDegreesOfFreedom() {
        assertEquals(12.7062047364, BenchmarkStatistics.critical95(1), 1e-8);
        assertEquals(2.5705818356, BenchmarkStatistics.critical95(5), 1e-8);
        assertEquals(2.2621571629, BenchmarkStatistics.critical95(9), 1e-8);
        assertEquals(2.0930240544, BenchmarkStatistics.critical95(19), 1e-8);
        assertEquals(2.0859634473, BenchmarkStatistics.critical95(20), 1e-8);
        assertEquals(1.9842169515, BenchmarkStatistics.critical95(99), 1e-8);
        assertThrows(IllegalArgumentException.class, () -> BenchmarkStatistics.critical95(0));
    }

    @Test void gpuSkipsRemainMissingInsteadOfShiftingLaterFrames() {
        var gpu = new BenchmarkGpuTimer.Result(true, "", new long[]{10, 40}, Map.of(), Map.of(0L, 10L, 3L, 40L));
        assertArrayEquals(new long[]{10, -1, -1, 40, -1}, gpu.aligned(5));
    }

    @Test void isolationSuppressesOnlyWhileOwnedAndNeverCapturesMeasuredFrames() {
        try {
            BenchmarkIsolation.acquire();
            assertFalse(BenchmarkIsolation.allowsCapture("heartbeat"));
            assertTrue(BenchmarkIsolation.allowsCapture("benchmark:setup"));
            BenchmarkIsolation.measuring(true);
            assertFalse(BenchmarkIsolation.allowsCapture("benchmark:setup"));
        } finally { BenchmarkIsolation.release(); }
        assertTrue(BenchmarkIsolation.allowsCapture("heartbeat"));
    }

    @Test void incompleteOrUnmeasuredRoutesAreNeverComparable() {
        BenchmarkResult result = sample();
        assertTrue(BenchmarkResultWriter.validForComparison(result));
        result.trials.get(0).completedRoute = false;
        assertFalse(BenchmarkResultWriter.validForComparison(result));
        result.trials.get(0).completedRoute = true;
        result.requestedTrials = 2;
        assertFalse(BenchmarkResultWriter.validForComparison(result));
        result.requestedTrials = 1;
        result.valid = false;
        assertFalse(BenchmarkResultWriter.validForComparison(result));
    }

    @Test void declaredFileChangesPermitComparisonButDoNotRelaxHardwareChecks() throws Exception {
        BenchmarkResult baseline = sample();
        baseline.metadata.put("modJarFingerprints", Map.of("test.jar", "old", "other.jar", "unchanged"));
        baseline.metadata.put("renderDistance", 32);
        Files.writeString(directory.resolve("prior.json"), new Gson().toJson(baseline));
        BenchmarkResult candidate = sample();
        candidate.metadata.put("modJarFingerprints", Map.of("test.jar", "new", "other.jar", "unchanged"));
        candidate.metadata.put("renderDistance", 32);
        assertNull(BenchmarkResultWriter.findBaseline(directory, candidate));
        candidate.baselineFile = "prior.json";
        candidate.independentVariables = BenchmarkBaselinePolicy.validate(List.of("modJarFingerprints/test.jar"));
        var comparison = BenchmarkResultWriter.findBaseline(directory, candidate);
        assertNotNull(comparison);
        assertTrue(comparison.declaredChanges.containsKey("modJarFingerprints/test.jar"));
        candidate.metadata.put("renderDistance", 24);
        assertNull(BenchmarkResultWriter.findBaseline(directory, candidate));
        assertThrows(IllegalArgumentException.class, () -> BenchmarkBaselinePolicy.validate(List.of("modJarFingerprints/*")));
        assertThrows(IllegalArgumentException.class, () -> BenchmarkBaselinePolicy.validate(List.of("renderDistance")));
    }

    @Test void coldClonesAreSingleUseEvenAfterInterruptionOrChangedLabels() throws Exception {
        Path clone = Files.createDirectory(directory.resolve("clone"));
        Path registry = directory.resolve("registry");
        ColdCloneRegistry.claim(registry, clone);
        assertThrows(java.io.IOException.class, () -> ColdCloneRegistry.claim(registry, clone.resolve(".")));
        ColdCloneRegistry.claim(registry, Files.createDirectory(directory.resolve("fresh-clone")));
    }

    private BenchmarkResult sample() {
        BenchmarkResult result = BenchmarkAnalysisTest.result("test", "flight", "route", 100, 80, 12, 4);
        result.stopReason = "Completed all measured trials";
        return result;
    }
}

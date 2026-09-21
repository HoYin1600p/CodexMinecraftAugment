package com.hoyin1600p.cma.benchmark;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

final class BenchmarkBaselineDiscoveryTest {
    @TempDir
    Path directory;

    @Test
    void selectsOnlyMatchingPriorResult() throws Exception {
        Files.writeString(directory.resolve("prior.json"), """
                {
                  "profileName":"factory",
                  "mode":"flight",
                  "startedAt":"before",
                  "stopReason":"Completed all measured trials",
                  "valid":true,
                  "trials":[{"completedRoute":true,"frameIntervals":{"frames":100}}],
                  "routeHashSha256":"route-a",
                  "requestedTrials":1,
                  "conditions":[{
                    "condition":"standard","trials":1,
                    "frameIntervals":{"frames":100,"averageMs":10,"p99Ms":20,"averageFps":100,"onePercentLowFps":60},
                    "clientCpu":{"frames":100,"averageMs":4,"p99Ms":6,"averageFps":250,"onePercentLowFps":200},
                    "gcDelta":{"count":2,"timeMs":20}
                  }]
                }
                """);
        BenchmarkResult current = BenchmarkAnalysisTest.result(
                "factory", "flight", "route-a", 110.0D, 66.0D, 18.0D, 3.6D
        );
        current.stopReason = "Completed all measured trials";

        BenchmarkResult.BaselineComparison comparison = BenchmarkResultWriter.findBaseline(directory, current);

        assertNotNull(comparison);
        assertEquals("prior.json", comparison.sourceFile);
        current.routeHashSha256 = "different-route";
        assertNull(BenchmarkResultWriter.findBaseline(directory, current));
        current.routeHashSha256 = "route-a";
        current.flightSpeedBlocksPerSecond = 12.0D;
        assertNull(BenchmarkResultWriter.findBaseline(directory, current));
        current.flightSpeedBlocksPerSecond = 0.0D;
        current.metadata.put("renderDistance", 24);
        assertNull(BenchmarkResultWriter.findBaseline(directory, current));
    }
}

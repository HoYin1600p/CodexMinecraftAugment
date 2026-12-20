package com.hoyin1600p.cma.edition.benchmark;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditionBenchmarkRouteTest {
    private static final List<String> GENERATED_PROFILES = List.of(
            "flight",
            "render-sweep",
            "warm-streaming",
            "cold-generation",
            "boundary-churn",
            "mixed-worst-case",
            "diagnose",
            "compare",
            "compare-exact",
            "create-simulation"
    );

    @Test
    void allGeneratedModesProduceValidDeterministicRoutes() {
        for (String profile : GENERATED_PROFILES) {
            EditionBenchmarkRoute.Loaded first = EditionBenchmarkRoute.generated(
                    "minecraft:overworld", 10.0D, 80.0D, -20.0D, 45.0F, 0.0F, profile);
            EditionBenchmarkRoute.Loaded second = EditionBenchmarkRoute.generated(
                    "minecraft:overworld", 10.0D, 80.0D, -20.0D, 45.0F, 0.0F, profile);

            assertEquals("generated-" + profile, first.source(), () -> "source mismatch for " + profile);
            assertEquals(first.hashSha256(), second.hashSha256(), () -> "non-deterministic hash for " + profile);
            assertEquals(64, first.hashSha256().length());
            assertTrue(first.route().points.size() >= 2 && first.route().points.size() <= 256,
                    () -> "point count out of bounds for " + profile);
            assertEquals("start", first.route().points.get(0).label);
            assertEquals("minecraft:overworld", first.route().points.get(0).dimension);
        }
    }

    @Test
    void routeProfileRequiresExplicitFileAndUnknownProfileFails() {
        assertThrows(IllegalArgumentException.class, () ->
                EditionBenchmarkRoute.generated("minecraft:overworld", 0.0D, 64.0D, 0.0D, 0.0F, 0.0F, "route"));
        assertThrows(IllegalArgumentException.class, () ->
                EditionBenchmarkRoute.generated("minecraft:overworld", 0.0D, 64.0D, 0.0D, 0.0F, 0.0F, "does-not-exist"));
    }

    @Test
    void loadRejectsPathTraversalAndInvalidFilenames(@TempDir Path tempDir) {
        List<Path> roots = List.of(tempDir);
        List<String> rejected = List.of(
                "../secret.json",
                "..\\secret.json",
                "sub/route.json",
                "sub\\route.json",
                "..",
                ".",
                "",
                "a".repeat(129) + ".json"
        );
        for (String name : rejected) {
            assertThrows(IllegalArgumentException.class,
                    () -> EditionBenchmarkRoute.load(roots, name),
                    () -> "Expected rejection for routeFile=" + name);
        }
    }

    @Test
    void loadFindsRouteInSecondCandidateRoot(@TempDir Path tempDir) throws IOException {
        Path runtimeRoutes = tempDir.resolve("runtime-routes");
        Path configRoutes = tempDir.resolve("config-routes");
        Files.createDirectories(runtimeRoutes);
        Files.createDirectories(configRoutes);
        String json = """
                {
                  "name": "sample",
                  "points": [
                    {"label": "start", "dimension": "minecraft:overworld", "x": 0, "y": 80, "z": 0, "yaw": 0, "pitch": 0},
                    {"label": "end", "dimension": "minecraft:overworld", "x": 32, "y": 80, "z": 0, "yaw": 90, "pitch": 0}
                  ]
                }
                """;
        Files.writeString(configRoutes.resolve("sample.json"), json, StandardCharsets.UTF_8);

        EditionBenchmarkRoute.Loaded loaded = EditionBenchmarkRoute.load(
                List.of(runtimeRoutes, configRoutes), "sample.json");

        assertEquals("sample", loaded.route().name);
        assertEquals(2, loaded.route().points.size());
        assertFalse(loaded.hashSha256().isBlank());
    }
}

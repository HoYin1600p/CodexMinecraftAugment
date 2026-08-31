package com.hoyin1600p.cma.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CmaRuntimePathsTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void runtimeDirectoryIsStableUniqueAndOutsideTheGameRoot() {
        Path runtimeRoot = temporaryDirectory.resolve("central-runtime");
        Path firstGame = temporaryDirectory.resolve("instances/first/minecraft");
        Path secondGame = temporaryDirectory.resolve("instances/second/minecraft");

        Path first = CmaRuntimePaths.forGameDirectory(firstGame, runtimeRoot);
        Path repeated = CmaRuntimePaths.forGameDirectory(firstGame.resolve("../minecraft"), runtimeRoot);
        Path second = CmaRuntimePaths.forGameDirectory(secondGame, runtimeRoot);

        assertEquals(first, repeated);
        assertNotEquals(first, second);
        assertTrue(first.startsWith(runtimeRoot.toAbsolutePath().normalize().resolve("instances")));
        assertFalse(first.startsWith(firstGame.toAbsolutePath().normalize()));
        assertEquals(64, first.getFileName().toString().length());
    }
}

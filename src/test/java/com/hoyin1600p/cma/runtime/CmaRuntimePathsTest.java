package com.hoyin1600p.cma.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;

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

    @Test
    void auditUsesRegisteredRepositoryLocalHistory() throws Exception {
        // Windows runners expose the temp folder through an 8.3 alias (RUNNER~1); the history check requires real paths.
        Path root = temporaryDirectory.toRealPath();
        Path repository = root.resolve("checkout");
        Path game = root.resolve("instances/first/minecraft");
        Path shadow = root.resolve("shadow/CodexMinecraftAugment");
        Path history = shadow.resolve("logs/client-runtime");
        Files.createDirectories(repository.resolve("updates"));
        Files.createDirectories(game.resolve("config/cma"));
        Files.writeString(repository.resolve("updates/manifest.json"), "{}");
        Files.writeString(game.resolve(CmaRuntimePaths.REPOSITORY_HISTORY_POINTER), history.toString());
        Files.createDirectories(history);
        com.google.gson.JsonObject marker = new com.google.gson.JsonObject();
        marker.addProperty("repositoryName", "CodexMinecraftAugment");
        marker.addProperty("remoteIdentity", "https://github.com/HoYin1600p/CodexMinecraftAugment");
        marker.addProperty("normalizedGitRootSha256", "a".repeat(64));
        Files.writeString(shadow.resolve("workspace-identity.json"), marker.toString());
        Files.writeString(game.resolve(CmaRuntimePaths.SHADOW_RUNTIME_POINTER), history.toString());

        Path audit = CmaRuntimePaths.auditLogForGameDirectory(game, root.resolve("fallback"));

        assertEquals(history.resolve("instances").resolve(CmaRuntimePaths.instanceKey(game)).resolve("audit.jsonl"), audit,
                () -> "Registered history root was rejected; ancestors of " + history + ":" + describeAncestors(history));
        assertFalse(audit.startsWith(game));
        assertEquals(history.resolve("instances").resolve(CmaRuntimePaths.instanceKey(game)), CmaRuntimePaths.forGameDirectory(game));
        Files.delete(shadow.resolve("workspace-identity.json"));
        assertEquals(CmaRuntimePaths.forGameDirectory(game, root.resolve("fallback")).resolve("audit.jsonl"),
                CmaRuntimePaths.auditLogForGameDirectory(game, root.resolve("fallback")));
    }

    private static String describeAncestors(Path path) {
        StringBuilder description = new StringBuilder();
        for (Path ancestor = path.toAbsolutePath().normalize(); ancestor != null; ancestor = ancestor.getParent()) {
            description.append(System.lineSeparator()).append(ancestor);
            try {
                description.append(" real=").append(ancestor.toRealPath())
                        .append(" symlink=").append(Files.isSymbolicLink(ancestor))
                        .append(" git=").append(Files.exists(ancestor.resolve(".git")));
            } catch (IOException exception) {
                description.append(" unreadable=").append(exception);
            }
        }
        return description.toString();
    }

    @Test
    void auditRejectsUnverifiedOrInstanceLocalHistoryRoots() throws Exception {
        Path game = temporaryDirectory.resolve("instances/first/minecraft");
        Path fallback = temporaryDirectory.resolve("fallback");
        Files.createDirectories(game.resolve("config/cma"));
        Files.writeString(
                game.resolve(CmaRuntimePaths.REPOSITORY_HISTORY_POINTER),
                game.resolve(".cma-local-history").toString()
        );

        assertEquals(
                CmaRuntimePaths.forGameDirectory(game, fallback).resolve("audit.jsonl"),
                CmaRuntimePaths.auditLogForGameDirectory(game, fallback)
        );
    }
}

package com.hoyin1600p.cma.transport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BridgeArtifactStoreTest {
    @TempDir
    Path gameDirectory;

    @Test
    void listsAndReadsOnlyApprovedIndexedFiles() throws Exception {
        Path screenshots = Files.createDirectories(gameDirectory.resolve("external-runtime/screenshots"));
        byte[] expected = {1, 2, 3, 4};
        Files.write(screenshots.resolve("frame.png"), expected);
        Path cma = Files.createDirectories(gameDirectory.resolve("config/cma"));
        Files.writeString(cma.resolve("bridge-token.txt"), "must-not-be-listed");
        Files.writeString(cma.resolve("audit.jsonl"), "legacy-output-must-not-be-indexed");

        Path runtimeDirectory = Files.createDirectories(gameDirectory.resolve("external-runtime"));
        Files.writeString(runtimeDirectory.resolve("audit.jsonl"), "external-audit");
        Files.writeString(runtimeDirectory.resolve("session.json"), "external-session");
        BridgeArtifactStore store = new BridgeArtifactStore(gameDirectory, runtimeDirectory, 1024);
        List<BridgeArtifactStore.ArtifactMetadata> listed = store.list("screenshots", 10);

        assertEquals(1, listed.size());
        assertArrayEquals(expected, store.read(listed.get(0).id()).orElseThrow().bytes());
        List<BridgeArtifactStore.ArtifactMetadata> audit = store.list("audit", 10);
        assertEquals(2, audit.size());
        assertFalse(audit.stream().anyMatch(value -> value.relativePath().contains("bridge-token")));
        assertFalse(audit.stream().anyMatch(value -> value.relativePath().contains("legacy")));
        assertThrows(IllegalArgumentException.class, () -> store.read("../../bridge-token.txt"));
    }

    @Test
    void rejectsDownloadBeyondConfiguredLimit() throws Exception {
        Path screenshots = Files.createDirectories(gameDirectory.resolve("external-runtime/screenshots"));
        Files.write(screenshots.resolve("large.png"), new byte[2048]);
        Path runtimeDirectory = Files.createDirectories(gameDirectory.resolve("external-runtime"));
        BridgeArtifactStore store = new BridgeArtifactStore(gameDirectory, runtimeDirectory, 1024);
        String id = store.list("screenshots", 10).get(0).id();

        assertThrows(BridgeArtifactStore.ArtifactTooLargeException.class, () -> store.read(id));
    }

    @Test
    void exposesOnlyApprovedBenchmarkResultTypes() throws Exception {
        Path runtimeDirectory = Files.createDirectories(gameDirectory.resolve("external-runtime"));
        Path results = Files.createDirectories(runtimeDirectory.resolve("benchmarks"));
        Files.writeString(results.resolve("run.json"), "{}");
        Files.writeString(results.resolve("summary.csv"), "header");
        Files.write(results.resolve("frames.csv.gz"), new byte[]{1, 2});
        Files.write(results.resolve("route-view.jpg"), new byte[]{3, 4});
        Files.writeString(results.resolve("private.txt"), "not approved");

        BridgeArtifactStore store = new BridgeArtifactStore(gameDirectory, runtimeDirectory, 1024);
        List<BridgeArtifactStore.ArtifactMetadata> listed = store.list("benchmarks", 10);

        assertEquals(4, listed.size());
        assertFalse(listed.stream().anyMatch(value -> value.relativePath().endsWith("private.txt")));
    }

    @Test
    void exposesRepositoryAuditAlongsideExternalSession() throws Exception {
        Path runtimeDirectory = Files.createDirectories(gameDirectory.resolve("external-runtime"));
        Path historyDirectory = Files.createDirectories(gameDirectory.resolve("private-history"));
        Path auditLog = Files.writeString(historyDirectory.resolve("audit.jsonl"), "private-audit");
        Files.writeString(runtimeDirectory.resolve("audit.jsonl"), "legacy-audit-must-not-be-listed");
        Files.writeString(runtimeDirectory.resolve("session.json"), "external-session");

        BridgeArtifactStore store = new BridgeArtifactStore(gameDirectory, runtimeDirectory, auditLog, 1024);
        List<BridgeArtifactStore.ArtifactMetadata> listed = store.list("audit", 10);

        assertEquals(List.of("audit.jsonl", "session.json"),
                listed.stream().map(BridgeArtifactStore.ArtifactMetadata::relativePath).sorted().toList());
        for (BridgeArtifactStore.ArtifactMetadata metadata : listed) {
            assertFalse(new String(store.read(metadata.id()).orElseThrow().bytes())
                    .contains("legacy-audit-must-not-be-listed"));
        }
    }
}

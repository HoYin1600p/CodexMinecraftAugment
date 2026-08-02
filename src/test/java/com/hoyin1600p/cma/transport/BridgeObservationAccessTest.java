package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.observation.ObservationSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BridgeObservationAccessTest {
    @TempDir
    Path directory;

    @Test
    void returnsOnlyImageMatchingLatestSnapshotHash() throws Exception {
        byte[] bytes = {8, 6, 7, 5, 3, 0, 9};
        Files.write(directory.resolve("latest.jpg"), bytes);
        AtomicReference<ObservationSnapshot> latest = new AtomicReference<>(snapshot(12, sha256(bytes)));
        BridgeObservationAccess access = new BridgeObservationAccess(latest::get, directory, 1024);

        BridgeObservationAccess.ObservationImage image = access.readLatestImage().orElseThrow();

        assertEquals(12, image.frameId());
        assertArrayEquals(bytes, image.bytes());
    }

    @Test
    void rejectsImageThatDoesNotMatchManifest() throws Exception {
        Files.write(directory.resolve("latest.jpg"), new byte[]{1, 2, 3});
        BridgeObservationAccess access = new BridgeObservationAccess(
                () -> snapshot(5, sha256(new byte[]{9, 9, 9})),
                directory,
                1024
        );

        assertThrows(java.io.IOException.class, access::readLatestImage);
    }

    private static ObservationSnapshot snapshot(long frameId, String hash) {
        return new ObservationSnapshot(
                4,
                frameId,
                "2026-07-23T00:00:00Z",
                1L,
                List.of("test"),
                null,
                null,
                null,
                null,
                Map.of(),
                null,
                List.of(),
                new ObservationSnapshot.ImageInfo("latest.jpg", hash, hash, 7, 1, 1, "jpeg"),
                null
        );
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().withUpperCase().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes)
            );
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}

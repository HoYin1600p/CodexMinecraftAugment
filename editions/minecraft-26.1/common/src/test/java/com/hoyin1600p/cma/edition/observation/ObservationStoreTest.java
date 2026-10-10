package com.hoyin1600p.cma.edition.observation;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObservationStoreTest {
    @TempDir
    Path runtime;

    @Test
    void publishesCorrelatedLatestAndFrameSpecificHistory() throws Exception {
        ObservationStore store = new ObservationStore(runtime);
        byte[] jpeg = jpeg(0xFFFF0000);
        JsonObject manifest = manifest(1, jpeg);
        Path frameImage = store.publish(manifest, jpeg, 2);
        assertEquals("original.jpg", manifest.getAsJsonObject("image").get("filename").getAsString());
        assertEquals("latest.jpg", store.latest().orElseThrow().getAsJsonObject("image").get("filename").getAsString());
        assertEquals(1, store.readLatestImage().orElseThrow().frameId());
        assertArrayEquals(jpeg, store.readLatestImage().orElseThrow().bytes());
        assertArrayEquals(jpeg, Files.readAllBytes(frameImage));
        byte[] second = jpeg(0xFF0000FF);
        store.publish(manifest(2, second), second, 2);
        assertArrayEquals(jpeg, Files.readAllBytes(frameImage));
        assertEquals(2, store.readLatestImage().orElseThrow().frameId());
    }

    @Test
    void rejectsMismatchedBytesInsteadOfReturningAMixedFrame() throws Exception {
        ObservationStore store = new ObservationStore(runtime);
        byte[] jpeg = jpeg(0xFFFF0000);
        store.publish(manifest(1, jpeg), jpeg, 0);
        Files.write(store.directory().resolve("latest.jpg"), jpeg(0xFF0000FF));
        assertThrows(IOException.class, store::readLatestImage);
    }

    @Test
    void prunesOnlyCompletedHistoryPairsAndSupportsLatestOnly() throws Exception {
        ObservationStore store = new ObservationStore(runtime);
        byte[] jpeg = jpeg(0xFF00FF00);
        Path first = store.publish(manifest(1, jpeg), jpeg, 1);
        Path second = store.publish(manifest(2, jpeg), jpeg, 1);
        assertFalse(Files.exists(first));
        assertTrue(Files.exists(second));
        assertEquals(store.directory().resolve("latest.jpg"), store.publish(manifest(3, jpeg), jpeg, 0));
        assertFalse(Files.exists(second));
        try (var entries = Files.list(store.directory().resolve("history"))) {
            assertEquals(0, entries.count());
        }
    }

    @Test
    void rejectsAnInvalidHashBeforeReplacingTheLastCommittedFrame() throws Exception {
        ObservationStore store = new ObservationStore(runtime);
        byte[] jpeg = jpeg(0xFFFF0000);
        store.publish(manifest(1, jpeg), jpeg, 0);
        JsonObject invalid = manifest(2, jpeg);
        invalid.getAsJsonObject("image").addProperty("sha256", "incorrect");
        assertThrows(IllegalArgumentException.class, () -> store.publish(invalid, jpeg, 0));
        assertEquals(1, store.readLatestImage().orElseThrow().frameId());
    }

    @Test
    void historyAndLatestCarryTheSameFinalWriteMetrics() throws Exception {
        ObservationStore store = new ObservationStore(runtime);
        byte[] jpeg = jpeg(0xFF00FF00);
        JsonObject manifest = manifest(1, jpeg);
        manifest.addProperty("monotonicNanos", System.nanoTime());
        JsonObject metrics = new JsonObject();
        metrics.addProperty("imageWriteMilliseconds", 0);
        manifest.add("metrics", metrics);
        Path image = store.publish(manifest, jpeg, 1);
        String name = image.getFileName().toString().replace(".jpg", ".json");
        JsonObject history = JsonParser.parseString(Files.readString(image.resolveSibling(name))).getAsJsonObject();
        JsonObject latest = store.latest().orElseThrow();
        assertEquals(latest.get("metrics"), history.get("metrics"));
        assertTrue(latest.getAsJsonObject("metrics").get("imageWriteMilliseconds").getAsDouble() > 0);
        assertEquals(0, manifest.getAsJsonObject("metrics").get("imageWriteMilliseconds").getAsInt());
    }

    @Test
    void missingFilesReturnEmptyAndImageBytesAreDefensiveCopies() throws Exception {
        ObservationStore store = new ObservationStore(runtime);
        assertTrue(store.latest().isEmpty());
        assertTrue(store.readLatestImage().isEmpty());
        byte[] jpeg = jpeg(0xFF00FF00);
        store.publish(manifest(1, jpeg), jpeg, 0);
        var image = store.readLatestImage().orElseThrow();
        image.bytes()[0] = 0;
        assertArrayEquals(jpeg, image.bytes());
    }

    private static byte[] jpeg(int color) throws IOException {
        int[] pixels = new int[8 * 4];
        Arrays.fill(pixels, color);
        return ObservationImageEncoder.encodeJpeg(pixels, 8, 4, 0, 0.84F).bytes();
    }

    private static JsonObject manifest(long frame, byte[] jpeg) {
        JsonObject manifest = new JsonObject();
        manifest.addProperty("frameId", frame);
        manifest.addProperty("capturedAt", "2026-10-10T00:00:00Z");
        JsonObject image = new JsonObject();
        image.addProperty("filename", "original.jpg");
        image.addProperty("sha256", ObservationImageEncoder.sha256(jpeg));
        manifest.add("image", image);
        return manifest;
    }
}

package com.hoyin1600p.cma.edition.world;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CheckpointStoreTest {
    private static CheckpointStore.Checkpoint save(CheckpointStore store, String name, double x) {
        return store.save(name, "minecraft:overworld", x, 64, -2, 180, -15);
    }

    @Test
    void normalizesNamesOverwritesInPlaceAndPreservesSnapshots() {
        CheckpointStore store = new CheckpointStore();
        var first = save(store, " Start ", 1);
        save(store, "second", 2);
        var snapshot = store.list();
        var replacement = save(store, "START", 3);
        assertEquals("start", replacement.name());
        assertEquals(List.of("start", "second"), store.list().stream().map(CheckpointStore.Checkpoint::name).toList());
        assertEquals(first, snapshot.getFirst());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.clear());
        assertEquals(replacement, store.get(" Start ").orElseThrow());
        assertEquals(replacement, store.remove("START").orElseThrow());
        assertTrue(store.remove("start").isEmpty());
        assertEquals(1, store.clear());
        assertEquals(0, store.clear());
    }

    @Test
    void rejectsUnsafeAndEmptyNamesAndAcceptsMaximumLength() {
        CheckpointStore store = new CheckpointStore();
        for (String name : List.of("", " ", "two words", "folder/name", "folder\\name", "a".repeat(65), "\u00e9")) {
            assertThrows(IllegalArgumentException.class, () -> save(store, name, 0));
        }
        assertThrows(IllegalArgumentException.class, () -> save(store, null, 0));
        assertEquals(64, save(store, "a".repeat(64), 0).name().length());
        assertEquals("a.b_c-d", save(store, "A.B_C-D", 0).name());
    }

    @Test
    void encodesTheForgePoseFieldsAndCaptureTime() {
        var checkpoint = save(new CheckpointStore(), "start", 12.5);
        var data = checkpoint.data();
        assertEquals(Set.of("name", "dimension", "x", "y", "z", "yaw", "pitch", "capturedAt"), data.keySet());
        assertEquals(12.5, data.get("x"));
        assertEquals("minecraft:overworld", data.get("dimension"));
        assertEquals(180.0F, data.get("yaw"));
        assertDoesNotThrow(() -> Instant.parse((String) data.get("capturedAt")));
        data.put("name", "changed");
        assertEquals("start", checkpoint.data().get("name"));
    }
}

package com.hoyin1600p.cma.edition.input;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class MenuSnapshotTest {
    @Test void hashesTheFullSnapshotWithStableSha256Encoding() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", MenuSnapshot.hash(""));
        assertEquals(MenuSnapshot.hash("menu|4|2|carried"), MenuSnapshot.hash("menu|4|2|carried"));
        assertNotEquals(MenuSnapshot.hash("menu|4|2|carried"), MenuSnapshot.hash("menu|4|3|carried"));
        assertNotEquals(MenuSnapshot.hash("menu|4|2|carried\n0|stone|1"), MenuSnapshot.hash("menu|4|2|carried\n0|stone|2"));
    }
}

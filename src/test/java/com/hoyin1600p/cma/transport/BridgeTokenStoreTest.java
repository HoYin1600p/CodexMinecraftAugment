package com.hoyin1600p.cma.transport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeTokenStoreTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void createsPersistsAndRotatesToken() throws Exception {
        BridgeTokenStore store = new BridgeTokenStore(temporaryDirectory);

        String created = store.loadOrCreate();
        assertTrue(created.matches("[A-Za-z0-9_-]{43}"));
        assertEquals(created, store.loadOrCreate());
        assertTrue(Files.isRegularFile(store.path()));
        assertEquals(16, BridgeTokenStore.fingerprint(created).length());

        String rotated = store.rotate();
        assertNotEquals(created, rotated);
        assertEquals(rotated, store.loadOrCreate());
    }
}

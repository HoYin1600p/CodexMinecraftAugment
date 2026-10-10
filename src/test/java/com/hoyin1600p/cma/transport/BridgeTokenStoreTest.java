package com.hoyin1600p.cma.transport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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

    @Test
    void keepsTokenOwnerOnlyOnPosixAndLeavesNoTemporaryFile() throws Exception {
        assumeTrue(temporaryDirectory.getFileSystem().supportedFileAttributeViews().contains("posix"));
        BridgeTokenStore store = new BridgeTokenStore(temporaryDirectory);
        Path leftover = temporaryDirectory.resolve("bridge-token.txt.tmp");
        Files.writeString(leftover, "stale");
        Files.setPosixFilePermissions(leftover, PosixFilePermissions.fromString("rw-r--r--"));

        store.loadOrCreate();
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(store.path()));
        assertFalse(Files.exists(leftover));

        Files.setPosixFilePermissions(store.path(), PosixFilePermissions.fromString("rw-r--r--"));
        store.loadOrCreate();
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(store.path()));

        store.rotate();
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(store.path()));
    }
}

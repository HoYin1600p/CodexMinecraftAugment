package com.hoyin1600p.cma.edition.diagnostic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class BoundedLogTailTest {
    @TempDir Path directory;

    @Test
    void returnsOnlyRequestedFinalLines() throws Exception {
        Path log = directory.resolve("latest.log");
        Files.writeString(log, "first\r\nsecond\r\nthird\r\n");
        assertEquals("second\nthird\n", BoundedLogTail.read(log, 2));
    }

    @Test
    void oversizedSingleLineCannotEscapeBounds() throws Exception {
        Path log = directory.resolve("latest.log");
        Files.writeString(log, "x".repeat(BoundedLogTail.MAX_BYTES + 10));
        String tail = BoundedLogTail.read(log, 10000);
        assertTrue(tail.contains("oversized log line omitted"));
        assertTrue(tail.length() < 200);
    }
}

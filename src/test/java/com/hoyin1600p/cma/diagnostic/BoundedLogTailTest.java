package com.hoyin1600p.cma.diagnostic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class BoundedLogTailTest {
    @TempDir Path directory;
    @Test void retainsOnlyRequestedFinalLines() throws Exception {
        Path file = directory.resolve("log");
        Files.writeString(file, "first\nsecond\nthird\n");
        assertEquals("second\nthird\n", BoundedLogTail.read(file, 2));
    }
    @Test void enormousSingleLinesCannotCauseUnboundedReadOrOutput() throws Exception {
        Path file = directory.resolve("log");
        Files.writeString(file, "x".repeat(BoundedLogTail.MAX_BYTES * 2));
        String tail = BoundedLogTail.read(file, 100);
        assertTrue(tail.length() < 200);
        assertTrue(tail.contains("omitted"));
        Files.writeString(file, "\nfinal\n", StandardOpenOption.APPEND);
        assertTrue(BoundedLogTail.read(file, 100).endsWith("final\n"));
    }
}

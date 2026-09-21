package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.api.ActionStatus;
import com.hoyin1600p.cma.api.ControlResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class AuditLogTest {
    @TempDir Path directory;
    @Test void closeDrainsQueuedAuditRecords() throws Exception {
        Path path = directory.resolve("audit.jsonl");
        AuditLog log = new AuditLog(path);
        Instant now = Instant.now();
        try (log) {
            for (int index = 0; index < 100; index++) {
                log.append(new ControlResult(UUID.randomUUID(), "test", "client_quit", "Quit",
                        ActionStatus.SUCCEEDED, now, now, now, "acknowledged", Map.of("index", index)));
            }
        }
        assertEquals(100, Files.readAllLines(path).size());
        assertTrue(Files.readAllLines(path).get(99).contains("\"index\":99"));
    }
}

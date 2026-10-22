package com.hoyin1600p.cma.edition.task;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TaskServiceTest {
    private static TaskContract contract() {
        return new TaskContract("test", "survival", "minecraft:overworld", true, true, true,
                10, 10, 5, Map.of("minecraft:stone", 2), Map.of("minecraft:stone", 4), Map.of("minecraft:stone", 2));
    }

    private static TaskService.Snapshot snapshot(int stones, double x) {
        return new TaskService.Snapshot(true, true, "", "minecraft:overworld", "survival",
                20, 20, x, 64, 0, Map.of("minecraft:stone", stones));
    }

    @Test
    void completionFailureRetainsBaselineAndSuccessClosesSession() {
        TaskService service = new TaskService();
        assertEquals(false, service.status(snapshot(2, 0)).get("active"));
        service.begin(snapshot(2, 0), contract());
        assertThrows(IllegalStateException.class, () -> service.begin(snapshot(2, 0), contract()));
        assertThrows(IllegalStateException.class, () -> service.complete(snapshot(3, 0)));
        assertEquals(true, service.status(snapshot(3, 0)).get("active"));
        assertThrows(IllegalStateException.class, () -> service.complete(snapshot(4, 6)));
        Map<String, Object> completed = service.complete(snapshot(4, 5));
        assertEquals(true, completed.get("completed"));
        assertEquals(true, completed.get("valid"));
        assertEquals(false, service.status(snapshot(4, 5)).get("active"));
        assertThrows(IllegalStateException.class, () -> service.complete(snapshot(4, 5)));
    }

    @Test
    void failedPreflightDoesNotOpenTaskAndAbortDoesNotRequireWorld() {
        TaskService service = new TaskService();
        assertThrows(IllegalStateException.class, () -> service.begin(snapshot(1, 0), contract()));
        assertEquals(false, service.status(snapshot(1, 0)).get("active"));
        service.begin(snapshot(2, 0), contract());
        var absent = new TaskService.Snapshot(false, false, "", "none", "unknown", 0, 0, 0, 0, 0, Map.of());
        assertEquals(false, service.status(absent).get("valid"));
        Map<String, Object> aborted = service.abort(absent, "requested");
        assertEquals(true, aborted.get("aborted"));
        assertEquals("requested", aborted.get("reason"));
        assertEquals(false, service.status(absent).get("active"));
    }

    @Test
    void snapshotsCopyInventoryCounts() {
        var items = new java.util.HashMap<String, Integer>();
        items.put("minecraft:stone", 2);
        var snapshot = new TaskService.Snapshot(true, true, "", "minecraft:overworld", "survival",
                20, 20, 0, 64, 0, items);
        items.put("minecraft:stone", 100);
        assertEquals(2, snapshot.items().get("minecraft:stone"));
    }
}

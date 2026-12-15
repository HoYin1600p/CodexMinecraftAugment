package com.hoyin1600p.cma.plan;

import com.hoyin1600p.cma.api.*;
import com.hoyin1600p.cma.scenario.ActionCatalog;
import com.hoyin1600p.cma.transport.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class PlanCancellationTest {
    @TempDir Path directory;

    @AfterEach void flushAsyncJournal() throws Exception {
        Field writerField = PlanService.class.getDeclaredField("JOURNAL_WRITER");
        writerField.setAccessible(true);
        ((ExecutorService) writerField.get(null)).submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    @Test void runningCancellationIsNotTerminalAndRetainsLease() throws Exception {
        Gateway gateway = new Gateway();
        ActionCatalog catalog = new ActionCatalog();
        PlanService plans = new PlanService(gateway, catalog, new BridgeActionSchemas(catalog).readOnlyActions(), new BridgeEventLog(64), directory);
        PlanDefinition definition = PlanDefinition.parse("""
                {"name":"cancel-test","steps":[{"id":"wait","action":"wait","arguments":{"ticks":20}}],
                 "cleanup":[{"id":"cleanup","action":"wait","arguments":{"ticks":4}}]}
                """);
        UUID id = UUID.randomUUID();
        plans.submit(id, definition, "same");
        gateway.action.start(null); // Plan construction is pure; no Minecraft tick is executed here.
        gateway.status = ActionStatus.RUNNING;
        assertTrue(plans.cancel(id));
        assertEquals(PlanStatus.CANCELLING, plans.snapshot(id).orElseThrow().status());
        assertFalse(plans.snapshot(id).orElseThrow().status().terminal());
        assertThrows(PlanService.PlanBusyException.class, () -> plans.submit(UUID.randomUUID(), definition, "other"));
    }

    private static class Gateway implements ControlGateway {
        final UUID id = UUID.randomUUID();
        ControlAction action;
        ActionStatus status = ActionStatus.QUEUED;
        public UUID submit(String source, ControlAction action) { this.action = action; return id; }
        public List<UUID> submitBatch(String source, List<? extends ControlAction> actions) { throw new UnsupportedOperationException(); }
        public Optional<ControlResult> result(UUID requested) {
            return Optional.of(new ControlResult(id, "test", "native_plan", "test", status, Instant.now(), null, null, "", Map.of()));
        }
        public List<ControlResult> recentResults(int limit) { return List.of(); }
        public boolean cancel(UUID id) { if (status == ActionStatus.QUEUED) status = ActionStatus.CANCELLED; return true; }
        public int cancelAll() { return 0; }
        public int queuedCount() { return 0; }
        public Optional<ControlResult> active() { return result(id); }
    }
}

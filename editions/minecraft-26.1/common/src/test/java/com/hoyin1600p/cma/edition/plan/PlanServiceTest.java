package com.hoyin1600p.cma.edition.plan;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionQueue;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;
import com.hoyin1600p.cma.transport.BridgeEventLog;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlanServiceTest {
    private final ActionCatalog catalog = new ActionCatalog.Builder()
            .add("probe", "test", true, "Read", arguments -> action("probe"))
            .add("mutation", "test", false, "Write", arguments -> action("mutation"))
            .add("client.quit", "test", false, "Quit", arguments -> action("client.quit"))
            .build();
    private final ActionQueue queue = new ActionQueue(256, 1000, null);
    private final PlanService service = new PlanService(queue, catalog, catalog.readOnlyActions(), new BridgeEventLog(64));

    @Test
    void queuesOneCompositeAndReplaysOnlyIdenticalContent() {
        UUID id = UUID.randomUUID();
        PlanDefinition definition = PlanDefinition.parse("{\"steps\":[{\"action\":\"probe\"}]}");
        assertFalse(service.submit(id, definition, "same").idempotentReplay());
        assertEquals("native_plan", queue.recentResults(1).getFirst().actionType());
        assertTrue(service.submit(id, definition, "same").idempotentReplay());
        assertEquals(1, queue.queuedCount());
        assertThrows(PlanService.PlanConflictException.class, () -> service.submit(id, definition, "changed"));
        assertThrows(PlanService.PlanBusyException.class,
                () -> service.submit(UUID.randomUUID(), definition, "same"));
    }

    @Test
    void queuedCancellationIsTerminalAndReleasesOwnership() {
        UUID id = UUID.randomUUID();
        PlanDefinition definition = PlanDefinition.parse("{\"steps\":[{\"action\":\"probe\"}]}");
        service.submit(id, definition, "first");
        assertTrue(service.cancel(id));
        assertEquals(PlanStatus.CANCELLED, service.snapshot(id).orElseThrow().status());
        assertFalse(service.hasActivePlan());
        assertFalse(service.cancel(id));
        assertEquals(0, queue.queuedCount());
        service.submit(UUID.randomUUID(), definition, "next");
    }

    @Test
    void queueResetReconcilesAPlanCancelledBeforeExecution() {
        UUID id = UUID.randomUUID();
        service.submit(id, PlanDefinition.parse("{\"steps\":[{\"action\":\"probe\"}]}"), "plan");
        queue.emergencyReset();
        assertEquals(PlanStatus.CANCELLED, service.awaitSnapshot(id, 0).orElseThrow().status());
        assertFalse(service.hasActivePlan());
    }

    @Test
    void validatesCatalogRetriesAndStandaloneLifecycleBeforeQueueing() {
        for (String steps : new String[] {
                "[{\"action\":\"missing\"}]",
                "[{\"action\":\"mutation\",\"retry\":{\"maxAttempts\":2}}]",
                "[{\"action\":\"client.quit\"}]",
                "[{\"action\":\"probe\",\"verify\":{\"type\":\"unknown\"}}]"
        }) {
            PlanDefinition definition = PlanDefinition.parse("{\"steps\":" + steps + "}");
            assertThrows(IllegalArgumentException.class, () -> service.submit(UUID.randomUUID(), definition, steps));
        }
        assertEquals(0, queue.queuedCount());
        service.submit(UUID.randomUUID(), PlanDefinition.parse("""
                {"steps":[{"action":"mutation","retry":{"maxAttempts":2,"allowMutating":true}}]}
                """), "allowed");
        assertEquals(1, queue.queuedCount());
    }

    private static EditionAction action(String name) {
        return new EditionAction() {
            public String type() { return name; }
            public String describe() { return name; }
            public ActionRun start(ActionContext context) {
                return ActionRun.completed(ActionOutcome.success("done"));
            }
        };
    }
}

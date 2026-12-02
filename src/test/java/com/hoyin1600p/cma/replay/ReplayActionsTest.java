package com.hoyin1600p.cma.replay;

import com.hoyin1600p.cma.scenario.ActionCatalog;
import com.hoyin1600p.cma.transport.BridgeActionSchemas;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplayActionsTest {
    @Test
    void adapterReportsWhyItIsUnavailable() {
        ReplayModAdapter notInstalled = new ReplayModAdapter(() -> false, ReplayActionsTest.class.getClassLoader());
        assertFalse(notInstalled.available());
        assertEquals("replaymod is not installed", notInstalled.unavailableReason());
        assertFalse(notInstalled.replayActive());

        ReplayModAdapter incompatible = new ReplayModAdapter(() -> true, ReplayActionsTest.class.getClassLoader());
        assertFalse(incompatible.available());
        assertEquals("incompatible ReplayMod API: com.replaymod.core.ReplayMod", incompatible.unavailableReason());
        assertFalse(incompatible.replayActive());
        IllegalStateException failure = assertThrows(IllegalStateException.class, incompatible::replayFolder);
        assertTrue(failure.getMessage().startsWith("ReplayMod integration unavailable"), failure.getMessage());
    }

    @Test
    void validatesArgumentsBeforeQueueing() {
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.list("", -1, 10));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.list("", 0, 0));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.list("", 0, ReplayActions.MAX_LIST_LIMIT + 1));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.open("../escape", false, 60));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.open("replay", false, 0));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.jump(-1, true, 60));
        assertThrows(IllegalArgumentException.class,
                () -> ReplayActions.jump(0, true, ReplayActions.MAX_TIMEOUT_SECONDS + 1));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.exit(0));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.cameraSet(Double.NaN, 64, 0, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.cameraSet(0, 64, 4e7, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.cameraSet(0, 64, 0, null, 91.0, null));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.cameraSet(0, 64, 0, 361.0, null, null));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.cameraSet(0, 64, 0, null, null, 181.0));
        UUID player = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.castSet(player, "bad name", null, true));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.castSet(player, "Hero", "../skin", true));
        assertThrows(IllegalArgumentException.class, () -> ReplayActions.castSet(player, "x".repeat(17), null, true));
    }

    @Test
    void classifiesReplayReadsAsReadOnlyAndControlAsMutations() {
        BridgeActionSchemas schemas = new BridgeActionSchemas(new ActionCatalog());
        List<String> reads = List.of("replay.status", "replay.list", "replay.camera.get", "replay.skins.list",
                "replay.cast.get");
        List<String> writes = List.of("replay.open", "replay.play", "replay.pause", "replay.speed", "replay.jump",
                "replay.exit", "replay.camera.set", "replay.cast.set", "replay.cast.remove");
        for (String name : reads) {
            assertTrue(schemas.readOnlyActions().contains(name), name);
            assertEquals("replay", schemas.get(name).category(), name);
        }
        for (String name : writes) {
            assertFalse(schemas.readOnlyActions().contains(name), name);
            assertEquals("replay", schemas.get(name).category(), name);
            assertEquals("none", schemas.get(name).focusRequirement(), name);
        }
        long replayActions = schemas.all().stream().filter(schema -> schema.name().startsWith("replay.")).count();
        assertEquals(reads.size() + writes.size(), replayActions);
    }
}

package com.hoyin1600p.cma.state;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncidentTrackerTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private long tick;

    private IncidentTracker.Sample at(double y, float health, float fallDistance, boolean onGround) {
        return new IncidentTracker.Sample(++tick, true, OVERWORLD, 0.5, y, 0.5, health, fallDistance, onGround, false,
                -64, "none", "");
    }

    private static List<String> types(List<Map<String, Object>> incidents) {
        return incidents.stream().map(incident -> (String) incident.get("type")).toList();
    }

    @Test
    void aFallIsReportedWhileItHappensAndOnLanding() {
        IncidentTracker tracker = new IncidentTracker(16);
        tracker.observe(at(100, 20, 0, true));
        tracker.observe(at(99, 20, 1, false));
        tracker.observe(at(94, 20, 6, false));
        tracker.observe(at(90, 20, 10, false));
        tracker.observe(at(80, 13, 0, true));

        List<Map<String, Object>> incidents = tracker.takeUnreported();
        assertEquals(List.of("falling", "damaged", "landed"), types(incidents));
        assertEquals(7.0, incidents.get(1).get("amount"));
        assertEquals(10.0, incidents.get(2).get("fellBlocks"));
    }

    @Test
    void theVoidAndADeathAreReportedOnce() {
        IncidentTracker tracker = new IncidentTracker(16);
        tracker.observe(at(-60, 20, 0, true));
        tracker.observe(at(-70, 20, 3, false));
        tracker.observe(at(-80, 20, 3, false));
        tracker.observe(at(-90, 0, 3, false));

        assertEquals(List.of("entered_void", "died"), types(tracker.takeUnreported()));
    }

    @Test
    void hitsCloseTogetherAddUpUntilAnAgentHasSeenThem() {
        IncidentTracker tracker = new IncidentTracker(16);
        tracker.observe(at(64, 20, 0, true));
        tracker.observe(at(64, 18, 0, true));
        tracker.observe(at(64, 15, 0, true));
        List<Map<String, Object>> first = tracker.takeUnreported();
        assertEquals(1, first.size());
        assertEquals(5.0, first.get(0).get("amount"));

        tracker.observe(at(64, 14, 0, true));
        List<Map<String, Object>> second = tracker.takeUnreported();
        assertEquals(1, second.size());
        assertEquals(1.0, second.get(0).get("amount"));
    }

    @Test
    void incidentsAreHandedOutOnceButStayReadable() {
        IncidentTracker tracker = new IncidentTracker(16);
        tracker.observe(at(64, 20, 0, true));
        tracker.observe(at(64, 10, 0, true));

        assertEquals(1, tracker.takeUnreported().size());
        assertTrue(tracker.takeUnreported().isEmpty());
        assertEquals(1, tracker.recent(5).size());
        assertEquals(1, tracker.since(0).size());
        assertTrue(tracker.since(tracker.latestSequence()).isEmpty());
    }

    @Test
    void aResultOnlyGetsWhatHappenedBeforeItsActionFinished() throws InterruptedException {
        IncidentTracker tracker = new IncidentTracker(16);
        tracker.observe(at(64, 20, 0, true));
        tracker.observe(at(64, 15, 0, true));
        java.time.Instant actionEnd = java.time.Instant.now();
        Thread.sleep(5);
        tick += IncidentTracker.DAMAGE_COALESCE_TICKS + 1;
        tracker.observe(at(64, 10, 0, true));

        assertEquals(1, tracker.takeUnreported(actionEnd).size());
        assertEquals(1, tracker.takeUnreported(java.time.Instant.now()).size());
        assertTrue(tracker.takeUnreported(java.time.Instant.now()).isEmpty());
    }

    @Test
    void screensWorldsAndDimensionsAreReported() {
        IncidentTracker tracker = new IncidentTracker(16);
        tracker.observe(at(64, 20, 0, true));
        tracker.observe(new IncidentTracker.Sample(++tick, true, "minecraft:the_nether", 0, 64, 0, 20, 0, true, false,
                0, "none", ""));
        tracker.observe(new IncidentTracker.Sample(++tick, false, "", 0, 0, 0, 0, 0, false, false, 0,
                "net.minecraft.client.gui.screens.DisconnectedScreen", "Connection lost: You are logging in too fast"));

        List<Map<String, Object>> incidents = tracker.takeUnreported();
        assertEquals(List.of("dimension_changed", "screen_opened", "left_world"), types(incidents));
        assertEquals("Connection lost: You are logging in too fast", incidents.get(1).get("text"));
        assertEquals(false, tracker.snapshot().get("worldReady"));
    }

    @Test
    void aFlyingPlayerIsNotFalling() {
        IncidentTracker tracker = new IncidentTracker(16);
        tracker.observe(at(100, 20, 0, false));
        tracker.observe(new IncidentTracker.Sample(++tick, true, OVERWORLD, 0, 95, 0, 20, 5, false, true, -64, "none", ""));

        assertTrue(tracker.takeUnreported().isEmpty());
    }

    @Test
    void theOldestIncidentsGoFirstWhenTheLogIsFull() {
        IncidentTracker tracker = new IncidentTracker(2);
        tracker.observe(at(64, 20, 0, true));
        for (int hit = 0; hit < 3; hit++) {
            tick += IncidentTracker.DAMAGE_COALESCE_TICKS + 1;
            tracker.observe(at(64, 18 - hit * 2, 0, true));
        }

        assertEquals(2, tracker.takeUnreported().size());
        assertEquals(3, tracker.latestSequence());
    }
}

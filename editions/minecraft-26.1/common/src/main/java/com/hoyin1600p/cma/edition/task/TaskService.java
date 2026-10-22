package com.hoyin1600p.cma.edition.task;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Client-thread snapshots keep the contract lifecycle independent of Minecraft APIs. */
public final class TaskService {
    private Session active;

    public synchronized Map<String, Object> begin(Snapshot snapshot, TaskContract contract) {
        if (active != null) {
            throw new IllegalStateException("A CMA task is already active: " + active.contract.name());
        }
        List<String> failures = validate(contract, snapshot, false);
        if (!failures.isEmpty()) {
            throw new IllegalStateException("Task preflight failed: " + String.join("; ", failures));
        }
        active = new Session(contract, snapshot, Instant.now());
        return status(snapshot);
    }

    public synchronized Map<String, Object> status(Snapshot current) {
        return active == null ? Map.of("active", false, "name", "")
                : statusData(active, current, validate(active.contract, current, false));
    }

    public synchronized Map<String, Object> complete(Snapshot current) {
        Session session = requireActive();
        List<String> failures = validate(session.contract, current, true);
        for (var entry : session.contract.completionDeltas().entrySet()) {
            int before = session.start.items.getOrDefault(entry.getKey(), 0);
            int now = current.items.getOrDefault(entry.getKey(), 0);
            if (now - before < entry.getValue()) {
                failures.add("item delta " + entry.getKey() + " expected >= " + entry.getValue()
                        + " but was " + (now - before));
            }
        }
        double dx = current.x - session.start.x;
        double dy = current.y - session.start.y;
        double dz = current.z - session.start.z;
        if (session.contract.maximumDistanceFromStart() > 0
                && Math.sqrt(dx * dx + dy * dy + dz * dz) > session.contract.maximumDistanceFromStart()) {
            failures.add("distance from start exceeded " + session.contract.maximumDistanceFromStart());
        }
        if (!failures.isEmpty()) {
            throw new IllegalStateException("Task completion contract failed: " + String.join("; ", failures));
        }
        Map<String, Object> result = statusData(session, current, failures);
        active = null;
        result.put("completed", true);
        return result;
    }

    public synchronized Map<String, Object> abort(Snapshot current, String reason) {
        Map<String, Object> result = statusData(requireActive(), current, List.of());
        result.put("aborted", true);
        result.put("reason", reason == null ? "" : reason);
        active = null;
        return result;
    }

    private Session requireActive() {
        if (active == null) {
            throw new IllegalStateException("No CMA task is active");
        }
        return active;
    }

    private static List<String> validate(TaskContract contract, Snapshot snapshot, boolean completion) {
        List<String> failures = new ArrayList<>();
        if (!snapshot.playable) {
            failures.add("no playable world");
            return failures;
        }
        if (contract.requireAlive() && !snapshot.alive) {
            failures.add("player is not alive");
        }
        if (contract.requireNoScreen() && !snapshot.screen.isEmpty()) {
            failures.add("screen is open: " + snapshot.screen);
        }
        if (!contract.expectedGameMode().isBlank() && !snapshot.gameMode.equalsIgnoreCase(contract.expectedGameMode())) {
            failures.add("game mode expected " + contract.expectedGameMode() + " but was " + snapshot.gameMode);
        }
        if (contract.requireSurvivalDrops() && !snapshot.gameMode.equalsIgnoreCase("survival")) {
            failures.add("survival drops require survival mode; current mode is " + snapshot.gameMode);
        }
        if (!contract.expectedDimension().isBlank() && !snapshot.dimension.equalsIgnoreCase(contract.expectedDimension())) {
            failures.add("dimension expected " + contract.expectedDimension() + " but was " + snapshot.dimension);
        }
        if (snapshot.health < contract.minimumHealth()) {
            failures.add("health " + snapshot.health + " is below " + contract.minimumHealth());
        }
        if (snapshot.food < contract.minimumFood()) {
            failures.add("food " + snapshot.food + " is below " + contract.minimumFood());
        }
        Map<String, Integer> expected = completion ? contract.completionItems() : contract.requiredItems();
        for (var entry : expected.entrySet()) {
            int actual = snapshot.items.getOrDefault(entry.getKey(), 0);
            if (actual < entry.getValue()) {
                failures.add("item " + entry.getKey() + " expected >= " + entry.getValue() + " but was " + actual);
            }
        }
        return failures;
    }

    private static Map<String, Object> statusData(Session session, Snapshot current, List<String> failures) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("active", true);
        data.put("name", session.contract.name());
        data.put("startedAt", session.startedAt.toString());
        data.put("contract", session.contract);
        data.put("start", session.start.data());
        data.put("current", current.data());
        data.put("failures", List.copyOf(failures));
        data.put("valid", failures.isEmpty());
        return data;
    }

    private record Session(TaskContract contract, Snapshot start, Instant startedAt) { }

    public record Snapshot(boolean playable, boolean alive, String screen, String dimension, String gameMode,
                           float health, int food, double x, double y, double z, Map<String, Integer> items) {
        public Snapshot {
            items = Map.copyOf(items);
        }

        private Map<String, Object> data() {
            return Map.of("dimension", dimension, "gameMode", gameMode, "health", health, "food", food,
                    "position", Map.of("x", x, "y", y, "z", z), "items", items);
        }
    }
}

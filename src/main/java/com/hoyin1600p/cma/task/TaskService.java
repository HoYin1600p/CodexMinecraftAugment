package com.hoyin1600p.cma.task;

import com.hoyin1600p.cma.inventory.InventoryService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TaskService {
    private Session active;

    public synchronized Map<String, Object> begin(Minecraft minecraft, TaskContract contract) {
        if (active != null) {
            throw new IllegalStateException("A CMA task is already active: " + active.contract.name());
        }
        Snapshot snapshot = snapshot(minecraft);
        List<String> failures = validate(minecraft, contract, snapshot, false);
        if (!failures.isEmpty()) {
            throw new IllegalStateException("Task preflight failed: " + String.join("; ", failures));
        }
        active = new Session(contract, snapshot, Instant.now());
        return status(minecraft);
    }

    public synchronized Map<String, Object> complete(Minecraft minecraft) {
        Session session = requireActive();
        Snapshot current = snapshot(minecraft);
        List<String> failures = validate(minecraft, session.contract, current, true);
        for (Map.Entry<String, Integer> entry : session.contract.completionDeltas().entrySet()) {
            int before = session.start.items.getOrDefault(entry.getKey(), 0);
            int now = current.items.getOrDefault(entry.getKey(), 0);
            if (now - before < entry.getValue()) {
                failures.add("item delta " + entry.getKey() + " expected >= " + entry.getValue()
                        + " but was " + (now - before));
            }
        }
        if (session.contract.maximumDistanceFromStart() > 0.0D
                && current.position.distanceTo(session.start.position) > session.contract.maximumDistanceFromStart()) {
            failures.add("distance from start exceeded " + session.contract.maximumDistanceFromStart());
        }
        Map<String, Object> result = statusData(session, current, failures);
        if (!failures.isEmpty()) {
            throw new IllegalStateException("Task completion contract failed: " + String.join("; ", failures));
        }
        active = null;
        result.put("completed", true);
        return result;
    }

    public synchronized Map<String, Object> abort(Minecraft minecraft, String reason) {
        Session session = requireActive();
        Map<String, Object> result = statusData(session, snapshot(minecraft), List.of());
        result.put("aborted", true);
        result.put("reason", reason == null ? "" : reason);
        active = null;
        return result;
    }

    public synchronized Map<String, Object> status(Minecraft minecraft) {
        if (active == null) {
            return Map.of("active", false, "name", "");
        }
        Snapshot current = snapshot(minecraft);
        return statusData(active, current, validate(minecraft, active.contract, current, false));
    }

    public synchronized boolean isActive() {
        return active != null;
    }

    public synchronized String activeName() {
        return active == null ? "" : active.contract.name();
    }

    private static List<String> validate(
            Minecraft minecraft,
            TaskContract contract,
            Snapshot snapshot,
            boolean completion
    ) {
        List<String> failures = new ArrayList<>();
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null || minecraft.gameMode == null) {
            failures.add("no playable world");
            return failures;
        }
        if (contract.requireAlive() && !player.isAlive()) {
            failures.add("player is not alive");
        }
        if (contract.requireNoScreen() && minecraft.screen != null) {
            failures.add("screen is open: " + minecraft.screen.getClass().getName());
        }
        if (!contract.expectedGameMode().isBlank()
                && !snapshot.gameMode.equalsIgnoreCase(contract.expectedGameMode())) {
            failures.add("game mode expected " + contract.expectedGameMode() + " but was " + snapshot.gameMode);
        }
        if (contract.requireSurvivalDrops() && !snapshot.gameMode.equalsIgnoreCase("survival")) {
            failures.add("survival drops require survival mode; current mode is " + snapshot.gameMode);
        }
        if (!contract.expectedDimension().isBlank()
                && !snapshot.dimension.equalsIgnoreCase(contract.expectedDimension())) {
            failures.add("dimension expected " + contract.expectedDimension() + " but was " + snapshot.dimension);
        }
        if (snapshot.health < contract.minimumHealth()) {
            failures.add("health " + snapshot.health + " is below " + contract.minimumHealth());
        }
        if (snapshot.food < contract.minimumFood()) {
            failures.add("food " + snapshot.food + " is below " + contract.minimumFood());
        }
        Map<String, Integer> expected = completion ? contract.completionItems() : contract.requiredItems();
        for (Map.Entry<String, Integer> entry : expected.entrySet()) {
            int actual = snapshot.items.getOrDefault(entry.getKey(), 0);
            if (actual < entry.getValue()) {
                failures.add("item " + entry.getKey() + " expected >= " + entry.getValue() + " but was " + actual);
            }
        }
        return failures;
    }

    private static Snapshot snapshot(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
            return new Snapshot("none", "unknown", 0.0F, 0, Vec3.ZERO, Map.of());
        }
        return new Snapshot(
                minecraft.level.dimension().location().toString(),
                minecraft.gameMode.getPlayerMode().getName(),
                minecraft.player.getHealth(),
                minecraft.player.getFoodData().getFoodLevel(),
                minecraft.player.position(),
                InventoryService.playerItemCounts(minecraft)
        );
    }

    private static Map<String, Object> statusData(Session session, Snapshot current, List<String> failures) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("active", true);
        data.put("name", session.contract.name());
        data.put("startedAt", session.startedAt.toString());
        data.put("contract", session.contract);
        data.put("start", session.start.data());
        data.put("current", current.data());
        data.put("failures", failures);
        data.put("valid", failures.isEmpty());
        return data;
    }

    private Session requireActive() {
        if (active == null) {
            throw new IllegalStateException("No CMA task is active");
        }
        return active;
    }

    private record Session(TaskContract contract, Snapshot start, Instant startedAt) {
    }

    private record Snapshot(
            String dimension,
            String gameMode,
            float health,
            int food,
            Vec3 position,
            Map<String, Integer> items
    ) {
        private Map<String, Object> data() {
            return Map.of(
                    "dimension", dimension,
                    "gameMode", gameMode,
                    "health", health,
                    "food", food,
                    "position", Map.of("x", position.x, "y", position.y, "z", position.z),
                    "items", items
            );
        }
    }
}

package com.hoyin1600p.cma.world;

import net.minecraft.client.player.LocalPlayer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class CheckpointStore {
    private final Map<String, Checkpoint> checkpoints = new LinkedHashMap<>();

    public synchronized Checkpoint save(String requestedName, LocalPlayer player) {
        String name = normalizeName(requestedName);
        Checkpoint checkpoint = new Checkpoint(
                name,
                player.level.dimension().location().toString(),
                player.getX(),
                player.getY(),
                player.getZ(),
                player.getYRot(),
                player.getXRot(),
                Instant.now().toString()
        );
        checkpoints.put(name, checkpoint);
        return checkpoint;
    }

    public synchronized Optional<Checkpoint> get(String requestedName) {
        return Optional.ofNullable(checkpoints.get(normalizeName(requestedName)));
    }

    public synchronized Optional<Checkpoint> remove(String requestedName) {
        return Optional.ofNullable(checkpoints.remove(normalizeName(requestedName)));
    }

    public synchronized List<Checkpoint> list() {
        return Collections.unmodifiableList(new ArrayList<>(checkpoints.values()));
    }

    public synchronized int clear() {
        int size = checkpoints.size();
        checkpoints.clear();
        return size;
    }

    private static String normalizeName(String requestedName) {
        if (requestedName == null || requestedName.isBlank()) {
            throw new IllegalArgumentException("Checkpoint name cannot be blank");
        }
        String name = requestedName.trim().toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("Checkpoint names may contain only a-z, 0-9, dot, underscore, and dash");
        }
        return name;
    }

    public record Checkpoint(
            String name,
            String dimension,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String capturedAt
    ) {
        public Map<String, Object> data() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("name", name);
            data.put("dimension", dimension);
            data.put("x", x);
            data.put("y", y);
            data.put("z", z);
            data.put("yaw", yaw);
            data.put("pitch", pitch);
            data.put("capturedAt", capturedAt);
            return data;
        }
    }
}

package com.hoyin1600p.cma.edition.world;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Process-local checkpoints; no world files or arbitrary paths are exposed. */
public final class CheckpointStore {
    private final Map<String, Checkpoint> checkpoints = new LinkedHashMap<>();

    public synchronized Checkpoint save(String name, String dimension, double x, double y, double z,
                                        float yaw, float pitch) {
        Checkpoint checkpoint = new Checkpoint(normalizeName(name), dimension, x, y, z, yaw, pitch,
                Instant.now().toString());
        checkpoints.put(checkpoint.name(), checkpoint);
        return checkpoint;
    }

    public synchronized Optional<Checkpoint> get(String name) {
        return Optional.ofNullable(checkpoints.get(normalizeName(name)));
    }

    public synchronized Optional<Checkpoint> remove(String name) {
        return Optional.ofNullable(checkpoints.remove(normalizeName(name)));
    }

    public synchronized List<Checkpoint> list() {
        return List.copyOf(checkpoints.values());
    }

    public synchronized int clear() {
        int count = checkpoints.size();
        checkpoints.clear();
        return count;
    }

    private static String normalizeName(String requested) {
        if (requested == null || requested.isBlank()) {
            throw new IllegalArgumentException("Checkpoint name cannot be blank");
        }
        String name = requested.trim().toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("Checkpoint names may contain only a-z, 0-9, dot, underscore, and dash");
        }
        return name;
    }

    public record Checkpoint(String name, String dimension, double x, double y, double z,
                             float yaw, float pitch, String capturedAt) {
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

package com.hoyin1600p.cma.benchmark;

import com.google.gson.*;
import java.util.*;

/** Only exact, declared file/mod entries may differ; hardware/world/workload checks remain mandatory. */
public final class BenchmarkBaselinePolicy {
    private BenchmarkBaselinePolicy() { }

    public static List<String> validate(Object requested) {
        if (!(requested instanceof List<?> list) || list.size() > 16) throw new IllegalArgumentException("independentVariables must be an array of at most 16 exact entries");
        List<String> out = new ArrayList<>();
        for (Object value : list) {
            if (!(value instanceof String path) || !path.matches("(modJarFingerprints|configFingerprints|activeMods)/[A-Za-z0-9._ /-]{1,200}")
                    || path.contains("..") || path.endsWith("/")) {
                throw new IllegalArgumentException("Declare exact modJarFingerprints/<filename>, configFingerprints/<path>, or activeMods/<mod-id> entries");
            }
            out.add(path);
        }
        return List.copyOf(out);
    }

    public static JsonObject withoutDeclared(JsonObject original, List<String> variables) {
        JsonObject copy = original.deepCopy();
        for (String path : variables) {
            String[] parts = path.split("/", 2);
            JsonElement group = copy.get(parts[0]);
            if (group != null && group.isJsonObject()) group.getAsJsonObject().remove(parts[1]);
        }
        return copy;
    }

    public static Map<String, Object> changes(JsonObject before, JsonObject after, List<String> variables) {
        Map<String, Object> changes = new LinkedHashMap<>();
        for (String path : variables) {
            String[] parts = path.split("/", 2);
            JsonElement a = entry(before, parts), b = entry(after, parts);
            if (!Objects.equals(a, b)) changes.put(path, Map.of("baseline", String.valueOf(a), "candidate", String.valueOf(b)));
        }
        return changes;
    }

    private static JsonElement entry(JsonObject object, String[] parts) {
        return object.has(parts[0]) && object.get(parts[0]).isJsonObject()
                ? object.getAsJsonObject(parts[0]).get(parts[1]) : null;
    }
}

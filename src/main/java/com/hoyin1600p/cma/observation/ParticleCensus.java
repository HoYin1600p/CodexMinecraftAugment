package com.hoyin1600p.cma.observation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Argument rules and response shape of {@code observe.particles}, a read-only census of the live client particles.
 * Minecraft-independent so the Forge 1.18.2 root and every edition compile this one source and answer with the same
 * JSON; each edition only supplies the {@link Sample}s it reads from its particle engine.
 */
public final class ParticleCensus {
    /** Number of colours kept in the histogram. */
    public static final int COLOR_BUCKETS = 8;
    /** Default and maximum size of {@code data.particles}. */
    public static final int DEFAULT_LIMIT = 64;
    public static final int MAX_LIMIT = 1000;

    /** Particle type ids by particle instance; the engine's own map only knows render types. Weak, so spent particles vanish. */
    private static final Map<Object, String> TYPES = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private ParticleCensus() {
    }

    /** Called by the {@code createParticle} hook of each edition with the particle the engine just made. */
    public static void remember(Object particle, String typeId) {
        if (particle != null && typeId != null) {
            TYPES.put(particle, typeId);
        }
    }

    /** The recorded type id, or {@code unknown:<fallback>} for particles added without one (for example firework sparks). */
    public static String typeOf(Object particle, String fallback) {
        String type = TYPES.get(particle);
        return type != null ? type : "unknown:" + fallback.toLowerCase(Locale.ROOT);
    }

    /** One live particle; colour channels are the 0..1 floats the particle renders with. */
    public record Sample(String type, double x, double y, double z, float r, float g, float b, int age) {
    }

    /** Validated arguments. {@code radius} null means every particle regardless of position. */
    public record Query(String type, Double centerX, Double centerY, Double centerZ, Double radius, int limit) {
        boolean matchesType(String sampleType) {
            return type == null || sampleType.equals(type);
        }
    }

    /**
     * @param type    particle id such as {@code minecraft:flame} (the namespace may be omitted); null, blank or {@code *} for all
     * @param centerX centre of the radius filter; all three coordinates or none (none means the player's position)
     * @param radius  keep only particles within this many blocks of the centre; null keeps every particle
     * @param limit   size of {@code data.particles}; null means {@link #DEFAULT_LIMIT}
     */
    public static Query query(String type, Double centerX, Double centerY, Double centerZ, Double radius, Integer limit) {
        int given = (centerX != null ? 1 : 0) + (centerY != null ? 1 : 0) + (centerZ != null ? 1 : 0);
        if (given != 0 && given != 3) {
            throw new IllegalArgumentException("Give centerX, centerY and centerZ together, or none of them");
        }
        if (radius != null && (!Double.isFinite(radius) || radius < 0.0D)) {
            throw new IllegalArgumentException("radius must be a number of at least 0");
        }
        if (given == 3 && radius == null) {
            throw new IllegalArgumentException("A centre needs a radius");
        }
        int cap = limit == null ? DEFAULT_LIMIT : limit;
        if (cap < 0 || cap > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 0 and " + MAX_LIMIT);
        }
        return new Query(normalizeType(type), centerX, centerY, centerZ, radius, cap);
    }

    static String normalizeType(String type) {
        if (type == null) {
            return null;
        }
        String trimmed = type.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || trimmed.equals("*")) {
            return null;
        }
        return trimmed.indexOf(':') < 0 ? "minecraft:" + trimmed : trimmed;
    }

    /** Runs the query over every particle of the engine ({@code playerX/Y/Z} is the default centre). */
    public static Map<String, Object> census(Query query, Iterable<Sample> samples, double playerX, double playerY,
                                             double playerZ) {
        double cx = query.centerX() == null ? playerX : query.centerX();
        double cy = query.centerY() == null ? playerY : query.centerY();
        double cz = query.centerZ() == null ? playerZ : query.centerZ();
        double limitSquared = query.radius() == null ? Double.POSITIVE_INFINITY : query.radius() * query.radius();

        int engineTotal = 0;
        int count = 0;
        Map<String, Integer> byType = new HashMap<>();
        Map<Integer, Integer> colors = new HashMap<>();
        double[] min = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
        double[] max = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        List<Map<String, Object>> listed = new ArrayList<>();
        for (Sample sample : samples) {
            engineTotal++;
            if (!query.matchesType(sample.type())) {
                continue;
            }
            double dx = sample.x() - cx;
            double dy = sample.y() - cy;
            double dz = sample.z() - cz;
            if (dx * dx + dy * dy + dz * dz > limitSquared) {
                continue;
            }
            count++;
            byType.merge(sample.type(), 1, Integer::sum);
            colors.merge(pack(sample.r(), sample.g(), sample.b()), 1, Integer::sum);
            min[0] = Math.min(min[0], sample.x());
            min[1] = Math.min(min[1], sample.y());
            min[2] = Math.min(min[2], sample.z());
            max[0] = Math.max(max[0], sample.x());
            max[1] = Math.max(max[1], sample.y());
            max[2] = Math.max(max[2], sample.z());
            if (listed.size() < query.limit()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("type", sample.type());
                entry.put("x", sample.x());
                entry.put("y", sample.y());
                entry.put("z", sample.z());
                entry.put("r", channel(sample.r()));
                entry.put("g", channel(sample.g()));
                entry.put("b", channel(sample.b()));
                entry.put("age", sample.age());
                listed.add(entry);
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", count);
        data.put("engineTotal", engineTotal);
        data.put("byType", sortedCounts(byType));
        data.put("bbox", count == 0 ? null : bbox(min, max));
        data.put("colors", colorHistogram(colors));
        data.put("truncated", count > listed.size());
        data.put("particles", listed);
        return data;
    }

    private static Map<String, Object> sortedCounts(Map<String, Integer> counts) {
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
        Map<String, Object> ordered = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : sorted) {
            ordered.put(entry.getKey(), entry.getValue());
        }
        return ordered;
    }

    private static Map<String, Object> bbox(double[] min, double[] max) {
        Map<String, Object> low = new LinkedHashMap<>();
        low.put("x", min[0]);
        low.put("y", min[1]);
        low.put("z", min[2]);
        Map<String, Object> high = new LinkedHashMap<>();
        high.put("x", max[0]);
        high.put("y", max[1]);
        high.put("z", max[2]);
        Map<String, Object> box = new LinkedHashMap<>();
        box.put("min", low);
        box.put("max", high);
        return box;
    }

    private static List<Map<String, Object>> colorHistogram(Map<Integer, Integer> colors) {
        List<Map.Entry<Integer, Integer>> sorted = new ArrayList<>(colors.entrySet());
        sorted.sort(Comparator.<Map.Entry<Integer, Integer>>comparingInt(Map.Entry::getValue).reversed()
                .thenComparingInt(Map.Entry::getKey));
        List<Map<String, Object>> top = new ArrayList<>();
        for (Map.Entry<Integer, Integer> entry : sorted) {
            if (top.size() >= COLOR_BUCKETS) {
                break;
            }
            int rgb = entry.getKey();
            Map<String, Object> bucket = new LinkedHashMap<>();
            bucket.put("r", (rgb >> 16) & 0xFF);
            bucket.put("g", (rgb >> 8) & 0xFF);
            bucket.put("b", rgb & 0xFF);
            bucket.put("hex", String.format(Locale.ROOT, "#%06x", rgb));
            bucket.put("count", entry.getValue());
            top.add(bucket);
        }
        return top;
    }

    private static int pack(float r, float g, float b) {
        return (channel(r) << 16) | (channel(g) << 8) | channel(b);
    }

    private static int channel(float value) {
        return Math.max(0, Math.min(255, Math.round(value * 255.0F)));
    }
}

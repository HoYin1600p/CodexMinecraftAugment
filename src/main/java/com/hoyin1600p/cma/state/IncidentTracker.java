package com.hoyin1600p.cma.state;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Watches the local player once per client tick and records what happened between two agent calls: deaths, damage,
 * falls, the void, dimension changes, screens that opened and a lost connection. Finished action results carry the
 * incidents nobody has been told about yet, so a player who fell or died after a teleport is noticed with the next
 * result instead of minutes later. Pure logic over {@link Sample}s; {@link IncidentSampler} reads the client.
 */
public final class IncidentTracker {
    public static final IncidentTracker CLIENT = new IncidentTracker(64);

    // a fall is reported while it happens once the player has fallen this far, and on landing from this height
    static final float FALL_REPORT_BLOCKS = 4.0F;
    // damage within this many ticks of the previous hit is added to the same incident (lava, a mob swarm)
    static final int DAMAGE_COALESCE_TICKS = 20;
    static final float MIN_DAMAGE = 0.5F;

    /** One tick's view of the client; {@code worldReady} false means no level or player. */
    public record Sample(
            long tick, boolean worldReady, String dimension, double x, double y, double z, float health,
            float fallDistance, boolean onGround, boolean flying, int minBuildHeight, String screen, String screenText
    ) {
    }

    private final int capacity;
    private final Deque<Map<String, Object>> incidents = new ArrayDeque<>();
    private long nextSequence = 1;
    private long reportedSequence;
    private Sample previous;
    private boolean fallReported;
    private boolean inVoid;
    private long lastDamageTick = Long.MIN_VALUE;
    private Map<String, Object> lastDamage;
    private volatile Map<String, Object> snapshot = Map.of("worldReady", false, "screen", "none");

    public IncidentTracker(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    public synchronized void observe(Sample sample) {
        snapshot = snapshotOf(sample);
        Sample before = previous;
        previous = sample;
        if (before == null) {
            return;
        }
        if (!sample.screen().equals(before.screen()) && !"none".equals(sample.screen())) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("screen", sample.screen());
            if (!sample.screenText().isEmpty()) {
                details.put("text", sample.screenText());
            }
            record(sample, "screen_opened", details);
        }
        if (before.worldReady() && !sample.worldReady()) {
            record(sample, "left_world", sample.screenText().isEmpty() ? Map.of() : Map.of("text", sample.screenText()));
        }
        if (!before.worldReady() && sample.worldReady()) {
            record(sample, "joined_world", Map.of());
        }
        if (!sample.worldReady() || !before.worldReady()) {
            resetPlayerState();
            return;
        }
        if (!sample.dimension().equals(before.dimension())) {
            record(sample, "dimension_changed", Map.of("from", before.dimension(), "to", sample.dimension()));
            resetPlayerState();
            return;
        }
        observeHealth(before, sample);
        observeFall(before, sample);
        observeVoid(sample);
    }

    private void observeHealth(Sample before, Sample sample) {
        if (before.health() > 0.0F && sample.health() <= 0.0F) {
            record(sample, "died", Map.of("healthBefore", before.health()));
            lastDamage = null;
            return;
        }
        float lost = before.health() - sample.health();
        if (lost < MIN_DAMAGE || sample.health() <= 0.0F) {
            return;
        }
        // a hit already handed to an agent is not changed afterwards
        boolean lastDamageUnreported = lastDamage != null && (Long) lastDamage.get("sequence") > reportedSequence;
        if (lastDamageUnreported && sample.tick() - lastDamageTick <= DAMAGE_COALESCE_TICKS) {
            lastDamage.put("amount", round((Double) lastDamage.get("amount") + lost));
            lastDamage.put("health", round(sample.health()));
        }
        else {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("amount", round(lost));
            details.put("health", round(sample.health()));
            lastDamage = record(sample, "damaged", details);
        }
        lastDamageTick = sample.tick();
    }

    private void observeFall(Sample before, Sample sample) {
        if (!fallReported && !sample.onGround() && !sample.flying() && sample.fallDistance() >= FALL_REPORT_BLOCKS) {
            fallReported = true;
            record(sample, "falling", Map.of("fallDistance", round(sample.fallDistance())));
        }
        boolean landed = sample.onGround() && !before.onGround();
        if (landed && before.fallDistance() >= FALL_REPORT_BLOCKS) {
            record(sample, "landed", Map.of("fellBlocks", round(before.fallDistance())));
        }
        if (sample.onGround() || sample.flying() || sample.fallDistance() < FALL_REPORT_BLOCKS) {
            fallReported = false;
        }
    }

    private void observeVoid(Sample sample) {
        boolean below = sample.y() < sample.minBuildHeight();
        if (below && !inVoid) {
            record(sample, "entered_void", Map.of("minBuildHeight", sample.minBuildHeight()));
        }
        inVoid = below;
    }

    private void resetPlayerState() {
        fallReported = false;
        inVoid = false;
        lastDamage = null;
    }

    private Map<String, Object> record(Sample sample, String type, Map<String, Object> details) {
        Map<String, Object> incident = new LinkedHashMap<>();
        incident.put("sequence", nextSequence++);
        incident.put("type", type);
        incident.put("at", Instant.now().toString());
        incident.putAll(details);
        if (sample.worldReady()) {
            incident.put("dimension", sample.dimension());
            incident.put("x", round(sample.x()));
            incident.put("y", round(sample.y()));
            incident.put("z", round(sample.z()));
        }
        incidents.addLast(incident);
        while (incidents.size() > capacity) {
            incidents.removeFirst();
        }
        return incident;
    }

    /** Incidents not yet handed to any finished action result; each is handed out once. */
    public synchronized List<Map<String, Object>> takeUnreported() {
        return takeUnreported(Instant.MAX);
    }

    /**
     * Incidents not yet handed out that happened by {@code finishedAt} (an action's end): the ones after it belong to
     * the next result, however late a script fetches this one.
     */
    public synchronized List<Map<String, Object>> takeUnreported(Instant finishedAt) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> incident : incidents) {
            long sequence = (Long) incident.get("sequence");
            if (sequence <= reportedSequence) {
                continue;
            }
            if (Instant.parse((String) incident.get("at")).isAfter(finishedAt)) {
                break;
            }
            result.add(Map.copyOf(incident));
            reportedSequence = sequence;
        }
        return List.copyOf(result);
    }

    /** Incidents after {@code sequence}, without marking them reported. */
    public synchronized List<Map<String, Object>> since(long sequence) {
        return incidents.stream().filter(incident -> (Long) incident.get("sequence") > sequence).map(Map::copyOf).toList();
    }

    /** The latest incidents, without marking them reported (for status polls). */
    public synchronized List<Map<String, Object>> recent(int limit) {
        List<Map<String, Object>> all = new ArrayList<>(incidents);
        List<Map<String, Object>> tail = all.subList(Math.max(0, all.size() - limit), all.size());
        return tail.stream().map(Map::copyOf).toList();
    }

    public synchronized long latestSequence() {
        return nextSequence - 1;
    }

    /** The player as of the last client tick, readable from any thread without waiting for a tick. */
    public Map<String, Object> snapshot() {
        return snapshot;
    }

    private static Map<String, Object> snapshotOf(Sample sample) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("worldReady", sample.worldReady());
        value.put("screen", sample.screen());
        if (!sample.screenText().isEmpty()) {
            value.put("screenText", sample.screenText());
        }
        if (sample.worldReady()) {
            value.put("dimension", sample.dimension());
            value.put("x", round(sample.x()));
            value.put("y", round(sample.y()));
            value.put("z", round(sample.z()));
            value.put("health", round(sample.health()));
            value.put("onGround", sample.onGround());
            value.put("flying", sample.flying());
            value.put("fallDistance", round(sample.fallDistance()));
        }
        value.put("sampledAt", Instant.now().toString());
        return Map.copyOf(value);
    }

    private static double round(double value) {
        return Math.round(value * 100.0D) / 100.0D;
    }
}

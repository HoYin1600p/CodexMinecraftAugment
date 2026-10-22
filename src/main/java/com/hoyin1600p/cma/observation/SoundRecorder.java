package com.hoyin1600p.cma.observation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Bounded ring buffer of the sounds the client plays, filled by a {@code SoundEngine.play} mixin in every edition.
 * Minecraft-independent so the Forge 1.18.2 root and every edition compile this one source; do not add game types.
 */
public final class SoundRecorder {
    /** Maximum number of retained entries; the oldest entry is dropped first. */
    public static final int CAPACITY = 2000;

    private static final SoundRecorder INSTANCE = new SoundRecorder();

    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private boolean recording;
    private long clientTicks;
    private long dropped;
    private long totalRecorded;

    private SoundRecorder() {
    }

    public static SoundRecorder get() {
        return INSTANCE;
    }

    /** One recorded sound. {@code volume} and {@code pitch} are the values the instance requested. */
    public record Entry(String id, String category, double x, double y, double z, float volume, float pitch,
                        long tick, long gameTime) {
        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", id);
            map.put("category", category);
            map.put("x", x);
            map.put("y", y);
            map.put("z", z);
            map.put("volume", volume);
            map.put("pitch", pitch);
            map.put("tick", tick);
            map.put("gameTime", gameTime);
            return map;
        }
    }

    /** Advances the client tick counter (called once per client tick, recording or not). */
    public static void tick() {
        SoundRecorder recorder = INSTANCE;
        synchronized (recorder) {
            recorder.clientTicks++;
        }
    }

    /** True while recording, so mixins can skip building arguments when nobody listens. */
    public synchronized boolean recording() {
        return recording;
    }

    /** Starts recording and clears the previous buffer. */
    public synchronized Map<String, Object> start() {
        entries.clear();
        dropped = 0;
        totalRecorded = 0;
        recording = true;
        return status();
    }

    /** Stops recording; the buffer stays readable until the next start. */
    public synchronized Map<String, Object> stop() {
        recording = false;
        return status();
    }

    public synchronized void record(String id, String category, double x, double y, double z, float volume,
                                    float pitch, long gameTime) {
        if (!recording) {
            return;
        }
        if (entries.size() >= CAPACITY) {
            entries.pollFirst();
            dropped++;
        }
        entries.addLast(new Entry(id, category, x, y, z, volume, pitch, clientTicks, gameTime));
        totalRecorded++;
    }

    public synchronized Map<String, Object> status() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("recording", recording);
        map.put("buffered", entries.size());
        map.put("capacity", CAPACITY);
        map.put("totalRecorded", totalRecorded);
        map.put("dropped", dropped);
        map.put("tick", clientTicks);
        return map;
    }

    /**
     * Returns {@code sounds} (oldest first) plus the status fields.
     *
     * @param since    only entries whose tick is at least this value; null for all
     * @param contains only entries whose id contains this text (case-insensitive); null or blank for all
     */
    public synchronized Map<String, Object> read(Long since, String contains) {
        String needle = contains == null || contains.isBlank() ? null : contains.toLowerCase(Locale.ROOT);
        List<Map<String, Object>> sounds = new ArrayList<>();
        for (Entry entry : entries) {
            if (since != null && entry.tick() < since) {
                continue;
            }
            if (needle != null && !entry.id().toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            sounds.add(entry.toMap());
        }
        Map<String, Object> map = new LinkedHashMap<>(status());
        map.put("count", sounds.size());
        map.put("sounds", sounds);
        return map;
    }
}

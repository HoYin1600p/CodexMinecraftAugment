package com.hoyin1600p.cma.edition.plan;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class PlanEventLog {
    private final Deque<PlanEvent> events = new ArrayDeque<>();
    private final int capacity;
    private long nextSequence = 1L;

    public PlanEventLog(int capacity) {
        if (capacity < 1 || capacity > 65536) {
            throw new IllegalArgumentException("Plan event capacity must be between 1 and 65536");
        }
        this.capacity = capacity;
    }

    public synchronized PlanEvent publish(String type, Map<String, ?> data) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (data != null) {
            data.forEach((key, value) -> copy.put(String.valueOf(key), value));
        }
        PlanEvent event = new PlanEvent(
                nextSequence++, Instant.now().toString(), type, Collections.unmodifiableMap(copy));
        events.addLast(event);
        while (events.size() > capacity) {
            events.removeFirst();
        }
        notifyAll();
        return event;
    }

    public synchronized EventBatch awaitAfter(long after, int limit, long waitMillis) {
        if (after < 0 || limit < 1 || limit > 512 || waitMillis < 0 || waitMillis > 60000) {
            throw new IllegalArgumentException("Invalid plan event cursor, limit, or wait");
        }
        long deadline = System.nanoTime() + waitMillis * 1_000_000L;
        while (!hasAfter(after) && waitMillis > 0) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            try {
                wait(Math.max(1L, remaining / 1_000_000L));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        long oldest = events.isEmpty() ? nextSequence : events.getFirst().sequence();
        List<PlanEvent> selected = new ArrayList<>();
        for (PlanEvent event : events) {
            if (event.sequence() > after) {
                selected.add(event);
                if (selected.size() == limit) {
                    break;
                }
            }
        }
        return new EventBatch(oldest, nextSequence - 1L, after < oldest - 1L,
                Collections.unmodifiableList(selected));
    }

    public synchronized long latestSequence() {
        return nextSequence - 1L;
    }

    private boolean hasAfter(long sequence) {
        return !events.isEmpty() && events.getLast().sequence() > sequence;
    }

    public record PlanEvent(long sequence, String occurredAt, String type, Map<String, Object> data) {
    }

    public record EventBatch(long oldestSequence, long latestSequence, boolean truncated,
                             List<PlanEvent> events) {
    }
}

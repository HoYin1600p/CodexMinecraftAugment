package com.hoyin1600p.cma.transport;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class BridgeEventLog {
    private final Deque<BridgeEvent> events = new ArrayDeque<>();

    private int capacity;
    private long nextSequence = 1L;

    public BridgeEventLog(int capacity) {
        setCapacity(capacity);
    }

    public synchronized void setCapacity(int capacity) {
        if (capacity < 1 || capacity > 65536) {
            throw new IllegalArgumentException("Event history capacity must be between 1 and 65536");
        }
        this.capacity = capacity;
        trim();
    }

    public synchronized BridgeEvent publish(String type, Map<String, ?> data) {
        if (type == null || type.isBlank() || type.length() > 96) {
            throw new IllegalArgumentException("Bridge event type must contain 1 through 96 characters");
        }
        Map<String, Object> copied = new LinkedHashMap<>();
        if (data != null) {
            data.forEach((key, value) -> copied.put(String.valueOf(key), value));
        }
        BridgeEvent event = new BridgeEvent(
                nextSequence++,
                Instant.now().toString(),
                type,
                Collections.unmodifiableMap(copied)
        );
        events.addLast(event);
        trim();
        notifyAll();
        return event;
    }

    public synchronized EventBatch awaitAfter(long after, int limit, long waitMillis) {
        if (after < 0L) {
            throw new IllegalArgumentException("after must not be negative");
        }
        if (limit < 1 || limit > 512) {
            throw new IllegalArgumentException("limit must be between 1 and 512");
        }
        if (waitMillis < 0L || waitMillis > 60000L) {
            throw new IllegalArgumentException("waitMillis must be between 0 and 60000");
        }

        long deadline = System.nanoTime() + waitMillis * 1_000_000L;
        while (!hasAfter(after) && waitMillis > 0L) {
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0L) {
                break;
            }
            long remainingMillis = Math.max(1L, remainingNanos / 1_000_000L);
            try {
                wait(remainingMillis);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        long oldest = events.isEmpty() ? nextSequence : events.getFirst().sequence();
        long latest = nextSequence - 1L;
        boolean truncated = after < oldest - 1L;
        List<BridgeEvent> result = new ArrayList<>(Math.min(limit, events.size()));
        for (BridgeEvent event : events) {
            if (event.sequence() > after) {
                result.add(event);
                if (result.size() >= limit) {
                    break;
                }
            }
        }
        return new EventBatch(
                oldest,
                latest,
                truncated,
                Collections.unmodifiableList(result)
        );
    }

    public synchronized long oldestSequence() {
        return events.isEmpty() ? nextSequence : events.getFirst().sequence();
    }

    public synchronized long latestSequence() {
        return nextSequence - 1L;
    }

    private boolean hasAfter(long sequence) {
        return !events.isEmpty() && events.getLast().sequence() > sequence;
    }

    private void trim() {
        while (events.size() > capacity) {
            events.removeFirst();
        }
    }

    public record BridgeEvent(long sequence, String occurredAt, String type, Map<String, Object> data) {
    }

    public record EventBatch(
            long oldestSequence,
            long latestSequence,
            boolean truncated,
            List<BridgeEvent> events
    ) {
    }
}

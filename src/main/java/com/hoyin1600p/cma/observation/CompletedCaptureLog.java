package com.hoyin1600p.cma.observation;

import java.util.ArrayDeque;
import java.util.Optional;

/** Bounded record of finished captures so a request can find the frame that carries it, not just the newest frame. */
final class CompletedCaptureLog {
    private final int capacity;
    private final ArrayDeque<ObservationService.CompletedCapture> completions = new ArrayDeque<>();

    CompletedCaptureLog(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("Capacity must be positive");
        }
        this.capacity = capacity;
    }

    synchronized void record(ObservationService.CompletedCapture completed) {
        completions.addLast(completed);
        while (completions.size() > capacity) {
            completions.removeFirst();
        }
    }

    synchronized Optional<ObservationService.CompletedCapture> firstAfter(
            long afterFrameId,
            ObservationService.CaptureSource source,
            String normalizedReason
    ) {
        for (ObservationService.CompletedCapture completed : completions) {
            if (completed.frameId() > afterFrameId && completed.source() == source && completed.reasons().contains(normalizedReason)) {
                return Optional.of(completed);
            }
        }
        return Optional.empty();
    }
}

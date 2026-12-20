package com.hoyin1600p.cma.edition.observation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ObservationReadbackDeadlineTest {
    private static final long TEN_SECONDS = 10_000_000_000L;
    private static final long THIRTY_SECONDS = 30_000_000_000L;
    private static final long THREE_HUNDRED_SIXTY_SECONDS = 360_000_000_000L;

    @Test
    void automaticCapturesStayOnTenSecondDeadline() {
        var heartbeat = new ObservationService.CaptureRequest("heartbeat",
                ObservationService.CaptureSource.WORLD, ObservationService.AUTOMATIC_READBACK_DEADLINE_NANOS, false);
        assertEquals(TEN_SECONDS, ObservationService.computeReadbackTimeoutNanos(List.of(heartbeat)));
        assertEquals(TEN_SECONDS, ObservationService.computeReadbackTimeoutNanos(List.of()));
    }

    @Test
    void explicitDeadlineFloorsAtTenSecondsAndScalesWithTicks() {
        assertEquals(TEN_SECONDS, ObservationService.explicitDeadlineNanos(20));
        assertEquals(TEN_SECONDS, ObservationService.explicitDeadlineNanos(200));
        assertEquals(THIRTY_SECONDS, ObservationService.explicitDeadlineNanos(600));
        assertEquals(THREE_HUNDRED_SIXTY_SECONDS, ObservationService.explicitDeadlineNanos(7200));
    }

    @Test
    void explicitCoalescedWithAutomaticUsesExplicitMaxAndShrinksOnCancel() {
        var heartbeat = new ObservationService.CaptureRequest("heartbeat",
                ObservationService.CaptureSource.WORLD, ObservationService.AUTOMATIC_READBACK_DEADLINE_NANOS, false);
        var defaultExplicit = new ObservationService.CaptureRequest("ready",
                ObservationService.CaptureSource.WORLD, ObservationService.explicitDeadlineNanos(600), true);
        var longExplicit = new ObservationService.CaptureRequest("slow",
                ObservationService.CaptureSource.WORLD, ObservationService.explicitDeadlineNanos(7200), true);

        List<ObservationService.CaptureRequest> batch = new ArrayList<>(List.of(heartbeat, defaultExplicit, longExplicit));
        assertEquals(THREE_HUNDRED_SIXTY_SECONDS, ObservationService.computeReadbackTimeoutNanos(batch));

        batch.remove(longExplicit);
        assertEquals(THIRTY_SECONDS, ObservationService.computeReadbackTimeoutNanos(batch));

        batch.remove(defaultExplicit);
        assertEquals(TEN_SECONDS, ObservationService.computeReadbackTimeoutNanos(batch));
    }
}

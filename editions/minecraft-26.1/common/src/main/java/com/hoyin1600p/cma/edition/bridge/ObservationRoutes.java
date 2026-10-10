package com.hoyin1600p.cma.edition.bridge;

/** Observation transfer endpoints (/v1/observations/...). Called from {@link LoopbackBridge} routing. */
final class ObservationRoutes {
    private ObservationRoutes() {
    }

    static LoopbackBridge.HttpResponse handle(LoopbackBridge bridge, LoopbackBridge.HttpRequest request, String edition)
            throws LoopbackBridge.HttpFailure {
        throw new LoopbackBridge.HttpFailure(503, "Observation transfer is not available in the " + edition + " edition yet");
    }
}

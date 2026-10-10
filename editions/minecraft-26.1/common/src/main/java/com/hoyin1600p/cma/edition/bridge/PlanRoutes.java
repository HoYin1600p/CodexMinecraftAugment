package com.hoyin1600p.cma.edition.bridge;

/** Native plan execution endpoints (/v1/plans...). Called from {@link LoopbackBridge} routing. */
final class PlanRoutes {
    private PlanRoutes() {
    }

    static LoopbackBridge.HttpResponse handle(LoopbackBridge bridge, LoopbackBridge.HttpRequest request, String edition)
            throws LoopbackBridge.HttpFailure {
        throw new LoopbackBridge.HttpFailure(503, "Native plan execution is not available in the " + edition + " edition yet");
    }
}

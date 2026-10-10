package com.hoyin1600p.cma.edition.bridge;

import com.hoyin1600p.cma.edition.observation.ObservationStore;

import java.io.IOException;
import java.util.Map;

/** Observation transfer endpoints (/v1/observations/...). Called from {@link LoopbackBridge} routing. */
final class ObservationRoutes {
    private ObservationRoutes() {
    }

    static LoopbackBridge.HttpResponse handle(LoopbackBridge bridge, LoopbackBridge.HttpRequest request, String edition)
            throws LoopbackBridge.HttpFailure {
        if (!request.method().equals("GET")
                || !(request.path().equals("/v1/observations/latest")
                || request.path().equals("/v1/observations/latest/image"))) {
            throw new LoopbackBridge.HttpFailure(404, "Unknown observation endpoint");
        }
        ObservationStore store = ObservationStore.current().orElseThrow(
                () -> new LoopbackBridge.HttpFailure(503, "Observation service is not initialized"));
        try {
            if (request.path().equals("/v1/observations/latest")) {
                return LoopbackBridge.json(200, Map.of(
                        "protocolVersion", LoopbackBridge.PROTOCOL_VERSION,
                        "observation", store.latest().orElseThrow(
                                () -> new LoopbackBridge.HttpFailure(404, "No completed observation is available"))));
            }
            ObservationStore.ObservationImage image = store.readLatestImage().orElseThrow(
                    () -> new LoopbackBridge.HttpFailure(404, "No completed observation image is available"));
            return new LoopbackBridge.HttpResponse(200, "image/jpeg", image.bytes(), Map.of(
                    "ETag", "\"" + image.sha256() + "\"",
                    "X-CMA-Frame-ID", Long.toString(image.frameId()),
                    "X-CMA-Image-SHA256", image.sha256()));
        } catch (ObservationStore.ImageTooLargeException exception) {
            throw new LoopbackBridge.HttpFailure(413, exception.getMessage());
        } catch (IOException exception) {
            throw new LoopbackBridge.HttpFailure(500, "Unable to read the latest observation");
        }
    }
}

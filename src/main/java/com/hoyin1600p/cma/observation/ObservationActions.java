package com.hoyin1600p.cma.observation;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;

import java.util.LinkedHashMap;
import java.util.Map;

public final class ObservationActions {
    private ObservationActions() {
    }

    public static ControlAction capture(String reason) {
        String captureReason = reason == null || reason.isBlank() ? "explicit_request" : reason;
        return new DescribedAction("observe_capture", "Capture an observation: " + captureReason) {
            @Override
            public ActionExecution start(ControlContext context) {
                ObservationService service = CodexMinecraftAugment.observations();
                long previousFrame = service.latestCompletedFrameId();
                long previousFailures = service.status().failedCaptures();
                if (!service.requestCapture(captureReason)) {
                    return tickContext -> ActionOutcome.failure("Observations are disabled in the CMA client config");
                }
                return tickContext -> {
                    if (service.status().failedCaptures() > previousFailures
                            && service.latestCompletedFrameId() <= previousFrame) {
                        return ActionOutcome.failure(service.status().latestError());
                    }
                    if (service.latestCompletedFrameId() <= previousFrame) {
                        return null;
                    }
                    ObservationService.Status status = service.status();
                    return ActionOutcome.success("Captured observation frame " + status.latestFrameId(), statusData(status));
                };
            }
        };
    }

    public static ControlAction clickElement(long frameId, String elementId, int button) {
        return clickElement(frameId, elementId, button, 0);
    }

    public static ControlAction clickElement(long frameId, String elementId, int button, int modifiers) {
        return immediate(
                "click_element",
                "Click element " + elementId + " from frame " + frameId,
                context -> ActionOutcome.success(
                        "Clicked observed element",
                        CodexMinecraftAugment.observations().clickElement(frameId, elementId, button, modifiers)
                )
        );
    }

    public static ControlAction clickCurrentElement(String elementId, int button) {
        return clickCurrentElement(elementId, button, 0);
    }

    public static ControlAction clickCurrentElement(String elementId, int button, int modifiers) {
        return immediate(
                "click_current_element",
                "Click current element " + elementId,
                context -> ActionOutcome.success(
                        "Clicked current semantic element",
                        CodexMinecraftAugment.observations().clickCurrentElement(elementId, button, modifiers)
                )
        );
    }

    public static ControlAction status() {
        return immediate("observe_status", "Read observation service status", context ->
                ActionOutcome.success("Read observation service status", statusData(CodexMinecraftAugment.observations().status())));
    }

    public static Map<String, Object> statusData(ObservationService.Status status) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("completedCaptures", status.completedCaptures());
        data.put("failedCaptures", status.failedCaptures());
        data.put("coalescedRequests", status.coalescedRequests());
        data.put("latestFrameId", status.latestFrameId());
        data.put("latestCapturedAt", status.latestCapturedAt());
        data.put("latestReasons", status.latestReasons());
        data.put("latestTotalMilliseconds", status.latestTotalMilliseconds());
        data.put("averageTotalMilliseconds", status.averageTotalMilliseconds());
        data.put("latestImageBytes", status.latestImageBytes());
        data.put("latestWidgetCount", status.latestWidgetCount());
        data.put("latestManifestPath", status.latestManifestPath());
        data.put("latestImagePath", status.latestImagePath());
        data.put("latestError", status.latestError());
        return data;
    }

    private static ControlAction immediate(String type, String description, ImmediateOperation operation) {
        return new DescribedAction(type, description) {
            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> operation.run(tickContext);
            }
        };
    }

    @FunctionalInterface
    private interface ImmediateOperation {
        ActionOutcome run(ControlContext context);
    }

    private abstract static class DescribedAction implements ControlAction {
        private final String type;
        private final String description;

        private DescribedAction(String type, String description) {
            this.type = type;
            this.description = description;
        }

        @Override
        public final String type() {
            return type;
        }

        @Override
        public final String describe() {
            return description;
        }
    }
}

package com.hoyin1600p.cma.observation;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.BackgroundInput;
import com.hoyin1600p.cma.control.ControlContext;
import org.lwjgl.glfw.GLFW;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public final class ObservationActions {
    public static final int DEFAULT_CAPTURE_TIMEOUT_TICKS = 600;
    private static final int MIN_CAPTURE_TIMEOUT_TICKS = 20;
    private static final int MAX_CAPTURE_TIMEOUT_TICKS = 7200;

    private ObservationActions() {
    }

    public static ControlAction capture(String reason) {
        return capture(reason, ObservationService.CaptureSource.WORLD, DEFAULT_CAPTURE_TIMEOUT_TICKS);
    }

    public static ControlAction capture(String reason, ObservationService.CaptureSource source) {
        return capture(reason, source, DEFAULT_CAPTURE_TIMEOUT_TICKS);
    }

    public static ControlAction capture(String reason, ObservationService.CaptureSource source, int timeoutTicks) {
        if (timeoutTicks < MIN_CAPTURE_TIMEOUT_TICKS || timeoutTicks > MAX_CAPTURE_TIMEOUT_TICKS) {
            throw new IllegalArgumentException(
                    "timeoutTicks must be between " + MIN_CAPTURE_TIMEOUT_TICKS + " and " + MAX_CAPTURE_TIMEOUT_TICKS);
        }
        String captureReason = reason == null || reason.isBlank() ? "explicit_request" : reason;
        return new DescribedAction("observe.capture", "Capture an observation: " + captureReason) {
            @Override
            public ActionExecution start(ControlContext context) {
                ObservationService service = CodexMinecraftAugment.observations();
                long previousFrame = service.latestCompletedFrameId();
                long previousFailures = service.status().failedCaptures();
                Optional<ObservationService.CaptureTicket> ticketOpt = service.requestCaptureTicket(captureReason, source);
                if (ticketOpt.isEmpty()) {
                    return tickContext -> ActionOutcome.failure("Observations are disabled in the CMA client config");
                }
                ObservationService.CaptureTicket ticket = ticketOpt.get();
                String normalizedReason = ticket.normalizedReason();
                return new ActionExecution() {
                    private int elapsed;
                    private boolean settled;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        var completed = service.completedCaptureAfter(previousFrame, source, normalizedReason);
                        if (completed.isPresent()) {
                            settled = true;
                            return ActionOutcome.success("Captured observation frame " + completed.get().frameId(),
                                    capturedFrameData(service, completed.get()));
                        }
                        if (service.status().failedCaptures() > previousFailures && !service.isPending(source, normalizedReason)) {
                            settled = true;
                            return ActionOutcome.failure(service.status().latestError());
                        }
                        if (++elapsed >= timeoutTicks) {
                            if (!settled) {
                                settled = true;
                                service.cancelPending(ticket);
                            }
                            String suffix = isWindowIconified(tickContext) ? " (window is minimized/iconified)" : "";
                            return ActionOutcome.failure(
                                    "Observation readback did not complete within " + timeoutTicks + " ticks" + suffix);
                        }
                        return null;
                    }

                    @Override
                    public void cancel(ControlContext cancelContext) {
                        if (!settled) {
                            settled = true;
                            service.cancelPending(ticket);
                        }
                    }
                };
            }
        };
    }

    private static boolean isWindowIconified(ControlContext context) {
        try {
            if (context == null || context.minecraft() == null || context.minecraft().getWindow() == null) {
                return false;
            }
            long handle = context.minecraft().getWindow().getWindow();
            return handle != 0L && GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_ICONIFIED) == GLFW.GLFW_TRUE;
        } catch (RuntimeException | UnsatisfiedLinkError ignored) {
            return false;
        }
    }

    public static ControlAction clickElement(long frameId, String elementId, int button) {
        return clickElement(frameId, elementId, button, 0);
    }

    public static ControlAction clickElement(long frameId, String elementId, int button, int modifiers) {
        return immediate(
                "observe.click",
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

    public static ControlAction clickText(String text, int button) {
        return immediate(
                "observe.click_text",
                "Click the widget labelled " + text,
                context -> ActionOutcome.success(
                        "Clicked the widget labelled " + text,
                        CodexMinecraftAugment.observations().clickCurrentElementByText(text, button)
                                .orElseThrow(() -> new IllegalStateException(
                                        "No visible, active widget labelled '" + text + "' on the current screen"))
                )
        );
    }

    public static ControlAction clickCurrentElement(String elementId, int button, int modifiers) {
        return immediate(
                "observe.click_current",
                "Click current element " + elementId,
                context -> ActionOutcome.success(
                        "Clicked current semantic element",
                        CodexMinecraftAugment.observations().clickCurrentElement(elementId, button, modifiers)
                )
        );
    }

    /**
     * Turns periodic heartbeat captures on for visual testing (or off), until {@code reset} or logout.
     * {@code intervalTicks == null} returns to the configured behaviour.
     */
    public static ControlAction heartbeat(Integer intervalTicks) {
        if (intervalTicks != null && (intervalTicks < 0 || intervalTicks > 72000)) {
            throw new IllegalArgumentException("intervalTicks must be between 0 and 72000");
        }
        return immediate("observe.heartbeat", intervalTicks == null
                ? "Return observation heartbeat to its configured behaviour"
                : "Set observation heartbeat to " + intervalTicks + " tick(s)", context -> {
            ObservationService service = CodexMinecraftAugment.observations();
            service.overrideHeartbeat(intervalTicks);
            return ActionOutcome.success(intervalTicks == null ? "Observation heartbeat uses the config"
                    : intervalTicks == 0 ? "Observation heartbeat disabled for this session"
                    : "Observation heartbeat enabled for this session", Map.of(
                    "intervalTicks", service.heartbeatTicks(),
                    "source", service.heartbeatOverridden() ? "session" : "config"));
        });
    }

    /**
     * Semantic read of the open screen's widgets without a framebuffer capture: one call instead of
     * observe.capture + observations/latest. Use observe.capture when appearance itself is under test.
     */
    public static ControlAction screenInspect(boolean actionableOnly) {
        return screenInspect(actionableOnly, false, 1, false);
    }

    /**
     * With {@code includeText}, also records the text, item icons and tooltips drawn during the next
     * {@code frames} renders of the open screen (labels and tabs that mod screens draw without widgets).
     */
    public static ControlAction screenInspect(boolean actionableOnly, boolean includeText, int frames,
                                             boolean overlays) {
        return new DescribedAction("screen.inspect", "Inspect the current screen's widgets"
                + (includeText ? " and rendered text" : "")) {
            @Override
            public ActionExecution start(ControlContext context) {
                if (includeText && com.hoyin1600p.cma.benchmark.BenchmarkIsolation.owned()) {
                    return ignored -> ActionOutcome.failure("Rendered text capture is unavailable during a benchmark");
                }
                if (includeText) {
                    if (context.minecraft().screen == null) {
                        return ignored -> ActionOutcome.failure("No Minecraft screen is open");
                    }
                    RenderedTextRecorder.arm(frames, overlays);
                }
                return new ActionExecution() {
                    private int ticks;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        ticks++;
                        if (includeText && !RenderedTextRecorder.complete() && ticks < 20) {
                            return null;
                        }
                        Map<String, Object> data = widgetData(tickContext, actionableOnly);
                        if (includeText) {
                            boolean rendered = RenderedTextRecorder.complete();
                            data.putAll(RenderedTextRecorder.data(RenderedTextRecorder.take(), rendered));
                        }
                        return ActionOutcome.success("Inspected current screen", data);
                    }

                    @Override
                    public void cancel(ControlContext cancelContext) {
                        RenderedTextRecorder.cancel();
                    }
                };
            }
        };
    }

    private static Map<String, Object> widgetData(ControlContext context, boolean actionableOnly) {
        WidgetInspector.Inspection inspection = new WidgetInspector().inspect(context.minecraft());
        java.util.List<ObservationSnapshot.WidgetInfo> widgets = actionableOnly
                ? inspection.widgets().stream().filter(ObservationSnapshot.WidgetInfo::actionable).toList()
                : inspection.widgets();
        return buildScreenInspectData(
                context.minecraft().screen != null,
                BackgroundInput.currentScreenEpoch(context.minecraft()),
                inspection.screen(),
                inspection.viewport(),
                inspection.fingerprint(),
                inspection.widgets().size(),
                widgets
        );
    }

    static Map<String, Object> buildScreenInspectData(
            boolean isOpen,
            long screenEpoch,
            ObservationSnapshot.ScreenInfo screenInfo,
            ObservationSnapshot.Viewport viewport,
            String fingerprint,
            int widgetCount,
            java.util.List<ObservationSnapshot.WidgetInfo> widgets
    ) {
        String className = isOpen ? screenInfo.className() : "";
        String title = isOpen ? screenInfo.title() : "";
        int width = isOpen ? screenInfo.width() : 0;
        int height = isOpen ? screenInfo.height() : 0;
        boolean pauseScreen = isOpen && screenInfo.pauseScreen();

        Map<String, Object> nestedScreen = new LinkedHashMap<>();
        nestedScreen.put("open", isOpen);
        nestedScreen.put("className", isOpen ? className : "none");
        nestedScreen.put("title", title);
        nestedScreen.put("width", width);
        nestedScreen.put("height", height);
        nestedScreen.put("pauseScreen", pauseScreen);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("screenEpoch", screenEpoch);
        data.put("open", isOpen);
        data.put("class", className);
        data.put("title", title);
        data.put("width", width);
        data.put("height", height);
        data.put("pauseScreen", pauseScreen);
        data.put("screen", nestedScreen);
        data.put("viewport", viewport);
        data.put("fingerprint", fingerprint);
        data.put("widgetCount", widgetCount);
        data.put("widgets", widgets);
        return data;
    }

    public static ControlAction status() {
        return immediate("observe.status", "Read observation service status", context -> {
            Map<String, Object> data = statusData(CodexMinecraftAugment.observations().status());
            data.put("screenEpoch", BackgroundInput.currentScreenEpoch(context.minecraft()));
            return ActionOutcome.success("Read observation service status", data);
        });
    }

    /**
     * Automatic captures (actions, hitches) can complete between the request and its own frame, and they may use the
     * other source; report the frame that actually carries this request.
     */
    private static Map<String, Object> capturedFrameData(ObservationService service, ObservationService.CompletedCapture completed) {
        Map<String, Object> data = statusData(service.status());
        data.put("frameId", completed.frameId());
        data.put("source", completed.source().name().toLowerCase(java.util.Locale.ROOT));
        data.put("reasons", completed.reasons());
        data.put("imagePath", completed.imagePath());
        return data;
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

    /** Sound recorder control: {@code start} clears and records, {@code read} returns the buffer, {@code stop} ends recording. */
    public static ControlAction sounds(String mode, Long since, String contains) {
        if (!mode.equals("start") && !mode.equals("read") && !mode.equals("stop")) {
            throw new IllegalArgumentException("mode must be start, read or stop");
        }
        return immediate("observe.sounds", "Sound recorder " + mode, context -> {
            SoundRecorder recorder = SoundRecorder.get();
            return switch (mode) {
                case "start" -> ActionOutcome.success("Sound recording started", recorder.start());
                case "stop" -> ActionOutcome.success("Sound recording stopped", recorder.stop());
                default -> ActionOutcome.success("Read recorded sounds", recorder.read(since, contains));
            };
        });
    }

    /**
     * Read-only census of the live client particles (see {@link ParticleCensus}). Runs on the client thread, which is
     * also the render thread, so the particle queues are never read while they are being drawn.
     */
    public static ControlAction particles(String type, Double centerX, Double centerY, Double centerZ, Double radius,
                                          Integer limit) {
        ParticleCensus.Query query = ParticleCensus.query(type, centerX, centerY, centerZ, radius, limit);
        return immediate("observe.particles", "Census of live particles", context -> {
            net.minecraft.client.Minecraft minecraft = context.minecraft();
            if (minecraft.level == null || minecraft.player == null) {
                return ActionOutcome.failure("No playable client world is loaded");
            }
            var queues = ((com.hoyin1600p.cma.mixin.ParticleEngineAccessor) minecraft.particleEngine).cma$particles();
            java.util.List<ParticleCensus.Sample> samples = new java.util.ArrayList<>();
            for (var queue : queues.values()) {
                for (net.minecraft.client.particle.Particle particle : queue) {
                    var fields = (com.hoyin1600p.cma.mixin.ParticleAccessor) particle;
                    samples.add(new ParticleCensus.Sample(
                            ParticleCensus.typeOf(particle, particle.getClass().getSimpleName()),
                            fields.cma$x(), fields.cma$y(), fields.cma$z(),
                            fields.cma$red(), fields.cma$green(), fields.cma$blue(), fields.cma$age()));
                }
            }
            return ActionOutcome.success("Counted " + samples.size() + " live particle(s)", ParticleCensus.census(
                    query, samples, minecraft.player.getX(), minecraft.player.getY(), minecraft.player.getZ()));
        });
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

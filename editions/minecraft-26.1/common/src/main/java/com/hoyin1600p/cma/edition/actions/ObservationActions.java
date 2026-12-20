package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.observation.FrameHealth;
import com.hoyin1600p.cma.edition.observation.HoverCapture;
import com.hoyin1600p.cma.edition.observation.HoverTarget;
import com.hoyin1600p.cma.edition.observation.ObservationService;
import com.hoyin1600p.cma.edition.observation.ParticleReader;
import com.hoyin1600p.cma.edition.observation.WidgetInspector;
import com.hoyin1600p.cma.edition.observation.WidgetTextMatch;
import com.hoyin1600p.cma.observation.ParticleCensus;
import com.hoyin1600p.cma.observation.SoundRecorder;

import java.util.Map;
import java.util.concurrent.CompletionException;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/** Forge-compatible observation actions, including render waits and frozen-scene assertions. */
public final class ObservationActions {
    private ObservationActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        builder.add("observe.capture", "observation", true, "Capture semantic state and a JPEG framebuffer.",
                arguments -> capture(arguments.string("reason"), ObservationService.CaptureSource.parse(arguments.string("source")),
                        arguments.integer("timeoutTicks")),
                optional("reason", "string", "scenario", "Capture reason."),
                optional("source", "string", "world", "world: main render target. window: composited OpenGL back buffer including overlays; requires a visible, unobscured window.")
                        .oneOf("world", "window"),
                optional("timeoutTicks", "integer", ObservationService.DEFAULT_READBACK_TIMEOUT_TICKS,
                        "Maximum ticks to wait for framebuffer readback before failing.").range(20, 7200));
        builder.add("observe.status", "observation", true, "Read observation service status.",
                arguments -> SimpleAction.immediate("observe.status", "Read observation service status", context -> {
                    ObservationService service = ObservationService.get(context.minecraft());
                    service.inspect(context.minecraft());
                    return ActionOutcome.success("Read observation service status", service.status());
                }));
        builder.add("observe.heartbeat", "observation", true,
                "Set the periodic observation heartbeat for this session; off by default and cleared on logout.",
                arguments -> {
                    Integer interval = arguments.has("intervalTicks") ? arguments.integer("intervalTicks") : null;
                    return SimpleAction.immediate("observe.heartbeat", "Set observation heartbeat", context -> {
                        ObservationService service = ObservationService.get(context.minecraft());
                        service.overrideHeartbeat(interval);
                        return ActionOutcome.success(interval == null ? "Observation heartbeat uses the config"
                                : interval == 0 ? "Observation heartbeat disabled for this session" : "Observation heartbeat enabled for this session",
                                Map.of("intervalTicks", service.heartbeatTicks(), "source", service.heartbeatOverridden() ? "session" : "config"));
                    });
                }, optional("intervalTicks", "integer", null, "Capture interval; 0 disables, omit to return to the config.").range(0, 72000));
        builder.add("observe.sounds", "observation", true,
                "Record the sounds the client plays (client-side and server-sent, positioned and UI) in a ring buffer of "
                        + SoundRecorder.CAPACITY + " entries. start clears the buffer and begins recording; read returns data.sounds "
                        + "(id, category, x, y, z, volume, pitch, tick, gameTime), oldest first; stop ends recording but keeps the buffer.",
                arguments -> {
                    String mode = arguments.string("mode");
                    Long since = arguments.has("since") ? (long) arguments.integer("since") : null;
                    String contains = arguments.has("contains") ? arguments.string("contains") : null;
                    return SimpleAction.immediate("observe.sounds", "Sound recorder " + mode, context -> {
                        SoundRecorder recorder = SoundRecorder.get();
                        return switch (mode) {
                            case "start" -> ActionOutcome.success("Sound recording started", recorder.start());
                            case "stop" -> ActionOutcome.success("Sound recording stopped", recorder.stop());
                            default -> ActionOutcome.success("Read recorded sounds", recorder.read(since, contains));
                        };
                    });
                },
                optional("mode", "string", "read", "start: clear the buffer and record; read: return the recorded sounds; stop: stop recording.")
                        .oneOf("start", "read", "stop"),
                optional("since", "integer", null, "read only: keep entries whose client tick is at least this value (data.tick is the current tick).").atLeast(0),
                optional("contains", "string", null, "read only: keep entries whose sound id contains this text, case-insensitive."));
        builder.add("observe.click", "observation", false, "Click a current semantic widget safely.",
                arguments -> click((long) arguments.integer("frameId"), arguments.string("elementId"),
                        arguments.integer("button"), arguments.integer("modifiers")),
                required("frameId", "integer", "Observation frame ID."), required("elementId", "string", "Stable element ID."),
                optional("button", "integer", 0, "Mouse button.").range(0, 8),
                optional("modifiers", "integer", 0, "Shift=1, Control=2, Alt=4, Super=8.").range(0, 15));
        builder.add("observe.click_current", "observation", false, "Resolve an observed element ID against the live screen and click it.",
                arguments -> click(null, arguments.string("elementId"), arguments.integer("button"), arguments.integer("modifiers")),
                required("elementId", "string", "Stable element ID."), optional("button", "integer", 0, "Mouse button.").range(0, 8),
                optional("modifiers", "integer", 0, "Shift=1, Control=2, Alt=4, Super=8.").range(0, 15));
        builder.add("observe.click_text", "observation", false,
                "Click the first visible, active widget whose text matches (case ignored), e.g. a Claim or Done button; "
                        + "no coordinates, so it survives GUI scale changes.",
                arguments -> clickText(arguments.string("text"), arguments.integer("button")),
                required("text", "string", "Widget text as screen.inspect reports it."),
                optional("button", "integer", 0, "Mouse button.").range(0, 8));
        builder.add("observe.hover_capture", "observation", false,
                "Hold a virtual GUI hover and modifiers through complete rendered frames, then capture a private PNG; ten second deadline.",
                arguments -> {
                    HoverTarget target = new HoverTarget(arguments.has("menuId") ? arguments.integer("menuId") : null,
                            arguments.has("slotIndex") ? arguments.integer("slotIndex") : null,
                            arguments.has("x") ? arguments.number("x") : null, arguments.has("y") ? arguments.number("y") : null,
                            arguments.integer("modifiers"), arguments.integer("settleFrames"), arguments.bool("includeText"));
                    return new SimpleAction("observe.hover_capture", "Capture a rendered tooltip", context -> new HoverCapture(context, target));
                },
                optional("menuId", "integer", null, "Expected synchronized menu ID; required with slotIndex.").atLeast(0),
                optional("slotIndex", "integer", null, "Nonempty active menu slot; excludes x/y.").atLeast(0),
                optional("x", "number", null, "GUI coordinate; requires y, excludes slotIndex.").atLeast(0),
                optional("y", "number", null, "GUI coordinate; requires x, excludes slotIndex.").atLeast(0),
                optional("modifiers", "integer", 1, "Shift=1, Control=2, Alt=4; no native OS input.").range(0, 7),
                optional("settleFrames", "integer", 2, "Complete hover-rendered frames before capture.").range(2, 60),
                optional("includeText", "boolean", false, "Also return data.text, the text, item icons and tooltip lines drawn "
                        + "while the hover was held (source tooltip, item or font, with GUI x/y and colour), and data.textCapture."));
        builder.add("observe.particles", "observation", true,
                "Read-only census of the live client particles. Returns data.count (matches), data.engineTotal (all live "
                        + "particles), data.byType (type id to count), data.bbox (min/max x,y,z or null), data.colors (top 8 "
                        + "r,g,b buckets with counts, 0-255) and data.particles (type, x, y, z, r, g, b, age; capped by limit). "
                        + "Particles added without a type (for example firework sparks) report unknown:<class>. "
                        + "A particle is counted only while it is alive, so read soon after causing it.",
                arguments -> {
                    ParticleCensus.Query query = ParticleCensus.query(arguments.has("type") ? arguments.string("type") : null,
                            arguments.has("centerX") ? arguments.number("centerX") : null,
                            arguments.has("centerY") ? arguments.number("centerY") : null,
                            arguments.has("centerZ") ? arguments.number("centerZ") : null,
                            arguments.has("radius") ? arguments.number("radius") : null,
                            arguments.has("limit") ? arguments.integer("limit") : null);
                    return SimpleAction.immediate("observe.particles", "Census of live particles", context -> {
                        var player = context.minecraft().player;
                        if (player == null || context.minecraft().level == null) {
                            return ActionOutcome.failure("No playable client world is loaded");
                        }
                        var samples = ParticleReader.samples(context.minecraft());
                        return ActionOutcome.success("Counted " + samples.size() + " live particle(s)",
                                ParticleCensus.census(query, samples, player.getX(), player.getY(), player.getZ()));
                    });
                },
                optional("type", "string", "*", "Particle type id such as minecraft:flame (namespace optional), or * for all."),
                optional("centerX", "number", null, "Centre of the radius filter; give all three or none (none: the player)."),
                optional("centerY", "number", null, "Centre Y."),
                optional("centerZ", "number", null, "Centre Z."),
                optional("radius", "number", null, "Only particles within this many blocks of the centre; omit for every particle.").atLeast(0),
                optional("limit", "integer", 64, "Entries returned in data.particles (counts still cover every match).").range(0, 1000));
        builder.add("wait.stable_frames", "wait", true, "Wait for a stable frame-time window.",
                arguments -> stableFrames(arguments.number("maximumMilliseconds"), arguments.integer("consecutiveFrames"),
                        arguments.integer("timeoutTicks")),
                optional("maximumMilliseconds", "number", 33.4, "Maximum frame time.").atLeast(0),
                optional("consecutiveFrames", "integer", 20, "Required consecutive frames.").atLeast(1),
                optional("timeoutTicks", "integer", 1200, "Wait timeout.").range(1, 144000));
        builder.add("assert.not_frozen", "assertion", true, "Assert recent observations do not indicate a frozen scene.",
                arguments -> SimpleAction.immediate("assert.not_frozen", "Assert no frozen-frame evidence", context -> {
                    int count = ObservationService.get(context.minecraft()).health().frozenObservations();
                    return count < 2 ? ActionOutcome.success("No frozen-frame evidence was detected")
                            : ActionOutcome.failure("Frozen-frame detector count is " + count);
                }));
    }

    private static SimpleAction capture(String reason, ObservationService.CaptureSource source, int timeoutTicks) {
        String captureReason = reason == null || reason.isBlank() ? "explicit_request" : reason;
        return new SimpleAction("observe.capture", "Capture an observation: " + captureReason, context -> {
            ObservationService service = ObservationService.get(context.minecraft());
            ObservationService.CaptureRequest request = service.request(context.minecraft(), captureReason, source, timeoutTicks);
            return new ActionRun() {
                private int elapsed;
                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    if (request.result().isDone()) {
                        try {
                            Map<String, Object> data = request.result().join();
                            return ActionOutcome.success("Captured observation frame " + data.get("frameId"), data);
                        } catch (CompletionException exception) {
                            return ActionOutcome.failure(exception.getCause().getMessage());
                        }
                    }
                    if (++elapsed >= timeoutTicks) {
                        service.cancel(request);
                        String suffix = ObservationService.isIconified(tickContext.minecraft())
                                ? " (window is minimized/iconified)" : "";
                        return ActionOutcome.failure("Observation readback did not complete within " + timeoutTicks + " ticks" + suffix);
                    }
                    return null;
                }
                @Override
                public void cancel(ActionContext cancelContext) { service.cancel(request); }
            };
        });
    }

    private static SimpleAction click(Long frameId, String elementId, int button, int modifiers) {
        String name = frameId == null ? "observe.click_current" : "observe.click";
        return SimpleAction.immediate(name, "Click observed element " + elementId, context -> ActionOutcome.success(
                frameId == null ? "Clicked current semantic element" : "Clicked observed element",
                ObservationService.get(context.minecraft()).click(context.minecraft(), frameId, elementId, button, modifiers)));
    }

    private static SimpleAction clickText(String text, int button) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Widget text must not be blank");
        }
        return SimpleAction.immediate("observe.click_text", "Click the widget labelled " + text, context -> {
            ObservationService service = ObservationService.get(context.minecraft());
            var widgets = service.inspect(context.minecraft()).targets().values().stream()
                    .map(WidgetInspector.Target::info).toList();
            String elementId = WidgetTextMatch.firstElementId(widgets, text).orElseThrow(() -> new IllegalStateException(
                    "No visible, active widget labelled '" + text + "' on the current screen"));
            return ActionOutcome.success("Clicked the widget labelled " + text,
                    service.click(context.minecraft(), null, elementId, button, 0));
        });
    }

    private static SimpleAction stableFrames(double requestedMaximum, int requestedFrames, int timeout) {
        double maximum = Math.max(1, Math.min(requestedMaximum, 1000));
        int required = Math.max(1, Math.min(requestedFrames, 1200));
        return new SimpleAction("wait.stable_frames", "Wait for " + required + " stable frames", context -> {
            FrameHealth health = ObservationService.get(context.minecraft()).health();
            long initialSequence = health.sample().sequence();
            return new ActionRun() {
                private int elapsed, stable;
                private long sequence = initialSequence;
                @Override
                public ActionOutcome tick(ActionContext tickContext) {
                    for (FrameHealth.Sample sample : health.samplesAfter(sequence)) {
                        if (sample.sequence() != sequence + 1) stable = 0;
                        sequence = sample.sequence();
                        stable = sample.milliseconds() > 0 && sample.milliseconds() <= maximum ? stable + 1 : 0;
                    }
                    if (stable >= required) return ActionOutcome.success("Frame time stabilized", Map.of(
                            "maximumMilliseconds", maximum, "consecutiveFrames", stable, "elapsedTicks", elapsed));
                    if (elapsed++ >= timeout) return ActionOutcome.failure("Timed out waiting for stable frame times");
                    return null;
                }
            };
        });
    }
}

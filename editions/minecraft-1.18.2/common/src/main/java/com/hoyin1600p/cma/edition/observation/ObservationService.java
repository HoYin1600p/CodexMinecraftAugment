package com.hoyin1600p.cma.edition.observation;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.benchmark.BenchmarkIsolation;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.runtime.EditionRuntimePaths;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import com.hoyin1600p.cma.edition.input.MouseButtonEvent;
import com.hoyin1600p.cma.edition.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Client-thread scheduling with a single image worker and bounded, coalesced capture requests. */
public final class ObservationService {
    public static final int DEFAULT_READBACK_TIMEOUT_TICKS = 600;
    static final long AUTOMATIC_READBACK_DEADLINE_NANOS = 10_000_000_000L;
    private static final long MIN_EXPLICIT_READBACK_DEADLINE_NANOS = 10_000_000_000L;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private static volatile ObservationService instance;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "cma-observation-writer");
        thread.setDaemon(true);
        return thread;
    });
    private final ObservationStore store;
    private final WidgetInspector inspector = new WidgetInspector();
    private final FrameHealth health = new FrameHealth();
    private final AtomicBoolean inFlight = new AtomicBoolean();
    private final AtomicBoolean resetRequested = new AtomicBoolean();
    private final List<CaptureRequest> pending = new ArrayList<>();
    private volatile Completed latest;
    private long awaitingReadbackFrame;
    private long readbackStartedNanos;
    private long readbackDeadline;
    private long readbackTimeoutNanos = AUTOMATIC_READBACK_DEADLINE_NANOS;
    private List<CaptureRequest> readbackRequests = new ArrayList<>();
    private long nextFrame;
    private long ticks;
    private Integer heartbeatOverride;
    private Object previousLevel;
    private Screen epochScreen;
    private WidgetInspector.Viewport epochViewport;
    private volatile long screenEpoch;
    private long postActionCaptureAt = Long.MAX_VALUE;
    private Screen polledScreen;
    private String polledFingerprint = "";
    private long completedCaptures, failedCaptures, coalescedRequests;
    private double totalMilliseconds;
    private String latestError = "";

    private ObservationService(Minecraft minecraft) {
        store = ObservationStore.forRuntime(EditionRuntimePaths.forGameDirectory(minecraft.gameDirectory.toPath()).runtimeDirectory());
        try {
            nextFrame = store.latest().map(json -> json.get("frameId").getAsLong()).orElse(0L);
        } catch (Exception exception) {
            latestError = "Previous observation could not be read: " + exception.getClass().getSimpleName();
        }
    }

    public static ObservationService get(Minecraft minecraft) {
        if (instance == null) {
            synchronized (ObservationService.class) {
                if (instance == null) instance = new ObservationService(minecraft);
            }
        }
        return instance;
    }

    public static void clientTick(Minecraft minecraft) {
        com.hoyin1600p.cma.observation.SoundRecorder.tick();
        ObservationService service = get(minecraft);
        service.ticks++;
        service.expireReadback();
        if (service.resetRequested.getAndSet(false)) {
            service.heartbeatOverride = null;
            service.postActionCaptureAt = Long.MAX_VALUE;
            for (CaptureRequest request : List.copyOf(service.pending)) service.cancel(request);
            HoverCapture.cancelActive("Control reset");
        }
        if (service.previousLevel != minecraft.level) {
            if (service.previousLevel != null) {
                service.heartbeatOverride = null;
                service.health.resetScene();
                HoverCapture.cancelActive("World changed or disconnected");
            }
            service.previousLevel = minecraft.level;
        }
        if (!BenchmarkIsolation.owned()) {
            if (service.ticks % 4 == 0) {
                try {
                    WidgetInspector.Inspection current = service.inspect(minecraft);
                    if (current.screenIdentity() != service.polledScreen || !current.fingerprint().equals(service.polledFingerprint)) {
                        service.automaticCapture("semantic_change");
                        service.polledScreen = current.screenIdentity();
                        service.polledFingerprint = current.fingerprint();
                    }
                } catch (RuntimeException exception) {
                    service.recordFailure("Semantic inspection failed: " + exception.getClass().getSimpleName());
                }
            }
            int interval = service.heartbeatTicks();
            if (interval > 0 && service.ticks % interval == 0) service.automaticCapture("heartbeat");
            if (service.ticks >= service.postActionCaptureAt) {
                service.postActionCaptureAt = Long.MAX_VALUE;
                service.automaticCapture("action_completed");
            }
        }
        HoverCapture.checkActive();
    }

    public static void renderStart(Minecraft minecraft) {
        get(minecraft);
        HoverCapture.renderStart();
    }

    public static boolean isIconified(Minecraft minecraft) {
        return GLFW.glfwGetWindowAttrib(minecraft.getWindow().getWindow(), GLFW.GLFW_ICONIFIED) != 0;
    }

    public static void renderEnd(Minecraft minecraft) {
        ObservationService service = get(minecraft);
        if (!isIconified(minecraft)) {
            service.health.frameCompleted(System.nanoTime());
            HoverCapture.renderEnd();
            service.capturePending(minecraft, CaptureSource.WORLD);
        } else {
            HoverCapture.cancelActive("Window minimized before hover rendering completed");
        }
    }

    public static void requestReset() {
        ObservationService service = instance;
        if (service != null) service.resetRequested.set(true);
    }

    public static void actionCompleted(ControlResult result) {
        String type = result.actionType();
        if (type.startsWith("observe.") || type.startsWith("wait.") || type.startsWith("assert.")
                || type.startsWith("state.") || type.startsWith("benchmark.")
                || type.equals("screenshot") || type.endsWith(".inspect")) return;
        Minecraft minecraft = Minecraft.getInstance();
        Runnable schedule = () -> {
            ObservationService service = get(minecraft);
            service.postActionCaptureAt = service.ticks + 2;
        };
        if (minecraft.isSameThread()) schedule.run();
        else minecraft.execute(schedule);
    }

    /** Called immediately before the OpenGL backend swaps, after every overlay has rendered. */
    public static void beforeBufferSwap() {
        Minecraft minecraft = Minecraft.getInstance();
        get(minecraft).capturePending(minecraft, CaptureSource.WINDOW);
    }

    public WidgetInspector.Inspection inspect(Minecraft minecraft) {
        requireClientThread(minecraft);
        WidgetInspector.Inspection inspection = inspector.inspect(minecraft);
        if (inspection.screenIdentity() != epochScreen || !inspection.viewport().equals(epochViewport)) {
            screenEpoch++;
            epochScreen = inspection.screenIdentity();
            epochViewport = inspection.viewport();
        }
        return inspection;
    }

    public CaptureRequest request(Minecraft minecraft, String reason, CaptureSource source) {
        return request(minecraft, reason, source, DEFAULT_READBACK_TIMEOUT_TICKS);
    }

    public CaptureRequest request(Minecraft minecraft, String reason, CaptureSource source, int timeoutTicks) {
        return enqueue(minecraft, reason, source, explicitDeadlineNanos(timeoutTicks), true);
    }

    private CaptureRequest enqueue(Minecraft minecraft, String reason, CaptureSource source,
                                   long deadlineNanos, boolean explicit) {
        requireClientThread(minecraft);
        if (source == CaptureSource.WINDOW && GLFW.glfwGetCurrentContext() == 0) {
            throw new IllegalStateException("source=window requires an OpenGL default framebuffer; Vulkan is unsupported");
        }
        String normalized = normalizeReason(reason);
        if (!BenchmarkIsolation.allowsCapture(normalized)) {
            if (explicit) {
                throw new IllegalStateException("Observation capture is blocked while a benchmark owns isolation");
            }
            return null;
        }
        synchronized (this) {
            if (pending.size() >= 64) throw new IllegalStateException("Too many pending observation requests");
            CaptureRequest request = new CaptureRequest(normalized, source, deadlineNanos, explicit);
            if (inFlight.get() || !pending.isEmpty()) {
                coalescedRequests++;
            }
            pending.add(request);
            return request;
        }
    }

    private void automaticCapture(String reason) {
        if (BenchmarkIsolation.owned()) return;
        if (pending.stream().noneMatch(request -> request.source == CaptureSource.WORLD && request.reason.equals(reason))) {
            enqueue(Minecraft.getInstance(), reason, CaptureSource.WORLD, AUTOMATIC_READBACK_DEADLINE_NANOS, false);
        }
    }

    public synchronized void discardRoutineCaptures() {
        postActionCaptureAt = Long.MAX_VALUE;
        List<CaptureRequest> toCancel = new ArrayList<>();
        for (CaptureRequest request : pending) {
            if (!request.reason.startsWith("benchmark:")) {
                toCancel.add(request);
            }
        }
        for (CaptureRequest request : toCancel) {
            request.result.cancel(false);
            pending.remove(request);
        }
    }

    public synchronized boolean isCaptureIdle() {
        return !inFlight.get() && awaitingReadbackFrame == 0 && pending.isEmpty();
    }

    public void cancel(CaptureRequest request) {
        request.result.cancel(false);
        synchronized (this) {
            pending.remove(request);
            if (awaitingReadbackFrame != 0 && readbackRequests.remove(request)) {
                if (readbackRequests.isEmpty()) {
                    awaitingReadbackFrame = 0;
                    readbackStartedNanos = 0L;
                    readbackDeadline = 0L;
                    readbackTimeoutNanos = AUTOMATIC_READBACK_DEADLINE_NANOS;
                    inFlight.set(false);
                } else {
                    readbackTimeoutNanos = computeReadbackTimeoutNanos(readbackRequests);
                    readbackDeadline = readbackStartedNanos + readbackTimeoutNanos;
                }
            }
        }
    }

    static long explicitDeadlineNanos(int timeoutTicks) {
        return Math.max(MIN_EXPLICIT_READBACK_DEADLINE_NANOS, timeoutTicks * 50_000_000L);
    }

    static long computeReadbackTimeoutNanos(List<CaptureRequest> requests) {
        long explicitMax = 0L;
        long automaticMax = 0L;
        for (CaptureRequest request : requests) {
            if (request.explicit) {
                explicitMax = Math.max(explicitMax, request.deadlineNanos);
            } else {
                automaticMax = Math.max(automaticMax, request.deadlineNanos);
            }
        }
        if (explicitMax > 0L) {
            return explicitMax;
        }
        return automaticMax > 0L ? automaticMax : AUTOMATIC_READBACK_DEADLINE_NANOS;
    }

    private void capturePending(Minecraft minecraft, CaptureSource source) {
        if (BenchmarkIsolation.measuring()) return;
        List<CaptureRequest> requests;
        synchronized (this) {
            if (pending.stream().noneMatch(request -> request.source == source)) return;
            if (source == CaptureSource.WORLD && pending.stream().anyMatch(request -> request.source == CaptureSource.WINDOW)) return;
            if (!inFlight.compareAndSet(false, true)) return;
            requests = new ArrayList<>(pending.stream().filter(request -> request.source == source).toList());
            pending.removeAll(requests);
        }
        long started = System.nanoTime();
        try {
            WidgetInspector.Inspection inspection = inspect(minecraft);
            long frame = ++nextFrame;
            long timeoutNanos = computeReadbackTimeoutNanos(requests);
            synchronized (this) {
                awaitingReadbackFrame = frame;
                readbackStartedNanos = started;
                readbackTimeoutNanos = timeoutNanos;
                readbackDeadline = started + timeoutNanos;
                readbackRequests = requests;
            }
            Instant capturedAt = Instant.now();
            List<String> reasons = requests.stream().map(request -> request.reason).distinct().toList();
            double inspectionMilliseconds = milliseconds(started);
            long readStarted = System.nanoTime();
            if (source == CaptureSource.WINDOW) {
                NativeImage image = WindowFramebufferReader.readBackBuffer(minecraft.getWindow());
                submitImage(image, inspection, frame, capturedAt, reasons, source, started, inspectionMilliseconds,
                        milliseconds(readStarted));
            } else {
                ClientCompat.takeScreenshot(ClientCompat.mainRenderTarget(minecraft), image ->
                        submitImage(image, inspection, frame, capturedAt, reasons, source, started, inspectionMilliseconds,
                                milliseconds(readStarted)));
            }
        } catch (RuntimeException exception) {
            failRequests(requests, "Observation readback failed: " + exception.getMessage());
            inFlight.set(false);
        }
    }

    private void submitImage(NativeImage image, WidgetInspector.Inspection inspection, long frame, Instant capturedAt,
                             List<String> reasons, CaptureSource source, long started, double inspectionMilliseconds,
                             double readMilliseconds) {
        List<CaptureRequest> activeRequests;
        synchronized (this) {
            if (awaitingReadbackFrame != frame) {
                image.close();
                return;
            }
            activeRequests = List.copyOf(readbackRequests);
            awaitingReadbackFrame = 0;
            readbackStartedNanos = 0L;
            readbackDeadline = 0L;
            readbackRequests.clear();
        }
        if (activeRequests.isEmpty()) {
            image.close();
            inFlight.set(false);
            return;
        }
        try {
            writer.execute(() -> writeImage(image, inspection, frame, capturedAt, reasons, source, started,
                    inspectionMilliseconds, readMilliseconds, activeRequests));
        } catch (RuntimeException exception) {
            image.close();
            failRequests(activeRequests, "Observation writer is unavailable");
            inFlight.set(false);
        }
    }

    private static int argb(int abgr) { return (abgr & 0xFF00FF00) | (abgr & 255) << 16 | (abgr >>> 16 & 255); }

    private void writeImage(NativeImage image, WidgetInspector.Inspection inspection, long frame, Instant capturedAt,
                            List<String> reasons, CaptureSource source, long started, double inspectionMilliseconds,
                            double readMilliseconds, List<CaptureRequest> requests) {
        try {
            int width = image.getWidth(), height = image.getHeight();
            long conversionStarted = System.nanoTime();
            int[] pixels;
            try (image) {
                pixels = new int[Math.multiplyExact(width, height)];
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) pixels[y * width + x] = argb(image.getPixelRGBA(x, y));
                }
            }
            double conversionMilliseconds = milliseconds(conversionStarted);
            String sceneHash = ObservationImageEncoder.sceneSha256(pixels, width, height);
            long encodingStarted = System.nanoTime();
            var encoded = ObservationImageEncoder.encodeJpeg(pixels, width, height, 1280, 0.84F);
            byte[] bytes = encoded.bytes();
            double encodingMilliseconds = milliseconds(encodingStarted);
            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("schemaVersion", 4);
            snapshot.put("frameId", frame); snapshot.put("capturedAt", capturedAt.toString());
            snapshot.put("monotonicNanos", started); snapshot.put("reasons", reasons);
            snapshot.put("viewport", inspection.viewport()); snapshot.put("mouse", inspection.mouse());
            snapshot.put("screen", inspection.screen()); snapshot.put("player", inspection.player());
            snapshot.put("crosshair", inspection.crosshair()); snapshot.put("inventory", inspection.inventory());
            snapshot.put("widgets", inspection.widgets());
            snapshot.put("image", Map.of("filename", "latest.jpg", "sha256", ObservationImageEncoder.sha256(bytes),
                    "sceneSha256", sceneHash, "bytes", bytes.length, "width", encoded.width(), "height", encoded.height(), "format", "jpeg"));
            snapshot.put("metrics", Map.of("inspectionMilliseconds", inspectionMilliseconds,
                    "framebufferReadbackMilliseconds", readMilliseconds, "pixelConversionMilliseconds", conversionMilliseconds,
                    "imageEncodeMilliseconds", encodingMilliseconds, "imageWriteMilliseconds", 0,
                    "elapsedBeforeManifestMilliseconds", milliseconds(started)));
            JsonObject manifest = GSON.toJsonTree(snapshot).getAsJsonObject();
            Path imagePath = store.publish(manifest, bytes, 100);
            double elapsed = milliseconds(started);
            Completed completed = new Completed(frame, capturedAt.toString(), source, reasons, inspection,
                    imagePath, bytes.length, elapsed);
            if (source == CaptureSource.WORLD) {
                var player = inspection.player();
                health.observation(sceneHash, FrameHealth.pose(player.present(), player.dimension(),
                        player.x(), player.y(), player.z(), player.yaw(), player.pitch()));
            }
            synchronized (this) {
                completedCaptures++; totalMilliseconds += elapsed; latestError = ""; latest = completed;
            }
            Map<String, Object> data = status();
            data.put("frameId", frame); data.put("source", source.name().toLowerCase(Locale.ROOT));
            data.put("reasons", reasons); data.put("imagePath", imagePath.toString());
            requests.forEach(request -> request.result.complete(Map.copyOf(data)));
        } catch (Exception exception) {
            failRequests(requests, "Observation write failed: " + exception.getMessage());
        } finally {
            inFlight.set(false);
        }
    }

    private void failRequests(List<CaptureRequest> requests, String message) {
        List<CaptureRequest> snapshot;
        synchronized (this) {
            snapshot = List.copyOf(requests);
            awaitingReadbackFrame = 0;
            readbackStartedNanos = 0L;
            readbackDeadline = 0L;
            readbackRequests.clear();
        }
        recordFailure(message);
        snapshot.forEach(request -> request.result.completeExceptionally(new IllegalStateException(message)));
    }

    private synchronized void expireReadback() {
        if (awaitingReadbackFrame != 0 && System.nanoTime() >= readbackDeadline) {
            long seconds = Math.max(1L, readbackTimeoutNanos / 1_000_000_000L);
            failRequests(readbackRequests, "Observation readback exceeded its " + seconds + " second deadline");
            inFlight.set(false);
        }
    }

    private synchronized void recordFailure(String message) {
        failedCaptures++; latestError = message;
    }

    public synchronized Map<String, Object> status() {
        Completed completed = latest;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("completedCaptures", completedCaptures); data.put("failedCaptures", failedCaptures);
        data.put("coalescedRequests", coalescedRequests);
        data.put("latestFrameId", completed == null ? 0L : completed.frame);
        data.put("latestCapturedAt", completed == null ? "" : completed.capturedAt);
        data.put("latestReasons", completed == null ? List.of() : completed.reasons);
        data.put("latestTotalMilliseconds", completed == null ? 0.0 : completed.milliseconds);
        data.put("averageTotalMilliseconds", completedCaptures == 0 ? 0.0 : totalMilliseconds / completedCaptures);
        data.put("latestImageBytes", completed == null ? 0L : completed.imageBytes);
        data.put("latestWidgetCount", completed == null ? 0 : completed.inspection.widgets().size());
        data.put("latestManifestPath", completed == null ? "" : store.directory().resolve("latest.json").toString());
        data.put("latestImagePath", completed == null ? "" : store.directory().resolve("latest.jpg").toString());
        data.put("latestError", latestError); data.put("screenEpoch", screenEpoch);
        return data;
    }

    public Map<String, Object> click(Minecraft minecraft, Long frameId, String elementId, int button, int modifiers) {
        WidgetInspector.Inspection current = inspect(minecraft);
        if (current.screenIdentity() == null) throw new IllegalStateException("No Minecraft screen is open");
        Completed completed = latest;
        if (frameId != null) {
            if (completed == null || completed.frame != frameId) throw new IllegalStateException("Stale observation frame");
            if (current.screenIdentity() != completed.inspection.screenIdentity()
                    || !current.fingerprint().equals(completed.inspection.fingerprint())) {
                automaticCapture("stale_element_tree");
                throw new IllegalStateException("The widget tree changed; request a new observation");
            }
        }
        WidgetInspector.Target target = current.targets().get(elementId);
        if (target == null) {
            automaticCapture("current_element_missing");
            throw new IllegalArgumentException("Unknown or non-actionable element ID: " + elementId);
        }
        var info = target.info();
        if (!info.visible() || !info.active()) throw new IllegalStateException("Element is not currently visible and active");
        double x = info.x() + info.width() / 2.0, y = info.y() + info.height() / 2.0;
        Screen screen = current.screenIdentity();
        MouseButtonEvent event = new MouseButtonEvent(x, y, new MouseButtonInfo(button, modifiers));
        boolean[] handled = SyntheticModifiers.withModifiers(modifiers, () -> {
            boolean pressed = screen.mouseClicked(event.x(), event.y(), event.button());
            Screen after = ClientCompat.screen(minecraft);
            boolean released = after != null && after.mouseReleased(event.x(), event.y(), event.button());
            return new boolean[]{pressed, released};
        });
        automaticCapture("action_completed");
        Map<String, Object> data = new LinkedHashMap<>();
        if (frameId != null) data.put("frameId", frameId);
        data.put("elementId", elementId); data.put("button", button); data.put("modifiers", modifiers);
        data.put("x", x); data.put("y", y); data.put("pressedHandled", handled[0]); data.put("releasedHandled", handled[1]);
        data.put("screen", screen.getClass().getName());
        if (frameId == null) data.put("liveFingerprint", current.fingerprint());
        return data;
    }

    public int heartbeatTicks() { return heartbeatOverride == null ? 0 : heartbeatOverride; }
    public boolean heartbeatOverridden() { return heartbeatOverride != null; }
    public void overrideHeartbeat(Integer ticks) { heartbeatOverride = ticks; }
    public FrameHealth health() { return health; }

    public static String normalizeReason(String reason) {
        String normalized = reason == null || reason.isBlank() ? "requested" : reason.trim();
        return normalized.length() > 96 ? normalized.substring(0, 96) : normalized;
    }

    private static double milliseconds(long start) { return (System.nanoTime() - start) / 1_000_000.0; }
    private static void requireClientThread(Minecraft minecraft) {
        if (!minecraft.isSameThread()) throw new IllegalStateException("Observation operation must run on the client thread");
    }

    public enum CaptureSource {
        WORLD, WINDOW;
        public static CaptureSource parse(String value) {
            if (value == null || value.isBlank() || value.equals("world")) return WORLD;
            if (value.equals("window")) return WINDOW;
            throw new IllegalArgumentException("Unknown capture source; expected world or window");
        }
    }

    public static final class CaptureRequest {
        private final String reason;
        private final CaptureSource source;
        private final long deadlineNanos;
        private final boolean explicit;
        private final CompletableFuture<Map<String, Object>> result = new CompletableFuture<>();
        CaptureRequest(String reason, CaptureSource source, long deadlineNanos, boolean explicit) {
            this.reason = reason;
            this.source = source;
            this.deadlineNanos = deadlineNanos;
            this.explicit = explicit;
        }
        public CompletableFuture<Map<String, Object>> result() { return result; }
    }

    private record Completed(long frame, String capturedAt, CaptureSource source, List<String> reasons,
                             WidgetInspector.Inspection inspection, Path imagePath, long imageBytes, double milliseconds) {
    }
}

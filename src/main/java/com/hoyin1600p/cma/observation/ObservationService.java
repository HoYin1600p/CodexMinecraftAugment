package com.hoyin1600p.cma.observation;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.api.ActionStatus;
import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.control.SyntheticScreenModifiers;
import com.hoyin1600p.cma.inventory.InventoryService;
import com.hoyin1600p.cma.inventory.InventorySnapshot;
import com.hoyin1600p.cma.runtime.CmaRuntimePaths;
import com.hoyin1600p.cma.observation.ObservationSnapshot.CaptureMetrics;
import com.hoyin1600p.cma.observation.ObservationSnapshot.ImageInfo;
import com.hoyin1600p.cma.observation.WidgetInspector.ElementTarget;
import com.hoyin1600p.cma.observation.WidgetInspector.Inspection;
import com.hoyin1600p.cma.world.WorldInspector;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

public final class ObservationService {
    private static final Logger LOGGER = LogManager.getLogger("cma/observations");
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .setPrettyPrinting()
            .create();
    private static final int MAX_RECENT_COMPLETIONS = 256;
    private static final DateTimeFormatter HISTORY_TIME = DateTimeFormatter
            .ofPattern("yyyyMMdd'T'HHmmss.SSS'Z'", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    static final Set<String> AUTO_CAPTURE_SKIP_TYPES = Set.of(
            "observe.capture",
            "observe.status",
            "debug.snapshot",
            "profile.report",
            "wait"
    );

    static boolean shouldAutoCaptureAfter(String actionType) {
        return actionType != null && !AUTO_CAPTURE_SKIP_TYPES.contains(actionType);
    }

    private final WidgetInspector inspector = new WidgetInspector();
    private final Path outputDirectory = CmaRuntimePaths.currentInstance().resolve("observations");
    private final Path historyDirectory = outputDirectory.resolve("history");
    private final Set<String> pendingReasons = new TreeSet<>();
    private final Set<String> pendingWindowReasons = new TreeSet<>();
    private final Map<String, Set<Long>> pendingWorldTickets = new LinkedHashMap<>();
    private final Map<String, Set<Long>> pendingWindowTickets = new LinkedHashMap<>();
    private final AtomicLong nextRequestTicket = new AtomicLong();
    private final AtomicBoolean captureInFlight = new AtomicBoolean();
    private final AtomicLong nextFrameId = new AtomicLong();
    private final PriorityQueue<ScheduledCapture> scheduledCaptures = new PriorityQueue<>(
            Comparator.comparingLong(ScheduledCapture::dueTick)
    );
    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "cma-observation-writer");
        thread.setDaemon(true);
        return thread;
    });
    private final List<Consumer<ObservationSnapshot>> completionListeners = new CopyOnWriteArrayList<>();
    private final CompletedCaptureLog completedCaptureLog = new CompletedCaptureLog(MAX_RECENT_COMPLETIONS);

    private Screen lastPolledScreen;
    private String lastPolledFingerprint = "";
    private String lastPolledInventoryFingerprint = "";
    private boolean pollInitialized;
    private long clientTicks;

    private volatile Integer heartbeatOverrideTicks;
    private volatile long latestCompletedFrameId;
    private volatile ObservationSnapshot latestSnapshot;
    private volatile Registry latestRegistry;
    private volatile Status status = Status.empty();

    public ObservationService() {
        Path latestManifest = outputDirectory.resolve("latest.json");
        if (!Files.isRegularFile(latestManifest)) {
            return;
        }
        try {
            String json = Files.readString(latestManifest, StandardCharsets.UTF_8);
            long previousFrameId = JsonParser.parseString(json).getAsJsonObject().get("frameId").getAsLong();
            nextFrameId.set(Math.max(0L, previousFrameId));
        } catch (RuntimeException | IOException exception) {
            LOGGER.warn("Unable to continue the previous CMA observation frame sequence", exception);
        }
    }

    public void clientTick(Minecraft minecraft) {
        SoundRecorder.tick();
        if (com.hoyin1600p.cma.benchmark.BenchmarkIsolation.owned()) return;
        if (!CmaConfig.OBSERVATIONS_ENABLED.get()) {
            return;
        }
        clientTicks++;
        releaseScheduledCaptures();

        int pollTicks = CmaConfig.OBSERVATION_POLL_TICKS.get();
        if (!pollInitialized || clientTicks % pollTicks == 0L) {
            Inspection inspection = inspector.inspect(minecraft);
            String inventoryFingerprint = minecraft.screen instanceof AbstractContainerScreen<?>
                    ? InventoryService.fingerprint(minecraft)
                    : "";
            if (!pollInitialized) {
                pollInitialized = true;
                requestCapture("initial_state");
            } else if (inspection.screenIdentity() != lastPolledScreen) {
                requestCapture("screen_changed");
            } else if (!inspection.fingerprint().equals(lastPolledFingerprint)) {
                requestCapture("semantic_state_changed");
            } else if (!inventoryFingerprint.equals(lastPolledInventoryFingerprint)) {
                requestCapture("inventory_state_changed");
            }
            lastPolledScreen = inspection.screenIdentity();
            lastPolledFingerprint = inspection.fingerprint();
            lastPolledInventoryFingerprint = inventoryFingerprint;
        }

        int heartbeatTicks = heartbeatTicks();
        if (heartbeatTicks > 0 && clientTicks % heartbeatTicks == 0L) {
            requestCapture("heartbeat");
        }
    }

    /** Effective heartbeat interval: a session override from {@code observe.heartbeat}, else the config. */
    public int heartbeatTicks() {
        Integer override = heartbeatOverrideTicks;
        if (override != null) {
            return override;
        }
        return CmaConfig.OBSERVATION_HEARTBEAT_ENABLED.get() ? CmaConfig.OBSERVATION_HEARTBEAT_TICKS.get() : 0;
    }

    public boolean heartbeatOverridden() {
        return heartbeatOverrideTicks != null;
    }

    /** Null returns to the configured behaviour. Cleared on logout so it never outlives the test session. */
    public void overrideHeartbeat(Integer intervalTicks) {
        heartbeatOverrideTicks = intervalTicks;
    }

    /**
     * World captures yield to a pending window capture: both share one in-flight slot, and under a stream of automatic
     * world captures (hitches) the window capture at the buffer swap would otherwise never get it.
     */
    public void renderTickEnd(Minecraft minecraft) {
        if (hasPendingReasons(CaptureSource.WINDOW)) {
            return;
        }
        captureIfPending(minecraft, CaptureSource.WORLD);
    }

    /**
     * Called just before the window's back buffer is swapped, after every overlay that draws onto the default
     * framebuffer (for example Dear ImGui) has rendered.
     */
    public void beforeBufferSwap(Minecraft minecraft) {
        captureIfPending(minecraft, CaptureSource.WINDOW);
    }

    private void captureIfPending(Minecraft minecraft, CaptureSource source) {
        if (com.hoyin1600p.cma.benchmark.BenchmarkIsolation.measuring()) return;
        if (!CmaConfig.OBSERVATIONS_ENABLED.get() || !hasPendingReasons(source)) {
            return;
        }
        if (!captureInFlight.compareAndSet(false, true)) {
            return;
        }

        List<String> reasons = drainReasons(source);
        if (reasons.isEmpty()) {
            captureInFlight.set(false);
            return;
        }

        long captureStarted = System.nanoTime();
        try {
            long inspectionStarted = System.nanoTime();
            Inspection inspection = inspector.inspect(minecraft);
            Map<String, Object> crosshair = WorldInspector.crosshair(minecraft, false);
            InventorySnapshot inventory = InventoryService.inspect(minecraft);
            double inspectionMilliseconds = elapsedMilliseconds(inspectionStarted);

            long readbackStarted = System.nanoTime();
            int width;
            int height;
            NativeImage image = source == CaptureSource.WINDOW
                    ? WindowFramebufferReader.readBackBuffer(minecraft.getWindow())
                    : Screenshot.takeScreenshot(minecraft.getMainRenderTarget());
            width = image.getWidth();
            height = image.getHeight();
            double readbackMilliseconds = elapsedMilliseconds(readbackStarted);

            long frameId = nextFrameId.incrementAndGet();
            Instant capturedAt = Instant.now();
            CaptureDraft draft = new CaptureDraft(
                    frameId,
                    capturedAt,
                    captureStarted,
                    source,
                    reasons,
                    inspection,
                    crosshair,
                    inventory,
                    width,
                    height,
                    image,
                    inspectionMilliseconds,
                    readbackMilliseconds
            );
            try {
                writer.execute(() -> writeCapture(draft));
            } catch (RuntimeException exception) {
                image.close();
                throw exception;
            }
        } catch (RuntimeException exception) {
            captureInFlight.set(false);
            recordFailure("Framebuffer capture failed", exception);
        }
    }

    public synchronized boolean requestCapture(String reason) {
        return requestCapture(reason, CaptureSource.WORLD);
    }

    public synchronized boolean requestCapture(String reason, CaptureSource source) {
        return requestCaptureTicket(reason, source).isPresent();
    }

    public synchronized Optional<CaptureTicket> requestCaptureTicket(String reason, CaptureSource source) {
        if (!com.hoyin1600p.cma.benchmark.BenchmarkIsolation.allowsCapture(reason)) return Optional.empty();
        if (!CmaConfig.OBSERVATIONS_ENABLED.get()) {
            return Optional.empty();
        }
        String normalized = normalizeReason(reason);
        Set<String> pending = source == CaptureSource.WINDOW ? pendingWindowReasons : pendingReasons;
        Map<String, Set<Long>> ticketsByReason = source == CaptureSource.WINDOW ? pendingWindowTickets : pendingWorldTickets;
        boolean added = pending.add(normalized);
        long ticketId = nextRequestTicket.incrementAndGet();
        ticketsByReason.computeIfAbsent(normalized, ignored -> new java.util.LinkedHashSet<>()).add(ticketId);
        if (!added || captureInFlight.get()) {
            recordCoalescedRequest();
        }
        return Optional.of(new CaptureTicket(ticketId, source, normalized));
    }

    /**
     * Cancels a single pending capture ticket if it has not yet been drained for capture.
     * Other coalesced tickets (or newer generations) for the same reason are preserved.
     * Returns true if this call removed the reason from the pending queue.
     */
    public synchronized boolean cancelPending(CaptureTicket ticket) {
        if (ticket == null) {
            return false;
        }
        Set<String> pending = ticket.source() == CaptureSource.WINDOW ? pendingWindowReasons : pendingReasons;
        Map<String, Set<Long>> ticketsByReason = ticket.source() == CaptureSource.WINDOW ? pendingWindowTickets : pendingWorldTickets;
        Set<Long> tickets = ticketsByReason.get(ticket.normalizedReason());
        if (tickets == null || !tickets.remove(ticket.id())) {
            return false;
        }
        if (tickets.isEmpty()) {
            ticketsByReason.remove(ticket.normalizedReason());
            return pending.remove(ticket.normalizedReason());
        }
        return false;
    }

    public record CaptureTicket(long id, CaptureSource source, String normalizedReason) {
    }

    /** The form a capture reason takes in the pending queues and in completed frames. */
    public static String normalizeReason(String reason) {
        String normalized = reason == null || reason.isBlank() ? "requested" : reason.trim();
        return normalized.length() > 96 ? normalized.substring(0, 96) : normalized;
    }

    public synchronized boolean isPending(CaptureSource source, String normalizedReason) {
        return (source == CaptureSource.WINDOW ? pendingWindowReasons : pendingReasons).contains(normalizedReason);
    }

    /** The first frame newer than {@code afterFrameId} captured from {@code source} for {@code normalizedReason}. */
    public Optional<CompletedCapture> completedCaptureAfter(long afterFrameId, CaptureSource source, String normalizedReason) {
        return completedCaptureLog.firstAfter(afterFrameId, source, normalizedReason);
    }

    public synchronized void discardRoutineCaptures() {
        pendingReasons.removeIf(reason -> !reason.startsWith("benchmark:"));
        pendingWorldTickets.keySet().removeIf(reason -> !reason.startsWith("benchmark:"));
        pendingWindowReasons.removeIf(reason -> !reason.startsWith("benchmark:"));
        pendingWindowTickets.keySet().removeIf(reason -> !reason.startsWith("benchmark:"));
        scheduledCaptures.clear();
    }

    public synchronized boolean isCaptureIdle() {
        return !captureInFlight.get() && pendingReasons.isEmpty() && pendingWindowReasons.isEmpty();
    }

    public void actionCompleted(ControlResult result) {
        if (!CmaConfig.OBSERVE_AFTER_ACTIONS.get() || result == null
                || result.status() == ActionStatus.CANCELLED) {
            return;
        }
        String type = result.actionType();
        if (!shouldAutoCaptureAfter(type)) {
            return;
        }
        scheduleCapture(
                "action_completed:" + type,
                CmaConfig.OBSERVATION_POST_ACTION_DELAY_TICKS.get()
        );
    }

    public Map<String, Object> clickElement(long frameId, String elementId, int button, int modifiers) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) {
            throw new IllegalStateException("Element clicks must run on the Minecraft client thread");
        }

        Registry registry = latestRegistry;
        if (registry == null || frameId != latestCompletedFrameId || registry.frameId() != frameId) {
            throw new IllegalStateException("Stale observation frame. Latest completed frame is " + latestCompletedFrameId);
        }
        if (minecraft.screen == null || minecraft.screen != registry.screenIdentity()) {
            throw new IllegalStateException("The observed screen is no longer open");
        }

        Inspection current = inspector.inspect(minecraft);
        if (!current.fingerprint().equals(registry.fingerprint())) {
            requestCapture("stale_element_tree");
            throw new IllegalStateException("The widget tree changed after frame " + frameId + "; request a new observation");
        }
        ElementTarget target = current.targets().get(elementId);
        if (target == null) {
            throw new IllegalArgumentException("Unknown or non-actionable element ID: " + elementId);
        }
        ObservationSnapshot.WidgetInfo info = target.info();
        if (!info.visible() || !info.active()) {
            throw new IllegalStateException("Element is not currently visible and active: " + elementId);
        }

        double x = info.x() + info.width() / 2.0D;
        double y = info.y() + info.height() / 2.0D;
        Screen screen = minecraft.screen;
        boolean[] handled = dispatchClick(screen, target, x, y, button, modifiers);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("frameId", frameId);
        result.put("elementId", elementId);
        result.put("button", button);
        result.put("modifiers", modifiers);
        result.put("x", x);
        result.put("y", y);
        result.put("pressedHandled", handled[0]);
        result.put("releasedHandled", handled[1]);
        result.put("screen", screen.getClass().getName());
        return result;
    }

    public Map<String, Object> clickCurrentElement(String elementId, int button, int modifiers) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) {
            throw new IllegalStateException("Element clicks must run on the Minecraft client thread");
        }
        if (minecraft.screen == null) {
            throw new IllegalStateException("No Minecraft screen is open");
        }

        Inspection current = inspector.inspect(minecraft);
        ElementTarget target = current.targets().get(elementId);
        if (target == null) {
            requestCapture("current_element_missing");
            throw new IllegalArgumentException("Unknown or non-actionable element ID on the current screen: " + elementId);
        }
        ObservationSnapshot.WidgetInfo info = target.info();
        if (!info.visible() || !info.active()) {
            throw new IllegalStateException("Element is not currently visible and active: " + elementId);
        }

        double x = info.x() + info.width() / 2.0D;
        double y = info.y() + info.height() / 2.0D;
        Screen screen = minecraft.screen;
        boolean[] handled = dispatchClick(screen, target, x, y, button, modifiers);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("elementId", elementId);
        result.put("button", button);
        result.put("modifiers", modifiers);
        result.put("x", x);
        result.put("y", y);
        result.put("pressedHandled", handled[0]);
        result.put("releasedHandled", handled[1]);
        result.put("screen", screen.getClass().getName());
        result.put("liveFingerprint", current.fingerprint());
        return result;
    }

    /**
     * Clicks the first visible, active widget on the current screen whose text equals {@code text} (case ignored),
     * so a script names the button instead of hard-coding GUI coordinates that move with the GUI scale.
     *
     * @return the click result, or empty when no such widget is on the screen now
     */
    public Optional<Map<String, Object>> clickCurrentElementByText(String text, int button) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) {
            throw new IllegalStateException("Element clicks must run on the Minecraft client thread");
        }
        if (minecraft.screen == null) {
            return Optional.empty();
        }
        String wanted = text.trim();
        return inspector.inspect(minecraft).targets().values().stream()
                .filter(target -> target.info().visible() && target.info().active())
                .filter(target -> target.info().text() != null && target.info().text().trim().equalsIgnoreCase(wanted))
                .findFirst()
                .map(target -> clickCurrentElement(target.info().id(), button, 0));
    }

    private static boolean[] dispatchClick(
            Screen screen,
            ElementTarget target,
            double x,
            double y,
            int button,
            int modifiers
    ) {
        return SyntheticScreenModifiers.withModifiers(modifiers, () -> {
            boolean pressed = com.hoyin1600p.cma.control.ScreenInputDispatcher.click(screen, x, y, button, true);
            Screen current = Minecraft.getInstance().screen;
            boolean released = current != null
                    && com.hoyin1600p.cma.control.ScreenInputDispatcher.click(current, x, y, button, false);
            return new boolean[]{pressed, released};
        });
    }

    public long latestCompletedFrameId() {
        return latestCompletedFrameId;
    }

    public ObservationSnapshot latestSnapshot() {
        return latestSnapshot;
    }

    public Status status() {
        return status;
    }

    public Path outputDirectory() {
        return outputDirectory;
    }

    public void addCompletionListener(Consumer<ObservationSnapshot> listener) {
        if (listener != null) {
            completionListeners.add(listener);
        }
    }

    private void writeCapture(CaptureDraft draft) {
        long conversionStarted = System.nanoTime();
        try {
            int[] pixels;
            try (NativeImage image = draft.image()) {
                pixels = copyArgbPixels(image);
            }
            double conversionMilliseconds = elapsedMilliseconds(conversionStarted);
            String sceneHash = sceneSha256(pixels, draft.width(), draft.height());
            long encodeStarted = System.nanoTime();
            EncodedImage encoded = encodeJpeg(
                    pixels,
                    draft.width(),
                    draft.height(),
                    CmaConfig.OBSERVATION_MAX_WIDTH.get(),
                    CmaConfig.OBSERVATION_JPEG_QUALITY.get().floatValue()
            );
            double encodeMilliseconds = elapsedMilliseconds(encodeStarted);
            String imageHash = sha256(encoded.bytes());
            String basename = String.format(
                    Locale.ROOT,
                    "%012d-%s",
                    draft.frameId(),
                    HISTORY_TIME.format(draft.capturedAt())
            );

            Files.createDirectories(outputDirectory);
            int historyLimit = CmaConfig.OBSERVATION_HISTORY_LIMIT.get();
            boolean historyImageWritten = false;
            long imageWriteStarted = System.nanoTime();
            if (historyLimit > 0) {
                try {
                    Files.createDirectories(historyDirectory);
                    atomicWrite(historyDirectory.resolve(basename + ".jpg"), encoded.bytes());
                    historyImageWritten = true;
                } catch (IOException exception) {
                    LOGGER.warn("Unable to write CMA observation history image", exception);
                }
            }
            atomicWrite(outputDirectory.resolve("latest.jpg"), encoded.bytes());
            double imageWriteMilliseconds = elapsedMilliseconds(imageWriteStarted);

            CaptureMetrics metrics = new CaptureMetrics(
                    draft.inspectionMilliseconds(),
                    draft.readbackMilliseconds(),
                    conversionMilliseconds,
                    encodeMilliseconds,
                    imageWriteMilliseconds,
                    elapsedMilliseconds(draft.captureStartedNanos())
            );
            ImageInfo latestImage = new ImageInfo(
                    "latest.jpg",
                    imageHash,
                    sceneHash,
                    encoded.bytes().length,
                    encoded.width(),
                    encoded.height(),
                    "jpeg"
            );
            ObservationSnapshot latest = new ObservationSnapshot(
                    4,
                    draft.frameId(),
                    draft.capturedAt().toString(),
                    draft.captureStartedNanos(),
                    List.copyOf(draft.reasons()),
                    draft.inspection().viewport(),
                    draft.inspection().mouse(),
                    draft.inspection().screen(),
                    draft.inspection().player(),
                    draft.crosshair(),
                    draft.inventory(),
                    draft.inspection().widgets(),
                    latestImage,
                    metrics
            );

            if (historyLimit > 0 && historyImageWritten) {
                try {
                    ObservationSnapshot historical = latest.withImageFilename(basename + ".jpg");
                    atomicWrite(
                            historyDirectory.resolve(basename + ".json"),
                            GSON.toJson(historical).getBytes(StandardCharsets.UTF_8)
                    );
                } catch (IOException exception) {
                    LOGGER.warn("Unable to write CMA observation history manifest", exception);
                    try {
                        Files.deleteIfExists(historyDirectory.resolve(basename + ".jpg"));
                    } catch (IOException cleanupException) {
                        LOGGER.debug("Unable to remove orphaned CMA observation history image", cleanupException);
                    }
                }
            }
            atomicWrite(
                    outputDirectory.resolve("latest.json"),
                    GSON.toJson(latest).getBytes(StandardCharsets.UTF_8)
            );
            try {
                trimHistory(historyLimit);
            } catch (IOException exception) {
                LOGGER.warn("Unable to trim CMA observation history", exception);
            }

            double totalMilliseconds = elapsedMilliseconds(draft.captureStartedNanos());
            latestSnapshot = latest;
            latestRegistry = new Registry(
                    draft.frameId(),
                    draft.inspection().screenIdentity(),
                    draft.inspection().fingerprint()
            );
            recordSuccess(
                    draft.frameId(),
                    draft.capturedAt().toString(),
                    draft.reasons(),
                    totalMilliseconds,
                    encoded.bytes().length,
                    draft.inspection().widgets().size(),
                    outputDirectory.resolve("latest.json").toString(),
                    outputDirectory.resolve("latest.jpg").toString()
            );
            Path frameImage = historyImageWritten
                    ? historyDirectory.resolve(basename + ".jpg")
                    : outputDirectory.resolve("latest.jpg");
            completedCaptureLog.record(new CompletedCapture(draft.frameId(), draft.source(), List.copyOf(draft.reasons()), frameImage.toString()));
            latestCompletedFrameId = draft.frameId();
            notifyCompletion(latest);
        } catch (Exception exception) {
            recordFailure("Observation write failed", exception);
        } finally {
            captureInFlight.set(false);
        }
    }

    private void notifyCompletion(ObservationSnapshot snapshot) {
        for (Consumer<ObservationSnapshot> listener : completionListeners) {
            try {
                listener.accept(snapshot);
            } catch (RuntimeException exception) {
                LOGGER.warn("CMA observation completion listener failed", exception);
            }
        }
    }

    private synchronized List<String> drainReasons(CaptureSource source) {
        Set<String> pending = source == CaptureSource.WINDOW ? pendingWindowReasons : pendingReasons;
        Map<String, Set<Long>> ticketsByReason = source == CaptureSource.WINDOW ? pendingWindowTickets : pendingWorldTickets;
        List<String> reasons = new ArrayList<>(pending);
        pending.removeAll(reasons);
        for (String reason : reasons) {
            ticketsByReason.remove(reason);
        }
        return reasons;
    }

    private synchronized boolean hasPendingReasons(CaptureSource source) {
        return !(source == CaptureSource.WINDOW ? pendingWindowReasons : pendingReasons).isEmpty();
    }

    /** A finished capture; {@code imagePath} is the frame's own history image when history is kept, else latest.jpg. */
    public record CompletedCapture(long frameId, CaptureSource source, List<String> reasons, String imagePath) {
    }

    /** WORLD reads Minecraft's main render target; WINDOW reads the composited window back buffer before the swap. */
    public enum CaptureSource {
        WORLD,
        WINDOW;

        public static CaptureSource parse(String value) {
            if (value == null || value.isBlank() || value.equals("world")) {
                return WORLD;
            }
            if (value.equals("window")) {
                return WINDOW;
            }
            throw new IllegalArgumentException("Unknown capture source '" + value + "'; expected world or window");
        }
    }

    private synchronized void scheduleCapture(String reason, int delayTicks) {
        if (delayTicks <= 0) {
            requestCapture(reason);
            return;
        }
        scheduledCaptures.add(new ScheduledCapture(clientTicks + delayTicks, reason));
    }

    private synchronized void releaseScheduledCaptures() {
        while (!scheduledCaptures.isEmpty() && scheduledCaptures.peek().dueTick() <= clientTicks) {
            requestCapture(scheduledCaptures.remove().reason());
        }
    }

    private void trimHistory(int limit) throws IOException {
        if (!Files.isDirectory(historyDirectory)) {
            return;
        }
        List<Path> manifests;
        try (var files = Files.list(historyDirectory)) {
            manifests = files
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        }
        int removeCount = Math.max(0, manifests.size() - limit);
        for (int index = 0; index < removeCount; index++) {
            Path manifest = manifests.get(index);
            String filename = manifest.getFileName().toString();
            String basename = filename.substring(0, filename.length() - ".json".length());
            Files.deleteIfExists(manifest);
            Files.deleteIfExists(historyDirectory.resolve(basename + ".jpg"));
        }
        try (var files = Files.list(historyDirectory)) {
            for (Path image : files.filter(path -> path.getFileName().toString().endsWith(".jpg")).toList()) {
                String filename = image.getFileName().toString();
                String basename = filename.substring(0, filename.length() - ".jpg".length());
                if (!Files.exists(historyDirectory.resolve(basename + ".json"))) {
                    Files.deleteIfExists(image);
                }
            }
        }
    }

    private static EncodedImage encodeJpeg(int[] pixels, int width, int height, int maxWidth, float quality) throws IOException {
        BufferedImage source = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, width, height, pixels, 0, width);

        BufferedImage output = source;
        if (maxWidth > 0 && width > maxWidth) {
            int outputHeight = Math.max(1, (int) Math.round(height * (maxWidth / (double) width)));
            output = new BufferedImage(maxWidth, outputHeight, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = output.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                graphics.drawImage(source, 0, 0, maxWidth, outputHeight, null);
            } finally {
                graphics.dispose();
            }
        }

        ImageWriter imageWriter = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             MemoryCacheImageOutputStream imageOutput = new MemoryCacheImageOutputStream(bytes)) {
            imageWriter.setOutput(imageOutput);
            ImageWriteParam parameters = imageWriter.getDefaultWriteParam();
            if (parameters.canWriteCompressed()) {
                parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                parameters.setCompressionQuality(Math.max(0.1F, Math.min(1.0F, quality)));
            }
            imageWriter.write(null, new IIOImage(output, null, null), parameters);
            imageOutput.flush();
            return new EncodedImage(bytes.toByteArray(), output.getWidth(), output.getHeight());
        } finally {
            imageWriter.dispose();
        }
    }

    private static int[] copyArgbPixels(NativeImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgba = image.getPixelRGBA(x, y);
                pixels[x + y * width] = NativeImage.getA(rgba) << 24
                        | NativeImage.getR(rgba) << 16
                        | NativeImage.getG(rgba) << 8
                        | NativeImage.getB(rgba);
            }
        }
        return pixels;
    }

    private static String sceneSha256(int[] pixels, int width, int height) {
        int columns = 24;
        int rows = 14;
        byte[] sample = new byte[columns * rows * 3];
        int offset = 0;
        for (int row = 0; row < rows; row++) {
            int y = Math.min(height - 1, (int) Math.round(height * (0.15D + 0.70D * (row + 0.5D) / rows)));
            for (int column = 0; column < columns; column++) {
                int x = Math.min(width - 1, (int) Math.round(width * (0.15D + 0.70D * (column + 0.5D) / columns)));
                int argb = pixels[x + y * width];
                sample[offset++] = (byte) (((argb >>> 16) & 0xFF) >>> 3);
                sample[offset++] = (byte) (((argb >>> 8) & 0xFF) >>> 3);
                sample[offset++] = (byte) ((argb & 0xFF) >>> 3);
            }
        }
        return sha256(sample);
    }

    private static void atomicWrite(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp-" + Long.toUnsignedString(System.nanoTime()));
        try {
            Files.write(temporary, bytes);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private synchronized void recordFailure(String message, Throwable throwable) {
        LOGGER.warn(message, throwable);
        status = status.withFailure(message + ": " + throwable);
    }

    private synchronized void recordSuccess(
            long frameId,
            String capturedAt,
            List<String> reasons,
            double totalMilliseconds,
            long imageBytes,
            int widgetCount,
            String manifestPath,
            String imagePath
    ) {
        status = status.withSuccess(
                frameId,
                capturedAt,
                reasons,
                totalMilliseconds,
                imageBytes,
                widgetCount,
                manifestPath,
                imagePath
        );
    }

    private synchronized void recordCoalescedRequest() {
        status = status.withCoalescedRequest();
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder value = new StringBuilder(hash.length * 2);
            for (byte item : hash) {
                value.append(String.format(Locale.ROOT, "%02x", item));
            }
            return value.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static double elapsedMilliseconds(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000.0D;
    }

    private record CaptureDraft(
            long frameId,
            Instant capturedAt,
            long captureStartedNanos,
            CaptureSource source,
            List<String> reasons,
            Inspection inspection,
            Map<String, Object> crosshair,
            InventorySnapshot inventory,
            int width,
            int height,
            NativeImage image,
            double inspectionMilliseconds,
            double readbackMilliseconds
    ) {
    }

    private record EncodedImage(byte[] bytes, int width, int height) {
    }

    private record Registry(long frameId, Screen screenIdentity, String fingerprint) {
    }

    private record ScheduledCapture(long dueTick, String reason) {
    }

    public record Status(
            long completedCaptures,
            long failedCaptures,
            long coalescedRequests,
            long latestFrameId,
            String latestCapturedAt,
            List<String> latestReasons,
            double latestTotalMilliseconds,
            double averageTotalMilliseconds,
            long latestImageBytes,
            int latestWidgetCount,
            String latestManifestPath,
            String latestImagePath,
            String latestError
    ) {
        private static Status empty() {
            return new Status(0L, 0L, 0L, 0L, "", List.of(), 0.0D, 0.0D, 0L, 0, "", "", "");
        }

        private Status withSuccess(
                long frameId,
                String capturedAt,
                List<String> reasons,
                double totalMilliseconds,
                long imageBytes,
                int widgetCount,
                String manifestPath,
                String imagePath
        ) {
            long newCount = completedCaptures + 1L;
            double newAverage = ((averageTotalMilliseconds * completedCaptures) + totalMilliseconds) / newCount;
            return new Status(
                    newCount,
                    failedCaptures,
                    coalescedRequests,
                    frameId,
                    capturedAt,
                    List.copyOf(reasons),
                    totalMilliseconds,
                    newAverage,
                    imageBytes,
                    widgetCount,
                    manifestPath,
                    imagePath,
                    ""
            );
        }

        private Status withFailure(String error) {
            return new Status(
                    completedCaptures,
                    failedCaptures + 1L,
                    coalescedRequests,
                    latestFrameId,
                    latestCapturedAt,
                    latestReasons,
                    latestTotalMilliseconds,
                    averageTotalMilliseconds,
                    latestImageBytes,
                    latestWidgetCount,
                    latestManifestPath,
                    latestImagePath,
                    error
            );
        }

        private Status withCoalescedRequest() {
            return new Status(
                    completedCaptures,
                    failedCaptures,
                    coalescedRequests + 1L,
                    latestFrameId,
                    latestCapturedAt,
                    latestReasons,
                    latestTotalMilliseconds,
                    averageTotalMilliseconds,
                    latestImageBytes,
                    latestWidgetCount,
                    latestManifestPath,
                    latestImagePath,
                    latestError
            );
        }
    }
}

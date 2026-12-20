package com.hoyin1600p.cma.diagnostic;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.config.CmaConfig;
import com.hoyin1600p.cma.control.MinecraftActions;
import com.hoyin1600p.cma.observation.ObservationSnapshot;
import com.hoyin1600p.cma.runtime.CmaRuntimePaths;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.fml.ModList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.CompletableFuture;

public final class DiagnosticsService {
    private static final Logger LOGGER = LogManager.getLogger("cma/diagnostics");
    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(Instant.class, (JsonSerializer<Instant>)
                    (value, type, context) -> new JsonPrimitive(value.toString()))
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
            .withLocale(Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final Set<String> CONFIG_HINTS = Set.of(
            "cma", "oculus", "iris", "embeddium", "sodium", "distanthorizons", "distant_horizons", "options"
    );

    private final RenderStackAdapter renderStack = new RenderStackAdapter();
    private final InputTraceService inputTrace = new InputTraceService();
    private final DiagnosticLogBuffer logBuffer = new DiagnosticLogBuffer();
    private volatile Map<String, Object> latestOpenGl = Map.of("available", false);
    private volatile boolean openGlCaptureRequested = true;
    private volatile long openGlCaptureSequence;
    private long observedFrameId;
    private String previousImageHash = "";
    private String previousPose = "";
    private int suspiciousFrozenObservations;
    private long observedHitchCount;
    private long clientTicks;
    private long hitchWindowStarted;
    private int hitchesInWindow;
    private long lastAutomaticProfileTick = Long.MIN_VALUE / 2L;
    private final AtomicBoolean lifecycleInitialized = new AtomicBoolean();
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicBoolean sessionWriteInFlight = new AtomicBoolean();
    private int currentSessionRank;
    private final ExecutorService lifecycleWriter = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "CMA lifecycle writer");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService bundleWriter = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "CMA diagnostic bundle writer");
        thread.setDaemon(true);
        return thread;
    });
    private Path sessionFile;

    public void initialize(Minecraft minecraft) {
        if (!lifecycleInitialized.compareAndSet(false, true)) {
            return;
        }
        Path gameDirectory = minecraft.gameDirectory.toPath().toAbsolutePath().normalize();
        sessionFile = CmaRuntimePaths.forGameDirectory(gameDirectory).resolve("session.json");
        logBuffer.install();
        writeSessionState("RUNNING", minecraft);
        Runtime.getRuntime().addShutdownHook(new Thread(
                () -> {
                    lifecycleWriter.shutdown();
                    writeSessionState("STOPPED", null);
                },
                "CMA session marker"
        ));
    }

    public void onClientStopping(Minecraft minecraft) {
        if (!stopping.compareAndSet(false, true)) {
            return;
        }
        lifecycleWriter.shutdown();
        writeSessionState("STOPPING", minecraft);
    }

    public RenderStackAdapter renderStack() {
        return renderStack;
    }

    public InputTraceService inputTrace() {
        return inputTrace;
    }

    public void clientTick(Minecraft minecraft) {
        if (com.hoyin1600p.cma.benchmark.BenchmarkIsolation.owned()) {
            observedHitchCount = CodexMinecraftAugment.frameMonitor().hitchState().hitchCount();
            hitchesInWindow = 0;
            openGlCaptureRequested = false;
            return;
        }
        clientTicks++;
        if (clientTicks % 100L == 0L) {
            queueSessionState("RUNNING", minecraft);
        }
        var frame = CodexMinecraftAugment.frameMonitor().hitchState();
        if (frame.hitchCount() > observedHitchCount) {
            observedHitchCount = frame.hitchCount();
            recordHitchForAutomaticProfile();
            LOGGER.debug("CMA hitch marker: {} ms at {}", frame.lastHitchMilliseconds(), frame.lastHitchAt());
            if (CmaConfig.DIAGNOSTICS_CAPTURE_ON_HITCH.get()) {
                CodexMinecraftAugment.observations().requestCapture("hitch_" + Math.round(frame.lastHitchMilliseconds()) + "ms");
                requestOpenGlCapture();
            }
        }

        ObservationSnapshot observation = CodexMinecraftAugment.observations().latestSnapshot();
        if (observation == null || observation.frameId() == observedFrameId) {
            return;
        }
        observedFrameId = observation.frameId();
        String pose = poseFingerprint(observation.player());
        String hash = observation.image() == null
                ? ""
                : observation.image().sceneSha256() == null || observation.image().sceneSha256().isBlank()
                        ? observation.image().sha256()
                        : observation.image().sceneSha256();
        if (!pose.equals(previousPose) && !hash.isBlank() && hash.equals(previousImageHash)) {
            suspiciousFrozenObservations++;
            LOGGER.warn("CMA possible frozen frame: image hash remained unchanged while player view changed (frame {})",
                    observation.frameId());
        } else if (!hash.equals(previousImageHash)) {
            suspiciousFrozenObservations = 0;
        }
        previousPose = pose;
        previousImageHash = hash;
    }

    private void recordHitchForAutomaticProfile() {
        if (clientTicks - hitchWindowStarted > 200L) {
            hitchWindowStarted = clientTicks;
            hitchesInWindow = 0;
        }
        hitchesInWindow++;
        if (!CmaConfig.SPARK_AUTO_PROFILE_ON_HITCHES.get()
                || hitchesInWindow < CmaConfig.SPARK_AUTO_PROFILE_HITCH_COUNT.get()
                || clientTicks - lastAutomaticProfileTick < CmaConfig.SPARK_AUTO_PROFILE_COOLDOWN_TICKS.get()
                || CodexMinecraftAugment.sparkMonitor().session().map(session -> session.running()).orElse(false)) {
            return;
        }
        lastAutomaticProfileTick = clientTicks;
        hitchesInWindow = 0;
        String name = "auto-hitch-" + clientTicks;
        CodexMinecraftAugment.control().submit(
                "automatic-hitch-diagnostics",
                MinecraftActions.profileTimed(name, CmaConfig.SPARK_AUTO_PROFILE_DURATION_TICKS.get())
        );
        LOGGER.warn("CMA queued automatic Spark profile {} after repeated hitches", name);
    }

    public void renderTickEnd() {
        if (com.hoyin1600p.cma.benchmark.BenchmarkIsolation.owned()) return;
        if (!openGlCaptureRequested) {
            return;
        }
        openGlCaptureRequested = false;
        try {
            int[] viewport = new int[4];
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("available", true);
            state.put("capturedAt", Instant.now().toString());
            state.put("vendor", safeGlString(GL11.GL_VENDOR));
            state.put("renderer", safeGlString(GL11.GL_RENDERER));
            state.put("version", safeGlString(GL11.GL_VERSION));
            state.put("glslVersion", safeGlString(GL20.GL_SHADING_LANGUAGE_VERSION));
            state.put("drawFramebuffer", GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
            state.put("readFramebuffer", GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING));
            state.put("program", GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM));
            state.put("activeTexture", GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE));
            state.put("drawBuffer", GL11.glGetInteger(GL11.GL_DRAW_BUFFER));
            state.put("readBuffer", GL11.glGetInteger(GL11.GL_READ_BUFFER));
            state.put("viewport", List.of(viewport[0], viewport[1], viewport[2], viewport[3]));
            state.put("blend", GL11.glIsEnabled(GL11.GL_BLEND));
            state.put("depthTest", GL11.glIsEnabled(GL11.GL_DEPTH_TEST));
            state.put("cullFace", GL11.glIsEnabled(GL11.GL_CULL_FACE));
            state.put("scissorTest", GL11.glIsEnabled(GL11.GL_SCISSOR_TEST));
            state.put("depthWrite", GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK));
            latestOpenGl = Map.copyOf(state);
        } catch (RuntimeException | LinkageError exception) {
            latestOpenGl = Map.of("available", false, "error", exception.toString());
        } finally {
            openGlCaptureSequence++;
        }
    }

    public void requestOpenGlCapture() {
        openGlCaptureRequested = true;
    }

    public long openGlCaptureSequence() {
        return openGlCaptureSequence;
    }

    public Map<String, Object> snapshot(Minecraft minecraft) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("capturedAt", Instant.now().toString());
        result.put("frame", CodexMinecraftAugment.frameMonitor().snapshot());
        result.put("recentFrameTimesMs", CodexMinecraftAugment.frameMonitor().recentFrameTimes(240));
        result.put("jvm", jvmSnapshot());
        result.put("client", clientSnapshot(minecraft));
        result.put("renderStack", renderStack.status());
        result.put("openGl", latestOpenGl);
        result.put("possibleFrozenObservations", suspiciousFrozenObservations);
        result.put("inputTraceEnabled", inputTrace.isEnabled());
        result.put("recentInput", inputTrace.recent(64));
        result.put("recentRelevantLogs", logBuffer.recent(200));
        CodexMinecraftAugment.sparkMonitor().lastReport().ifPresent(report -> result.put("spark", report));
        return result;
    }

    public CompletableFuture<Path> writeBundleAsync(Minecraft minecraft, String requestedName) {
        Path gameDirectory = minecraft.gameDirectory.toPath().toAbsolutePath().normalize();
        Map<String, Object> capturedSnapshot = snapshot(minecraft);
        return CompletableFuture.supplyAsync(() -> {
            try {
                return writeBundle(gameDirectory, requestedName, capturedSnapshot);
            } catch (IOException exception) {
                throw new java.io.UncheckedIOException(exception);
            }
        }, bundleWriter);
    }

    private Path writeBundle(Path gameDirectory, String requestedName, Map<String, Object> capturedSnapshot)
            throws IOException {
        String name = safeName(requestedName);
        Path root = CmaRuntimePaths.forGameDirectory(gameDirectory).resolve("diagnostics")
                .resolve(FILE_TIME.format(Instant.now()) + "-" + name).normalize();
        Files.createDirectories(root);
        writeJson(root.resolve("diagnostics.json"), capturedSnapshot);
        writeJson(root.resolve("mods.json"), modInventory(gameDirectory));
        writeJson(root.resolve("thread-dump.json"), threadDump());
        copyLatestObservation(root);
        copySelectedConfigs(gameDirectory, root.resolve("config"));
        writeLogTail(gameDirectory.resolve("logs/latest.log"), root.resolve("latest-log-tail.txt"),
                CmaConfig.DIAGNOSTICS_LOG_TAIL_LINES.get());
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", 1);
        manifest.put("createdAt", Instant.now().toString());
        manifest.put("name", name);
        manifest.put("directory", root.toString());
        manifest.put("files", listBundleFiles(root));
        writeJson(root.resolve("manifest.json"), manifest);
        return root;
    }

    public void marker(String message) {
        String bounded = message == null ? "" : message.substring(0, Math.min(message.length(), 512));
        LOGGER.info("CMA DIAGNOSTIC MARKER: {}", bounded);
    }

    private void queueSessionState(String state, Minecraft minecraft) {
        if (stopping.get()) {
            return;
        }
        String dimension = minecraft != null && minecraft.level != null
                ? minecraft.level.dimension().location().toString()
                : "";
        long ticks = clientTicks;
        if (!sessionWriteInFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            lifecycleWriter.execute(() -> {
                try {
                    if (!stopping.get()) {
                        writeSessionState(state, dimension, ticks);
                    }
                } finally {
                    sessionWriteInFlight.set(false);
                }
            });
        } catch (RejectedExecutionException ignored) {
            sessionWriteInFlight.set(false);
        }
    }

    private void writeSessionState(String state, Minecraft minecraft) {
        writeSessionState(
                state,
                minecraft != null && minecraft.level != null
                        ? minecraft.level.dimension().location().toString()
                        : "",
                clientTicks
        );
    }

    private synchronized void writeSessionState(String state, String dimension, long ticks) {
        if (sessionFile == null) {
            return;
        }
        int rank = sessionStateRank(state);
        if (rank < currentSessionRank) {
            return;
        }
        currentSessionRank = rank;
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("schemaVersion", 1);
        value.put("state", state);
        value.put("updatedAt", Instant.now().toString());
        value.put("clientTicks", ticks);
        if (!dimension.isBlank()) {
            value.put("dimension", dimension);
        }
        try {
            writeJson(sessionFile, value);
        } catch (Exception exception) {
            LOGGER.debug("Unable to write CMA session state", exception);
        }
    }

    private static int sessionStateRank(String state) {
        if ("STOPPED".equals(state)) {
            return 2;
        }
        if ("STOPPING".equals(state)) {
            return 1;
        }
        return 0;
    }

    public Map<String, Object> modInventory(Path gameDirectory) throws IOException {
        List<Map<String, Object>> loaded = new ArrayList<>();
        ModList.get().getMods().stream()
                .sorted(Comparator.comparing(info -> info.getModId().toLowerCase(Locale.ROOT)))
                .forEach(info -> loaded.add(Map.of(
                        "modId", info.getModId(),
                        "displayName", info.getDisplayName(),
                        "version", info.getVersion().toString()
                )));

        List<Map<String, Object>> jars = new ArrayList<>();
        Path mods = gameDirectory.resolve("mods");
        if (Files.isDirectory(mods)) {
            try (var paths = Files.list(mods)) {
                for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                    String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!lower.endsWith(".jar") && !lower.endsWith(".jar.disabled")) {
                        continue;
                    }
                    Map<String, Object> jar = new LinkedHashMap<>();
                    jar.put("filename", path.getFileName().toString());
                    jar.put("bytes", Files.size(path));
                    jar.put("modifiedAt", Files.getLastModifiedTime(path).toInstant().toString());
                    jar.put("sha256", sha256(path));
                    jars.add(jar);
                }
            }
        }
        return Map.of("loadedMods", loaded, "modFiles", jars);
    }

    public List<Map<String, Object>> threadDump() {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        ThreadInfo[] infos = threads.dumpAllThreads(true, true);
        List<Map<String, Object>> result = new ArrayList<>(infos.length);
        for (ThreadInfo info : infos) {
            if (info == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", info.getThreadId());
            item.put("name", info.getThreadName());
            item.put("state", info.getThreadState().name());
            item.put("blockedCount", info.getBlockedCount());
            item.put("waitedCount", info.getWaitedCount());
            item.put("lock", info.getLockName() == null ? "" : info.getLockName());
            if (threads.isThreadCpuTimeSupported() && threads.isThreadCpuTimeEnabled()) {
                item.put("cpuNanos", Math.max(0L, threads.getThreadCpuTime(info.getThreadId())));
            }
            List<String> stack = new ArrayList<>();
            for (StackTraceElement element : info.getStackTrace()) {
                stack.add(element.toString());
            }
            item.put("stack", stack);
            result.add(item);
        }
        return result;
    }

    private static Map<String, Object> jvmSnapshot() {
        Runtime runtime = Runtime.getRuntime();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("javaVersion", System.getProperty("java.version"));
        result.put("javaVendor", System.getProperty("java.vendor"));
        result.put("vmName", System.getProperty("java.vm.name"));
        result.put("uptimeMilliseconds", ManagementFactory.getRuntimeMXBean().getUptime());
        result.put("availableProcessors", runtime.availableProcessors());
        result.put("memoryUsedBytes", runtime.totalMemory() - runtime.freeMemory());
        result.put("memoryCommittedBytes", runtime.totalMemory());
        result.put("memoryMaxBytes", runtime.maxMemory());
        List<Map<String, Object>> collectors = new ArrayList<>();
        for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            collectors.add(Map.of(
                    "name", collector.getName(),
                    "collections", collector.getCollectionCount(),
                    "collectionTimeMilliseconds", collector.getCollectionTime()
            ));
        }
        result.put("garbageCollectors", collectors);
        List<Map<String, Object>> pools = new ArrayList<>();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("name", pool.getName());
            value.put("type", pool.getType().name());
            if (pool.getUsage() != null) {
                value.put("usedBytes", pool.getUsage().getUsed());
                value.put("committedBytes", pool.getUsage().getCommitted());
                value.put("maxBytes", pool.getUsage().getMax());
            }
            pools.add(value);
        }
        result.put("memoryPools", pools);
        return result;
    }

    private static Map<String, Object> clientSnapshot(Minecraft minecraft) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowWidth", minecraft.getWindow().getScreenWidth());
        result.put("windowHeight", minecraft.getWindow().getScreenHeight());
        result.put("framebufferWidth", minecraft.getWindow().getWidth());
        result.put("framebufferHeight", minecraft.getWindow().getHeight());
        result.put("fullscreen", minecraft.getWindow().isFullscreen());
        result.put("screen", minecraft.screen == null ? "none" : minecraft.screen.getClass().getName());
        result.put("renderDistance", minecraft.options.renderDistance);
        result.put("guiScale", minecraft.options.guiScale);
        result.put("publicOptions", publicOptions(minecraft));
        result.put("selectedResourcePacks", minecraft.getResourcePackRepository().getSelectedIds());

        ClientLevel level = minecraft.level;
        if (level != null) {
            result.put("dimension", level.dimension().location().toString());
            result.put("loadedChunks", level.getChunkSource().getLoadedChunksCount());
            result.put("renderedChunks", minecraft.levelRenderer.countRenderedChunks());
            int entityCount = 0;
            for (Entity ignored : level.entitiesForRendering()) {
                entityCount++;
            }
            result.put("entitiesForRendering", entityCount);
        }
        LocalPlayer player = minecraft.player;
        if (player != null) {
            result.put("player", Map.of(
                    "x", player.getX(), "y", player.getY(), "z", player.getZ(),
                    "yaw", player.getYRot(), "pitch", player.getXRot(),
                    "gameMode", minecraft.gameMode == null ? "unknown" : minecraft.gameMode.getPlayerMode().getName()
            ));
        }
        return result;
    }

    private static Map<String, Object> publicOptions(Minecraft minecraft) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Field field : minecraft.options.getClass().getFields()) {
            if (!Modifier.isPublic(field.getModifiers()) || Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            Class<?> type = field.getType();
            if (!(type.isPrimitive() || type.isEnum() || type == String.class || Number.class.isAssignableFrom(type))) {
                continue;
            }
            try {
                Object value = field.get(minecraft.options);
                result.put(field.getName(), value == null ? "" : String.valueOf(value));
            } catch (IllegalAccessException ignored) {
                // Public option fields should be readable; skip transformed fields that are not.
            }
        }
        return result;
    }

    private static String poseFingerprint(ObservationSnapshot.PlayerInfo player) {
        if (player == null || !player.present()) {
            return "none";
        }
        return String.format(Locale.ROOT, "%s:%.3f:%.3f:%.3f:%.2f:%.2f",
                player.dimension(), player.x(), player.y(), player.z(), player.yaw(), player.pitch());
    }

    private static String safeGlString(int name) {
        String value = GL11.glGetString(name);
        return value == null ? "" : value;
    }

    private static String safeName(String value) {
        String name = value == null || value.isBlank() ? "diagnostic" : value.trim();
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        return name.substring(0, Math.min(name.length(), 80));
    }

    private static void writeJson(Path path, Object value) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, GSON.toJson(value), StandardCharsets.UTF_8);
    }

    private static void copyLatestObservation(Path root) throws IOException {
        Path observations = CodexMinecraftAugment.observations().outputDirectory();
        Path manifestPath = observations.resolve("latest.json");
        Path imagePath = observations.resolve("latest.jpg");
        if (!Files.isRegularFile(manifestPath) || !Files.isRegularFile(imagePath)) {
            return;
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            byte[] manifest = Files.readAllBytes(manifestPath);
            JsonObject snapshot = JsonParser.parseString(new String(manifest, StandardCharsets.UTF_8)).getAsJsonObject();
            byte[] image = Files.readAllBytes(imagePath);
            JsonObject imageMetadata = snapshot.has("image") && snapshot.get("image").isJsonObject()
                    ? snapshot.getAsJsonObject("image") : null;
            String expectedHash = imageMetadata != null && imageMetadata.has("sha256")
                    && !imageMetadata.get("sha256").isJsonNull()
                    ? imageMetadata.get("sha256").getAsString() : "";
            if (!expectedHash.isBlank() && expectedHash.equalsIgnoreCase(sha256(image))) {
                Files.write(root.resolve("latest.json"), manifest);
                Files.write(root.resolve("latest.jpg"), image);
                return;
            }
        }
        throw new IOException("Unable to copy a correlated CMA observation after three attempts");
    }

    private static void copySelectedConfigs(Path gameDirectory, Path destination) throws IOException {
        Files.createDirectories(destination);
        Path config = gameDirectory.resolve("config");
        if (Files.isDirectory(config)) {
            Path cmaGenerated = config.resolve("cma").toAbsolutePath().normalize();
            Set<String> excludedCmaDirectories = Set.of(
                    "audit", "diagnostics", "observations", "plans", "runtime"
            );
            Files.walkFileTree(config, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs) {
                    Path normalized = directory.toAbsolutePath().normalize();
                    if (normalized.startsWith(cmaGenerated) && normalized.getNameCount() > cmaGenerated.getNameCount()) {
                        String generatedDirectory = cmaGenerated.relativize(normalized).getName(0).toString()
                                .toLowerCase(Locale.ROOT);
                        if (excludedCmaDirectories.contains(generatedDirectory)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Path relative = config.relativize(file);
                    String lower = relative.toString().toLowerCase(Locale.ROOT);
                    boolean selected = CONFIG_HINTS.stream().anyMatch(lower::contains);
                    if (selected && !isSensitiveConfigPath(lower)
                            && attrs.size() <= CmaConfig.DIAGNOSTICS_MAX_CONFIG_BYTES.get()) {
                        Path target = destination.resolve(relative).normalize();
                        if (target.startsWith(destination)) {
                            Files.createDirectories(target.getParent());
                            Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        Path options = gameDirectory.resolve("options.txt");
        if (Files.isRegularFile(options)) {
            Files.copy(options, destination.resolve("options.txt"), StandardCopyOption.REPLACE_EXISTING);
        }
        Path shaderpacks = gameDirectory.resolve("shaderpacks");
        if (Files.isDirectory(shaderpacks)) {
            Path shaderDestination = destination.resolve("shaderpacks");
            Files.createDirectories(shaderDestination);
            try (var paths = Files.list(shaderpacks)) {
                for (Path file : paths.filter(Files::isRegularFile).toList()) {
                    String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if ((lower.endsWith(".txt") || lower.endsWith(".properties"))
                            && Files.size(file) <= CmaConfig.DIAGNOSTICS_MAX_CONFIG_BYTES.get()) {
                        Files.copy(file, shaderDestination.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
    }

    private static boolean isSensitiveConfigPath(String lowerPath) {
        return lowerPath.contains("token")
                || lowerPath.contains("password")
                || lowerPath.contains("secret")
                || lowerPath.contains("credential");
    }

    private static void writeLogTail(Path source, Path destination, int lineLimit) throws IOException {
        if (!Files.isRegularFile(source)) {
            return;
        }
        Files.writeString(destination, BoundedLogTail.read(source, lineLimit), StandardCharsets.UTF_8);
    }

    private static List<Map<String, Object>> listBundleFiles(Path root) throws IOException {
        List<Map<String, Object>> result = new ArrayList<>();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                result.add(Map.of(
                        "path", root.relativize(path).toString().replace('\\', '/'),
                        "bytes", Files.size(path),
                        "sha256", sha256(path)
                ));
            }
        }
        return result;
    }

    private static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().withUpperCase().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().withUpperCase().formatHex(digest.digest(bytes));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}

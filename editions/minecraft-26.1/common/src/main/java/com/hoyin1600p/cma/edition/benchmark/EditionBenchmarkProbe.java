package com.hoyin1600p.cma.edition.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkIsolation;
import com.hoyin1600p.cma.benchmark.BenchmarkResult;
import com.hoyin1600p.cma.edition.EditionPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Edition-shared environment and one-second context probes mirroring root {@code BenchmarkProbe}.
 * All loader- and version-sensitive accesses route through {@link BenchmarkCompat} or safe reflection.
 */
final class EditionBenchmarkProbe {
    private static final long MAX_FINGERPRINT_FILE_BYTES = 67_108_864L;
    private static final int MAX_FINGERPRINT_FILES = 1024;
    private static final int GL_GPU_MEMORY_INFO_TOTAL_AVAILABLE_MEM_NVX = 0x9048;
    private static final int GL_GPU_MEMORY_INFO_CURRENT_AVAILABLE_MEM_NVX = 0x9049;

    private static volatile List<Field> blockEntityCollections;
    private static volatile Field particleCollectionsField;
    private static volatile com.sun.management.ThreadMXBean threadBean;
    private static volatile Method threadIdMethod;
    private static volatile boolean threadIdResolved;
    private static volatile com.sun.management.OperatingSystemMXBean osBean;
    private static long lastGpuTotalMemoryKiB;
    private static long lastGpuAvailableMemoryKiB;
    private static boolean gpuMemorySampled;

    private EditionBenchmarkProbe() {
    }

    static BenchmarkResult.ContextSnapshot context(
            Minecraft minecraft, long tick, String segment, String phase,
            String factoryState, double speed, AllocationState allocation
    ) {
        Runtime runtime = Runtime.getRuntime();
        BenchmarkResult.ContextSnapshot sample = new BenchmarkResult.ContextSnapshot();
        sample.tick = tick;
        sample.maxHeapBytes = runtime.maxMemory();
        sample.committedHeapBytes = runtime.totalMemory();
        sample.usedHeapBytes = runtime.totalMemory() - runtime.freeMemory();
        sample.segment = safe(segment, "unknown");
        sample.phase = safe(phase, "flight");
        sample.factoryState = safe(factoryState, "unspecified");
        sample.speedBlocksPerSecond = speed;
        sample.clientThreadAllocatedBytes = currentThreadAllocatedBytes();
        if (allocation != null) {
            sample.clientAllocationMiBPerSecond = allocation.rate(sample.clientThreadAllocatedBytes, System.nanoTime());
        }

        ClientLevel level = minecraft.level;
        sample.loadedChunks = BenchmarkCompat.loadedChunkCount(minecraft);
        sample.renderedChunks = renderedChunkCount(minecraft);
        if (level != null) {
            sample.dimension = BenchmarkCompat.dimensionId(minecraft);
            for (Entity entity : level.entitiesForRendering()) {
                sample.entityCount++;
                String name = entity.getClass().getName().toLowerCase(Locale.ROOT);
                if (name.contains("create") || name.contains("contraption")) {
                    sample.createEntityCount++;
                }
                if (name.contains("contraption")) {
                    sample.createContraptions++;
                }
                if (name.contains("train") || name.contains("carriage")) {
                    sample.createTrains++;
                }
            }
            if (minecraft.player != null) {
                BlockPos position = minecraft.player.blockPosition();
                sample.biome = biomeId(level, position);
            }
            for (BlockEntity entity : blockEntities(level)) {
                sample.blockEntityCount++;
                String name = entity.getClass().getName().toLowerCase(Locale.ROOT);
                if (name.contains("create")) {
                    sample.createBlockEntityCount++;
                }
                if (name.contains("kinetic")) {
                    sample.createKineticBlockEntities++;
                }
                if (name.contains("belt")) {
                    sample.createBelts++;
                }
                if (name.contains("fluid") || name.contains("pipe") || name.contains("pump")) {
                    sample.createFluidHandlers++;
                }
                if (name.contains("contraption")) {
                    sample.createContraptions++;
                }
                if (name.contains("train") || name.contains("station") || name.contains("track")) {
                    sample.createTrains++;
                }
            }
        }
        sample.particleCount = particleCount(minecraft);
        sample.meshQueueDepth = BenchmarkCompat.pendingMeshCount(minecraft);
        sample.uploadQueueDepth = -1;
        sample.freeChunkBuffers = -1;

        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server != null) {
            double mspt = serverAverageTickMs(server);
            if (mspt >= 0.0D && Double.isFinite(mspt)) {
                sample.integratedServerMspt = mspt;
                sample.integratedServerTps = mspt <= 0.0D ? 20.0D : Math.min(20.0D, 1000.0D / mspt);
            }
        }
        OsLoad load = OsLoadSampler.latest();
        if (load != null) {
            sample.processCpuLoad = load.processCpuLoad();
            sample.systemCpuLoad = load.systemCpuLoad();
            sample.processCpuTimeNanos = load.processCpuTimeNanos();
            sample.committedVirtualMemoryBytes = load.committedVirtualMemoryBytes();
        }
        gpuMemory(minecraft, sample);
        if (minecraft.player != null) {
            sample.x = minecraft.player.getX();
            sample.y = minecraft.player.getY();
            sample.z = minecraft.player.getZ();
            sample.yaw = minecraft.player.getYRot();
            sample.pitch = minecraft.player.getXRot();
        }
        return sample;
    }

    static Map<String, Object> metadata(
            Minecraft minecraft, EditionPlatform platform, String profile, String snapshotId
    ) {
        Runtime runtime = Runtime.getRuntime();
        Map<String, Object> out = new LinkedHashMap<>();
        String loader = platform == null ? "unknown" : safe(platform.loader(), "unknown");
        String loaderVersion = platform == null ? "" : BenchmarkCompat.modVersion(platform, loader);
        if (loaderVersion.isBlank() && platform != null && "neoforge".equals(loader)) {
            loaderVersion = BenchmarkCompat.modVersion(platform, "fml");
        }
        out.put("profileName", profile);
        out.put("minecraftVersion", BenchmarkCompat.minecraftVersion());
        out.put("loader", loader);
        out.put("loaderVersion", loaderVersion.isBlank() ? "unknown" : loaderVersion);
        if ("forge".equals(loader)) {
            out.put("forgeVersion", loaderVersion.isBlank() ? "unknown" : loaderVersion);
        }
        out.put("javaVersion", System.getProperty("java.version"));
        out.put("javaVendor", System.getProperty("java.vendor"));
        out.put("javaRuntimeName", System.getProperty("java.runtime.name"));
        out.put("jvmArgs", ManagementFactory.getRuntimeMXBean().getInputArguments());
        out.put("osName", System.getProperty("os.name"));
        out.put("osVersion", System.getProperty("os.version"));
        out.put("osArch", System.getProperty("os.arch"));
        out.put("availableProcessors", runtime.availableProcessors());
        out.put("maxHeapBytes", runtime.maxMemory());
        out.put("renderDistance", BenchmarkCompat.renderDistance(minecraft));
        out.put("framerateLimit", BenchmarkCompat.framerateLimit(minecraft));
        out.put("vsync", BenchmarkCompat.vsyncEnabled(minecraft));
        out.put("fullscreen", readOptionValue(minecraft, "fullscreen", false));
        out.put("guiScale", readOptionValue(minecraft, "guiScale", 0));
        out.put("windowActive", BenchmarkCompat.isWindowFocused(minecraft));
        Map<String, Object> window = new LinkedHashMap<>();
        if (minecraft.getWindow() != null) {
            window.put("width", minecraft.getWindow().getWidth());
            window.put("height", minecraft.getWindow().getHeight());
            window.put("guiScaledWidth", minecraft.getWindow().getGuiScaledWidth());
            window.put("guiScaledHeight", minecraft.getWindow().getGuiScaledHeight());
        }
        out.put("window", window);
        boolean glAvailable = BenchmarkCompat.hasOpenGlContext(minecraft);
        out.put("opengl", opengl(glAvailable));
        out.put("renderStack", BenchmarkCompat.renderStackStatus(minecraft));
        out.put("serverType", minecraft.hasSingleplayerServer() ? "integrated" : "remote");
        out.put("worldSnapshotId", snapshotId == null || snapshotId.isBlank() ? "unspecified" : snapshotId);
        out.put("world", worldIdentity(minecraft));
        out.put("resourcePacks", new ArrayList<>(minecraft.getResourcePackRepository().getSelectedIds()));
        out.put("activeMods", activeMods(platform));
        out.put("hostMetricAvailability", Map.of(
                "processCpu", operatingSystemBean() != null,
                "processMemory", operatingSystemBean() != null,
                "diskThroughput", false,
                "gpuUtilization", false,
                "vram", glAvailable && gpuMemorySupported(),
                "networkPackets", false,
                "networkBytes", false
        ));
        return out;
    }

    static Map<String, Object> capabilities(Minecraft minecraft, EditionPlatform platform) {
        boolean glAvailable = BenchmarkCompat.hasOpenGlContext(minecraft);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("integratedServerMspt", minecraft.getSingleplayerServer() != null);
        out.put("clientTickTime", false);
        out.put("gpuTimerQuery", glAvailable && gpuTimerSupported());
        out.put("chunkPacketProcessing", false);
        out.put("chunkMeshQueue", BenchmarkCompat.pendingMeshCount(minecraft) >= 0);
        out.put("chunkUploadQueue", false);
        out.put("chunkRenderReady", false);
        out.put("networkPacketRate", false);
        out.put("optionalHookEvidence",
                "Consult each trial instrumentation.availability; unobserved hooks are not measured zeroes");
        out.put("networkByteRate", false);
        out.put("processCpuMemory", operatingSystemBean() != null);
        out.put("diskThroughput", false);
        out.put("gpuUtilization", false);
        out.put("vram", glAvailable && gpuMemorySupported());
        out.put("createCounters", platform != null && BenchmarkCompat.isModLoaded(platform, "create"));
        out.put("createFlywheelInstanceCount", false);
        out.put("serverChunkDiskReadTiming", false);
        out.put("serverTerrainGenerationTiming", false);
        return out;
    }

    static Map<String, Object> fileFingerprints(Path gameDirectory) {
        return Map.of(
                "modJarFingerprints", fingerprintJars(gameDirectory.resolve("mods")),
                "configFingerprints", fingerprintConfigs(gameDirectory)
        );
    }

    private static Map<String, String> activeMods(EditionPlatform platform) {
        Map<String, String> mods = new TreeMap<>();
        if (platform == null) {
            return mods;
        }
        List<Map<String, Object>> loaded = BenchmarkCompat.loadedMods(platform);
        if (loaded != null) {
            for (Map<String, Object> entry : loaded) {
                Object id = entry.get("modId");
                Object version = entry.get("version");
                if (id != null) {
                    mods.put(String.valueOf(id), version == null ? "" : String.valueOf(version));
                }
            }
        }
        return mods;
    }

    private static int renderedChunkCount(Minecraft minecraft) {
        if (minecraft.levelRenderer == null) {
            return 0;
        }
        for (String methodName : List.of("countRenderedSections", "countRenderedChunks")) {
            try {
                Method method = minecraft.levelRenderer.getClass().getMethod(methodName);
                Object result = method.invoke(minecraft.levelRenderer);
                if (result instanceof Number number) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Try fallback name.
            }
        }
        return 0;
    }

    private static String biomeId(ClientLevel level, BlockPos position) {
        try {
            Object holder = level.getBiome(position);
            Method unwrapKey = holder.getClass().getMethod("unwrapKey");
            Object optional = unwrapKey.invoke(holder);
            if (optional instanceof java.util.Optional<?> keyOpt && keyOpt.isPresent()) {
                Object key = keyOpt.get();
                for (String accessor : List.of("identifier", "location")) {
                    try {
                        Method idMethod = key.getClass().getMethod(accessor);
                        Object id = idMethod.invoke(key);
                        if (id != null) {
                            return id.toString();
                        }
                    } catch (ReflectiveOperationException ignored) {
                        // Try next accessor name.
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Best-effort biome lookup.
        }
        return "unknown";
    }

    private static double serverAverageTickMs(IntegratedServer server) {
        try {
            Method nanos = server.getClass().getMethod("getAverageTickTimeNanos");
            Object value = nanos.invoke(server);
            if (value instanceof Number number) {
                return number.doubleValue() / 1_000_000.0D;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Pre-1.20.3 server method fallback below.
        }
        try {
            Method millis = server.getClass().getMethod("getAverageTickTime");
            Object value = millis.invoke(server);
            if (value instanceof Number number) {
                return number.doubleValue();
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Unavailable on this version.
        }
        return -1.0D;
    }

    private static Object readOptionValue(Minecraft minecraft, String fieldName, Object fallback) {
        if (minecraft.options == null) {
            return fallback;
        }
        try {
            Field field = minecraft.options.getClass().getField(fieldName);
            Object raw = field.get(minecraft.options);
            if (raw == null) {
                return fallback;
            }
            if (raw instanceof Boolean || raw instanceof Number || raw instanceof String) {
                return raw;
            }
            Method get = raw.getClass().getMethod("get");
            Object value = get.invoke(raw);
            return value == null ? fallback : value;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Try method accessor (OptionInstance getter style in 1.19+).
            try {
                Method method = minecraft.options.getClass().getMethod(fieldName);
                Object option = method.invoke(minecraft.options);
                if (option == null) {
                    return fallback;
                }
                Method get = option.getClass().getMethod("get");
                Object value = get.invoke(option);
                return value == null ? fallback : value;
            } catch (ReflectiveOperationException | RuntimeException ignoredAgain) {
                return fallback;
            }
        }
    }

    private static Set<BlockEntity> blockEntities(ClientLevel level) {
        Set<BlockEntity> out = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            List<Field> fields = blockEntityCollections;
            if (fields == null) {
                fields = new ArrayList<>();
                for (Class<?> type = level.getClass(); type != null; type = type.getSuperclass()) {
                    for (Field field : type.getDeclaredFields()) {
                        if (Collection.class.isAssignableFrom(field.getType())) {
                            field.setAccessible(true);
                            fields.add(field);
                        }
                    }
                }
                blockEntityCollections = fields;
            }
            for (Field field : fields) {
                Object value = field.get(level);
                if (!(value instanceof Collection<?> collection)) {
                    continue;
                }
                for (Object item : collection) {
                    if (item instanceof BlockEntity entity) {
                        out.add(entity);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            out.clear();
        }
        return out;
    }

    private static int particleCount(Minecraft minecraft) {
        try {
            Object engine = minecraft.particleEngine;
            if (engine == null) {
                return 0;
            }
            Field field = particleCollectionsField;
            if (field == null) {
                for (Field candidate : engine.getClass().getDeclaredFields()) {
                    if (Map.class.isAssignableFrom(candidate.getType())) {
                        candidate.setAccessible(true);
                        Object value = candidate.get(engine);
                        if (value instanceof Map<?, ?> map
                                && map.values().stream().anyMatch(Collection.class::isInstance)) {
                            field = candidate;
                            particleCollectionsField = candidate;
                            break;
                        }
                    }
                }
            }
            if (field == null) {
                return 0;
            }
            Object value = field.get(engine);
            if (!(value instanceof Map<?, ?> map)) {
                return 0;
            }
            int count = 0;
            for (Object particles : map.values()) {
                if (particles instanceof Collection<?> collection) {
                    count += collection.size();
                }
            }
            return count;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return 0;
        }
    }

    private static long currentThreadAllocatedBytes() {
        try {
            com.sun.management.ThreadMXBean bean = threadBean;
            if (bean == null
                    && ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean sunBean) {
                bean = sunBean;
                if (sunBean.isThreadAllocatedMemorySupported() && !sunBean.isThreadAllocatedMemoryEnabled()) {
                    sunBean.setThreadAllocatedMemoryEnabled(true);
                }
                threadBean = sunBean;
            }
            return bean == null ? 0L : Math.max(0L, bean.getThreadAllocatedBytes(currentThreadId()));
        } catch (RuntimeException ignored) {
            return 0L;
        }
    }

    private static long currentThreadId() {
        Thread thread = Thread.currentThread();
        if (!threadIdResolved) {
            try {
                threadIdMethod = Thread.class.getMethod("threadId");
            } catch (NoSuchMethodException ignored) {
                try {
                    threadIdMethod = Thread.class.getMethod("getId");
                } catch (NoSuchMethodException ignoredAgain) {
                    threadIdMethod = null;
                }
            }
            threadIdResolved = true;
        }
        Method method = threadIdMethod;
        if (method == null) {
            return 0L;
        }
        try {
            Object value = method.invoke(thread);
            return value instanceof Long id ? id : 0L;
        } catch (ReflectiveOperationException ignored) {
            return 0L;
        }
    }

    private static com.sun.management.OperatingSystemMXBean operatingSystemBean() {
        com.sun.management.OperatingSystemMXBean bean = osBean;
        if (bean == null
                && ManagementFactory.getOperatingSystemMXBean()
                instanceof com.sun.management.OperatingSystemMXBean sunBean) {
            bean = sunBean;
            osBean = sunBean;
        }
        return bean;
    }

    private static double normalizeLoad(double value) {
        return value < 0.0D || !Double.isFinite(value) ? 0.0D : value;
    }

    private static Map<String, Object> opengl(boolean glAvailable) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!glAvailable) {
            out.put("available", false);
            out.put("vendor", "unavailable");
            out.put("renderer", "unavailable");
            out.put("version", "unavailable");
            return out;
        }
        out.put("available", true);
        out.put("vendor", glString(GL11.GL_VENDOR));
        out.put("renderer", glString(GL11.GL_RENDERER));
        out.put("version", glString(GL11.GL_VERSION));
        return out;
    }

    private static String glString(int name) {
        try {
            String value = GL11.glGetString(name);
            return value == null ? "unknown" : value;
        } catch (RuntimeException | LinkageError ignored) {
            return "unknown";
        }
    }

    private static boolean gpuTimerSupported() {
        try {
            return GL.getCapabilities().OpenGL33 || GL.getCapabilities().GL_ARB_timer_query;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static boolean gpuMemorySupported() {
        try {
            return GL.getCapabilities().GL_NVX_gpu_memory_info;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static void gpuMemory(Minecraft minecraft, BenchmarkResult.ContextSnapshot sample) {
        if (!BenchmarkCompat.hasOpenGlContext(minecraft) || !gpuMemorySupported()) {
            return;
        }
        if (!gpuMemorySampled || !BenchmarkIsolation.measuring()) {
            try {
                lastGpuTotalMemoryKiB = Integer.toUnsignedLong(GL11.glGetInteger(GL_GPU_MEMORY_INFO_TOTAL_AVAILABLE_MEM_NVX));
                lastGpuAvailableMemoryKiB = Integer.toUnsignedLong(GL11.glGetInteger(GL_GPU_MEMORY_INFO_CURRENT_AVAILABLE_MEM_NVX));
            } catch (RuntimeException | LinkageError ignored) {
                lastGpuTotalMemoryKiB = 0L;
                lastGpuAvailableMemoryKiB = 0L;
            }
            gpuMemorySampled = true;
        }
        sample.gpuTotalMemoryKiB = lastGpuTotalMemoryKiB;
        sample.gpuAvailableMemoryKiB = lastGpuAvailableMemoryKiB;
    }

    record OsLoad(double processCpuLoad, double systemCpuLoad, long processCpuTimeNanos,
                  long committedVirtualMemoryBytes) {
    }

    /** Samples OS load once per second on a daemon so native load getters never stall the render thread. */
    static final class OsLoadSampler {
        private static volatile OsLoad latest;
        private static volatile boolean started;

        private OsLoadSampler() {
        }

        static OsLoad latest() {
            start();
            return latest;
        }

        private static synchronized void start() {
            if (started) {
                return;
            }
            started = true;
            com.sun.management.OperatingSystemMXBean operatingSystem = operatingSystemBean();
            if (operatingSystem == null) {
                return;
            }
            ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "cma-benchmark-os-load");
                thread.setDaemon(true);
                return thread;
            });
            executor.scheduleAtFixedRate(() -> {
                try {
                    latest = new OsLoad(
                            normalizeLoad(operatingSystem.getProcessCpuLoad()),
                            normalizeLoad(operatingSystem.getCpuLoad()),
                            Math.max(0L, operatingSystem.getProcessCpuTime()),
                            Math.max(0L, operatingSystem.getCommittedVirtualMemorySize())
                    );
                } catch (RuntimeException ignored) {
                    // Leave the previous value; load telemetry is best effort.
                }
            }, 0L, 1L, TimeUnit.SECONDS);
        }
    }

    private static Map<String, Object> worldIdentity(Minecraft minecraft) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dimension", minecraft.level == null ? "unknown" : BenchmarkCompat.dimensionId(minecraft));
        IntegratedServer server = minecraft.getSingleplayerServer();
        out.put("levelName", server == null ? "remote" : server.getWorldData().getLevelName());
        if (server != null) {
            Object worldData = server.getWorldData();
            for (String settingsMethod : List.of("worldGenOptions", "worldGenSettings")) {
                try {
                    Method getSettings = worldData.getClass().getMethod(settingsMethod);
                    Object settings = getSettings.invoke(worldData);
                    Method seed = settings.getClass().getMethod("seed");
                    out.put("seed", seed.invoke(settings));
                    return out;
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Try fallback name.
                }
            }
            out.put("seed", "unavailable");
        }
        return out;
    }

    private static Map<String, String> fingerprintJars(Path directory) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!Files.isDirectory(directory)) {
            return out;
        }
        try (Stream<Path> paths = Files.list(directory)) {
            paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted()
                    .limit(MAX_FINGERPRINT_FILES)
                    .forEach(path -> out.put(path.getFileName().toString(), sha256(path)));
        } catch (IOException exception) {
            out.put("unavailable", exception.getClass().getSimpleName());
        }
        return out;
    }

    private static Map<String, String> fingerprintConfigs(Path gameDirectory) {
        Map<String, String> out = new LinkedHashMap<>();
        List<Path> roots = List.of(gameDirectory.resolve("options.txt"), gameDirectory.resolve("config"));
        int retained = 0;
        for (Path root : roots) {
            if (retained >= MAX_FINGERPRINT_FILES) {
                break;
            }
            if (Files.isRegularFile(root)) {
                out.put(gameDirectory.relativize(root).toString().replace('\\', '/'), sha256(root));
                retained++;
                continue;
            }
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> paths = Files.walk(root, 3)) {
                for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                    if (retained >= MAX_FINGERPRINT_FILES) {
                        break;
                    }
                    String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!(name.endsWith(".toml") || name.endsWith(".json") || name.endsWith(".properties")
                            || name.endsWith(".cfg") || name.endsWith(".txt"))) {
                        continue;
                    }
                    if (Files.size(path) > MAX_FINGERPRINT_FILE_BYTES) {
                        continue;
                    }
                    out.put(gameDirectory.relativize(path).toString().replace('\\', '/'), sha256(path));
                    retained++;
                }
            } catch (IOException exception) {
                out.put("unavailable:" + root.getFileName(), exception.getClass().getSimpleName());
            }
        }
        return out;
    }

    private static String sha256(Path path) {
        try {
            if (Files.size(path) > MAX_FINGERPRINT_FILE_BYTES) {
                return "skipped:too-large";
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException exception) {
            return "unavailable:" + exception.getClass().getSimpleName();
        }
    }

    private static String safe(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    static final class AllocationState {
        private long bytes;
        private long nanos;

        double rate(long currentBytes, long currentNanos) {
            double result = 0.0D;
            if (bytes > 0L && currentBytes >= bytes && currentNanos > nanos) {
                result = (currentBytes - bytes) / 1_048_576.0D * 1_000_000_000.0D / (currentNanos - nanos);
            }
            bytes = currentBytes;
            nanos = currentNanos;
            return result;
        }
    }
}

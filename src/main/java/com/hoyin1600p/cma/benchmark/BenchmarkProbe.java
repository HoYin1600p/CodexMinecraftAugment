package com.hoyin1600p.cma.benchmark;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fml.ModList;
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
import java.util.Comparator;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Explicit-run environment and one-second context probes. Unsupported values remain visible as unavailable. */
final class BenchmarkProbe {
    private static final long MAX_FINGERPRINT_FILE_BYTES = 67_108_864L;
    private static final int MAX_FINGERPRINT_FILES = 1024;
    private static Field chunkDispatcherField;
    private static List<Field> blockEntityCollections;
    private static Field particleCollectionsField;
    private static com.sun.management.ThreadMXBean threadBean;
    private static com.sun.management.OperatingSystemMXBean osBean;

    private BenchmarkProbe() {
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
        sample.loadedChunks = level == null ? 0 : level.getChunkSource().getLoadedChunksCount();
        try {
            sample.renderedChunks = minecraft.levelRenderer.countRenderedChunks();
        } catch (RuntimeException ignored) {
            sample.renderedChunks = 0;
        }
        if (level != null) {
            for (Entity entity : level.entitiesForRendering()) {
                sample.entityCount++;
                String name = entity.getClass().getName().toLowerCase(Locale.ROOT);
                if (name.contains("create") || name.contains("contraption")) sample.createEntityCount++;
                if (name.contains("contraption")) sample.createContraptions++;
                if (name.contains("train") || name.contains("carriage")) sample.createTrains++;
            }
            sample.dimension = level.dimension().location().toString();
            if (minecraft.player != null) {
                BlockPos position = minecraft.player.blockPosition();
                sample.biome = level.getBiome(position).unwrapKey()
                        .map(key -> key.location().toString()).orElse("unknown");
            }
            for (BlockEntity entity : blockEntities(level)) {
                sample.blockEntityCount++;
                String name = entity.getClass().getName().toLowerCase(Locale.ROOT);
                String namespace = entity.getType().getRegistryName() == null ? ""
                        : entity.getType().getRegistryName().getNamespace();
                if ("create".equals(namespace) || name.contains("create")) sample.createBlockEntityCount++;
                if (name.contains("kinetic")) sample.createKineticBlockEntities++;
                if (name.contains("belt")) sample.createBelts++;
                if (name.contains("fluid") || name.contains("pipe") || name.contains("pump")) sample.createFluidHandlers++;
                if (name.contains("contraption")) sample.createContraptions++;
                if (name.contains("train") || name.contains("station") || name.contains("track")) sample.createTrains++;
            }
        }
        sample.particleCount = particleCount(minecraft);
        ChunkRenderDispatcher dispatcher = chunkDispatcher(minecraft);
        if (dispatcher != null) {
            sample.meshQueueDepth = dispatcher.getToBatchCount();
            sample.uploadQueueDepth = dispatcher.getToUpload();
            sample.freeChunkBuffers = dispatcher.getFreeBufferCount();
        }
        if (minecraft.getSingleplayerServer() != null) {
            sample.integratedServerMspt = minecraft.getSingleplayerServer().getAverageTickTime();
            sample.integratedServerTps = sample.integratedServerMspt <= 0.0D ? 20.0D
                    : Math.min(20.0D, 1000.0D / sample.integratedServerMspt);
        }
        // OS load getters are native calls that block the render thread 30-70 ms on Windows, producing a hitch
        // every second in every benchmark. A daemon samples them; the tick sampler only reads the latest values.
        OsLoad load = OsLoadSampler.latest();
        if (load != null) {
            sample.processCpuLoad = load.processCpuLoad();
            sample.systemCpuLoad = load.systemCpuLoad();
            sample.processCpuTimeNanos = load.processCpuTimeNanos();
            sample.committedVirtualMemoryBytes = load.committedVirtualMemoryBytes();
        }
        gpuMemory(sample);
        if (minecraft.player != null) {
            sample.x = minecraft.player.getX();
            sample.y = minecraft.player.getY();
            sample.z = minecraft.player.getZ();
            sample.yaw = minecraft.player.getYRot();
            sample.pitch = minecraft.player.getXRot();
        }
        return sample;
    }

    static Map<String, Object> metadata(Minecraft minecraft, String profile, String snapshotId) {
        Runtime runtime = Runtime.getRuntime();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("profileName", profile);
        out.put("minecraftVersion", SharedConstants.getCurrentVersion().getName());
        out.put("forgeVersion", ModList.get().getModContainerById("forge")
                .map(container -> container.getModInfo().getVersion().toString()).orElse("unknown"));
        out.put("javaVersion", System.getProperty("java.version"));
        out.put("javaVendor", System.getProperty("java.vendor"));
        out.put("javaRuntimeName", System.getProperty("java.runtime.name"));
        out.put("jvmArgs", ManagementFactory.getRuntimeMXBean().getInputArguments());
        out.put("osName", System.getProperty("os.name"));
        out.put("osVersion", System.getProperty("os.version"));
        out.put("osArch", System.getProperty("os.arch"));
        out.put("availableProcessors", runtime.availableProcessors());
        out.put("maxHeapBytes", runtime.maxMemory());
        out.put("renderDistance", minecraft.options.renderDistance);
        out.put("framerateLimit", minecraft.options.framerateLimit);
        out.put("vsync", minecraft.options.enableVsync);
        out.put("fullscreen", minecraft.options.fullscreen);
        out.put("guiScale", minecraft.options.guiScale);
        out.put("windowActive", minecraft.isWindowActive());
        out.put("window", Map.of(
                "width", minecraft.getWindow().getWidth(), "height", minecraft.getWindow().getHeight(),
                "guiScaledWidth", minecraft.getWindow().getGuiScaledWidth(),
                "guiScaledHeight", minecraft.getWindow().getGuiScaledHeight()
        ));
        out.put("opengl", opengl());
        out.put("renderStack", CodexMinecraftAugment.diagnostics().renderStack().status());
        out.put("serverType", minecraft.hasSingleplayerServer() ? "integrated" : "remote");
        out.put("worldSnapshotId", snapshotId == null || snapshotId.isBlank() ? "unspecified" : snapshotId);
        out.put("world", worldIdentity(minecraft));
        out.put("resourcePacks", new ArrayList<>(minecraft.getResourcePackRepository().getSelectedIds()));
        Map<String, String> mods = new LinkedHashMap<>();
        ModList.get().getMods().stream().sorted(Comparator.comparing(mod -> mod.getModId()))
                .forEach(mod -> mods.put(mod.getModId(), mod.getVersion().toString()));
        out.put("activeMods", mods);
        out.put("hostMetricAvailability", Map.of(
                "processCpu", operatingSystemBean() != null,
                "processMemory", operatingSystemBean() != null,
                "diskThroughput", false,
                "gpuUtilization", false,
                "vram", gpuMemorySupported(),
                "networkPackets", true,
                "networkBytes", false
        ));
        return out;
    }

    static Map<String, Object> capabilities() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("integratedServerMspt", Minecraft.getInstance().getSingleplayerServer() != null);
        out.put("clientTickTime", false);
        out.put("gpuTimerQuery", gpuTimerSupported());
        out.put("chunkPacketProcessing", false);
        out.put("chunkMeshQueue", chunkDispatcher(Minecraft.getInstance()) != null);
        out.put("chunkUploadQueue", chunkDispatcher(Minecraft.getInstance()) != null);
        out.put("chunkRenderReady", false);
        out.put("networkPacketRate", false);
        out.put("optionalHookEvidence", "Consult each trial instrumentation.availability; unobserved hooks are not measured zeroes");
        out.put("networkByteRate", false);
        out.put("processCpuMemory", operatingSystemBean() != null);
        out.put("diskThroughput", false);
        out.put("gpuUtilization", false);
        out.put("vram", gpuMemorySupported());
        out.put("createCounters", ModList.get().isLoaded("create"));
        out.put("createFlywheelInstanceCount", false);
        out.put("serverChunkDiskReadTiming", false);
        out.put("serverTerrainGenerationTiming", false);
        return out;
    }

    static Map<String, Object> fileFingerprints(Path gameDirectory) {
        return Map.of("modJarFingerprints", fingerprintJars(gameDirectory.resolve("mods")),
                "configFingerprints", fingerprintConfigs(gameDirectory));
    }

    static ChunkRenderDispatcher chunkDispatcher(Minecraft minecraft) {
        try {
            if (chunkDispatcherField == null) {
                for (Field field : minecraft.levelRenderer.getClass().getDeclaredFields()) {
                    if (ChunkRenderDispatcher.class.isAssignableFrom(field.getType())) {
                        field.setAccessible(true);
                        chunkDispatcherField = field;
                        break;
                    }
                }
            }
            return chunkDispatcherField == null ? null : (ChunkRenderDispatcher) chunkDispatcherField.get(minecraft.levelRenderer);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static Set<BlockEntity> blockEntities(ClientLevel level) {
        Set<BlockEntity> out = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            if (blockEntityCollections == null) {
                blockEntityCollections = new ArrayList<>();
                for (Class<?> type = level.getClass(); type != null; type = type.getSuperclass()) {
                    for (Field field : type.getDeclaredFields()) {
                        if (Collection.class.isAssignableFrom(field.getType())) {
                            field.setAccessible(true);
                            blockEntityCollections.add(field);
                        }
                    }
                }
            }
            for (Field field : blockEntityCollections) {
                Object value = field.get(level);
                if (!(value instanceof Collection<?> collection)) continue;
                for (Object item : collection) if (item instanceof BlockEntity entity) out.add(entity);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            out.clear();
        }
        return out;
    }

    private static int particleCount(Minecraft minecraft) {
        try {
            Object engine = minecraft.particleEngine;
            if (particleCollectionsField == null) {
                for (Field field : engine.getClass().getDeclaredFields()) {
                    if (Map.class.isAssignableFrom(field.getType())) {
                        field.setAccessible(true);
                        Object value = field.get(engine);
                        if (value instanceof Map<?, ?> map && map.values().stream().anyMatch(Collection.class::isInstance)) {
                            particleCollectionsField = field;
                            break;
                        }
                    }
                }
            }
            if (particleCollectionsField == null) return 0;
            Object value = particleCollectionsField.get(engine);
            if (!(value instanceof Map<?, ?> map)) return 0;
            int count = 0;
            for (Object particles : map.values()) if (particles instanceof Collection<?> collection) count += collection.size();
            return count;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return 0;
        }
    }

    private static long currentThreadAllocatedBytes() {
        try {
            if (threadBean == null && ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean) {
                threadBean = bean;
                if (bean.isThreadAllocatedMemorySupported() && !bean.isThreadAllocatedMemoryEnabled()) {
                    bean.setThreadAllocatedMemoryEnabled(true);
                }
            }
            return threadBean == null ? 0L : Math.max(0L, threadBean.getThreadAllocatedBytes(Thread.currentThread().getId()));
        } catch (RuntimeException ignored) {
            return 0L;
        }
    }

    private static com.sun.management.OperatingSystemMXBean operatingSystemBean() {
        if (osBean == null && ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean bean) {
            osBean = bean;
        }
        return osBean;
    }

    private static double normalizeLoad(double value) {
        return value < 0.0D || !Double.isFinite(value) ? 0.0D : value;
    }

    private static Map<String, Object> opengl() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("vendor", glString(GL11.GL_VENDOR));
        out.put("renderer", glString(GL11.GL_RENDERER));
        out.put("version", glString(GL11.GL_VERSION));
        return out;
    }

    private static String glString(int name) {
        try {
            String value = GL11.glGetString(name);
            return value == null ? "unknown" : value;
        } catch (RuntimeException ignored) {
            return "unknown";
        }
    }

    private static boolean gpuTimerSupported() {
        try {
            return GL.getCapabilities().OpenGL33 || GL.getCapabilities().GL_ARB_timer_query;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static boolean gpuMemorySupported() {
        try {
            return GL.getCapabilities().GL_NVX_gpu_memory_info;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static long lastGpuTotalMemoryKiB;
    private static long lastGpuAvailableMemoryKiB;
    private static boolean gpuMemorySampled;

    /**
     * GL queries must run on the render thread, so they are refreshed only outside measured trial windows; samples
     * taken while measuring reuse the latest value (GPU memory changes slowly compared with frame timing).
     */
    private static void gpuMemory(BenchmarkResult.ContextSnapshot sample) {
        if (!gpuMemorySupported()) return;
        if (!gpuMemorySampled || !BenchmarkIsolation.measuring()) {
            try {
                lastGpuTotalMemoryKiB = Integer.toUnsignedLong(GL11.glGetInteger(0x9048));
                lastGpuAvailableMemoryKiB = Integer.toUnsignedLong(GL11.glGetInteger(0x9049));
            } catch (RuntimeException ignored) {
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

    /** Samples OS load once per second on a daemon so no native load getter runs on the render thread. */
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
            if (started) return;
            started = true;
            com.sun.management.OperatingSystemMXBean operatingSystem = operatingSystemBean();
            if (operatingSystem == null) return;
            java.util.concurrent.ScheduledExecutorService executor =
                    java.util.concurrent.Executors.newSingleThreadScheduledExecutor(runnable -> {
                        Thread thread = new Thread(runnable, "cma-benchmark-os-load");
                        thread.setDaemon(true);
                        return thread;
                    });
            executor.scheduleAtFixedRate(() -> {
                try {
                    latest = new OsLoad(
                            normalizeLoad(operatingSystem.getProcessCpuLoad()),
                            normalizeLoad(operatingSystem.getSystemCpuLoad()),
                            Math.max(0L, operatingSystem.getProcessCpuTime()),
                            Math.max(0L, operatingSystem.getCommittedVirtualMemorySize()));
                } catch (RuntimeException ignored) {
                    // Leave the previous value; load telemetry is best effort.
                }
            }, 0L, 1L, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private static Map<String, Object> worldIdentity(Minecraft minecraft) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dimension", minecraft.level == null ? "unknown" : minecraft.level.dimension().location().toString());
        out.put("levelName", minecraft.getSingleplayerServer() == null ? "remote" : minecraft.getSingleplayerServer().getWorldData().getLevelName());
        try {
            if (minecraft.getSingleplayerServer() != null) {
                Object settings = minecraft.getSingleplayerServer().getWorldData().worldGenSettings();
                Method seed = settings.getClass().getMethod("seed");
                out.put("seed", seed.invoke(settings));
            }
        } catch (ReflectiveOperationException | RuntimeException exception) {
            out.put("seed", "unavailable");
        }
        return out;
    }

    private static Map<String, String> fingerprintJars(Path directory) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!Files.isDirectory(directory)) return out;
        try (Stream<Path> paths = Files.list(directory)) {
            paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted().limit(MAX_FINGERPRINT_FILES)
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
            if (retained >= MAX_FINGERPRINT_FILES) break;
            if (Files.isRegularFile(root)) {
                out.put(gameDirectory.relativize(root).toString().replace('\\', '/'), sha256(root));
                retained++;
                continue;
            }
            if (!Files.isDirectory(root)) continue;
            try (Stream<Path> paths = Files.walk(root, 3)) {
                for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                    if (retained >= MAX_FINGERPRINT_FILES) break;
                    String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!(name.endsWith(".toml") || name.endsWith(".json") || name.endsWith(".properties")
                            || name.endsWith(".cfg") || name.endsWith(".txt"))) continue;
                    if (Files.size(path) > MAX_FINGERPRINT_FILE_BYTES) continue;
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
            if (Files.size(path) > MAX_FINGERPRINT_FILE_BYTES) return "skipped:too-large";
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) >= 0) digest.update(buffer, 0, read);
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

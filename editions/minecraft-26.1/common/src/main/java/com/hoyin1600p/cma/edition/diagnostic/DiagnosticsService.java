package com.hoyin1600p.cma.edition.diagnostic;

import com.hoyin1600p.cma.edition.EditionPlatform;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.client.WindowCompat;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class DiagnosticsService {
    public static final DiagnosticsService INSTANCE = new DiagnosticsService();
    private final FrameMetrics frames = new FrameMetrics();
    private volatile boolean captureRequested;
    private volatile long captureSequence;
    private volatile Map<String, Object> openGl = Map.of("available", false);

    private DiagnosticsService() { }

    public long requestCapture() {
        long sequence = captureSequence;
        captureRequested = true;
        return sequence;
    }

    public long captureSequence() { return captureSequence; }

    /** Called at the end of the render loop; expensive GL state reads happen only on request. */
    public void frameRendered() {
        frames.frameRendered();
        if (!captureRequested) return;
        captureRequested = false;
        try {
            if (!RenderSystem.isOnRenderThread() || !WindowCompat.hasOpenGlContext()) {
                openGl = Map.of("available", false, "error", "No OpenGL context on the render thread");
                return;
            }
            int[] viewport = new int[4];
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("available", true);
            state.put("capturedAt", Instant.now().toString());
            state.put("vendor", glString(GL11.GL_VENDOR));
            state.put("renderer", glString(GL11.GL_RENDERER));
            state.put("version", glString(GL11.GL_VERSION));
            state.put("glslVersion", glString(GL20.GL_SHADING_LANGUAGE_VERSION));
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
            openGl = Map.copyOf(state);
        } catch (RuntimeException | LinkageError exception) {
            openGl = Map.of("available", false, "error", exception.toString());
        } finally {
            captureSequence++;
        }
    }

    private static String glString(int key) {
        String value = GL11.glGetString(key);
        return value == null ? "" : value;
    }

    public Map<String, Object> renderStatus(EditionPlatform platform) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("oculusLoaded", platform.loadedModVersion("oculus").isPresent());
        result.put("irisLoaded", platform.loadedModVersion("iris").isPresent());
        result.put("distantHorizonsLoaded", platform.loadedModVersion("distanthorizons").isPresent());
        result.put("shaders", Map.of("available", false, "error", "A typed 26.x shader integration is not installed"));
        result.put("distantHorizons", Map.of("available", false, "error", "A typed 26.x Distant Horizons integration is not installed"));
        result.put("openGl", openGl);
        return result;
    }

    public Map<String, Object> snapshot(Minecraft minecraft, EditionPlatform platform) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("capturedAt", Instant.now().toString());
        result.put("frame", frames.snapshot());
        result.put("recentFrameTimesMs", frames.recentFrameTimes(240));
        result.put("jvm", jvmSnapshot());
        result.put("client", clientSnapshot(minecraft));
        result.put("renderStack", renderStatus(platform));
        result.put("openGl", openGl);
        result.put("possibleFrozenObservations", null);
        result.put("inputTraceEnabled", false);
        result.put("recentInput", List.of());
        result.put("recentRelevantLogs", List.of());
        result.put("limitations", List.of("Shader/Distant Horizons runtime values require typed optional integrations.",
                "Frozen-frame detection, input tracing and relevant-log buffering are not connected in this edition."));
        return result;
    }

    private static Map<String, Object> clientSnapshot(Minecraft minecraft) {
        Map<String, Object> result = new LinkedHashMap<>();
        var window = minecraft.getWindow();
        result.put("windowWidth", window.getScreenWidth());
        result.put("windowHeight", window.getScreenHeight());
        result.put("framebufferWidth", window.getWidth());
        result.put("framebufferHeight", window.getHeight());
        result.put("fullscreen", WindowCompat.isFullscreen(minecraft));
        var screen = ClientCompat.screen(minecraft);
        result.put("screen", screen == null ? "none" : screen.getClass().getName());
        result.put("renderDistance", minecraft.options.renderDistance().get());
        result.put("guiScale", minecraft.options.guiScale().get());
        result.put("publicOptions", Map.of("vsync", minecraft.options.enableVsync().get(),
                "frameLimit", minecraft.options.framerateLimit().get()));
        result.put("selectedResourcePacks", minecraft.getResourcePackRepository().getSelectedIds());
        if (minecraft.level != null) {
            result.put("dimension", minecraft.level.dimension().identifier().toString());
            result.put("loadedChunks", minecraft.level.getChunkSource().getLoadedChunksCount());
            result.put("renderedChunks", ClientCompat.renderedSections(minecraft));
            int entities = 0;
            for (var ignored : minecraft.level.entitiesForRendering()) entities++;
            result.put("entitiesForRendering", entities);
        }
        if (minecraft.player != null) {
            var player = minecraft.player;
            result.put("player", Map.of("x", player.getX(), "y", player.getY(), "z", player.getZ(),
                    "yaw", player.getYRot(), "pitch", player.getXRot(),
                    "gameMode", minecraft.gameMode == null ? "unknown" : minecraft.gameMode.getPlayerMode().getName()));
        }
        return result;
    }

    public static List<Map<String, Object>> threadDump() {
        var bean = ManagementFactory.getThreadMXBean();
        ThreadInfo[] infos = bean.dumpAllThreads(bean.isObjectMonitorUsageSupported(), bean.isSynchronizerUsageSupported());
        List<Map<String, Object>> result = new ArrayList<>();
        for (ThreadInfo info : infos) {
            if (info == null) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", info.getThreadId());
            item.put("name", info.getThreadName());
            item.put("state", info.getThreadState().name());
            item.put("blockedCount", info.getBlockedCount());
            item.put("waitedCount", info.getWaitedCount());
            item.put("lock", info.getLockName() == null ? "" : info.getLockName());
            if (bean.isThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled()) {
                item.put("cpuNanos", Math.max(0, bean.getThreadCpuTime(info.getThreadId())));
            }
            List<String> stack = new ArrayList<>();
            for (StackTraceElement element : info.getStackTrace()) stack.add(element.toString());
            item.put("stack", stack);
            result.add(item);
        }
        return result;
    }

    private static Map<String, Object> jvmSnapshot() {
        Runtime runtime = Runtime.getRuntime();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("javaVersion", System.getProperty("java.version", ""));
        result.put("javaVendor", System.getProperty("java.vendor", ""));
        result.put("vmName", System.getProperty("java.vm.name", ""));
        result.put("uptimeMilliseconds", ManagementFactory.getRuntimeMXBean().getUptime());
        result.put("availableProcessors", runtime.availableProcessors());
        result.put("memoryUsedBytes", runtime.totalMemory() - runtime.freeMemory());
        result.put("memoryCommittedBytes", runtime.totalMemory());
        result.put("memoryMaxBytes", runtime.maxMemory());
        List<Map<String, Object>> collectors = new ArrayList<>();
        for (var collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            collectors.add(Map.of("name", collector.getName(), "collections", collector.getCollectionCount(),
                    "collectionTimeMilliseconds", collector.getCollectionTime()));
        }
        result.put("garbageCollectors", collectors);
        List<Map<String, Object>> pools = new ArrayList<>();
        for (var pool : ManagementFactory.getMemoryPoolMXBeans()) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("name", pool.getName());
            value.put("type", pool.getType().name());
            var usage = pool.getUsage();
            if (usage != null) {
                value.put("usedBytes", usage.getUsed());
                value.put("committedBytes", usage.getCommitted());
                value.put("maxBytes", usage.getMax());
            }
            pools.add(value);
        }
        result.put("memoryPools", pools);
        return result;
    }
}

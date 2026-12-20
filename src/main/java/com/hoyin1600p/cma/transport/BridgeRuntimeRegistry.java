package com.hoyin1600p.cma.transport;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.hoyin1600p.cma.control.ControlService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.TitleScreen;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

final class BridgeRuntimeRegistry {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /** Registry refreshes run once per second from the client tick; keep their file I/O off that thread. */
    private static final java.util.concurrent.ExecutorService WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "cma-runtime-registry");
                thread.setDaemon(true);
                return thread;
            });

    private final Path gameDirectory;
    private final Path path;
    private long ticks;
    private volatile String lastPhase = "starting";
    private final AtomicBoolean closed = new AtomicBoolean();

    BridgeRuntimeRegistry(Path gameDirectory, Path runtimeDirectory) {
        this.gameDirectory = gameDirectory;
        this.path = runtimeDirectory.resolve("runtime").resolve("bridge-instance.json");
    }

    Path path() {
        return path;
    }

    Path runtimeDirectory() {
        return path.getParent().getParent();
    }

    String lastPhase() {
        return lastPhase;
    }

    public String currentPhase() {
        String phase = lastPhase;
        return phase == null || phase.isBlank() ? "starting" : phase;
    }

    /** Builds the bridge status only when a refresh is due (once per second or on a lifecycle change). */
    void tick(Minecraft minecraft, ControlService control, java.util.function.Supplier<Map<String, Object>> bridgeStatus) {
        if (closed.get()) {
            return;
        }
        ticks++;
        String phase = phase(minecraft);
        if (ticks % 20L != 0L && phase.equals(lastPhase)) {
            return;
        }
        lastPhase = phase;
        String json = GSON.toJson(snapshot(minecraft, control, bridgeStatus.get(), true, phase));
        WRITER.execute(() -> write(json));
    }

    /** Queued behind any pending refresh so the final "stopped" record is never overwritten, then awaited. */
    void close(Minecraft minecraft, ControlService control, Map<String, Object> bridgeStatus) {
        close(minecraft, control, bridgeStatus, 2000L);
    }

    void close(Minecraft minecraft, ControlService control, Map<String, Object> bridgeStatus, long timeoutMs) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        lastPhase = "stopped";
        String json = GSON.toJson(snapshot(minecraft, control, bridgeStatus, false, "stopped"));
        try {
            WRITER.submit(() -> write(json)).get(Math.max(0L, timeoutMs), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException
                 | java.util.concurrent.RejectedExecutionException exception) {
            write(json);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            write(json);
        }
    }

    private Map<String, Object> snapshot(
            Minecraft minecraft,
            ControlService control,
            Map<String, Object> bridgeStatus,
            boolean processActive,
            String phase
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schemaVersion", 1);
        data.put("updatedAt", Instant.now().toString());
        data.put("processActive", processActive);
        data.put("processId", ProcessHandle.current().pid());
        data.put("processStartedAt", ControlService.processStartedAt());
        data.put("controlSession", control == null ? Map.of() : control.controlSession());
        data.put("instanceId", instanceId());
        data.put("gameRoot", gameDirectory.toString());
        data.put("runtimeDirectory", runtimeDirectory().toString());
        data.put("lifecyclePhase", phase);
        data.put("windowFocused", minecraft != null && minecraft.isWindowActive());
        data.put("screen", minecraft == null || minecraft.screen == null
                ? "none"
                : minecraft.screen.getClass().getName());
        data.put("playerPresent", minecraft != null && minecraft.player != null);
        data.put("dimension", minecraft == null || minecraft.level == null
                ? "none"
                : minecraft.level.dimension().location().toString());
        data.put("control", Map.of(
                "controlling", control != null && control.isControlling(),
                "activeAction", control == null ? "" : control.activeActionType(),
                "queueDepth", control == null ? 0 : control.queuedCount()
        ));
        data.put("bridge", bridgeStatus);
        return data;
    }

    private synchronized void write(String json) {
        try {
            Files.createDirectories(path.getParent());
            Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(temporary, json, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            // Runtime discovery must never interrupt the client tick.
        }
    }

    private String instanceId() {
        Path instance = gameDirectory.getParent();
        return instance == null || instance.getFileName() == null ? "" : instance.getFileName().toString();
    }

    private static String phase(Minecraft minecraft) {
        if (minecraft == null) {
            return "starting";
        }
        if (minecraft.player != null && minecraft.level != null) {
            return "playable";
        }
        if (minecraft.getOverlay() != null) {
            return "loading_overlay";
        }
        if (minecraft.screen == null) {
            return "client_initializing";
        }
        return classifyScreenClass(minecraft.screen.getClass());
    }

    static String classifyScreenClass(Class<?> screenClass) {
        if (screenClass == null) {
            return "in_world";
        }
        if (ConnectScreen.class.isAssignableFrom(screenClass)
                || ProgressScreen.class.isAssignableFrom(screenClass)
                || LevelLoadingScreen.class.isAssignableFrom(screenClass)
                || ReceivingLevelScreen.class.isAssignableFrom(screenClass)
                || classHierarchyContains(screenClass, "ReceivingLevel", "LevelLoading", "Progress", "Connect")) {
            return "world_loading";
        }
        if (TitleScreen.class.isAssignableFrom(screenClass)
                || classHierarchyContains(screenClass, "TitleScreen")) {
            return "title_screen";
        }
        String simple = screenClass.getSimpleName();
        return "screen:" + (simple.isEmpty() ? screenClass.getName() : simple);
    }

    private static boolean classHierarchyContains(Class<?> type, String... tokens) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            String name = current.getSimpleName();
            for (String token : tokens) {
                if (name.contains(token)) {
                    return true;
                }
            }
        }
        return false;
    }
}

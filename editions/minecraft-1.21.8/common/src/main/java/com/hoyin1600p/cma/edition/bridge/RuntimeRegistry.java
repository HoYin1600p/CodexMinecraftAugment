package com.hoyin1600p.cma.edition.bridge;

import com.hoyin1600p.cma.edition.client.ClientCompat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.hoyin1600p.cma.edition.control.ActionQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Writes runtime/bridge-instance.json in the Forge edition's discovery format for repository scripts. */
public final class RuntimeRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger("cma/runtime");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String PROCESS_STARTED_AT =
            ProcessHandle.current().info().startInstant().map(Instant::toString).orElse("");

    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "cma-runtime-registry");
        thread.setDaemon(true);
        return thread;
    });
    private final String edition;
    private final Path gameDirectory;
    private final Path runtimeDirectory;
    private final Path path;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private long ticks;
    private volatile String lastPhase = "starting";

    public RuntimeRegistry(String edition, Path gameDirectory, Path runtimeDirectory) {
        this.edition = edition;
        this.gameDirectory = gameDirectory;
        this.runtimeDirectory = runtimeDirectory;
        this.path = runtimeDirectory.resolve("runtime").resolve("bridge-instance.json");
    }

    public String lastPhase() {
        return lastPhase;
    }

    /** Refreshes once per second or immediately when the lifecycle phase changes. */
    public void tick(Minecraft minecraft, ActionQueue queue, Supplier<Map<String, Object>> bridgeStatus) {
        if (closed.get() || writer.isShutdown()) {
            return;
        }
        ticks++;
        String phase = phase(minecraft);
        if (ticks % 20L != 0L && phase.equals(lastPhase)) {
            return;
        }
        lastPhase = phase;
        String json = GSON.toJson(snapshot(minecraft, queue, bridgeStatus.get(), true, phase));
        submitWrite(json);
    }

    public void close(Minecraft minecraft, ActionQueue queue, Map<String, Object> bridgeStatus) {
        if (closed.get()) {
            return;
        }
        closeWithSnapshot(() -> snapshot(minecraft, queue, bridgeStatus, false, "stopped"));
    }

    void closeWithSnapshot(Supplier<Map<String, Object>> snapshotSupplier) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        lastPhase = "stopped";
        String json = null;
        try {
            json = GSON.toJson(snapshotSupplier.get());
            String finalJson = json;
            writer.submit(() -> write(finalJson)).get(2, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            writer.shutdownNow();
            if (json != null) {
                write(json);
            }
        } catch (ExecutionException | RejectedExecutionException exception) {
            if (json != null) {
                write(json);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            writer.shutdownNow();
            if (json != null) {
                write(json);
            }
        } finally {
            writer.shutdown();
        }
    }

    boolean isClosed() {
        return closed.get();
    }

    void submitWrite(String json) {
        if (closed.get() || writer.isShutdown()) {
            return;
        }
        try {
            writer.execute(() -> {
                if (!closed.get()) {
                    write(json);
                }
            });
        } catch (RejectedExecutionException ignored) {
            /* client stopping raced with final tick */
        }
    }

    private Map<String, Object> snapshot(
            Minecraft minecraft,
            ActionQueue queue,
            Map<String, Object> bridgeStatus,
            boolean processActive,
            String phase
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schemaVersion", 1);
        data.put("edition", edition);
        data.put("updatedAt", Instant.now().toString());
        data.put("processActive", processActive);
        data.put("processId", ProcessHandle.current().pid());
        data.put("processStartedAt", PROCESS_STARTED_AT);
        data.put("controlSession", Map.of("supported", false));
        data.put("instanceId", gameDirectory.getParent() == null || gameDirectory.getParent().getFileName() == null
                ? "" : gameDirectory.getParent().getFileName().toString());
        data.put("gameRoot", gameDirectory.toString());
        data.put("runtimeDirectory", runtimeDirectory.toString());
        data.put("lifecyclePhase", phase);
        data.put("windowFocused", minecraft.isWindowActive());
        Screen screen = ClientCompat.screen(minecraft);
        data.put("screen", screen == null ? "none" : screen.getClass().getName());
        data.put("playerPresent", minecraft.player != null);
        data.put("dimension", minecraft.level == null ? "none" : minecraft.level.dimension().location().toString());
        data.put("control", Map.of(
                "controlling", queue.isControlling(),
                "activeAction", queue.activeActionType(),
                "queueDepth", queue.queuedCount()));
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
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            LOGGER.debug("Unable to write CMA runtime registry {}", path, exception);
        }
    }

    private static String phase(Minecraft minecraft) {
        if (minecraft.player != null && minecraft.level != null) {
            return "playable";
        }
        if (ClientCompat.overlay(minecraft) != null) {
            return "loading_overlay";
        }
        Screen currentScreen = ClientCompat.screen(minecraft);
        if (currentScreen == null) {
            return "client_initializing";
        }
        return classifyScreenClass(currentScreen.getClass());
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

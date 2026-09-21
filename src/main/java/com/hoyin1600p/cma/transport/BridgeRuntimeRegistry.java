package com.hoyin1600p.cma.transport;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.hoyin1600p.cma.control.ControlService;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

final class BridgeRuntimeRegistry {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path gameDirectory;
    private final Path path;
    private long ticks;
    private String lastPhase = "starting";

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

    void tick(Minecraft minecraft, ControlService control, Map<String, Object> bridgeStatus) {
        ticks++;
        String phase = phase(minecraft);
        if (ticks % 20L != 0L && phase.equals(lastPhase)) {
            return;
        }
        lastPhase = phase;
        write(minecraft, control, bridgeStatus, true, phase);
    }

    void close(Minecraft minecraft, ControlService control, Map<String, Object> bridgeStatus) {
        write(minecraft, control, bridgeStatus, false, "stopped");
    }

    private void write(
            Minecraft minecraft,
            ControlService control,
            Map<String, Object> bridgeStatus,
            boolean processActive,
            String phase
    ) {
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("schemaVersion", 1);
            data.put("updatedAt", Instant.now().toString());
            data.put("processActive", processActive);
            data.put("processId", ProcessHandle.current().pid());
            data.put("processStartedAt", ProcessHandle.current().info().startInstant().map(Instant::toString).orElse(""));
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
            Files.createDirectories(path.getParent());
            Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(temporary, GSON.toJson(data), StandardCharsets.UTF_8);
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
        String screen = minecraft.screen.getClass().getSimpleName();
        if (screen.contains("ReceivingLevel") || screen.contains("Progress") || screen.contains("Connect")) {
            return "world_loading";
        }
        if (screen.contains("TitleScreen")) {
            return "title_screen";
        }
        return "screen:" + screen;
    }
}

package com.hoyin1600p.cma.runtime;

import net.minecraftforge.fml.loading.FMLPaths;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** Resolves CMA's high-churn runtime data outside the Minecraft game directory. */
public final class CmaRuntimePaths {
    public static final String RUNTIME_ROOT_ENVIRONMENT = "CMA_RUNTIME_ROOT";
    public static final String REPOSITORY_HISTORY_POINTER = "config/cma/repository-history-root.txt";
    public static final String SHADOW_RUNTIME_POINTER = "config/cma/shadow-runtime-root.txt";

    private CmaRuntimePaths() {
    }

    public static Path currentInstance() {
        return forGameDirectory(FMLPaths.GAMEDIR.get());
    }

    public static Path currentAuditLog() {
        return auditLogForGameDirectory(FMLPaths.GAMEDIR.get());
    }

    public static Path auditLogForGameDirectory(Path gameDirectory) {
        return auditLogForGameDirectory(gameDirectory, defaultRuntimeRoot());
    }

    static Path auditLogForGameDirectory(Path gameDirectory, Path runtimeRoot) {
        Path game = gameDirectory.toAbsolutePath().normalize();
        Path historyRoot = repositoryHistoryRoot(game);
        if (historyRoot != null) {
            return historyRoot.resolve("instances").resolve(instanceKey(game)).resolve("audit.jsonl");
        }
        return forGameDirectory(game, runtimeRoot).resolve("audit.jsonl");
    }

    public static Path forGameDirectory(Path gameDirectory) {
        Path registered = registeredShadowRoot(gameDirectory.toAbsolutePath().normalize(), SHADOW_RUNTIME_POINTER);
        return forGameDirectory(gameDirectory, registered == null ? defaultRuntimeRoot() : registered);
    }

    public static Path forGameDirectory(Path gameDirectory, Path runtimeRoot) {
        Path game = gameDirectory.toAbsolutePath().normalize();
        Path root = runtimeRoot.toAbsolutePath().normalize();
        return root.resolve("instances").resolve(instanceKey(game));
    }

    public static Path defaultRuntimeRoot() {
        String configured = System.getenv(RUNTIME_ROOT_ENVIRONMENT);
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured.trim()).toAbsolutePath().normalize();
        }

        String localAppData = System.getenv("LOCALAPPDATA");
        if (isWindows() && localAppData != null && !localAppData.isBlank()) {
            return Path.of(localAppData, "CodexMinecraftAugment", "runtime")
                    .toAbsolutePath().normalize();
        }

        String xdgStateHome = System.getenv("XDG_STATE_HOME");
        if (xdgStateHome != null && !xdgStateHome.isBlank()) {
            return Path.of(xdgStateHome, "codex-minecraft-augment")
                    .toAbsolutePath().normalize();
        }

        String userHome = System.getProperty("user.home", ".");
        return Path.of(userHome, ".local", "state", "codex-minecraft-augment")
                .toAbsolutePath().normalize();
    }

    public static String instanceKey(Path gameDirectory) {
        String identity = gameDirectory.toAbsolutePath().normalize().toString().replace('\\', '/');
        if (isWindows()) {
            identity = identity.toLowerCase(Locale.ROOT);
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(identity.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static Path repositoryHistoryRoot(Path gameDirectory) {
        Path runtime = registeredShadowRoot(gameDirectory, SHADOW_RUNTIME_POINTER);
        return runtime == null ? registeredShadowRoot(gameDirectory, REPOSITORY_HISTORY_POINTER) : runtime;
    }

    private static Path registeredShadowRoot(Path gameDirectory, String pointerName) {
        Path pointer = gameDirectory.resolve(pointerName);
        try {
            if (!Files.isRegularFile(pointer) || Files.size(pointer) > 16_384) {
                return null;
            }
            String configured = Files.readString(pointer, StandardCharsets.UTF_8).trim();
            if (configured.isEmpty()) {
                return null;
            }
            Path root = Path.of(configured).toAbsolutePath().normalize();
            Path logs = root.getParent();
            Path shadow = logs == null ? null : logs.getParent();
            if (root.startsWith(gameDirectory)
                    || root.getFileName() == null
                    || !root.getFileName().toString().equals("client-runtime")
                    || logs == null || !logs.getFileName().toString().equals("logs") || shadow == null) {
                return null;
            }
            Path markerPath = shadow.resolve("workspace-identity.json");
            if (!Files.isRegularFile(markerPath) || Files.size(markerPath) > 16_384) return null;
            JsonObject marker = JsonParser.parseString(Files.readString(markerPath, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!shadow.getFileName().toString().equals(marker.get("repositoryName").getAsString())
                    || !marker.get("normalizedGitRootSha256").getAsString().matches("[a-fA-F0-9]{64}")) return null;
            for (Path ancestor = root; ancestor != null; ancestor = ancestor.getParent()) {
                if (Files.isSymbolicLink(ancestor) || Files.exists(ancestor.resolve(".git"))) return null;
                if (Files.exists(ancestor) && !ancestor.toRealPath().equals(ancestor.toAbsolutePath().normalize())) return null;
            }
            return root;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }
}

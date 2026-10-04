package com.hoyin1600p.cma.edition.runtime;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Resolves the same external per-instance runtime directory as the Forge edition's CmaRuntimePaths:
 * a verified shadow-workspace pointer when registered, otherwise CMA_RUNTIME_ROOT or the platform default.
 */
public record EditionRuntimePaths(Path gameDirectory, Path runtimeDirectory, Path auditLog) {
    public static final String RUNTIME_ROOT_ENVIRONMENT = "CMA_RUNTIME_ROOT";
    public static final String REPOSITORY_HISTORY_POINTER = "config/cma/repository-history-root.txt";
    public static final String SHADOW_RUNTIME_POINTER = "config/cma/shadow-runtime-root.txt";

    public static EditionRuntimePaths forGameDirectory(Path gameDirectory) {
        Path game = gameDirectory.toAbsolutePath().normalize();
        Path registeredRuntime = registeredShadowRoot(game, SHADOW_RUNTIME_POINTER);
        Path runtimeRoot = registeredRuntime == null ? defaultRuntimeRoot() : registeredRuntime;
        Path runtime = runtimeRoot.resolve("instances").resolve(instanceKey(game));
        Path historyRoot = registeredRuntime != null
                ? registeredRuntime
                : registeredShadowRoot(game, REPOSITORY_HISTORY_POINTER);
        Path audit = historyRoot == null
                ? runtime.resolve("audit.jsonl")
                : historyRoot.resolve("instances").resolve(instanceKey(game)).resolve("audit.jsonl");
        return new EditionRuntimePaths(game, runtime, audit);
    }

    public Path screenshotDirectory() {
        return runtimeDirectory.resolve("screenshots");
    }

    public Path configDirectory() {
        return gameDirectory.resolve("config").resolve("cma");
    }

    public static Path defaultRuntimeRoot() {
        String configured = System.getenv(RUNTIME_ROOT_ENVIRONMENT);
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured.trim()).toAbsolutePath().normalize();
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (isWindows() && localAppData != null && !localAppData.isBlank()) {
            return Path.of(localAppData, "CodexMinecraftAugment", "runtime").toAbsolutePath().normalize();
        }
        String xdgStateHome = System.getenv("XDG_STATE_HOME");
        if (xdgStateHome != null && !xdgStateHome.isBlank()) {
            return Path.of(xdgStateHome, "codex-minecraft-augment").toAbsolutePath().normalize();
        }
        String userHome = System.getProperty("user.home", ".");
        return Path.of(userHome, ".local", "state", "codex-minecraft-augment").toAbsolutePath().normalize();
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
            if (!Files.isRegularFile(markerPath) || Files.size(markerPath) > 16_384) {
                return null;
            }
            JsonObject marker = JsonParser.parseString(Files.readString(markerPath, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            if (!shadow.getFileName().toString().equals(marker.get("repositoryName").getAsString())
                    || !marker.get("normalizedGitRootSha256").getAsString().matches("[a-fA-F0-9]{64}")) {
                return null;
            }
            for (Path ancestor = root; ancestor != null; ancestor = ancestor.getParent()) {
                if (Files.isSymbolicLink(ancestor) || Files.exists(ancestor.resolve(".git"))) {
                    return null;
                }
                if (Files.exists(ancestor) && !ancestor.toRealPath().equals(ancestor.toAbsolutePath().normalize())) {
                    return null;
                }
            }
            return root;
        } catch (Exception rejectedPointer) {
            return null;
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }
}

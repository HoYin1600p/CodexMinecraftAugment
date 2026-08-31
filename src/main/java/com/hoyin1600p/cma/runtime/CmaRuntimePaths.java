package com.hoyin1600p.cma.runtime;

import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** Resolves CMA's high-churn runtime data outside the Minecraft game directory. */
public final class CmaRuntimePaths {
    public static final String RUNTIME_ROOT_ENVIRONMENT = "CMA_RUNTIME_ROOT";

    private CmaRuntimePaths() {
    }

    public static Path currentInstance() {
        return forGameDirectory(FMLPaths.GAMEDIR.get());
    }

    public static Path forGameDirectory(Path gameDirectory) {
        return forGameDirectory(gameDirectory, defaultRuntimeRoot());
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

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }
}

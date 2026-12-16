package com.hoyin1600p.cma.edition.baritone;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/**
 * Pinned build-time Baritone runtime provenance loaded from the generated {@code cma-baritone.properties}
 * classpath resource. Reports graceful defaults when absent (for example in plain unit tests).
 */
public record BaritoneRuntimeInfo(
        String kind,
        String repo,
        String commit,
        String branch,
        String tag,
        String version,
        String expectedModVersion,
        String file,
        String sha256,
        List<String> patches,
        String loader,
        String minecraft,
        String reason
) {
    public static final String RESOURCE_NAME = "cma-baritone.properties";
    public static final String KIND_NOT_EMBEDDED = "not-embedded";
    public static final String UNKNOWN = "unknown";

    public BaritoneRuntimeInfo {
        kind = normalizeDefault(kind, UNKNOWN);
        repo = normalizeEmpty(repo);
        commit = normalizeEmpty(commit);
        branch = normalizeEmpty(branch);
        tag = normalizeEmpty(tag);
        version = normalizeDefault(version, UNKNOWN);
        expectedModVersion = normalizeEmpty(expectedModVersion);
        file = normalizeEmpty(file);
        sha256 = normalizeEmpty(sha256);
        patches = patches == null ? List.of() : List.copyOf(patches);
        loader = normalizeDefault(loader, UNKNOWN);
        minecraft = normalizeDefault(minecraft, UNKNOWN);
        reason = normalizeEmpty(reason);
    }

    public static BaritoneRuntimeInfo unknown() {
        return new BaritoneRuntimeInfo(
                UNKNOWN, "", "", "", "", UNKNOWN, "", "", "", List.of(), UNKNOWN, UNKNOWN, ""
        );
    }

    public static BaritoneRuntimeInfo load() {
        return load(BaritoneRuntimeInfo.class.getClassLoader());
    }

    public static BaritoneRuntimeInfo load(ClassLoader classLoader) {
        if (classLoader == null) {
            return unknown();
        }
        try (InputStream stream = classLoader.getResourceAsStream(RESOURCE_NAME)) {
            if (stream == null) {
                return unknown();
            }
            Properties properties = new Properties();
            try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            return fromProperties(properties);
        } catch (IOException exception) {
            return unknown();
        }
    }

    public static BaritoneRuntimeInfo fromProperties(Properties properties) {
        if (properties == null) {
            return unknown();
        }
        String commitValue = read(properties, "commit");
        if (commitValue.isEmpty()) {
            commitValue = read(properties, "buildCommit");
        }
        return new BaritoneRuntimeInfo(
                readOrDefault(properties, "kind", UNKNOWN),
                read(properties, "repo"),
                commitValue,
                read(properties, "branch"),
                read(properties, "tag"),
                readOrDefault(properties, "version", UNKNOWN),
                read(properties, "expectedModVersion"),
                read(properties, "file"),
                read(properties, "sha256"),
                parsePatches(read(properties, "patches")),
                readOrDefault(properties, "loader", UNKNOWN),
                readOrDefault(properties, "minecraft", UNKNOWN),
                read(properties, "reason")
        );
    }

    public boolean isNotEmbedded() {
        return KIND_NOT_EMBEDDED.equalsIgnoreCase(kind);
    }

    public boolean isEmbedded() {
        return "vendored".equalsIgnoreCase(kind)
                || "release".equalsIgnoreCase(kind)
                || "source-build".equalsIgnoreCase(kind);
    }

    public String modId() {
        return "fabric".equalsIgnoreCase(loader) ? "baritone" : "baritoe";
    }

    public boolean matchesLoadedModVersion(String loadedModVersion) {
        if (loadedModVersion == null || loadedModVersion.isBlank() || expectedModVersion.isBlank()) {
            return false;
        }
        return expectedModVersion.equals(loadedModVersion.trim());
    }

    public String notEmbeddedMessage() {
        if (reason.isBlank()) {
            return "Baritone is not embedded in this edition build";
        }
        return "Baritone is not embedded in this edition build: " + reason;
    }

    private static List<String> parsePatches(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(entry -> !entry.isEmpty())
                .toList();
    }

    private static String read(Properties properties, String key) {
        String value = properties.getProperty(key);
        return value == null ? "" : value.trim();
    }

    private static String readOrDefault(Properties properties, String key, String fallback) {
        String value = read(properties, key);
        return value.isEmpty() ? fallback : value;
    }

    private static String normalizeEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String normalizeDefault(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim();
    }
}

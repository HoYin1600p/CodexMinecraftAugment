package com.hoyin1600p.cma.replay;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Lists and resolves replays in ReplayMod's replay folder by name. A name is a file name without {@code .mcpr}; it is
 * the only way callers address a replay, so names are validated and always resolved inside the folder.
 */
public final class ReplayLibrary {
    static final String EXTENSION = ".mcpr";
    static final int MAX_NAME_LENGTH = 200;
    private static final String METADATA_ENTRY = "metaData.json";
    private static final long MAX_METADATA_BYTES = 64 * 1024;

    private ReplayLibrary() {
    }

    public static String validateName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("replay name is required");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("replay name is longer than " + MAX_NAME_LENGTH + " characters");
        }
        if (name.contains("/") || name.contains("\\") || name.contains("..") || name.startsWith(".")) {
            throw new IllegalArgumentException("replay name must be a plain file name from replay.list");
        }
        for (int index = 0; index < name.length(); index++) {
            if (Character.isISOControl(name.charAt(index))) {
                throw new IllegalArgumentException("replay name contains control characters");
            }
        }
        return name;
    }

    public static Path resolve(Path folder, String name) {
        validateName(name);
        Path normalizedFolder = folder.toAbsolutePath().normalize();
        Path file = normalizedFolder.resolve(name + EXTENSION).normalize();
        if (!normalizedFolder.equals(file.getParent())) {
            throw new IllegalArgumentException("replay name must resolve inside the replay folder");
        }
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("no replay named '" + name + "' in the replay folder");
        }
        try {
            Path realFolder = normalizedFolder.toRealPath();
            Path realFile = file.toRealPath();
            if (!realFolder.equals(realFile.getParent())) {
                throw new IllegalArgumentException("replay must be inside the replay folder, including symlink targets");
            }
            return realFile;
        } catch (IOException exception) {
            throw new IllegalArgumentException("replay file is unavailable", exception);
        }
    }

    public static Map<String, Object> list(Path folder, String filter, int offset, int limit) throws IOException {
        if (offset < 0 || limit < 1 || limit > ReplayActions.MAX_LIST_LIMIT) {
            throw new IllegalArgumentException("Invalid replay page bounds");
        }
        String needle = filter == null ? "" : filter.toLowerCase(Locale.ROOT);
        List<Path> replays = new ArrayList<>();
        if (Files.isDirectory(folder)) {
            try (Stream<Path> entries = Files.list(folder)) {
                entries.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(EXTENSION))
                        .filter(path -> nameOf(path).toLowerCase(Locale.ROOT).contains(needle))
                        .forEach(replays::add);
            }
        }
        replays.sort(Comparator.comparing(ReplayLibrary::modified).reversed()
                .thenComparing(path -> path.getFileName().toString()));
        List<Map<String, Object>> page = new ArrayList<>();
        for (Path replay : replays.subList(Math.min(offset, replays.size()), (int) Math.min((long) offset + limit, replays.size()))) {
            page.add(describe(replay));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", replays.size());
        result.put("offset", offset);
        result.put("replays", page);
        return result;
    }

    static String nameOf(Path replay) {
        String fileName = replay.getFileName().toString();
        return fileName.substring(0, fileName.length() - EXTENSION.length());
    }

    static Map<String, Object> describe(Path replay) throws IOException {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", nameOf(replay));
        entry.put("bytes", Files.size(replay));
        entry.put("modifiedAt", Files.getLastModifiedTime(replay).toInstant().toString());
        try {
            JsonObject metadata = readMetadata(replay);
            if (metadata != null) {
                putInt(entry, "durationMs", metadata, "duration");
                putString(entry, "serverName", metadata, "serverName");
                putString(entry, "mcVersion", metadata, "mcversion");
                if (metadata.has("singleplayer")) {
                    entry.put("singleplayer", metadata.get("singleplayer").getAsBoolean());
                }
                if (metadata.has("date")) {
                    entry.put("recordedAt", Instant.ofEpochMilli(metadata.get("date").getAsLong()).toString());
                }
            } else {
                entry.put("metadataError", "no " + METADATA_ENTRY);
            }
        } catch (IOException | RuntimeException exception) {
            entry.put("metadataError", exception.getClass().getSimpleName() + ": " + exception.getMessage());
        }
        return entry;
    }

    private static JsonObject readMetadata(Path replay) throws IOException {
        try (ZipFile zip = new ZipFile(replay.toFile())) {
            ZipEntry entry = zip.getEntry(METADATA_ENTRY);
            if (entry == null) {
                return null;
            }
            if (entry.getSize() > MAX_METADATA_BYTES) {
                throw new IOException(METADATA_ENTRY + " is larger than " + MAX_METADATA_BYTES + " bytes");
            }
            try (InputStream input = zip.getInputStream(entry)) {
                byte[] bytes = input.readNBytes((int) MAX_METADATA_BYTES + 1);
                if (bytes.length > MAX_METADATA_BYTES) throw new IOException("Replay metadata exceeds the size limit");
                JsonElement root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
                return root.isJsonObject() ? root.getAsJsonObject() : null;
            }
        }
    }

    private static void putInt(Map<String, Object> entry, String key, JsonObject metadata, String field) {
        if (metadata.has(field) && metadata.get(field).isJsonPrimitive()) {
            entry.put(key, metadata.get(field).getAsInt());
        }
    }

    private static void putString(Map<String, Object> entry, String key, JsonObject metadata, String field) {
        if (metadata.has(field) && metadata.get(field).isJsonPrimitive()) {
            entry.put(key, metadata.get(field).getAsString());
        }
    }

    private static long modified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException exception) {
            return 0L;
        }
    }
}

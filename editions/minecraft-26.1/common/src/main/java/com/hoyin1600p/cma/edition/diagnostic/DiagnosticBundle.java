package com.hoyin1600p.cma.edition.diagnostic;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Fixed diagnostic inputs only, with bounded collection and no caller-selected filesystem paths. */
public final class DiagnosticBundle {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static final long MAX_FILE_BYTES = 1_048_576;
    private static final long MAX_CONFIG_BYTES = 16 * MAX_FILE_BYTES;
    private static final Set<String> CONFIG_HINTS = Set.of("cma", "iris", "oculus", "sodium", "embeddium",
            "distanthorizons", "distant_horizons", "options");
    private DiagnosticBundle() { }

    public static String safeName(String name) {
        String value = name == null || name.isBlank() ? "diagnostic" : name.trim();
        value = value.replaceAll("[^A-Za-z0-9._-]", "_");
        return value.substring(0, Math.min(80, value.length()));
    }

    public static boolean selectedConfig(String relative) {
        String lower = relative.replace('\\', '/').toLowerCase(Locale.ROOT);
        if (lower.contains("token") || lower.contains("password") || lower.contains("secret") || lower.contains("credential")) return false;
        for (String category : List.of("audit", "diagnostics", "observations", "plans", "runtime")) {
            if (lower.startsWith("cma/" + category + "/")) return false;
        }
        return CONFIG_HINTS.stream().anyMatch(lower::contains);
    }

    public static Path write(Path game, Path runtime, String name, Map<String, Object> snapshot,
                             List<Map<String, Object>> loadedMods) throws IOException {
        Path directory = runtime.resolve("diagnostics");
        Files.createDirectories(directory);
        String timestamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC).format(Instant.now());
        Path root = Files.createTempDirectory(directory, timestamp + "-" + safeName(name) + "-");
        List<String> omitted = new ArrayList<>();
        writeJson(root.resolve("diagnostics.json"), snapshot);
        writeJson(root.resolve("thread-dump.json"), DiagnosticsService.threadDump());
        writeJson(root.resolve("mods.json"), modInventory(game, loadedMods, omitted));
        copyConfigs(game, root, omitted);
        Path log = game.resolve("logs/latest.log");
        if (Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(log.getParent())) {
            Files.writeString(root.resolve("latest-log-tail.txt"), BoundedLogTail.read(log, 2000));
        }
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", 1);
        manifest.put("createdAt", Instant.now().toString());
        manifest.put("name", safeName(name));
        manifest.put("directory", root.toString());
        manifest.put("omitted", omitted);
        manifest.put("files", files(root));
        writeJson(root.resolve("manifest.json"), manifest);
        return root;
    }

    private static Map<String, Object> modInventory(Path game, List<Map<String, Object>> loaded, List<String> omitted) throws IOException {
        List<Map<String, Object>> jars = new ArrayList<>();
        Path mods = game.resolve("mods");
        long bytes = 0;
        if (Files.isDirectory(mods, LinkOption.NOFOLLOW_LINKS)) {
            try (var paths = Files.list(mods)) {
                List<Path> candidates = paths.limit(513).toList();
                if (candidates.size() > 512) omitted.add("Mod directory enumeration capped at 512 entries");
                for (Path path : candidates.subList(0, Math.min(512, candidates.size()))) {
                    if (jars.size() >= 512) { omitted.add("Mod inventory capped at 512 files"); break; }
                    String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !(lower.endsWith(".jar") || lower.endsWith(".jar.disabled"))) continue;
                    long size = Files.size(path);
                    if (size > 512 * MAX_FILE_BYTES || bytes + size > 2048 * MAX_FILE_BYTES) {
                        omitted.add("Mod hash size limit: " + path.getFileName()); continue;
                    }
                    bytes += size;
                    jars.add(Map.of("filename", path.getFileName().toString(), "bytes", size,
                            "modifiedAt", Files.getLastModifiedTime(path).toInstant().toString(), "sha256", sha256(path)));
                }
            }
        }
        return Map.of("loadedMods", loaded, "modFiles", jars, "loadedModsComplete", false,
                "limitation", "Loaded versions cover known integrations; complete installed JAR inventory is collected separately.");
    }

    private static void copyConfigs(Path game, Path root, List<String> omitted) throws IOException {
        Path config = game.resolve("config");
        long copied = 0;
        if (Files.isDirectory(config, LinkOption.NOFOLLOW_LINKS)) {
            try (var paths = Files.walk(config, 8)) {
                int inspected = 0;
                for (Path file : paths.limit(4097).toList()) {
                    if (++inspected > 4096) { omitted.add("Config traversal capped at 4096 entries"); break; }
                    Path relative = config.relativize(file);
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !selectedConfig(relative.toString())) continue;
                    long size = Files.size(file);
                    if (size > MAX_FILE_BYTES || copied + size > MAX_CONFIG_BYTES) {
                        omitted.add("Config size limit: " + relative); continue;
                    }
                    Path target = root.resolve("config").resolve(relative);
                    Files.createDirectories(target.getParent());
                    byte[] content = readBounded(file);
                    if (copied + content.length > MAX_CONFIG_BYTES) { omitted.add("Aggregate config size limit: " + relative); continue; }
                    Files.write(target, content, StandardOpenOption.CREATE_NEW);
                    copied += content.length;
                }
            }
        }
        for (String directory : List.of("", "shaderpacks")) {
            Path source = directory.isEmpty() ? game : game.resolve(directory);
            if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) continue;
            try (var paths = Files.list(source)) {
                for (Path file : paths.limit(512).toList()) {
                    String filename = file.getFileName().toString();
                    if (!(directory.isEmpty() ? filename.equals("options.txt")
                            : filename.endsWith(".txt") || filename.endsWith(".properties"))) continue;
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !selectedConfig("options/" + filename)) continue;
                    long size = Files.size(file);
                    if (size > MAX_FILE_BYTES || copied + size > MAX_CONFIG_BYTES) { omitted.add("Config size limit: " + filename); continue; }
                    Path target = root.resolve("config").resolve(directory).resolve(filename);
                    Files.createDirectories(target.getParent());
                    byte[] content = readBounded(file);
                    if (copied + content.length > MAX_CONFIG_BYTES) { omitted.add("Aggregate config size limit: " + filename); continue; }
                    Files.write(target, content, StandardOpenOption.CREATE_NEW);
                    copied += content.length;
                }
            }
        }
        omitted.add("Latest observation image/manifest are not collected by this edition bundle.");
    }

    private static byte[] readBounded(Path path) throws IOException {
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes((int) MAX_FILE_BYTES + 1);
            if (bytes.length > MAX_FILE_BYTES) throw new IOException("Config grew beyond its size limit: " + path.getFileName());
            return bytes;
        }
    }

    private static List<Map<String, Object>> files(Path root) throws IOException {
        List<Map<String, Object>> result = new ArrayList<>();
        try (var paths = Files.walk(root)) {
            for (Path file : paths.filter(Files::isRegularFile).sorted().toList()) {
                result.add(Map.of("path", root.relativize(file).toString().replace('\\', '/'),
                        "bytes", Files.size(file), "sha256", sha256(file)));
            }
        }
        return result;
    }

    private static String sha256(Path path) throws IOException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            long remaining = Math.min(Files.size(path), 512 * MAX_FILE_BYTES);
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while (remaining > 0 && (read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining))) != -1) {
                    digest.update(buffer, 0, read);
                    remaining -= read;
                }
                if (remaining != 0 || input.read() != -1) throw new IOException("File changed size while hashing: " + path.getFileName());
            }
            return HexFormat.of().withUpperCase().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }

    private static void writeJson(Path target, Object value) throws IOException {
        Files.writeString(target, GSON.toJson(value), StandardOpenOption.CREATE_NEW);
    }
}

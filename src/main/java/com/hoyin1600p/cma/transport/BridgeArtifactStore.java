package com.hoyin1600p.cma.transport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

public final class BridgeArtifactStore {
    private static final LinkOption[] NO_FOLLOW = {LinkOption.NOFOLLOW_LINKS};
    private static final int MAX_SCAN_DEPTH = 8;

    private final Map<String, CategoryRoot> roots;
    private final List<Path> auditFiles;
    private final Map<String, ArtifactRef> indexed = new ConcurrentHashMap<>();
    private final int maxArtifactBytes;

    public BridgeArtifactStore(Path gameDirectory, Path runtimeDirectory, int maxArtifactBytes) {
        this(gameDirectory, runtimeDirectory, runtimeDirectory.resolve("audit.jsonl"), maxArtifactBytes);
    }

    public BridgeArtifactStore(
            Path gameDirectory,
            Path runtimeDirectory,
            Path auditLog,
            int maxArtifactBytes
    ) {
        Path game = gameDirectory.toAbsolutePath().normalize();
        Path runtime = runtimeDirectory.toAbsolutePath().normalize();
        Map<String, CategoryRoot> values = new LinkedHashMap<>();
        values.put("diagnostics", new CategoryRoot(
                runtime.resolve("diagnostics"), path -> true
        ));
        values.put("screenshots", new CategoryRoot(
                runtime.resolve("screenshots"), path -> true
        ));
        values.put("observations", new CategoryRoot(
                runtime.resolve("observations").resolve("history"), path -> true
        ));
        values.put("benchmarks", new CategoryRoot(
                runtime.resolve("benchmarks"),
                path -> {
                    String filename = path.getFileName().toString().toLowerCase(Locale.ROOT);
                    return filename.endsWith(".json")
                            || filename.endsWith(".csv")
                            || filename.endsWith(".csv.gz")
                            || filename.endsWith(".json.gz")
                            || filename.endsWith(".html")
                            || filename.endsWith(".jpg")
                            || filename.endsWith(".jpeg");
                }
        ));
        roots = Collections.unmodifiableMap(values);
        auditFiles = List.of(
                auditLog.toAbsolutePath().normalize(),
                runtime.resolve("session.json")
        ).stream().distinct().toList();
        this.maxArtifactBytes = maxArtifactBytes;
    }

    public Set<String> categories() {
        Set<String> categories = new LinkedHashSet<>(roots.keySet());
        categories.add("audit");
        return Collections.unmodifiableSet(categories);
    }

    public List<ArtifactMetadata> list(String category, int limit) throws IOException {
        if (category.equals("audit")) {
            return listAudit(limit);
        }
        CategoryRoot categoryRoot = roots.get(category);
        if (categoryRoot == null) {
            throw new IllegalArgumentException("Unknown artifact category: " + category);
        }
        if (limit < 1 || limit > 512) {
            throw new IllegalArgumentException("Artifact list limit must be between 1 and 512");
        }
        Path root = categoryRoot.root().toAbsolutePath().normalize();
        if (!Files.isDirectory(root, NO_FOLLOW)) {
            return List.of();
        }

        List<Path> paths;
        try (var walk = Files.walk(root, MAX_SCAN_DEPTH)) {
            paths = walk
                    .filter(path -> Files.isRegularFile(path, NO_FOLLOW))
                    .filter(categoryRoot.allowed())
                    .sorted(Comparator.comparingLong(BridgeArtifactStore::lastModifiedMillis).reversed())
                    .limit(limit)
                    .toList();
        }

        List<ArtifactMetadata> result = new ArrayList<>(paths.size());
        for (Path path : paths) {
            Path normalized = path.toAbsolutePath().normalize();
            if (!normalized.startsWith(root)) {
                continue;
            }
            String relative = root.relativize(normalized).toString().replace('\\', '/');
            String id = artifactId(category, relative);
            long bytes = Files.size(normalized);
            ArtifactMetadata metadata = new ArtifactMetadata(
                    id,
                    category,
                    relative,
                    bytes,
                    Instant.ofEpochMilli(lastModifiedMillis(normalized)).toString(),
                    contentType(normalized),
                    bytes <= maxArtifactBytes
            );
            indexed.put(id, new ArtifactRef(category, root, normalized, metadata));
            result.add(metadata);
        }
        return Collections.unmodifiableList(result);
    }

    private List<ArtifactMetadata> listAudit(int limit) throws IOException {
        if (limit < 1 || limit > 512) {
            throw new IllegalArgumentException("Artifact list limit must be between 1 and 512");
        }
        List<Path> paths = auditFiles.stream()
                .filter(path -> Files.isRegularFile(path, NO_FOLLOW))
                .sorted(Comparator.comparingLong(BridgeArtifactStore::lastModifiedMillis).reversed())
                .limit(limit)
                .toList();
        List<ArtifactMetadata> result = new ArrayList<>(paths.size());
        for (Path path : paths) {
            Path normalized = path.toAbsolutePath().normalize();
            Path root = normalized.getParent();
            String relative = normalized.getFileName().toString();
            String id = artifactId("audit", relative);
            long bytes = Files.size(normalized);
            ArtifactMetadata metadata = new ArtifactMetadata(
                    id,
                    "audit",
                    relative,
                    bytes,
                    Instant.ofEpochMilli(lastModifiedMillis(normalized)).toString(),
                    contentType(normalized),
                    bytes <= maxArtifactBytes
            );
            indexed.put(id, new ArtifactRef("audit", root, normalized, metadata));
            result.add(metadata);
        }
        return Collections.unmodifiableList(result);
    }

    public Optional<ArtifactContent> read(String id) throws IOException {
        if (id == null || !id.matches("[A-F0-9]{64}")) {
            throw new IllegalArgumentException("Invalid artifact ID");
        }
        ArtifactRef reference = indexed.get(id);
        if (reference == null) {
            return Optional.empty();
        }
        CategoryRoot categoryRoot = roots.get(reference.category());
        Path root = reference.root().toAbsolutePath().normalize();
        Path path = reference.path().toAbsolutePath().normalize();
        boolean approvedAudit = reference.category().equals("audit")
                && auditFiles.stream().anyMatch(candidate -> candidate.equals(path));
        if ((!approvedAudit && categoryRoot == null)
                || !path.startsWith(root)
                || !Files.isRegularFile(path, NO_FOLLOW)
                || (!approvedAudit && !categoryRoot.allowed().test(path))) {
            indexed.remove(id);
            return Optional.empty();
        }
        long size = Files.size(path);
        if (size > maxArtifactBytes) {
            throw new ArtifactTooLargeException(size, maxArtifactBytes);
        }
        byte[] bytes = Files.readAllBytes(path);
        if (bytes.length > maxArtifactBytes) {
            throw new ArtifactTooLargeException(bytes.length, maxArtifactBytes);
        }
        return Optional.of(new ArtifactContent(reference.metadata(), bytes));
    }

    private static long lastModifiedMillis(Path path) {
        try {
            return Files.getLastModifiedTime(path, NO_FOLLOW).toMillis();
        } catch (IOException exception) {
            return 0L;
        }
    }

    private static String artifactId(String category, String relative) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(category.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(relative.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String contentType(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".json") || name.endsWith(".jsonl")) {
            return "application/json; charset=utf-8";
        }
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (name.endsWith(".png")) {
            return "image/png";
        }
        if (name.endsWith(".zip")) {
            return "application/zip";
        }
        if (name.endsWith(".csv")) {
            return "text/csv; charset=utf-8";
        }
        if (name.endsWith(".gz")) {
            return "application/gzip";
        }
        if (name.endsWith(".txt") || name.endsWith(".log")) {
            return "text/plain; charset=utf-8";
        }
        return "application/octet-stream";
    }

    private record CategoryRoot(Path root, Predicate<Path> allowed) {
    }

    private record ArtifactRef(String category, Path root, Path path, ArtifactMetadata metadata) {
    }

    public record ArtifactMetadata(
            String id,
            String category,
            String relativePath,
            long bytes,
            String modifiedAt,
            String contentType,
            boolean downloadable
    ) {
    }

    public record ArtifactContent(ArtifactMetadata metadata, byte[] bytes) {
        public ArtifactContent {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    public static final class ArtifactTooLargeException extends IOException {
        private static final long serialVersionUID = 1L;

        private final long bytes;
        private final long limit;

        public ArtifactTooLargeException(long bytes, long limit) {
            super("Artifact is " + bytes + " bytes; configured limit is " + limit);
            this.bytes = bytes;
            this.limit = limit;
        }

        public long bytes() {
            return bytes;
        }

        public long limit() {
            return limit;
        }
    }
}

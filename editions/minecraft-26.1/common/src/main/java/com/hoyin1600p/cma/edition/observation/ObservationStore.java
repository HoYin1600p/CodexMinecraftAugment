package com.hoyin1600p.cma.edition.observation;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Locale;
import java.util.Optional;

/** A fixed per-instance observation store; no bridge request selects a filesystem path. */
public final class ObservationStore {
    private static final System.Logger LOGGER = System.getLogger(ObservationStore.class.getName());
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private static final DateTimeFormatter HISTORY_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
            .withZone(ZoneOffset.UTC);
    private static final long MAX_IMAGE_BYTES = 64L * 1024 * 1024;
    private static final long MAX_MANIFEST_BYTES = 4L * 1024 * 1024;
    private static volatile ObservationStore current;

    private final Path directory;

    public ObservationStore(Path runtimeDirectory) {
        directory = runtimeDirectory.toAbsolutePath().normalize().resolve("observations");
    }

    /** Called by the client observation service using EditionRuntimePaths, never by an HTTP request. */
    public static synchronized ObservationStore forRuntime(Path runtimeDirectory) {
        Path expected = runtimeDirectory.toAbsolutePath().normalize().resolve("observations");
        if (current == null || !current.directory.equals(expected)) {
            current = new ObservationStore(runtimeDirectory);
        }
        return current;
    }

    public static Optional<ObservationStore> current() {
        return Optional.ofNullable(current);
    }

    public Path directory() {
        return directory;
    }

    public synchronized Optional<JsonObject> latest() throws IOException {
        Path manifest = directory.resolve("latest.json");
        if (!Files.isRegularFile(manifest)) {
            return Optional.empty();
        }
        if (Files.size(manifest) > MAX_MANIFEST_BYTES) {
            throw new IOException("Observation manifest exceeds its size limit");
        }
        try {
            JsonObject value = JsonParser.parseString(Files.readString(manifest, StandardCharsets.UTF_8)).getAsJsonObject();
            // Validate the fields used by the image route without following manifest-supplied filenames.
            value.get("frameId").getAsLong();
            if (!value.getAsJsonObject("image").get("sha256").getAsString().matches("[a-f0-9]{64}")) {
                throw new IOException("Invalid observation image hash");
            }
            return Optional.of(value);
        } catch (RuntimeException exception) {
            throw new IOException("Invalid observation manifest", exception);
        }
    }

    /** Verify the commit marker against bytes, including replacement races with another process. */
    public synchronized Optional<ObservationImage> readLatestImage() throws IOException {
        for (int attempt = 0; attempt < 3; attempt++) {
            Optional<JsonObject> manifest = latest();
            if (manifest.isEmpty()) {
                return Optional.empty();
            }
            Path image = directory.resolve("latest.jpg");
            if (!Files.isRegularFile(image)) {
                return Optional.empty();
            }
            if (Files.size(image) > MAX_IMAGE_BYTES) {
                throw new ImageTooLargeException();
            }
            byte[] bytes = Files.readAllBytes(image);
            if (bytes.length > MAX_IMAGE_BYTES) {
                throw new ImageTooLargeException();
            }
            String hash = manifest.get().getAsJsonObject("image").get("sha256").getAsString();
            if (hash.equals(ObservationImageEncoder.sha256(bytes))) {
                return Optional.of(new ObservationImage(manifest.get().get("frameId").getAsLong(), hash, bytes));
            }
        }
        throw new IOException("Latest observation manifest and image do not match");
    }

    /** Writes the JPEG first and the manifest last; the returned history path belongs to this frame. */
    public synchronized Path publish(JsonObject snapshot, byte[] jpeg, int historyLimit) throws IOException {
        if (historyLimit < 0 || historyLimit > 10000) {
            throw new IllegalArgumentException("historyLimit must be between 0 and 10000");
        }
        if (jpeg.length > MAX_IMAGE_BYTES) {
            throw new ImageTooLargeException();
        }
        JsonObject latest = snapshot.deepCopy();
        JsonObject image = latest.getAsJsonObject("image");
        String hash = ObservationImageEncoder.sha256(jpeg);
        if (image == null || !hash.equals(image.get("sha256").getAsString())) {
            throw new IllegalArgumentException("Manifest must identify the encoded JPEG bytes");
        }
        image.addProperty("filename", "latest.jpg");
        String basename = String.format(Locale.ROOT, "%012d-%s", latest.get("frameId").getAsLong(),
                HISTORY_TIME.format(Instant.parse(latest.get("capturedAt").getAsString())));
        byte[] manifest = GSON.toJson(latest).getBytes(StandardCharsets.UTF_8);
        if (manifest.length > MAX_MANIFEST_BYTES) {
            throw new IOException("Observation manifest exceeds its size limit");
        }
        Path frameImage = directory.resolve("latest.jpg");
        long imageWriteStarted = System.nanoTime();
        if (historyLimit > 0) {
            frameImage = directory.resolve("history").resolve(basename + ".jpg");
            atomicWrite(frameImage, jpeg);
        }
        atomicWrite(directory.resolve("latest.jpg"), jpeg);
        JsonObject metrics = latest.getAsJsonObject("metrics");
        if (metrics != null) {
            metrics.addProperty("imageWriteMilliseconds", (System.nanoTime() - imageWriteStarted) / 1_000_000.0);
            if (latest.has("monotonicNanos")) {
                metrics.addProperty("elapsedBeforeManifestMilliseconds",
                        (System.nanoTime() - latest.get("monotonicNanos").getAsLong()) / 1_000_000.0);
            }
            manifest = GSON.toJson(latest).getBytes(StandardCharsets.UTF_8);
            if (manifest.length > MAX_MANIFEST_BYTES) throw new IOException("Observation manifest exceeds its size limit");
        }
        if (historyLimit > 0) {
            JsonObject historical = latest.deepCopy();
            historical.getAsJsonObject("image").addProperty("filename", basename + ".jpg");
            atomicWrite(frameImage.resolveSibling(basename + ".json"),
                    GSON.toJson(historical).getBytes(StandardCharsets.UTF_8));
        }
        atomicWrite(directory.resolve("latest.json"), manifest);
        try {
            trimHistory(historyLimit);
        } catch (IOException exception) {
            LOGGER.log(System.Logger.Level.WARNING, "Unable to trim observation history", exception);
        }
        return frameImage;
    }

    private void trimHistory(int limit) throws IOException {
        Path history = directory.resolve("history");
        if (!Files.isDirectory(history)) {
            return;
        }
        try (var entries = Files.list(history)) {
            var manifests = entries.filter(path -> path.getFileName().toString().matches("[0-9]+-[0-9]{8}-[0-9]{6}-[0-9]{3}\\.json"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString())).toList();
            for (int index = 0; index < manifests.size() - limit; index++) {
                Path manifest = manifests.get(index);
                String name = manifest.getFileName().toString();
                Files.deleteIfExists(manifest);
                Files.deleteIfExists(manifest.resolveSibling(name.substring(0, name.length() - 5) + ".jpg"));
            }
        }
    }

    private static void atomicWrite(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName() + ".tmp-", "");
        try {
            Files.write(temporary, bytes);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public record ObservationImage(long frameId, String sha256, byte[] bytes) {
        public ObservationImage {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    public static final class ImageTooLargeException extends IOException {
        private static final long serialVersionUID = 1L;

        public ImageTooLargeException() {
            super("Observation image exceeds the 64 MiB transfer limit");
        }
    }
}

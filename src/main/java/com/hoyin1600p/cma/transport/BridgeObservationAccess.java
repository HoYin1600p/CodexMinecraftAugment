package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.observation.ObservationSnapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Supplier;

public final class BridgeObservationAccess {
    private final Supplier<ObservationSnapshot> latest;
    private final Path imagePath;
    private final int maxArtifactBytes;

    public BridgeObservationAccess(
            Supplier<ObservationSnapshot> latest,
            Path outputDirectory,
            int maxArtifactBytes
    ) {
        this.latest = latest;
        this.imagePath = outputDirectory.toAbsolutePath().normalize().resolve("latest.jpg");
        this.maxArtifactBytes = maxArtifactBytes;
    }

    public Optional<ObservationSnapshot> latest() {
        return Optional.ofNullable(latest.get());
    }

    public Optional<ObservationImage> readLatestImage() throws IOException {
        for (int attempt = 0; attempt < 3; attempt++) {
            ObservationSnapshot before = latest.get();
            if (before == null || before.image() == null) {
                return Optional.empty();
            }
            if (!Files.isRegularFile(imagePath, LinkOption.NOFOLLOW_LINKS)) {
                return Optional.empty();
            }
            long size = Files.size(imagePath);
            if (size > maxArtifactBytes) {
                throw new BridgeArtifactStore.ArtifactTooLargeException(size, maxArtifactBytes);
            }
            byte[] bytes = Files.readAllBytes(imagePath);
            if (bytes.length > maxArtifactBytes) {
                throw new BridgeArtifactStore.ArtifactTooLargeException(bytes.length, maxArtifactBytes);
            }
            ObservationSnapshot after = latest.get();
            if (after == null || before.frameId() != after.frameId()) {
                continue;
            }
            String hash = sha256(bytes);
            if (!hash.equalsIgnoreCase(before.image().sha256())) {
                if (attempt < 2) {
                    continue;
                }
                throw new IOException("Latest observation image did not match its manifest SHA-256");
            }
            return Optional.of(new ObservationImage(
                    before.frameId(),
                    before.capturedAt(),
                    hash,
                    before.image().width(),
                    before.image().height(),
                    bytes
            ));
        }
        throw new IOException("Latest observation changed repeatedly while it was being read");
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().withUpperCase().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes)
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public record ObservationImage(
            long frameId,
            String capturedAt,
            String sha256,
            int width,
            int height,
            byte[] bytes
    ) {
        public ObservationImage {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }
}

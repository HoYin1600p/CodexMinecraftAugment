package com.hoyin1600p.cma.transport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;

public final class BridgeTokenStore {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<PosixFilePermission> OWNER_ONLY = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );

    private final Path path;

    public BridgeTokenStore(Path configDirectory) {
        this.path = configDirectory.resolve("bridge-token.txt").toAbsolutePath().normalize();
    }

    public synchronized String loadOrCreate() throws IOException {
        if (Files.isRegularFile(path)) {
            return readValidated();
        }
        Files.createDirectories(path.getParent());
        String token = generate();
        writeAtomically(token);
        return token;
    }

    public synchronized String rotate() throws IOException {
        Files.createDirectories(path.getParent());
        String token = generate();
        writeAtomically(token);
        return token;
    }

    public Path path() {
        return path;
    }

    public static String fingerprint(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String hash = HexFormat.of().withUpperCase().formatHex(
                    digest.digest(token.getBytes(StandardCharsets.UTF_8))
            );
            return hash.substring(0, 16);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String readValidated() throws IOException {
        String token = Files.readString(path, StandardCharsets.UTF_8).trim();
        if (!token.matches("[A-Za-z0-9_-]{43}")) {
            throw new IOException("CMA bridge token file is malformed: " + path);
        }
        applyOwnerOnlyPermissions();
        return token;
    }

    private void writeAtomically(String token) throws IOException {
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        Files.deleteIfExists(temporary);
        if (supportsPosixPermissions()) {
            // Create the secret owner-only so it is never readable by others under a permissive umask.
            Files.createFile(temporary, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
        }
        Files.writeString(
                temporary,
                token + System.lineSeparator(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
        );
        try {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
        }
        applyOwnerOnlyPermissions();
    }

    private void applyOwnerOnlyPermissions() throws IOException {
        // Windows inherits ACLs from config/cma. POSIX platforms must end with an explicit 0600 mode.
        if (supportsPosixPermissions()) {
            Files.setPosixFilePermissions(path, OWNER_ONLY);
        }
    }

    private boolean supportsPosixPermissions() {
        return path.getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    private static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}

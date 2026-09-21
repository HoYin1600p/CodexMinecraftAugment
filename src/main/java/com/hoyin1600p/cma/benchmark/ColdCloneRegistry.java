package com.hoyin1600p.cma.benchmark;

import com.hoyin1600p.cma.runtime.CmaRuntimePaths;
import java.nio.file.*;
import java.io.IOException;

final class ColdCloneRegistry {
    static void claim(Path registry, Path worldClone) throws IOException {
        Files.createDirectories(registry);
        Path marker = registry.resolve(CmaRuntimePaths.instanceKey(worldClone.toRealPath()) + ".used");
        try {
            Files.writeString(marker, "Cold benchmark clone consumed at " + java.time.Instant.now(), StandardOpenOption.CREATE_NEW);
        } catch (FileAlreadyExistsException exception) {
            throw new IOException("This world clone was already used for a cold benchmark; create a new clone directory", exception);
        }
    }
}

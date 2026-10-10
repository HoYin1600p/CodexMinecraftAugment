package com.hoyin1600p.cma.edition.actions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameTargetPolicyTest {
    private static final Path ACTIONS_SOURCE = Path.of("common", "src", "main", "java", "com", "hoyin1600p", "cma", "edition", "actions");

    @Test
    void actionsTargetLikeTheCrosshairInsteadOfAVanillaPick() throws IOException {
        Path actionsDirectory = findActionsDirectory();
        List<String> vanillaPicks;
        try (Stream<Path> sources = Files.list(actionsDirectory)) {
            vanillaPicks = sources
                .filter(path -> path.toString().endsWith(".java"))
                .filter(path -> !path.getFileName().toString().equals("GameTarget.java"))
                .filter(path -> read(path).contains(".pick("))
                .map(path -> path.getFileName().toString())
                .toList();
        }
        assertEquals(List.of(), vanillaPicks,
            "Actions must target through GameTarget.current, which includes entities and mod crosshair retargeting");
        assertTrue(read(actionsDirectory.resolve("GameTarget.java")).contains("minecraft.gameRenderer.pick("));
    }

    private static Path findActionsDirectory() {
        for (Path directory = Path.of("").toAbsolutePath(); directory != null; directory = directory.getParent()) {
            Path candidate = directory.resolve(ACTIONS_SOURCE);
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Cannot find " + ACTIONS_SOURCE + " above " + Path.of("").toAbsolutePath());
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read " + path, exception);
        }
    }
}

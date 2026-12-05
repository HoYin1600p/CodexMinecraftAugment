package com.hoyin1600p.cma;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class HandbookTestSupport {
    private static final Path ROUTER_PATH = Path.of("CMA_AGENT_HANDBOOK.md");
    private static final Path CHAPTERS_DIR = Path.of("docs/handbook");

    private HandbookTestSupport() {
    }

    public static String readRouter() throws IOException {
        return Files.readString(ROUTER_PATH);
    }

    public static List<Path> chapterPaths() throws IOException {
        assertTrue(Files.isDirectory(CHAPTERS_DIR), "Missing split handbook directory: " + CHAPTERS_DIR);
        try (Stream<Path> stream = Files.list(CHAPTERS_DIR)) {
            List<Path> chapters = stream
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".md"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
            assertFalse(chapters.isEmpty(), "Expected handbook chapter markdown files under " + CHAPTERS_DIR);
            return chapters;
        }
    }

    public static void assertAllChaptersLinkedFromRouter() throws IOException {
        String router = readRouter();
        for (Path chapter : chapterPaths()) {
            String rel = "docs/handbook/" + chapter.getFileName();
            assertTrue(router.contains(rel), () -> "CMA_AGENT_HANDBOOK.md does not link chapter: " + rel);
        }
    }

    public static String readFullHandbook() throws IOException {
        StringBuilder combined = new StringBuilder(readRouter());
        for (Path chapter : chapterPaths()) {
            combined.append('\n').append(Files.readString(chapter));
        }
        return combined.toString();
    }
}

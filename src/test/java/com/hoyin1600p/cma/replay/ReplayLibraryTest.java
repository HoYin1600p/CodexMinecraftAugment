package com.hoyin1600p.cma.replay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplayLibraryTest {
    @TempDir
    Path folder;

    @Test
    void rejectsNamesThatCouldLeaveTheReplayFolder() {
        for (String name : List.of("", " ", "../secret", "a/b", "a\\b", ".hidden", "x..y", "bad\u0000name",
                "x".repeat(ReplayLibrary.MAX_NAME_LENGTH + 1))) {
            assertThrows(IllegalArgumentException.class, () -> ReplayLibrary.validateName(name), name);
        }
        assertEquals("2026_10_10_18_35_55", ReplayLibrary.validateName("2026_10_10_18_35_55"));
    }

    @Test
    void resolvesOnlyExistingReplaysInsideTheFolder() throws IOException {
        Path replay = writeReplay("2026_10_10_18_35_55", "{\"duration\":110000}");
        assertEquals(replay.toAbsolutePath().normalize(), ReplayLibrary.resolve(folder, "2026_10_10_18_35_55"));
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> ReplayLibrary.resolve(folder, "absent"));
        assertTrue(missing.getMessage().contains("no replay named 'absent'"), missing.getMessage());
    }

    @Test
    void listsReplaysNewestFirstWithMetadataAndPaging() throws IOException {
        Path older = writeReplay("older", "{\"duration\":5000,\"serverName\":\"Survival\",\"singleplayer\":false,"
                + "\"date\":1791590400000,\"mcversion\":\"1.18.2\"}");
        Path newer = writeReplay("newer", "{\"duration\":110000,\"serverName\":\"New World\",\"singleplayer\":true}");
        Files.setLastModifiedTime(older, FileTime.fromMillis(1_000_000L));
        Files.setLastModifiedTime(newer, FileTime.fromMillis(2_000_000L));
        Files.writeString(folder.resolve("notes.txt"), "not a replay");

        Map<String, Object> page = ReplayLibrary.list(folder, "", 0, 10);
        assertEquals(2, page.get("total"));
        List<?> replays = (List<?>) page.get("replays");
        Map<?, ?> first = (Map<?, ?>) replays.get(0);
        Map<?, ?> second = (Map<?, ?>) replays.get(1);
        assertEquals("newer", first.get("name"));
        assertEquals(110000, first.get("durationMs"));
        assertEquals(true, first.get("singleplayer"));
        assertEquals("older", second.get("name"));
        assertEquals("Survival", second.get("serverName"));
        assertEquals("1.18.2", second.get("mcVersion"));
        assertEquals("2026-10-10T00:00:00Z", second.get("recordedAt"));

        Map<String, Object> filtered = ReplayLibrary.list(folder, "OLD", 0, 10);
        assertEquals(1, filtered.get("total"));
        Map<String, Object> paged = ReplayLibrary.list(folder, "", 1, 1);
        assertEquals("older", ((Map<?, ?>) ((List<?>) paged.get("replays")).get(0)).get("name"));
    }

    @Test
    void reportsUnreadableMetadataWithoutFailingTheListing() throws IOException {
        Files.writeString(folder.resolve("broken.mcpr"), "not a zip");
        Map<String, Object> page = ReplayLibrary.list(folder, "", 0, 10);
        Map<?, ?> entry = (Map<?, ?>) ((List<?>) page.get("replays")).get(0);
        assertEquals("broken", entry.get("name"));
        assertTrue(entry.containsKey("metadataError"), entry.toString());
    }

    @Test
    void listsNothingWhenTheFolderDoesNotExist() throws IOException {
        Map<String, Object> page = ReplayLibrary.list(folder.resolve("missing"), "", 0, 10);
        assertEquals(0, page.get("total"));
    }

    private Path writeReplay(String name, String metadata) throws IOException {
        Path replay = folder.resolve(name + ReplayLibrary.EXTENSION);
        try (OutputStream output = Files.newOutputStream(replay); ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("metaData.json"));
            zip.write(metadata.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return replay;
    }
}

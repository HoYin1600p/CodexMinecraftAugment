package com.hoyin1600p.cma.observation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SoundRecorderTest {
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> sounds(Map<String, Object> read) {
        return (List<Map<String, Object>>) read.get("sounds");
    }

    @Test
    void ignoresSoundsUntilStartedAndClearsOnStart() {
        SoundRecorder recorder = SoundRecorder.get();
        recorder.stop();
        recorder.record("minecraft:block.stone.break", "blocks", 1, 2, 3, 1.0F, 0.8F, 40L);
        recorder.start();
        assertEquals(0, sounds(recorder.read(null, null)).size());
        recorder.record("minecraft:block.stone.break", "blocks", 1, 2, 3, 1.0F, 0.8F, 40L);
        Map<String, Object> read = recorder.read(null, null);
        Map<String, Object> entry = sounds(read).get(0);
        assertEquals("minecraft:block.stone.break", entry.get("id"));
        assertEquals("blocks", entry.get("category"));
        assertEquals(1.0D, entry.get("x"));
        assertEquals(3.0D, entry.get("z"));
        assertEquals(0.8F, entry.get("pitch"));
        assertEquals(40L, entry.get("gameTime"));
        recorder.start();
        assertEquals(0, sounds(recorder.read(null, null)).size());
        recorder.stop();
    }

    @Test
    void stopKeepsTheBufferButRecordsNothingMore() {
        SoundRecorder recorder = SoundRecorder.get();
        recorder.start();
        recorder.record("minecraft:ui.button.click", "master", 0, 0, 0, 1.0F, 1.0F, -1L);
        assertFalse((Boolean) recorder.stop().get("recording"));
        recorder.record("minecraft:ui.button.click", "master", 0, 0, 0, 1.0F, 1.0F, -1L);
        assertEquals(1, sounds(recorder.read(null, null)).size());
    }

    @Test
    void filtersByTickAndIdSubstring() {
        SoundRecorder recorder = SoundRecorder.get();
        recorder.start();
        recorder.record("minecraft:block.note_block.harp", "records", 0, 0, 0, 3.0F, 1.0F, 1L);
        long before = (Long) recorder.status().get("tick");
        SoundRecorder.tick();
        SoundRecorder.tick();
        recorder.record("minecraft:BLOCK.STONE.BREAK", "blocks", 0, 0, 0, 1.0F, 1.0F, 2L);
        assertEquals(1, sounds(recorder.read(before + 1, null)).size());
        assertEquals(1, sounds(recorder.read(null, "note_block")).size());
        assertEquals(1, sounds(recorder.read(null, "stone.break")).size());
        assertEquals(0, sounds(recorder.read(before + 1, "note_block")).size());
        recorder.stop();
    }

    @Test
    void ringBufferDropsTheOldestEntries() {
        SoundRecorder recorder = SoundRecorder.get();
        recorder.start();
        for (int index = 0; index < SoundRecorder.CAPACITY + 5; index++) {
            recorder.record("test:sound_" + index, "master", 0, 0, 0, 1.0F, 1.0F, index);
        }
        Map<String, Object> read = recorder.read(null, null);
        assertEquals(SoundRecorder.CAPACITY, sounds(read).size());
        assertEquals(5L, read.get("dropped"));
        assertEquals("test:sound_5", sounds(read).get(0).get("id"));
        assertTrue(recorder.recording());
        recorder.stop();
    }
}

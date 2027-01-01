package com.fkl.hub.agent.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformSystemStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void setPersistsAndClearRemovesEntry() throws Exception {
        Path file = tempDir.resolve("platform-systems.json");
        PlatformSystemStore store = new PlatformSystemStore(file, new ObjectMapper());
        assertTrue(store.snapshot().isEmpty());

        store.set(7L, "nes");
        assertEquals(Map.of(7L, "nes"), store.snapshot());
        assertTrue(Files.isRegularFile(file));
        String json = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"7\""), json);
        assertTrue(json.contains("\"nes\""), json);

        // A fresh store reads back the persisted value.
        PlatformSystemStore reloaded = new PlatformSystemStore(file, new ObjectMapper());
        assertEquals(Map.of(7L, "nes"), reloaded.snapshot());

        reloaded.set(7L, "");
        assertTrue(reloaded.snapshot().isEmpty());
        assertTrue(new PlatformSystemStore(file, new ObjectMapper()).snapshot().isEmpty());
    }

    @Test
    void corruptFileDegradesToEmptyAndRecoversOnWrite() throws Exception {
        Path file = tempDir.resolve("platform-systems.json");
        Files.writeString(file, "{not json", StandardCharsets.UTF_8);
        PlatformSystemStore store = new PlatformSystemStore(file, new ObjectMapper());
        assertTrue(store.snapshot().isEmpty());

        store.set(3L, "snes");
        assertEquals(Map.of(3L, "snes"), new PlatformSystemStore(file, new ObjectMapper()).snapshot());
    }

    @Test
    void snapshotIsImmutableAndIgnoresMalformedEntries() throws Exception {
        Path file = tempDir.resolve("platform-systems.json");
        Files.writeString(file, "{\"platforms\":{\"1\":\"nes\",\"oops\":\"snes\",\"2\":\"\"}}",
                StandardCharsets.UTF_8);
        PlatformSystemStore store = new PlatformSystemStore(file, new ObjectMapper());
        Map<Long, String> snap = store.snapshot();
        assertEquals(Map.of(1L, "nes"), snap);
        assertThrows(UnsupportedOperationException.class, () -> snap.put(9L, "gb"));
    }
}

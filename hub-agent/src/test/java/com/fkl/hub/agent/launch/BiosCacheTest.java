package com.fkl.hub.agent.launch;

import com.fkl.hub.agent.config.HubPaths;
import com.fkl.sdk.model.PlatformBios;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BiosCacheTest {

    private static final String BIOS_JSON = "{\"success\":true,\"platformId\":3,\"systemKey\":\"psx\","
            + "\"hasBiosTable\":true,\"biosRequiredSatisfied\":true,\"missingRequired\":[],\"entries\":["
            + "{\"file\":\"scph5501.bin\",\"desc\":\"US\",\"requirement\":\"conditional\",\"coreOnly\":null,"
            + "\"alias\":null,\"installed\":true,\"sizeBytes\":4,\"fileId\":\"f-bios\"},"
            + "{\"file\":\"scph1001.bin\",\"desc\":\"Old US\",\"requirement\":\"unspecified\",\"coreOnly\":null,"
            + "\"alias\":null,\"installed\":true,\"sizeBytes\":4,\"fileId\":\"f-bios2\"},"
            + "{\"file\":\"scph5500.bin\",\"desc\":\"JP\",\"requirement\":\"conditional\",\"coreOnly\":null,"
            + "\"alias\":null,\"installed\":false,\"sizeBytes\":null,\"fileId\":null}]}";

    @TempDir
    Path tempDir;

    private FakeFkServer server;
    private HubPaths paths;
    private BiosCache cache;

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeFkServer();
        server.biosJson = BIOS_JSON;
        server.files.put("f-bios", "BISO".getBytes(StandardCharsets.UTF_8));
        server.files.put("f-bios2", "BIS2".getBytes(StandardCharsets.UTF_8));
        paths = new HubPaths(tempDir.resolve("home"));
        paths.ensureDirectories();
        cache = new BiosCache(paths);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void downloadsOnlyWantedInstalledEntriesAndSkipsUpToDateCopies() throws Exception {
        PlatformBios bios = server.client().platformBios(3);
        Map<String, Path> result = cache.ensureCached(server.client(), "psx", bios,
                List.of("scph5501.bin", "missing.bin"), null);
        Path cached = paths.biosCacheDir().resolve("psx").resolve("scph5501.bin").toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(cached));
        assertEquals("BISO", Files.readString(cached, StandardCharsets.UTF_8));
        assertEquals(cached, result.get("scph5501.bin"));
        assertEquals(1, server.hits("f-bios"));
        assertEquals(0, server.hits("f-bios2"));
        assertFalse(Files.exists(paths.biosCacheDir().resolve("psx").resolve("missing.bin")));

        // Second call: cached size matches, no new download.
        cache.ensureCached(server.client(), "psx", bios, List.of("scph5501.bin"), null);
        assertEquals(1, server.hits("f-bios"));

        // Another wanted file is fetched on demand.
        cache.ensureCached(server.client(), "psx", bios, List.of("scph1001.bin"), null);
        assertEquals(1, server.hits("f-bios2"));
        assertTrue(cache.listCached("psx").containsKey("scph1001.bin"));
        assertEquals(Set.of("scph5501.bin", "scph1001.bin"), cache.listCached("psx").keySet());
    }

    @Test
    void listCachedIgnoresPartialDownloads() throws Exception {
        files("scph5501.bin.part", "partial");
        files("scph5501.bin.part.meta", "{}");
        files("scph1001.bin", "bios");
        assertEquals(Set.of("scph1001.bin"), cache.listCached("psx").keySet());
        assertTrue(cache.listCached("nes").isEmpty());
        assertTrue(BiosCache.scanDir(tempDir.resolve("does-not-exist")).isEmpty());
    }

    private void files(String name, String content) throws Exception {
        Path dir = paths.biosCacheDir().resolve("psx");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name), content, StandardCharsets.UTF_8);
    }
}

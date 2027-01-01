package com.fkl.hub.agent.launch;

import com.fkl.hub.agent.config.HubPaths;
import com.fkl.sdk.model.GameDetail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GameCacheTest {

    @TempDir
    Path tempDir;

    private FakeFkServer server;
    private HubPaths paths;
    private GameCache cache;

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeFkServer();
        paths = new HubPaths(tempDir.resolve("home"));
        paths.ensureDirectories();
        cache = new GameCache(paths);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private Path gameDir(long gameId) {
        return paths.romCacheDir().resolve("p3").resolve(String.valueOf(gameId)).toAbsolutePath().normalize();
    }

    @Test
    void keepsOriginalFileNameAndSkipsUpToDateFilesOnSecondRun() throws Exception {
        server.setGame(201, "My Game", 3, "psx");
        server.manifestJson = "{\"success\":true,\"gameId\":201,\"version\":\"\",\"versionLabel\":\"Original\","
                + "\"multiFile\":false,\"files\":[{\"fileId\":\"f-rom\",\"role\":\"main\","
                + "\"fileName\":\"My Game (USA).cue\",\"relativePath\":\"My Game (USA).cue\","
                + "\"sizeBytes\":4,\"modifiedAt\":1700000000000,\"md5\":null,\"crc32\":null}]}";
        GameDetail detail = server.client().game(201);

        GameCache.CachedGame first = cache.prepare(server.client(), detail, null, null);
        assertEquals(201L, first.gameId());
        assertEquals("My Game", first.name());
        assertEquals(3L, first.platformId());
        assertEquals("psx", first.systemKey());
        assertFalse(first.multiFile());
        assertFalse(first.allSkipped());
        Path expected = gameDir(201).resolve("My Game (USA).cue");
        assertEquals(expected, first.romFile());
        assertEquals(List.of(expected), first.files());
        assertTrue(Files.isRegularFile(expected));
        assertEquals("ROM!", Files.readString(expected, StandardCharsets.UTF_8));
        assertEquals(1, server.hits("f-rom"));

        // Unchanged manifest: local file matches size + modifiedAt, so no new download happens.
        GameCache.CachedGame second = cache.prepare(server.client(), detail, null, null);
        assertTrue(second.allSkipped());
        assertEquals(expected, second.romFile());
        assertEquals(1, server.hits("f-rom"));
    }

    @Test
    void passesRequestedVersionToManifest() throws Exception {
        server.setGame(202, "CHD Game", 3, "psx");
        server.manifestJson = "{\"success\":true,\"gameId\":202,\"version\":\"chd\",\"versionLabel\":\"CHD\","
                + "\"multiFile\":false,\"files\":[{\"fileId\":\"f-rom\",\"role\":\"main\","
                + "\"fileName\":\"game.chd\",\"relativePath\":\"game.chd\","
                + "\"sizeBytes\":4,\"modifiedAt\":1700000000000}]}";
        GameDetail detail = server.client().game(202);

        GameCache.CachedGame cached = cache.prepare(server.client(), detail, "chd", null);
        assertEquals("chd", cached.version());
        assertTrue(server.lastVersionQuery != null && server.lastVersionQuery.contains("version=chd"));
        assertEquals("game.chd", cached.romFile().getFileName().toString());

        cache.prepare(server.client(), detail, "  ", null);
        assertFalse(server.lastVersionQuery != null && server.lastVersionQuery.contains("version="));
    }

    @Test
    void multiDiscManifestGeneratesPlaylist() throws Exception {
        server.setGame(203, "Two Discs", 3, "psx");
        server.files.put("f-d2", "DSC2".getBytes(StandardCharsets.UTF_8));
        server.manifestJson = "{\"success\":true,\"gameId\":203,\"version\":\"\",\"versionLabel\":\"Original\","
                + "\"multiFile\":true,\"files\":["
                + "{\"fileId\":\"f-rom\",\"role\":\"main\",\"fileName\":\"Two Discs (Disc 1).cue\","
                + "\"relativePath\":\"Two Discs (Disc 1).cue\",\"sizeBytes\":4,\"modifiedAt\":1700000000000},"
                + "{\"fileId\":\"f-d2\",\"role\":\"disc\",\"fileName\":\"Two Discs (Disc 2).cue\","
                + "\"relativePath\":\"Two Discs (Disc 2).cue\",\"sizeBytes\":4,\"modifiedAt\":1700000000000}]}";
        GameDetail detail = server.client().game(203);

        GameCache.CachedGame cached = cache.prepare(server.client(), detail, null, null);
        assertTrue(cached.multiFile());
        Path m3u = gameDir(203).resolve("Two Discs (Disc 1).m3u");
        assertEquals(m3u, cached.romFile());
        assertEquals("Two Discs (Disc 1).cue\nTwo Discs (Disc 2).cue\n",
                Files.readString(m3u, StandardCharsets.UTF_8));
        assertEquals(List.of(gameDir(203).resolve("Two Discs (Disc 1).cue"),
                gameDir(203).resolve("Two Discs (Disc 1).cue").resolveSibling("Two Discs (Disc 2).cue")),
                cached.files());
        assertEquals("ROM!", Files.readString(cached.files().get(0), StandardCharsets.UTF_8));
        assertEquals("DSC2", Files.readString(cached.files().get(1), StandardCharsets.UTF_8));
        assertEquals(1, server.hits("f-rom"));
        assertEquals(1, server.hits("f-d2"));
    }

    @Test
    void duplicateBaseNamesUseRelativePathDirectories() throws Exception {
        server.setGame(204, "Dup", 3, "psx");
        server.files.put("f-d1", "D1!!".getBytes(StandardCharsets.UTF_8));
        server.files.put("f-d2", "D2!!".getBytes(StandardCharsets.UTF_8));
        server.manifestJson = "{\"success\":true,\"gameId\":204,\"version\":\"\",\"versionLabel\":\"Original\","
                + "\"multiFile\":true,\"files\":["
                + "{\"fileId\":\"f-d1\",\"role\":\"main\",\"fileName\":\"disc.bin\","
                + "\"relativePath\":\"cd1/disc.bin\",\"sizeBytes\":4,\"modifiedAt\":1700000000000},"
                + "{\"fileId\":\"f-d2\",\"role\":\"disc\",\"fileName\":\"disc.bin\","
                + "\"relativePath\":\"cd2/disc.bin\",\"sizeBytes\":4,\"modifiedAt\":1700000000000}]}";
        GameDetail detail = server.client().game(204);

        GameCache.CachedGame cached = cache.prepare(server.client(), detail, null, null);
        assertTrue(cached.multiFile());
        assertEquals(gameDir(204).resolve("cd1").resolve("disc.bin"), cached.files().get(0));
        assertEquals(gameDir(204).resolve("cd2").resolve("disc.bin"), cached.files().get(1));
        Path m3u = gameDir(204).resolve("disc.m3u");
        assertEquals(m3u, cached.romFile());
        assertEquals("cd1/disc.bin\ncd2/disc.bin\n", Files.readString(m3u, StandardCharsets.UTF_8));
    }

    @Test
    void pathTraversalInFileNamesStaysInsideGameDirectory() throws Exception {
        server.setGame(206, "Evil", 3, "psx");
        server.manifestJson = "{\"success\":true,\"gameId\":206,\"version\":\"\",\"versionLabel\":\"Original\","
                + "\"multiFile\":false,\"files\":[{\"fileId\":\"f-rom\",\"role\":\"main\","
                + "\"fileName\":\"..\\\\..\\\\evil.cue\",\"relativePath\":\"../../evil.cue\","
                + "\"sizeBytes\":4,\"modifiedAt\":1700000000000}]}";
        GameDetail detail = server.client().game(206);

        GameCache.CachedGame cached = cache.prepare(server.client(), detail, null, null);
        assertEquals(gameDir(206).resolve("evil.cue"), cached.romFile());
        assertTrue(cached.romFile().startsWith(paths.romCacheDir()));
    }

    @Test
    void emptyManifestFailsWithLaunchFailed() throws Exception {
        server.setGame(205, "Empty", 3, "psx");
        server.manifestJson = "{\"success\":true,\"gameId\":205,\"version\":\"\",\"versionLabel\":\"Original\","
                + "\"multiFile\":false,\"files\":[]}";
        GameDetail detail = server.client().game(205);
        LaunchException ex = assertThrows(LaunchException.class,
                () -> cache.prepare(server.client(), detail, null, null));
        assertEquals(LaunchException.LAUNCH_FAILED, ex.code());
    }
}

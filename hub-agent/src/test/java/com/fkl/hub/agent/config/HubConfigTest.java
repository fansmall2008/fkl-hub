package com.fkl.hub.agent.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HubConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void defaultsWhenFileMissing() {
        HubConfig config = HubConfig.load(tempDir.resolve("missing.properties"));
        assertEquals("", config.getFkUrl());
        assertEquals("", config.getFkDeviceId());
        assertEquals("", config.getFkDeviceName());
        assertEquals(HubConfig.DEFAULT_HEARTBEAT_SECONDS, config.getFkHeartbeatSeconds());
        assertEquals("", config.getRetroArchPath());
        assertEquals("", config.getRetroArchConfigDir());
        assertEquals("", config.getRetroArchCoresDir());
        assertEquals("", config.getRetroArchExtraArgs());
        assertTrue(config.isBigScreenFullscreen());
        assertFalse(config.isBigScreenAutoStart());
        assertEquals("default", config.getBigScreenTheme());
        assertEquals("", config.getBigScreenSystems());
    }

    @Test
    void saveAndLoadRoundTrip() throws IOException {
        Path file = tempDir.resolve("hub.properties");
        HubConfig config = new HubConfig();
        config.setFkUrl("http://127.0.0.1:8080/");
        config.setFkDeviceId("dev_0123");
        config.setFkDeviceName("书房 PC");
        config.setFkHeartbeatSeconds(45);
        config.setRetroArchPath("C:\\RetroArch-Win64\\retroarch.exe");
        config.setRetroArchConfigDir("C:\\RetroArch-Win64");
        config.setRetroArchCoresDir("C:\\RetroArch-Win64\\cores");
        config.setRetroArchExtraArgs("--fullscreen --verbose");
        config.setBigScreenFullscreen(false);
        config.setBigScreenAutoStart(true);
        config.setBigScreenTheme("neon");
        config.setBigScreenSystems("psx,nes,snes");
        config.save(file);

        HubConfig loaded = HubConfig.load(file);
        assertEquals("http://127.0.0.1:8080/", loaded.getFkUrl());
        assertEquals("dev_0123", loaded.getFkDeviceId());
        assertEquals("书房 PC", loaded.getFkDeviceName());
        assertEquals(45, loaded.getFkHeartbeatSeconds());
        assertEquals("C:\\RetroArch-Win64\\retroarch.exe", loaded.getRetroArchPath());
        assertEquals("C:\\RetroArch-Win64", loaded.getRetroArchConfigDir());
        assertEquals("C:\\RetroArch-Win64\\cores", loaded.getRetroArchCoresDir());
        assertEquals("--fullscreen --verbose", loaded.getRetroArchExtraArgs());
        assertFalse(loaded.isBigScreenFullscreen());
        assertTrue(loaded.isBigScreenAutoStart());
        assertEquals("neon", loaded.getBigScreenTheme());
        assertEquals("psx,nes,snes", loaded.getBigScreenSystems());
        // No temp file left behind.
        assertFalse(Files.exists(file.resolveSibling("hub.properties.tmp")));
    }

    @Test
    void invalidValuesFallBackToDefaults() throws IOException {
        Path file = tempDir.resolve("broken.properties");
        Files.writeString(file, String.join("\n",
                "fk.heartbeat.seconds=abc",
                "bigscreen.fullscreen=maybe",
                "bigscreen.theme=   ",
                "retroarch.extra.args=  --foo  "
        ), StandardCharsets.UTF_8);
        HubConfig config = HubConfig.load(file);
        assertEquals(HubConfig.DEFAULT_HEARTBEAT_SECONDS, config.getFkHeartbeatSeconds());
        assertTrue(config.isBigScreenFullscreen());
        assertEquals("default", config.getBigScreenTheme());
        assertEquals("--foo", config.getRetroArchExtraArgs());
    }

    @Test
    void heartbeatSecondsAreClamped() {
        HubConfig config = new HubConfig();
        config.setFkHeartbeatSeconds(1);
        assertEquals(HubConfig.MIN_HEARTBEAT_SECONDS, config.getFkHeartbeatSeconds());
        config.setFkHeartbeatSeconds(99999);
        assertEquals(HubConfig.MAX_HEARTBEAT_SECONDS, config.getFkHeartbeatSeconds());
        config.setFkHeartbeatSeconds(60);
        assertEquals(60, config.getFkHeartbeatSeconds());
    }

    @Test
    void hubPathsLayout() throws IOException {
        HubPaths paths = new HubPaths(tempDir);
        assertEquals(tempDir.toAbsolutePath().normalize(), paths.home());
        assertEquals(paths.home().resolve("hub.properties"), paths.configFile());
        assertEquals(paths.home().resolve("fk-token.txt"), paths.tokenFile());
        assertEquals(paths.home().resolve("cache"), paths.cacheDir());
        assertEquals(paths.home().resolve("cache").resolve("roms"), paths.romCacheDir());
        assertEquals(paths.home().resolve("cache").resolve("bios"), paths.biosCacheDir());
        assertEquals(paths.home().resolve("cache").resolve("media"), paths.mediaCacheDir());
        assertEquals(paths.home().resolve("logs"), paths.logsDir());

        paths.ensureDirectories();
        assertTrue(Files.isDirectory(paths.romCacheDir()));
        assertTrue(Files.isDirectory(paths.biosCacheDir()));
        assertTrue(Files.isDirectory(paths.mediaCacheDir()));
        assertTrue(Files.isDirectory(paths.logsDir()));
    }

    @Test
    void resolveHomePrefersCliArgument() {
        Path cli = tempDir.resolve("cli-home");
        assertEquals(cli.toAbsolutePath().normalize(), HubPaths.resolveHome(cli.toString()));
    }
}

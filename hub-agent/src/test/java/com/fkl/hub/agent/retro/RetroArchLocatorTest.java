package com.fkl.hub.agent.retro;

import com.fkl.hub.agent.config.HubConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetroArchLocatorTest {

    @TempDir
    Path tempDir;

    @Test
    void parsesRetroArchConfigValues() {
        RetroArchConfig cfg = RetroArchConfig.parse(String.join("\n",
                "# a comment",
                "libretro_directory = \"/opt/retroarch/cores\"",
                "libretro_info_path = \":/info\"  ",
                "system_directory = \"~/retroarch/system\"",
                "video_fullscreen = \"false\" # trailing comment",
                "malformed line without equals"
        ), tempDir);
        assertEquals(Path.of("/opt/retroarch/cores").toAbsolutePath().normalize(),
                cfg.libretroDirectory().orElseThrow());
        assertEquals(tempDir.resolve("info").toAbsolutePath().normalize(), cfg.libretroInfoPath().orElseThrow());
        assertEquals(Path.of(System.getProperty("user.home"), "retroarch", "system").toAbsolutePath().normalize(),
                cfg.systemDirectory().orElseThrow());
        assertEquals("false", cfg.get("video_fullscreen").orElseThrow());
        assertTrue(cfg.get("missing").isEmpty());
    }

    @Test
    void expandSupportsTildeAndColonPrefixes() {
        assertEquals(tempDir.resolve("cores").toAbsolutePath().normalize(),
                RetroArchConfig.expand(":cores", tempDir));
        assertEquals(Path.of("/opt/cores").toAbsolutePath().normalize(),
                RetroArchConfig.expand("/opt/cores", tempDir));
        assertEquals(tempDir.resolve("cores").toAbsolutePath().normalize(),
                RetroArchConfig.expand("$cores", tempDir));
        assertEquals(Path.of(System.getProperty("user.home"), "x").toAbsolutePath().normalize(),
                RetroArchConfig.expand("~/x", tempDir));
        assertNull(RetroArchConfig.expand("   ", tempDir));
    }

    @Test
    void usesExplicitConfigDirAndReadsCfg() throws IOException {
        Path appDir = tempDir.resolve("RetroArch");
        Files.createDirectories(appDir);
        Path exe = appDir.resolve("retroarch.exe");
        Files.writeString(exe, "stub");

        Path cfgDir = tempDir.resolve("cfg");
        Files.createDirectories(cfgDir);
        Path cfgCores = tempDir.resolve("cfg-cores");
        Files.createDirectories(cfgCores);
        Path cfgSystem = tempDir.resolve("cfg-system");
        Files.createDirectories(cfgSystem);
        Files.writeString(cfgDir.resolve("retroarch.cfg"), String.join("\n",
                "libretro_directory = \"::cores\"",
                "system_directory = \"::system\""
        ).replace("::cores", cfgCores.toString().replace("\\", "/"))
                .replace("::system", cfgSystem.toString().replace("\\", "/")));

        HubConfig config = new HubConfig();
        config.setRetroArchPath(exe.toString());
        config.setRetroArchConfigDir(cfgDir.toString());

        RetroArchInstall install = RetroArchLocator.detect(config);
        assertNotNull(install);
        assertEquals(exe.toAbsolutePath().normalize(), install.executable());
        assertEquals(appDir.toAbsolutePath().normalize(), install.appDir());
        assertEquals(cfgDir.toAbsolutePath().normalize(), install.configDir());
        assertEquals(cfgDir.resolve("retroarch.cfg").toAbsolutePath().normalize(), install.configFile());
        assertEquals(cfgCores.toAbsolutePath().normalize(), install.coresDir());
        // info dir falls back to cores dir when libretro_info_path is unset or missing
        assertEquals(cfgCores.toAbsolutePath().normalize(), install.infoDir());
        assertEquals(cfgSystem.toAbsolutePath().normalize(), install.systemDir());
    }

    @Test
    void explicitCoresDirOverrideWins() throws IOException {
        Path exe = tempDir.resolve("retroarch");
        Files.writeString(exe, "stub");
        Path cfgDir = tempDir.resolve("cfg");
        Files.createDirectories(cfgDir);
        Path cfgCores = tempDir.resolve("cfg-cores");
        Files.createDirectories(cfgCores);
        Files.writeString(cfgDir.resolve("retroarch.cfg"),
                "libretro_directory = \"" + cfgCores.toString().replace("\\", "/") + "\"\n");
        Path override = tempDir.resolve("my-cores");
        Files.createDirectories(override);

        HubConfig config = new HubConfig();
        config.setRetroArchPath(exe.toString());
        config.setRetroArchConfigDir(cfgDir.toString());
        config.setRetroArchCoresDir(override.toString());

        RetroArchInstall install = RetroArchLocator.detect(config);
        assertNotNull(install);
        assertEquals(override.toAbsolutePath().normalize(), install.coresDir());
        assertEquals(override.toAbsolutePath().normalize(), install.infoDir());
    }

    @Test
    void configDirCanBeGivenAsDirectoryForExecutablePath() throws IOException {
        Path appDir = tempDir.resolve("portable");
        Files.createDirectories(appDir);
        Path exe = appDir.resolve(RetroArchLocator.executableName());
        Files.writeString(exe, "stub");
        HubConfig config = new HubConfig();
        config.setRetroArchPath(appDir.toString());
        // Executable resolved inside the directory; config dir auto-detected (may vary by OS).
        RetroArchInstall install = RetroArchLocator.detect(config);
        assertNotNull(install);
        assertEquals(exe.toAbsolutePath().normalize(), install.executable());
        assertNotNull(install.coresDir());
        assertEquals("config", install.source());
    }

    @Test
    void missingExplicitPathReturnsNull() {
        HubConfig config = new HubConfig();
        config.setRetroArchPath(tempDir.resolve("no-such-retroarch").toString());
        assertNull(RetroArchLocator.detect(config));
        assertNull(RetroArchLocator.resolveExecutable(tempDir.resolve("nope").toString()));
        assertFalse(Files.exists(tempDir.resolve("no-such-retroarch")));
    }
}

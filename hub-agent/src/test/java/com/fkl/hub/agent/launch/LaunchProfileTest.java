package com.fkl.hub.agent.launch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaunchProfileTest {

    @TempDir
    Path tempDir;

    @Test
    void defaultProfileIsSparseAndUsesDefaultTemplate() {
        LaunchProfile profile = new LaunchProfile();
        assertEquals(LaunchProfile.SCHEMA_VERSION, profile.getSchemaVersion());
        assertEquals(LaunchProfile.DEFAULT_ARGS_TEMPLATE, profile.getProvider().getArgsTemplate());
        assertEquals(LaunchProfile.DEFAULT_ARGS_TEMPLATE, profile.getProvider().effectiveArgsTemplate());
        assertNull(profile.getProvider().getFullscreen());
        assertTrue(profile.getSystems().isEmpty());
        assertTrue(profile.getPlatforms().isEmpty());
        assertTrue(profile.getGames().isEmpty());

        String json = profile.toJson();
        assertTrue(json.contains("\"schemaVersion\" : 1"));
        assertTrue(json.contains("provider"));
        assertFalse(json.contains("\"systems\""));
        assertFalse(json.contains("\"platforms\""));
        assertFalse(json.contains("\"games\""));
        assertTrue(json.endsWith("\n"));
    }

    @Test
    void roundTripKeepsAllLayers() {
        LaunchProfile profile = new LaunchProfile();
        profile.getProvider().setExecutable("C:/RetroArch/retroarch.exe");
        profile.getProvider().setCoresDir("C:/RetroArch/cores");
        profile.getProvider().setFullscreen(false);
        profile.ensureSystem("psx").setCore("pcsx_rearmed");
        profile.ensureSystem("psx").putBios("main", "scph5501.bin");
        profile.ensurePlatform(3).setFullscreen(false);
        profile.ensurePlatform(3).putBios("region", "bios_CD_U.bin,bios_CD_J.bin");
        profile.ensureGame(101).setCore("mednafen_psx_hw");
        profile.ensureGame(101).setExtraArgs("--verbose");

        String json = profile.toJson();
        // Human readable JSON: indented, contains the layer names and BIOS keys.
        assertTrue(json.contains("\"systems\""));
        assertTrue(json.contains("\"platforms\""));
        assertTrue(json.contains("\"games\""));
        assertTrue(json.contains("\"bios\""));
        assertTrue(json.contains("\"main\" : \"scph5501.bin\""));
        assertTrue(json.contains("\n  "));

        LaunchProfile parsed = LaunchProfile.fromJson(json);
        assertEquals("C:/RetroArch/retroarch.exe", parsed.getProvider().getExecutable());
        assertEquals("C:/RetroArch/cores", parsed.getProvider().getCoresDir());
        assertEquals(Boolean.FALSE, parsed.getProvider().getFullscreen());
        assertEquals("pcsx_rearmed", parsed.findSystem("psx").getCore());
        assertEquals("scph5501.bin", parsed.findSystem("psx").getBios().get("main"));
        assertEquals(Boolean.FALSE, parsed.findPlatform(3).getFullscreen());
        assertEquals("bios_CD_U.bin,bios_CD_J.bin", parsed.findPlatform(3).getBios().get("region"));
        assertEquals("mednafen_psx_hw", parsed.findGame(101).getCore());
        assertEquals("--verbose", parsed.findGame(101).getExtraArgs());
        assertNull(parsed.findGame(101).getFullscreen());
        // Game layers never carry BIOS selections.
        assertFalse(json.substring(json.indexOf("\"games\"")).contains("\"bios\""));
    }

    @Test
    void sparseOverridesInheritByOmission() {
        LaunchProfile profile = new LaunchProfile();
        LaunchProfile.Layer platform = profile.ensurePlatform(7);
        platform.setFullscreen(true);
        String json = profile.toJson();
        assertFalse(json.contains("\"systems\""));
        assertTrue(json.contains("\"platforms\""));
        // Only the field that was set is serialized.
        assertTrue(json.contains("\"fullscreen\" : true"));
        assertFalse(json.contains("\"core\" :"));
        assertFalse(json.contains("\"extraArgs\""));
        assertFalse(json.contains("\"bios\""));
    }

    @Test
    void normalizeDropsEmptyLayersAndRestoresDefaults() {
        LaunchProfile profile = new LaunchProfile();
        profile.ensureSystem("nes");
        profile.ensurePlatform(9).setCore("   ");
        profile.ensurePlatform(9).putBios("main", "  ");
        profile.ensureGame(55);
        profile.getProvider().setArgsTemplate("   ");
        profile.normalize();
        assertTrue(profile.getSystems().isEmpty());
        assertTrue(profile.getPlatforms().isEmpty());
        assertTrue(profile.getGames().isEmpty());
        assertEquals(LaunchProfile.DEFAULT_ARGS_TEMPLATE, profile.getProvider().getArgsTemplate());
        assertTrue(profile.removeSystem("nes") == null);
        assertNull(profile.removePlatform(9));
        assertNull(profile.removeGame(55));
    }

    @Test
    void saveAndLoadPersistPrettyJson() throws Exception {
        Path file = tempDir.resolve("hub/launch-profile.json");
        LaunchProfile profile = new LaunchProfile();
        profile.ensureSystem("snes").setExtraArgs("-f");
        profile.save(file);
        assertTrue(Files.isRegularFile(file));
        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(content.contains("snes"));
        assertFalse(Files.exists(file.resolveSibling("launch-profile.json.tmp")));

        LaunchProfile loaded = LaunchProfile.load(file);
        assertEquals("-f", loaded.findSystem("snes").getExtraArgs());
    }

    @Test
    void missingFileYieldsDefaultsAndBrokenJsonFails() throws Exception {
        LaunchProfile missing = LaunchProfile.load(tempDir.resolve("nope.json"));
        assertNotNull(missing.getProvider());
        assertTrue(missing.getSystems().isEmpty());

        assertEquals(LaunchProfile.DEFAULT_ARGS_TEMPLATE, LaunchProfile.fromJson("   ").getProvider().getArgsTemplate());

        assertThrows(IllegalArgumentException.class, () -> LaunchProfile.fromJson("{not json"));
        assertThrows(IllegalArgumentException.class, () -> LaunchProfile.fromJson("null"));
        Path broken = tempDir.resolve("broken.json");
        Files.writeString(broken, "{ \"systems\": [", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> LaunchProfile.load(broken));
    }

    @Test
    void unknownFieldsAreIgnored() {
        LaunchProfile profile = LaunchProfile.fromJson(
                "{\"schemaVersion\":1,\"future\":true,\"provider\":{\"executable\":\"x\",\"unknown\":1}}");
        assertEquals("x", profile.getProvider().getExecutable());
        assertEquals(LaunchProfile.DEFAULT_ARGS_TEMPLATE, profile.getProvider().getArgsTemplate());
    }
}

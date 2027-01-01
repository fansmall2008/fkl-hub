package com.fkl.hub.agent.retro;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoreScannerTest {

    @TempDir
    Path coresDir;

    private Path writeInfo(String name, String content) throws IOException {
        Path p = coresDir.resolve(name);
        Files.writeString(p, content);
        return p;
    }

    private Path touchBinary(String name) throws IOException {
        Path p = coresDir.resolve(name);
        Files.writeString(p, "fake-core");
        return p;
    }

    @Test
    void scansInfoFilesAndPairsBinaries() throws IOException {
        writeInfo("pcsx_rearmed_libretro.info", String.join("\n",
                "display_name = \"Sony - PlayStation (PCSX ReARMed)\"",
                "authors = \"notaz|PCSX ReARMed team\"",
                "supported_extensions = \"bin|cue|img|chd|pbp\"",
                "corename = \"PCSX ReARMed\"",
                "systemname = \"Sony - PlayStation\"",
                "systemid = \"psx\"",
                "library_name = \"pcsx_rearmed\"",
                "need_fullpath = \"true\"",
                "block_extract = \"false\""));
        Path psxBinary = touchBinary("pcsx_rearmed_libretro.so");

        // No library_name: core id is derived from the file name after stripping _libretro.
        writeInfo("beetle_psx_hw_libretro.info", String.join("\n",
                "display_name = \"Sony - PlayStation (Beetle PSX HW)\"",
                "corename = \"Beetle PSX HW\"",
                "supported_extensions = \"cue|chd|bin\"",
                "need_fullpath = \"true\""));
        touchBinary("beetle_psx_hw_libretro.so");

        // Info without a matching binary: reported but not installed.
        writeInfo("nestopia_libretro.info", String.join("\n",
                "display_name = \"Nintendo - NES / Famicom (Nestopia UE)\"",
                "corename = \"Nestopia UE\"",
                "supported_extensions = \".nes|fds|unf\""));

        // Unknown core id: no system keys.
        writeInfo("mystery_core_libretro.info", "display_name = \"Mystery\"\n");
        touchBinary("mystery_core_libretro.so");

        // Unrelated file is ignored.
        Files.writeString(coresDir.resolve("notes.txt"), "ignore me");

        List<CoreInfo> cores = CoreScanner.scan(coresDir, coresDir, SystemCatalog.getDefault(), ".so");
        assertEquals(4, cores.size());

        CoreInfo psx = find(cores, "pcsx_rearmed");
        assertNotNull(psx);
        assertEquals("Sony - PlayStation (PCSX ReARMed)", psx.displayName());
        assertEquals("PCSX ReARMed", psx.coreName());
        assertEquals("psx", psx.systemId());
        assertEquals(List.of("bin", "cue", "img", "chd", "pbp"), psx.supportedExtensions());
        assertTrue(psx.needFullpath());
        assertFalse(psx.blockExtract());
        assertEquals(psxBinary, psx.binaryFile());
        assertTrue(psx.installed());
        assertEquals(List.of("psx"), psx.systemKeys());

        CoreInfo beetle = find(cores, "beetle_psx_hw");
        assertNotNull(beetle);
        assertTrue(beetle.installed());
        assertEquals(List.of("psx"), beetle.systemKeys());

        CoreInfo nestopia = find(cores, "nestopia");
        assertNotNull(nestopia);
        assertFalse(nestopia.installed());
        assertNull(nestopia.binaryFile());
        assertEquals(List.of("nes"), nestopia.systemKeys());
        assertEquals(List.of("nes", "fds", "unf"), nestopia.supportedExtensions());

        CoreInfo mystery = find(cores, "mystery_core");
        assertNotNull(mystery);
        assertTrue(mystery.installed());
        assertTrue(mystery.systemKeys().isEmpty());

        // Playable systems only count cores whose library actually exists (nestopia has no binary).
        assertEquals(List.of("psx"), CoreScanner.playableSystems(cores));
    }

    @Test
    void playableSystemsUnionsInstalledCores() throws IOException {
        writeInfo("nestopia_libretro.info", "display_name = \"Nestopia\"\n");
        touchBinary("nestopia_libretro.so");
        writeInfo("snes9x_libretro.info", "display_name = \"Snes9x\"\n");
        touchBinary("snes9x_libretro.so");
        writeInfo("pcsx_rearmed_libretro.info", "display_name = \"PCSX ReARMed\"\n");
        touchBinary("pcsx_rearmed_libretro.so");
        writeInfo("genesis_plus_gx_libretro.info", "display_name = \"Genesis Plus GX\"\n");
        touchBinary("genesis_plus_gx_libretro.so");
        List<CoreInfo> cores = CoreScanner.scan(coresDir, coresDir, SystemCatalog.getDefault(), ".so");
        assertEquals(List.of("nes", "psx", "segaCD", "segaGG", "segaMD", "segaMS", "snes"),
                CoreScanner.playableSystems(cores));
    }

    @Test
    void libraryNameWinsOverFileName() throws IOException {
        writeInfo("some_alias_libretro.info", String.join("\n",
                "display_name = \"Nintendo - SNES / SFC (Snes9x)\"",
                "library_name = \"snes9x\""));
        touchBinary("snes9x_libretro.so");
        List<CoreInfo> cores = CoreScanner.scan(coresDir, coresDir, SystemCatalog.getDefault(), ".so");
        assertEquals(1, cores.size());
        CoreInfo snes = cores.get(0);
        assertEquals("snes9x", snes.coreId());
        assertTrue(snes.installed());
        assertEquals(List.of("snes"), snes.systemKeys());
    }

    @Test
    void derivesSystemsForCoresOutsideCuratedCatalog() throws IOException {
        writeInfo("pcsx2_libretro.info", String.join("\n",
                "display_name = \"Sony - PlayStation 2 (PCSX2)\"",
                "corename = \"PCSX2\"",
                "systemname = \"Sony - PlayStation 2\"",
                "systemid = \"ps2\"",
                "supported_extensions = \"iso|chd|bin|cue\""));
        touchBinary("pcsx2_libretro.so");
        writeInfo("flycast_libretro.info", String.join("\n",
                "display_name = \"Sega - Dreamcast (Flycast)\"",
                "corename = \"Flycast\"",
                "systemname = \"Sega - Dreamcast\"",
                "systemid = \"dreamcast\""));
        touchBinary("flycast_libretro.so");
        writeInfo("vice_x128_libretro.info", String.join("\n",
                "display_name = \"Commodore - 128 (VICE x128)\"",
                "corename = \"VICE x128\"",
                "systemname = \"C128\"",
                "systemid = \"commodore_c128\""));
        touchBinary("vice_x128_libretro.so");

        List<CoreInfo> cores = CoreScanner.scan(coresDir, coresDir, SystemCatalog.getDefault(), ".so");
        CoreInfo pcsx2 = find(cores, "pcsx2");
        assertNotNull(pcsx2);
        assertEquals(List.of("ps2"), pcsx2.systemKeys());
        CoreInfo flycast = find(cores, "flycast");
        assertNotNull(flycast);
        assertEquals(List.of("dreamcast"), flycast.systemKeys());
        CoreInfo x128 = find(cores, "vice_x128");
        assertNotNull(x128);
        assertTrue(x128.systemKeys().isEmpty());
        assertEquals(List.of("dreamcast", "ps2"), CoreScanner.playableSystems(cores));
    }

    @Test
    void handlesMissingDirectories() {
        List<CoreInfo> cores = CoreScanner.scan(coresDir.resolve("nope"), coresDir.resolve("nope"),
                SystemCatalog.getDefault(), ".so");
        assertTrue(cores.isEmpty());
        assertTrue(CoreScanner.playableSystems(cores).isEmpty());
    }

    @Test
    void binarySuffixMatchesCurrentPlatform() {
        String suffix = CoreScanner.binarySuffix();
        assertTrue(Optional.of(suffix).filter(s -> s.equals(".dll") || s.equals(".so") || s.equals(".dylib")).isPresent());
    }

    private static CoreInfo find(List<CoreInfo> cores, String coreId) {
        return cores.stream().filter(c -> c.coreId().equals(coreId)).findFirst().orElse(null);
    }
}

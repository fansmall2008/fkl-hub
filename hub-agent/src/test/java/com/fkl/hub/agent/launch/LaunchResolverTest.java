package com.fkl.hub.agent.launch;

import com.fkl.hub.agent.retro.CoreInfo;
import com.fkl.hub.agent.retro.SystemCatalog;
import com.fkl.hub.agent.retro.SystemCatalog.SystemDef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaunchResolverTest {

    @TempDir
    Path tempDir;

    private final SystemCatalog catalog = SystemCatalog.getDefault();

    private CoreInfo core(String coreId, String coreName, String libraryName, Path binary, String... systems)
            throws IOException {
        Path info = tempDir.resolve(coreId + ".info");
        Files.writeString(info, "library_name = \"" + libraryName + "\"\n");
        return new CoreInfo(coreId, coreId, coreName, libraryName, "system", "id",
                List.of("bin"), false, false, info, binary, List.of(systems));
    }

    private CoreInfo installed(String coreId, String coreName, String libraryName, String... systems)
            throws IOException {
        Path binary = tempDir.resolve(coreId + "_libretro.so");
        Files.writeString(binary, "core");
        return core(coreId, coreName, libraryName, binary, systems);
    }

    private CoreInfo missing(String coreId, String... systems) throws IOException {
        return core(coreId, coreId, coreId, null, systems);
    }

    @Test
    void corePrecedenceIsGameOverPlatformOverSystemThenCatalogDefault() throws Exception {
        SystemDef psx = catalog.find("psx");
        List<CoreInfo> cores = List.of(
                installed("mednafen_psx_hw", "Beetle PSX", "mednafen_psx", "psx"),
                installed("pcsx_rearmed", "PCSX-ReARMed", "pcsx_rearmed", "psx"));

        assertEquals("pcsx_rearmed", LaunchResolver.resolveCore(psx, new LaunchProfile(), 3L, 101L, cores)
                .core().coreId());

        LaunchProfile profile = new LaunchProfile();
        profile.ensureSystem("psx").setCore("mednafen_psx_hw");
        assertEquals("mednafen_psx_hw", LaunchResolver.resolveCore(psx, profile, null, null, cores).core().coreId());

        profile.ensurePlatform(3).setCore("pcsx_rearmed");
        assertEquals("pcsx_rearmed", LaunchResolver.resolveCore(psx, profile, 3L, null, cores).core().coreId());
        assertEquals("mednafen_psx_hw", LaunchResolver.resolveCore(psx, profile, 4L, null, cores).core().coreId());

        profile.ensureGame(101).setCore("mednafen_psx_hw");
        assertEquals("mednafen_psx_hw", LaunchResolver.resolveCore(psx, profile, 3L, 101L, cores).core().coreId());
    }

    @Test
    void configuredCoreMatchesByCoreNameOrLibraryName() throws Exception {
        SystemDef psx = catalog.find("psx");
        List<CoreInfo> cores = List.of(installed("pcsx_rearmed", "PCSX-ReARMed", "pcsx_rearmed", "psx"));
        LaunchProfile profile = new LaunchProfile();
        profile.ensureSystem("psx").setCore("PCSX-ReARMed");
        assertEquals("pcsx_rearmed", LaunchResolver.resolveCore(psx, profile, null, null, cores).core().coreId());
        profile.ensureSystem("psx").setCore("pcsx-rearmed_libretro");
        assertEquals("pcsx_rearmed", LaunchResolver.resolveCore(psx, profile, null, null, cores).core().coreId());
    }

    @Test
    void configuredCoreNotInstalledFallsBackWithWarning() throws Exception {
        SystemDef psx = catalog.find("psx");
        List<CoreInfo> cores = List.of(installed("pcsx_rearmed", "PCSX-ReARMed", "pcsx_rearmed", "psx"));
        LaunchProfile profile = new LaunchProfile();
        profile.ensureSystem("psx").setCore("beetle_psx_hw");
        LaunchResolver.CoreResolution resolution = LaunchResolver.resolveCore(psx, profile, null, null, cores);
        assertEquals("pcsx_rearmed", resolution.core().coreId());
        assertTrue(resolution.warnings().stream().anyMatch(w -> w.contains("beetle_psx_hw")));
    }

    @Test
    void catalogDefaultNotInstalledFallsBackToNextRecommendedCore() throws Exception {
        SystemDef psx = catalog.find("psx");
        List<CoreInfo> cores = List.of(
                missing("pcsx_rearmed", "psx"),
                installed("mednafen_psx_hw", "Beetle PSX", "mednafen_psx", "psx"));
        assertEquals("mednafen_psx_hw",
                LaunchResolver.resolveCore(psx, new LaunchProfile(), null, null, cores).core().coreId());
    }

    @Test
    void fallsBackToAnyInstalledCoreMappedToTheSystem() throws Exception {
        SystemDef psx = catalog.find("psx");
        List<CoreInfo> cores = List.of(installed("swanstation", "SwanStation", "swanstation", "psx"));
        LaunchResolver.CoreResolution resolution = LaunchResolver.resolveCore(psx, new LaunchProfile(), null, null, cores);
        assertEquals("swanstation", resolution.core().coreId());
        assertFalse(resolution.warnings().isEmpty());
    }

    @Test
    void noInstalledCoreRaisesCoreMissing() throws Exception {
        SystemDef psx = catalog.find("psx");
        List<CoreInfo> cores = List.of(missing("pcsx_rearmed", "psx"), missing("mednafen_psx_hw", "psx"));
        LaunchException ex = assertThrows(LaunchException.class,
                () -> LaunchResolver.resolveCore(psx, new LaunchProfile(), null, null, cores));
        assertEquals(LaunchException.CORE_MISSING, ex.code());
    }

    @Test
    void candidateCoresAreRecommendedFirstAndDeduplicated() throws Exception {
        SystemDef psx = catalog.find("psx");
        List<CoreInfo> cores = List.of(
                installed("swanstation", "SwanStation", "swanstation", "psx"),
                installed("mednafen_psx_hw", "Beetle PSX", "mednafen_psx", "psx"),
                installed("pcsx_rearmed", "PCSX-ReARMed", "pcsx_rearmed", "psx"),
                missing("duckstation", "psx"));
        List<CoreInfo> candidates = LaunchResolver.candidateCores(psx, cores);
        assertEquals(List.of("pcsx_rearmed", "mednafen_psx_hw", "swanstation"),
                candidates.stream().map(CoreInfo::coreId).toList());
    }

    @Test
    void fullscreenInheritsFromProviderThenOverridesByLayer() {
        LaunchProfile profile = new LaunchProfile();
        assertTrue(LaunchResolver.resolveFullscreen(profile, "psx", 3L, 101L));

        profile.getProvider().setFullscreen(false);
        assertFalse(LaunchResolver.resolveFullscreen(profile, "psx", 3L, 101L));

        profile.ensureSystem("psx").setFullscreen(true);
        assertTrue(LaunchResolver.resolveFullscreen(profile, "psx", 3L, 101L));

        profile.ensurePlatform(3).setFullscreen(false);
        assertFalse(LaunchResolver.resolveFullscreen(profile, "psx", 3L, 101L));
        assertTrue(LaunchResolver.resolveFullscreen(profile, "psx", 4L, 101L));

        profile.ensureGame(101).setFullscreen(true);
        assertTrue(LaunchResolver.resolveFullscreen(profile, "psx", 3L, 101L));
        assertFalse(LaunchResolver.resolveFullscreen(profile, "psx", 3L, 102L));
    }

    @Test
    void extraArgsInheritGameOverPlatformOverSystem() {
        LaunchProfile profile = new LaunchProfile();
        assertEquals("", LaunchResolver.resolveExtraArgs(profile, "psx", 3L, 101L));

        profile.ensureSystem("psx").setExtraArgs("--a");
        assertEquals("--a", LaunchResolver.resolveExtraArgs(profile, "psx", 3L, 101L));

        profile.ensurePlatform(3).setExtraArgs("--b");
        assertEquals("--b", LaunchResolver.resolveExtraArgs(profile, "psx", 3L, 101L));
        assertEquals("--a", LaunchResolver.resolveExtraArgs(profile, "psx", 4L, 101L));

        profile.ensureGame(101).setExtraArgs("--c");
        assertEquals("--c", LaunchResolver.resolveExtraArgs(profile, "psx", 3L, 101L));
        assertEquals("--b", LaunchResolver.resolveExtraArgs(profile, "psx", 3L, 102L));
    }

    @Test
    void biosOverridesMergePlatformOverSystem() {
        LaunchProfile profile = new LaunchProfile();
        profile.ensureSystem("psx").putBios("main", "scph5501.bin");
        profile.ensureSystem("psx").putBios("region", "bios_CD_U.bin");
        profile.ensurePlatform(3).putBios("region", "bios_CD_E.bin");

        assertEquals(Map.of("main", "scph5501.bin", "region", "bios_CD_E.bin"),
                LaunchResolver.resolveBiosOverrides(profile, "psx", 3L));
        assertEquals(Map.of("main", "scph5501.bin", "region", "bios_CD_U.bin"),
                LaunchResolver.resolveBiosOverrides(profile, "psx", 4L));
        assertTrue(LaunchResolver.resolveBiosOverrides(profile, "nes", null).isEmpty());
    }
}

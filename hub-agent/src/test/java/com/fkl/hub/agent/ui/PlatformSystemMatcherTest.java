package com.fkl.hub.agent.ui;

import com.fkl.hub.agent.retro.CoreInfo;
import com.fkl.hub.agent.retro.SystemCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PlatformSystemMatcherTest {

    @TempDir
    Path tempDir;

    private final SystemCatalog catalog = SystemCatalog.getDefault();

    private CoreInfo installedCore(String coreId, String supportedExtensions) throws Exception {
        Path binary = tempDir.resolve(coreId + "_libretro.so");
        Files.writeString(binary, "core");
        List<String> exts = List.of(supportedExtensions.split("\\|"));
        return new CoreInfo(coreId, coreId, coreId, coreId, "", "", exts,
                false, false, null, binary, catalog.systemKeysForCore(coreId));
    }

    @Test
    void fcCollectionNamesAndExtensionsMatchNes() throws Exception {
        List<CoreInfo> cores = List.of(installedCore("fceumm", "fds|unf|unif|nes|unz"));
        // Reported bug: the NES collection was auto-mapped to Famicom Disk System instead of NES.
        assertEquals("nes", PlatformSystemMatcher.autoMatch(catalog, "unknown_FC合集",
                List.of("超级马里奥.nes", "魂斗罗.nes"), cores));
        assertEquals("nes", PlatformSystemMatcher.autoMatch(catalog, "NES 磁碟机",
                List.of("game.nes"), cores));
        // Pure Chinese platform name: the ROM extensions decide.
        assertEquals("nes", PlatformSystemMatcher.autoMatch(catalog, "红白机合集",
                List.of("a.nes", "b.nes"), cores));
        // Archives carry no system information.
        assertNull(PlatformSystemMatcher.autoMatch(catalog, "未知合集", List.of("a.zip", "b.7z"), cores));
    }

    @Test
    void extensionVoteMatchesSnesAndRejectsTies() throws Exception {
        List<CoreInfo> cores = List.of(
                installedCore("bsnes", "sfc|smc|fig|swc"),
                installedCore("fceumm", "nes|fds|unf"));
        assertEquals("snes", PlatformSystemMatcher.autoMatch(catalog, "超级任天堂合集",
                List.of("a.sfc", "b.smc"), cores));
        assertEquals("nes", PlatformSystemMatcher.autoMatch(catalog, "未知合集",
                List.of("a.nes"), cores));
        // Unrelated extension supported by no candidate core.
        assertNull(PlatformSystemMatcher.autoMatch(catalog, "未知合集", List.of("a.xyz"), cores));
    }

    @Test
    void platformNameKeywordsAreBoundedAndCoverExtendedFamilies() throws Exception {
        List<CoreInfo> cores = List.of(installedCore("fceumm", "nes"));
        assertEquals("snes", PlatformSystemMatcher.autoMatch(catalog, "Super Famicom 合集", List.of(), cores));
        assertEquals("gba", PlatformSystemMatcher.autoMatch(catalog, "Game Boy Advance 汉化", List.of(), cores));
        assertEquals("gb", PlatformSystemMatcher.autoMatch(catalog, "Game Boy 合集", List.of(), cores));
        assertEquals("psx", PlatformSystemMatcher.autoMatch(catalog, "Sony PlayStation", List.of(), cores));
        assertEquals("ps2", PlatformSystemMatcher.autoMatch(catalog, "Sony PlayStation 2", List.of(), cores));
        assertEquals("psp", PlatformSystemMatcher.autoMatch(catalog, "PlayStation Portable", List.of(), cores));
        // Name alias wins even though genesis_plus_gx serves several Sega systems.
        assertEquals("segaMD", PlatformSystemMatcher.autoMatch(catalog, "Sega Mega Drive 合集", List.of(), cores));
    }

    @Test
    void extendedFamilyAliasesMatchNewSystems() {
        assertEquals("ps3", PlatformSystemMatcher.autoMatch(catalog, "PlayStation 3", List.of(), List.of()));
        assertEquals("ps4", PlatformSystemMatcher.autoMatch(catalog, "PlayStation 4", List.of(), List.of()));
        assertEquals("ps5", PlatformSystemMatcher.autoMatch(catalog, "PlayStation 5", List.of(), List.of()));
        assertEquals("psvita", PlatformSystemMatcher.autoMatch(catalog, "Sony PS Vita", List.of(), List.of()));
        assertEquals("dreamcast", PlatformSystemMatcher.autoMatch(catalog, "Sega Dreamcast", List.of(), List.of()));
        assertEquals("gc", PlatformSystemMatcher.autoMatch(catalog, "Nintendo GameCube", List.of(), List.of()));
        assertEquals("wii", PlatformSystemMatcher.autoMatch(catalog, "Nintendo Wii", List.of(), List.of()));
        assertEquals("wiiu", PlatformSystemMatcher.autoMatch(catalog, "Nintendo Wii U", List.of(), List.of()));
        assertEquals("switch", PlatformSystemMatcher.autoMatch(catalog, "Nintendo Switch", List.of(), List.of()));
        assertEquals("switch2", PlatformSystemMatcher.autoMatch(catalog, "Nintendo Switch 2", List.of(), List.of()));
        assertEquals("xbox360", PlatformSystemMatcher.autoMatch(catalog, "Microsoft Xbox 360", List.of(), List.of()));
        assertEquals("xboxone", PlatformSystemMatcher.autoMatch(catalog, "Xbox One", List.of(), List.of()));
        assertEquals("x68000", PlatformSystemMatcher.autoMatch(catalog, "Sharp X68000", List.of(), List.of()));
        assertEquals("pc98", PlatformSystemMatcher.autoMatch(catalog, "NEC PC-9801", List.of(), List.of()));
        assertEquals("scummvm", PlatformSystemMatcher.autoMatch(catalog, "ScummVM", List.of(), List.of()));
        assertEquals("neogeocd", PlatformSystemMatcher.autoMatch(catalog, "SNK Neo Geo CD", List.of(), List.of()));
        assertEquals("msxturbor", PlatformSystemMatcher.autoMatch(catalog, "MSX turbo R", List.of(), List.of()));
        assertEquals("intellivision", PlatformSystemMatcher.autoMatch(catalog, "Mattel Intellivision", List.of(), List.of()));
        assertEquals("apple2gs", PlatformSystemMatcher.autoMatch(catalog, "Apple IIGS", List.of(), List.of()));
    }

    @Test
    void resolveFallsBackToFkSystemId() {
        PlatformSystemMatcher.Resolution byId = PlatformSystemMatcher.resolve(
                catalog, Map.of(), 14L, "Sony PlayStation 2", "unknownsys", 58L, List.of(), List.of());
        assertEquals("fk", byId.source());
        assertEquals("ps2", byId.systemKey());

        PlatformSystemMatcher.Resolution unknown = PlatformSystemMatcher.resolve(
                catalog, Map.of(), 15L, "Mystery", "unknownsys", 99999L, List.of(), List.of());
        assertEquals("none", unknown.source());
        assertEquals("", unknown.systemKey());
    }

    @Test
    void resolvePrefersOverrideThenFkThenAuto() {
        Map<Long, String> overrides = Map.of(10L, "snes");
        PlatformSystemMatcher.Resolution byOverride = PlatformSystemMatcher.resolve(
                catalog, overrides, 10L, "FC合集", "arcade", List.of("a.nes"), List.of());
        assertEquals("override", byOverride.source());
        assertEquals("snes", byOverride.systemKey());
        assertEquals("arcade", byOverride.fkSystemKey());
        assertEquals("snes", byOverride.overrideSystemKey());

        PlatformSystemMatcher.Resolution byFk = PlatformSystemMatcher.resolve(
                catalog, overrides, 11L, "FC合集", "arcade", List.of("a.nes"), List.of());
        assertEquals("fk", byFk.source());
        assertEquals("arcade", byFk.systemKey());
        assertEquals("", byFk.overrideSystemKey());

        PlatformSystemMatcher.Resolution byAuto = PlatformSystemMatcher.resolve(
                catalog, Map.of(), 12L, "unknown_FC合集", null, List.of("a.nes"), List.of());
        assertEquals("auto", byAuto.source());
        assertEquals("nes", byAuto.systemKey());

        PlatformSystemMatcher.Resolution none = PlatformSystemMatcher.resolve(
                catalog, Map.of(), 13L, "Mystery", "", List.of(), List.of());
        assertEquals("none", none.source());
        assertEquals("", none.systemKey());
    }
}

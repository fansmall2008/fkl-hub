package com.fkl.hub.agent.launch;

import com.fkl.hub.agent.retro.SystemCatalog;
import com.fkl.hub.agent.retro.SystemCatalog.SystemDef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BiosResolverTest {

    private final SystemCatalog catalog = SystemCatalog.getDefault();

    @Test
    void psxOneGroupFallsBackToNextAvailableItem() {
        SystemDef psx = catalog.find("psx");
        BiosResolver.BiosPlan plan = BiosResolver.resolve(psx, "beetle_psx_hw",
                List.of("scph5502.bin", "scph1001.bin"), Map.of());
        assertTrue(plan.applicable());
        assertEquals(List.of("scph5502.bin"), plan.selectedFiles());
        // No core-option mapping for beetle_psx_hw: every available candidate is staged.
        assertEquals(List.of("scph5502.bin", "scph1001.bin"), plan.stagedFiles());
        assertTrue(plan.coreAutoSelect());
        assertTrue(plan.missingRequired().isEmpty());
        assertTrue(plan.configOverrides().isEmpty());
        assertFalse(plan.notes().isEmpty());
    }

    @Test
    void psxPcsxRearmedStagesOnlySelectedFileAndWritesCoreOption() {
        SystemDef psx = catalog.find("psx");
        BiosResolver.BiosPlan plan = BiosResolver.resolve(psx, "pcsx_rearmed",
                List.of("scph5501.bin", "scph1001.bin"), Map.of());
        assertEquals(List.of("scph5501.bin"), plan.selectedFiles());
        assertEquals(List.of("scph5501.bin"), plan.stagedFiles());
        assertEquals(Map.of("pcsx_rearmed_bios", "scph5501.bin"), plan.configOverrides());
        assertFalse(plan.coreAutoSelect());
        assertTrue(plan.notes().isEmpty());
    }

    @Test
    void psxOverrideWinsAndIsStagedAlone() {
        SystemDef psx = catalog.find("psx");
        BiosResolver.BiosPlan plan = BiosResolver.resolve(psx, "beetle_psx_hw",
                List.of("scph5501.bin", "scph7001.bin"), Map.of("main", "scph7001.bin"));
        assertEquals(List.of("scph7001.bin"), plan.selectedFiles());
        assertEquals(List.of("scph7001.bin"), plan.stagedFiles());
        assertFalse(plan.coreAutoSelect());
        assertTrue(plan.configOverrides().isEmpty());

        // Invalid override falls back to auto selection with a note.
        BiosResolver.BiosPlan fallback = BiosResolver.resolve(psx, "beetle_psx_hw",
                List.of("scph5501.bin", "scph7001.bin"), Map.of("main", "nope.bin"));
        assertEquals(List.of("scph5501.bin"), fallback.selectedFiles());
        assertEquals(List.of("scph5501.bin", "scph7001.bin"), fallback.stagedFiles());
        assertTrue(fallback.notes().stream().anyMatch(n -> n.contains("nope.bin")));
    }

    @Test
    void psxAllowCustomUsesMatchingExtension() {
        SystemDef psx = catalog.find("psx");
        BiosResolver.BiosPlan plan = BiosResolver.resolve(psx, "pcsx_rearmed",
                List.of("custom.iso", "mybios.bin"), Map.of());
        assertEquals(List.of("mybios.bin"), plan.selectedFiles());
        assertEquals(List.of("mybios.bin"), plan.stagedFiles());
        assertEquals(Map.of("pcsx_rearmed_bios", "mybios.bin"), plan.configOverrides());

        BiosResolver.BiosPlan explicit = BiosResolver.resolve(psx, "pcsx_rearmed",
                List.of("custom.iso", "mybios.bin"), Map.of("main", "mybios.bin"));
        assertEquals(List.of("mybios.bin"), explicit.selectedFiles());
        assertEquals(Map.of("pcsx_rearmed_bios", "mybios.bin"), explicit.configOverrides());
    }

    @Test
    void psxRequiredGroupReportsAllMissingItems() {
        SystemDef psx = catalog.find("psx");
        BiosResolver.BiosPlan plan = BiosResolver.resolve(psx, "pcsx_rearmed", List.of(), Map.of());
        assertTrue(plan.applicable());
        assertEquals(7, plan.missingRequired().size());
        assertTrue(plan.missingRequired().contains("scph5501.bin"));
        assertTrue(plan.stagedFiles().isEmpty());
        assertFalse(plan.coreAutoSelect());
    }

    @Test
    void segaCdMultiGroupRequiresAtLeastOneFile() {
        SystemDef segaCd = catalog.find("segaCD");
        // No BIOS at all: every region file is reported missing.
        BiosResolver.BiosPlan missing = BiosResolver.resolve(segaCd, "genesis_plus_gx", List.of(), Map.of());
        assertTrue(missing.applicable());
        assertEquals(List.of("bios_CD_U.bin", "bios_CD_E.bin", "bios_CD_J.bin"), missing.missingRequired());

        // Any one file satisfies the group; without a mapping all available regions are staged.
        BiosResolver.BiosPlan single = BiosResolver.resolve(segaCd, "genesis_plus_gx",
                List.of("bios_CD_U.bin"), Map.of());
        assertEquals(List.of("bios_CD_U.bin"), single.selectedFiles());
        assertEquals(List.of("bios_CD_U.bin"), single.stagedFiles());
        assertTrue(single.missingRequired().isEmpty());
        assertTrue(single.coreAutoSelect());

        BiosResolver.BiosPlan all = BiosResolver.resolve(segaCd, "genesis_plus_gx",
                List.of("bios_CD_U.bin", "bios_CD_J.bin"), Map.of());
        assertEquals(List.of("bios_CD_U.bin", "bios_CD_J.bin"), all.selectedFiles());
        assertEquals(List.of("bios_CD_U.bin", "bios_CD_J.bin"), all.stagedFiles());

        // Override picks a subset and stages only those files.
        BiosResolver.BiosPlan subset = BiosResolver.resolve(segaCd, "genesis_plus_gx",
                List.of("bios_CD_U.bin", "bios_CD_E.bin", "bios_CD_J.bin"),
                Map.of("region", "bios_CD_E.bin, bios_CD_J.bin"));
        assertEquals(List.of("bios_CD_E.bin", "bios_CD_J.bin"), subset.selectedFiles());
        assertEquals(List.of("bios_CD_E.bin", "bios_CD_J.bin"), subset.stagedFiles());
        assertFalse(subset.coreAutoSelect());

        // Invalid override falls back to auto selection.
        BiosResolver.BiosPlan fallback = BiosResolver.resolve(segaCd, "genesis_plus_gx",
                List.of("bios_CD_U.bin"), Map.of("region", "bogus.bin"));
        assertEquals(List.of("bios_CD_U.bin"), fallback.selectedFiles());
        assertTrue(fallback.notes().stream().anyMatch(n -> n.contains("回退")));
    }

    @Test
    void ndsProfileGroupSelectsProfileAndWritesCoreOptions() {
        SystemDef nds = catalog.find("nds");
        List<String> all = List.of("bios7.bin", "bios9.bin", "firmware.bin", "dsi_bios7.bin",
                "dsi_bios9.bin", "dsi_firmware.bin", "dsi_nand.bin", "dsi_sd_card.bin");

        BiosResolver.BiosPlan ds = BiosResolver.resolve(nds, "melonds", all, Map.of());
        assertTrue(ds.applicable());
        assertEquals(List.of("bios7.bin", "bios9.bin", "firmware.bin"), ds.selectedFiles());
        assertEquals(List.of("bios7.bin", "bios9.bin", "firmware.bin"), ds.stagedFiles());
        assertEquals(Map.of("melonds_console_mode", "DS"), ds.configOverrides());
        assertFalse(ds.coreAutoSelect());

        BiosResolver.BiosPlan dsi = BiosResolver.resolve(nds, "melonds", all, Map.of("console", "dsi"));
        assertEquals(List.of("dsi_bios7.bin", "dsi_bios9.bin", "dsi_firmware.bin", "dsi_nand.bin",
                "dsi_sd_card.bin"), dsi.selectedFiles());
        assertEquals(dsi.selectedFiles(), dsi.stagedFiles());
        assertEquals(Map.of("melonds_console_mode", "DSi"), dsi.configOverrides());

        // Without the optional SD card the DSi profile still resolves.
        BiosResolver.BiosPlan dsiNoSd = BiosResolver.resolve(nds, "melonds",
                List.of("dsi_bios7.bin", "dsi_bios9.bin", "dsi_firmware.bin", "dsi_nand.bin"),
                Map.of("console", "dsi"));
        assertEquals(List.of("dsi_bios7.bin", "dsi_bios9.bin", "dsi_firmware.bin", "dsi_nand.bin"),
                dsiNoSd.selectedFiles());
        assertTrue(dsiNoSd.missingRequired().isEmpty());

        BiosResolver.BiosPlan unknown = BiosResolver.resolve(nds, "melonds", all, Map.of("console", "gba"));
        assertEquals(Map.of("melonds_console_mode", "DS"), unknown.configOverrides());
        assertTrue(unknown.notes().stream().anyMatch(n -> n.contains("gba")));
    }

    @Test
    void ndsBiosOnlyAppliesToMelondsAndReportsMissingProfileItems() {
        SystemDef nds = catalog.find("nds");
        BiosResolver.BiosPlan desmume = BiosResolver.resolve(nds, "desmume2015",
                List.of("bios7.bin", "bios9.bin", "firmware.bin"), Map.of());
        assertFalse(desmume.applicable());
        assertTrue(desmume.stagedFiles().isEmpty());
        assertTrue(desmume.missingRequired().isEmpty());
        assertTrue(desmume.configOverrides().isEmpty());

        BiosResolver.BiosPlan partial = BiosResolver.resolve(nds, "melonds", List.of("bios7.bin"), Map.of());
        assertTrue(partial.applicable());
        assertEquals(List.of("bios7.bin"), partial.selectedFiles());
        assertEquals(List.of("bios9.bin", "firmware.bin"), partial.missingRequired());
        assertEquals(Map.of("melonds_console_mode", "DS"), partial.configOverrides());
    }

    @Test
    void optionalOneGroupsNeverBlockTheLaunch() {
        SystemDef gb = catalog.find("gb");
        BiosResolver.BiosPlan both = BiosResolver.resolve(gb, "gambatte",
                List.of("gbc_bios.bin", "gb_bios.bin"), Map.of());
        assertEquals(List.of("gbc_bios.bin"), both.selectedFiles());
        assertEquals(List.of("gbc_bios.bin", "gb_bios.bin"), both.stagedFiles());
        assertTrue(both.coreAutoSelect());
        assertTrue(both.missingRequired().isEmpty());

        BiosResolver.BiosPlan none = BiosResolver.resolve(gb, "gambatte", List.of(), Map.of());
        assertTrue(none.applicable());
        assertTrue(none.selectedFiles().isEmpty());
        assertTrue(none.stagedFiles().isEmpty());
        assertTrue(none.missingRequired().isEmpty());
        assertFalse(none.coreAutoSelect());
        assertTrue(none.notes().isEmpty());

        SystemDef gba = catalog.find("gba");
        BiosResolver.BiosPlan gbaPlan = BiosResolver.resolve(gba, "mgba", List.of("gba_bios.bin"), Map.of());
        assertEquals(List.of("gba_bios.bin"), gbaPlan.selectedFiles());
        assertEquals(List.of("gba_bios.bin"), gbaPlan.stagedFiles());
        assertTrue(gbaPlan.coreAutoSelect());
    }

    @Test
    void threeDoOneGroupFallsBackToCustomRom() {
        SystemDef threeDo = catalog.find("3do");
        BiosResolver.BiosPlan second = BiosResolver.resolve(threeDo, "opera", List.of("panafz10.bin"), Map.of());
        assertEquals(List.of("panafz10.bin"), second.selectedFiles());
        assertEquals(List.of("panafz10.bin"), second.stagedFiles());

        BiosResolver.BiosPlan custom = BiosResolver.resolve(threeDo, "opera", List.of("mybios.rom"), Map.of());
        assertEquals(List.of("mybios.rom"), custom.selectedFiles());
        assertEquals(List.of("mybios.rom"), custom.stagedFiles());
        assertTrue(custom.missingRequired().isEmpty());

        BiosResolver.BiosPlan wrongExt = BiosResolver.resolve(threeDo, "opera", List.of("readme.txt"), Map.of());
        assertTrue(wrongExt.stagedFiles().isEmpty());
        assertTrue(wrongExt.missingRequired().contains("panafz1.bin"));
    }

    @Test
    void plainTableRespectsRequirementAndCoreOnly() {
        SystemDef lynx = catalog.find("lynx");
        BiosResolver.BiosPlan missing = BiosResolver.resolve(lynx, "handy", List.of(), Map.of());
        assertTrue(missing.applicable());
        assertEquals(List.of("lynxboot.img"), missing.missingRequired());
        assertTrue(missing.stagedFiles().isEmpty());

        BiosResolver.BiosPlan present = BiosResolver.resolve(lynx, "handy", List.of("lynxboot.img"), Map.of());
        assertEquals(List.of("lynxboot.img"), present.selectedFiles());
        assertEquals(List.of("lynxboot.img"), present.stagedFiles());
        assertTrue(present.missingRequired().isEmpty());
        assertTrue(present.coreAutoSelect());

        SystemDef nes = catalog.find("nes");
        List<String> nesFiles = List.of("disksys.rom", "gamegenie.nes");
        BiosResolver.BiosPlan fceumm = BiosResolver.resolve(nes, "fceumm", nesFiles, Map.of());
        assertEquals(List.of("disksys.rom", "gamegenie.nes"), fceumm.selectedFiles());
        BiosResolver.BiosPlan nestopia = BiosResolver.resolve(nes, "nestopia", nesFiles, Map.of());
        assertEquals(List.of("disksys.rom"), nestopia.selectedFiles());
        // Conditional entries never block a launch.
        BiosResolver.BiosPlan empty = BiosResolver.resolve(nes, "fceumm", List.of(), Map.of());
        assertTrue(empty.missingRequired().isEmpty());
    }

    @Test
    void catalogAliasSatisfiesCanonicalFile() {
        SystemDef amiga = catalog.find("amiga");
        List<String> available = List.of("amiga-os-310-a1200.rom");
        assertEquals("amiga-os-310-a1200.rom",
                BiosResolver.resolveAvailableName(amiga, "kick40068.A1200", available));
        BiosResolver.BiosPlan plan = BiosResolver.resolve(amiga, "puae", available, Map.of());
        assertTrue(plan.applicable());
        assertEquals(List.of("kick40068.A1200"), plan.selectedFiles());
        assertEquals(List.of("kick40068.A1200"), plan.stagedFiles());
        assertTrue(plan.missingRequired().isEmpty());
    }

    @Test
    void systemsWithoutBiosAreNotApplicable() {
        SystemDef n64 = catalog.find("n64");
        BiosResolver.BiosPlan plan = BiosResolver.resolve(n64, "mupen64plus_next", List.of("anything.bin"), Map.of());
        assertFalse(plan.applicable());
        assertTrue(plan.stagedFiles().isEmpty());
        assertTrue(plan.notes().isEmpty());
    }
}

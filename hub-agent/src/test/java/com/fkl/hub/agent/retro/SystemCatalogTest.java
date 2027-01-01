package com.fkl.hub.agent.retro;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SystemCatalogTest {

    private final SystemCatalog catalog = SystemCatalog.getDefault();

    @Test
    void loadsAllSystemsFromCatalogResource() {
        assertEquals(160, catalog.systems().size());
        SystemCatalog.SystemDef psx = catalog.find("psx");
        assertNotNull(psx);
        assertEquals("PlayStation", psx.name());
        assertEquals("pcsx_rearmed", psx.defaultCore());
        assertTrue(psx.cores().contains("mednafen_psx_hw"));
        assertTrue(psx.fkMapped());
        assertEquals("scph5501.bin", psx.biosGroups().get(0).defaultFile());
        assertEquals("one", psx.biosGroups().get(0).type());
        assertNull(catalog.find("does-not-exist"));
    }

    @Test
    void loadsFkBaselineSystemsAndResolvesByFkId() {
        SystemCatalog.SystemDef ps2 = catalog.find("ps2");
        assertNotNull(ps2);
        assertEquals("Sony Playstation 2", ps2.name());
        assertTrue(ps2.fkMapped());
        assertTrue(ps2.cores().isEmpty());
        assertTrue(ps2.bios().isEmpty());
        assertTrue(ps2.biosGroups().isEmpty());
        assertTrue(ps2.extensions().contains("iso"));
        assertEquals("ps2", catalog.findByFkId(58L).key());
        assertEquals("gba", catalog.findByFkId(12L).key());
        assertEquals("psx", catalog.findByFkId(57L).key());
        assertNull(catalog.findByFkId(99999L));
        assertNull(catalog.findByFkId(null));

        SystemCatalog.SystemDef dreamcast = catalog.find("dreamcast");
        assertNotNull(dreamcast);
        assertTrue(dreamcast.fkMapped());
        assertTrue(dreamcast.extensions().contains("gdi"));

        // Curated systems keep their data while gaining baseline extensions and aliases.
        SystemCatalog.SystemDef nes = catalog.find("nes");
        assertTrue(nes.extensions().contains("nes"));
        assertTrue(nes.aliases().contains("Famicom"));
    }

    @Test
    void derivesSystemKeysFromInfoFields() {
        assertEquals(List.of("ps2"), catalog.deriveSystemKeysForCore("ps2", null));
        assertEquals(List.of("dreamcast"), catalog.deriveSystemKeysForCore("dreamcast", "Sega - Dreamcast"));
        assertEquals(List.of("c64"), catalog.deriveSystemKeysForCore("commodore_c64", "Commodore 64"));
        // C128 is a known catalog system that is not mapped to any FK platform.
        assertTrue(catalog.deriveSystemKeysForCore("commodore_c128", "C128").isEmpty());
        assertEquals(List.of("gb", "gba"),
                catalog.deriveSystemKeysForCore(null, "Game Boy / Game Boy Color / Game Boy Advance"));
        assertEquals(List.of("prboom"), catalog.deriveSystemKeysForCore("doom", null));
        assertEquals(List.of("x68000"), catalog.deriveSystemKeysForCore("px68k", "Sharp X68000"));
        assertTrue(catalog.deriveSystemKeysForCore(null, null).isEmpty());
        assertTrue(catalog.deriveSystemKeysForCore("", "Mystery Machine").isEmpty());
    }

    @Test
    void biosTableAndGroupsArePreserved() {
        SystemCatalog.SystemDef nds = catalog.find("nds");
        assertNotNull(nds);
        assertFalse(nds.bios().isEmpty());
        assertEquals("melonds", nds.biosCoreOnly());
        SystemCatalog.BiosGroup console = nds.biosGroups().get(0);
        assertEquals("profile", console.type());
        assertEquals("nds", console.defaultProfile());
        assertEquals(2, console.profiles().size());
        assertEquals("DSi", console.profiles().get(1).options().get("melonds_console_mode"));

        SystemCatalog.SystemDef segaCd = catalog.find("segaCD");
        assertNotNull(segaCd);
        SystemCatalog.BiosGroup group = segaCd.biosGroups().get(0);
        assertEquals("multi", group.type());
        assertEquals(3, group.items().size());
    }

    @Test
    void mapsCatalogCoresToSystemKeys() {
        // genesis_plus_gx appears in four Sega systems.
        List<String> sega = catalog.systemKeysForCore("genesis_plus_gx");
        assertTrue(sega.contains("segaMD"));
        assertTrue(sega.contains("segaGG"));
        assertTrue(sega.contains("segaCD"));
        assertTrue(sega.contains("segaMS"));
        assertTrue(catalog.systemKeysForCore("pcsx_rearmed").contains("psx"));
        assertTrue(catalog.systemKeysForCore("nestopia").contains("nes"));
        // mame2003_plus belongs to arcade (mapped) but not to the unmapped "mame" system.
        List<String> mame = catalog.systemKeysForCore("mame2003_plus");
        assertEquals(List.of("arcade"), mame);
    }

    @Test
    void mapsAliasesAndNormalizesCoreIds() {
        assertTrue(catalog.systemKeysForCore("beetle_psx_hw").contains("psx"));
        assertTrue(catalog.systemKeysForCore("Beetle_PSX_HW_libretro").contains("psx"));
        assertTrue(catalog.systemKeysForCore("beetle_saturn").contains("segaSaturn"));
        assertTrue(catalog.systemKeysForCore("bsnes").contains("snes"));
        assertTrue(catalog.systemKeysForCore("genesis_plus_gx_wide").contains("segaMD"));
        assertTrue(catalog.systemKeysForCore("vice_x64").contains("c64"));
        assertTrue(catalog.systemKeysForCore("stella").contains("atari2600"));
        assertTrue(catalog.systemKeysForCore("unknown_core").isEmpty());
        assertTrue(catalog.systemKeysForCore("").isEmpty());
        assertTrue(catalog.systemKeysForCore(null).isEmpty());
    }

    @Test
    void unmappedSystemsAreExcludedFromCoreMapping() {
        SystemCatalog.SystemDef c128 = catalog.find("c128");
        assertNotNull(c128);
        assertFalse(c128.fkMapped());
        // vice_x128 only belongs to c128; no FK platform can map to it.
        assertTrue(catalog.systemKeysForCore("vice_x128").isEmpty());
    }
}

package com.gamelist.guardian.update;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 版本号比较工具单元测试 */
class UpdateVersionTest {

    @Test
    void normalizeStripsWhitespaceAndPrefix() {
        assertEquals("2.0.3", UpdateVersion.normalize(" v2.0.3 "));
        assertEquals("1.4.0", UpdateVersion.normalize("V1.4.0"));
        assertEquals("", UpdateVersion.normalize(null));
        assertEquals("", UpdateVersion.normalize("   "));
    }

    @Test
    void compareNumericSegments() {
        assertTrue(UpdateVersion.compare("2.1", "2.0.3") > 0);
        assertTrue(UpdateVersion.compare("2.0.10", "2.0.9") > 0);
        assertTrue(UpdateVersion.compare("0.1.0", "0.2.0") < 0);
        assertEquals(0, UpdateVersion.compare("v2.1", "2.1.0"));
        assertEquals(0, UpdateVersion.compare("2.1.0+build.5", "2.1"));
    }

    @Test
    void comparePrereleaseLowerThanRelease() {
        assertTrue(UpdateVersion.compare("1.4.0-PREVIEW", "1.4.0") < 0);
        assertTrue(UpdateVersion.compare("1.4.0-PREVIEW", "1.3.8") > 0);
        assertTrue(UpdateVersion.compare("2.0.0-rc.2", "2.0.0-rc.10") < 0);
        assertTrue(UpdateVersion.compare("1.4.0", "1.4.0-PREVIEW") > 0);
    }

    @Test
    void isNewerHandlesBlankAndUnknown() {
        assertFalse(UpdateVersion.isNewer("", "1.0.0"));
        assertFalse(UpdateVersion.isNewer(null, "1.0.0"));
        assertFalse(UpdateVersion.isNewer("abc", "1.0.0"));
        assertTrue(UpdateVersion.isNewer("2.0.0", "1.9.9"));
        assertFalse(UpdateVersion.isNewer("2.0.0", "2.0.0"));
    }
}

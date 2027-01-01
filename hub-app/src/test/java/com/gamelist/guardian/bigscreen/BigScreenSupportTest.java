package com.gamelist.guardian.bigscreen;

import me.friwi.jcefmaven.EnumProgress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 大屏窗口/外壳中不依赖 JCEF 原生库的纯函数测试：
 * 下载文件名清理、重名避让、窗口默认尺寸、系统浏览器开关与加载进度文案。
 */
class BigScreenSupportTest {

    @Test
    void sanitizeFileNameStripsPathsAndIllegalChars() {
        assertEquals("download.bin", BigScreenWindow.sanitizeFileName(null));
        assertEquals("download.bin", BigScreenWindow.sanitizeFileName(""));
        assertEquals("download.bin", BigScreenWindow.sanitizeFileName("   "));
        assertEquals("download.bin", BigScreenWindow.sanitizeFileName("."));
        assertEquals("download.bin", BigScreenWindow.sanitizeFileName(".."));
        assertEquals("download.bin", BigScreenWindow.sanitizeFileName("a/.."));
        assertEquals("settings.json", BigScreenWindow.sanitizeFileName("C:\\Users\\me\\settings.json"));
        assertEquals("settings.json", BigScreenWindow.sanitizeFileName("/tmp/export/settings.json"));
        assertEquals("abc.json", BigScreenWindow.sanitizeFileName("a*b?c.json"));
        assertEquals("abcdef.json", BigScreenWindow.sanitizeFileName("a:b<c>d|e\"f.json"));
        assertEquals("fkl-settings.json", BigScreenWindow.sanitizeFileName("fkl-settings.json..."));
        assertEquals("cfg.json", BigScreenWindow.sanitizeFileName("cfg\u0001.json"));
    }

    @Test
    void uniqueFileAppendsCounterWhenTargetExists(@TempDir Path dir) throws Exception {
        Path first = BigScreenWindow.uniqueFile(dir, "settings.json");
        assertEquals(dir.resolve("settings.json"), first);
        Files.writeString(first, "{}");

        Path second = BigScreenWindow.uniqueFile(dir, "settings.json");
        assertEquals(dir.resolve("settings (1).json"), second);
        Files.writeString(second, "{}");

        Path third = BigScreenWindow.uniqueFile(dir, "settings.json");
        assertEquals(dir.resolve("settings (2).json"), third);

        Path noExt = BigScreenWindow.uniqueFile(dir, "README");
        assertEquals(dir.resolve("README"), noExt);
        Files.writeString(noExt, "x");
        assertEquals(dir.resolve("README (1)"), BigScreenWindow.uniqueFile(dir, "README"));
    }

    @Test
    void defaultWindowedBoundsCentersAt72PercentWithMinimum() {
        Rectangle fullHd = BigScreenWindow.defaultWindowedBounds(new Rectangle(0, 0, 1920, 1080));
        assertEquals(1382, fullHd.width);
        assertEquals(778, fullHd.height);
        assertEquals((1920 - 1382) / 2, fullHd.x);
        assertEquals((1080 - 778) / 2, fullHd.y);

        // 小屏幕：最小 960×600 被屏幕尺寸限制
        Rectangle tiny = BigScreenWindow.defaultWindowedBounds(new Rectangle(0, 0, 800, 600));
        assertEquals(800, tiny.width);
        assertEquals(600, tiny.height);
        assertEquals(0, tiny.x);
        assertEquals(0, tiny.y);

        // 副屏（非零坐标）窗口应位于该屏内并相对其居中
        Rectangle second = BigScreenWindow.defaultWindowedBounds(new Rectangle(1920, 0, 2560, 1440));
        assertEquals(1843, second.width);
        assertEquals(1037, second.height);
        assertEquals(1920 + (2560 - 1843) / 2, second.x);
        assertEquals((1440 - 1037) / 2, second.y);
        assertTrue(new Rectangle(1920, 0, 2560, 1440).contains(second));
    }

    @Test
    void preferSystemBrowserReadsSystemProperty() {
        String key = "hub.bigscreen.browser";
        String previous = System.getProperty(key);
        try {
            System.clearProperty(key);
            assertFalse(BigScreenShell.preferSystemBrowser());
            for (String value : new String[]{"browser", "external", "true", " BROWSER "}) {
                System.setProperty(key, value);
                assertTrue(BigScreenShell.preferSystemBrowser(), value);
            }
            for (String value : new String[]{"", "jcef", "false", "0"}) {
                System.setProperty(key, value);
                assertFalse(BigScreenShell.preferSystemBrowser(), value);
            }
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
        }
    }

    @Test
    void cefProgressDescriptionShowsPercentWhenAvailable() {
        String downloading = CefRuntime.describe(EnumProgress.DOWNLOADING, 0.5f);
        assertTrue(downloading.contains("下载"), downloading);
        assertTrue(downloading.contains("50%"), downloading);

        String extracting = CefRuntime.describe(EnumProgress.EXTRACTING, -1f);
        assertTrue(extracting.contains("解压"), extracting);
        assertFalse(extracting.contains("%"), extracting);

        String initializing = CefRuntime.describe(EnumProgress.INITIALIZING, 1f);
        assertTrue(initializing.contains("Chromium"), initializing);
        assertTrue(initializing.contains("100%"), initializing);

        String unknown = CefRuntime.describe(null, -1f);
        assertTrue(unknown.contains("准备"), unknown);
    }
}

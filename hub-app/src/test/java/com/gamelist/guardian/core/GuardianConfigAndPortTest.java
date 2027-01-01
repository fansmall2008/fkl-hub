package com.gamelist.guardian.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 配置读写与端口探测的单元测试 */
class GuardianConfigAndPortTest {

    @Test
    void saveAndLoadRoundTrip(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("guardian.properties");
        GuardianConfig config = new GuardianConfig();
        config.setFkDir("/opt/frontend-killer/fk");
        config.setFkJar("webGamelistOper-2.1.jar");
        config.setJavaPath("/opt/frontend-killer/runtime/bin/java");
        config.setPortMin(9000);
        config.setPortMax(9010);
        config.setAutoStart(true);
        config.setAutoRestart(false);
        config.setHealthTimeoutSeconds(90);
        config.setUpdateAutoCheck(false);
        config.setUpdateApiBase("https://mirror.example.com/api");
        config.setUpdateHubRepo("me/hub-mirror");
        config.setUpdateFkRepo("me/fk-mirror");
        config.save(file);

        GuardianConfig loaded = GuardianConfig.load(file);
        assertEquals("/opt/frontend-killer/fk", loaded.getFkDir());
        assertEquals("webGamelistOper-2.1.jar", loaded.getFkJar());
        assertEquals("/opt/frontend-killer/runtime/bin/java", loaded.getJavaPath());
        assertEquals(9000, loaded.getPortMin());
        assertEquals(9010, loaded.getPortMax());
        assertTrue(loaded.isAutoStart());
        assertFalse(loaded.isAutoRestart());
        assertEquals(90, loaded.getHealthTimeoutSeconds());
        assertFalse(loaded.isUpdateAutoCheck());
        assertEquals("https://mirror.example.com/api", loaded.getUpdateApiBase());
        assertEquals("me/hub-mirror", loaded.getUpdateHubRepo());
        assertEquals("me/fk-mirror", loaded.getUpdateFkRepo());
    }

    @Test
    void loadMissingFileReturnsDefaults(@TempDir Path dir) {
        GuardianConfig loaded = GuardianConfig.load(dir.resolve("not-exists.properties"));
        assertEquals("", loaded.getFkDir());
        assertEquals(8080, loaded.getPortMin());
        assertEquals(8085, loaded.getPortMax());
        assertFalse(loaded.isAutoStart());
        assertTrue(loaded.isAutoRestart());
        assertEquals(120, loaded.getHealthTimeoutSeconds());
        assertTrue(loaded.isUpdateAutoCheck());
        assertEquals(GuardianConfig.DEFAULT_UPDATE_API_BASE, loaded.getUpdateApiBase());
        assertEquals(GuardianConfig.DEFAULT_UPDATE_HUB_REPO, loaded.getUpdateHubRepo());
        assertEquals(GuardianConfig.DEFAULT_UPDATE_FK_REPO, loaded.getUpdateFkRepo());
    }

    @Test
    void blankUpdateSettingsFallBackToDefaults() {
        GuardianConfig config = new GuardianConfig();
        config.setUpdateApiBase("  ");
        config.setUpdateHubRepo("");
        config.setUpdateFkRepo(null);
        assertEquals(GuardianConfig.DEFAULT_UPDATE_API_BASE, config.getUpdateApiBase());
        assertEquals(GuardianConfig.DEFAULT_UPDATE_HUB_REPO, config.getUpdateHubRepo());
        assertEquals(GuardianConfig.DEFAULT_UPDATE_FK_REPO, config.getUpdateFkRepo());
    }

    @Test
    void portProbeDetectsOccupiedPort() throws Exception {
        int busy;
        try (ServerSocket socket = new ServerSocket(0)) {
            busy = socket.getLocalPort();
            assertFalse(PortFinder.isPortFree(busy), "已监听的端口应判定为占用");
            int picked = PortFinder.findFreePort(busy, Math.min(65535, busy + 20));
            assertNotEquals(busy, picked, "findFreePort 不应返回被占用端口");
            if (picked > 0) {
                assertTrue(PortFinder.isPortFree(picked));
            }
        }
    }
}

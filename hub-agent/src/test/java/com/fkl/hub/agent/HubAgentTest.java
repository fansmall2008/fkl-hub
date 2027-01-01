package com.fkl.hub.agent;

import com.fkl.hub.agent.config.HubConfig;
import com.fkl.hub.agent.config.HubPaths;
import com.fkl.hub.agent.fk.FkAgentLink;
import com.fkl.hub.agent.launch.LaunchException;
import com.fkl.hub.agent.launch.LaunchManager;
import com.fkl.hub.agent.launch.LaunchProfile;
import com.fkl.hub.agent.retro.CoreInfo;
import com.fkl.hub.agent.retro.CoreScanner;
import com.fkl.hub.agent.retro.RetroArchLocator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HubAgentTest {

    @TempDir
    Path tempDir;

    @Test
    void openLoadsPersistedConfigAndCloseReportsStopped() throws Exception {
        Path home = tempDir.resolve("home");
        HubPaths paths = new HubPaths(home);
        HubConfig saved = new HubConfig();
        saved.setFkUrl("http://127.0.0.1:18080");
        saved.setRetroArchPath("/opt/retroarch/retroarch");
        saved.setBigScreenTheme("classic");
        saved.save(paths.configFile());

        HubAgent agent = HubAgent.open(home);
        try {
            assertEquals("http://127.0.0.1:18080", agent.config().getFkUrl());
            assertEquals("/opt/retroarch/retroarch", agent.config().getRetroArchPath());
            assertEquals("classic", agent.config().getBigScreenTheme());
            assertEquals(paths.home(), agent.paths().home());

            agent.start();
            FkAgentLink.Status before = agent.fkLink().status();
            assertEquals(FkAgentLink.State.UNCONFIGURED, before.state());
            assertTrue(before.message().contains("尚未配对"), before.message());

            agent.close();
            assertEquals(FkAgentLink.State.STOPPED, agent.fkLink().status().state());
        } finally {
            agent.close();
        }
    }

    @Test
    void saveConfigPersistsSettingsAndReloadsFkLink() throws Exception {
        Path home = tempDir.resolve("home");
        HubAgent agent = HubAgent.open(home);
        try {
            // No FK url yet: reload clears the client and reports unconfigured.
            agent.config().setFkUrl("");
            agent.saveConfig();
            assertEquals(FkAgentLink.State.UNCONFIGURED, agent.fkLink().status().state());
            assertTrue(agent.fkLink().status().message().contains("未配置 FK 地址"));
            assertTrue(Files.isRegularFile(agent.paths().configFile()));
            assertFalse(agent.fkLink().client().isPresent());

            // With an FK url but no token: reports unpaired.
            agent.config().setFkUrl("http://127.0.0.1:18080");
            agent.config().setFkDeviceName("living-room");
            agent.config().setFkHeartbeatSeconds(45);
            agent.saveConfig();
            assertEquals(FkAgentLink.State.UNCONFIGURED, agent.fkLink().status().state());
            assertTrue(agent.fkLink().status().message().contains("尚未配对"));
            HubConfig reloaded = HubConfig.load(agent.paths().configFile());
            assertEquals("http://127.0.0.1:18080", reloaded.getFkUrl());
            assertEquals("living-room", reloaded.getFkDeviceName());
            assertEquals(45, reloaded.getFkHeartbeatSeconds());

            // With a token (link not started yet): the client is rebuilt and the state is CONNECTING.
            Files.writeString(agent.paths().tokenFile(), "device-token-1\n", StandardCharsets.UTF_8);
            agent.saveConfig();
            assertEquals(FkAgentLink.State.CONNECTING, agent.fkLink().status().state());
            assertTrue(agent.fkLink().client().isPresent());
            assertTrue(agent.fkLink().hasToken());
        } finally {
            agent.close();
        }
    }

    @Test
    void scanCoresCachesResultAndFeedsPlayableSystems() throws Exception {
        Path home = tempDir.resolve("home");
        Path raDir = tempDir.resolve("ra");
        Path coresDir = raDir.resolve("cores");
        Path configDir = raDir.resolve("cfg");
        Files.createDirectories(coresDir);
        Files.createDirectories(configDir.resolve("system"));
        Path exe = raDir.resolve(RetroArchLocator.executableName());
        Files.writeString(exe, "stub");
        Path infoFile = coresDir.resolve("pcsx_rearmed_libretro.info");
        Files.writeString(infoFile,
                "library_name = \"PCSX-ReARMed\"\ndisplay_name = \"Sony - PlayStation (PCSX ReARMed)\"\n"
                        + "supported_extensions = \"bin|cue|iso|chd\"\n");
        Files.writeString(coresDir.resolve("pcsx_rearmed_libretro" + CoreScanner.binarySuffix()), "core");

        HubPaths paths = new HubPaths(home);
        paths.ensureDirectories();
        HubConfig config = new HubConfig();
        config.setRetroArchPath(exe.toString());
        config.setRetroArchConfigDir(configDir.toString());
        config.setRetroArchCoresDir(coresDir.toString());
        HubAgent agent = new HubAgent(paths, config);
        try {
            List<CoreInfo> cores = agent.scanCores();
            assertEquals(1, cores.size());
            assertEquals("pcsx-rearmed", cores.get(0).coreId());
            assertTrue(cores.get(0).installed());
            assertEquals(List.of("psx"), agent.playableSystems());

            // Result is cached: removing the info file does not change the scan until invalidated.
            Files.delete(infoFile);
            assertEquals(1, agent.scanCores().size());
            assertEquals(List.of("psx"), agent.playableSystems());

            agent.invalidateCores();
            assertTrue(agent.scanCores().isEmpty());
            assertTrue(agent.playableSystems().isEmpty());
        } finally {
            agent.close();
        }
    }

    @Test
    void resolveInstallHonoursProfileProviderExecutable() throws Exception {
        Path home = tempDir.resolve("home");
        Path raDir = tempDir.resolve("ra");
        Path coresDir = raDir.resolve("cores");
        Files.createDirectories(coresDir);
        Path exe = raDir.resolve(RetroArchLocator.executableName());
        Files.writeString(exe, "stub");
        HubPaths paths = new HubPaths(home);
        paths.ensureDirectories();
        LaunchProfile profile = new LaunchProfile();
        profile.getProvider().setExecutable(exe.toString());
        profile.getProvider().setCoresDir(coresDir.toString());
        profile.save(paths.launchProfileFile());

        HubAgent agent = new HubAgent(paths, new HubConfig());
        try {
            assertTrue(agent.launchManager().resolveInstall() != null);
            assertEquals(coresDir.toAbsolutePath().normalize(), agent.launchManager().resolveInstall().coresDir());
            assertTrue(agent.scanCores().isEmpty());
        } finally {
            agent.close();
        }
    }

    @Test
    void launchGameWithoutPairedFkFails() throws Exception {
        HubPaths paths = new HubPaths(tempDir.resolve("home"));
        paths.ensureDirectories();
        HubAgent agent = new HubAgent(paths, new HubConfig());
        try {
            LaunchException ex = assertThrows(LaunchException.class,
                    () -> agent.launchGame(101L, null, null));
            assertEquals(LaunchException.LAUNCH_FAILED, ex.code());
            assertTrue(ex.getMessage().contains("尚未连接 Frontend-Killer"), ex.getMessage());
            assertFalse(agent.launchManager().isRunning());
            assertEquals(LaunchManager.Status.idle(), agent.launchManager().status());
        } finally {
            agent.close();
        }
    }
}

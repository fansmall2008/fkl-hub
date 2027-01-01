package com.fkl.hub.agent.launch;

import com.fkl.hub.agent.config.HubConfig;
import com.fkl.hub.agent.config.HubPaths;
import com.fkl.hub.agent.retro.CoreScanner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaunchManagerTest {

    private static final String PSX_BIOS_JSON = "{\"success\":true,\"platformId\":3,\"systemKey\":\"psx\","
            + "\"hasBiosTable\":true,\"biosRequiredSatisfied\":true,\"missingRequired\":[],\"entries\":["
            + "{\"file\":\"scph5501.bin\",\"desc\":\"US\",\"requirement\":\"conditional\",\"coreOnly\":null,"
            + "\"alias\":null,\"installed\":true,\"sizeBytes\":4,\"fileId\":\"f-bios\"},"
            + "{\"file\":\"scph5500.bin\",\"desc\":\"JP\",\"requirement\":\"conditional\",\"coreOnly\":null,"
            + "\"alias\":null,\"installed\":false,\"sizeBytes\":null,\"fileId\":null}]}";

    @TempDir
    Path tempDir;

    private FakeFkServer server;
    private HubPaths paths;
    private HubConfig config;
    private Path coresDir;
    private Path configDir;
    private Path javaExe;
    private LaunchProfile profile;

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeFkServer();
        server.biosJson = PSX_BIOS_JSON;
        server.files.put("f-bios", "BISO".getBytes(StandardCharsets.UTF_8));

        paths = new HubPaths(tempDir.resolve("home"));
        paths.ensureDirectories();

        Path raDir = tempDir.resolve("ra");
        coresDir = raDir.resolve("cores");
        configDir = raDir.resolve("cfg");
        Files.createDirectories(coresDir);
        Files.createDirectories(configDir.resolve("system"));
        String suffix = CoreScanner.binarySuffix();
        Files.writeString(coresDir.resolve("pcsx_rearmed_libretro" + suffix), "core");
        Files.writeString(coresDir.resolve("pcsx_rearmed_libretro.info"),
                "library_name = \"PCSX-ReARMed\"\ndisplay_name = \"Sony - PlayStation (PCSX ReARMed)\"\n"
                        + "corename = \"PCSX-ReARMed\"\nsupported_extensions = \"bin|cue|iso|chd\"\n");

        config = new HubConfig();
        config.setRetroArchConfigDir(configDir.toString());
        config.setRetroArchCoresDir(coresDir.toString());
        config.setRetroArchExtraArgs("--verbose");

        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        javaExe = Paths.get(System.getProperty("java.home"), "bin", os.contains("win") ? "java.exe" : "java");
        assertTrue(Files.isRegularFile(javaExe), "test JVM executable must exist: " + javaExe);

        Path testClasses = Paths.get(SleepMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        profile = new LaunchProfile();
        profile.getProvider().setExecutable(javaExe.toString());
        profile.getProvider().setArgsTemplate("-cp \"" + testClasses
                + "\" com.fkl.hub.agent.launch.SleepMain 30000 -L {core} {rom} {fullscreen}");
        profile.save(paths.launchProfileFile());
    }

    @AfterEach
    void tearDown() {
        server.close();
        // Windows 上被 destroy() 终止的子进程会稍后释放 retroarch.log 与工作目录句柄；
        // 留出一点时间给 JUnit 清理 @TempDir，避免清理时报“另一个程序正在使用此文件”。
        try {
            Thread.sleep(300);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(BooleanSupplier condition, long timeoutMillis, String what)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Timed out waiting for " + what);
    }

    @Test
    void launchPsxStagesBiosBuildsCommandAndTracksProcess() throws Exception {
        LaunchManager manager = new LaunchManager(paths, config);
        List<LaunchManager.Status> statuses = new CopyOnWriteArrayList<>();
        manager.addListener(statuses::add);
        List<String> progress = new ArrayList<>();
        try {
            LaunchManager.LaunchResult result = manager.launch(server.client(), 101L, null, progress::add);

            assertEquals(101L, result.gameId());
            assertEquals("Test Game", result.gameName());
            assertEquals("psx", result.systemKey());
            assertEquals("pcsx-rearmed", result.coreId());
            Path corePath = coresDir.resolve("pcsx_rearmed_libretro" + CoreScanner.binarySuffix())
                    .toAbsolutePath().normalize();
            assertEquals(corePath, result.corePath());

            // ROM cached with its original file name.
            Path romFile = paths.romCacheDir().resolve("p3").resolve("101").resolve("game.cue")
                    .toAbsolutePath().normalize();
            assertEquals(romFile, result.romFile());
            assertEquals("ROM!", Files.readString(romFile, StandardCharsets.UTF_8));

            assertTrue(result.fullscreen());
            List<String> cmd = result.command();
            assertEquals(javaExe.toAbsolutePath().normalize().toString(), cmd.get(0));
            int idxL = cmd.indexOf("-L");
            assertTrue(idxL >= 0);
            assertEquals(corePath.toString(), cmd.get(idxL + 1));
            int idxRom = cmd.indexOf(romFile.toString());
            assertTrue(idxRom > idxL);
            assertTrue(cmd.contains("--fullscreen"));
            int idxAppend = cmd.indexOf("--appendconfig");
            assertTrue(idxAppend > idxRom);
            Path overrideCfg = paths.gameRuntimeDir(101).resolve("override.cfg").toAbsolutePath().normalize();
            assertEquals(overrideCfg, result.overrideConfig());
            assertEquals(overrideCfg.toString(), cmd.get(idxAppend + 1));
            // hub.properties extra args follow the appendconfig; there are no layer extra args here.
            assertEquals("--verbose", cmd.get(idxAppend + 2));
            assertEquals(idxAppend + 2, cmd.size() - 1);

            // BIOS: only the selected file for the mapped core option is cached, staged and written.
            assertEquals(List.of("scph5501.bin"), result.biosFiles());
            assertFalse(result.biosCoreAutoSelect());
            assertEquals(Map.of("pcsx_rearmed_bios", "scph5501.bin"), result.configOverrides());
            Path cachedBios = paths.biosCacheDir().resolve("psx").resolve("scph5501.bin");
            assertTrue(Files.isRegularFile(cachedBios));
            Path stagedBios = paths.gameRuntimeDir(101).resolve("bios").resolve("scph5501.bin");
            assertTrue(Files.isRegularFile(stagedBios));
            assertEquals("BISO", Files.readString(stagedBios, StandardCharsets.UTF_8));
            String cfgText = Files.readString(overrideCfg, StandardCharsets.UTF_8);
            String stageDir = paths.gameRuntimeDir(101).resolve("bios").toAbsolutePath().normalize()
                    .toString().replace('\\', '/');
            assertTrue(cfgText.contains("system_directory = \"" + stageDir + "\""), cfgText);
            assertTrue(cfgText.contains("pcsx_rearmed_bios = \"scph5501.bin\""), cfgText);
            assertEquals(1, server.hits("f-bios"));
            assertEquals(1, server.hits("f-rom"));
            assertTrue(result.warnings().isEmpty(), "unexpected warnings: " + result.warnings());
            assertFalse(progress.isEmpty());
            assertTrue(progress.contains("启动 RetroArch…"));

            // Process tracking and heartbeat supplier.
            assertEquals(Long.valueOf(101L), manager.runningGameId());
            assertTrue(manager.isRunning());
            LaunchManager.Status status = manager.status();
            assertTrue(status.running());
            assertEquals(101L, status.gameId());
            assertEquals("pcsx-rearmed", status.coreId());
            assertEquals(result.pid(), status.pid());
            assertFalse(statuses.isEmpty());
            assertTrue(statuses.get(0).running());
            assertEquals(101L, statuses.get(0).gameId());

            // Single instance: a second launch is rejected while the first is running.
            LaunchException busy = assertThrows(LaunchException.class,
                    () -> manager.launch(server.client(), 102L, null, null));
            assertEquals(LaunchException.ALREADY_RUNNING, busy.code());

            // Stopping clears the tracked session.
            assertTrue(manager.stopCurrent());
            await(() -> !manager.isRunning() && manager.runningGameId() == null, 5000, "process exit");
            await(() -> statuses.stream().anyMatch(s -> !s.running()), 5000, "idle status");
            assertNull(manager.runningGameId());
        } finally {
            manager.close();
        }
    }

    @Test
    void fullscreenOverrideAndLayerExtraArgsAreApplied() throws Exception {
        profile.ensurePlatform(3).setFullscreen(false);
        profile.ensureGame(101).setExtraArgs("--shader glsl");
        profile.save(paths.launchProfileFile());
        LaunchManager manager = new LaunchManager(paths, config);
        try {
            LaunchManager.LaunchResult result = manager.launch(server.client(), 101L, null, null);
            assertFalse(result.fullscreen());
            List<String> cmd = result.command();
            assertFalse(cmd.contains("--fullscreen"));
            int idxAppend = cmd.indexOf("--appendconfig");
            assertTrue(idxAppend > 0);
            assertEquals(List.of("--verbose", "--shader", "glsl"), cmd.subList(idxAppend + 2, cmd.size()));
            assertEquals(Long.valueOf(101L), manager.runningGameId());
            manager.stopCurrent();
            await(() -> manager.runningGameId() == null, 5000, "process exit");
        } finally {
            manager.close();
        }
    }

    @Test
    void missingRequiredBiosBlocksLaunch() {
        server.biosJson = "{\"success\":true,\"platformId\":3,\"systemKey\":\"psx\",\"hasBiosTable\":true,"
                + "\"biosRequiredSatisfied\":false,\"missingRequired\":[\"scph5501.bin\"],\"entries\":[]}";
        LaunchManager manager = new LaunchManager(paths, config);
        try {
            LaunchException ex = assertThrows(LaunchException.class,
                    () -> manager.launch(server.client(), 101L, null, null));
            assertEquals(LaunchException.BIOS_REQUIRED_MISSING, ex.code());
            assertTrue(ex.getMessage().contains("scph5501.bin"), ex.getMessage());
            assertNull(manager.runningGameId());
            assertFalse(manager.isRunning());
            assertFalse(Files.exists(paths.gameRuntimeDir(101).resolve("override.cfg")));
            assertEquals(0, server.hits("f-bios"));
        } finally {
            manager.close();
        }
    }

    @Test
    void launchesSystemResolvedByFkSystemId() throws Exception {
        String suffix = CoreScanner.binarySuffix();
        Files.writeString(coresDir.resolve("pcsx2_libretro" + suffix), "core");
        Files.writeString(coresDir.resolve("pcsx2_libretro.info"), String.join("\n",
                "display_name = \"Sony - PlayStation 2 (PCSX2)\"",
                "corename = \"PCSX2\"",
                "systemname = \"Sony - PlayStation 2\"",
                "systemid = \"ps2\"",
                "supported_extensions = \"iso|chd|bin|cue\""));
        // FK only knows the original web-player systems, so systemKey stays empty/unknown and
        // the hub has to fall back to the baseline system id.
        server.setGame(103, "PS2 Game", 3, 58L, "unknownsys");
        LaunchManager manager = new LaunchManager(paths, config);
        try {
            LaunchManager.LaunchResult result = manager.launch(server.client(), 103L, null, null);
            assertEquals("ps2", result.systemKey());
            assertEquals("pcsx2", result.coreId());
            assertTrue(result.biosFiles().isEmpty());
            assertEquals(Long.valueOf(103L), manager.runningGameId());
            assertTrue(manager.stopCurrent());
            await(() -> manager.runningGameId() == null, 5000, "process exit");
        } finally {
            manager.close();
        }
    }

    @Test
    void unsupportedSystemIsRejected() {
        server.setGame(102, "Unknown", 9, 99999L, "unknownsys");
        LaunchManager manager = new LaunchManager(paths, config);
        try {
            LaunchException ex = assertThrows(LaunchException.class,
                    () -> manager.launch(server.client(), 102L, null, null));
            assertEquals(LaunchException.UNSUPPORTED_SYSTEM, ex.code());
            assertNull(manager.runningGameId());
        } finally {
            manager.close();
        }
    }

    @Test
    void missingRetroArchIsReportedBeforeTouchingFk() throws Exception {
        profile.getProvider().setExecutable("");
        profile.save(paths.launchProfileFile());
        config.setRetroArchPath(tempDir.resolve("no-such-retroarch").resolve("retroarch.exe").toString());
        LaunchManager manager = new LaunchManager(paths, config);
        try {
            LaunchException ex = assertThrows(LaunchException.class,
                    () -> manager.launch(server.client(), 101L, null, null));
            assertEquals(LaunchException.NO_RETROARCH, ex.code());
            assertNull(manager.runningGameId());
        } finally {
            manager.close();
        }
    }
}

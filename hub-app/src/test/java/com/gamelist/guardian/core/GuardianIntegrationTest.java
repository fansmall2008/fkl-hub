package com.gamelist.guardian.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 守护核心集成测试：用真实的 FK 主程序 JAR 验证启动 / 探活 / 重启 / 优雅停机 /
 * 崩溃自动重启 / 外部实例接管。
 *
 * 前置：项目根目录已执行 mvn clean package 生成 target/webGamelistOper-*.jar。
 * 为避免污染仓库数据，FK 的运行工作目录（cwd）为 @TempDir 下的临时目录，
 * JAR 本身通过配置指向仓库 target 下的真实 JAR。
 */
class GuardianIntegrationTest {

    private static final int PORT_MIN = 18180;
    private static final int PORT_MAX = 18185;
    private static final long START_TIMEOUT_SECONDS = 180;

    private static Path repoRoot;
    private static Path fkJar;
    private static String javaExe;

    private ProcessManager manager;
    private Path fkWork;
    private Path home;

    @BeforeAll
    static void locateFk() throws IOException {
        Path cwd = Paths.get("").toAbsolutePath().normalize();
        Path candidate = cwd;
        for (int i = 0; i < 4 && candidate != null && repoRoot == null; i++) {
            Path jar = findFkJar(candidate.resolve("target"));
            if (jar != null) {
                repoRoot = candidate;
                fkJar = jar;
            }
            candidate = candidate.getParent();
        }
        assertNotNull(repoRoot, "未找到 FK 主程序 JAR，请先在项目根目录执行 mvn clean package");
        Path javaHome = Paths.get(System.getProperty("java.home"));
        Path winJava = javaHome.resolve("bin").resolve("java.exe");
        Path nixJava = javaHome.resolve("bin").resolve("java");
        javaExe = Files.isRegularFile(winJava) ? winJava.toString() : nixJava.toString();
    }

    private static Path findFkJar(Path targetDir) {
        if (!Files.isDirectory(targetDir)) {
            return null;
        }
        List<Path> jars = new ArrayList<>();
        try (Stream<Path> s = Files.list(targetDir)) {
            s.forEach(p -> {
                String n = p.getFileName().toString().toLowerCase();
                if (n.startsWith("webgamelistoper-") && n.endsWith(".jar") && Files.isRegularFile(p)) {
                    jars.add(p);
                }
            });
        } catch (IOException e) {
            return null;
        }
        return jars.stream()
                .max(Comparator.comparingLong(p -> {
                    try {
                        return Files.getLastModifiedTime(p).toMillis();
                    } catch (IOException e) {
                        return 0L;
                    }
                }))
                .orElse(null);
    }

    @TempDir
    Path tempRoot;

    private GuardianConfig prepare(boolean autoRestart) throws IOException {
        home = Files.createDirectories(tempRoot.resolve("home"));
        Files.createDirectories(home.resolve("logs"));
        fkWork = Files.createDirectories(tempRoot.resolve("fk"));
        Files.createDirectories(fkWork.resolve("data/database"));
        Files.createDirectories(fkWork.resolve("data/rom-db/metadat"));
        Files.createDirectories(fkWork.resolve("data/rom-db/rdb"));
        Files.createDirectories(fkWork.resolve("data/input"));
        Files.createDirectories(fkWork.resolve("data/work"));
        Files.createDirectories(fkWork.resolve("logs"));
        copyDirIfExists(repoRoot.resolve("data/rules"), fkWork.resolve("data/rules"));
        copyDirIfExists(repoRoot.resolve("data/themes"), fkWork.resolve("data/themes"));

        GuardianConfig config = new GuardianConfig();
        config.setFkDir(fkWork.toString());
        config.setFkJar(fkJar.toString());
        config.setJavaPath(javaExe);
        config.setPortMin(PORT_MIN);
        config.setPortMax(PORT_MAX);
        config.setAutoRestart(autoRestart);
        config.setHealthTimeoutSeconds(120);
        return config;
    }

    private static void copyDirIfExists(Path src, Path dst) throws IOException {
        if (!Files.isDirectory(src)) {
            return;
        }
        try (Stream<Path> s = Files.walk(src)) {
            for (Path p : s.toList()) {
                Path target = dst.resolve(src.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(p, target);
                }
            }
        }
    }

    @AfterEach
    void cleanup() throws Exception {
        if (manager != null) {
            try {
                FkStatus s = manager.status();
                if (s.pid > 0) {
                    manager.stopForExit();
                } else {
                    manager.shutdown();
                }
            } finally {
                manager = null;
            }
        }
    }

    @Test
    void startRestartAndGracefulStop() throws Exception {
        GuardianConfig config = prepare(false);
        manager = new ProcessManager(config, home);
        manager.init();

        manager.requestStart();
        await("FK 启动并探活正常", START_TIMEOUT_SECONDS, () -> {
            FkStatus s = manager.status();
            return s.state == FkState.RUNNING && s.healthy && s.pid > 0;
        });
        FkStatus running = manager.status();
        assertFalse(running.adopted, "由守护启动的实例不应标记为外部接管");
        assertTrue(running.port >= PORT_MIN && running.port <= PORT_MAX, "端口应在配置范围内: " + running.port);

        // HTTP 探活
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        HttpResponse<String> resp = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + running.port + "/api/auth/status"))
                        .timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode());
        assertTrue(resp.body().contains("authenticated"), "响应应包含 authenticated: " + resp.body());

        long firstPid = running.pid;
        Path appLog = fkWork.resolve("logs/application.log");
        assertTrue(Files.isRegularFile(appLog), "FK 应写出 logs/application.log");

        // 重启：新 PID 且旧进程退出
        manager.requestRestart();
        await("FK 重启完成", START_TIMEOUT_SECONDS, () -> {
            FkStatus s = manager.status();
            return s.state == FkState.RUNNING && s.healthy && s.pid > 0 && s.pid != firstPid;
        });
        long secondPid = manager.status().pid;
        assertNotEquals(firstPid, secondPid);
        await("旧 PID 已退出", 20, () -> !isAlive(firstPid));

        // 停止：走优雅停机
        manager.requestStop();
        await("FK 停止", 60, () -> {
            FkStatus s = manager.status();
            return s.state == FkState.STOPPED && s.pid == 0;
        });
        await("新 PID 已退出", 20, () -> !isAlive(secondPid));

        String logContent = Files.readString(appLog, StandardCharsets.UTF_8);
        assertTrue(logContent.contains("收到守护程序停机指令"), "日志应包含优雅停机记录");
    }

    @Test
    void autoRestartAfterCrash() throws Exception {
        GuardianConfig config = prepare(true);
        manager = new ProcessManager(config, home);
        manager.init();

        manager.requestStart();
        await("FK 启动并探活正常", START_TIMEOUT_SECONDS, () -> {
            FkStatus s = manager.status();
            return s.state == FkState.RUNNING && s.healthy && s.pid > 0;
        });
        long crashedPid = manager.status().pid;

        // 模拟崩溃：强杀 FK 进程
        ProcessHandle.of(crashedPid).ifPresent(ProcessHandle::destroyForcibly);
        await("检测到 FK 异常退出", 30, () -> {
            FkStatus s = manager.status();
            return s.state == FkState.STOPPED && s.message != null && s.message.contains("异常退出");
        });

        // 自动重启（退避约 3 秒 + 启动耗时）
        await("自动重启成功", START_TIMEOUT_SECONDS, () -> {
            FkStatus s = manager.status();
            return s.state == FkState.RUNNING && s.healthy && s.pid > 0 && s.pid != crashedPid;
        });
        assertNotEquals(crashedPid, manager.status().pid);
    }

    @Test
    void adoptsExternalInstanceAndStopsGracefully() throws Exception {
        GuardianConfig config = prepare(false);
        int port = PortFinder.findFreePort(PORT_MIN, PORT_MAX);
        assertTrue(port > 0, "端口范围应至少有一个空闲端口");

        String externalToken = "externaltoken123456";
        Path outLog = home.resolve("logs/external-stdout.log");
        Path errLog = home.resolve("logs/external-stderr.log");
        ProcessBuilder pb = new ProcessBuilder(
                javaExe, "-jar", fkJar.toString(),
                "--server.port=" + port,
                "--fk.guardian.token=" + externalToken);
        pb.directory(fkWork.toFile());
        pb.redirectOutput(ProcessBuilder.Redirect.to(outLog.toFile()));
        pb.redirectError(ProcessBuilder.Redirect.to(errLog.toFile()));
        Process external = pb.start();
        try {
            await("外部 FK 实例启动", START_TIMEOUT_SECONDS, () -> HealthProbe.isFkAlive(port));

            manager = new ProcessManager(config, home);
            manager.init();
            await("接管外部实例", 30, () -> {
                FkStatus s = manager.status();
                return s.state == FkState.RUNNING && s.adopted && s.pid == external.pid() && s.port == port;
            });

            // 停止：应利用解析到的停机令牌优雅停机
            manager.requestStop();
            await("外部实例被优雅停止", 60, () -> {
                FkStatus s = manager.status();
                return s.state == FkState.STOPPED && s.pid == 0 && !external.isAlive();
            });
            assertTrue(external.waitFor(10, TimeUnit.SECONDS), "外部 FK 进程应已退出");

            Path appLog = fkWork.resolve("logs/application.log");
            String logContent = Files.readString(appLog, StandardCharsets.UTF_8);
            assertTrue(logContent.contains("收到守护程序停机指令"), "接管实例应可优雅停机");
        } finally {
            if (external.isAlive()) {
                external.destroyForcibly();
                external.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void adoptsOwnInstanceFromStateFileAfterGuardianRestart() throws Exception {
        GuardianConfig config = prepare(false);
        ProcessManager first = new ProcessManager(config, home);
        first.init();
        first.requestStart();
        await("首次启动 FK", START_TIMEOUT_SECONDS, () -> {
            FkStatus s = first.status();
            return s.state == FkState.RUNNING && s.healthy && s.pid > 0;
        });
        long pid = first.status().pid;
        int port = first.status().port;
        Path stateFile = home.resolve("fk-runtime.state");
        assertTrue(Files.isRegularFile(stateFile), "启动后应写出运行态记录");

        // 模拟「仅退出守护」：只关闭守护线程池，FK 继续运行
        first.shutdown();

        // 新守护实例（同一 home）从运行态记录接管
        manager = new ProcessManager(config, home);
        manager.init();
        await("从运行态记录接管 FK", 30, () -> {
            FkStatus s = manager.status();
            return s.state == FkState.RUNNING && s.adopted && s.pid == pid && s.port == port;
        });

        manager.requestStop();
        await("接管实例优雅停止", 60, () -> {
            FkStatus s = manager.status();
            return s.state == FkState.STOPPED && s.pid == 0 && !isAlive(pid);
        });
        assertFalse(Files.exists(stateFile), "停止后应清理运行态记录");
    }

    private static boolean isAlive(long pid) {
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private static void await(String what, long timeoutSeconds, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(500);
        }
        fail("等待超时: " + what);
    }
}

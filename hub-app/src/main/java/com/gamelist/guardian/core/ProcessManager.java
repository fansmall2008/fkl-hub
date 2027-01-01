package com.gamelist.guardian.core;

import com.gamelist.guardian.Log;
import com.gamelist.guardian.i18n.I18n;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * FK 主程序的进程管理器（守护核心）：
 * - 启动：在配置端口范围内挑空闲端口 → java -jar fk.jar --server.port=N --fk.guardian.token=T（工作目录固定为 FK 根目录）
 *   → 轮询 /api/auth/status 探活通过才算运行中；
 * - 停止：优先调用 FK 本机优雅停机端点（带守护令牌），超时回退 destroy / destroyForcibly；
 * - 重启：停 → 等退出 → 再启；
 * - 接管：发现已有 FK 实例（例如守护重启前留下的子进程，或手动启动的实例）时接管其状态；
 * - 崩溃自动重启（可开关，带退避）。
 *
 * 线程模型：所有状态变更都在单线程 controlExecutor 中串行执行；监控任务也投递到该线程，避免并发改状态。
 */
public class ProcessManager {

    private static final Pattern PORT_ARG = Pattern.compile("--server\\.port=(\\d+)");
    private static final String TOKEN_ARG_PREFIX = "--fk.guardian.token=";
    private static final int MONITOR_INTERVAL_MS = 2000;

    private final GuardianConfig config;
    private final Path home;
    private final Path stdoutLog;
    private final Path stderrLog;
    private final Path stateFile;

    private final ExecutorService controlExecutor = Executors.newSingleThreadExecutor(r -> daemon(r, "fk-control"));
    private final ScheduledExecutorService monitorScheduler =
            Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "fk-monitor"));
    private final List<Consumer<FkStatus>> listeners = new CopyOnWriteArrayList<>();
    private final SecureRandom random = new SecureRandom();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    private volatile FkStatus status = FkStatus.stopped(I18n.t("proc.msg.notRunning"));

    // 以下运行态字段只在 controlExecutor 线程中读写
    private Process process;
    private long adoptedPid;
    private boolean adopted;
    private int activePort;
    private String activeToken = "";
    private long startedAtMillis;

    private volatile boolean autoRestartScheduled;
    private int restartAttempts;
    private int idleTicks;

    public ProcessManager(GuardianConfig config, Path home) {
        this.config = config;
        this.home = home;
        this.stdoutLog = home.resolve("logs").resolve("fk-stdout.log");
        this.stderrLog = home.resolve("logs").resolve("fk-stderr.log");
        this.stateFile = home.resolve("fk-runtime.state");
    }

    public GuardianConfig config() {
        return config;
    }

    public Path home() {
        return home;
    }

    public Path stdoutLog() {
        return stdoutLog;
    }

    public Path stderrLog() {
        return stderrLog;
    }

    public FkStatus status() {
        return status;
    }

    public void addListener(Consumer<FkStatus> listener) {
        listeners.add(listener);
    }

    public void removeListener(Consumer<FkStatus> listener) {
        listeners.remove(listener);
    }

    private void publish(FkStatus snapshot) {
        this.status = snapshot;
        for (Consumer<FkStatus> listener : listeners) {
            try {
                listener.accept(snapshot);
            } catch (Exception ignored) {
                // 界面回调异常不影响守护逻辑
            }
        }
    }

    private void update(FkState state, long pid, int port, long startedAt, boolean healthy,
                        boolean isAdopted, String message, Integer lastExitCode) {
        publish(new FkStatus(state, pid, port, startedAt, healthy, isAdopted, message, lastExitCode));
    }

    // ------------------------------------------------------------------ 生命周期

    /** 启动后台监控与初始接管扫描（不会阻塞调用线程） */
    public void init() {
        monitorScheduler.scheduleWithFixedDelay(() -> submitQuietly(this::monitorCheck),
                500, MONITOR_INTERVAL_MS, TimeUnit.MILLISECONDS);
        submitQuietly(this::adoptExisting);
    }

    public void requestStart() {
        submitQuietly(() -> {
            try {
                startInternal();
            } catch (Exception e) {
                Log.error("启动 FK 失败", e);
                failStart(I18n.t("proc.msg.startFailed", e.getMessage()));
            }
        });
    }

    public void requestStop() {
        submitQuietly(() -> {
            try {
                stopInternal(false);
            } catch (Exception e) {
                Log.error("停止 FK 失败", e);
            }
        });
    }

    public void requestRestart() {
        submitQuietly(() -> {
            try {
                stopInternal(true);
                startInternal();
            } catch (Exception e) {
                Log.error("重启 FK 失败", e);
                failStart(I18n.t("proc.msg.restartFailed", e.getMessage()));
            }
        });
    }

    /** 退出守护时同步停止 FK 并关闭线程池 */
    public void stopForExit() {
        try {
            Future<?> future = controlExecutor.submit(() -> {
                try {
                    stopInternal(false);
                } catch (Exception e) {
                    Log.error("退出时停止 FK 失败", e);
                }
            });
            future.get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            Log.error("等待 FK 停止超时", e);
        } finally {
            shutdown();
        }
    }

    public void shutdown() {
        monitorScheduler.shutdownNow();
        controlExecutor.shutdownNow();
    }

    /**
     * 升级前同步停止 FK（在控制线程排队执行并等待完成），返回停止前 FK 是否处于运行状态。
     * 与 stopForExit 不同，停止后不关闭线程池，便于替换程序文件后 requestStart 重启。
     */
    public boolean stopForUpgrade() {
        try {
            Future<Boolean> future = controlExecutor.submit(() -> {
                FkStatus s = status;
                boolean active = s.pid > 0 && (s.state == FkState.RUNNING || s.state == FkState.ERROR);
                stopInternal(false);
                return active;
            });
            return future.get(90, TimeUnit.SECONDS);
        } catch (Exception e) {
            Log.warn("等待 FK 停止失败: " + e.getMessage());
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    private void submitQuietly(Runnable task) {
        try {
            if (!controlExecutor.isShutdown()) {
                controlExecutor.submit(task);
            }
        } catch (RejectedExecutionException ignored) {
            // 守护正在退出
        }
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    // ------------------------------------------------------------------ 路径解析

    /** 解析 FK 主程序根目录：配置优先，其次自动探测（打包内置 fk/ 或同级 Frontend-Killer/、源码仓库根目录） */
    public Path resolveFkDir() {
        String configured = config.getFkDir();
        if (configured != null && !configured.isBlank()) {
            Path p = Paths.get(configured).toAbsolutePath().normalize();
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        Path base = GuardianPaths.appBase();
        List<Path> candidates = new ArrayList<>();
        candidates.add(base.resolve("fk"));
        candidates.add(base.resolve("Frontend-Killer"));
        candidates.add(base);
        Path baseParent = base.getParent();
        if (baseParent != null) {
            candidates.add(baseParent.resolve("Frontend-Killer"));
            candidates.add(baseParent.resolve("fk"));
            candidates.add(baseParent);
        }
        Path cwd = Paths.get("").toAbsolutePath().normalize();
        candidates.add(cwd);
        if (cwd.getParent() != null) {
            candidates.add(cwd.getParent());
        }
        for (Path candidate : candidates) {
            try {
                if (Files.isDirectory(candidate) && looksLikeFkDir(candidate)) {
                    return candidate.toAbsolutePath().normalize();
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private boolean looksLikeFkDir(Path dir) {
        if (findJarIn(dir) != null) {
            return true;
        }
        return Files.isRegularFile(dir.resolve("pom.xml"))
                && Files.isRegularFile(dir.resolve("src/main/resources/application.properties"));
    }

    /** 解析要运行的 FK jar：配置优先，其次在 fkDir、fkDir/target、fkDir/app 下找最新的 webGamelistOper-*.jar */
    public Path resolveFkJar(Path fkDir) {
        if (fkDir == null) {
            return null;
        }
        String configuredJar = config.getFkJar();
        if (configuredJar != null && !configuredJar.isBlank()) {
            Path p = Paths.get(configuredJar);
            if (p.isAbsolute()) {
                if (Files.isRegularFile(p)) {
                    return p.normalize();
                }
            } else {
                Path relFk = fkDir.resolve(configuredJar);
                if (Files.isRegularFile(relFk)) {
                    return relFk.normalize();
                }
                Path relHome = home.resolve(configuredJar);
                if (Files.isRegularFile(relHome)) {
                    return relHome.normalize();
                }
            }
            Log.warn("配置的 FK JAR 不存在: " + configuredJar + "，将自动查找");
        }
        return findJarIn(fkDir);
    }

    private Path findJarIn(Path dir) {
        Path best = null;
        long bestTime = Long.MIN_VALUE;
        for (Path d : List.of(dir, dir.resolve("target"), dir.resolve("app"))) {
            if (!Files.isDirectory(d)) {
                continue;
            }
            try (Stream<Path> stream = Files.list(d)) {
                List<Path> entries = stream.toList();
                for (Path p : entries) {
                    String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (name.startsWith("webgamelistoper-") && name.endsWith(".jar") && Files.isRegularFile(p)) {
                        long modified = Files.getLastModifiedTime(p).toMillis();
                        if (modified > bestTime) {
                            bestTime = modified;
                            best = p;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return best;
    }

    /** 解析 java 可执行文件：配置优先 → 守护自带运行时（打包后为内置 runtime）→ JAVA_HOME → PATH */
    public String resolveJavaExecutable() {
        String configured = config.getJavaPath();
        if (configured != null && !configured.isBlank()) {
            Path p = Paths.get(configured).toAbsolutePath().normalize();
            if (Files.isDirectory(p)) {
                Path exe = findJavaInBin(p.resolve("bin"));
                if (exe != null) {
                    return exe.toString();
                }
                exe = findJavaInBin(p);
                if (exe != null) {
                    return exe.toString();
                }
            } else if (Files.isRegularFile(p)) {
                return p.toString();
            }
            Log.warn("配置的 Java 路径不可用: " + configured + "，将自动查找");
        }
        Path own = findJavaInBin(Paths.get(System.getProperty("java.home"), "bin"));
        if (own != null) {
            return own.toString();
        }
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            Path exe = findJavaInBin(Paths.get(javaHome, "bin"));
            if (exe != null) {
                return exe.toString();
            }
        }
        return isWindows() ? "javaw.exe" : "java";
    }

    private static Path findJavaInBin(Path bin) {
        if (bin == null) {
            return null;
        }
        String[] names = isWindows() ? new String[]{"javaw.exe", "java.exe"} : new String[]{"java"};
        for (String name : names) {
            Path p = bin.resolve(name);
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    /** 日志显示文件：优先 FK 自己的 logs/application.log，其次守护捕获的子进程 stdout 日志 */
    public Path primaryLogFile() {
        Path fkDir = resolveFkDir();
        if (fkDir != null) {
            Path appLog = fkDir.resolve("logs").resolve("application.log");
            if (Files.isRegularFile(appLog)) {
                return appLog;
            }
        }
        if (Files.isRegularFile(stdoutLog)) {
            return stdoutLog;
        }
        return fkDir != null ? fkDir.resolve("logs").resolve("application.log") : stdoutLog;
    }

    // ------------------------------------------------------------------ 启动

    private void startInternal() {
        FkStatus current = status;
        if (current.state == FkState.STARTING || current.state == FkState.STOPPING) {
            Log.info("当前状态为「" + current.state.getLabel() + "」，忽略启动请求");
            return;
        }
        if (process != null && process.isAlive()) {
            Log.info("FK 已在运行（PID=" + process.pid() + "），忽略启动请求");
            return;
        }
        if (adopted && adoptedPid > 0 && ProcessHandle.of(adoptedPid).map(ProcessHandle::isAlive).orElse(false)) {
            Log.info("已有外部 FK 实例在运行（PID=" + adoptedPid + "），忽略启动请求");
            return;
        }
        resetRuntimeState();

        Path fkDir = resolveFkDir();
        if (fkDir == null) {
            failStart(I18n.t("proc.msg.noFkDir"));
            return;
        }
        Path jar = resolveFkJar(fkDir);
        if (jar == null) {
            failStart(I18n.t("proc.msg.noJar", fkDir));
            return;
        }
        String javaExe = resolveJavaExecutable();
        if (javaExe == null || javaExe.isBlank()) {
            failStart(I18n.t("proc.msg.noJava"));
            return;
        }
        int port = PortFinder.findFreePort(config.getPortMin(), config.getPortMax());
        if (port < 0) {
            failStart(I18n.t("proc.msg.noPort", config.getPortMin(), config.getPortMax()));
            return;
        }

        String token = randomToken();
        activeToken = token;
        activePort = port;
        adopted = false;
        adoptedPid = 0;
        startedAtMillis = 0;
        idleTicks = 0;
        update(FkState.STARTING, 0, port, 0, false, false, I18n.t("proc.msg.startingPort", port), null);
        Log.info("启动 FK: " + javaExe + " -jar " + jar + " --server.port=" + port + "（工作目录 " + fkDir + "）");

        try {
            Files.createDirectories(stdoutLog.getParent());
            appendLine(stdoutLog, "===== 守护启动 FK " + Instant.now() + " port=" + port + " =====");
            appendLine(stderrLog, "===== 守护启动 FK " + Instant.now() + " port=" + port + " =====");

            List<String> cmd = new ArrayList<>();
            cmd.add(javaExe);
            cmd.add("-jar");
            cmd.add(jar.toAbsolutePath().toString());
            cmd.add("--server.port=" + port);
            cmd.add("--fk.guardian.token=" + token);

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(fkDir.toFile());
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(stdoutLog.toFile()));
            pb.redirectError(ProcessBuilder.Redirect.appendTo(stderrLog.toFile()));
            pb.redirectInput(ProcessBuilder.Redirect.from(devNullFile()));

            Process p = pb.start();
            process = p;
            long pid = p.pid();
            writeStateFile(pid, port, token, System.currentTimeMillis());
            Log.info("FK 进程已创建，PID=" + pid + "，等待探活…");
            update(FkState.STARTING, pid, port, 0, false, false,
                    I18n.t("proc.msg.startingPortPid", port, pid), null);

            int timeoutSeconds = Math.max(10, config.getHealthTimeoutSeconds());
            long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
            while (System.currentTimeMillis() < deadline) {
                if (!p.isAlive()) {
                    int exitCode = p.exitValue();
                    resetRuntimeState();
                    String message = I18n.t("proc.msg.exitedEarly", exitCode);
                    Log.error(message);
                    update(FkState.ERROR, 0, port, 0, false, false, message, exitCode);
                    return;
                }
                if (HealthProbe.isFkAlive(port)) {
                    long now = System.currentTimeMillis();
                    startedAtMillis = now;
                    restartAttempts = 0;
                    Log.info("FK 启动成功，PID=" + pid + "，端口=" + port + "，地址 http://127.0.0.1:" + port);
                    update(FkState.RUNNING, pid, port, now, true, false, I18n.t("proc.msg.running"), null);
                    return;
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }

            Log.error("FK 启动超时（" + timeoutSeconds + " 秒内未通过探活），尝试结束进程 PID=" + pid);
            forceStopProcess(p, port, token);
            resetRuntimeState();
            update(FkState.ERROR, 0, port, 0, false, false, I18n.t("proc.msg.startTimeout"),
                    p.isAlive() ? null : safeExitValue(p));
        } catch (Exception e) {
            Log.error("启动 FK 失败", e);
            resetRuntimeState();
            failStart(I18n.t("proc.msg.startFailed", e.getMessage()));
        }
    }

    private void failStart(String message) {
        Log.warn(message);
        update(FkState.ERROR, 0, 0, 0, false, false, message, null);
    }

    // ------------------------------------------------------------------ 停止

    private void stopInternal(boolean forRestart) {
        Process p = process;
        boolean hasOwned = p != null && p.isAlive();
        boolean hasAdopted = !hasOwned && adopted && adoptedPid > 0;
        if (!hasOwned && !hasAdopted) {
            resetRuntimeState();
            update(FkState.STOPPED, 0, 0, 0, false, false, forRestart ? I18n.t("proc.msg.preparingRestart") : I18n.t("proc.msg.stopped"), null);
            return;
        }

        int port = activePort;
        String token = activeToken;
        long pid = hasOwned ? p.pid() : adoptedPid;
        boolean graceful = !token.isEmpty() && port > 0;
        Log.info("停止 FK（PID=" + pid + "，端口=" + port + (graceful ? "，优先优雅停机" : "，无停机令牌，直接结束进程") + "）");
        update(FkState.STOPPING, pid, port, startedAtMillis, false, hasAdopted,
                forRestart ? I18n.t("proc.msg.restarting") : I18n.t("proc.msg.stopping"), null);

        if (hasOwned) {
            if (graceful) {
                requestGracefulShutdown(port, token);
            }
            waitForExit(p, 20);
            if (p.isAlive()) {
                Log.warn("优雅停机超时，发送 destroy()");
                p.destroy();
                waitForExit(p, 5);
            }
            if (p.isAlive()) {
                Log.warn("进程仍未退出，执行 destroyForcibly()");
                p.destroyForcibly();
                waitForExit(p, 5);
            }
        } else {
            ProcessHandle handle = ProcessHandle.of(adoptedPid).orElse(null);
            if (handle != null && handle.isAlive()) {
                if (graceful) {
                    requestGracefulShutdown(port, token);
                }
                waitForHandleExit(handle, 20);
                if (handle.isAlive()) {
                    handle.destroy();
                    waitForHandleExit(handle, 5);
                }
                if (handle.isAlive()) {
                    handle.destroyForcibly();
                    waitForHandleExit(handle, 5);
                }
            }
        }

        Integer exitCode = hasOwned ? safeExitValue(p) : null;
        resetRuntimeState();
        Log.info("FK 已停止" + (forRestart ? "，准备重启" : ""));
        update(FkState.STOPPED, 0, 0, 0, false, false, forRestart ? I18n.t("proc.msg.preparingRestart") : I18n.t("proc.msg.stopped"), exitCode);
    }

    /** 启动超时后的清理 */
    private void forceStopProcess(Process p, int port, String token) {
        if (p == null || !p.isAlive()) {
            return;
        }
        if (!token.isEmpty() && port > 0) {
            requestGracefulShutdown(port, token);
        }
        waitForExit(p, 5);
        if (p.isAlive()) {
            p.destroy();
            waitForExit(p, 5);
        }
        if (p.isAlive()) {
            p.destroyForcibly();
            waitForExit(p, 5);
        }
    }

    private void requestGracefulShutdown(int port, String token) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/system/local-shutdown"))
                    .timeout(Duration.ofSeconds(4))
                    .header("X-FK-Guardian-Token", token)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            Log.info("优雅停机请求已发送，响应状态 " + response.statusCode());
        } catch (Exception e) {
            Log.warn("优雅停机请求失败（将回退为结束进程）: " + e.getMessage());
        }
    }

    private static void waitForExit(Process p, int seconds) {
        try {
            p.waitFor(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void waitForHandleExit(ProcessHandle handle, int seconds) {
        long deadline = System.currentTimeMillis() + seconds * 1000L;
        while (handle.isAlive() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static Integer safeExitValue(Process p) {
        try {
            return p.isAlive() ? null : p.exitValue();
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 监控 / 接管 / 自动重启

    private void monitorCheck() {
        try {
            FkStatus s = status;
            if (s.state == FkState.RUNNING) {
                if (process != null) {
                    if (!process.isAlive()) {
                        int exitCode = process.exitValue();
                        long ranMillis = startedAtMillis > 0 ? System.currentTimeMillis() - startedAtMillis : 0;
                        resetRuntimeState();
                        String message = I18n.t("proc.msg.crashed", exitCode);
                        Log.error(message);
                        update(FkState.STOPPED, 0, 0, 0, false, false, message, exitCode);
                        if (config.isAutoRestart()) {
                            scheduleAutoRestart(ranMillis);
                        }
                    } else {
                        boolean healthy = HealthProbe.isFkAlive(s.port);
                        if (healthy != s.healthy) {
                            Log.info(healthy ? "FK 探活恢复正常" : "FK 探活失败（进程仍在运行）");
                            update(FkState.RUNNING, s.pid, s.port, s.startedAt, healthy, false,
                                    healthy ? I18n.t("proc.msg.running") : I18n.t("proc.msg.runningUnhealthy"), null);
                        }
                    }
                } else if (adopted && adoptedPid > 0) {
                    ProcessHandle handle = ProcessHandle.of(adoptedPid).orElse(null);
                    if (handle == null || !handle.isAlive()) {
                        Log.info("接管的 FK 外部实例已退出（PID=" + adoptedPid + "）");
                        resetRuntimeState();
                        update(FkState.STOPPED, 0, 0, 0, false, false, I18n.t("proc.msg.externalExited"), null);
                    } else {
                        boolean healthy = HealthProbe.isFkAlive(s.port);
                        if (healthy != s.healthy) {
                            update(FkState.RUNNING, s.pid, s.port, s.startedAt, healthy, true,
                                    healthy ? I18n.t("proc.msg.runningAdopted") : I18n.t("proc.msg.runningAdoptedUnhealthy"), null);
                        }
                    }
                }
            } else if (s.state == FkState.STOPPED) {
                // 空闲时约每 10 秒扫描一次，自动接管外部启动的 FK 实例
                if (++idleTicks >= 5) {
                    idleTicks = 0;
                    adoptExisting();
                }
            }
        } catch (Exception e) {
            Log.error("监控检查异常", e);
        }
    }

    /** 扫描并接管已经在运行的 FK 实例（优先读守护运行态记录，其次扫描系统进程） */
    private void adoptExisting() {
        FkStatus current = status;
        if (current.state != FkState.STOPPED && current.state != FkState.ERROR) {
            return;
        }
        if (process != null && process.isAlive()) {
            return;
        }
        ExternalInstance external = readStateFileInstance();
        boolean fromState = external != null;
        if (external == null) {
            external = findExternalInstance();
        }
        if (external == null) {
            return;
        }
        adoptedPid = external.pid();
        adopted = true;
        activePort = external.port();
        activeToken = external.token();
        startedAtMillis = external.startMillis();
        idleTicks = 0;
        if (!fromState) {
            writeStateFile(external.pid(), external.port(), external.token(), external.startMillis());
        }
        Log.info("检测到已运行的 FK 实例" + (fromState ? "（来自守护运行态记录）" : "")
                + "，PID=" + external.pid() + "，端口=" + external.port()
                + "，已接管" + (external.token().isEmpty() ? "（无停机令牌）" : "（含停机令牌，可优雅停机）"));
        update(FkState.RUNNING, external.pid(), external.port(), external.startMillis(), true, true,
                I18n.t("proc.msg.runningAdopted"), null);
    }

    private ExternalInstance findExternalInstance() {
        List<ExternalInstance> found = new ArrayList<>();
        long ownPid = ProcessHandle.current().pid();
        for (OsProcessQuery.ProcInfo info : OsProcessQuery.findByCommandLine("webgamelistoper")) {
            try {
                if (info.pid() == ownPid) {
                    continue;
                }
                int port = parsePortArg(info.commandLine());
                if (port <= 0 || !HealthProbe.isFkAlive(port)) {
                    continue;
                }
                String token = parseTokenArg(info.commandLine());
                long startMillis = ProcessHandle.of(info.pid())
                        .flatMap(handle -> handle.info().startInstant())
                        .map(Instant::toEpochMilli)
                        .orElse(System.currentTimeMillis());
                found.add(new ExternalInstance(info.pid(), port, token, startMillis));
            } catch (Exception ignored) {
            }
        }
        if (found.isEmpty()) {
            return null;
        }
        int min = config.getPortMin();
        int max = config.getPortMax();
        for (ExternalInstance instance : found) {
            if (instance.port() >= min && instance.port() <= max) {
                return instance;
            }
        }
        return found.get(0);
    }

    private static int parsePortArg(String commandLine) {
        Matcher matcher = PORT_ARG.matcher(commandLine);
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    private static String parseTokenArg(String commandLine) {
        int idx = commandLine.indexOf(TOKEN_ARG_PREFIX);
        if (idx < 0) {
            return "";
        }
        String rest = commandLine.substring(idx + TOKEN_ARG_PREFIX.length());
        int end = 0;
        while (end < rest.length() && !Character.isWhitespace(rest.charAt(end)) && rest.charAt(end) != '"') {
            end++;
        }
        return rest.substring(0, end);
    }

    private void scheduleAutoRestart(long ranMillis) {
        if (autoRestartScheduled) {
            return;
        }
        if (ranMillis >= 60_000L) {
            restartAttempts = 0;
        }
        if (restartAttempts >= 5) {
            Log.warn("FK 短时间内异常退出次数过多，停止自动重启，请检查日志");
            return;
        }
        restartAttempts++;
        long delaySeconds = Math.min(30, 3L * (1L << Math.min(restartAttempts - 1, 3)));
        autoRestartScheduled = true;
        Log.info("将自动重启 FK：约 " + delaySeconds + " 秒后重试（第 " + restartAttempts + " 次）");
        try {
            monitorScheduler.schedule(() -> {
                autoRestartScheduled = false;
                submitQuietly(() -> {
                    if (config.isAutoRestart() && status.state == FkState.STOPPED
                            && (process == null || !process.isAlive()) && adoptedPid == 0) {
                        try {
                            startInternal();
                        } catch (Exception e) {
                            Log.error("自动重启失败", e);
                            failStart(I18n.t("proc.msg.autoRestartFailed", e.getMessage()));
                        }
                    }
                });
            }, delaySeconds, TimeUnit.SECONDS);
        } catch (RejectedExecutionException e) {
            autoRestartScheduled = false;
        }
    }

    // ------------------------------------------------------------------ 工具方法

    /** 运行态记录：守护退出后下次启动可快速接管 */
    private void writeStateFile(long pid, int port, String token, long startedAt) {
        if (pid <= 0 || port <= 0) {
            return;
        }
        Properties props = new Properties();
        props.setProperty("pid", String.valueOf(pid));
        props.setProperty("port", String.valueOf(port));
        props.setProperty("token", token == null ? "" : token);
        props.setProperty("started.at", String.valueOf(startedAt));
        try {
            Files.createDirectories(stateFile.getParent());
            try (BufferedWriter writer = Files.newBufferedWriter(stateFile, StandardCharsets.UTF_8)) {
                props.store(writer, "Frontend-Killer Guard runtime state");
            }
        } catch (IOException e) {
            Log.warn("写入运行态记录失败: " + e.getMessage());
        }
    }

    private ExternalInstance readStateFileInstance() {
        if (!Files.isRegularFile(stateFile)) {
            return null;
        }
        Properties props = new Properties();
        try (BufferedReader reader = Files.newBufferedReader(stateFile, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException e) {
            return null;
        }
        try {
            long pid = Long.parseLong(props.getProperty("pid", "0").trim());
            int port = Integer.parseInt(props.getProperty("port", "0").trim());
            String token = props.getProperty("token", "").trim();
            long startedAt = Long.parseLong(props.getProperty("started.at", "0").trim());
            if (pid <= 0 || port <= 0) {
                return null;
            }
            boolean alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
            if (!alive || !HealthProbe.isFkAlive(port)) {
                return null;
            }
            return new ExternalInstance(pid, port, token, startedAt > 0 ? startedAt : System.currentTimeMillis());
        } catch (Exception e) {
            return null;
        }
    }

    private void deleteStateFile() {
        try {
            Files.deleteIfExists(stateFile);
        } catch (IOException ignored) {
        }
    }

    private void resetRuntimeState() {
        process = null;
        adoptedPid = 0;
        adopted = false;
        activePort = 0;
        activeToken = "";
        startedAtMillis = 0;
        deleteStateFile();
    }

    private String randomToken() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static void appendLine(Path file, String line) throws IOException {
        Files.writeString(file, line + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static File devNullFile() {
        return new File(isWindows() ? "NUL" : "/dev/null");
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private record ExternalInstance(long pid, int port, String token, long startMillis) {
    }
}

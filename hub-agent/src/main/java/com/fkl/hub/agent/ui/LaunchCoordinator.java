package com.fkl.hub.agent.ui;

import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.launch.ArgsTemplate;
import com.fkl.hub.agent.launch.LaunchException;
import com.fkl.hub.agent.launch.LaunchManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Serializes launches requested by the big-screen UI (FK games, Steam games and local games)
 * on top of {@link LaunchManager} and tracks the local process.
 *
 * <p>Everything funnels through one snapshot: at most one thing runs at a time. {@code origin}
 * records who asked for the current run ({@code "ui"} for the big-screen UI, {@code "fk"} when
 * the launch came from the FK control channel) so the JCEF shell can hide the big-screen window
 * while a UI-launched emulator/local game is in the foreground and restore it when it exits.</p>
 */
public final class LaunchCoordinator implements AutoCloseable {

    /** Point-in-time launch state; {@code runningKind} is {@code "fk"}, {@code "local"} or {@code null}. */
    public record Snapshot(
            boolean launching,
            String progress,
            String lastError,
            String origin,
            boolean running,
            String runningKind,
            Long gameId,
            String gameName,
            long startedAt,
            boolean canStop) {
    }

    private final HubAgent hub;
    private final UiEventBus events;
    private final LocalGamesService localGames;
    private final LaunchManager.Listener fkListener = this::onFkStatus;
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Object lock = new Object();

    private boolean launching;
    private String progress = "";
    private String lastError;
    private String origin;

    private Process localProcess;
    private String localName;
    private long localStartedAt;
    private boolean closing;

    public LaunchCoordinator(HubAgent hub, UiEventBus events, LocalGamesService localGames) {
        this.hub = Objects.requireNonNull(hub, "hub");
        this.events = Objects.requireNonNull(events, "events");
        this.localGames = Objects.requireNonNull(localGames, "localGames");
        hub.launchManager().addListener(fkListener);
    }

    // ------------------------------------------------------------------ snapshot

    public Snapshot snapshot() {
        synchronized (lock) {
            LaunchManager.Status st = hub.launchManager().status();
            boolean fkRunning = st.running();
            boolean localAlive = localProcess != null && localProcess.isAlive();
            boolean running = fkRunning || localAlive;
            String kind = fkRunning ? "fk" : (localAlive ? "local" : null);
            Long gameId = fkRunning ? st.gameId() : null;
            String gameName = fkRunning ? st.gameName() : (localAlive ? localName : null);
            long startedAt = fkRunning ? st.startedAt() : (localAlive ? localStartedAt : 0L);
            String effectiveOrigin = running ? (origin != null ? origin : "fk") : null;
            return new Snapshot(launching, progress, lastError, effectiveOrigin, running, kind,
                    gameId, gameName, startedAt, running || launching);
        }
    }

    public Map<String, Object> statusJson() {
        Snapshot s = snapshot();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("launching", s.launching());
        out.put("progress", s.progress());
        out.put("lastError", s.lastError());
        out.put("origin", s.origin());
        out.put("running", s.running());
        out.put("runningKind", s.runningKind());
        out.put("gameId", s.gameId());
        out.put("gameName", s.gameName());
        out.put("startedAt", s.startedAt());
        out.put("canStop", s.canStop());
        return out;
    }

    public boolean isBusy() {
        Snapshot s = snapshot();
        return s.launching() || s.running();
    }

    // ------------------------------------------------------------------ FK game launch

    /** Start an FK library game asynchronously; returns once the background launch is queued. */
    public void startFkGame(long gameId, String version) {
        synchronized (lock) {
            ensureIdleLocked();
            launching = true;
            origin = "ui";
            progress = "准备启动…";
            lastError = null;
        }
        changed();
        Thread thread = new Thread(() -> runFkLaunch(gameId, version), "fkl-hub-ui-launch");
        thread.setDaemon(true);
        thread.start();
    }

    private void runFkLaunch(long gameId, String version) {
        try {
            hub.launchGame(gameId, version, msg -> {
                synchronized (lock) {
                    progress = msg == null ? "" : msg;
                }
                publishLaunch();
            });
            synchronized (lock) {
                launching = false;
                progress = "";
                if (!hub.launchManager().isRunning() && !(localProcess != null && localProcess.isAlive())) {
                    origin = null;
                }
            }
            changed();
        } catch (LaunchException | RuntimeException e) {
            String message = e.getMessage();
            if (message == null || message.isBlank()) {
                message = "启动失败：" + e.getClass().getSimpleName();
            }
            synchronized (lock) {
                launching = false;
                progress = "";
                lastError = message;
                origin = null;
            }
            changed();
        }
    }

    // ------------------------------------------------------------------ Steam launch

    /** Ask Steam to start a game (fire-and-forget); the UI shows a toast and does not track it. */
    public void startSteam(String appId, String name) {
        String id = appId == null ? "" : appId.trim();
        if (id.isEmpty() || !id.matches("\\d+")) {
            throw UiException.badRequest("INVALID_APP_ID", "无效的 Steam 游戏 ID");
        }
        List<String> command = steamCommand(id);
        if (command == null) {
            throw UiException.badRequest("STEAM_UNAVAILABLE", "未找到 Steam 客户端，无法启动该游戏");
        }
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            // Drain or discard output; the process is short-lived (Steam client owns the game).
            process.getInputStream().close();
        } catch (IOException e) {
            throw new UiException(500, "STEAM_LAUNCH_FAILED", "启动 Steam 失败：" + e.getMessage());
        }
        synchronized (lock) {
            lastError = null;
        }
    }

    private List<String> steamCommand(String appId) {
        String uri = "steam://rungameid/" + appId;
        Path steamExe = localGames.steamExecutable();
        if (steamExe != null) {
            List<String> cmd = new ArrayList<>();
            cmd.add(steamExe.toString());
            cmd.add("-applaunch");
            cmd.add(appId);
            return cmd;
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<String> cmd = new ArrayList<>();
        if (os.contains("win")) {
            cmd.add("rundll32");
            cmd.add("url.dll,FileProtocolHandler");
            cmd.add(uri);
            return cmd;
        }
        if (os.contains("mac") || os.contains("darwin")) {
            cmd.add("open");
            cmd.add(uri);
            return cmd;
        }
        if (os.contains("linux")) {
            cmd.add("xdg-open");
            cmd.add(uri);
            return cmd;
        }
        return null;
    }

    // ------------------------------------------------------------------ local game launch

    /** Start a user-defined local game and track its process until it exits. */
    public void startLocal(LocalGamesService.LocalGame game) {
        if (game == null) {
            throw UiException.notFound("LOCAL_GAME_NOT_FOUND", "本地游戏不存在");
        }
        String command = game.command == null ? "" : game.command.trim();
        if (command.isEmpty()) {
            throw UiException.badRequest("LOCAL_COMMAND_MISSING", "该本地游戏未配置启动命令");
        }
        List<String> argv = new ArrayList<>();
        argv.add(command);
        argv.addAll(ArgsTemplate.tokenize(game.args));
        ProcessBuilder pb = new ProcessBuilder(argv);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        String wd = game.workingDir == null ? "" : game.workingDir.trim();
        if (!wd.isEmpty()) {
            Path dir;
            try {
                dir = Paths.get(wd);
            } catch (InvalidPathException e) {
                throw UiException.badRequest("LOCAL_WORKING_DIR", "工作目录无效：" + wd);
            }
            if (!Files.isDirectory(dir)) {
                throw UiException.badRequest("LOCAL_WORKING_DIR", "工作目录不存在：" + wd);
            }
            pb.directory(dir.toFile());
        }
        Process process;
        synchronized (lock) {
            ensureIdleLocked();
            try {
                process = pb.start();
            } catch (IOException e) {
                throw new UiException(500, "LOCAL_LAUNCH_FAILED", "启动失败：" + e.getMessage());
            }
            localProcess = process;
            localName = game.name;
            localStartedAt = System.currentTimeMillis();
            origin = "ui";
            lastError = null;
        }
        changed();
        Thread watcher = new Thread(() -> {
            try {
                process.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            synchronized (lock) {
                if (localProcess == process) {
                    localProcess = null;
                    localName = null;
                    localStartedAt = 0L;
                    if (!hub.launchManager().isRunning() && !launching) {
                        origin = null;
                    }
                }
            }
            changed();
        }, "fkl-hub-local-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    // ------------------------------------------------------------------ stop / lifecycle

    /** Terminate whatever is running (FK emulator or tracked local process). */
    public boolean stop() {
        boolean stopped = false;
        if (hub.launchManager().isRunning()) {
            stopped = hub.launchManager().stopCurrent();
        }
        Process local;
        synchronized (lock) {
            local = localProcess;
        }
        if (local != null && local.isAlive()) {
            local.destroy();
            stopped = true;
        }
        return stopped;
    }

    public void addListener(Runnable listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    @Override
    public void close() {
        synchronized (lock) {
            closing = true;
        }
        hub.launchManager().removeListener(fkListener);
        Process local = localProcess;
        if (local != null && local.isAlive()) {
            local.destroy();
        }
    }

    // ------------------------------------------------------------------ internals

    private void ensureIdleLocked() {
        if (launching) {
            throw UiException.conflict("LAUNCHING", "已有游戏正在启动，请稍候");
        }
        if (hub.launchManager().isRunning()) {
            throw UiException.conflict("ALREADY_RUNNING", "已有游戏正在运行，请先退出当前游戏");
        }
        if (localProcess != null && localProcess.isAlive()) {
            throw UiException.conflict("ALREADY_RUNNING", "已有本地游戏正在运行，请先退出");
        }
    }

    private void onFkStatus(LaunchManager.Status status) {
        synchronized (lock) {
            if (status != null && status.running()) {
                launching = false;
                progress = "";
                lastError = null;
                if (origin == null) {
                    origin = "fk";
                }
            } else if (localProcess == null || !localProcess.isAlive()) {
                if (!launching) {
                    origin = null;
                }
            }
        }
        changed();
    }

    private void changed() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // a faulty shell listener must not break launching
            }
        }
        publishLaunch();
    }

    private void publishLaunch() {
        if (closing) {
            return;
        }
        events.publish("launch", statusJson());
    }
}

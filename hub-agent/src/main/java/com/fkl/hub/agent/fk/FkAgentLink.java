package com.fkl.hub.agent.fk;

import com.fkl.hub.agent.HubInfo;
import com.fkl.hub.agent.config.HubConfig;
import com.fkl.hub.agent.config.HubPaths;
import com.fkl.sdk.ControlStream;
import com.fkl.sdk.FkClient;
import com.fkl.sdk.auth.FileTokenStore;
import com.fkl.sdk.exception.FkApiException;
import com.fkl.sdk.exception.FkSdkException;
import com.fkl.sdk.exception.FkTransportException;
import com.fkl.sdk.model.CommandResult;
import com.fkl.sdk.model.ControlCommand;
import com.fkl.sdk.model.ControlConnected;
import com.fkl.sdk.model.HeartbeatRequest;
import com.fkl.sdk.model.HeartbeatResponse;
import com.fkl.sdk.model.MetaResponse;
import com.fkl.sdk.model.RegisterRequest;
import com.fkl.sdk.model.RegisterResponse;

import java.io.IOException;
import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Connection from the hub agent to a Frontend-Killer instance.
 *
 * <p>Owns device pairing (pair code &rarr; device token stored via {@link FileTokenStore}),
 * capability negotiation ({@code /meta}) and the periodic heartbeat that reports the hub's
 * version, playable system keys and currently running FK game id. When FK advertises the
 * {@code control} capability and a {@link CommandHandler} is registered, a background session
 * consumes the {@code GET /control/stream} SSE channel, dispatches {@code command} events and
 * reconnects with exponential backoff.</p>
 */
public final class FkAgentLink implements AutoCloseable {

    public enum State {
        /** No FK URL configured or device not paired yet. */
        UNCONFIGURED,
        /** Client created, first heartbeat not completed yet. */
        CONNECTING,
        /** Last heartbeat succeeded. */
        CONNECTED,
        /** FK rejected the device token (401); pairing must be redone. */
        UNAUTHORIZED,
        /** Transport error or FK error response. */
        ERROR,
        /** Link stopped. */
        STOPPED
    }

    public record Status(
            State state,
            String message,
            long lastHeartbeatAt,
            Long serverTime,
            String serverVersion,
            boolean controlSupported,
            List<String> playableSystems) {
    }

    public interface Listener {
        void onStatus(Status status);
    }

    /** Receives control commands pushed by FK over the SSE control stream. */
    @FunctionalInterface
    public interface CommandHandler {
        void handle(ControlCommand command, CommandReporter reporter);
    }

    /** Reports execution progress of a control command back to FK. */
    @FunctionalInterface
    public interface CommandReporter {
        void report(CommandResult result);
    }

    private static final long INITIAL_CONTROL_BACKOFF_MILLIS = 1000L;
    private static final long MAX_CONTROL_BACKOFF_MILLIS = 30_000L;
    private static final Duration CONTROL_CONNECTED_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration CONTROL_POLL_TIMEOUT = Duration.ofMillis(500);

    private final HubPaths paths;
    private final HubConfig config;
    private final FileTokenStore tokenStore;
    private final Object lock = new Object();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private volatile Status status;
    private volatile Supplier<List<String>> playableSystemsSupplier = List::of;
    private volatile Supplier<Long> runningGameIdSupplier = () -> null;
    private volatile CommandHandler commandHandler;
    private volatile ControlSession controlSession;
    private volatile FkClient client;
    private volatile MetaResponse meta;

    private ScheduledExecutorService scheduler;
    private ScheduledFuture<?> tickFuture;
    private boolean started;

    // Guarded by lock
    private String serverVersion;
    private boolean controlSupported;
    private List<String> playableSystemsSnapshot = List.of();
    private long lastHeartbeatAt;

    public FkAgentLink(HubPaths paths, HubConfig config) {
        this.paths = Objects.requireNonNull(paths, "paths");
        this.config = Objects.requireNonNull(config, "config");
        this.tokenStore = new FileTokenStore(paths.tokenFile());
        this.status = new Status(State.UNCONFIGURED, "尚未配置 FK 连接", 0L, null, null, false, List.of());
    }

    public void setPlayableSystemsSupplier(Supplier<List<String>> supplier) {
        this.playableSystemsSupplier = supplier != null ? supplier : List::of;
    }

    public void setRunningGameIdSupplier(Supplier<Long> supplier) {
        this.runningGameIdSupplier = supplier != null ? supplier : () -> null;
    }

    /**
     * Registers (or clears) the handler for control commands pushed by FK. When the link is already
     * connected to a server advertising the {@code control} capability, the SSE stream starts now.
     */
    public void setCommandHandler(CommandHandler handler) {
        this.commandHandler = handler;
        synchronized (lock) {
            maybeStartControlLocked();
        }
    }

    /** Whether the SSE control stream is currently open and acknowledged by FK. */
    public boolean isControlConnected() {
        ControlSession session = controlSession;
        return session != null && session.connected;
    }

    public void addListener(Listener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public Status status() {
        return status;
    }

    public boolean hasToken() {
        return tokenStore.load().isPresent();
    }

    /**
     * The paired FK client, or empty when the link is not configured/paired. The client is
     * replaced on every {@link #reload()} so callers should not cache it across reconnects.
     */
    public Optional<FkClient> client() {
        return Optional.ofNullable(client);
    }

    /** Start the background heartbeat scheduler and connect if already paired. */
    public void start() {
        synchronized (lock) {
            if (started) {
                return;
            }
            started = true;
            scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "fkl-hub-fk-link");
                t.setDaemon(true);
                return t;
            });
            reconcileLocked();
        }
    }

    /** Re-read the current token and FK URL from config; restarts the heartbeat loop. */
    public void reload() {
        synchronized (lock) {
            reconcileLocked();
        }
    }

    public void stop() {
        synchronized (lock) {
            if (!started) {
                return;
            }
            started = false;
            cancelTickLocked();
            stopControlLocked();
            if (scheduler != null) {
                scheduler.shutdownNow();
                scheduler = null;
            }
            client = null;
            meta = null;
            Status prev = status;
            publishLocked(new Status(State.STOPPED, "已停止", prev.lastHeartbeatAt(), prev.serverTime(),
                    prev.serverVersion(), prev.controlSupported(), prev.playableSystems()));
        }
    }

    @Override
    public void close() {
        stop();
    }

    private void reconcileLocked() {
        cancelTickLocked();
        stopControlLocked();
        client = null;
        meta = null;
        String url = config.getFkUrl();
        if (url == null || url.isBlank()) {
            publishLocked(withState(State.UNCONFIGURED, "未配置 FK 地址"));
            return;
        }
        Optional<String> token = tokenStore.load();
        if (token.isEmpty()) {
            publishLocked(withState(State.UNCONFIGURED, "尚未配对：请在 FK 生成注册码后完成配对"));
            return;
        }
        try {
            client = FkClient.builder()
                    .baseUrl(url)
                    .token(token.get())
                    .connectTimeout(Duration.ofSeconds(5))
                    .requestTimeout(Duration.ofSeconds(10))
                    .build();
        } catch (RuntimeException e) {
            publishLocked(withState(State.UNCONFIGURED, "FK 地址无效：" + e.getMessage()));
            return;
        }
        publishLocked(withState(State.CONNECTING, "正在连接 FK…"));
        if (scheduler != null) {
            long period = config.getFkHeartbeatSeconds();
            tickFuture = scheduler.scheduleWithFixedDelay(this::tickSafely, 0, period, TimeUnit.SECONDS);
        }
    }

    private void cancelTickLocked() {
        if (tickFuture != null) {
            tickFuture.cancel(false);
            tickFuture = null;
        }
    }

    /**
     * Pair this hub with FK using a one-time pair code. On success the token is stored, the
     * device id/name are saved in {@code hub.properties} and the link reconnects immediately.
     *
     * @throws FkApiException on FK error responses (invalid/expired pair code, service disabled…)
     * @throws FkTransportException when FK is unreachable
     * @throws IllegalArgumentException when the pair code or FK URL is missing
     */
    public RegisterResponse pair(String pairCode) {
        String code = pairCode == null ? "" : pairCode.trim().toUpperCase(Locale.ROOT);
        if (code.isEmpty()) {
            throw new IllegalArgumentException("请输入注册码");
        }
        String url = config.getFkUrl();
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("请先填写 FK 地址");
        }
        String hostname = localHostname();
        String name = config.getFkDeviceName().isBlank() ? hostname : config.getFkDeviceName();
        FkClient anonymous = FkClient.builder()
                .baseUrl(url)
                .connectTimeout(Duration.ofSeconds(5))
                .requestTimeout(Duration.ofSeconds(15))
                .build();
        RegisterRequest request = new RegisterRequest(code, name, detectOs(), detectArch(), hostname, HubInfo.VERSION);
        RegisterResponse response = anonymous.register(request);
        if (response == null || response.token() == null || response.token().isBlank()) {
            throw new FkSdkException("FK 注册响应缺少设备令牌");
        }
        tokenStore.save(response.token());
        if (response.device() != null) {
            if (response.device().id() != null) {
                config.setFkDeviceId(response.device().id());
            }
            if (config.getFkDeviceName().isBlank()
                    && response.device().name() != null && !response.device().name().isBlank()) {
                config.setFkDeviceName(response.device().name());
            }
        }
        try {
            config.save(paths.configFile());
        } catch (IOException e) {
            throw new FkSdkException("保存配置失败：" + e.getMessage(), e);
        }
        reload();
        return response;
    }

    /** Forget the device token and return to the unpaired state. */
    public void unpair() {
        tokenStore.clear();
        config.setFkDeviceId("");
        try {
            config.save(paths.configFile());
        } catch (IOException ignored) {
            // Best effort: the token is already gone, which is what matters.
        }
        reload();
    }

    /** Trigger an immediate heartbeat (e.g. right after a manual "test connection" action). */
    public void heartbeatNow() {
        ScheduledExecutorService s;
        synchronized (lock) {
            s = scheduler;
            if (client == null) {
                return;
            }
        }
        if (s != null) {
            s.execute(this::tickSafely);
        }
    }

    private void tickSafely() {
        try {
            tick();
        } catch (RuntimeException e) {
            synchronized (lock) {
                publishLocked(withState(State.ERROR, "心跳异常：" + e.getMessage()));
            }
        }
    }

    private void tick() {
        FkClient c = client;
        if (c == null) {
            return;
        }
        MetaResponse m = meta;
        if (m == null) {
            try {
                m = c.meta();
                meta = m;
                synchronized (lock) {
                    serverVersion = m.server() != null ? m.server().version() : null;
                    controlSupported = m.hasCapability("control");
                    maybeStartControlLocked();
                }
            } catch (FkApiException e) {
                if (e.httpStatus() == 401) {
                    handleUnauthorized(e);
                    return;
                }
                // Meta failures are non-fatal; the heartbeat below reports the effective state.
            } catch (FkTransportException e) {
                publishError("无法连接 FK：" + e.getMessage());
                return;
            }
        }
        List<String> systems = playableSystemsSupplier.get();
        Long runningGameId = runningGameIdSupplier.get();
        HeartbeatRequest.Builder hb = HeartbeatRequest.builder().agentVersion(HubInfo.VERSION);
        if (systems != null) {
            hb.playableSystems(systems);
        }
        if (runningGameId != null) {
            hb.runningGameId(runningGameId);
        } else {
            hb.clearRunningGame();
        }
        try {
            HeartbeatResponse resp = c.heartbeat(hb.build());
            synchronized (lock) {
                if (systems != null) {
                    playableSystemsSnapshot = List.copyOf(systems);
                }
                lastHeartbeatAt = System.currentTimeMillis();
                publishLocked(new Status(State.CONNECTED, "已连接 FK", lastHeartbeatAt,
                        resp != null ? resp.serverTime() : null, serverVersion, controlSupported,
                        playableSystemsSnapshot));
            }
        } catch (FkApiException e) {
            if (e.httpStatus() == 401) {
                handleUnauthorized(e);
            } else if ("SERVICE_DISABLED".equals(e.code())) {
                publishError("FK 游戏服务未开启，请在 FK「系统设置 › 游戏服务」中开启");
            } else {
                publishError("FK 返回错误（" + e.code() + "）：" + e.getMessage());
            }
        } catch (FkTransportException e) {
            publishError("无法连接 FK：" + e.getMessage());
        }
    }

    private void handleUnauthorized(FkApiException e) {
        synchronized (lock) {
            publishLocked(withState(State.UNAUTHORIZED, "设备令牌已失效，请重新配对（" + e.code() + "）"));
        }
    }

    private void publishError(String message) {
        synchronized (lock) {
            publishLocked(withState(State.ERROR, message));
        }
    }

    /** Build a status snapshot keeping the last known connection details. */
    private Status withState(State state, String message) {
        Status prev = status;
        long hb = lastHeartbeatAt != 0 ? lastHeartbeatAt : prev.lastHeartbeatAt();
        return new Status(state, message, hb, prev.serverTime(), serverVersion, controlSupported,
                playableSystemsSnapshot);
    }

    private void publishLocked(Status next) {
        status = next;
        for (Listener listener : listeners) {
            try {
                listener.onStatus(next);
            } catch (RuntimeException ignored) {
                // A faulty UI listener must never break the heartbeat loop.
            }
        }
    }

    private void stopControlLocked() {
        ControlSession session = controlSession;
        controlSession = null;
        if (session != null) {
            session.stop();
        }
    }

    private void maybeStartControlLocked() {
        if (!started || client == null || !controlSupported || commandHandler == null || controlSession != null) {
            return;
        }
        ControlSession session = new ControlSession(client);
        controlSession = session;
        session.start();
    }

    /**
     * Background consumer of {@code GET /control/stream}: waits for the {@code connected} event,
     * dispatches {@code command} events to the command handler and reconnects with exponential
     * backoff (1s &rarr; 30s) whenever the stream ends or fails to open.
     */
    private final class ControlSession {

        private final FkClient sessionClient;
        private final Object waitLock = new Object();
        private final Thread thread;
        private volatile boolean active = true;
        private volatile boolean connected;
        private volatile ControlStream stream;

        ControlSession(FkClient sessionClient) {
            this.sessionClient = sessionClient;
            this.thread = new Thread(this::runLoop, "fkl-hub-fk-control");
            this.thread.setDaemon(true);
        }

        void start() {
            thread.start();
        }

        void stop() {
            active = false;
            connected = false;
            ControlStream current = stream;
            stream = null;
            if (current != null) {
                current.close();
            }
            synchronized (waitLock) {
                waitLock.notifyAll();
            }
        }

        private void runLoop() {
            long backoffMillis = INITIAL_CONTROL_BACKOFF_MILLIS;
            try {
                while (active) {
                    ControlStream current = null;
                    try {
                        current = sessionClient.openControlStream();
                        stream = current;
                        if (!active) {
                            break;
                        }
                        ControlConnected ack = current.awaitConnected(CONTROL_CONNECTED_TIMEOUT);
                        if (ack == null) {
                            throw new FkTransportException("Control stream connected event timed out");
                        }
                        connected = true;
                        backoffMillis = INITIAL_CONTROL_BACKOFF_MILLIS;
                        while (active && !current.isClosed()) {
                            ControlCommand command = current.nextCommand(CONTROL_POLL_TIMEOUT);
                            if (command != null) {
                                dispatchCommand(current, command);
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // Unreachable FK, rejected token or a closed stream: reconnect after backoff.
                    } finally {
                        connected = false;
                        if (stream == current) {
                            stream = null;
                        }
                        if (current != null) {
                            current.close();
                        }
                    }
                    if (!active) {
                        break;
                    }
                    synchronized (waitLock) {
                        if (!active) {
                            break;
                        }
                        try {
                            waitLock.wait(backoffMillis);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                    backoffMillis = Math.min(MAX_CONTROL_BACKOFF_MILLIS, backoffMillis * 2);
                }
            } finally {
                connected = false;
                synchronized (lock) {
                    if (controlSession == this) {
                        controlSession = null;
                    }
                }
            }
        }

        private void dispatchCommand(ControlStream current, ControlCommand command) {
            CommandHandler handler = commandHandler;
            if (handler == null) {
                return;
            }
            CommandReporter reporter = result -> {
                if (result == null) {
                    return;
                }
                try {
                    sessionClient.postCommandResult(command.id(), result);
                } catch (RuntimeException ignored) {
                    // Best effort: FK expires commands whose results never arrive.
                }
            };
            try {
                handler.handle(command, reporter);
            } catch (RuntimeException e) {
                reporter.report(CommandResult.failed("指令处理异常：" + e.getMessage()));
            }
        }
    }

    public static String detectOs() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return "windows";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return "macos";
        }
        if (os.contains("linux")) {
            return "linux";
        }
        return os;
    }

    public static String detectArch() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        switch (arch) {
            case "amd64":
            case "x86_64":
            case "x64":
                return "x64";
            case "aarch64":
            case "arm64":
                return "arm64";
            case "x86":
            case "i386":
            case "i686":
                return "x86";
            default:
                return arch;
        }
    }

    public static String localHostname() {
        try {
            String name = InetAddress.getLocalHost().getHostName();
            if (name != null && !name.isBlank()) {
                return name;
            }
        } catch (Exception ignored) {
            // fall through to env / default
        }
        String env = System.getenv("COMPUTERNAME");
        if (env == null || env.isBlank()) {
            env = System.getenv("HOSTNAME");
        }
        return env != null && !env.isBlank() ? env : "fkl-hub";
    }
}

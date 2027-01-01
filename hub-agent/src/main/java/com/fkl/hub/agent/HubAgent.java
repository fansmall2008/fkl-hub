package com.fkl.hub.agent;

import com.fkl.hub.agent.config.HubConfig;
import com.fkl.hub.agent.config.HubPaths;
import com.fkl.hub.agent.fk.FkAgentLink;
import com.fkl.hub.agent.launch.LaunchException;
import com.fkl.hub.agent.launch.LaunchManager;
import com.fkl.hub.agent.retro.CoreInfo;
import com.fkl.hub.agent.retro.CoreScanner;
import com.fkl.hub.agent.retro.SystemCatalog;
import com.fkl.hub.agent.ui.UiServer;
import com.fkl.sdk.FkClient;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Facade wiring the agent subsystems together: persisted settings, the FK link (pairing and
 * heartbeat), RetroArch core probing and game launching.
 *
 * <p>The desktop shell owns one instance for the lifetime of the process; the loopback UI
 * server will reuse the same instance. Heartbeat reporting is wired here:
 * playable system keys come from the installed RetroArch cores and the running game id comes
 * from {@link LaunchManager}.</p>
 */
public final class HubAgent implements AutoCloseable {

    /** How long a core scan is reused for heartbeat reporting before re-reading RetroArch. */
    private static final long CORE_SCAN_TTL_MILLIS = 30_000L;

    private final HubPaths paths;
    private final HubConfig config;
    private final SystemCatalog catalog;
    private final FkAgentLink fkLink;
    private final LaunchManager launchManager;
    private final ControlCommandHandler commandHandler;
    private volatile UiServer uiServer;
    private final Object coresLock = new Object();
    private List<CoreInfo> coresCache = List.of();
    private long coresScannedAt;

    public HubAgent(HubPaths paths, HubConfig config) {
        this.paths = Objects.requireNonNull(paths, "paths");
        this.config = Objects.requireNonNull(config, "config");
        this.catalog = SystemCatalog.getDefault();
        this.fkLink = new FkAgentLink(paths, config);
        this.launchManager = new LaunchManager(paths, config);
        this.fkLink.setPlayableSystemsSupplier(this::playableSystems);
        this.fkLink.setRunningGameIdSupplier(launchManager::runningGameId);
        this.commandHandler = new ControlCommandHandler(this::launchGame, this::playableSystems,
                launchManager::isRunning);
        this.fkLink.setCommandHandler(commandHandler::handle);
        this.launchManager.addListener(commandHandler::onLaunchStatus);
    }

    /** Load {@code hub.properties} of {@code home} and build the agent facade. */
    public static HubAgent open(Path home) {
        HubPaths paths = new HubPaths(home);
        return new HubAgent(paths, HubConfig.load(paths.configFile()));
    }

    /** Start the FK link heartbeat loop (connects when FK is configured and paired). */
    public void start() {
        fkLink.start();
    }

    public HubPaths paths() {
        return paths;
    }

    public HubConfig config() {
        return config;
    }

    public FkAgentLink fkLink() {
        return fkLink;
    }

    public LaunchManager launchManager() {
        return launchManager;
    }

    public SystemCatalog catalog() {
        return catalog;
    }

    /**
     * Loopback HTTP server backing the big-screen UI, started lazily on first use. The server
     * binds {@code 127.0.0.1} on an ephemeral port and requires the per-process access token.
     */
    public synchronized UiServer uiServer() throws IOException {
        UiServer server = uiServer;
        if (server == null) {
            server = new UiServer(this);
            server.start();
            uiServer = server;
        }
        return server;
    }

    /** Loopback UI server when it has already been started, otherwise {@code null}. */
    public synchronized UiServer existingUiServer() {
        return uiServer;
    }

    /** Persist {@code hub.properties}, reconnect the FK link and drop the core scan cache. */
    public void saveConfig() throws IOException {
        config.save(paths.configFile());
        fkLink.reload();
        invalidateCores();
    }

    /** Installed cores of the effective RetroArch installation, cached for a short period. */
    public List<CoreInfo> scanCores() {
        synchronized (coresLock) {
            long now = System.currentTimeMillis();
            if (coresScannedAt != 0 && now - coresScannedAt < CORE_SCAN_TTL_MILLIS) {
                return coresCache;
            }
        }
        List<CoreInfo> scanned = List.copyOf(launchManager.scanCores());
        synchronized (coresLock) {
            coresCache = scanned;
            coresScannedAt = System.currentTimeMillis();
            return coresCache;
        }
    }

    /** Drop the cached core scan so the next call re-reads the RetroArch installation. */
    public void invalidateCores() {
        synchronized (coresLock) {
            coresScannedAt = 0;
        }
    }

    /** FK system keys runnable with the installed cores (reported by the heartbeat). */
    public List<String> playableSystems() {
        return CoreScanner.playableSystems(scanCores());
    }

    /**
     * Launch a game of the paired FK server on this machine.
     *
     * @throws LaunchException when the hub is not paired or the launch fails
     */
    public LaunchManager.LaunchResult launchGame(long gameId, String version,
                                                 LaunchManager.ProgressListener progress)
            throws LaunchException {
        FkClient client = fkLink.client().orElse(null);
        if (client == null) {
            throw new LaunchException(LaunchException.LAUNCH_FAILED,
                    "尚未连接 Frontend-Killer，请先在环境设置中完成 FK 对接");
        }
        return launchManager.launch(client, gameId, version, progress);
    }

    @Override
    public void close() {
        UiServer server = uiServer;
        uiServer = null;
        if (server != null) {
            server.close();
        }
        launchManager.close();
        fkLink.close();
    }
}

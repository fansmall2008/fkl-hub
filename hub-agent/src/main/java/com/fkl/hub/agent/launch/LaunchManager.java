package com.fkl.hub.agent.launch;

import com.fkl.hub.agent.config.HubConfig;
import com.fkl.hub.agent.config.HubPaths;
import com.fkl.hub.agent.retro.CoreInfo;
import com.fkl.hub.agent.retro.CoreScanner;
import com.fkl.hub.agent.retro.RetroArchInstall;
import com.fkl.hub.agent.retro.RetroArchLocator;
import com.fkl.hub.agent.retro.SystemCatalog;
import com.fkl.hub.agent.retro.SystemCatalog.SystemDef;
import com.fkl.sdk.FkClient;
import com.fkl.sdk.exception.FkApiException;
import com.fkl.sdk.exception.FkTransportException;
import com.fkl.sdk.model.BiosEntry;
import com.fkl.sdk.model.GameDetail;
import com.fkl.sdk.model.PlatformBios;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Launches a game from the FK library on this machine.
 *
 * <p>Flow: load {@code launch-profile.json} → locate RetroArch → fetch game detail → resolve the
 * core/fullscreen/extra args across the profile layers → download the game files (original names
 * preserved) → resolve, download and stage BIOS files plus per-launch options → run
 * {@code retroarch -L <core> <rom> [--fullscreen] --appendconfig <cfg>} → track the process.</p>
 *
 * <p>Only one game runs at a time; a second launch while one is running or starting fails with
 * {@link LaunchException#ALREADY_RUNNING}.</p>
 */
public final class LaunchManager implements AutoCloseable {

    /** Outcome of a successful launch. */
    public record LaunchResult(
            long gameId,
            String gameName,
            String systemKey,
            String coreId,
            Path corePath,
            Path romFile,
            boolean fullscreen,
            List<String> command,
            List<String> biosFiles,
            boolean biosCoreAutoSelect,
            Map<String, String> configOverrides,
            List<String> warnings,
            Path overrideConfig,
            Path logFile,
            long pid) {

        public LaunchResult {
            command = List.copyOf(command == null ? List.of() : command);
            biosFiles = List.copyOf(biosFiles == null ? List.of() : biosFiles);
            configOverrides = Collections.unmodifiableMap(new LinkedHashMap<>(
                    configOverrides == null ? Map.of() : configOverrides));
            warnings = List.copyOf(warnings == null ? List.of() : warnings);
        }
    }

    /** Running state snapshot; {@code running == false} means idle. */
    public record Status(
            boolean running,
            Long gameId,
            String gameName,
            String systemKey,
            String coreId,
            long pid,
            long startedAt,
            boolean fullscreen) {

        public static Status idle() {
            return new Status(false, null, null, null, null, -1L, 0L, false);
        }
    }

    /** Receives running/idle transitions. */
    @FunctionalInterface
    public interface Listener {
        void onStatus(Status status);
    }

    /** Receives human readable progress messages during a launch. */
    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(String message);
    }

    private static final class Session {
        final long gameId;
        final String gameName;
        final String systemKey;
        final String coreId;
        final boolean fullscreen;
        final long startedAt;
        final ProcessHandle handle;

        Session(long gameId, String gameName, String systemKey, String coreId,
                boolean fullscreen, long startedAt, ProcessHandle handle) {
            this.gameId = gameId;
            this.gameName = gameName;
            this.systemKey = systemKey;
            this.coreId = coreId;
            this.fullscreen = fullscreen;
            this.startedAt = startedAt;
            this.handle = handle;
        }
    }

    private final HubPaths paths;
    private final HubConfig config;
    private final ProcessLauncher processLauncher;
    private final SystemCatalog catalog;
    private final GameCache gameCache;
    private final BiosCache biosCache;
    private final AtomicBoolean launching = new AtomicBoolean(false);
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile Session current;

    public LaunchManager(HubPaths paths, HubConfig config) {
        this(paths, config, ProcessLauncher.system(), SystemCatalog.getDefault());
    }

    LaunchManager(HubPaths paths, HubConfig config, ProcessLauncher processLauncher) {
        this(paths, config, processLauncher, SystemCatalog.getDefault());
    }

    LaunchManager(HubPaths paths, HubConfig config, ProcessLauncher processLauncher, SystemCatalog catalog) {
        this.paths = Objects.requireNonNull(paths, "paths");
        this.config = Objects.requireNonNull(config, "config");
        this.processLauncher = Objects.requireNonNull(processLauncher, "processLauncher");
        this.catalog = catalog == null ? SystemCatalog.getDefault() : catalog;
        this.gameCache = new GameCache(paths);
        this.biosCache = new BiosCache(paths);
    }

    /** Whether an emulator process started by this manager is still alive. */
    public boolean isRunning() {
        Session session = current;
        return session != null && session.handle.isAlive();
    }

    /** Game id currently running, or {@code null} when idle (for heartbeats). */
    public Long runningGameId() {
        Session session = current;
        return session != null && session.handle.isAlive() ? session.gameId : null;
    }

    /** Current running state. */
    public Status status() {
        Session session = current;
        if (session == null || !session.handle.isAlive()) {
            return Status.idle();
        }
        return new Status(true, session.gameId, session.gameName, session.systemKey, session.coreId,
                session.handle.pid(), session.startedAt, session.fullscreen);
    }

    public void addListener(Listener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /** Ask the running emulator process to terminate. */
    public boolean stopCurrent() {
        Session session = current;
        if (session == null) {
            return false;
        }
        return session.handle.destroy();
    }

    @Override
    public void close() {
        stopCurrent();
    }

    /**
     * Resolve the effective RetroArch installation from the current settings and
     * {@code launch-profile.json}, or {@code null} when RetroArch cannot be found.
     */
    public RetroArchInstall resolveInstall() {
        LaunchProfile profile;
        try {
            profile = LaunchProfile.load(paths.launchProfileFile());
        } catch (IllegalArgumentException e) {
            profile = new LaunchProfile();
        }
        return resolveInstall(profile, new ArrayList<>());
    }

    /** Installed cores of the effective RetroArch installation; empty when RetroArch is missing. */
    public List<CoreInfo> scanCores() {
        RetroArchInstall install = resolveInstall();
        if (install == null) {
            return List.of();
        }
        return CoreScanner.scan(install.coresDir(), install.infoDir(), catalog);
    }

    /** Launch a game of the paired FK server on this machine. */
    public LaunchResult launch(FkClient client, long gameId, String version, ProgressListener progress)
            throws LaunchException {
        if (client == null) {
            throw new LaunchException(LaunchException.LAUNCH_FAILED, "尚未连接 Frontend-Killer");
        }
        if (isRunning()) {
            throw new LaunchException(LaunchException.ALREADY_RUNNING, "已有游戏正在运行，请先退出当前游戏");
        }
        if (!launching.compareAndSet(false, true)) {
            throw new LaunchException(LaunchException.ALREADY_RUNNING, "已有游戏正在启动");
        }
        ProgressListener reporter = progress == null ? m -> {
        } : progress;
        try {
            return doLaunch(client, gameId, version, reporter);
        } finally {
            launching.set(false);
        }
    }

    private LaunchResult doLaunch(FkClient client, long gameId, String version, ProgressListener progress)
            throws LaunchException {
        List<String> warnings = new ArrayList<>();

        progress.onProgress("读取启动配置…");
        LaunchProfile profile;
        try {
            profile = LaunchProfile.load(paths.launchProfileFile());
        } catch (IllegalArgumentException e) {
            warnings.add("launch-profile.json 解析失败，已使用默认配置：" + e.getMessage());
            profile = new LaunchProfile();
        }

        RetroArchInstall install = resolveInstall(profile, warnings);
        if (install == null) {
            throw new LaunchException(LaunchException.NO_RETROARCH,
                    "未找到 RetroArch，请先在环境设置中指定 RetroArch 可执行文件路径");
        }

        progress.onProgress("读取游戏信息…");
        GameDetail detail;
        try {
            detail = client.game(gameId);
        } catch (FkApiException | FkTransportException e) {
            throw new LaunchException(LaunchException.LAUNCH_FAILED, "获取游戏信息失败：" + e.getMessage(), e);
        }
        if (detail == null || detail.id() == null) {
            throw new LaunchException(LaunchException.LAUNCH_FAILED, "FK 未返回游戏信息");
        }
        String systemKey = detail.systemKey() == null ? "" : detail.systemKey().trim();
        SystemDef system = catalog.find(systemKey);
        if (system == null || !system.fkMapped()) {
            // FK only reports a systemKey for the original web-player systems; fall back to the
            // baseline system id so the extended catalog (PS2, Dreamcast, ...) can launch too.
            system = catalog.findByFkId(detail.systemId() == null ? null : detail.systemId().longValue());
        }
        if (system == null || !system.fkMapped()) {
            throw new LaunchException(LaunchException.UNSUPPORTED_SYSTEM,
                    "不支持的机种：" + (systemKey.isBlank() ? "未知" : systemKey));
        }
        Long platformId = detail.platformId();

        progress.onProgress("扫描 RetroArch 核心…");
        List<CoreInfo> cores = CoreScanner.scan(install.coresDir(), install.infoDir(), catalog);
        LaunchResolver.CoreResolution coreResolution =
                LaunchResolver.resolveCore(system, profile, platformId, gameId, cores);
        CoreInfo core = coreResolution.core();
        warnings.addAll(coreResolution.warnings());
        boolean fullscreen = LaunchResolver.resolveFullscreen(profile, system.key(), platformId, gameId);
        String extraArgs = LaunchResolver.resolveExtraArgs(profile, system.key(), platformId, gameId);

        progress.onProgress("准备游戏文件…");
        GameCache.CachedGame cached = gameCache.prepare(client, detail, version, progress::onProgress);

        BiosResolver.BiosPlan biosPlan = BiosResolver.NONE;
        Map<String, Path> biosSources = new LinkedHashMap<>();
        boolean needsBios = !isBlank(system.biosCoreOnly())
                || (system.bios() != null && !system.bios().isEmpty())
                || (system.biosGroups() != null && !system.biosGroups().isEmpty());
        if (needsBios) {
            progress.onProgress("检查 BIOS…");
            Map<String, String> biosOverrides = LaunchResolver.resolveBiosOverrides(profile, system.key(), platformId, gameId);
            Path retroSystemDir = install.systemDir();
            Map<String, Path> localSources = mergeBiosSources(biosCache.listCached(system.key()), retroSystemDir);
            PlatformBios platformBios = null;
            Set<String> fkAvailable = new LinkedHashSet<>();
            if (platformId != null) {
                try {
                    platformBios = client.platformBios(platformId);
                } catch (FkApiException e) {
                    if (e.httpStatus() == 404) {
                        warnings.add("FK 未提供该平台的 BIOS 清单，仅使用本地 BIOS");
                    } else {
                        throw new LaunchException(LaunchException.LAUNCH_FAILED,
                                "获取 BIOS 清单失败：" + e.getMessage(), e);
                    }
                } catch (FkTransportException e) {
                    warnings.add("无法从 FK 获取 BIOS 清单（" + e.getMessage() + "），仅使用本地 BIOS");
                }
                if (platformBios != null && platformBios.entries() != null) {
                    for (BiosEntry entry : platformBios.entries()) {
                        if (entry != null && Boolean.TRUE.equals(entry.installed())
                                && !isBlank(entry.fileId()) && !isBlank(entry.file())) {
                            fkAvailable.add(entry.file().trim());
                        }
                    }
                }
            }
            Set<String> available = new LinkedHashSet<>();
            available.addAll(localSources.keySet());
            available.addAll(fkAvailable);
            BiosResolver.BiosPlan plan = BiosResolver.resolve(system, core.coreId(), available, biosOverrides);
            if (!plan.missingRequired().isEmpty()) {
                throw missingBios(plan.missingRequired());
            }
            if (platformBios != null && !plan.stagedFiles().isEmpty()) {
                biosCache.ensureCached(client, system.key(), platformBios, plan.stagedFiles(), progress::onProgress);
                localSources = mergeBiosSources(biosCache.listCached(system.key()), retroSystemDir);
                plan = BiosResolver.resolve(system, core.coreId(), localSources.keySet(), biosOverrides);
                if (!plan.missingRequired().isEmpty()) {
                    throw missingBios(plan.missingRequired());
                }
            }
            biosSources = localSources;
            biosPlan = plan;
            warnings.addAll(plan.notes());
        }

        Path runtimeDir = paths.gameRuntimeDir(gameId);
        Path biosStageDir = runtimeDir.resolve("bios");
        Path overrideConfig = null;
        List<String> biosFiles = List.of();
        Map<String, String> appliedOptions = Map.of();
        if (biosPlan.applicable()
                && (!biosPlan.stagedFiles().isEmpty() || !biosPlan.configOverrides().isEmpty())) {
            try {
                deleteRecursively(biosStageDir);
                Files.createDirectories(runtimeDir);
                if (!biosPlan.stagedFiles().isEmpty()) {
                    Files.createDirectories(biosStageDir);
                }
                List<String> staged = new ArrayList<>();
                for (String file : biosPlan.stagedFiles()) {
                    String canonical = safeLinkName(file);
                    Path source = findBiosSource(system, file, biosSources);
                    if (source == null) {
                        warnings.add("BIOS 文件 " + file + " 在本地不可用，已跳过");
                        continue;
                    }
                    Path link = biosStageDir.resolve(canonical).normalize();
                    if (!link.startsWith(biosStageDir)) {
                        warnings.add("非法的 BIOS 文件名：" + file);
                        continue;
                    }
                    linkOrCopy(source, link);
                    staged.add(canonical);
                }
                if (!staged.isEmpty() || !biosPlan.configOverrides().isEmpty()) {
                    overrideConfig = runtimeDir.resolve("override.cfg");
                    writeOverrideConfig(overrideConfig, gameId, staged.isEmpty() ? null : biosStageDir,
                            biosPlan.configOverrides());
                    biosFiles = staged;
                    appliedOptions = biosPlan.configOverrides();
                }
            } catch (IOException e) {
                throw new LaunchException(LaunchException.LAUNCH_FAILED,
                        "准备 BIOS 运行目录失败：" + e.getMessage(), e);
            }
        }

        progress.onProgress("启动 RetroArch…");
        List<String> command = new ArrayList<>();
        command.add(install.executable().toString());
        String template = profile.getProvider().effectiveArgsTemplate();
        command.addAll(ArgsTemplate.expand(template, core.binaryFile().toString(),
                cached.romFile().toString(), fullscreen));
        if (overrideConfig != null) {
            command.add("--appendconfig");
            command.add(overrideConfig.toString());
        }
        command.addAll(ArgsTemplate.tokenize(config.getRetroArchExtraArgs()));
        command.addAll(ArgsTemplate.tokenize(extraArgs));

        Path logFile = paths.logsDir().resolve("retroarch.log");
        Path workDir = cached.romFile().getParent();
        if (workDir == null) {
            workDir = paths.cacheDir();
        }
        ProcessHandle handle;
        try {
            Files.createDirectories(paths.logsDir());
            handle = processLauncher.start(command, workDir, logFile);
        } catch (IOException e) {
            throw new LaunchException(LaunchException.LAUNCH_FAILED,
                    "启动 RetroArch 失败：" + e.getMessage(), e);
        }
        if (handle == null) {
            throw new LaunchException(LaunchException.LAUNCH_FAILED, "启动 RetroArch 失败：未返回进程句柄");
        }

        long startedAt = System.currentTimeMillis();
        Session session = new Session(gameId, cached.name(), system.key(), core.coreId(), fullscreen,
                startedAt, handle);
        current = session;
        handle.onExit().thenAccept(ph -> {
            if (current == session) {
                current = null;
                notifyStatus(Status.idle());
            }
        });
        Status running = new Status(true, gameId, cached.name(), system.key(), core.coreId(),
                handle.pid(), startedAt, fullscreen);
        notifyStatus(running);
        return new LaunchResult(gameId, cached.name(), system.key(), core.coreId(), core.binaryFile(),
                cached.romFile(), fullscreen, command, biosFiles, biosPlan.coreAutoSelect(), appliedOptions,
                warnings, overrideConfig, logFile, handle.pid());
    }

    private RetroArchInstall resolveInstall(LaunchProfile profile, List<String> warnings) {
        LaunchProfile.Provider provider = profile.getProvider();
        String providerExe = isBlank(provider.getExecutable()) ? "" : provider.getExecutable().trim();
        String coresOverride = isBlank(provider.getCoresDir()) ? "" : provider.getCoresDir().trim();
        if (!providerExe.isEmpty()) {
            Path exe = RetroArchLocator.resolveExecutable(providerExe);
            if (exe != null) {
                RetroArchInstall install = RetroArchLocator.fromExecutable(exe, config, "profile");
                return applyCoresOverride(install, coresOverride, warnings);
            }
            warnings.add("launch-profile.json 中配置的 RetroArch 路径无效：" + providerExe + "，已回退到环境设置");
        }
        RetroArchInstall install = RetroArchLocator.detect(config);
        if (install == null) {
            return null;
        }
        return applyCoresOverride(install, coresOverride, warnings);
    }

    private static RetroArchInstall applyCoresOverride(RetroArchInstall install, String coresOverride,
                                                       List<String> warnings) {
        if (coresOverride.isEmpty()) {
            return install;
        }
        Path cores = Paths.get(coresOverride).toAbsolutePath().normalize();
        if (cores.equals(install.coresDir())) {
            return install;
        }
        if (!Files.isDirectory(cores)) {
            warnings.add("launch-profile.json 中配置的核心目录不存在：" + coresOverride);
            return install;
        }
        return new RetroArchInstall(install.executable(), install.appDir(), install.configDir(),
                install.configFile(), cores, cores, install.systemDir(), install.source());
    }

    private static Map<String, Path> mergeBiosSources(Map<String, Path> cached, Path retroSystemDir) {
        Map<String, Path> merged = new LinkedHashMap<>();
        if (retroSystemDir != null) {
            merged.putAll(BiosCache.scanDir(retroSystemDir));
        }
        if (cached != null) {
            merged.putAll(cached);
        }
        return merged;
    }

    private static Path findBiosSource(SystemDef system, String file, Map<String, Path> sources) {
        if (sources == null || sources.isEmpty() || isBlank(file)) {
            return null;
        }
        String actual = BiosResolver.resolveAvailableName(system, file, sources.keySet());
        if (actual == null) {
            return null;
        }
        return sources.get(actual.toLowerCase(Locale.ROOT));
    }

    private static void linkOrCopy(Path source, Path link) throws IOException {
        Files.deleteIfExists(link);
        try {
            Files.createLink(link, source);
        } catch (UnsupportedOperationException | IOException e) {
            Files.copy(source, link, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void writeOverrideConfig(Path file, long gameId, Path systemDir,
                                            Map<String, String> overrides) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# Generated by fkl-hub for game ").append(gameId).append("; do not edit.\n");
        if (systemDir != null) {
            String dir = systemDir.toAbsolutePath().toString().replace('\\', '/');
            sb.append("system_directory = \"").append(cfgEscape(dir)).append("\"\n");
        }
        for (Map.Entry<String, String> e : overrides.entrySet()) {
            if (isBlank(e.getKey()) || e.getValue() == null) {
                continue;
            }
            sb.append(e.getKey().trim()).append(" = \"").append(cfgEscape(e.getValue())).append("\"\n");
        }
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
    }

    private static String cfgEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String safeLinkName(String file) {
        String base = file == null ? "" : file.trim().replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        base = base.replaceAll("[<>:\"|?*\\x00-\\x1f]", "_").trim();
        if (base.isEmpty() || ".".equals(base) || "..".equals(base)) {
            return "bios_" + Integer.toHexString(String.valueOf(file).hashCode());
        }
        return base;
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        if (Files.isDirectory(dir)) {
            try (Stream<Path> stream = Files.walk(dir)) {
                List<Path> paths = stream.sorted(Comparator.reverseOrder()).toList();
                for (Path p : paths) {
                    Files.deleteIfExists(p);
                }
            }
        } else {
            Files.deleteIfExists(dir);
        }
    }

    private static LaunchException missingBios(List<String> missing) {
        return new LaunchException(LaunchException.BIOS_REQUIRED_MISSING,
                "缺少必需 BIOS：" + String.join("、", missing) + "。请先在 Frontend-Killer 中导入该平台的 BIOS 后重试");
    }

    private void notifyStatus(Status status) {
        for (Listener listener : listeners) {
            try {
                listener.onStatus(status);
            } catch (RuntimeException ignored) {
                // A broken listener must not break the launch flow.
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

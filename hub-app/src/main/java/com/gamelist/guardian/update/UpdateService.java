package com.gamelist.guardian.update;

import com.gamelist.guardian.GuardianApp;
import com.gamelist.guardian.Log;
import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.core.GuardianPaths;
import com.gamelist.guardian.core.ProcessManager;
import com.gamelist.guardian.i18n.I18n;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 更新检测服务：分别检查 fkl-hub 与 FK 内核在 GitHub Releases 上的最新版本，
 * 选择当前平台可用的安装资产并支持下载。
 *
 * 资产命名约定：
 * - fkl-hub：fkl-hub-&lt;ver&gt;-windows-x64.zip / fkl-hub-&lt;ver&gt;-linux-x86_64.tar.gz / fkl-hub-&lt;ver&gt;-linux-aarch64.tar.gz；
 *   以及 Tomcat 式通用发行包 fkl-hub-&lt;ver&gt;-universal.zip（Windows 构建）/ fkl-hub-&lt;ver&gt;-universal.tar.gz（Linux 构建），
 *   未找到平台专属包时回退选用通用包
 * - FK 内核：&lt;ver&gt;-jar.zip（内含 webGamelistOper-&lt;ver&gt;.jar）或直接的 webGamelistOper-&lt;ver&gt;.jar
 */
public class UpdateService {

    public static final String HUB_COMPONENT = "hub";
    public static final String FK_COMPONENT = "fk";
    public static final String HUB_DISPLAY_NAME = "fkl-hub";
    public static final String FK_DISPLAY_NAME = "FK 内核";

    private static final Pattern FK_JAR_NAME = Pattern.compile("(?i)^webgamelistoper-(.+)\\.jar$");

    public enum Status {
        UPDATE_AVAILABLE,
        UP_TO_DATE,
        NO_RELEASE,
        ERROR
    }

    public record ComponentUpdate(String component, String displayName, String currentVersion,
                                  String latestVersion, Status status, String message,
                                  ReleaseInfo release, ReleaseAsset asset) {

        /** 存在新版本且已找到可安装的资产 */
        public boolean hasUpdate() {
            return status == Status.UPDATE_AVAILABLE && asset != null;
        }

        /** 存在新版本（无论是否找到可安装资产） */
        public boolean isNewerAvailable() {
            return status == Status.UPDATE_AVAILABLE;
        }

        public String summary() {
            return switch (status) {
                case UPDATE_AVAILABLE -> I18n.t("update.summary.available", latestVersion);
                case UP_TO_DATE -> I18n.t("update.summary.latest");
                case NO_RELEASE -> I18n.t("update.summary.noRelease");
                case ERROR -> message == null || message.isBlank()
                        ? I18n.t("update.summary.failed") : message;
            };
        }
    }

    public record CheckResult(ComponentUpdate hub, ComponentUpdate fk) {

        public boolean hasAnyUpdate() {
            return hub.isNewerAvailable() || fk.isNewerAvailable();
        }

        public boolean hasInstallableUpdate() {
            return hub.hasUpdate() || fk.hasUpdate();
        }

        public String summary() {
            return I18n.t("update.summary.pair", hub.displayName(), hub.summary(),
                    fk.displayName(), fk.summary());
        }
    }

    private final GuardianConfig config;
    private final ProcessManager manager;
    private final Path home;
    private final GitHubReleaseClient client;

    public UpdateService(GuardianConfig config, ProcessManager manager, Path home) {
        this.config = config;
        this.manager = manager;
        this.home = home;
        this.client = new GitHubReleaseClient(config.getUpdateApiBase());
    }

    public String hubRepo() {
        return config.getUpdateHubRepo();
    }

    public String fkRepo() {
        return config.getUpdateFkRepo();
    }

    public String apiBase() {
        return config.getUpdateApiBase();
    }

    public Path home() {
        return home;
    }

    public CheckResult checkAll() {
        return new CheckResult(checkHub(), checkFk());
    }

    public ComponentUpdate checkHub() {
        return checkRelease(HUB_COMPONENT, HUB_DISPLAY_NAME, GuardianApp.VERSION, hubRepo(), false);
    }

    /** 检查 FK 内核更新；未安装（找不到 JAR）时按空版本处理，视为可安装最新版 */
    public ComponentUpdate checkFk() {
        return checkRelease(FK_COMPONENT, I18n.t("update.display.fk"), currentFkVersion(), fkRepo(), true);
    }

    private ComponentUpdate checkRelease(String component, String displayName, String current,
                                         String repo, boolean isFk) {
        try {
            // 每次检查前同步最新配置的 GitHub Token（设置里修改后无需重启）
            client.setToken(config.getGithubToken());
            ReleaseInfo release = client.latestRelease(repo);
            if (release == null) {
                return new ComponentUpdate(component, displayName, current, "", Status.NO_RELEASE,
                        I18n.t("update.summary.noRelease"), null, null);
            }
            String latest = release.version();
            if (latest.isEmpty() || !UpdateVersion.isNewer(latest, current)) {
                String shown = latest.isEmpty() ? current : latest;
                // 已是最新时也选出安装包：供「补齐本地组件」下载本地缺失的 fk/ 内容
                ReleaseAsset asset = selectAsset(release, shown, isFk);
                return new ComponentUpdate(component, displayName, current, shown,
                        Status.UP_TO_DATE, I18n.t("update.summary.latest"), release, asset);
            }
            ReleaseAsset asset = selectAsset(release, latest, isFk);
            if (asset == null) {
                String message = I18n.t(isFk ? "update.err.noFkAsset" : "update.err.noHubAsset", latest);
                return new ComponentUpdate(component, displayName, current, latest, Status.ERROR,
                        message, release, null);
            }
            return new ComponentUpdate(component, displayName, current, latest, Status.UPDATE_AVAILABLE,
                    I18n.t("update.summary.available", latest), release, asset);
        } catch (UpdateException e) {
            Log.warn(displayName + " 检查更新失败: " + e.getMessage());
            return new ComponentUpdate(component, displayName, current, "", Status.ERROR,
                    I18n.t("update.checkFailed", e.getMessage()), null, null);
        }
    }

    private static ReleaseAsset selectAsset(ReleaseInfo release, String version, boolean isFk) {
        if (release == null || release.assets() == null) {
            return null;
        }
        return isFk
                ? selectFkAsset(release.assets(), version)
                : selectHubAsset(release.assets(), System.getProperty("os.name", ""),
                System.getProperty("os.arch", ""));
    }

    /** 当前 FK 内核 JAR 路径（未找到返回 null） */
    public Path currentFkJar() {
        if (manager == null) {
            return null;
        }
        Path fkDir = manager.resolveFkDir();
        if (fkDir == null) {
            return null;
        }
        return manager.resolveFkJar(fkDir);
    }

    /** 当前 FK 内核版本：优先读 JAR Manifest 的 Implementation-Version，失败回退文件名 */
    public String currentFkVersion() {
        return readFkVersion(currentFkJar());
    }

    /** 本地 FK 组件状态：FK 目录、FK 主程序 JAR、本地规则（data/rules）是否齐全 */
    public record LocalFkState(Path fkDir, boolean hasJar, boolean hasRules, String description) {

        /** 主程序与本地规则均齐全 */
        public boolean complete() {
            return hasJar && hasRules;
        }

        /** 存在可补齐的缺失项 */
        public boolean needsRepair() {
            return !complete();
        }
    }

    /** 检查本地 FK 组件：FK 主程序 JAR 与 data/rules 是否缺失（供「补齐本地组件」判断） */
    public LocalFkState localFkState() {
        Path fkDir = manager == null ? null : manager.resolveFkDir();
        if (fkDir == null) {
            fkDir = GuardianPaths.appBase().toAbsolutePath().normalize().resolve("fk");
        }
        Path jar = manager == null ? null : manager.resolveFkJar(fkDir);
        boolean hasJar = jar != null && Files.isRegularFile(jar);
        boolean hasRules = hasAnyFile(fkDir.resolve("data").resolve("rules"), 3);
        String description;
        if (!Files.isDirectory(fkDir)) {
            description = I18n.t("update.local.notInstalled", fkDir);
        } else if (!hasJar && !hasRules) {
            description = I18n.t("update.local.missingBoth");
        } else if (!hasJar) {
            description = I18n.t("update.local.missingJar");
        } else if (!hasRules) {
            description = I18n.t("update.local.missingRules");
        } else {
            description = I18n.t("update.local.complete");
        }
        return new LocalFkState(fkDir, hasJar, hasRules, description);
    }

    private static boolean hasAnyFile(Path dir, int maxDepth) {
        if (dir == null || !Files.isDirectory(dir)) {
            return false;
        }
        try (Stream<Path> s = Files.walk(dir, maxDepth)) {
            return s.anyMatch(Files::isRegularFile);
        } catch (IOException e) {
            return false;
        }
    }

    public static String readFkVersion(Path jar) {
        if (jar == null || !Files.isRegularFile(jar)) {
            return "";
        }
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            Manifest manifest = jarFile.getManifest();
            if (manifest != null) {
                String version = manifest.getMainAttributes().getValue("Implementation-Version");
                if (version != null && !version.isBlank()) {
                    return UpdateVersion.normalize(version);
                }
            }
        } catch (IOException ignored) {
            // 不是合法 JAR，回退文件名解析
        }
        Path name = jar.getFileName();
        if (name == null) {
            return "";
        }
        Matcher m = FK_JAR_NAME.matcher(name.toString());
        return m.matches() ? UpdateVersion.normalize(m.group(1)) : "";
    }

    public void downloadAsset(ReleaseAsset asset, Path target, GitHubReleaseClient.DownloadProgress progress)
            throws UpdateException {
        if (asset == null) {
            throw new UpdateException(I18n.t("update.err.noAsset"));
        }
        client.download(asset.downloadUrl(), target, progress);
    }

    /**
     * 选择当前平台可用的 fkl-hub 安装包：
     * Windows → fkl-hub-*-windows-x64.zip，其次通用包 fkl-hub-*-universal.zip；
     * Linux → fkl-hub-*-linux-x86_64(或 x64/amd64).tar.gz / linux-aarch64(或 arm64).tar.gz，其次通用包 fkl-hub-*-universal.tar.gz。
     */
    public static ReleaseAsset selectHubAsset(List<ReleaseAsset> assets, String osName, String osArch) {
        if (assets == null || assets.isEmpty()) {
            return null;
        }
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        String arch = osArch == null ? "" : osArch.toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            ReleaseAsset universal = null;
            for (ReleaseAsset a : assets) {
                String n = a.name().toLowerCase(Locale.ROOT);
                if (!n.startsWith("fkl-hub-")) {
                    continue;
                }
                if (n.endsWith("-windows-x64.zip")) {
                    return a;
                }
                if (universal == null && n.endsWith("-universal.zip")) {
                    universal = a;
                }
            }
            return universal;
        }
        if (os.contains("linux") || os.contains("nux")) {
            boolean arm = arch.contains("aarch64") || arch.contains("arm64");
            boolean x64 = arch.contains("amd64") || arch.contains("x86_64") || arch.contains("x64");
            if (!arm && !x64) {
                return null;
            }
            ReleaseAsset universal = null;
            for (ReleaseAsset a : assets) {
                String n = a.name().toLowerCase(Locale.ROOT);
                if (!n.startsWith("fkl-hub-")) {
                    continue;
                }
                if (n.endsWith("-universal.tar.gz")) {
                    if (universal == null) {
                        universal = a;
                    }
                    continue;
                }
                if (!n.endsWith(".tar.gz") || !n.contains("-linux-")) {
                    continue;
                }
                if (arm && (n.contains("-linux-arm64") || n.contains("-linux-aarch64"))) {
                    return a;
                }
                if (x64 && !arm && (n.contains("-linux-x64") || n.contains("-linux-x86_64")
                        || n.contains("-linux-amd64"))) {
                    return a;
                }
            }
            return universal;
        }
        return null;
    }

    /**
     * 选择 FK 内核安装资产：优先与版本号精确匹配的 &lt;ver&gt;-jar.zip，其次任意 *-jar.zip，
     * 最后回退直接的 webGamelistOper-*.jar。
     */
    public static ReleaseAsset selectFkAsset(List<ReleaseAsset> assets, String version) {
        if (assets == null || assets.isEmpty()) {
            return null;
        }
        String v = UpdateVersion.normalize(version).toLowerCase(Locale.ROOT);
        ReleaseAsset fallbackZip = null;
        ReleaseAsset plainJar = null;
        for (ReleaseAsset a : assets) {
            String n = a.name().toLowerCase(Locale.ROOT);
            if (n.endsWith("-jar.zip")) {
                if (!v.isEmpty() && n.equals(v + "-jar.zip")) {
                    return a;
                }
                if (fallbackZip == null) {
                    fallbackZip = a;
                }
            } else if (plainJar == null && n.startsWith("webgamelistoper-") && n.endsWith(".jar")) {
                plainJar = a;
            }
        }
        return fallbackZip != null ? fallbackZip : plainJar;
    }
}

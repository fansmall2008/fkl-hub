package com.gamelist.guardian.core;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.security.ProtectionDomain;

/**
 * 守护程序路径解析：
 * - home：放配置 guardian.properties、锁文件、守护日志与子进程 stdout/stderr 日志；
 * - app base：程序根目录（启动脚本 -Dfkl.base > jpackage app-image 根目录 > 通用发行包
 *   &lt;base&gt;/app/hub-app-*.jar 推导 &lt;base&gt;）；开发模式下为当前工作目录。
 */
public final class GuardianPaths {

    private GuardianPaths() {
    }

    /**
     * 解析守护程序 home 目录。优先级：
     * 命令行 --home=xxx > 系统属性 guardian.home > 环境变量 FK_GUARDIAN_HOME > 程序所在目录（可写时）> 当前工作目录
     */
    public static Path resolveHome(String cliHome) {
        if (cliHome != null && !cliHome.isBlank()) {
            return Paths.get(cliHome).toAbsolutePath().normalize();
        }
        String prop = System.getProperty("guardian.home");
        if (prop != null && !prop.isBlank()) {
            return Paths.get(prop).toAbsolutePath().normalize();
        }
        String env = System.getenv("FK_GUARDIAN_HOME");
        if (env != null && !env.isBlank()) {
            return Paths.get(env).toAbsolutePath().normalize();
        }
        Path base = appBase();
        if (Files.isDirectory(base) && Files.isWritable(base)) {
            return base;
        }
        return Paths.get("").toAbsolutePath().normalize();
    }

    /**
     * 程序根目录。优先级：
     * 1) 启动脚本传入的 -Dfkl.base=<base>（Tomcat 式通用发行包）；
     * 2) jpackage app-image（属性 jpackage.app-path）：
     *    Windows: <base>/FK-Guard.exe -> <base>；Linux: <base>/bin/FK-Guard 或 <base>/lib/app/FK-Guard -> <base>；
     * 3) 通用发行包布局：jar 位于 <base>/app/hub-app-*.jar -> <base>；
     * 4) 开发模式（classes 目录启动）：当前工作目录。
     */
    public static Path appBase() {
        String base = System.getProperty("fkl.base");
        if (base != null && !base.isBlank()) {
            return Paths.get(base).toAbsolutePath().normalize();
        }
        String appPath = System.getProperty("jpackage.app-path");
        if (appPath != null && !appPath.isBlank()) {
            Path p = Paths.get(appPath).toAbsolutePath().normalize();
            Path dir = p.getParent();
            if (dir == null) {
                return Paths.get("").toAbsolutePath().normalize();
            }
            String name = fileName(dir);
            if ("bin".equals(name)) {
                Path parent = dir.getParent();
                return parent != null ? parent : dir;
            }
            if ("app".equals(name)) {
                Path lib = dir.getParent();
                if (lib != null && "lib".equals(fileName(lib)) && lib.getParent() != null) {
                    return lib.getParent();
                }
                return dir;
            }
            return dir;
        }
        Path detected = detectUniversalBase();
        if (detected != null) {
            return detected;
        }
        return Paths.get("").toAbsolutePath().normalize();
    }

    /** 通用发行包：代码来源 jar 位于 <base>/app/ 下时返回 <base>；classes 目录（开发模式）返回 null */
    private static Path detectUniversalBase() {
        try {
            ProtectionDomain pd = GuardianPaths.class.getProtectionDomain();
            CodeSource cs = pd == null ? null : pd.getCodeSource();
            URL loc = cs == null ? null : cs.getLocation();
            if (loc == null) {
                return null;
            }
            Path path = Paths.get(loc.toURI()).toAbsolutePath().normalize();
            if (!Files.isRegularFile(path)) {
                return null;
            }
            Path app = path.getParent();
            if (app == null || !"app".equals(fileName(app))) {
                return null;
            }
            return app.getParent();
        } catch (Exception e) {
            return null;
        }
    }

    public static void ensureDir(Path dir) throws IOException {
        if (dir != null) {
            Files.createDirectories(dir);
        }
    }

    private static String fileName(Path p) {
        Path name = p.getFileName();
        return name == null ? "" : name.toString();
    }
}

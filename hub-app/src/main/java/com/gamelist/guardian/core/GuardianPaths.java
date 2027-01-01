package com.gamelist.guardian.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 守护程序路径解析：
 * - home：放配置 guardian.properties、锁文件、守护日志与子进程 stdout/stderr 日志；
 * - app base：打包后 jpackage app-image 的根目录；开发模式下为当前工作目录。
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
     * 打包后的程序根目录（jpackage app-image 根目录）。开发模式（非 jpackage 启动）返回当前工作目录。
     * Windows: <base>/FK-Guard.exe -> <base>
     * Linux:   <base>/bin/FK-Guard 或 <base>/lib/app/FK-Guard -> <base>
     */
    public static Path appBase() {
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
        return Paths.get("").toAbsolutePath().normalize();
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

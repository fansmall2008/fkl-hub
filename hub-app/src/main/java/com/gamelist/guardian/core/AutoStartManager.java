package com.gamelist.guardian.core;

import com.gamelist.guardian.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 开机自启管理：
 * - Windows：写入 HKCU\Software\Microsoft\Windows\CurrentVersion\Run（当前用户，无需管理员权限）
 * - Linux：写入 ~/.config/autostart/frontend-killer-guard.desktop
 * 自启时带 --minimized 参数，启动后直接缩在托盘里。
 */
public final class AutoStartManager {

    private static final String WIN_RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";
    private static final String WIN_VALUE_NAME = "FrontendKillerGuard";
    private static final String DESKTOP_FILE_NAME = "frontend-killer-guard.desktop";

    private AutoStartManager() {
    }

    public static boolean isSupported() {
        return isWindows() || isLinux();
    }

    public static boolean isEnabled() {
        if (isWindows()) {
            return isWinEnabled();
        }
        if (isLinux()) {
            return Files.isRegularFile(linuxAutostartFile());
        }
        return false;
    }

    public static void setEnabled(boolean enabled) throws IOException, InterruptedException {
        if (isWindows()) {
            setWinEnabled(enabled);
        } else if (isLinux()) {
            setLinuxEnabled(enabled);
        } else {
            throw new IOException("当前操作系统不支持设置开机自启");
        }
    }

    /** 拼接当前程序的启动命令（jpackage 打包后为可执行文件；通用发行包/开发模式下退化为 java 命令，Windows 用 javaw 避免控制台窗口） */
    public static String launchCommand() {
        String appPath = System.getProperty("jpackage.app-path");
        if (appPath != null && !appPath.isBlank()) {
            return quote(appPath);
        }
        String javaExe = Paths.get(System.getProperty("java.home"), "bin",
                isWindows() ? "javaw.exe" : "java").toString();
        String classPath = System.getProperty("java.class.path", "");
        String[] entries = classPath.split(java.io.File.pathSeparator);
        if (entries.length == 1 && entries[0].endsWith(".jar")) {
            return quote(javaExe) + " -jar " + quote(entries[0]);
        }
        return quote(javaExe) + " -cp " + quote(classPath) + " com.gamelist.guardian.GuardianApp";
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static boolean isLinux() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    }

    private static String quote(String value) {
        return "\"" + value + "\"";
    }

    private static boolean isWinEnabled() {
        try {
            Process p = new ProcessBuilder("reg", "query", WIN_RUN_KEY, "/v", WIN_VALUE_NAME)
                    .redirectErrorStream(true)
                    .start();
            p.getInputStream().readAllBytes();
            return p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void setWinEnabled(boolean enabled) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        if (enabled) {
            String value = launchCommand() + " --minimized";
            cmd.add("reg");
            cmd.add("add");
            cmd.add(WIN_RUN_KEY);
            cmd.add("/v");
            cmd.add(WIN_VALUE_NAME);
            cmd.add("/t");
            cmd.add("REG_SZ");
            cmd.add("/d");
            cmd.add(value);
            cmd.add("/f");
        } else {
            cmd.add("reg");
            cmd.add("delete");
            cmd.add(WIN_RUN_KEY);
            cmd.add("/v");
            cmd.add(WIN_VALUE_NAME);
            cmd.add("/f");
        }
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (!p.waitFor(10, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new IOException("reg 命令执行超时");
        }
        int exit = p.exitValue();
        if (enabled) {
            if (exit != 0) {
                throw new IOException("写入开机自启注册表失败: " + output);
            }
            Log.info("已开启开机自启（Windows 注册表 HKCU Run）");
        } else {
            if (exit != 0 && isWinEnabled()) {
                throw new IOException("删除开机自启注册表项失败: " + output);
            }
            Log.info("已关闭开机自启（Windows 注册表 HKCU Run）");
        }
    }

    private static Path linuxAutostartFile() {
        String override = System.getProperty("guardian.autostart.dir");
        Path dir;
        if (override != null && !override.isBlank()) {
            dir = Paths.get(override);
        } else {
            dir = Paths.get(System.getProperty("user.home"), ".config", "autostart");
        }
        return dir.resolve(DESKTOP_FILE_NAME);
    }

    private static void setLinuxEnabled(boolean enabled) throws IOException {
        Path file = linuxAutostartFile();
        if (enabled) {
            Files.createDirectories(file.getParent());
            String content = "[Desktop Entry]\n"
                    + "Type=Application\n"
                    + "Name=Frontend-Killer Guard\n"
                    + "Comment=Frontend-Killer 守护程序\n"
                    + "Exec=" + launchCommand() + " --minimized\n"
                    + "Terminal=false\n"
                    + "X-GNOME-Autostart-enabled=true\n";
            Files.writeString(file, content, StandardCharsets.UTF_8);
            Log.info("已开启开机自启（Linux autostart: " + file + "）");
        } else {
            Files.deleteIfExists(file);
            Log.info("已关闭开机自启（Linux autostart）");
        }
    }
}

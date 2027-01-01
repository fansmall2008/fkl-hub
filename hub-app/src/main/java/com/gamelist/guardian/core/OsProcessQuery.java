package com.gamelist.guardian.core;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * 跨平台进程命令行查询。
 *
 * JDK 17 在 Windows 上 ProcessHandle.Info.commandLine() 始终为空，
 * 因此 Windows 走 PowerShell（CIM Win32_Process）查询，Linux 直接读 /proc/<pid>/cmdline，
 * 其他系统退回 ProcessHandle。
 */
public final class OsProcessQuery {

    private static final int TIMEOUT_SECONDS = 15;

    private OsProcessQuery() {
    }

    /** 进程 PID 与命令行 */
    public record ProcInfo(long pid, String commandLine) {
    }

    /** 返回命令行中包含 needle（不区分大小写）的进程列表 */
    public static List<ProcInfo> findByCommandLine(String needle) {
        String lowerNeedle = needle.toLowerCase(Locale.ROOT);
        List<ProcInfo> result = new ArrayList<>();
        if (isWindows()) {
            for (ProcInfo info : queryWindows()) {
                if (info.commandLine().toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
                    result.add(info);
                }
            }
        } else if (isLinux()) {
            for (ProcInfo info : queryLinux()) {
                if (info.commandLine().toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
                    result.add(info);
                }
            }
        } else {
            ProcessHandle.allProcesses().forEach(handle -> {
                Optional<String> cmd = handle.info().commandLine();
                if (cmd.isPresent() && cmd.get().toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
                    result.add(new ProcInfo(handle.pid(), cmd.get()));
                }
            });
        }
        return result;
    }

    /**
     * Windows：通过 PowerShell 查询 java/javaw 进程的命令行。
     * 命令行以 Base64（UTF-8）输出，避免控制台代码页导致中文路径乱码。
     */
    private static List<ProcInfo> queryWindows() {
        List<ProcInfo> result = new ArrayList<>();
        String script = "[Console]::OutputEncoding=[System.Text.Encoding]::UTF8; "
                + "Get-CimInstance Win32_Process -Filter \"Name='java.exe' OR Name='javaw.exe'\" "
                + "| Where-Object { $_.CommandLine } "
                + "| ForEach-Object { \"{0}`t{1}\" -f $_.ProcessId, [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($_.CommandLine)) }";
        // 用 -EncodedCommand（UTF-16LE Base64）传递脚本，避开 ProcessBuilder 对引号的转义差异
        String encoded = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                    "-ExecutionPolicy", "Bypass", "-EncodedCommand", encoded);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            process = pb.start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int tab = line.indexOf('\t');
                    if (tab <= 0) {
                        continue;
                    }
                    try {
                        long pid = Long.parseLong(line.substring(0, tab).trim());
                        String cmd = new String(Base64.getDecoder().decode(line.substring(tab + 1).trim()),
                                StandardCharsets.UTF_8);
                        result.add(new ProcInfo(pid, cmd));
                    } catch (Exception ignored) {
                        // 跳过无法解析的行
                    }
                }
            }
            process.waitFor(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // 查询失败视为没有匹配进程
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
        return result;
    }

    /** Linux：读取 /proc/<pid>/cmdline（NUL 分隔） */
    private static List<ProcInfo> queryLinux() {
        List<ProcInfo> result = new ArrayList<>();
        Path proc = Paths.get("/proc");
        if (!Files.isDirectory(proc)) {
            return result;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(proc)) {
            for (Path entry : stream) {
                String name = entry.getFileName().toString();
                if (!isDigits(name)) {
                    continue;
                }
                try {
                    byte[] raw = Files.readAllBytes(entry.resolve("cmdline"));
                    if (raw.length == 0) {
                        continue;
                    }
                    String cmd = new String(raw, java.nio.charset.StandardCharsets.UTF_8)
                            .replace('\0', ' ').trim();
                    result.add(new ProcInfo(Long.parseLong(name), cmd));
                } catch (Exception ignored) {
                    // 进程可能已退出或无权限读取
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private static boolean isDigits(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static boolean isLinux() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    }
}

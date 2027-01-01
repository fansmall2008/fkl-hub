package com.gamelist.guardian.update;

import com.gamelist.guardian.Log;
import com.gamelist.guardian.core.GuardianPaths;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * fkl-hub 自身更新安装器：
 * 1) prepare：解压新版本安装包到 &lt;home&gt;/update/staging-* 并校验目录结构；
 * 2) writeApplyScript：生成替换脚本（Windows PowerShell / Linux sh），等旧进程退出后替换程序文件
 *    （fkl-hub.exe + app + runtime 或 bin + lib），并从安装包的 fk/ 只补缺补齐缺失的 FK 主程序、
 *    data/rules、data/themes 与数据目录骨架（不覆盖已有文件，保留 fk/ 数据、配置、缓存与日志）；
 * 3) launchScript：以独立进程启动替换脚本，脚本最后会重新启动新版本 fkl-hub；
 * 4) repairFkComponents：独立「补齐本地组件」入口，从当前版本安装包只补缺合并 fk/。
 * 安装包布局识别支持 jpackage app-image（Windows: fkl-hub.exe + app + runtime；
 * Linux: bin/fkl-hub + lib）与 Tomcat 式通用发行包（bin/fkl-hub.bat|fkl-hub.sh + app）。
 * 自更新仅支持 jpackage 打包运行模式（存在 jpackage.app-path）；通用包可被 prepare/repair 解析。
 */
public final class HubInstaller {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    @FunctionalInterface
    public interface StatusListener {
        void status(String message);
    }

    public record Prepared(Path packageRoot, Path installDir, Path updateDir) {
    }

    public record RepairResult(boolean success, String message, int filesCopied, Path fkDir) {
    }

    private HubInstaller() {
    }

    /** 是否支持自更新：仅 jpackage 打包运行（存在 jpackage.app-path）时可替换程序目录 */
    public static boolean isSupported() {
        String appPath = System.getProperty("jpackage.app-path");
        return appPath != null && !appPath.isBlank();
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * 解压更新包到 staging 并校验，返回包根目录 / 安装目录 / update 目录。
     */
    public static Prepared prepare(Path archive, Path home, StatusListener listener) throws IOException {
        StatusListener status = listener == null ? m -> { } : listener;
        Path updateDir = home.resolve("update").toAbsolutePath().normalize();
        Files.createDirectories(updateDir);
        cleanupOldStaging(updateDir);
        Path staging = updateDir.resolve("staging-" + LocalDateTime.now().format(TS));
        Files.createDirectories(staging);
        String name = archive.getFileName().toString().toLowerCase(Locale.ROOT);
        status.status("正在解压更新包…");
        if (name.endsWith(".zip")) {
            extractZip(archive, staging);
        } else if (name.endsWith(".tar.gz") || name.endsWith(".tgz")) {
            extractTarGz(archive, staging);
        } else {
            throw new IOException("不支持的更新包格式：" + archive.getFileName());
        }
        Path root = locatePackageRoot(staging);
        if (root == null) {
            throw new IOException("更新包目录结构不符合 fkl-hub 安装包要求");
        }
        validatePackage(root);
        Path installDir = GuardianPaths.appBase().toAbsolutePath().normalize();
        return new Prepared(root, installDir, updateDir);
    }

    /** 解压 zip（UTF-8 条目名，带 Zip Slip 防护） */
    static void extractZip(Path zip, Path dest) throws IOException {
        Path root = dest.toAbsolutePath().normalize();
        Files.createDirectories(root);
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                String entryName = entry.getName().replace('\\', '/');
                Path out = root.resolve(entryName).normalize();
                if (!out.startsWith(root)) {
                    throw new IOException("安装包包含非法路径: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                    continue;
                }
                if (out.getParent() != null) {
                    Files.createDirectories(out.getParent());
                }
                Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** 解压 tar.gz（调用系统 tar） */
    static void extractTarGz(Path archive, Path dest) throws IOException {
        ProcessBuilder pb = new ProcessBuilder("tar", "-xzf",
                archive.toAbsolutePath().toString(), "-C", dest.toAbsolutePath().toString());
        pb.redirectErrorStream(true);
        try {
            Process p = pb.start();
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = p.waitFor();
            if (code != 0) {
                throw new IOException("解压 tar.gz 失败（退出码 " + code + "）：" + output.trim());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("解压被中断");
        }
    }

    /** 在 staging 中寻找安装包根目录（staging 自身、直接子目录或再下一层） */
    static Path locatePackageRoot(Path staging) throws IOException {
        if (looksLikePackageRoot(staging)) {
            return staging;
        }
        List<Path> level1 = listDirs(staging);
        for (Path dir : level1) {
            if (looksLikePackageRoot(dir)) {
                return dir;
            }
        }
        for (Path dir : level1) {
            for (Path child : listDirs(dir)) {
                if (looksLikePackageRoot(child)) {
                    return child;
                }
            }
        }
        return null;
    }

    static boolean looksLikePackageRoot(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return false;
        }
        boolean windowsLayout = Files.isRegularFile(dir.resolve("fkl-hub.exe"))
                && Files.isDirectory(dir.resolve("app"));
        boolean linuxLayout = Files.isRegularFile(dir.resolve("bin").resolve("fkl-hub"))
                && Files.isDirectory(dir.resolve("lib"));
        boolean universalLayout = isUniversalLayout(dir);
        return windowsLayout || linuxLayout || universalLayout;
    }

    /** 通用发行包布局：bin/fkl-hub.bat 或 bin/fkl-hub.sh + app 目录 */
    static boolean isUniversalLayout(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return false;
        }
        Path bin = dir.resolve("bin");
        return (Files.isRegularFile(bin.resolve("fkl-hub.bat"))
                || Files.isRegularFile(bin.resolve("fkl-hub.sh")))
                && Files.isDirectory(dir.resolve("app"));
    }

    /** 校验安装包结构：可执行文件/启动脚本、程序目录、hub-app-*.jar（jpackage Windows 包还需 runtime） */
    static void validatePackage(Path root) throws IOException {
        boolean windowsLayout = Files.isRegularFile(root.resolve("fkl-hub.exe"))
                && Files.isDirectory(root.resolve("app"));
        boolean linuxLayout = Files.isRegularFile(root.resolve("bin").resolve("fkl-hub"))
                && Files.isDirectory(root.resolve("lib"));
        boolean universalLayout = isUniversalLayout(root);
        if (!windowsLayout && !linuxLayout && !universalLayout) {
            throw new IOException("更新包不是有效的 fkl-hub 安装包（缺少可执行文件、启动脚本或程序目录）");
        }
        if (windowsLayout) {
            if (findHubAppJar(root.resolve("app")) == null) {
                throw new IOException("更新包缺少 hub-app-*.jar");
            }
            if (!Files.isDirectory(root.resolve("runtime"))) {
                throw new IOException("更新包缺少 runtime 目录");
            }
            return;
        }
        if (linuxLayout) {
            Path lib = root.resolve("lib");
            if (findHubAppJar(lib) == null && findHubAppJar(lib.resolve("app")) == null) {
                throw new IOException("更新包缺少 hub-app-*.jar");
            }
            return;
        }
        if (findHubAppJar(root.resolve("app")) == null) {
            throw new IOException("更新包缺少 hub-app-*.jar");
        }
    }

    private static Path findHubAppJar(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return n.startsWith("hub-app-") && n.endsWith(".jar");
                    })
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /** 从完整 fk/ 目录只补缺合并到安装目录的 fk/（委托 FkLayout） */
    static int mergeFkOnlyMissing(Path sourceFk, Path targetFk) throws IOException {
        return FkLayout.mergeFkOnlyMissing(sourceFk, targetFk);
    }

    /**
     * 独立「补齐本地组件」：解压当前 fkl-hub 安装包到临时目录，只把包内 fk/ 缺失部分
     * （无 FK jar 时补 jar；data/rules、data/themes 目标不存在的文件；数据目录骨架）
     * 只补缺合并到 targetFkDir，不覆盖已有文件，不触碰 data/database 等用户数据。
     */
    public static RepairResult repairFkComponents(Path archive, Path home, Path targetFkDir,
                                                  StatusListener listener) {
        StatusListener status = listener == null ? m -> { } : listener;
        Path staging = null;
        try {
            Path updateDir = home.resolve("update").toAbsolutePath().normalize();
            Files.createDirectories(updateDir);
            staging = updateDir.resolve("repair-" + LocalDateTime.now().format(TS));
            Files.createDirectories(staging);
            String name = archive.getFileName().toString().toLowerCase(Locale.ROOT);
            status.status("正在解压更新包…");
            if (name.endsWith(".zip")) {
                extractZip(archive, staging);
            } else if (name.endsWith(".tar.gz") || name.endsWith(".tgz")) {
                extractTarGz(archive, staging);
            } else {
                return new RepairResult(false, "不支持的更新包格式：" + archive.getFileName(), 0, targetFkDir);
            }
            Path root = locatePackageRoot(staging);
            if (root == null) {
                return new RepairResult(false, "更新包目录结构不符合 fkl-hub 安装包要求", 0, targetFkDir);
            }
            Path sourceFk = root.resolve("fk");
            if (!Files.isDirectory(sourceFk)) {
                return new RepairResult(false,
                        "更新包中不含 fk/ 目录（" + archive.getFileName() + "），无法补齐本地组件", 0, targetFkDir);
            }
            Path target = targetFkDir == null
                    ? GuardianPaths.appBase().toAbsolutePath().normalize().resolve("fk")
                    : targetFkDir.toAbsolutePath().normalize();
            status.status("正在补齐缺失的 FK 主程序与本地数据…");
            int copied = FkLayout.mergeFkOnlyMissing(sourceFk, target);
            String message = copied > 0
                    ? "本地组件已补齐：复制 " + copied + " 个文件到 " + target
                    : "本地组件已完整，无需补齐（未覆盖任何已有文件）";
            Log.info("补齐本地组件: " + message);
            return new RepairResult(true, message, copied, target);
        } catch (IOException e) {
            Log.error("补齐本地组件失败", e);
            return new RepairResult(false, "补齐本地组件失败：" + e.getMessage(), 0, targetFkDir);
        } finally {
            if (staging != null) {
                deleteRecursivelyQuietly(staging);
            }
        }
    }

    /**
     * 生成替换脚本并写入 &lt;updateDir&gt;/apply-update-&lt;ts&gt;.ps1（带 UTF-8 BOM）或 .sh。
     */
    public static Path writeApplyScript(Prepared prepared, long oldPid, List<String> restartArgs)
            throws IOException {
        Files.createDirectories(prepared.updateDir());
        String ts = LocalDateTime.now().format(TS);
        Path logFile = prepared.updateDir().resolve("update.log");
        List<String> args = restartArgs == null ? List.of() : restartArgs;
        if (isWindows()) {
            Path script = prepared.updateDir().resolve("apply-update-" + ts + ".ps1");
            String content = buildWindowsScript(prepared, oldPid, args, logFile);
            // Windows PowerShell 5.1 需 UTF-8 BOM 才能正确解析含中文的脚本
            Files.writeString(script, "\uFEFF" + content, StandardCharsets.UTF_8);
            return script;
        }
        Path script = prepared.updateDir().resolve("apply-update-" + ts + ".sh");
        Files.writeString(script, buildLinuxScript(prepared, oldPid, args, logFile), StandardCharsets.UTF_8);
        try {
            script.toFile().setExecutable(true, false);
        } catch (Exception ignored) {
        }
        return script;
    }

    static String buildWindowsScript(Prepared prepared, long oldPid, List<String> restartArgs, Path logFile) {
        String args = windowsArgumentLine(restartArgs);
        StringBuilder sb = new StringBuilder();
        sb.append("$ErrorActionPreference = 'Stop'\r\n");
        sb.append("$src = ").append(psQuote(prepared.packageRoot().toAbsolutePath().toString())).append("\r\n");
        sb.append("$dst = ").append(psQuote(prepared.installDir().toAbsolutePath().toString())).append("\r\n");
        sb.append("$log = ").append(psQuote(logFile.toAbsolutePath().toString())).append("\r\n");
        sb.append("$oldPid = ").append(oldPid).append("\r\n");
        sb.append("\r\n");
        sb.append("function Write-UpdateLog([string]$msg) {\r\n");
        sb.append("    $line = (Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + ' ' + $msg\r\n");
        sb.append("    try { Add-Content -Path $log -Value $line -Encoding UTF8 } catch { }\r\n");
        sb.append("}\r\n");
        sb.append("\r\n");
        sb.append("try {\r\n");
        sb.append("    Write-UpdateLog ('等待旧进程退出（PID ' + $oldPid + '）…')\r\n");
        sb.append("    if ($oldPid -gt 0) {\r\n");
        sb.append("        try { Wait-Process -Id $oldPid -Timeout 120 -ErrorAction SilentlyContinue } catch { }\r\n");
        sb.append("        $p = Get-Process -Id $oldPid -ErrorAction SilentlyContinue\r\n");
        sb.append("        if ($p) { try { Stop-Process -Id $oldPid -Force -ErrorAction SilentlyContinue } catch { } }\r\n");
        sb.append("    }\r\n");
        sb.append("    Start-Sleep -Milliseconds 500\r\n");
        sb.append("    Write-UpdateLog '复制 app 目录…'\r\n");
        sb.append("    robocopy (Join-Path $src 'app') (Join-Path $dst 'app') /MIR /R:20 /W:1 /NFL /NDL /NJH /NJS /NP | Out-Null\r\n");
        sb.append("    if ($LASTEXITCODE -ge 8) { throw ('robocopy app 失败，退出码 ' + $LASTEXITCODE) }\r\n");
        sb.append("    Write-UpdateLog '复制 runtime 目录…'\r\n");
        sb.append("    robocopy (Join-Path $src 'runtime') (Join-Path $dst 'runtime') /MIR /R:20 /W:1 /NFL /NDL /NJH /NJS /NP | Out-Null\r\n");
        sb.append("    if ($LASTEXITCODE -ge 8) { throw ('robocopy runtime 失败，退出码 ' + $LASTEXITCODE) }\r\n");
        sb.append("    Write-UpdateLog '复制主程序文件…'\r\n");
        sb.append("    foreach ($f in @('fkl-hub.exe', 'fkl-hub.cfg')) {\r\n");
        sb.append("        $from = Join-Path $src $f\r\n");
        sb.append("        if (Test-Path -LiteralPath $from) {\r\n");
        sb.append("            Copy-Item -LiteralPath $from -Destination (Join-Path $dst $f) -Force\r\n");
        sb.append("        }\r\n");
        sb.append("    }\r\n");
        sb.append("    try {\r\n");
        sb.append("        $fkSrc = Join-Path $src 'fk'\r\n");
        sb.append("        $fkDst = Join-Path $dst 'fk'\r\n");
        sb.append("        if (Test-Path -LiteralPath $fkSrc) {\r\n");
        sb.append("            Write-UpdateLog '补齐本地组件（仅补缺，不覆盖已有文件）…'\r\n");
        sb.append("            New-Item -ItemType Directory -Force -Path $fkDst | Out-Null\r\n");
        sb.append("            foreach ($d in @('data\\rules', 'data\\themes', 'data\\database', 'data\\input', 'data\\rom-db\\metadat', 'data\\rom-db\\rdb', 'data\\work', 'logs')) {\r\n");
        sb.append("                New-Item -ItemType Directory -Force -Path (Join-Path $fkDst $d) | Out-Null\r\n");
        sb.append("            }\r\n");
        sb.append("            $existingJar = Get-ChildItem -LiteralPath $fkDst -Filter 'webGamelistOper-*.jar' -File -ErrorAction SilentlyContinue\r\n");
        sb.append("            if (-not $existingJar) {\r\n");
        sb.append("                Get-ChildItem -LiteralPath $fkSrc -Filter 'webGamelistOper-*.jar' -File -ErrorAction SilentlyContinue | ForEach-Object {\r\n");
        sb.append("                    $jarTarget = Join-Path $fkDst $_.Name\r\n");
        sb.append("                    if (-not (Test-Path -LiteralPath $jarTarget)) {\r\n");
        sb.append("                        Copy-Item -LiteralPath $_.FullName -Destination $jarTarget\r\n");
        sb.append("                        Write-UpdateLog ('已补齐 FK 主程序: ' + $_.Name)\r\n");
        sb.append("                    }\r\n");
        sb.append("                }\r\n");
        sb.append("            }\r\n");
        sb.append("            foreach ($sub in @('data\\rules', 'data\\themes')) {\r\n");
        sb.append("                $from = Join-Path $fkSrc $sub\r\n");
        sb.append("                if (Test-Path -LiteralPath $from) {\r\n");
        sb.append("                    $to = Join-Path $fkDst $sub\r\n");
        sb.append("                    robocopy $from $to /E /XC /XN /XO /R:20 /W:1 /NFL /NDL /NJH /NJS /NP | Out-Null\r\n");
        sb.append("                    if ($LASTEXITCODE -ge 8) { Write-UpdateLog ('robocopy ' + $sub + ' 失败，退出码 ' + $LASTEXITCODE) }\r\n");
        sb.append("                }\r\n");
        sb.append("            }\r\n");
        sb.append("        } else {\r\n");
        sb.append("            Write-UpdateLog '更新包不含 fk/，跳过本地组件补齐'\r\n");
        sb.append("        }\r\n");
        sb.append("    } catch {\r\n");
        sb.append("        Write-UpdateLog ('补齐本地组件失败（不影响程序更新）: ' + $_.Exception.Message)\r\n");
        sb.append("    }\r\n");
        sb.append("    Write-UpdateLog '更新完成，正在启动新版本…'\r\n");
        sb.append("    $exe = Join-Path $dst 'fkl-hub.exe'\r\n");
        if (!args.isEmpty()) {
            sb.append("    $argList = ").append(psQuote(args)).append("\r\n");
            sb.append("    Start-Process -FilePath $exe -WorkingDirectory $dst -ArgumentList $argList\r\n");
        } else {
            sb.append("    Start-Process -FilePath $exe -WorkingDirectory $dst\r\n");
        }
        sb.append("} catch {\r\n");
        sb.append("    Write-UpdateLog ('更新失败: ' + $_.Exception.Message)\r\n");
        sb.append("} finally {\r\n");
        sb.append("    try { Remove-Item -LiteralPath $src -Recurse -Force -ErrorAction SilentlyContinue } catch { }\r\n");
        sb.append("}\r\n");
        return sb.toString();
    }

    static String buildLinuxScript(Prepared prepared, long oldPid, List<String> restartArgs, Path logFile) {
        StringBuilder sb = new StringBuilder();
        sb.append("#!/bin/sh\n");
        sb.append("SRC=").append(shQuote(prepared.packageRoot().toAbsolutePath().toString())).append("\n");
        sb.append("DST=").append(shQuote(prepared.installDir().toAbsolutePath().toString())).append("\n");
        sb.append("LOG=").append(shQuote(logFile.toAbsolutePath().toString())).append("\n");
        sb.append("PID=").append(oldPid).append("\n");
        sb.append("log() {\n");
        sb.append("    printf '%s %s\\n' \"$(date '+%Y-%m-%d %H:%M:%S')\" \"$1\" >> \"$LOG\" 2>/dev/null || true\n");
        sb.append("}\n");
        sb.append("log \"等待旧进程退出（PID $PID）…\"\n");
        sb.append("if [ \"$PID\" -gt 0 ]; then\n");
        sb.append("    i=0\n");
        sb.append("    while kill -0 \"$PID\" 2>/dev/null && [ \"$i\" -lt 120 ]; do\n");
        sb.append("        sleep 1\n");
        sb.append("        i=$((i+1))\n");
        sb.append("    done\n");
        sb.append("fi\n");
        sb.append("log \"复制程序目录…\"\n");
        sb.append("rm -rf \"$DST/bin\" \"$DST/lib\"\n");
        sb.append("cp -a \"$SRC/bin\" \"$DST/bin\" || { log \"复制 bin 失败\"; exit 1; }\n");
        sb.append("cp -a \"$SRC/lib\" \"$DST/lib\" || { log \"复制 lib 失败\"; exit 1; }\n");
        sb.append("chmod +x \"$DST/bin/fkl-hub\" 2>/dev/null || true\n");
        sb.append("if [ -d \"$SRC/fk\" ]; then\n");
        sb.append("    log \"补齐本地组件（仅补缺，不覆盖已有文件）…\"\n");
        sb.append("    mkdir -p \"$DST/fk\" 2>/dev/null || true\n");
        sb.append("    for d in data/rules data/themes data/database data/input data/rom-db/metadat data/rom-db/rdb data/work logs; do\n");
        sb.append("        mkdir -p \"$DST/fk/$d\" 2>/dev/null || true\n");
        sb.append("    done\n");
        sb.append("    if ! ls \"$DST/fk\"/webGamelistOper-*.jar >/dev/null 2>&1; then\n");
        sb.append("        for j in \"$SRC/fk\"/webGamelistOper-*.jar; do\n");
        sb.append("            [ -f \"$j\" ] || continue\n");
        sb.append("            b=$(basename \"$j\")\n");
        sb.append("            if [ ! -e \"$DST/fk/$b\" ]; then\n");
        sb.append("                cp -a \"$j\" \"$DST/fk/$b\" 2>/dev/null || true\n");
        sb.append("                log \"已补齐 FK 主程序: $b\"\n");
        sb.append("            fi\n");
        sb.append("        done\n");
        sb.append("    fi\n");
        sb.append("    for sub in data/rules data/themes; do\n");
        sb.append("        if [ -d \"$SRC/fk/$sub\" ]; then\n");
        sb.append("            mkdir -p \"$DST/fk/$sub\" 2>/dev/null || true\n");
        sb.append("            cp -rn \"$SRC/fk/$sub/.\" \"$DST/fk/$sub/\" 2>/dev/null || true\n");
        sb.append("        fi\n");
        sb.append("    done\n");
        sb.append("else\n");
        sb.append("    log \"更新包不含 fk/，跳过本地组件补齐\"\n");
        sb.append("fi\n");
        sb.append("log \"更新完成，正在启动新版本…\"\n");
        sb.append("nohup \"$DST/bin/fkl-hub\"");
        if (restartArgs != null) {
            for (String arg : restartArgs) {
                if (arg == null || arg.isEmpty()) {
                    continue;
                }
                sb.append(' ').append(shQuote(arg));
            }
        }
        sb.append(" < /dev/null >> \"$LOG\" 2>&1 &\n");
        sb.append("rm -rf \"$SRC\"\n");
        return sb.toString();
    }

    /** PowerShell 单引号字符串字面量（内部单引号双写） */
    static String psQuote(String s) {
        return "'" + (s == null ? "" : s.replace("'", "''")) + "'";
    }

    /** POSIX shell 单引号字符串字面量（内部单引号写为 '\''） */
    static String shQuote(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    /** 把参数列表拼成 Windows 命令行片段：含空格/制表符/引号的参数加双引号并把 " 转义为 \" */
    static String windowsArgumentLine(List<String> args) {
        StringBuilder sb = new StringBuilder();
        if (args == null) {
            return "";
        }
        for (String arg : args) {
            if (arg == null || arg.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            if (arg.indexOf(' ') >= 0 || arg.indexOf('\t') >= 0 || arg.indexOf('"') >= 0) {
                sb.append('"').append(arg.replace("\"", "\\\"")).append('"');
            } else {
                sb.append(arg);
            }
        }
        return sb.toString();
    }

    /**
     * 以独立进程启动替换脚本（Windows 用 powershell.exe -WindowStyle Hidden，Linux 用 /bin/sh）。
     */
    public static Process launchScript(Path script, Path updateDir) throws IOException {
        List<String> cmd = new ArrayList<>();
        if (isWindows()) {
            cmd.add("powershell.exe");
            cmd.add("-NoProfile");
            cmd.add("-ExecutionPolicy");
            cmd.add("Bypass");
            cmd.add("-WindowStyle");
            cmd.add("Hidden");
            cmd.add("-File");
            cmd.add(script.toAbsolutePath().toString());
        } else {
            cmd.add("/bin/sh");
            cmd.add(script.toAbsolutePath().toString());
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(updateDir.toFile());
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(updateDir.resolve("helper.out.log").toFile()));
        pb.redirectError(ProcessBuilder.Redirect.appendTo(updateDir.resolve("helper.err.log").toFile()));
        Process p = pb.start();
        try {
            p.getOutputStream().close();
        } catch (IOException ignored) {
        }
        Log.info("已启动更新替换脚本: " + script);
        return p;
    }

    /** 自更新重启后需要自动恢复 FK 的标记文件 */
    public static Path restartFkFlag(Path home) {
        return home.resolve("update").resolve("restart-fk.flag");
    }

    public static void markRestartFk(Path home) throws IOException {
        Path flag = restartFkFlag(home);
        if (flag.getParent() != null) {
            Files.createDirectories(flag.getParent());
        }
        Files.writeString(flag, String.valueOf(System.currentTimeMillis()), StandardCharsets.UTF_8);
    }

    /** 消费（删除）标记文件；存在过返回 true */
    public static boolean consumeRestartFkFlag(Path home) {
        Path flag = restartFkFlag(home);
        try {
            return Files.deleteIfExists(flag);
        } catch (IOException e) {
            return Files.exists(flag);
        }
    }

    private static List<Path> listDirs(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isDirectory).sorted().toList();
        }
    }

    private static void cleanupOldStaging(Path updateDir) {
        try (Stream<Path> s = Files.list(updateDir)) {
            for (Path p : s.toList()) {
                String name = p.getFileName().toString();
                if (Files.isDirectory(p) && (name.startsWith("staging-") || name.startsWith("repair-"))) {
                    deleteRecursivelyQuietly(p);
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void deleteRecursivelyQuietly(Path dir) {
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}

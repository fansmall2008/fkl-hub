package com.gamelist.guardian.update;

import com.gamelist.guardian.Log;
import com.gamelist.guardian.core.FkState;
import com.gamelist.guardian.core.FkStatus;
import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.core.GuardianPaths;
import com.gamelist.guardian.core.ProcessManager;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * FK 内核（webGamelistOper-*.jar）安装器：
 * 解包安装资产（.jar 或 .zip；.zip 内的 data/rules、data/themes 只补缺合并）→ 停止 FK →
 * 备份旧 JAR 并替换 → 更新 fkJar 配置 → 重启并等待探活；
 * 新版本启动失败时自动回滚到旧版本并重新启动。
 * 未安装／找不到 FK 目录时自动落到配置目录或 &lt;appBase&gt;/fk（未安装可直接安装）。
 */
public final class FkInstaller {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final String FK_JAR_PATTERN = "(?i)^webgamelistoper-.+\\.jar$";

    @FunctionalInterface
    public interface StatusListener {
        void status(String message);
    }

    public record Result(boolean success, boolean restarted, String message, Path backupFile) {
    }

    record SwapInfo(Path currentJar, Path newJar, Path backup, boolean samePath) {
    }

    private FkInstaller() {
    }

    /**
     * 安装新版本 FK 内核。
     *
     * @param downloadedFile 下载的安装资产（.jar 或包含 webGamelistOper-*.jar 的 .zip）
     */
    public static Result install(ProcessManager manager, GuardianConfig config, Path home,
                                 Path downloadedFile, StatusListener listener) {
        StatusListener status = listener == null ? m -> { } : listener;
        Path workDir = null;
        try {
            status.status("正在解压安装包…");
            workDir = home.resolve("update").resolve("work")
                    .resolve("fk-" + LocalDateTime.now().format(TS));
            Files.createDirectories(workDir);
            Path newJar = extractJarFromArchive(downloadedFile, workDir);
            if (newJar == null) {
                return new Result(false, false, "安装包中未找到 webGamelistOper-*.jar", null);
            }
            if (!isValidJar(newJar)) {
                return new Result(false, false, "安装包中的 JAR 文件无效或已损坏", null);
            }
            Path bundleDir = extractDataBundle(downloadedFile, workDir) ? workDir : null;

            Path fkDir = manager.resolveFkDir();
            if (fkDir == null) {
                // 未安装/未指定 FK 目录：回退到配置目录、<appBase>/fk 或 <home>/fk，实现未安装可直接安装
                fkDir = resolveInstallDir(config, home);
            }
            if (fkDir == null) {
                return new Result(false, false, "未找到 FK 主程序目录，也无法创建默认 FK 目录", null);
            }
            Path existingJar = manager.resolveFkJar(fkDir);
            boolean freshInstall = existingJar == null;
            Path currentJar = freshInstall
                    ? fkDir.resolve(newJar.getFileName().toString()).toAbsolutePath().normalize()
                    : existingJar;

            FkStatus st = manager.status();
            if (st.state == FkState.STARTING || st.state == FkState.STOPPING) {
                return new Result(false, false, "FK 正在启动或停止中，请稍后再试", null);
            }
            status.status("正在停止 FK…");
            boolean wasActive = manager.stopForUpgrade();

            Path backupDir = home.resolve("backups").resolve("fk");
            String oldConfiguredJar = config.getFkJar();
            String oldConfiguredDir = config.getFkDir();
            SwapInfo swap;
            try {
                status.status("正在替换 FK 程序…");
                swap = swapJar(currentJar, newJar, backupDir);
                String nextJar = nextConfiguredJar(oldConfiguredJar, fkDir, home, currentJar, swap.newJar());
                if (configuredJarStale(oldConfiguredJar, fkDir, home)) {
                    // 配置指向已失效的 JAR 路径：顺手修正为新安装的 JAR
                    nextJar = formatConfiguredJar(isAbsolutePath(oldConfiguredJar), fkDir, home, swap.newJar());
                }
                config.setFkJar(nextJar);
                if (!isExistingDir(oldConfiguredDir)) {
                    // 配置的 FK 目录已失效或不存在：修正为实际安装目录
                    config.setFkDir(fkDir.toAbsolutePath().normalize().toString());
                }
                try {
                    config.save(home.resolve("guardian.properties"));
                } catch (IOException e) {
                    Log.warn("保存 guardian.properties 失败: " + e.getMessage());
                }
                Log.info("FK 内核已替换: " + currentJar + " -> " + swap.newJar()
                        + (swap.backup() != null ? "（旧版本备份: " + swap.backup() + "）" : ""));
            } catch (IOException e) {
                Log.error("替换 FK 内核失败", e);
                if (wasActive) {
                    manager.requestStart();
                }
                return new Result(false, wasActive, "替换 FK 内核失败：" + e.getMessage(), null);
            }
            int dataCopied = 0;
            try {
                // 创建数据目录骨架并只补缺合并安装包内的 data/rules、data/themes（不覆盖已有文件）
                dataCopied = applyLocalData(fkDir, bundleDir);
            } catch (IOException e) {
                Log.warn("补齐 FK 本地数据失败: " + e.getMessage());
            }

            String backupHint = swap.backup() != null ? "\n旧版本已备份到：" + swap.backup() : "";
            String dataHint = dataCopied > 0 ? "\n已补齐本地规则/主题 " + dataCopied + " 个文件" : "";
            String verb = freshInstall ? "已安装" : "已更新";
            if (!wasActive) {
                return new Result(true, false,
                        "FK 内核" + verb + "为 " + swap.newJar().getFileName() + "，下次启动 FK 时生效"
                                + dataHint + backupHint,
                        swap.backup());
            }

            status.status("正在重启 FK 并等待就绪…");
            manager.requestStart();
            String failure = awaitStart(manager, Math.max(30, config.getHealthTimeoutSeconds()) + 20);
            if (failure == null) {
                return new Result(true, true,
                        "FK 内核" + verb + "并重启成功（" + swap.newJar().getFileName() + "）"
                                + dataHint + backupHint,
                        swap.backup());
            }

            status.status("新版本启动失败，正在回滚…");
            Log.warn("新版本 FK 启动失败（" + failure + "），开始回滚到旧版本");
            manager.stopForUpgrade();
            try {
                rollback(swap);
                config.setFkJar(oldConfiguredJar);
                config.setFkDir(oldConfiguredDir);
                try {
                    config.save(home.resolve("guardian.properties"));
                } catch (IOException ignored) {
                }
                manager.requestStart();
            } catch (IOException e) {
                Log.error("回滚 FK 内核失败", e);
                return new Result(false, false,
                        "新版本启动失败（" + failure + "），且回滚失败：" + e.getMessage(), swap.backup());
            }
            return new Result(false, true,
                    "新版本启动失败（" + failure + "），已回滚到旧版本并重新启动。\n备份文件：" + swap.backup(),
                    swap.backup());
        } catch (IOException e) {
            Log.error("安装 FK 内核失败", e);
            return new Result(false, false, "安装 FK 内核失败：" + e.getMessage(), null);
        } finally {
            if (workDir != null) {
                deleteRecursivelyQuietly(workDir);
            }
        }
    }

    /** 轮询等待 FK 启动并探活成功；成功返回 null，失败返回原因 */
    private static String awaitStart(ProcessManager manager, int timeoutSeconds) {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            FkStatus s = manager.status();
            if (s.state == FkState.RUNNING && s.healthy) {
                return null;
            }
            if (s.state == FkState.ERROR) {
                return s.message == null || s.message.isBlank() ? "FK 启动失败" : s.message;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "等待启动被中断";
            }
        }
        FkStatus s = manager.status();
        return "等待 FK 启动超时（当前状态：" + s.state.getLabel() + "）";
    }

    /**
     * 从安装资产中解出 webGamelistOper-*.jar：.jar 直接复制；.zip 取路径最浅的匹配条目。
     * 找不到返回 null。
     */
    static Path extractJarFromArchive(Path archive, Path workDir) throws IOException {
        String archiveName = archive.getFileName().toString().toLowerCase(Locale.ROOT);
        if (archiveName.endsWith(".jar")) {
            Path target = workDir.resolve(archive.getFileName().toString());
            Files.copy(archive, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        }
        if (!archiveName.endsWith(".zip")) {
            return null;
        }
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            ZipEntry best = null;
            int bestDepth = Integer.MAX_VALUE;
            String bestBase = null;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                String base = name.substring(name.lastIndexOf('/') + 1);
                if (!base.toLowerCase(Locale.ROOT).matches(FK_JAR_PATTERN)) {
                    continue;
                }
                int depth = name.length() - name.replace("/", "").length();
                if (depth < bestDepth) {
                    bestDepth = depth;
                    best = entry;
                    bestBase = base;
                }
            }
            if (best == null || bestBase == null) {
                return null;
            }
            Path target = workDir.resolve(bestBase);
            try (InputStream in = zip.getInputStream(best)) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return target;
        }
    }

    /**
     * 从 .zip 安装资产中只提取本地数据（data/rules、data/themes）到 bundleDir/data/...：
     * 支持条目位于 zip 根目录（data/rules/...）或任意子目录（xxx/data/rules/...），忽略其它文件。
     * 非 .zip 或未包含任何数据文件时返回 false。
     */
    static boolean extractDataBundle(Path archive, Path bundleDir) throws IOException {
        String archiveName = archive.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!archiveName.endsWith(".zip")) {
            return false;
        }
        Path root = bundleDir.toAbsolutePath().normalize();
        boolean extracted = false;
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                String lower = name.toLowerCase(Locale.ROOT);
                String rel;
                if (lower.startsWith("data/")) {
                    rel = name;
                } else {
                    int idx = lower.indexOf("/data/");
                    if (idx < 0) {
                        continue;
                    }
                    rel = name.substring(idx + 1);
                }
                String relLower = rel.toLowerCase(Locale.ROOT);
                if (!relLower.startsWith("data/rules/") && !relLower.startsWith("data/themes/")) {
                    continue;
                }
                Path out = root.resolve(rel).normalize();
                if (!out.startsWith(root)) {
                    throw new IOException("安装包包含非法路径: " + entry.getName());
                }
                if (out.getParent() != null) {
                    Files.createDirectories(out.getParent());
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                }
                extracted = true;
            }
        }
        return extracted;
    }

    /** 创建 FK 目录骨架，并把 bundleDir（data/rules、data/themes）只补缺合并到 fkDir，返回复制文件数 */
    static int applyLocalData(Path fkDir, Path bundleDir) throws IOException {
        return FkLayout.mergeDataOnlyMissing(
                bundleDir == null ? null : bundleDir.resolve("data"), fkDir);
    }

    /**
     * 解析 FK 安装目标目录（未安装场景）：配置的有效 fk.dir → &lt;appBase&gt;/fk（自动创建）→ &lt;home&gt;/fk。
     * 全部不可用时返回 null。
     */
    static Path resolveInstallDir(GuardianConfig config, Path home) {
        String configured = config == null ? null : config.getFkDir();
        if (configured != null && !configured.isBlank()) {
            try {
                Path p = Paths.get(configured.trim()).toAbsolutePath().normalize();
                if (Files.isDirectory(p)) {
                    return p;
                }
            } catch (Exception ignored) {
            }
        }
        Path fk = GuardianPaths.appBase().toAbsolutePath().normalize().resolve("fk");
        try {
            Files.createDirectories(fk);
            return fk;
        } catch (Exception e) {
            Log.warn("无法创建默认 FK 目录 " + fk + "：" + e.getMessage());
        }
        if (home != null) {
            Path fallback = home.toAbsolutePath().normalize().resolve("fk");
            try {
                Files.createDirectories(fallback);
                return fallback;
            } catch (Exception e) {
                Log.warn("无法创建备用 FK 目录 " + fallback + "：" + e.getMessage());
            }
        }
        return null;
    }

    /** 配置的 fkJar 是否失效（非空但指向不存在的文件；空白视为未配置，返回 false） */
    static boolean configuredJarStale(String configured, Path fkDir, Path home) {
        if (configured == null || configured.isBlank()) {
            return false;
        }
        try {
            Path raw = Paths.get(configured.trim());
            if (raw.isAbsolute()) {
                return !Files.isRegularFile(raw);
            }
            if (fkDir != null && Files.isRegularFile(fkDir.resolve(raw))) {
                return false;
            }
            return home == null || !Files.isRegularFile(home.resolve(raw));
        } catch (Exception e) {
            return true;
        }
    }

    /** 配置的目录是否有效（空白视为未配置的有效状态；非空时要求目录存在） */
    static boolean isExistingDir(String configured) {
        if (configured == null || configured.isBlank()) {
            return true;
        }
        try {
            return Files.isDirectory(Paths.get(configured.trim()));
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isAbsolutePath(String configured) {
        if (configured == null || configured.isBlank()) {
            return true;
        }
        try {
            return Paths.get(configured.trim()).isAbsolute();
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * 把 newJar 格式化为配置值：绝对配置返回绝对路径；相对配置在位于 fkDir 或 home 内时保持相对路径。
     */
    static String formatConfiguredJar(boolean absolute, Path fkDir, Path home, Path newJar) {
        Path absNew = newJar.toAbsolutePath().normalize();
        if (absolute) {
            return absNew.toString();
        }
        if (fkDir != null) {
            Path absFk = fkDir.toAbsolutePath().normalize();
            if (absNew.startsWith(absFk)) {
                return absFk.relativize(absNew).toString().replace('\\', '/');
            }
        }
        if (home != null) {
            Path absHome = home.toAbsolutePath().normalize();
            if (absNew.startsWith(absHome)) {
                return absHome.relativize(absNew).toString().replace('\\', '/');
            }
        }
        return absNew.toString();
    }

    /**
     * 修复 guardian.properties 中已失效的 FK 路径配置（调用方负责保存配置文件）：
     * fk.dir 非空但目录不存在 → 改为 fkDir 绝对路径；
     * fkJar 非空但 JAR 不存在 → 改为 fkDir 中找到的 FK JAR（保持绝对/相对风格），找不到则清空。
     * 返回是否有变更。
     */
    public static boolean repairStaleConfig(GuardianConfig config, Path home, Path fkDir) {
        if (config == null) {
            return false;
        }
        boolean changed = false;
        if (!isExistingDir(config.getFkDir()) && fkDir != null) {
            config.setFkDir(fkDir.toAbsolutePath().normalize().toString());
            changed = true;
        }
        String oldJar = config.getFkJar();
        if (configuredJarStale(oldJar, fkDir, home)) {
            Path jar = FkLayout.findJar(fkDir);
            if (jar != null) {
                config.setFkJar(formatConfiguredJar(isAbsolutePath(oldJar), fkDir, home, jar));
            } else {
                config.setFkJar("");
            }
            changed = true;
        }
        return changed;
    }

    static boolean isValidJar(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.getEntry("META-INF/MANIFEST.MF") != null;
        } catch (IOException e) {
            return false;
        }
    }

    /** 备份旧 JAR 并放入新 JAR（同名原子替换，不同名则替换并删除旧文件） */
    static SwapInfo swapJar(Path currentJar, Path newJar, Path backupDir) throws IOException {
        Path targetDir = currentJar.getParent();
        if (targetDir != null) {
            Files.createDirectories(targetDir);
        }
        Files.createDirectories(backupDir);
        Path backup = null;
        if (Files.isRegularFile(currentJar)) {
            backup = backupDir.resolve(currentJar.getFileName().toString()
                    + "." + LocalDateTime.now().format(TS) + ".bak");
            Files.copy(currentJar, backup, StandardCopyOption.REPLACE_EXISTING);
        }
        boolean samePath = currentJar.getFileName().toString().equals(newJar.getFileName().toString());
        Path target = samePath ? currentJar : currentJar.resolveSibling(newJar.getFileName().toString());
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".new");
        Files.copy(newJar, tmp, StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
        if (!samePath) {
            Files.deleteIfExists(currentJar);
            return new SwapInfo(currentJar, target, backup, false);
        }
        return new SwapInfo(currentJar, target, backup, true);
    }

    /** 回滚：删除新文件、把备份复制回原路径 */
    static void rollback(SwapInfo swap) throws IOException {
        if (!swap.samePath()) {
            Files.deleteIfExists(swap.newJar());
        }
        if (swap.backup() != null && Files.isRegularFile(swap.backup())) {
            Path parent = swap.currentJar().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.copy(swap.backup(), swap.currentJar(), StandardCopyOption.REPLACE_EXISTING);
        } else if (swap.samePath()) {
            Files.deleteIfExists(swap.currentJar());
        }
    }

    /**
     * 计算更新后应写入 guardian.properties 的 fkJar 值：
     * blank 保持不变；若原值指向旧 JAR（绝对路径相等 / 相对路径解析后相等 / 文件名相同），
     * 则改为新 JAR 的绝对路径或相对路径；无关值保持不变。
     */
    static String nextConfiguredJar(String configured, Path fkDir, Path home, Path oldJar, Path newJar) {
        if (configured == null) {
            return null;
        }
        if (configured.isBlank()) {
            return configured;
        }
        String raw = configured.trim();
        Path absOld = oldJar.toAbsolutePath().normalize();
        Path absNew = newJar.toAbsolutePath().normalize();
        if (absOld.equals(absNew)) {
            return configured;
        }
        Path cfg;
        try {
            cfg = Paths.get(raw);
        } catch (Exception e) {
            return configured;
        }
        boolean pointsToOld;
        if (cfg.isAbsolute()) {
            pointsToOld = cfg.normalize().equals(absOld);
        } else {
            pointsToOld = false;
            if (fkDir != null && fkDir.toAbsolutePath().normalize().resolve(raw).normalize().equals(absOld)) {
                pointsToOld = true;
            }
            if (!pointsToOld && home != null
                    && home.toAbsolutePath().normalize().resolve(raw).normalize().equals(absOld)) {
                pointsToOld = true;
            }
            if (!pointsToOld && cfg.getFileName() != null
                    && cfg.getFileName().toString().equalsIgnoreCase(absOld.getFileName().toString())) {
                pointsToOld = true;
            }
        }
        if (!pointsToOld) {
            return configured;
        }
        return formatConfiguredJar(cfg.isAbsolute(), fkDir, home, newJar);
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

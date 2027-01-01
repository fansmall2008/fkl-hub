package com.gamelist.guardian.update;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * FK 本地目录布局工具（hub 自更新脚本 / FK 安装器 / 补齐本地组件共用）：
 * 只补缺合并——目标已存在的文件一律不覆盖，绝不触碰 data/database 等用户数据。
 */
final class FkLayout {

    /** FK 运行所需的最小目录骨架（相对 fk 根目录） */
    static final List<String> SKELETON_DIRS = List.of(
            "data/database",
            "data/input",
            "data/rom-db/metadat",
            "data/rom-db/rdb",
            "data/work",
            "logs");

    private static final String[] JAR_DIRS = {"", "target", "app"};

    private FkLayout() {
    }

    /** 创建 FK 运行所需的最小目录骨架（已存在则跳过） */
    static void ensureSkeleton(Path fkDir) throws IOException {
        if (fkDir == null) {
            return;
        }
        Files.createDirectories(fkDir);
        for (String rel : SKELETON_DIRS) {
            Files.createDirectories(fkDir.resolve(rel));
        }
    }

    /** 在 fkDir 及其 target、app 子目录中查找最新的 webGamelistOper-*.jar；找不到返回 null */
    static Path findJar(Path fkDir) {
        if (fkDir == null) {
            return null;
        }
        Path best = null;
        long bestTime = Long.MIN_VALUE;
        for (String sub : JAR_DIRS) {
            Path d = sub.isEmpty() ? fkDir : fkDir.resolve(sub);
            if (!Files.isDirectory(d)) {
                continue;
            }
            try (Stream<Path> s = Files.list(d)) {
                for (Path p : s.toList()) {
                    if (!isFkJarFile(p)) {
                        continue;
                    }
                    long modified = Files.getLastModifiedTime(p).toMillis();
                    if (modified > bestTime) {
                        bestTime = modified;
                        best = p;
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return best;
    }

    /** 目标 fkDir 是否已存在 webGamelistOper-*.jar */
    static boolean hasJar(Path fkDir) {
        return findJar(fkDir) != null;
    }

    static boolean isFkJarFile(Path p) {
        if (p == null || !Files.isRegularFile(p)) {
            return false;
        }
        Path name = p.getFileName();
        if (name == null) {
            return false;
        }
        String n = name.toString().toLowerCase(Locale.ROOT);
        return n.startsWith("webgamelistoper-") && n.endsWith(".jar");
    }

    /**
     * 从 sourceFk（完整 fk/ 目录：可选 FK jar + data/rules + data/themes）只补缺合并到 targetFk，
     * 返回复制的文件数。目标已有 jar 时不复制 jar；已有规则/主题文件不覆盖。
     */
    static int mergeFkOnlyMissing(Path sourceFk, Path targetFk) throws IOException {
        if (sourceFk == null || !Files.isDirectory(sourceFk)) {
            throw new IOException("更新包中不含 fk/ 目录");
        }
        if (targetFk == null) {
            throw new IOException("未指定 FK 目标目录");
        }
        int copied = mergeDataOnlyMissing(sourceFk.resolve("data"), targetFk);
        if (!hasJar(targetFk)) {
            try (Stream<Path> s = Files.list(sourceFk)) {
                for (Path jar : s.filter(FkLayout::isFkJarFile).toList()) {
                    Path dest = targetFk.resolve(jar.getFileName().toString());
                    if (!Files.exists(dest)) {
                        Files.copy(jar, dest);
                        copied++;
                    }
                }
            }
        }
        return copied;
    }

    /** 只补缺合并 data/rules、data/themes（目标不存在的文件才复制）并创建骨架目录，返回复制文件数 */
    static int mergeDataOnlyMissing(Path sourceData, Path targetFk) throws IOException {
        ensureSkeleton(targetFk);
        int copied = 0;
        if (sourceData != null && Files.isDirectory(sourceData)) {
            copied += copyTreeOnlyMissing(sourceData.resolve("rules"), targetFk.resolve("data").resolve("rules"));
            copied += copyTreeOnlyMissing(sourceData.resolve("themes"), targetFk.resolve("data").resolve("themes"));
        }
        return copied;
    }

    /** 递归复制目录树：只复制目标不存在的文件（不覆盖已有文件），返回复制文件数 */
    static int copyTreeOnlyMissing(Path srcDir, Path dstDir) throws IOException {
        if (srcDir == null || dstDir == null || !Files.isDirectory(srcDir)) {
            return 0;
        }
        Path srcRoot = srcDir.toAbsolutePath().normalize();
        Path dstRoot = dstDir.toAbsolutePath().normalize();
        int copied = 0;
        try (Stream<Path> s = Files.walk(srcRoot)) {
            List<Path> files = s.filter(Files::isRegularFile).toList();
            for (Path file : files) {
                Path rel = srcRoot.relativize(file);
                Path target = dstRoot.resolve(rel).normalize();
                if (!target.startsWith(dstRoot) || Files.exists(target)) {
                    continue;
                }
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Files.copy(file, target);
                copied++;
            }
        }
        return copied;
    }
}

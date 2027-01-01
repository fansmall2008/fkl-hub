package com.fkl.hub.agent.launch;

import com.fkl.hub.agent.config.HubPaths;
import com.fkl.sdk.FkClient;
import com.fkl.sdk.exception.FkApiException;
import com.fkl.sdk.exception.FkDownloadException;
import com.fkl.sdk.exception.FkTransportException;
import com.fkl.sdk.model.DownloadResult;
import com.fkl.sdk.model.GameDetail;
import com.fkl.sdk.model.GameFileEntry;
import com.fkl.sdk.model.GameFileManifest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Downloads and caches the run files of a game under
 * {@code cache/roms/p<platformId>/<gameId>/}.
 *
 * <p>Original file names are preserved because RetroArch per-game overrides and core heuristics
 * depend on the file name. Multi-disc games additionally get an {@code .m3u} playlist listing the
 * cached files in manifest order.</p>
 */
public final class GameCache {

    /**
     * One prepared game.
     *
     * @param romFile    file passed to RetroArch: the main file or the generated {@code .m3u}
     * @param files      all cached run files in manifest order
     * @param allSkipped true when every file was already up to date and no download happened
     */
    public record CachedGame(
            long gameId,
            String name,
            Long platformId,
            String systemKey,
            boolean multiFile,
            String version,
            Path romFile,
            List<Path> files,
            boolean allSkipped) {

        public CachedGame {
            files = List.copyOf(files == null ? List.of() : files);
        }
    }

    private final HubPaths paths;

    public GameCache(HubPaths paths) {
        this.paths = Objects.requireNonNull(paths, "paths");
    }

    /**
     * Fetch the manifest of {@code detail} (for the given version, blank = default format) and
     * download every missing file.
     */
    public CachedGame prepare(FkClient client, GameDetail detail, String version,
                              Consumer<String> progress) throws LaunchException {
        if (client == null || detail == null || detail.id() == null) {
            throw new LaunchException(LaunchException.LAUNCH_FAILED, "缺少游戏信息，无法准备运行文件");
        }
        Consumer<String> report = progress == null ? m -> {
        } : progress;
        long gameId = detail.id();
        String requested = version == null ? "" : version.trim();
        String displayName = firstNonBlank(detail.translatedName(), detail.name(), detail.gameId(),
                "游戏 " + gameId);
        GameFileManifest manifest;
        try {
            manifest = client.gameFiles(gameId, requested.isEmpty() ? null : requested);
        } catch (FkApiException | FkTransportException e) {
            throw new LaunchException(LaunchException.LAUNCH_FAILED,
                    "获取游戏文件清单失败：" + e.getMessage(), e);
        }
        List<GameFileEntry> entries = new ArrayList<>();
        if (manifest != null && manifest.files() != null) {
            for (GameFileEntry entry : manifest.files()) {
                if (entry != null) {
                    entries.add(entry);
                }
            }
        }
        if (entries.isEmpty()) {
            throw new LaunchException(LaunchException.LAUNCH_FAILED,
                    "游戏「" + displayName + "」没有可运行的文件");
        }
        Path gameDir = paths.romCacheDir()
                .resolve("p" + (detail.platformId() == null ? "0" : detail.platformId()))
                .resolve(String.valueOf(gameId))
                .toAbsolutePath().normalize();
        List<Path> targets = planTargets(gameDir, entries);
        List<Path> files = new ArrayList<>();
        boolean allSkipped = true;
        for (int i = 0; i < entries.size(); i++) {
            GameFileEntry entry = entries.get(i);
            Path target = targets.get(i);
            if (entry.fileId() == null || entry.fileId().isBlank()) {
                throw new LaunchException(LaunchException.LAUNCH_FAILED,
                        "游戏文件 " + target.getFileName() + " 缺少下载标识");
            }
            report.accept("下载 " + target.getFileName() + " …");
            try {
                DownloadResult result = client.downloadFile(entry, target);
                if (!result.skipped()) {
                    allSkipped = false;
                }
            } catch (FkApiException | FkDownloadException | FkTransportException e) {
                throw new LaunchException(LaunchException.LAUNCH_FAILED,
                        "下载游戏文件失败：" + target.getFileName() + "（" + e.getMessage() + "）", e);
            }
            files.add(target);
        }
        boolean multiFile = files.size() > 1;
        Path romFile;
        if (multiFile) {
            Path main = targets.get(mainIndex(entries));
            String base = stripExtension(main.getFileName().toString());
            Path m3u = gameDir.resolve(base + ".m3u");
            try {
                Files.createDirectories(gameDir);
                StringBuilder sb = new StringBuilder();
                for (Path file : files) {
                    String rel = gameDir.relativize(file).toString().replace('\\', '/');
                    sb.append(rel).append('\n');
                }
                Files.writeString(m3u, sb.toString(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new LaunchException(LaunchException.LAUNCH_FAILED,
                        "生成多盘播放列表失败：" + e.getMessage(), e);
            }
            romFile = m3u;
        } else {
            romFile = files.get(0);
        }
        String resolvedVersion = manifest.version() != null ? manifest.version() : requested;
        return new CachedGame(gameId, displayName, detail.platformId(), detail.systemKey(), multiFile,
                resolvedVersion, romFile, files, allSkipped);
    }

    private static List<Path> planTargets(Path gameDir, List<GameFileEntry> entries) throws LaunchException {
        List<String> names = new ArrayList<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < entries.size(); i++) {
            GameFileEntry entry = entries.get(i);
            String name = safeFileName(entry.fileName(), entry.relativePath(), i);
            names.add(name);
            counts.merge(name.toLowerCase(Locale.ROOT), 1, Integer::sum);
        }
        List<Path> targets = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            String name = names.get(i);
            Path target;
            if (counts.getOrDefault(name.toLowerCase(Locale.ROOT), 0) > 1) {
                String relDir = sanitizeRelativeDir(entries.get(i).relativePath());
                if (relDir.isEmpty()) {
                    relDir = "disc_" + (i + 1);
                }
                target = gameDir.resolve(relDir).resolve(name).normalize();
                if (!target.startsWith(gameDir)) {
                    target = gameDir.resolve("disc_" + (i + 1)).resolve(name).normalize();
                }
            } else {
                target = gameDir.resolve(name).normalize();
            }
            if (!target.startsWith(gameDir) || target.equals(gameDir)) {
                throw new LaunchException(LaunchException.LAUNCH_FAILED, "非法的游戏文件名：" + name);
            }
            Path candidate = target;
            int dup = 1;
            while (targets.contains(candidate)) {
                candidate = target.resolveSibling("dup_" + dup + "_" + target.getFileName());
                dup++;
            }
            targets.add(candidate);
        }
        return targets;
    }

    /** Keeps the original file name; only characters illegal on the host file system are replaced. */
    private static String safeFileName(String fileName, String relativePath, int index) {
        String raw = fileName == null ? "" : fileName.trim();
        if (raw.isEmpty() && relativePath != null) {
            String rel = relativePath.trim().replace('\\', '/');
            int slash = rel.lastIndexOf('/');
            raw = slash >= 0 ? rel.substring(slash + 1) : rel;
        }
        raw = raw.replace('\\', '/');
        int slash = raw.lastIndexOf('/');
        if (slash >= 0) {
            raw = raw.substring(slash + 1);
        }
        String cleaned = raw.replaceAll("[<>:\"|?*\\x00-\\x1f]", "_").trim();
        while (cleaned.endsWith(".")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "rom_" + (index + 1) + ".bin";
        }
        return cleaned;
    }

    /** Sanitized directory part of {@code relativePath} (without the file name), '/' separated. */
    private static String sanitizeRelativeDir(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return "";
        }
        String rel = relativePath.trim().replace('\\', '/');
        int slash = rel.lastIndexOf('/');
        if (slash <= 0) {
            return "";
        }
        StringBuilder dir = new StringBuilder();
        for (String segment : rel.substring(0, slash).split("/")) {
            String s = segment.trim();
            if (s.isEmpty() || ".".equals(s) || "..".equals(s)) {
                continue;
            }
            s = s.replaceAll("[<>:\"|?*\\x00-\\x1f]", "_");
            if (s.isEmpty()) {
                continue;
            }
            if (dir.length() > 0) {
                dir.append('/');
            }
            dir.append(s);
        }
        return dir.toString();
    }

    private static int mainIndex(List<GameFileEntry> entries) {
        for (int i = 0; i < entries.size(); i++) {
            String role = entries.get(i).role();
            if (role != null && "main".equalsIgnoreCase(role.trim())) {
                return i;
            }
        }
        return 0;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }
}

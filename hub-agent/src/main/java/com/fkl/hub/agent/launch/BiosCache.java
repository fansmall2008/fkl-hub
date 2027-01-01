package com.fkl.hub.agent.launch;

import com.fkl.hub.agent.config.HubPaths;
import com.fkl.sdk.FkClient;
import com.fkl.sdk.exception.FkApiException;
import com.fkl.sdk.exception.FkDownloadException;
import com.fkl.sdk.exception.FkTransportException;
import com.fkl.sdk.model.BiosEntry;
import com.fkl.sdk.model.PlatformBios;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Caches BIOS files distributed by FK under {@code cache/bios/<systemKey>/}, keeping the canonical
 * catalog file names. Files already cached with the expected size are not downloaded again.
 */
public final class BiosCache {

    private final HubPaths paths;

    public BiosCache(HubPaths paths) {
        this.paths = Objects.requireNonNull(paths, "paths");
    }

    public Path systemDir(String systemKey) {
        return paths.biosCacheDir().resolve(systemKey);
    }

    /**
     * Regular files currently cached for a system, keyed by lower-case file name (the BIOS
     * availability matching is case-insensitive). Partial downloads are ignored.
     */
    public Map<String, Path> listCached(String systemKey) {
        if (systemKey == null || systemKey.isBlank()) {
            return new LinkedHashMap<>();
        }
        return scanDir(systemDir(systemKey));
    }

    /** Top-level regular files of {@code dir} keyed by lower-case file name, sorted by name. */
    public static Map<String, Path> scanDir(Path dir) {
        Map<String, Path> result = new LinkedHashMap<>();
        if (dir == null || !Files.isDirectory(dir)) {
            return result;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .sorted()
                    .forEach(p -> {
                        String name = p.getFileName().toString();
                        String lower = name.toLowerCase(Locale.ROOT);
                        if (lower.endsWith(".part") || lower.endsWith(".part.meta")) {
                            return;
                        }
                        result.put(lower, p);
                    });
        } catch (IOException ignored) {
            // Unreadable directory: report nothing cached; callers fall back to other sources.
        }
        return result;
    }

    /**
     * Download every wanted BIOS file that FK reports as installed, unless an up-to-date copy is
     * already cached. Returns the refreshed cache index.
     */
    public Map<String, Path> ensureCached(FkClient client, String systemKey, PlatformBios bios,
                                          Collection<String> wantedFiles, Consumer<String> progress)
            throws LaunchException {
        Map<String, Path> cached = listCached(systemKey);
        if (client == null || bios == null || bios.entries() == null
                || wantedFiles == null || wantedFiles.isEmpty()) {
            return cached;
        }
        Map<String, String> wanted = new LinkedHashMap<>();
        for (String file : wantedFiles) {
            if (file != null && !file.isBlank()) {
                String trimmed = file.trim();
                wanted.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
            }
        }
        if (wanted.isEmpty()) {
            return cached;
        }
        Path dir = systemDir(systemKey);
        for (BiosEntry entry : bios.entries()) {
            if (entry == null || entry.file() == null || entry.file().isBlank()) {
                continue;
            }
            String lower = entry.file().trim().toLowerCase(Locale.ROOT);
            if (!wanted.containsKey(lower)) {
                continue;
            }
            if (!Boolean.TRUE.equals(entry.installed())) {
                continue;
            }
            if (entry.fileId() == null || entry.fileId().isBlank()) {
                continue;
            }
            Path target = dir.resolve(safeName(entry.file().trim()));
            try {
                if (Files.isRegularFile(target) && entry.sizeBytes() != null
                        && Files.size(target) == entry.sizeBytes()) {
                    cached.put(lower, target);
                    continue;
                }
                if (progress != null) {
                    progress.accept("下载 BIOS " + target.getFileName() + " …");
                }
                client.downloadFile(entry.fileId(), target, entry.sizeBytes(), null);
                cached.put(lower, target);
            } catch (FkApiException | FkDownloadException | FkTransportException | IOException e) {
                throw new LaunchException(LaunchException.LAUNCH_FAILED,
                        "下载 BIOS 失败：" + entry.file() + "（" + e.getMessage() + "）", e);
            }
        }
        return cached;
    }

    private static String safeName(String name) {
        String base = name.trim().replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        base = base.replaceAll("[<>:\"|?*\\x00-\\x1f]", "_").trim();
        if (base.isEmpty() || ".".equals(base) || "..".equals(base)) {
            return "bios_" + Integer.toHexString(name.hashCode());
        }
        return base;
    }
}

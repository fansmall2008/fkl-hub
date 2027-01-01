package com.fkl.hub.agent.retro;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Scans RetroArch's libretro {@code *.info} files and pairs each entry with its core library
 * and the FK system keys it can run.
 */
public final class CoreScanner {

    private CoreScanner() {
    }

    /** Core library suffix for the current platform. */
    public static String binarySuffix() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return ".dll";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return ".dylib";
        }
        return ".so";
    }

    public static List<CoreInfo> scan(Path coresDir, Path infoDir, SystemCatalog catalog) {
        return scan(coresDir, infoDir, catalog, binarySuffix());
    }

    static List<CoreInfo> scan(Path coresDir, Path infoDir, SystemCatalog catalog, String suffix) {
        if (infoDir == null || !Files.isDirectory(infoDir)) {
            return Collections.emptyList();
        }
        List<Path> infoFiles = new ArrayList<>();
        try (Stream<Path> stream = Files.list(infoDir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".info"))
                    .forEach(infoFiles::add);
        } catch (IOException e) {
            return Collections.emptyList();
        }
        List<CoreInfo> cores = new ArrayList<>();
        for (Path infoFile : infoFiles) {
            CoreInfo info = parseInfo(infoFile, coresDir, suffix, catalog);
            if (info != null) {
                cores.add(info);
            }
        }
        cores.sort(Comparator
                .comparing((CoreInfo c) -> c.displayName() == null || c.displayName().isBlank()
                        ? c.coreId() : c.displayName(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(CoreInfo::coreId, String.CASE_INSENSITIVE_ORDER));
        return cores;
    }

    private static CoreInfo parseInfo(Path infoFile, Path coresDir, String suffix, SystemCatalog catalog) {
        Map<String, String> kv;
        try {
            kv = ConfigFileParser.parseFile(infoFile);
        } catch (IOException e) {
            return null;
        }
        String fileName = infoFile.getFileName().toString();
        String baseName = fileName.substring(0, fileName.length() - ".info".length());
        String libraryName = kv.getOrDefault("library_name", "").trim();
        String coreId;
        if (!libraryName.isBlank()) {
            coreId = SystemCatalog.normalizeCoreId(libraryName);
        } else if (!baseName.isBlank()) {
            coreId = SystemCatalog.normalizeCoreId(baseName);
        } else {
            return null;
        }
        String displayName = kv.getOrDefault("display_name", "").trim();
        String coreName = kv.getOrDefault("corename", "").trim();
        String systemName = kv.getOrDefault("systemname", "").trim();
        String systemId = kv.getOrDefault("systemid", "").trim();
        List<String> extensions = splitExtensions(kv.getOrDefault("supported_extensions", ""));
        boolean needFullpath = "true".equalsIgnoreCase(kv.getOrDefault("need_fullpath", "").trim());
        boolean blockExtract = "true".equalsIgnoreCase(kv.getOrDefault("block_extract", "").trim());
        Path binary = findBinary(coresDir, baseName, libraryName, coreId, suffix);
        List<String> systemKeys = catalog.systemKeysForCore(coreId);
        if (systemKeys.isEmpty() && !baseName.isBlank() && !baseName.equalsIgnoreCase(coreId)) {
            systemKeys = catalog.systemKeysForCore(baseName);
        }
        if (systemKeys.isEmpty() && !libraryName.isBlank()) {
            systemKeys = catalog.systemKeysForCore(libraryName);
        }
        if (systemKeys.isEmpty()) {
            // Cores outside the curated table: derive FK systems from systemid / systemname.
            systemKeys = catalog.deriveSystemKeysForCore(systemId, systemName);
        }
        return new CoreInfo(coreId, displayName, coreName, libraryName, systemName, systemId,
                extensions, needFullpath, blockExtract, infoFile, binary, systemKeys);
    }

    private static List<String> splitExtensions(String raw) {
        if (raw == null || raw.isBlank()) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>();
        for (String part : raw.split("\\|")) {
            String ext = part.trim().toLowerCase(Locale.ROOT);
            if (ext.startsWith(".")) {
                ext = ext.substring(1);
            }
            if (!ext.isEmpty()) {
                list.add(ext);
            }
        }
        return Collections.unmodifiableList(list);
    }

    private static Path findBinary(Path coresDir, String baseName, String libraryName, String coreId, String suffix) {
        if (coresDir == null || !Files.isDirectory(coresDir)) {
            return null;
        }
        List<String> candidates = new ArrayList<>();
        if (!baseName.isBlank()) {
            candidates.add(baseName);
        }
        if (!libraryName.isBlank()) {
            String lib = libraryName.trim();
            candidates.add(lib);
            if (!lib.toLowerCase(Locale.ROOT).endsWith("_libretro")) {
                candidates.add(lib + "_libretro");
            }
        }
        if (!coreId.isBlank()) {
            candidates.add(coreId + "_libretro");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String candidate : candidates) {
            if (!seen.add(candidate.toLowerCase(Locale.ROOT))) {
                continue;
            }
            Path p = coresDir.resolve(candidate + suffix);
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    /**
     * Union of FK system keys runnable by the installed cores, sorted alphabetically.
     */
    public static List<String> playableSystems(Collection<CoreInfo> cores) {
        Set<String> keys = new LinkedHashSet<>();
        for (CoreInfo core : cores) {
            if (core.installed()) {
                keys.addAll(core.systemKeys());
            }
        }
        List<String> sorted = new ArrayList<>(keys);
        Collections.sort(sorted);
        return sorted;
    }
}

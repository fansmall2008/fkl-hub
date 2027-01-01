package com.fkl.hub.agent.retro;

import com.fkl.hub.agent.config.HubConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Locates the RetroArch installation: executable, config directory, cores directory and
 * system directory. Explicit settings from {@link HubConfig} always win; everything else is
 * auto-detected from the executable location, {@code retroarch.cfg} and standard OS paths.
 */
public final class RetroArchLocator {

    private RetroArchLocator() {
    }

    /**
     * Detect the installation. Returns {@code null} when no executable can be found.
     */
    public static RetroArchInstall detect(HubConfig config) {
        if (config == null) {
            return null;
        }
        Path exe = resolveExecutable(config.getRetroArchPath());
        if (exe == null) {
            return null;
        }
        String source = config.getRetroArchPath() != null && !config.getRetroArchPath().isBlank()
                ? "config" : "auto";
        return fromExecutable(exe, config, source);
    }

    /**
     * Build an installation view for an explicit executable, filling config/cores/system
     * directories from the explicit settings, {@code retroarch.cfg} or OS defaults.
     */
    public static RetroArchInstall fromExecutable(Path exe, HubConfig config, String source) {
        Path executable = exe.toAbsolutePath().normalize();
        Path appDir = executable.getParent();
        Path configDir = resolveConfigDir(executable, appDir, config);
        Path configFile = configDir.resolve("retroarch.cfg");
        RetroArchConfig cfg = RetroArchConfig.load(configFile, configDir);

        Path coresDir = resolveCoresDir(config, cfg, appDir, configDir);
        Path infoDir = cfg.libretroInfoPath().orElse(coresDir);
        if (!Files.isDirectory(infoDir)) {
            // The info files almost always sit next to the core libraries.
            infoDir = coresDir;
        }
        Path systemDir = cfg.systemDirectory().orElse(configDir.resolve("system"));
        return new RetroArchInstall(executable, appDir, configDir, configFile, coresDir, infoDir, systemDir, source);
    }

    /** Resolve the RetroArch executable from an explicit path, PATH or common install locations. */
    public static Path resolveExecutable(String configuredPath) {
        if (configuredPath != null && !configuredPath.isBlank()) {
            Path p;
            try {
                p = Paths.get(configuredPath.trim());
            } catch (java.nio.file.InvalidPathException e) {
                return null;
            }
            if (Files.isDirectory(p)) {
                p = p.resolve(executableName());
            }
            if (Files.isRegularFile(p)) {
                return p.toAbsolutePath().normalize();
            }
            return null;
        }
        for (Path candidate : autoCandidates()) {
            if (candidate != null && Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private static List<Path> autoCandidates() {
        List<Path> list = new ArrayList<>();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        // PATH lookup
        String pathEnv = System.getenv("PATH");
        String exeName = executableName();
        if (pathEnv != null) {
            for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
                if (dir == null || dir.isBlank()) {
                    continue;
                }
                String entry = dir.trim();
                if (entry.length() >= 2 && entry.startsWith("\"") && entry.endsWith("\"")) {
                    entry = entry.substring(1, entry.length() - 1).trim();
                }
                if (entry.isEmpty()) {
                    continue;
                }
                try {
                    list.add(Paths.get(entry).resolve(exeName));
                } catch (java.nio.file.InvalidPathException e) {
                    // Ignore malformed PATH entries (e.g. two paths pasted without a separator).
                }
            }
        }
        if (os.contains("win")) {
            String pf = System.getenv("ProgramFiles");
            String pf86 = System.getenv("ProgramFiles(x86)");
            String local = System.getenv("LOCALAPPDATA");
            String userProfile = System.getProperty("user.home");
            if (pf != null) {
                list.add(Paths.get(pf, "RetroArch-Win64", "retroarch.exe"));
                list.add(Paths.get(pf, "RetroArch", "retroarch.exe"));
            }
            if (pf86 != null) {
                list.add(Paths.get(pf86, "Steam", "steamapps", "common", "RetroArch", "retroarch.exe"));
            }
            if (local != null) {
                list.add(Paths.get(local, "RetroArch-Win64", "retroarch.exe"));
                list.add(Paths.get(local, "RetroArch", "retroarch.exe"));
            }
            if (userProfile != null) {
                list.add(Paths.get(userProfile, "RetroArch-Win64", "retroarch.exe"));
                list.add(Paths.get(userProfile, "scoop", "apps", "retroarch", "current", "retroarch.exe"));
            }
            list.add(Paths.get("C:\\RetroArch-Win64\\retroarch.exe"));
        } else if (os.contains("mac") || os.contains("darwin")) {
            list.add(Paths.get("/Applications/RetroArch.app/Contents/MacOS/RetroArch"));
            list.add(Paths.get(System.getProperty("user.home", "."), "Applications", "RetroArch.app",
                    "Contents", "MacOS", "RetroArch"));
        } else {
            list.add(Paths.get("/usr/bin/retroarch"));
            list.add(Paths.get("/usr/local/bin/retroarch"));
            list.add(Paths.get("/snap/bin/retroarch"));
            list.add(Paths.get("/var/lib/flatpak/exports/bin/org.libretro.RetroArch"));
            String home = System.getProperty("user.home", ".");
            list.add(Paths.get(home, ".local", "share", "flatpak", "exports", "bin", "org.libretro.RetroArch"));
        }
        return list;
    }

    public static String executableName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return "retroarch.exe";
        }
        return "retroarch";
    }

    private static Path resolveConfigDir(Path executable, Path appDir, HubConfig config) {
        String explicit = config.getRetroArchConfigDir();
        if (explicit != null && !explicit.isBlank()) {
            try {
                return Paths.get(explicit.trim()).toAbsolutePath().normalize();
            } catch (java.nio.file.InvalidPathException ignored) {
                // Fall back to auto-detection when the explicit path is malformed.
            }
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home", ".");
        if (os.contains("win")) {
            // Portable RetroArch keeps retroarch.cfg beside retroarch.exe.
            if (appDir != null && Files.isRegularFile(appDir.resolve("retroarch.cfg"))) {
                return appDir;
            }
            String appData = System.getenv("APPDATA");
            Path roaming = appData != null && !appData.isBlank()
                    ? Paths.get(appData, "RetroArch")
                    : Paths.get(home, "AppData", "Roaming", "RetroArch");
            if (Files.isDirectory(roaming)) {
                return roaming.toAbsolutePath().normalize();
            }
            return appDir != null ? appDir : roaming.toAbsolutePath().normalize();
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return Paths.get(home, "Library", "Application Support", "RetroArch");
        }
        Path flatpak = Paths.get(home, ".var", "app", "org.libretro.RetroArch", "config", "retroarch");
        if (Files.isDirectory(flatpak)) {
            return flatpak.toAbsolutePath().normalize();
        }
        if (appDir != null && Files.isRegularFile(appDir.resolve("retroarch.cfg"))) {
            return appDir;
        }
        return Paths.get(home, ".config", "retroarch");
    }

    private static Path resolveCoresDir(HubConfig config, RetroArchConfig cfg, Path appDir, Path configDir) {
        String explicit = config.getRetroArchCoresDir();
        if (explicit != null && !explicit.isBlank()) {
            try {
                return Paths.get(explicit.trim()).toAbsolutePath().normalize();
            } catch (java.nio.file.InvalidPathException ignored) {
                // Fall back to auto-detection when the explicit path is malformed.
            }
        }
        Path fromCfg = cfg.libretroDirectory().orElse(null);
        if (fromCfg != null && Files.isDirectory(fromCfg)) {
            return fromCfg;
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home", ".");
        List<Path> candidates = new ArrayList<>();
        if (os.contains("win")) {
            if (appDir != null) {
                candidates.add(appDir.resolve("cores"));
            }
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isBlank()) {
                candidates.add(Paths.get(appData, "RetroArch", "cores"));
            }
            candidates.add(Paths.get(home, "AppData", "Roaming", "RetroArch", "cores"));
        } else if (os.contains("mac") || os.contains("darwin")) {
            candidates.add(configDir.resolve("cores"));
            candidates.add(Paths.get(home, "Library", "Application Support", "RetroArch", "cores"));
        } else {
            candidates.add(configDir.resolve("cores"));
            candidates.add(Paths.get(home, ".var", "app", "org.libretro.RetroArch", "config", "retroarch", "cores"));
            candidates.add(Paths.get("/usr/lib/libretro"));
            candidates.add(Paths.get("/usr/lib/x86_64-linux-gnu/libretro"));
            candidates.add(Paths.get("/usr/lib/aarch64-linux-gnu/libretro"));
        }
        for (Path candidate : candidates) {
            if (candidate != null && Files.isDirectory(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        if (fromCfg != null) {
            return fromCfg;
        }
        if (!candidates.isEmpty() && candidates.get(0) != null) {
            return candidates.get(0).toAbsolutePath().normalize();
        }
        return configDir.resolve("cores").toAbsolutePath().normalize();
    }
}

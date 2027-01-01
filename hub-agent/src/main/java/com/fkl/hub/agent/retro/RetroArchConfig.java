package com.fkl.hub.agent.retro;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;

/**
 * Read-only view of a RetroArch {@code retroarch.cfg}. Only the handful of directory keys the
 * hub needs are interpreted; RetroArch itself remains the owner of every other setting.
 */
public final class RetroArchConfig {

    public static final String KEY_LIBRETRO_DIRECTORY = "libretro_directory";
    public static final String KEY_LIBRETRO_INFO_PATH = "libretro_info_path";
    public static final String KEY_SYSTEM_DIRECTORY = "system_directory";

    private final Map<String, String> values;
    private final Path configDir;

    private RetroArchConfig(Map<String, String> values, Path configDir) {
        this.values = Collections.unmodifiableMap(values);
        this.configDir = configDir;
    }

    public static RetroArchConfig empty(Path configDir) {
        return new RetroArchConfig(Collections.emptyMap(), configDir);
    }

    public static RetroArchConfig parse(String text, Path configDir) {
        return new RetroArchConfig(ConfigFileParser.parse(text), configDir);
    }

    public static RetroArchConfig load(Path cfgFile, Path configDir) {
        if (cfgFile == null || !Files.isRegularFile(cfgFile)) {
            return empty(configDir);
        }
        try {
            return parse(Files.readString(cfgFile), configDir);
        } catch (IOException e) {
            return empty(configDir);
        }
    }

    public Optional<String> get(String key) {
        String v = values.get(key);
        return v == null || v.isBlank() ? Optional.empty() : Optional.of(v);
    }

    public Optional<Path> libretroDirectory() {
        return pathOf(KEY_LIBRETRO_DIRECTORY);
    }

    public Optional<Path> libretroInfoPath() {
        return pathOf(KEY_LIBRETRO_INFO_PATH);
    }

    public Optional<Path> systemDirectory() {
        return pathOf(KEY_SYSTEM_DIRECTORY);
    }

    private Optional<Path> pathOf(String key) {
        return get(key).map(v -> expand(v, configDir));
    }

    /**
     * Expand RetroArch path prefixes: {@code ~} (and {@code ~/} or {@code ~\}) is the user home,
     * a leading {@code :} is the directory holding the config file (the RetroArch app directory),
     * a leading {@code $} is the RetroArch executable directory (approximated by the config dir).
     */
    public static Path expand(String value, Path configDir) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        if (v.isEmpty()) {
            return null;
        }
        Path base = null;
        if (v.startsWith("~")) {
            String rest = v.substring(1);
            if (rest.startsWith("/") || rest.startsWith("\\")) {
                rest = rest.substring(1);
            }
            base = Paths.get(System.getProperty("user.home", "."));
            v = rest;
        } else if (v.startsWith(":") || v.startsWith("$")) {
            base = configDir;
            String rest = v.substring(1);
            if (rest.startsWith("/") || rest.startsWith("\\")) {
                rest = rest.substring(1);
            }
            v = rest;
        }
        Path p = v.isEmpty() ? Paths.get("") : Paths.get(v);
        Path resolved = (base != null && !p.isAbsolute()) ? base.resolve(p) : p;
        return resolved.toAbsolutePath().normalize();
    }
}

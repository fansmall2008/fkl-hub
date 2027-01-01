package com.fkl.hub.agent.config;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/**
 * Persisted hub settings stored in {@code hub.properties} (UTF-8).
 *
 * <p>Three groups, mirrored by the environment settings dialog:</p>
 * <ul>
 *   <li>FK link: {@code fk.url}, {@code fk.device.id}, {@code fk.device.name}, {@code fk.heartbeat.seconds}</li>
 *   <li>RetroArch: {@code retroarch.path}, {@code retroarch.config.dir}, {@code retroarch.cores.dir},
 *       {@code retroarch.extra.args}</li>
 *   <li>Big-screen / game mode: {@code bigscreen.fullscreen}, {@code bigscreen.autostart},
 *       {@code bigscreen.theme}, {@code bigscreen.systems}, {@code bigscreen.display}</li>
 * </ul>
 * The device token is not stored here; it lives in {@code fk-token.txt} via {@code FileTokenStore}.
 */
public class HubConfig {

    public static final int DEFAULT_HEARTBEAT_SECONDS = 30;
    public static final int MIN_HEARTBEAT_SECONDS = 5;
    public static final int MAX_HEARTBEAT_SECONDS = 3600;

    public static final String KEY_FK_URL = "fk.url";
    public static final String KEY_FK_DEVICE_ID = "fk.device.id";
    public static final String KEY_FK_DEVICE_NAME = "fk.device.name";
    public static final String KEY_FK_HEARTBEAT_SECONDS = "fk.heartbeat.seconds";
    public static final String KEY_RETROARCH_PATH = "retroarch.path";
    public static final String KEY_RETROARCH_CONFIG_DIR = "retroarch.config.dir";
    public static final String KEY_RETROARCH_CORES_DIR = "retroarch.cores.dir";
    public static final String KEY_RETROARCH_EXTRA_ARGS = "retroarch.extra.args";
    public static final String KEY_BIGSCREEN_FULLSCREEN = "bigscreen.fullscreen";
    public static final String KEY_BIGSCREEN_AUTOSTART = "bigscreen.autostart";
    public static final String KEY_BIGSCREEN_THEME = "bigscreen.theme";
    public static final String KEY_BIGSCREEN_SYSTEMS = "bigscreen.systems";
    public static final String KEY_BIGSCREEN_DISPLAY = "bigscreen.display";
    /** Value of {@code bigscreen.display} meaning "auto". */
    public static final int DISPLAY_AUTO = -1;

    private String fkUrl = "";
    private String fkDeviceId = "";
    private String fkDeviceName = "";
    private int fkHeartbeatSeconds = DEFAULT_HEARTBEAT_SECONDS;
    private String retroArchPath = "";
    private String retroArchConfigDir = "";
    private String retroArchCoresDir = "";
    private String retroArchExtraArgs = "";
    private boolean bigScreenFullscreen = true;
    private boolean bigScreenAutoStart = false;
    private String bigScreenTheme = "default";
    private String bigScreenSystems = "";
    private int bigScreenDisplay = DISPLAY_AUTO;

    public static HubConfig load(Path file) {
        HubConfig config = new HubConfig();
        if (file == null || !Files.isRegularFile(file)) {
            return config;
        }
        Properties props = new Properties();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException ignored) {
            return config;
        }
        config.fkUrl = props.getProperty(KEY_FK_URL, "").trim();
        config.fkDeviceId = props.getProperty(KEY_FK_DEVICE_ID, "").trim();
        config.fkDeviceName = props.getProperty(KEY_FK_DEVICE_NAME, "").trim();
        config.fkHeartbeatSeconds = clampHeartbeat(parseInt(
                props.getProperty(KEY_FK_HEARTBEAT_SECONDS), config.fkHeartbeatSeconds));
        config.retroArchPath = props.getProperty(KEY_RETROARCH_PATH, "").trim();
        config.retroArchConfigDir = props.getProperty(KEY_RETROARCH_CONFIG_DIR, "").trim();
        config.retroArchCoresDir = props.getProperty(KEY_RETROARCH_CORES_DIR, "").trim();
        config.retroArchExtraArgs = props.getProperty(KEY_RETROARCH_EXTRA_ARGS, "").trim();
        config.bigScreenFullscreen = parseBoolean(
                props.getProperty(KEY_BIGSCREEN_FULLSCREEN), config.bigScreenFullscreen);
        config.bigScreenAutoStart = parseBoolean(
                props.getProperty(KEY_BIGSCREEN_AUTOSTART), config.bigScreenAutoStart);
        String theme = props.getProperty(KEY_BIGSCREEN_THEME, "").trim();
        config.bigScreenTheme = theme.isEmpty() ? "default" : theme;
        config.bigScreenSystems = props.getProperty(KEY_BIGSCREEN_SYSTEMS, "").trim();
        int display = parseInt(props.getProperty(KEY_BIGSCREEN_DISPLAY), DISPLAY_AUTO);
        config.bigScreenDisplay = display < 0 ? DISPLAY_AUTO : display;
        return config;
    }

    public void save(Path file) throws IOException {
        Properties props = new Properties();
        props.setProperty(KEY_FK_URL, nullToEmpty(fkUrl));
        props.setProperty(KEY_FK_DEVICE_ID, nullToEmpty(fkDeviceId));
        props.setProperty(KEY_FK_DEVICE_NAME, nullToEmpty(fkDeviceName));
        props.setProperty(KEY_FK_HEARTBEAT_SECONDS, String.valueOf(clampHeartbeat(fkHeartbeatSeconds)));
        props.setProperty(KEY_RETROARCH_PATH, nullToEmpty(retroArchPath));
        props.setProperty(KEY_RETROARCH_CONFIG_DIR, nullToEmpty(retroArchConfigDir));
        props.setProperty(KEY_RETROARCH_CORES_DIR, nullToEmpty(retroArchCoresDir));
        props.setProperty(KEY_RETROARCH_EXTRA_ARGS, nullToEmpty(retroArchExtraArgs));
        props.setProperty(KEY_BIGSCREEN_FULLSCREEN, String.valueOf(bigScreenFullscreen));
        props.setProperty(KEY_BIGSCREEN_AUTOSTART, String.valueOf(bigScreenAutoStart));
        props.setProperty(KEY_BIGSCREEN_THEME, nullToEmpty(bigScreenTheme));
        props.setProperty(KEY_BIGSCREEN_SYSTEMS, nullToEmpty(bigScreenSystems));
        props.setProperty(KEY_BIGSCREEN_DISPLAY, String.valueOf(bigScreenDisplay < 0 ? DISPLAY_AUTO : bigScreenDisplay));
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        // Write to a sibling temp file first so a crash never leaves a half-written config.
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (BufferedWriter writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            props.store(writer, "fkl-hub configuration");
        }
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static int clampHeartbeat(int seconds) {
        if (seconds < MIN_HEARTBEAT_SECONDS) {
            return MIN_HEARTBEAT_SECONDS;
        }
        if (seconds > MAX_HEARTBEAT_SECONDS) {
            return MAX_HEARTBEAT_SECONDS;
        }
        return seconds;
    }

    private static int parseInt(String value, int fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean parseBoolean(String value, boolean fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String v = value.trim().toLowerCase();
        if ("true".equals(v)) {
            return true;
        }
        if ("false".equals(v)) {
            return false;
        }
        return fallback;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    public String getFkUrl() {
        return fkUrl;
    }

    public void setFkUrl(String fkUrl) {
        this.fkUrl = nullToEmpty(fkUrl).trim();
    }

    public String getFkDeviceId() {
        return fkDeviceId;
    }

    public void setFkDeviceId(String fkDeviceId) {
        this.fkDeviceId = nullToEmpty(fkDeviceId).trim();
    }

    public String getFkDeviceName() {
        return fkDeviceName;
    }

    public void setFkDeviceName(String fkDeviceName) {
        this.fkDeviceName = nullToEmpty(fkDeviceName).trim();
    }

    public int getFkHeartbeatSeconds() {
        return fkHeartbeatSeconds;
    }

    public void setFkHeartbeatSeconds(int fkHeartbeatSeconds) {
        this.fkHeartbeatSeconds = clampHeartbeat(fkHeartbeatSeconds);
    }

    public String getRetroArchPath() {
        return retroArchPath;
    }

    public void setRetroArchPath(String retroArchPath) {
        this.retroArchPath = nullToEmpty(retroArchPath).trim();
    }

    public String getRetroArchConfigDir() {
        return retroArchConfigDir;
    }

    public void setRetroArchConfigDir(String retroArchConfigDir) {
        this.retroArchConfigDir = nullToEmpty(retroArchConfigDir).trim();
    }

    public String getRetroArchCoresDir() {
        return retroArchCoresDir;
    }

    public void setRetroArchCoresDir(String retroArchCoresDir) {
        this.retroArchCoresDir = nullToEmpty(retroArchCoresDir).trim();
    }

    public String getRetroArchExtraArgs() {
        return retroArchExtraArgs;
    }

    public void setRetroArchExtraArgs(String retroArchExtraArgs) {
        this.retroArchExtraArgs = nullToEmpty(retroArchExtraArgs).trim();
    }

    public boolean isBigScreenFullscreen() {
        return bigScreenFullscreen;
    }

    public void setBigScreenFullscreen(boolean bigScreenFullscreen) {
        this.bigScreenFullscreen = bigScreenFullscreen;
    }

    public boolean isBigScreenAutoStart() {
        return bigScreenAutoStart;
    }

    public void setBigScreenAutoStart(boolean bigScreenAutoStart) {
        this.bigScreenAutoStart = bigScreenAutoStart;
    }

    public String getBigScreenTheme() {
        return bigScreenTheme == null || bigScreenTheme.isBlank() ? "default" : bigScreenTheme;
    }

    public void setBigScreenTheme(String bigScreenTheme) {
        String t = nullToEmpty(bigScreenTheme).trim();
        this.bigScreenTheme = t.isEmpty() ? "default" : t;
    }

    public String getBigScreenSystems() {
        return bigScreenSystems;
    }

    public void setBigScreenSystems(String bigScreenSystems) {
        this.bigScreenSystems = nullToEmpty(bigScreenSystems).trim();
    }

    /** Target monitor index for the big-screen window; {@link #DISPLAY_AUTO} (-1) picks the default screen. */
    public int getBigScreenDisplay() {
        return bigScreenDisplay < 0 ? DISPLAY_AUTO : bigScreenDisplay;
    }

    public void setBigScreenDisplay(int bigScreenDisplay) {
        this.bigScreenDisplay = bigScreenDisplay < 0 ? DISPLAY_AUTO : bigScreenDisplay;
    }
}

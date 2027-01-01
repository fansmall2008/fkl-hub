package com.fkl.hub.agent.config;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.security.ProtectionDomain;

/**
 * Path resolution for the hub home directory.
 *
 * <p>Layout under home:</p>
 * <pre>
 *   hub.properties    hub settings (FK link, RetroArch, big-screen behaviour)
 *   launch-profile.json  launch layers (provider defaults, system/platform/game overrides)
 *   platform-systems.json  per-platform catalog system overrides chosen in the UI
 *   fk-token.txt      device token issued by FK (managed by fkl-sdk FileTokenStore)
 *   themes/           user big-screen themes ({@code themes/<id>/theme.json})
 *   local-games.json  user-defined local games shown in the big-screen local tab
 *   cache/roms/       cached game files, grouped by game id
 *   cache/bios/       cached BIOS files, grouped by system key
 *   cache/media/      cached covers and other media
 *   cache/runtime/    per-launch staging (BIOS links + appendconfig)
 *   logs/             hub logs
 * </pre>
 */
public final class HubPaths {

    public static final String CONFIG_FILE = "hub.properties";
    public static final String LAUNCH_PROFILE_FILE = "launch-profile.json";
    public static final String PLATFORM_SYSTEMS_FILE = "platform-systems.json";
    public static final String TOKEN_FILE = "fk-token.txt";
    public static final String CACHE_DIR = "cache";
    public static final String LOGS_DIR = "logs";
    public static final String THEMES_DIR = "themes";
    public static final String LOCAL_GAMES_FILE = "local-games.json";

    private final Path home;

    public HubPaths(Path home) {
        if (home == null) {
            throw new IllegalArgumentException("home must not be null");
        }
        this.home = home.toAbsolutePath().normalize();
    }

    /**
     * Resolve the hub home directory. Priority:
     * command line {@code --home=xxx} &gt; system property {@code hub.home}
     * &gt; env {@code HUB_HOME} &gt; application base directory (when writable) &gt; current working directory.
     */
    public static Path resolveHome(String cliHome) {
        if (cliHome != null && !cliHome.isBlank()) {
            return Paths.get(cliHome).toAbsolutePath().normalize();
        }
        String prop = System.getProperty("hub.home");
        if (prop != null && !prop.isBlank()) {
            return Paths.get(prop).toAbsolutePath().normalize();
        }
        String env = System.getenv("HUB_HOME");
        if (env != null && !env.isBlank()) {
            return Paths.get(env).toAbsolutePath().normalize();
        }
        Path base = appBase();
        if (Files.isDirectory(base) && Files.isWritable(base)) {
            return base;
        }
        return Paths.get("").toAbsolutePath().normalize();
    }

    /**
     * Application root directory. Priority:
     * 1) {@code -Dfkl.base=<base>} set by the launcher scripts (Tomcat-style universal package);
     * 2) jpackage app-image ({@code jpackage.app-path}):
     *    Windows {@code <base>/fkl-hub.exe -> <base>}; Linux {@code <base>/bin/fkl-hub -> <base>};
     * 3) universal package layout: jar under {@code <base>/app/hub-app-*.jar -> <base>};
     * 4) development (classes directory): current working directory.
     */
    public static Path appBase() {
        String base = System.getProperty("fkl.base");
        if (base != null && !base.isBlank()) {
            return Paths.get(base).toAbsolutePath().normalize();
        }
        String appPath = System.getProperty("jpackage.app-path");
        if (appPath != null && !appPath.isBlank()) {
            Path p = Paths.get(appPath).toAbsolutePath().normalize();
            Path dir = p.getParent();
            if (dir == null) {
                return Paths.get("").toAbsolutePath().normalize();
            }
            String name = fileName(dir);
            if ("bin".equals(name)) {
                Path parent = dir.getParent();
                return parent != null ? parent : dir;
            }
            if ("app".equals(name)) {
                Path lib = dir.getParent();
                if (lib != null && "lib".equals(fileName(lib)) && lib.getParent() != null) {
                    return lib.getParent();
                }
                return dir;
            }
            return dir;
        }
        Path detected = detectUniversalBase();
        if (detected != null) {
            return detected;
        }
        return Paths.get("").toAbsolutePath().normalize();
    }

    /** Universal package: code source jar under {@code <base>/app/} returns {@code <base>}; classes dir returns null. */
    private static Path detectUniversalBase() {
        try {
            ProtectionDomain pd = HubPaths.class.getProtectionDomain();
            CodeSource cs = pd == null ? null : pd.getCodeSource();
            URL loc = cs == null ? null : cs.getLocation();
            if (loc == null) {
                return null;
            }
            Path path = Paths.get(loc.toURI()).toAbsolutePath().normalize();
            if (!Files.isRegularFile(path)) {
                return null;
            }
            Path app = path.getParent();
            if (app == null || !"app".equals(fileName(app))) {
                return null;
            }
            return app.getParent();
        } catch (Exception e) {
            return null;
        }
    }

    public Path home() {
        return home;
    }

    public Path configFile() {
        return home.resolve(CONFIG_FILE);
    }

    public Path launchProfileFile() {
        return home.resolve(LAUNCH_PROFILE_FILE);
    }

    /** Manual FK platform id to catalog system key overrides. */
    public Path platformSystemsFile() {
        return home.resolve(PLATFORM_SYSTEMS_FILE);
    }

    public Path tokenFile() {
        return home.resolve(TOKEN_FILE);
    }

    public Path cacheDir() {
        return home.resolve(CACHE_DIR);
    }

    public Path romCacheDir() {
        return cacheDir().resolve("roms");
    }

    public Path biosCacheDir() {
        return cacheDir().resolve("bios");
    }

    public Path mediaCacheDir() {
        return cacheDir().resolve("media");
    }

    /** Root of per-launch staging directories (BIOS links and generated appendconfig). */
    public Path runtimeDir() {
        return cacheDir().resolve("runtime");
    }

    /** Staging directory of one game launch: {@code cache/runtime/<gameId>/}. */
    public Path gameRuntimeDir(long gameId) {
        return runtimeDir().resolve(String.valueOf(gameId));
    }

    public Path logsDir() {
        return home.resolve(LOGS_DIR);
    }

    /** User big-screen themes: {@code <home>/themes/<id>/theme.json}. */
    public Path themesDir() {
        return home.resolve(THEMES_DIR);
    }

    /** User-defined local games shown in the big-screen local tab. */
    public Path localGamesFile() {
        return home.resolve(LOCAL_GAMES_FILE);
    }

    /** Create home and cache directories if missing. */
    public void ensureDirectories() throws IOException {
        Files.createDirectories(home);
        Files.createDirectories(cacheDir());
        Files.createDirectories(romCacheDir());
        Files.createDirectories(biosCacheDir());
        Files.createDirectories(mediaCacheDir());
        Files.createDirectories(logsDir());
        Files.createDirectories(themesDir());
    }

    private static String fileName(Path p) {
        Path name = p.getFileName();
        return name == null ? "" : name.toString();
    }
}

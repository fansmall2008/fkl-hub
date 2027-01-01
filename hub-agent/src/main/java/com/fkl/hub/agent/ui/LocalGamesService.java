package com.fkl.hub.agent.ui;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fkl.hub.agent.config.HubPaths;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Local (non-FK) content shown in the big-screen UI:
 * <ul>
 *   <li>user-defined local games stored in {@code <home>/local-games.json}</li>
 *   <li>installed Steam games discovered from the Steam library folders / app manifests</li>
 * </ul>
 * The Steam scan only reads files; launching is done by {@link LaunchCoordinator}.
 */
public final class LocalGamesService {

    public static final int SCHEMA_VERSION = 1;
    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();
    private static final Set<String> IMAGE_EXTS = Set.of("png", "jpg", "jpeg", "webp", "gif", "bmp", "avif");
    private static final long STEAM_CACHE_TTL_MILLIS = 30_000L;
    private static final Pattern LIB_PATH = Pattern.compile("\"path\"\\s+\"([^\"]+)\"");
    private static final String STEAM_CDN = "https://steamcdn-a.akamaihd.net/steam/apps/";

    /** One user-defined local game. Public fields are the JSON shape of {@code local-games.json}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class LocalGame {
        public String id = "";
        public String name = "";
        public String command = "";
        public String args = "";
        public String workingDir = "";
        public String systemKey = "";
        public String cover = "";

        public LocalGame copy() {
            LocalGame c = new LocalGame();
            c.id = id;
            c.name = name;
            c.command = command;
            c.args = args;
            c.workingDir = workingDir;
            c.systemKey = systemKey;
            c.cover = cover;
            return c;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class Store {
        public int schemaVersion = SCHEMA_VERSION;
        public List<LocalGame> games = new ArrayList<>();
    }

    private final HubPaths paths;
    private final Path home;
    private final Path file;
    private volatile Map<String, Object> steamCache;
    private volatile long steamCacheAt;

    public LocalGamesService(HubPaths paths) {
        this.paths = paths;
        this.home = paths.home();
        this.file = paths.localGamesFile();
    }

    // ------------------------------------------------------------------ local games CRUD

    public synchronized List<LocalGame> list() {
        Store store = readStore();
        List<LocalGame> out = new ArrayList<>();
        for (LocalGame g : store.games) {
            if (g != null) {
                out.add(g.copy());
            }
        }
        return out;
    }

    public synchronized LocalGame find(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (LocalGame g : readStore().games) {
            if (g != null && id.equals(g.id)) {
                return g.copy();
            }
        }
        return null;
    }

    /** Create or update a local game (matched by id); validates name and command. */
    public synchronized LocalGame save(LocalGame input) {
        if (input == null) {
            throw new IllegalArgumentException("缺少游戏数据");
        }
        String name = trim(input.name);
        String command = trim(input.command);
        if (name.isEmpty()) {
            throw new IllegalArgumentException("请填写游戏名称");
        }
        if (command.isEmpty()) {
            throw new IllegalArgumentException("请填写启动命令");
        }
        Store store = readStore();
        String id = trim(input.id);
        LocalGame target = null;
        if (!id.isEmpty()) {
            for (LocalGame g : store.games) {
                if (g != null && id.equals(g.id)) {
                    target = g;
                    break;
                }
            }
        } else {
            id = newId(store);
        }
        if (target == null) {
            target = new LocalGame();
            target.id = id;
            store.games.add(target);
        }
        target.name = name;
        target.command = command;
        target.args = trim(input.args);
        target.workingDir = trim(input.workingDir);
        target.systemKey = trim(input.systemKey);
        target.cover = trim(input.cover);
        writeStore(store);
        return target.copy();
    }

    public synchronized boolean remove(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        Store store = readStore();
        boolean removed = store.games.removeIf(g -> g != null && id.equals(g.id));
        if (removed) {
            writeStore(store);
        }
        return removed;
    }

    /** Resolved cover image file of a local game, or {@code null} when unset/missing/not an image. */
    public Path coverFile(String id) {
        LocalGame g = find(id);
        if (g == null) {
            return null;
        }
        String cover = trim(g.cover);
        if (cover.isEmpty() || cover.startsWith("http://") || cover.startsWith("https://")) {
            return null;
        }
        try {
            Path p = Paths.get(cover);
            if (!p.isAbsolute()) {
                p = home.resolve(p);
            }
            p = p.normalize();
            if (!Files.isRegularFile(p)) {
                return null;
            }
            String ext = extension(p.getFileName().toString());
            if (!IMAGE_EXTS.contains(ext)) {
                return null;
            }
            return p;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** Remote cover URL configured on a local game (http/https), or {@code null}. */
    public String remoteCoverUrl(String id) {
        LocalGame g = find(id);
        if (g == null) {
            return null;
        }
        String cover = trim(g.cover);
        return cover.startsWith("http://") || cover.startsWith("https://") ? cover : null;
    }

    // ------------------------------------------------------------------ Steam discovery

    public Map<String, Object> scanSteam() {
        return scanSteam(false);
    }

    /** Scan Steam libraries (cached for a short period unless {@code refresh}). */
    public synchronized Map<String, Object> scanSteam(boolean refresh) {
        long now = System.currentTimeMillis();
        Map<String, Object> cached = steamCache;
        if (!refresh && cached != null && now - steamCacheAt < STEAM_CACHE_TTL_MILLIS) {
            return cached;
        }
        Map<String, Object> result = doScanSteam();
        steamCache = result;
        steamCacheAt = now;
        return result;
    }

    /** Steam executable argument prefix candidates, or {@code null} when Steam cannot be launched directly. */
    public Path steamExecutable() {
        Path dir = locateSteamDir();
        if (dir == null) {
            return null;
        }
        Path exe = locateSteamExe(dir);
        return exe != null && Files.isRegularFile(exe) ? exe : null;
    }

    /** Look up the display name of a Steam game from the scan result. */
    @SuppressWarnings("unchecked")
    public String steamGameName(String appId) {
        Map<String, Object> scan = scanSteam();
        Object games = scan.get("games");
        if (games instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m && appId.equals(String.valueOf(m.get("appId")))) {
                    Object name = m.get("name");
                    return name == null ? null : String.valueOf(name);
                }
            }
        }
        return null;
    }

    private Map<String, Object> doScanSteam() {
        Map<String, Object> out = new LinkedHashMap<>();
        Path steamDir = locateSteamDir();
        if (steamDir == null) {
            out.put("available", false);
            out.put("steamExe", null);
            out.put("libraries", List.of());
            out.put("games", List.of());
            out.put("note", "未检测到 Steam 安装（可用环境变量 STEAM_DIR 指定目录）");
            return out;
        }
        Path exe = locateSteamExe(steamDir);
        List<Path> libraries = collectSteamLibraries(steamDir);
        List<Map<String, Object>> games = new ArrayList<>();
        for (Path lib : libraries) {
            games.addAll(scanLibrary(lib));
        }
        games.sort(Comparator.comparing(m -> String.valueOf(m.get("name")).toLowerCase(Locale.ROOT)));
        out.put("available", true);
        out.put("steamExe", exe != null && Files.isRegularFile(exe) ? exe.toString() : null);
        out.put("libraries", libraries.stream().map(Path::toString).collect(Collectors.toList()));
        out.put("games", games);
        out.put("note", games.isEmpty() ? "未在 Steam 库中找到已安装的游戏" : "");
        return out;
    }

    private Path locateSteamDir() {
        String prop = System.getProperty("hub.steam.dir", "").trim();
        if (!prop.isEmpty()) {
            try {
                Path p = Paths.get(prop).toAbsolutePath().normalize();
                if (Files.isDirectory(p)) {
                    return p;
                }
            } catch (InvalidPathException ignored) {
                // fall through
            }
        }
        String env = System.getenv("STEAM_DIR");
        if (env != null && !env.isBlank()) {
            try {
                Path p = Paths.get(env.trim()).toAbsolutePath().normalize();
                if (Files.isDirectory(p)) {
                    return p;
                }
            } catch (InvalidPathException ignored) {
                // fall through
            }
        }
        List<Path> candidates = new ArrayList<>();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Path userHome = Paths.get(System.getProperty("user.home", ""));
        if (os.contains("win")) {
            String pf86 = System.getenv("ProgramFiles(x86)");
            String pf = System.getenv("ProgramFiles");
            if (pf86 != null && !pf86.isBlank()) {
                candidates.add(Paths.get(pf86, "Steam"));
            }
            if (pf != null && !pf.isBlank()) {
                candidates.add(Paths.get(pf, "Steam"));
            }
            candidates.add(Paths.get("C:\\Program Files (x86)\\Steam"));
            candidates.add(Paths.get("C:\\Program Files\\Steam"));
        } else if (os.contains("mac") || os.contains("darwin")) {
            candidates.add(userHome.resolve("Library/Application Support/Steam"));
        } else {
            candidates.add(userHome.resolve(".steam/steam"));
            candidates.add(userHome.resolve(".local/share/Steam"));
            candidates.add(userHome.resolve(".var/app/com.valvesoftware.Steam/.local/share/Steam"));
            candidates.add(userHome.resolve("snap/steam/common/.local/share/Steam"));
            candidates.add(userHome.resolve("Steam"));
        }
        for (Path c : candidates) {
            try {
                Path p = c.toAbsolutePath().normalize();
                if (Files.isDirectory(p.resolve("steamapps")) || Files.isRegularFile(p.resolve("steam.exe"))) {
                    return p;
                }
            } catch (InvalidPathException ignored) {
                // skip malformed candidate
            }
        }
        return null;
    }

    private Path locateSteamExe(Path steamDir) {
        String prop = System.getProperty("hub.steam.exe", "").trim();
        if (!prop.isEmpty()) {
            try {
                Path p = Paths.get(prop).toAbsolutePath().normalize();
                if (Files.isRegularFile(p)) {
                    return p;
                }
            } catch (InvalidPathException ignored) {
                // fall through
            }
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<Path> candidates = new ArrayList<>();
        if (os.contains("win")) {
            candidates.add(steamDir.resolve("steam.exe"));
            if (steamDir.getParent() != null) {
                candidates.add(steamDir.getParent().resolve("steam.exe"));
            }
        } else if (os.contains("mac") || os.contains("darwin")) {
            candidates.add(steamDir.resolve("Steam.app/Contents/MacOS/steam_osx"));
        } else {
            candidates.add(steamDir.resolve("steam.sh"));
            candidates.add(steamDir.resolve("steam"));
        }
        for (Path c : candidates) {
            if (Files.isRegularFile(c)) {
                return c.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private List<Path> collectSteamLibraries(Path steamDir) {
        LinkedHashSet<Path> libs = new LinkedHashSet<>();
        libs.add(steamDir.toAbsolutePath().normalize());
        Path vdf = steamDir.resolve("steamapps").resolve("libraryfolders.vdf");
        if (Files.isRegularFile(vdf)) {
            try {
                String text = Files.readString(vdf, java.nio.charset.StandardCharsets.UTF_8);
                Matcher m = LIB_PATH.matcher(text);
                while (m.find()) {
                    String raw = m.group(1).replace("\\\\", "\\");
                    try {
                        Path p = Paths.get(raw).toAbsolutePath().normalize();
                        if (Files.isDirectory(p)) {
                            libs.add(p);
                        }
                    } catch (InvalidPathException ignored) {
                        // skip malformed path entry
                    }
                }
            } catch (IOException ignored) {
                // keep the primary library only
            }
        }
        return new ArrayList<>(libs);
    }

    private List<Map<String, Object>> scanLibrary(Path lib) {
        Path steamapps = lib.resolve("steamapps");
        if (!Files.isDirectory(steamapps)) {
            return List.of();
        }
        List<Map<String, Object>> games = new ArrayList<>();
        try (Stream<Path> stream = Files.list(steamapps)) {
            List<Path> manifests = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return n.startsWith("appmanifest_") && n.endsWith(".acf");
                    })
                    .sorted()
                    .collect(Collectors.toList());
            for (Path acf : manifests) {
                Map<String, Object> game = parseAppManifest(acf, lib);
                if (game != null) {
                    games.add(game);
                }
            }
        } catch (IOException ignored) {
            // unreadable library: report nothing for it
        }
        return games;
    }

    private Map<String, Object> parseAppManifest(Path acf, Path lib) {
        String text;
        try {
            text = Files.readString(acf, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
        String appId = vdfField(text, "appid");
        String name = vdfField(text, "name");
        String installDir = vdfField(text, "installdir");
        if (appId.isEmpty() || name.isEmpty()) {
            return null;
        }
        if ("228980".equals(appId)) {
            // Steamworks Common Redistributables: not a game
            return null;
        }
        String stateStr = vdfField(text, "State");
        if (!stateStr.isEmpty()) {
            try {
                long state = Long.decode(stateStr);
                if ((state & 4L) == 0) {
                    return null; // not fully installed
                }
            } catch (NumberFormatException ignored) {
                // tolerate unexpected formats
            }
        }
        long size = 0L;
        String sizeStr = vdfField(text, "SizeOnDisk");
        if (!sizeStr.isEmpty()) {
            try {
                size = Long.parseLong(sizeStr);
            } catch (NumberFormatException ignored) {
                // keep 0
            }
        }
        Path dir = lib.resolve("steamapps").resolve("common").resolve(installDir);
        if (!installDir.isEmpty() && !Files.isDirectory(dir)) {
            return null;
        }
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("appId", appId);
        g.put("name", name);
        g.put("installDir", dir.toString());
        g.put("sizeBytes", size);
        g.put("coverUrl", STEAM_CDN + appId + "/library_600x900.jpg");
        return g;
    }

    private static String vdfField(String text, String key) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s+\"((?:[^\"\\\\]|\\\\.)*)\"",
                Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(text);
        if (!m.find()) {
            return "";
        }
        return m.group(1).replace("\\\\", "\\").replace("\\\"", "\"").trim();
    }

    // ------------------------------------------------------------------ persistence helpers

    private Store readStore() {
        if (!Files.isRegularFile(file)) {
            return new Store();
        }
        try {
            Store store = MAPPER.readValue(Files.readAllBytes(file), Store.class);
            if (store == null) {
                return new Store();
            }
            if (store.games == null) {
                store.games = new ArrayList<>();
            }
            return store;
        } catch (IOException e) {
            return new Store();
        }
    }

    private void writeStore(Store store) {
        store.schemaVersion = SCHEMA_VERSION;
        try {
            Files.createDirectories(home);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, MAPPER.writeValueAsBytes(store));
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UiException(500, "LOCAL_SAVE_FAILED", "保存本地游戏失败：" + e.getMessage());
        }
    }

    private static String newId(Store store) {
        while (true) {
            String id = "lg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            boolean clash = false;
            for (LocalGame g : store.games) {
                if (g != null && id.equals(g.id)) {
                    clash = true;
                    break;
                }
            }
            if (!clash) {
                return id;
            }
        }
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 ? fileName.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }
}

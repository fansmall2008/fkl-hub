package com.fkl.hub.agent.ui;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.HubInfo;
import com.fkl.hub.agent.config.HubConfig;
import com.fkl.hub.agent.fk.FkAgentLink;
import com.fkl.hub.agent.launch.BiosCache;
import com.fkl.hub.agent.launch.LaunchException;
import com.fkl.hub.agent.launch.LaunchProfile;
import com.fkl.hub.agent.launch.LaunchResolver;
import com.fkl.hub.agent.retro.CoreInfo;
import com.fkl.hub.agent.retro.RetroArchInstall;
import com.fkl.hub.agent.retro.SystemCatalog;
import com.fkl.hub.agent.retro.SystemCatalog.BiosGroup;
import com.fkl.hub.agent.retro.SystemCatalog.BiosProfile;
import com.fkl.hub.agent.retro.SystemCatalog.BiosSpec;
import com.fkl.hub.agent.retro.SystemCatalog.SystemDef;
import com.fkl.sdk.FkClient;
import com.fkl.sdk.exception.FkApiException;
import com.fkl.sdk.exception.FkSdkException;
import com.fkl.sdk.exception.FkTransportException;
import com.fkl.sdk.model.BinaryResponse;
import com.fkl.sdk.model.BiosEntry;
import com.fkl.sdk.model.GameDetail;
import com.fkl.sdk.model.GamePage;
import com.fkl.sdk.model.GameSummary;
import com.fkl.sdk.model.GameVersion;
import com.fkl.sdk.model.Platform;
import com.fkl.sdk.model.PlatformBios;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * JSON API of the loopback big-screen server ({@code /api/*}).
 *
 * <p>Every route returns JSON except the binary proxies ({@code /api/media/...},
 * {@code /api/platforms/{id}/icon}, {@code /api/local/games/{id}/cover}) which stream the cached
 * bytes with ETag/If-None-Match support. Errors use {@code {"error": "...", "code": "..."}}.</p>
 */
public final class UiApi {

    private static final Set<String> ROOTS = Set.of("state", "catalog", "cores", "platforms", "games", "media",
            "launch", "config", "themes", "profile", "resolve", "bios", "steam", "local", "launch-local",
            "platform-systems");

    /** Upper bound for a single locally imported BIOS file (64 MB). */
    private static final long BIOS_IMPORT_LIMIT = 64L * 1024 * 1024;

    /** How long a FK server BIOS listing is reused by {@code /api/resolve} and {@code /api/bios/local}. */
    private static final long FK_BIOS_CACHE_MILLIS = 15_000L;

    /** One cached FK server BIOS listing (downloadable file names). */
    private record ServerBiosListing(List<String> names, long fetchedAt) {
    }

    private final HubAgent hub;
    private final ThemeService themes;
    private final LocalGamesService localGames;
    private final LaunchCoordinator launch;
    private final UiEventBus events;
    private final ObjectMapper mapper;
    private final PlatformSystemStore platformSystems;
    private final Map<String, ServerBiosListing> serverBiosCache = new ConcurrentHashMap<>();

    public UiApi(HubAgent hub, ThemeService themes, LocalGamesService localGames, LaunchCoordinator launch,
                 UiEventBus events, ObjectMapper mapper) {
        this.hub = hub;
        this.themes = themes;
        this.localGames = localGames;
        this.launch = launch;
        this.events = events;
        this.mapper = mapper;
        this.platformSystems = new PlatformSystemStore(hub.paths().platformSystemsFile(), mapper);
    }

    // ------------------------------------------------------------------ dispatch

    public void handle(HttpExchange ex) throws IOException {
        try {
            route(ex);
        } catch (UiException e) {
            sendError(ex, e.status(), e.code(), e.getMessage());
        } catch (FkApiException e) {
            int status = e.httpStatus() == 404 ? 404 : 502;
            String code = e.code() == null || e.code().isBlank() ? "FK_ERROR" : e.code();
            sendError(ex, status, code, e.getMessage());
        } catch (FkTransportException e) {
            sendError(ex, 502, "FK_UNREACHABLE", "无法连接 Frontend-Killer：" + e.getMessage());
        } catch (FkSdkException e) {
            sendError(ex, 502, "FK_ERROR", e.getMessage());
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, "BAD_REQUEST", e.getMessage());
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            sendError(ex, 500, "INTERNAL", msg);
        }
    }

    private void route(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
        String path = ex.getRequestURI().getPath();
        if (path == null) {
            path = "/";
        }
        String rest = path.startsWith("/api/") ? path.substring(5) : "";
        while (rest.endsWith("/")) {
            rest = rest.substring(0, rest.length() - 1);
        }
        String[] p = rest.isEmpty() ? new String[0] : rest.split("/");
        Map<String, String> query = parseQuery(ex.getRequestURI().getRawQuery());

        if ("GET".equals(method)) {
            if (p.length == 1) {
                switch (p[0]) {
                    case "state" -> {
                        sendJson(ex, 200, stateJson());
                        return;
                    }
                    case "catalog" -> {
                        sendJson(ex, 200, catalogJson());
                        return;
                    }
                    case "cores" -> {
                        sendJson(ex, 200, coresJson());
                        return;
                    }
                    case "platforms" -> {
                        sendJson(ex, 200, platformsJson());
                        return;
                    }
                    case "games" -> {
                        sendJson(ex, 200, gamesJson(query));
                        return;
                    }
                    case "config" -> {
                        sendJson(ex, 200, configJson());
                        return;
                    }
                    case "themes" -> {
                        sendJson(ex, 200, themesJson());
                        return;
                    }
                    case "profile" -> {
                        sendJson(ex, 200, profileJson());
                        return;
                    }
                    case "resolve" -> {
                        sendJson(ex, 200, resolveJson(query));
                        return;
                    }
                    case "platform-systems" -> {
                        sendJson(ex, 200, platformSystemsJson());
                        return;
                    }
                    default -> {
                        // fall through to 404/405 below
                    }
                }
            }
            if (p.length == 2) {
                if ("games".equals(p[0])) {
                    sendJson(ex, 200, gameDetailJson(parseLong(p[1], "gameId")));
                    return;
                }
                if ("launch".equals(p[0]) && "status".equals(p[1])) {
                    sendJson(ex, 200, launch.statusJson());
                    return;
                }
                if ("themes".equals(p[0])) {
                    sendJson(ex, 200, themes.resolve(p[1]));
                    return;
                }
                if ("local".equals(p[0]) && "games".equals(p[1])) {
                    sendJson(ex, 200, localGamesJson());
                    return;
                }
                if ("steam".equals(p[0]) && "games".equals(p[1])) {
                    sendJson(ex, 200, localGames.scanSteam("1".equals(query.get("refresh"))));
                    return;
                }
                if ("bios".equals(p[0]) && "local".equals(p[1])) {
                    sendJson(ex, 200, localBiosJson(query));
                    return;
                }
            }
            if (p.length == 3 && "media".equals(p[0])) {
                serveMedia(ex, p[1], p[2]);
                return;
            }
            if (p.length == 3 && "platforms".equals(p[0]) && "icon".equals(p[2])) {
                servePlatformIcon(ex, parseLong(p[1], "platformId"));
                return;
            }
            if (p.length >= 3 && "themes".equals(p[0])) {
                String rel = String.join("/", java.util.Arrays.copyOfRange(p, 2, p.length));
                ThemeService.Asset asset = themes.readAsset(p[1], rel);
                if (asset == null) {
                    throw UiException.notFound("THEME_ASSET_NOT_FOUND", "主题资源不存在");
                }
                byte[] body = asset.bytes();
                Headers h = ex.getResponseHeaders();
                h.set("Content-Type", asset.contentType());
                h.set("Cache-Control", "no-cache");
                ex.sendResponseHeaders(200, body.length == 0 ? -1 : body.length);
                try (OutputStream out = ex.getResponseBody()) {
                    if (body.length > 0) {
                        out.write(body);
                    }
                }
                return;
            }
            if (p.length == 4 && "local".equals(p[0]) && "games".equals(p[1]) && "cover".equals(p[3])) {
                serveLocalCover(ex, p[2]);
                return;
            }
        } else if ("POST".equals(method)) {
            if (p.length == 1 && "launch".equals(p[0])) {
                postLaunch(ex);
                return;
            }
            if (p.length == 2 && "launch".equals(p[0]) && "stop".equals(p[1])) {
                boolean stopped = launch.stop();
                sendJson(ex, 200, Map.of("stopped", stopped));
                return;
            }
            if (p.length == 1 && "launch-local".equals(p[0])) {
                postLaunchLocal(ex);
                return;
            }
            if (p.length == 2 && "local".equals(p[0]) && "games".equals(p[1])) {
                postLocalGame(ex);
                return;
            }
            if (p.length == 3 && "bios".equals(p[0]) && "local".equals(p[1]) && "import".equals(p[2])) {
                sendJson(ex, 200, postBiosImport(ex, query));
                return;
            }
        } else if ("PUT".equals(method)) {
            if (p.length == 1 && "config".equals(p[0])) {
                sendJson(ex, 200, putConfig(ex));
                return;
            }
            if (p.length == 1 && "profile".equals(p[0])) {
                sendJson(ex, 200, putProfile(ex));
                return;
            }
            if (p.length == 2 && "profile".equals(p[0]) && "scope".equals(p[1])) {
                sendJson(ex, 200, putProfileScope(ex, query));
                return;
            }
            if (p.length == 1 && "platform-systems".equals(p[0])) {
                sendJson(ex, 200, putPlatformSystem(ex));
                return;
            }
        } else if ("DELETE".equals(method)) {
            if (p.length == 2 && "bios".equals(p[0]) && "local".equals(p[1])) {
                sendJson(ex, 200, deleteBiosLocal(query));
                return;
            }
            if (p.length == 3 && "local".equals(p[0]) && "games".equals(p[1])) {
                boolean removed = localGames.remove(p[2]);
                if (removed) {
                    events.publish("local", localGamesJson());
                }
                sendJson(ex, 200, Map.of("removed", removed));
                return;
            }
        }
        if (p.length > 0 && ROOTS.contains(p[0])) {
            throw new UiException(405, "METHOD_NOT_ALLOWED", "不支持的请求方法：" + method);
        }
        throw UiException.notFound("NOT_FOUND", "接口不存在：" + path);
    }

    // ------------------------------------------------------------------ state / config / catalog

    public Map<String, Object> stateJson() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", HubInfo.VERSION);
        FkAgentLink.Status st = hub.fkLink().status();
        Map<String, Object> fk = new LinkedHashMap<>();
        fk.put("state", st.state().name());
        fk.put("message", st.message());
        fk.put("connected", st.state() == FkAgentLink.State.CONNECTED);
        fk.put("serverVersion", st.serverVersion());
        fk.put("lastHeartbeatAt", st.lastHeartbeatAt());
        fk.put("controlSupported", st.controlSupported());
        fk.put("playableSystems", st.playableSystems());
        out.put("fk", fk);
        out.put("config", configJson());
        out.put("retroArch", retroArchSummary());
        out.put("launch", launch.statusJson());
        return out;
    }

    public Map<String, Object> configJson() {
        HubConfig c = hub.config();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("theme", c.getBigScreenTheme());
        out.put("systems", splitSystems(c.getBigScreenSystems()));
        out.put("systemsRaw", c.getBigScreenSystems());
        out.put("fullscreen", c.isBigScreenFullscreen());
        out.put("autostart", c.isBigScreenAutoStart());
        out.put("display", c.getBigScreenDisplay());
        return out;
    }

    private Map<String, Object> retroArchSummary() {
        RetroArchInstall install = hub.launchManager().resolveInstall();
        Map<String, Object> out = new LinkedHashMap<>();
        if (install == null) {
            out.put("found", false);
            out.put("executable", "");
            out.put("configDir", "");
            out.put("coresDir", "");
            out.put("systemDir", "");
            out.put("coreCount", 0);
            out.put("installedCoreCount", 0);
            return out;
        }
        List<CoreInfo> cores = hub.scanCores();
        long installed = cores.stream().filter(CoreInfo::installed).count();
        out.put("found", true);
        out.put("executable", str(install.executable()));
        out.put("configDir", str(install.configDir()));
        out.put("coresDir", str(install.coresDir()));
        out.put("systemDir", str(install.systemDir()));
        out.put("source", install.source());
        out.put("coreCount", cores.size());
        out.put("installedCoreCount", installed);
        return out;
    }

    private Map<String, Object> coresJson() {
        RetroArchInstall install = hub.launchManager().resolveInstall();
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> ra = new LinkedHashMap<>();
        if (install == null) {
            ra.put("found", false);
        } else {
            ra.put("found", true);
            ra.put("executable", str(install.executable()));
            ra.put("source", install.source());
            ra.put("configDir", str(install.configDir()));
            ra.put("coresDir", str(install.coresDir()));
            ra.put("systemDir", str(install.systemDir()));
        }
        out.put("retroArch", ra);
        List<Map<String, Object>> list = new ArrayList<>();
        for (CoreInfo c : hub.scanCores()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("coreId", c.coreId());
            m.put("displayName", c.displayName());
            m.put("coreName", c.coreName());
            m.put("libraryName", c.libraryName());
            m.put("systemName", c.systemName());
            m.put("systemKeys", c.systemKeys() == null ? List.of() : c.systemKeys());
            m.put("supportedExtensions", c.supportedExtensions() == null ? List.of() : c.supportedExtensions());
            m.put("installed", c.installed());
            list.add(m);
        }
        out.put("cores", list);
        return out;
    }

    private Map<String, Object> catalogJson() {
        List<CoreInfo> installed = hub.scanCores();
        List<Map<String, Object>> systems = new ArrayList<>();
        for (SystemDef sys : hub.catalog().systems()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", sys.key());
            m.put("name", sys.name());
            m.put("defaultCore", str(sys.defaultCore()));
            m.put("cores", sys.cores() == null ? List.of() : sys.cores());
            m.put("fkMapped", sys.fkMapped());
            m.put("installedCores", LaunchResolver.candidateCores(sys, installed).stream()
                    .map(CoreInfo::coreId).collect(Collectors.toList()));
            m.put("hasBios", !safeList(sys.biosGroups()).isEmpty() || !safeList(sys.bios()).isEmpty());
            m.put("biosCoreOnly", str(sys.biosCoreOnly()));
            List<Map<String, Object>> groups = new ArrayList<>();
            for (BiosGroup g : safeList(sys.biosGroups())) {
                groups.add(biosGroupJson(g));
            }
            m.put("biosGroups", groups);
            m.put("biosSpecs", biosSpecsJson(sys.bios()));
            systems.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("systems", systems);
        return out;
    }

    // ------------------------------------------------------------------ FK proxy (platforms / games / media)

    private Map<String, Object> platformsJson() {
        FkClient client = hub.fkLink().client().orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        if (client == null) {
            out.put("connected", false);
            out.put("message", hub.fkLink().status().message());
            out.put("platforms", List.of());
            return out;
        }
        List<Platform> platforms;
        try {
            platforms = client.platforms();
        } catch (RuntimeException e) {
            out.put("connected", false);
            out.put("message", e.getMessage() == null ? "无法读取 FK 平台" : e.getMessage());
            out.put("platforms", List.of());
            return out;
        }
        List<CoreInfo> installed = hub.scanCores();
        Map<Long, String> overrides = platformSystems.snapshot();
        Set<String> enabledSystems = new LinkedHashSet<>(splitSystems(hub.config().getBigScreenSystems()));
        List<Map<String, Object>> list = new ArrayList<>();
        if (platforms != null) {
            for (Platform p : platforms) {
                if (p == null) {
                    continue;
                }
                String rawFk = str(p.systemKey());
                Long fkSystemId = p.systemId() == null ? null : p.systemId().longValue();
                long platformId = p.id() == null ? 0L : p.id();
                List<String> sampleFiles = List.of();
                if (p.id() != null
                        && PlatformSystemMatcher.validKey(hub.catalog(), overrides.get(platformId)) == null
                        && PlatformSystemMatcher.validKey(hub.catalog(), rawFk) == null
                        && PlatformSystemMatcher.validKeyForFkId(hub.catalog(), fkSystemId) == null) {
                    sampleFiles = sampleGameFileNames(client, platformId);
                }
                PlatformSystemMatcher.Resolution res = p.id() == null
                        ? new PlatformSystemMatcher.Resolution("", "none", "", "")
                        : PlatformSystemMatcher.resolve(hub.catalog(), overrides, platformId, p.name(), rawFk,
                                fkSystemId, sampleFiles, installed);
                String systemKey = res.systemKey();
                SystemDef sys = systemKey.isEmpty() ? null : hub.catalog().find(systemKey);
                boolean supported = sys != null && sys.fkMapped();
                List<CoreInfo> candidates = sys == null ? List.of() : LaunchResolver.candidateCores(sys, installed);
                boolean playable = supported && !candidates.isEmpty();
                boolean enabled = enabledSystems.isEmpty() || enabledSystems.contains(systemKey);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", p.id());
                m.put("name", p.name());
                m.put("systemKey", systemKey);
                m.put("system", p.system());
                m.put("systemId", p.systemId());
                m.put("systemName", sys != null ? sys.name() : str(p.system()));
                m.put("systemSource", res.source());
                m.put("fkSystemKey", rawFk);
                m.put("overrideSystemKey", res.overrideSystemKey());
                m.put("gameCount", p.gameCount());
                m.put("iconUrl", p.iconUrl() == null || p.iconUrl().isBlank() ? "" : "/api/platforms/" + p.id() + "/icon");
                m.put("supported", supported);
                m.put("playable", playable);
                m.put("coreInstalled", playable);
                m.put("enabled", enabled);
                m.put("recommendedCore", sys == null ? "" : str(sys.defaultCore()));
                list.add(m);
            }
        }
        out.put("connected", true);
        out.put("message", "");
        out.put("platforms", list);
        return out;
    }

    private Map<String, Object> gamesJson(Map<String, String> query) {
        long platformId = parseLong(query.get("platformId"), "platformId");
        int page = parseIntDefault(query.get("page"), 1, 1, 100000);
        int pageSize = parseIntDefault(query.get("pageSize"), 48, 1, 200);
        String search = query.get("search");
        FkClient client = requireClient();
        GamePage gp = client.games(platformId, search == null || search.isBlank() ? null : search.trim(), page, pageSize);
        List<Map<String, Object>> games = new ArrayList<>();
        if (gp != null && gp.games() != null) {
            for (GameSummary g : gp.games()) {
                if (g != null) {
                    games.add(gameSummaryJson(g));
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("games", games);
        out.put("page", gp != null && gp.page() != null ? gp.page() : page);
        out.put("pageSize", gp != null && gp.pageSize() != null ? gp.pageSize() : pageSize);
        out.put("total", gp != null && gp.total() != null ? gp.total() : games.size());
        out.put("totalPages", gp != null && gp.totalPages() != null ? gp.totalPages() : 1);
        return out;
    }

    private Map<String, Object> gameSummaryJson(GameSummary g) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", g.id());
        m.put("name", g.name());
        m.put("platformId", g.platformId());
        m.put("platformName", g.platformName());
        m.put("systemKey", g.systemKey());
        m.put("fileName", g.fileName());
        m.put("exists", !Boolean.FALSE.equals(g.fileExists()));
        m.put("coverUrl", convertCoverUrl(g.id(), g.coverUrl()));
        return m;
    }

    private Map<String, Object> gameDetailJson(long gameId) {
        FkClient client = requireClient();
        GameDetail d = client.game(gameId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.id());
        m.put("gameId", d.gameId());
        m.put("name", d.name());
        m.put("translatedName", d.translatedName());
        m.put("desc", d.desc());
        m.put("translatedDesc", d.translatedDesc());
        m.put("platformId", d.platformId());
        m.put("platformName", d.platformName());
        m.put("systemId", d.systemId());
        m.put("systemKey", d.systemKey());
        m.put("developer", d.developer());
        m.put("publisher", d.publisher());
        m.put("genre", d.genre());
        m.put("players", d.players());
        m.put("rating", d.rating());
        m.put("releaseDate", d.releaseDate());
        m.put("fileName", d.fileName());
        m.put("multiFile", d.multiFile());
        List<Map<String, Object>> versions = new ArrayList<>();
        if (d.versions() != null) {
            for (GameVersion v : d.versions()) {
                if (v == null) {
                    continue;
                }
                Map<String, Object> vm = new LinkedHashMap<>();
                vm.put("format", v.format());
                vm.put("label", v.label());
                vm.put("fileName", v.fileName());
                vm.put("sizeBytes", v.sizeBytes());
                vm.put("isDefault", v.isDefault());
                vm.put("exists", v.exists());
                versions.add(vm);
            }
        }
        m.put("versions", versions);
        Map<String, Object> media = new LinkedHashMap<>();
        if (d.media() != null) {
            for (Map.Entry<String, String> e : d.media().entrySet()) {
                if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null && !e.getValue().isBlank()) {
                    media.put(e.getKey(), "/api/media/" + gameId + "/" + e.getKey());
                }
            }
        }
        m.put("media", media);
        String cover = null;
        for (String preferred : List.of("box2d", "steamgrid", "image", "thumbnail", "ss", "box3D", "fanart", "wheel", "marquee")) {
            Object url = media.get(preferred);
            if (url != null) {
                cover = String.valueOf(url);
                break;
            }
        }
        m.put("coverUrl", cover);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("game", m);
        return out;
    }

    private String convertCoverUrl(Long gameId, String fkCoverUrl) {
        if (gameId == null || fkCoverUrl == null || fkCoverUrl.isBlank()) {
            return null;
        }
        String s = fkCoverUrl.trim();
        if (s.startsWith("http://") || s.startsWith("https://")) {
            return s;
        }
        int q = s.indexOf('?');
        if (q >= 0) {
            s = s.substring(0, q);
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        int slash = s.lastIndexOf('/');
        String type = slash >= 0 ? s.substring(slash + 1) : s;
        if (type.isEmpty() || !type.matches("[A-Za-z0-9_]{1,32}")) {
            return null;
        }
        return "/api/media/" + gameId + "/" + type;
    }

    // ------------------------------------------------------------------ media cache / proxies

    private static final class CachedMedia {
        byte[] body;
        String contentType;
        String etag;
    }

    private void serveMedia(HttpExchange ex, String gameIdStr, String type) throws IOException {
        if (!gameIdStr.matches("\\d+") || !type.matches("[A-Za-z0-9_]{1,32}")) {
            throw UiException.badRequest("INVALID_MEDIA", "无效的媒体请求");
        }
        long gameId = parseLong(gameIdStr, "gameId");
        Path dir = hub.paths().mediaCacheDir().resolve(gameIdStr);
        Path file = dir.resolve(type);
        Path meta = dir.resolve(type + ".meta.json");
        CachedMedia cached = readMediaCache(file, meta);
        if (cached == null) {
            FkClient client = requireClient();
            BinaryResponse resp = client.getMedia(gameId, type, null);
            if (resp == null || resp.body() == null) {
                throw new UiException(502, "MEDIA_EMPTY", "FK 未返回媒体数据");
            }
            cached = storeMediaCache(file, meta, resp);
        }
        sendCachedMedia(ex, cached, "public, max-age=3600");
    }

    private void servePlatformIcon(HttpExchange ex, long platformId) throws IOException {
        Path dir = hub.paths().mediaCacheDir().resolve("platforms");
        Path file = dir.resolve(platformId + ".bin");
        Path meta = dir.resolve(platformId + ".meta.json");
        CachedMedia cached = readMediaCache(file, meta);
        if (cached == null) {
            FkClient client = requireClient();
            BinaryResponse resp = client.getPlatformIcon(platformId, null);
            if (resp == null || resp.body() == null) {
                throw UiException.notFound("ICON_NOT_FOUND", "平台图标不存在");
            }
            cached = storeMediaCache(file, meta, resp);
        }
        sendCachedMedia(ex, cached, "public, max-age=86400");
    }

    private void serveLocalCover(HttpExchange ex, String id) throws IOException {
        Path cover = localGames.coverFile(id);
        if (cover == null) {
            throw UiException.notFound("COVER_NOT_FOUND", "封面不存在");
        }
        byte[] body;
        try {
            body = Files.readAllBytes(cover);
        } catch (IOException e) {
            throw UiException.notFound("COVER_NOT_FOUND", "封面不存在");
        }
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", ThemeService.contentTypeFor(cover.getFileName().toString()));
        h.set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(200, body.length == 0 ? -1 : body.length);
        try (OutputStream out = ex.getResponseBody()) {
            if (body.length > 0) {
                out.write(body);
            }
        }
    }

    private CachedMedia readMediaCache(Path file, Path metaFile) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        CachedMedia c = new CachedMedia();
        try {
            c.body = Files.readAllBytes(file);
        } catch (IOException e) {
            return null;
        }
        if (Files.isRegularFile(metaFile)) {
            try {
                JsonNode meta = mapper.readTree(Files.readAllBytes(metaFile));
                c.etag = meta.path("etag").asText("");
                c.contentType = meta.path("contentType").asText("");
            } catch (IOException ignored) {
                // rebuild defaults below
            }
        }
        if (c.contentType == null || c.contentType.isBlank()) {
            c.contentType = sniffContentType(c.body);
        }
        if (c.etag == null || c.etag.isBlank()) {
            c.etag = computeEtag(c.body);
        }
        return c;
    }

    private CachedMedia storeMediaCache(Path file, Path metaFile, BinaryResponse resp) {
        CachedMedia c = new CachedMedia();
        c.body = resp.body() == null ? new byte[0] : resp.body();
        c.contentType = resp.contentType() != null && !resp.contentType().isBlank()
                ? resp.contentType() : sniffContentType(c.body);
        c.etag = resp.etag() != null && !resp.etag().isBlank() ? resp.etag() : computeEtag(c.body);
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.write(file, c.body);
            ObjectNode meta = mapper.createObjectNode();
            meta.put("etag", c.etag);
            meta.put("contentType", c.contentType);
            Files.write(metaFile, mapper.writeValueAsBytes(meta));
        } catch (IOException ignored) {
            // cache write failures are not fatal: the bytes are already in memory
        }
        return c;
    }

    private void sendCachedMedia(HttpExchange ex, CachedMedia cached, String cacheControl) throws IOException {
        Headers h = ex.getResponseHeaders();
        h.set("ETag", cached.etag);
        h.set("Cache-Control", cacheControl);
        String inm = ex.getRequestHeaders().getFirst("If-None-Match");
        if (inm != null && etagMatches(inm, cached.etag)) {
            ex.sendResponseHeaders(304, -1);
            ex.close();
            return;
        }
        h.set("Content-Type", cached.contentType);
        ex.sendResponseHeaders(200, cached.body.length == 0 ? -1 : cached.body.length);
        try (OutputStream out = ex.getResponseBody()) {
            if (cached.body.length > 0) {
                out.write(cached.body);
            }
        }
    }

    private static boolean etagMatches(String header, String etag) {
        if (header == null || etag == null) {
            return false;
        }
        for (String part : header.split(",")) {
            String candidate = part.trim();
            if ("*".equals(candidate)) {
                return true;
            }
            if (candidate.startsWith("W/")) {
                candidate = candidate.substring(2).trim();
            }
            String mine = etag.startsWith("W/") ? etag.substring(2).trim() : etag;
            if (candidate.equals(mine) || candidate.equals("\"" + mine + "\"") || mine.equals("\"" + candidate + "\"")) {
                return true;
            }
        }
        return false;
    }

    private static String sniffContentType(byte[] b) {
        if (b == null) {
            return "application/octet-stream";
        }
        if (b.length >= 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "image/png";
        }
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (b.length >= 4 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') {
            return "image/gif";
        }
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        if (b.length >= 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') {
            return "video/mp4";
        }
        if (b.length >= 4 && (b[0] & 0xFF) == 0x1A && (b[1] & 0xFF) == 0x45 && (b[2] & 0xFF) == 0xDF && (b[3] & 0xFF) == 0xA3) {
            return "video/webm";
        }
        return "application/octet-stream";
    }

    private static String computeEtag(byte[] body) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(body == null ? new byte[0] : body);
            StringBuilder sb = new StringBuilder("\"");
            for (int i = 0; i < 12; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.append('"').toString();
        } catch (NoSuchAlgorithmException e) {
            return "\"" + (body == null ? 0 : body.length) + "\"";
        }
    }

    // ------------------------------------------------------------------ themes / config writes

    private Map<String, Object> themesJson() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("current", hub.config().getBigScreenTheme());
        out.put("themes", themes.list());
        return out;
    }

    private Map<String, Object> putConfig(HttpExchange ex) throws IOException {
        JsonNode body = readJsonBody(ex);
        if (!body.isObject()) {
            throw UiException.badRequest("INVALID_CONFIG", "配置必须是 JSON 对象");
        }
        HubConfig cfg = hub.config();
        boolean changed = false;
        if (body.has("theme")) {
            String theme = body.get("theme").isNull() ? "" : body.get("theme").asText("").trim();
            if (!themes.exists(theme)) {
                throw UiException.badRequest("UNKNOWN_THEME", "主题不存在：" + theme);
            }
            cfg.setBigScreenTheme(theme);
            changed = true;
        }
        if (body.has("systems")) {
            JsonNode n = body.get("systems");
            String joined;
            if (n.isNull()) {
                joined = "";
            } else if (n.isArray()) {
                List<String> list = new ArrayList<>();
                for (JsonNode item : n) {
                    String s = item.asText("").trim();
                    if (!s.isEmpty() && !list.contains(s)) {
                        list.add(s);
                    }
                }
                joined = String.join(",", list);
            } else {
                joined = n.asText("").trim();
            }
            cfg.setBigScreenSystems(joined);
            changed = true;
        }
        if (body.has("fullscreen") && body.get("fullscreen").isBoolean()) {
            cfg.setBigScreenFullscreen(body.get("fullscreen").asBoolean());
            changed = true;
        }
        if (body.has("autostart") && body.get("autostart").isBoolean()) {
            cfg.setBigScreenAutoStart(body.get("autostart").asBoolean());
            changed = true;
        }
        if (body.has("display") && body.get("display").isNumber()) {
            cfg.setBigScreenDisplay(body.get("display").asInt(HubConfig.DISPLAY_AUTO));
            changed = true;
        }
        if (changed) {
            try {
                cfg.save(hub.paths().configFile());
            } catch (IOException e) {
                throw new UiException(500, "CONFIG_SAVE_FAILED", "保存配置失败：" + e.getMessage());
            }
            events.publish("config", configJson());
            events.publish("state", stateJson());
        }
        return configJson();
    }

    // ------------------------------------------------------------------ platform system overrides

    private Map<String, Object> platformSystemsJson() {
        Map<String, String> overrides = new LinkedHashMap<>();
        for (Map.Entry<Long, String> e : platformSystems.snapshot().entrySet()) {
            overrides.put(String.valueOf(e.getKey()), e.getValue());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("overrides", overrides);
        out.put("file", hub.paths().platformSystemsFile().toString());
        return out;
    }

    private Map<String, Object> putPlatformSystem(HttpExchange ex) throws IOException {
        JsonNode body = readJsonBody(ex);
        if (!body.isObject()) {
            throw UiException.badRequest("INVALID_PLATFORM_SYSTEM", "请求体必须是 JSON 对象");
        }
        JsonNode pid = body.get("platformId");
        if (pid == null || pid.isNull() || !(pid.isNumber() || pid.asText("").trim().matches("\\d+"))) {
            throw UiException.badRequest("PLATFORM_ID_REQUIRED", "缺少 platformId");
        }
        long platformId = pid.isNumber() ? pid.asLong() : Long.parseLong(pid.asText().trim());
        String systemKey = body.hasNonNull("systemKey") ? body.get("systemKey").asText("").trim() : "";
        if (!systemKey.isEmpty()) {
            SystemDef sys = hub.catalog().find(systemKey);
            if (sys == null) {
                throw UiException.notFound("UNKNOWN_SYSTEM", "未知系统：" + systemKey);
            }
            if (!sys.fkMapped()) {
                throw UiException.badRequest("UNSUPPORTED_SYSTEM", "该系统不支持平台映射：" + systemKey);
            }
            systemKey = sys.key();
        }
        try {
            platformSystems.set(platformId, systemKey);
        } catch (IOException e) {
            throw new UiException(500, "PLATFORM_SYSTEM_SAVE_FAILED", "保存平台系统映射失败：" + e.getMessage());
        }
        Map<String, Object> result = platformSystemsJson();
        events.publish("platforms", Map.of("updated", true));
        return result;
    }

    /** Fetch up to 100 game file names of a platform to vote on its system extensions. */
    private List<String> sampleGameFileNames(FkClient client, long platformId) {
        try {
            GamePage gp = client.games(platformId, null, 1, 100);
            if (gp == null || gp.games() == null) {
                return List.of();
            }
            List<String> names = new ArrayList<>();
            for (GameSummary g : gp.games()) {
                if (g != null && g.fileName() != null && !g.fileName().isBlank()) {
                    names.add(g.fileName());
                }
            }
            return names;
        } catch (RuntimeException e) {
            // Automatic matching is best-effort; failing to sample must not hide the platform.
            return List.of();
        }
    }

    // ------------------------------------------------------------------ launch profile / resolve

    private Map<String, Object> profileJson() {
        LaunchProfile profile = loadProfileSafe();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("profile", mapper.valueToTree(profile));
        out.put("file", hub.paths().launchProfileFile().toString());
        Map<String, Object> coverage = new LinkedHashMap<>();
        coverage.put("systems", profile.getSystems().size());
        coverage.put("platforms", profile.getPlatforms().size());
        coverage.put("games", profile.getGames().size());
        out.put("coverage", coverage);
        return out;
    }

    private Map<String, Object> putProfile(HttpExchange ex) throws IOException {
        JsonNode body = readJsonBody(ex);
        JsonNode node = body;
        if (body.isObject() && body.has("profile") && body.get("profile").isObject()) {
            node = body.get("profile");
        }
        if (node == null || !node.isObject()) {
            throw UiException.badRequest("INVALID_PROFILE", "启动配置必须是 JSON 对象");
        }
        LaunchProfile profile;
        try {
            profile = LaunchProfile.fromJson(mapper.writeValueAsString(node));
        } catch (IllegalArgumentException e) {
            throw UiException.badRequest("INVALID_PROFILE", "启动配置无效：" + e.getMessage());
        }
        try {
            profile.save(hub.paths().launchProfileFile());
        } catch (IOException e) {
            throw new UiException(500, "PROFILE_SAVE_FAILED", "保存启动配置失败：" + e.getMessage());
        }
        hub.invalidateCores();
        Map<String, Object> result = profileJson();
        events.publish("profile", result);
        events.publish("state", stateJson());
        return result;
    }

    /**
     * Replace (or clear) one scope layer of the launch profile. The scope layer is keyed by the
     * {@code key} query parameter: a catalog system key, a platform id or a game id.
     */
    private Map<String, Object> putProfileScope(HttpExchange ex, Map<String, String> query) throws IOException {
        String scope = str(query.get("scope")).toLowerCase(Locale.ROOT);
        String key = str(query.get("key"));
        if (!"system".equals(scope) && !"platform".equals(scope) && !"game".equals(scope)) {
            throw UiException.badRequest("INVALID_SCOPE", "scope 必须是 system、platform 或 game");
        }
        if (key.isEmpty()) {
            throw UiException.badRequest("KEY_REQUIRED", "缺少 key");
        }
        JsonNode body = readJsonBody(ex);
        if (!body.isObject()) {
            throw UiException.badRequest("INVALID_SCOPE_BODY", "请求体必须是 JSON 对象");
        }
        boolean clear = body.path("clear").asBoolean(false);
        LaunchProfile profile = loadProfileSafe();
        if ("system".equals(scope)) {
            SystemDef sys = hub.catalog().find(key);
            if (sys == null) {
                throw UiException.notFound("UNKNOWN_SYSTEM", "未知系统：" + key);
            }
            key = sys.key();
            if (clear) {
                profile.removeSystem(key);
            } else {
                LaunchProfile.Layer layer = profile.ensureSystem(key);
                resetLayer(layer);
                applyLayerFields(layer, body);
            }
        } else if ("platform".equals(scope)) {
            long platformId = parseLong(key, "key");
            if (clear) {
                profile.removePlatform(platformId);
            } else {
                LaunchProfile.Layer layer = profile.ensurePlatform(platformId);
                resetLayer(layer);
                applyLayerFields(layer, body);
            }
        } else {
            long gameId = parseLong(key, "key");
            if (clear) {
                profile.removeGame(gameId);
            } else {
                LaunchProfile.GameLayer layer = profile.ensureGame(gameId);
                resetLayer(layer);
                applyLayerFields(layer, body);
            }
        }
        profile.normalize();
        try {
            profile.save(hub.paths().launchProfileFile());
        } catch (IOException e) {
            throw new UiException(500, "PROFILE_SAVE_FAILED", "保存启动配置失败：" + e.getMessage());
        }
        hub.invalidateCores();
        Map<String, Object> result = profileJson();
        events.publish("profile", result);
        events.publish("state", stateJson());
        return result;
    }

    private static void resetLayer(LaunchProfile.Layer layer) {
        layer.setCore("");
        layer.setFullscreen(null);
        layer.setExtraArgs("");
        layer.setBios(new LinkedHashMap<>());
    }

    private static void applyLayerFields(LaunchProfile.Layer layer, JsonNode body) {
        if (body.has("core")) {
            JsonNode n = body.get("core");
            String core = n.isNull() ? "" : n.asText("").trim();
            if (core.length() > 120) {
                throw UiException.badRequest("INVALID_SCOPE_BODY", "core 名称过长");
            }
            layer.setCore(core);
        }
        if (body.has("fullscreen")) {
            JsonNode n = body.get("fullscreen");
            if (n.isNull()) {
                layer.setFullscreen(null);
            } else if (n.isBoolean()) {
                layer.setFullscreen(n.asBoolean());
            } else {
                throw UiException.badRequest("INVALID_SCOPE_BODY", "fullscreen 必须是布尔值或 null");
            }
        }
        if (body.has("extraArgs")) {
            JsonNode n = body.get("extraArgs");
            String args = n.isNull() ? "" : n.asText("").trim();
            if (args.length() > 4000) {
                throw UiException.badRequest("INVALID_SCOPE_BODY", "extraArgs 过长");
            }
            layer.setExtraArgs(args);
        }
        if (body.has("bios")) {
            JsonNode n = body.get("bios");
            if (n.isNull()) {
                layer.setBios(new LinkedHashMap<>());
            } else if (!n.isObject()) {
                throw UiException.badRequest("INVALID_SCOPE_BODY", "bios 必须是对象");
            } else {
                Map<String, String> bios = new LinkedHashMap<>();
                Iterator<Map.Entry<String, JsonNode>> it = n.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> e = it.next();
                    String group = e.getKey() == null ? "" : e.getKey().trim();
                    String value = e.getValue() == null || e.getValue().isNull()
                            ? "" : e.getValue().asText("").trim();
                    if (group.isEmpty() || value.isEmpty()) {
                        continue;
                    }
                    if (group.length() > 80 || value.length() > 1000) {
                        throw UiException.badRequest("INVALID_SCOPE_BODY", "BIOS 覆盖值过长");
                    }
                    bios.put(group, value);
                }
                layer.setBios(bios);
            }
        }
    }

    private Map<String, Object> resolveJson(Map<String, String> query) {
        String systemKey = str(query.get("systemKey"));
        if (systemKey.isEmpty()) {
            throw UiException.badRequest("SYSTEM_REQUIRED", "缺少 systemKey");
        }
        SystemDef sys = hub.catalog().find(systemKey);
        if (sys == null) {
            throw UiException.notFound("UNKNOWN_SYSTEM", "未知系统：" + systemKey);
        }
        Long platformId = optLong(query.get("platformId"));
        Long gameId = optLong(query.get("gameId"));
        LaunchProfile profile = loadProfileSafe();
        List<CoreInfo> installed = hub.scanCores();

        LaunchProfile.Layer systemLayer = profile.findSystem(systemKey);
        LaunchProfile.Layer platformLayer = platformId != null ? profile.findPlatform(platformId) : null;
        LaunchProfile.GameLayer gameLayer = gameId != null ? profile.findGame(gameId) : null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("systemKey", systemKey);
        out.put("systemName", sys.name());
        out.put("platformId", platformId);
        out.put("gameId", gameId);

        // ---- core
        String sysCore = layerCore(systemLayer);
        String platCore = layerCore(platformLayer);
        String gameCore = gameLayer != null && gameLayer.getCore() != null ? gameLayer.getCore().trim() : "";
        String configured = LaunchResolver.configuredCore(profile, systemKey, platformId, gameId);
        String coreSource;
        if (!gameCore.isEmpty()) {
            coreSource = "game";
        } else if (!platCore.isEmpty()) {
            coreSource = "platform";
        } else if (!sysCore.isEmpty()) {
            coreSource = "system";
        } else {
            coreSource = "recommended";
        }
        String effectiveCore = null;
        List<String> warnings = new ArrayList<>();
        try {
            LaunchResolver.CoreResolution cr = LaunchResolver.resolveCore(sys, profile, platformId, gameId, installed);
            if (cr.core() != null) {
                effectiveCore = cr.core().coreId();
            }
            warnings.addAll(cr.warnings());
        } catch (LaunchException e) {
            warnings.add(e.getMessage());
        }
        Map<String, Object> core = new LinkedHashMap<>();
        core.put("effective", effectiveCore);
        core.put("source", effectiveCore == null ? "none" : coreSource);
        core.put("configured", configured);
        core.put("system", sysCore);
        core.put("platform", platCore);
        core.put("game", gameCore);
        List<Map<String, Object>> candidates = new ArrayList<>();
        Set<String> seenCores = new LinkedHashSet<>();
        String defaultNorm = norm(sys.defaultCore());
        for (CoreInfo c : LaunchResolver.candidateCores(sys, installed)) {
            String n = norm(c.coreId());
            if (!seenCores.add(n)) {
                continue;
            }
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("coreId", c.coreId());
            cm.put("displayName", c.displayName() == null || c.displayName().isBlank() ? c.coreId() : c.displayName());
            cm.put("coreName", c.coreName());
            cm.put("recommended", !defaultNorm.isEmpty() && n.equals(defaultNorm));
            candidates.add(cm);
        }
        if (!configured.isEmpty() && seenCores.add(norm(configured))) {
            CoreInfo match = null;
            for (CoreInfo c : installed) {
                if (c != null && c.installed() && norm(c.coreId()).equals(norm(configured))) {
                    match = c;
                    break;
                }
            }
            if (match != null) {
                Map<String, Object> cm = new LinkedHashMap<>();
                cm.put("coreId", match.coreId());
                cm.put("displayName", match.displayName() == null || match.displayName().isBlank()
                        ? match.coreId() : match.displayName());
                cm.put("coreName", match.coreName());
                cm.put("recommended", false);
                cm.put("configured", true);
                candidates.add(cm);
            }
        }
        core.put("candidates", candidates);
        core.put("warnings", warnings);
        out.put("core", core);

        // ---- fullscreen
        boolean fsEffective = LaunchResolver.resolveFullscreen(profile, systemKey, platformId, gameId);
        Boolean sysFs = systemLayer != null ? systemLayer.getFullscreen() : null;
        Boolean platFs = platformLayer != null ? platformLayer.getFullscreen() : null;
        Boolean gameFs = gameLayer != null ? gameLayer.getFullscreen() : null;
        String fsSource;
        if (gameFs != null) {
            fsSource = "game";
        } else if (platFs != null) {
            fsSource = "platform";
        } else if (sysFs != null) {
            fsSource = "system";
        } else {
            fsSource = "provider";
        }
        Map<String, Object> fs = new LinkedHashMap<>();
        fs.put("effective", fsEffective);
        fs.put("source", fsSource);
        fs.put("system", sysFs);
        fs.put("platform", platFs);
        fs.put("game", gameFs);
        Boolean providerFs = profile.getProvider().getFullscreen();
        fs.put("provider", providerFs == null ? Boolean.TRUE : providerFs);
        out.put("fullscreen", fs);

        // ---- extra args
        String sysArgs = layerArgs(systemLayer);
        String platArgs = layerArgs(platformLayer);
        String gameArgs = gameLayer != null && gameLayer.getExtraArgs() != null ? gameLayer.getExtraArgs().trim() : "";
        String argsEffective = LaunchResolver.resolveExtraArgs(profile, systemKey, platformId, gameId);
        String argsSource;
        if (!gameArgs.isEmpty()) {
            argsSource = "game";
        } else if (!platArgs.isEmpty()) {
            argsSource = "platform";
        } else if (!sysArgs.isEmpty()) {
            argsSource = "system";
        } else {
            argsSource = "none";
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("effective", argsEffective);
        extra.put("source", argsSource);
        extra.put("system", sysArgs);
        extra.put("platform", platArgs);
        extra.put("game", gameArgs);
        out.put("extraArgs", extra);

        // ---- BIOS
        Map<String, Object> sysBios = new LinkedHashMap<>();
        if (systemLayer != null && systemLayer.getBios() != null) {
            sysBios.putAll(systemLayer.getBios());
        }
        Map<String, Object> platBios = new LinkedHashMap<>();
        if (platformLayer != null && platformLayer.getBios() != null) {
            platBios.putAll(platformLayer.getBios());
        }
        Map<String, Object> gameBios = new LinkedHashMap<>();
        if (gameLayer != null && gameLayer.getBios() != null) {
            gameBios.putAll(gameLayer.getBios());
        }
        Map<String, String> mergedBios = LaunchResolver.resolveBiosOverrides(profile, systemKey, platformId, gameId);
        List<Map<String, Object>> groups = new ArrayList<>();
        for (BiosGroup g : safeList(sys.biosGroups())) {
            String sv = nonBlank(str(sysBios.get(g.id())));
            String pv = nonBlank(str(platBios.get(g.id())));
            String gv = nonBlank(str(gameBios.get(g.id())));
            String eff = nonBlank(mergedBios.get(g.id()));
            String src;
            if (!gv.isEmpty()) {
                src = "game";
            } else if (!pv.isEmpty()) {
                src = "platform";
            } else if (!sv.isEmpty()) {
                src = "system";
            } else {
                src = "default";
                eff = defaultBiosValue(g);
            }
            Map<String, Object> gm = biosGroupJson(g);
            gm.put("effective", eff);
            gm.put("source", src);
            gm.put("systemValue", sv);
            gm.put("platformValue", pv);
            gm.put("gameValue", gv);
            groups.add(gm);
        }
        Map<String, Object> bios = new LinkedHashMap<>();
        bios.put("system", sysBios);
        bios.put("platform", platBios);
        bios.put("game", gameBios);
        bios.put("groups", groups);
        out.put("bios", bios);
        List<String> localBios = localBiosFiles(systemKey);
        List<String> serverBios = serverBiosFiles(platformId, sys);
        out.put("availableBios", localBios);
        out.put("serverBios", serverBios);
        out.put("biosSources", biosSourcesJson(localBios, serverBios));
        out.put("biosSpecs", biosSpecsJson(sys.bios()));
        return out;
    }

    private Map<String, Object> localBiosJson(Map<String, String> query) {
        String systemKey = str(query.get("systemKey"));
        if (systemKey.isEmpty()) {
            throw UiException.badRequest("SYSTEM_REQUIRED", "缺少 systemKey");
        }
        SystemDef sys = hub.catalog().find(systemKey);
        if (sys == null) {
            throw UiException.notFound("UNKNOWN_SYSTEM", "未知系统：" + systemKey);
        }
        List<String> localBios = localBiosFiles(sys.key());
        List<String> serverBios = serverBiosFiles(null, sys);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("systemKey", sys.key());
        out.put("files", localBios);
        out.put("cached", cachedBiosFiles(sys.key()));
        out.put("serverBios", serverBios);
        out.put("biosSources", biosSourcesJson(localBios, serverBios));
        return out;
    }

    private Map<String, Object> postBiosImport(HttpExchange ex, Map<String, String> query) throws IOException {
        String systemKey = str(query.get("systemKey"));
        if (systemKey.isEmpty()) {
            throw UiException.badRequest("SYSTEM_REQUIRED", "缺少 systemKey");
        }
        SystemDef sys = hub.catalog().find(systemKey);
        if (sys == null) {
            throw UiException.notFound("UNKNOWN_SYSTEM", "未知系统：" + systemKey);
        }
        String name = safeBiosName(query.get("name"));
        if (name == null) {
            throw UiException.badRequest("INVALID_FILE_NAME", "无效的 BIOS 文件名");
        }
        byte[] bytes = readBodyLimited(ex, BIOS_IMPORT_LIMIT);
        if (bytes.length == 0) {
            throw UiException.badRequest("EMPTY_BODY", "请求体为空");
        }
        BiosCache cache = new BiosCache(hub.paths());
        Path dir = cache.systemDir(sys.key());
        Path target = dir.resolve(name);
        Path tmp = dir.resolve(name + ".part");
        try {
            Files.createDirectories(dir);
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // leftover partial file will be ignored by BiosCache.scanDir
            }
            throw new UiException(500, "BIOS_IMPORT_FAILED", "导入 BIOS 失败：" + e.getMessage());
        }
        List<String> localBios = localBiosFiles(sys.key());
        List<String> serverBios = serverBiosFiles(null, sys);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("systemKey", sys.key());
        out.put("imported", name);
        out.put("files", localBios);
        out.put("cached", cachedBiosFiles(sys.key()));
        out.put("serverBios", serverBios);
        out.put("biosSources", biosSourcesJson(localBios, serverBios));
        return out;
    }

    private Map<String, Object> deleteBiosLocal(Map<String, String> query) {
        String systemKey = str(query.get("systemKey"));
        if (systemKey.isEmpty()) {
            throw UiException.badRequest("SYSTEM_REQUIRED", "缺少 systemKey");
        }
        SystemDef sys = hub.catalog().find(systemKey);
        if (sys == null) {
            throw UiException.notFound("UNKNOWN_SYSTEM", "未知系统：" + systemKey);
        }
        String name = safeBiosName(query.get("name"));
        if (name == null) {
            throw UiException.badRequest("INVALID_FILE_NAME", "无效的 BIOS 文件名");
        }
        BiosCache cache = new BiosCache(hub.paths());
        Path target = cache.listCached(sys.key()).get(name.toLowerCase(Locale.ROOT));
        if (target == null) {
            throw UiException.notFound("BIOS_NOT_FOUND", "本机未导入该 BIOS 文件：" + name);
        }
        try {
            Files.deleteIfExists(target);
        } catch (IOException e) {
            throw new UiException(500, "BIOS_DELETE_FAILED", "删除 BIOS 失败：" + e.getMessage());
        }
        List<String> localBios = localBiosFiles(sys.key());
        List<String> serverBios = serverBiosFiles(null, sys);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("systemKey", sys.key());
        out.put("name", name);
        out.put("removed", true);
        out.put("files", localBios);
        out.put("cached", cachedBiosFiles(sys.key()));
        out.put("serverBios", serverBios);
        out.put("biosSources", biosSourcesJson(localBios, serverBios));
        return out;
    }

    private List<String> cachedBiosFiles(String systemKey) {
        List<String> names = new ArrayList<>();
        for (Path p : new BiosCache(hub.paths()).listCached(systemKey).values()) {
            names.add(p.getFileName().toString());
        }
        return names;
    }

    /** Sanitize a client-supplied BIOS file name; returns {@code null} when nothing usable is left. */
    private static String safeBiosName(String raw) {
        if (raw == null) {
            return null;
        }
        String name = raw.trim().replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == '<' || c == '>' || c == ':' || c == '"' || c == '|' || c == '?' || c == '*') {
                continue;
            }
            sb.append(c);
        }
        name = sb.toString().trim();
        while (name.endsWith(".") || name.endsWith(" ")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return null;
        }
        if (name.length() > 200) {
            name = name.substring(0, 200).trim();
        }
        return name.isEmpty() ? null : name;
    }

    private static byte[] readBodyLimited(HttpExchange ex, long limit) throws IOException {
        String cl = ex.getRequestHeaders().getFirst("Content-Length");
        if (cl != null && !cl.isBlank()) {
            try {
                if (Long.parseLong(cl.trim()) > limit) {
                    throw payloadTooLarge(limit);
                }
            } catch (NumberFormatException ignored) {
                // fall through to the streaming limit
            }
        }
        try (InputStream in = ex.getRequestBody();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > limit) {
                    throw payloadTooLarge(limit);
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static UiException payloadTooLarge(long limit) {
        return new UiException(413, "PAYLOAD_TOO_LARGE", "文件过大（上限 " + (limit / (1024 * 1024)) + " MB）");
    }

    private List<String> localBiosFiles(String systemKey) {
        LinkedHashMap<String, String> names = new LinkedHashMap<>();
        BiosCache cache = new BiosCache(hub.paths());
        for (Map.Entry<String, Path> e : cache.listCached(systemKey).entrySet()) {
            names.putIfAbsent(e.getKey(), e.getValue().getFileName().toString());
        }
        RetroArchInstall install = hub.launchManager().resolveInstall();
        if (install != null && install.systemDir() != null) {
            for (Map.Entry<String, Path> e : BiosCache.scanDir(install.systemDir()).entrySet()) {
                names.putIfAbsent(e.getKey(), e.getValue().getFileName().toString());
            }
        }
        return new ArrayList<>(names.values());
    }

    /**
     * BIOS files the paired FK server can provide for a platform (or, without a platform, the union
     * over every FK platform bound to the catalog system). Only installed entries carrying a
     * downloadable file id are reported because those are the ones launch can fetch automatically.
     * Listings are cached briefly and any FK failure degrades silently to an empty list.
     */
    private List<String> serverBiosFiles(Long platformId, SystemDef sys) {
        FkClient client = hub.fkLink().client().orElse(null);
        if (client == null) {
            return List.of();
        }
        String cacheKey = platformId != null ? "p:" + platformId : "s:" + sys.key();
        long now = System.currentTimeMillis();
        ServerBiosListing cached = serverBiosCache.get(cacheKey);
        if (cached != null && now - cached.fetchedAt() < FK_BIOS_CACHE_MILLIS) {
            return cached.names();
        }
        List<String> names = new ArrayList<>();
        try {
            if (platformId != null) {
                collectServerBios(client.platformBios(platformId), names);
            } else if (sys.fkSystemIds() != null && !sys.fkSystemIds().isEmpty()) {
                Set<Long> ids = new HashSet<>(sys.fkSystemIds());
                for (Platform p : client.platforms()) {
                    if (p == null || p.id() == null || p.systemId() == null) {
                        continue;
                    }
                    if (!ids.contains(p.systemId().longValue())) {
                        continue;
                    }
                    try {
                        collectServerBios(client.platformBios(p.id()), names);
                    } catch (FkSdkException e) {
                        // Skip a single unavailable platform listing; keep the remaining ones.
                    }
                }
            }
        } catch (FkSdkException e) {
            // FK unreachable or endpoint missing: degrade to no server listing.
        } catch (RuntimeException e) {
            // Never let a listing quirk break the resolve/local BIOS endpoints.
        }
        List<String> result = List.copyOf(names);
        serverBiosCache.put(cacheKey, new ServerBiosListing(result, now));
        return result;
    }

    private static void collectServerBios(PlatformBios bios, List<String> out) {
        if (bios == null || bios.entries() == null) {
            return;
        }
        for (BiosEntry entry : bios.entries()) {
            if (entry == null || !Boolean.TRUE.equals(entry.installed())) {
                continue;
            }
            String file = nonBlank(entry.file());
            if (file.isEmpty() || nonBlank(entry.fileId()).isEmpty()) {
                continue;
            }
            boolean exists = false;
            for (String existing : out) {
                if (existing.equalsIgnoreCase(file)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                out.add(file);
            }
        }
    }

    /** Merge local and FK server BIOS names into {@code lowercased name -> {name, local, server}}. */
    private static Map<String, Object> biosSourcesJson(List<String> local, List<String> server) {
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        if (local != null) {
            for (String raw : local) {
                String name = nonBlank(raw);
                if (name.isEmpty()) {
                    continue;
                }
                String key = name.toLowerCase(Locale.ROOT);
                Map<String, Object> entry = merged.get(key);
                if (entry == null) {
                    entry = new LinkedHashMap<>();
                    entry.put("name", name);
                    entry.put("local", false);
                    entry.put("server", false);
                    merged.put(key, entry);
                }
                entry.put("local", true);
            }
        }
        if (server != null) {
            for (String raw : server) {
                String name = nonBlank(raw);
                if (name.isEmpty()) {
                    continue;
                }
                String key = name.toLowerCase(Locale.ROOT);
                Map<String, Object> entry = merged.get(key);
                if (entry == null) {
                    entry = new LinkedHashMap<>();
                    entry.put("name", name);
                    entry.put("local", false);
                    entry.put("server", false);
                    merged.put(key, entry);
                }
                entry.put("server", true);
            }
        }
        return new LinkedHashMap<>(merged);
    }

    private static String defaultBiosValue(BiosGroup g) {
        String type = g.type() == null ? "" : g.type().trim().toLowerCase(Locale.ROOT);
        if ("one".equals(type)) {
            return nonBlank(str(g.defaultFile()));
        }
        if ("profile".equals(type)) {
            return nonBlank(str(g.defaultProfile()));
        }
        return "";
    }

    // ------------------------------------------------------------------ launch endpoints

    private void postLaunch(HttpExchange ex) throws IOException {
        JsonNode body = readJsonBody(ex);
        JsonNode gid = body.get("gameId");
        if (gid == null || gid.isNull() || !(gid.isNumber() || gid.asText("").matches("\\d+"))) {
            throw UiException.badRequest("GAME_ID_REQUIRED", "缺少 gameId");
        }
        long gameId = gid.isNumber() ? gid.asLong() : Long.parseLong(gid.asText());
        String version = body.hasNonNull("version") ? body.get("version").asText("").trim() : "";
        launch.startFkGame(gameId, version.isEmpty() ? null : version);
        sendJson(ex, 202, Map.of("accepted", true));
    }

    private void postLaunchLocal(HttpExchange ex) throws IOException {
        JsonNode body = readJsonBody(ex);
        String source = str(body.path("source").asText("")).toLowerCase(Locale.ROOT);
        String id = str(body.path("id").asText(""));
        if ("steam".equals(source)) {
            if (!id.matches("\\d+")) {
                throw UiException.badRequest("INVALID_APP_ID", "无效的 Steam 游戏 ID");
            }
            String name = localGames.steamGameName(id);
            launch.startSteam(id, name);
            sendJson(ex, 202, Map.of("accepted", true));
            return;
        }
        if ("local".equals(source)) {
            LocalGamesService.LocalGame game = localGames.find(id);
            if (game == null) {
                throw UiException.notFound("LOCAL_GAME_NOT_FOUND", "本地游戏不存在");
            }
            launch.startLocal(game);
            sendJson(ex, 202, Map.of("accepted", true));
            return;
        }
        throw UiException.badRequest("INVALID_SOURCE", "source 必须是 steam 或 local");
    }

    // ------------------------------------------------------------------ local games endpoints

    private Map<String, Object> localGamesJson() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (LocalGamesService.LocalGame g : localGames.list()) {
            list.add(localGameJson(g));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("games", list);
        return out;
    }

    private Map<String, Object> localGameJson(LocalGamesService.LocalGame g) {
        Map<String, Object> m = new LinkedHashMap<>();
        String id = str(g.id);
        String cover = str(g.cover);
        String coverUrl = "";
        if (cover.startsWith("http://") || cover.startsWith("https://")) {
            coverUrl = cover;
        } else if (!cover.isEmpty() && localGames.coverFile(id) != null) {
            coverUrl = "/api/local/games/" + id + "/cover";
        }
        m.put("id", id);
        m.put("name", str(g.name));
        m.put("command", str(g.command));
        m.put("args", str(g.args));
        m.put("workingDir", str(g.workingDir));
        m.put("systemKey", str(g.systemKey));
        m.put("cover", cover);
        m.put("coverUrl", coverUrl);
        m.put("hasCover", !coverUrl.isEmpty());
        return m;
    }

    private void postLocalGame(HttpExchange ex) throws IOException {
        JsonNode body = readJsonBody(ex);
        if (!body.isObject()) {
            throw UiException.badRequest("INVALID_LOCAL_GAME", "本地游戏必须是 JSON 对象");
        }
        LocalGamesService.LocalGame g = new LocalGamesService.LocalGame();
        g.id = body.path("id").asText("");
        g.name = body.path("name").asText("");
        g.command = body.path("command").asText("");
        g.args = body.path("args").asText("");
        g.workingDir = body.path("workingDir").asText("");
        g.systemKey = body.path("systemKey").asText("");
        g.cover = body.path("cover").asText("");
        LocalGamesService.LocalGame saved;
        try {
            saved = localGames.save(g);
        } catch (IllegalArgumentException e) {
            throw UiException.badRequest("INVALID_LOCAL_GAME", e.getMessage());
        }
        events.publish("local", localGamesJson());
        sendJson(ex, 200, Map.of("game", localGameJson(saved)));
    }

    // ------------------------------------------------------------------ shared helpers

    private static Map<String, Object> biosGroupJson(BiosGroup g) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", g.id());
        m.put("type", g.type());
        m.put("title", g.title());
        m.put("required", g.required());
        m.put("defaultFile", str(g.defaultFile()));
        m.put("defaultProfile", str(g.defaultProfile()));
        m.put("items", g.items() == null ? List.of() : g.items());
        m.put("optionalItems", g.optionalItems() == null ? List.of() : g.optionalItems());
        m.put("allowCustom", g.allowCustom());
        m.put("customExtensions", g.customExtensions() == null ? List.of() : g.customExtensions());
        List<Map<String, Object>> profiles = new ArrayList<>();
        for (BiosProfile p : safeList(g.profiles())) {
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("id", p.id());
            pm.put("title", p.title());
            pm.put("items", p.items() == null ? List.of() : p.items());
            pm.put("optionalItems", p.optionalItems() == null ? List.of() : p.optionalItems());
            pm.put("options", p.options() == null ? Map.of() : p.options());
            profiles.add(pm);
        }
        m.put("profiles", profiles);
        m.put("options", g.options() == null ? Map.of() : g.options());
        return m;
    }

    private static List<Map<String, Object>> biosSpecsJson(List<BiosSpec> specs) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (BiosSpec s : safeList(specs)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("file", s.file());
            m.put("desc", s.desc());
            m.put("requirement", s.requirement());
            m.put("md5", s.md5());
            m.put("region", s.region());
            m.put("alias", s.alias());
            m.put("coreOnly", s.coreOnly());
            list.add(m);
        }
        return list;
    }

    private static String layerCore(LaunchProfile.Layer layer) {
        return layer == null || layer.getCore() == null ? "" : layer.getCore().trim();
    }

    private static String layerArgs(LaunchProfile.Layer layer) {
        return layer == null || layer.getExtraArgs() == null ? "" : layer.getExtraArgs().trim();
    }

    private static String norm(String coreId) {
        return SystemCatalog.normalizeCoreId(coreId).replace('-', '_');
    }

    private LaunchProfile loadProfileSafe() {
        try {
            return LaunchProfile.load(hub.paths().launchProfileFile());
        } catch (IllegalArgumentException e) {
            return new LaunchProfile();
        }
    }

    private FkClient requireClient() {
        FkClient client = hub.fkLink().client().orElse(null);
        if (client == null) {
            throw new UiException(503, "FK_NOT_CONNECTED", "尚未连接 Frontend-Killer，请先在环境设置中完成 FK 对接");
        }
        return client;
    }

    private static List<String> splitSystems(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String part : raw.split(",")) {
            String s = part.trim();
            if (!s.isEmpty() && !out.contains(s)) {
                out.add(s);
            }
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String nonBlank(String s) {
        return s == null ? "" : s.trim();
    }

    private static <T> List<T> safeList(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static long parseLong(String value, String label) {
        if (value == null || value.isBlank()) {
            throw UiException.badRequest("BAD_REQUEST", label + " 不能为空");
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw UiException.badRequest("BAD_REQUEST", label + " 必须是数字");
        }
    }

    private static Long optLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw UiException.badRequest("BAD_REQUEST", "参数必须是数字：" + value);
        }
    }

    private static int parseIntDefault(String value, int fallback, int min, int max) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            int n = Integer.parseInt(value.trim());
            return Math.max(min, Math.min(max, n));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private JsonNode readJsonBody(HttpExchange ex) throws IOException {
        byte[] bytes = ex.getRequestBody().readAllBytes();
        if (bytes.length == 0) {
            throw UiException.badRequest("EMPTY_BODY", "请求体为空");
        }
        try {
            return mapper.readTree(bytes);
        } catch (JsonProcessingException e) {
            throw UiException.badRequest("INVALID_JSON", "JSON 解析失败：" + e.getOriginalMessage());
        }
    }

    private void sendJson(HttpExchange ex, int status, Object data) throws IOException {
        byte[] body = mapper.writeValueAsBytes(data);
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", "application/json; charset=utf-8");
        h.set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }

    private void sendError(HttpExchange ex, int status, String code, String message) {
        try {
            if (ex.getResponseCode() != -1) {
                return;
            }
        } catch (RuntimeException e) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message == null ? "" : message);
        body.put("code", code == null || code.isBlank() ? "ERROR" : code);
        try {
            sendJson(ex, status, body);
        } catch (IOException ignored) {
            // headers already sent or client went away
        }
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                out.put(URLDecoder.decode(key, StandardCharsets.UTF_8), URLDecoder.decode(value, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignored) {
                // skip malformed parameter
            }
        }
        return out;
    }
}

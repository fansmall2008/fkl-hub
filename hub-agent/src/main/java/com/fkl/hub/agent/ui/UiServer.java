package com.fkl.hub.agent.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.fk.FkAgentLink;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Loopback HTTP + SSE server backing the big-screen mode v2 UI.
 *
 * <p>Security model: the server binds {@code 127.0.0.1} on an ephemeral port with a random
 * per-process token. The token can be supplied once through {@code /?token=<token>} (which sets an
 * HttpOnly {@code fkl_hub_token} cookie), or on every request via the same cookie, the
 * {@code X-Hub-Token} header or the {@code token} query parameter. Requests with a foreign
 * {@code Host} header are rejected to defeat DNS rebinding.</p>
 *
 * <p>Routing: {@code /api/events} is the SSE stream, other {@code /api/*} requests go to
 * {@link UiApi}, everything else is served from the classpath under {@code /web}.</p>
 */
public final class UiServer implements AutoCloseable {

    public static final String COOKIE_NAME = "fkl_hub_token";
    public static final String TOKEN_HEADER = "X-Hub-Token";

    private final HubAgent hub;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpServer server;
    private final ExecutorService executor;
    private final ScheduledExecutorService pinger;
    private final String token;
    private final UiEventBus events;
    private final ThemeService themes;
    private final LocalGamesService localGames;
    private final LaunchCoordinator launch;
    private final UiApi api;
    private volatile boolean started;
    private volatile boolean closed;
    private final FkAgentLink.Listener fkListener;

    public UiServer(HubAgent hub) throws IOException {
        this.hub = hub;
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        this.executor = Executors.newCachedThreadPool(daemonFactory("fkl-hub-ui-"));
        this.pinger = Executors.newSingleThreadScheduledExecutor(daemonFactory("fkl-hub-ui-ping-"));
        this.token = newToken();
        this.events = new UiEventBus(mapper);
        this.themes = new ThemeService(hub.paths());
        this.localGames = new LocalGamesService(hub.paths());
        this.launch = new LaunchCoordinator(hub, events, localGames);
        this.api = new UiApi(hub, themes, localGames, launch, events, mapper);
        this.fkListener = status -> {
            if (!closed) {
                events.publish("state", api.stateJson());
            }
        };
        this.server.setExecutor(executor);
        this.server.createContext("/", this::handle);
    }

    /** Start accepting requests and listening to FK link / launch changes. */
    public synchronized void start() {
        if (started || closed) {
            return;
        }
        server.start();
        started = true;
        hub.fkLink().addListener(fkListener);
        pinger.scheduleWithFixedDelay(events::ping, 15, 15, TimeUnit.SECONDS);
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public String token() {
        return token;
    }

    /** Base URL without credentials: {@code http://127.0.0.1:<port>}. */
    public String baseUrl() {
        return "http://127.0.0.1:" + port();
    }

    /** Full entry URL including the one-time access token. */
    public String url() {
        return baseUrl() + "/?token=" + token;
    }

    /** URL of a static page under {@code /web} carrying the access token query parameter. */
    public String pageUrl(String path) {
        String p = path == null || path.isBlank() ? "/" : path.trim();
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        return baseUrl() + p + "?token=" + token;
    }

    public UiEventBus events() {
        return events;
    }

    public ThemeService themes() {
        return themes;
    }

    public LocalGamesService localGames() {
        return localGames;
    }

    public LaunchCoordinator launch() {
        return launch;
    }

    public UiApi api() {
        return api;
    }

    @Override
    public void close() {
        boolean wasStarted;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            wasStarted = started;
            started = false;
        }
        if (wasStarted) {
            hub.fkLink().removeListener(fkListener);
        }
        pinger.shutdownNow();
        events.closeAll();
        if (wasStarted) {
            server.stop(0);
        }
        executor.shutdownNow();
        launch.close();
    }

    // ------------------------------------------------------------------ request handling

    private void handle(HttpExchange ex) throws IOException {
        boolean sse = false;
        try {
            if (!allowedHost(ex)) {
                sendText(ex, 403, "Forbidden host");
                return;
            }
            String path = ex.getRequestURI().getPath();
            if (path == null || path.isEmpty()) {
                path = "/";
            }
            if (!authorized(ex, path)) {
                if (path.startsWith("/api/")) {
                    sendJsonError(ex, 401, "UNAUTHORIZED", "缺少或无效的访问令牌");
                } else {
                    sendText(ex, 401, "Unauthorized: 请通过大屏模式启动器打开本页面");
                }
                return;
            }
            if ("/api/events".equals(path)) {
                sse = true;
                handleEvents(ex);
                return;
            }
            if (path.startsWith("/api/")) {
                api.handle(ex);
                return;
            }
            serveStatic(ex, path);
        } catch (Exception e) {
            if (!sse) {
                try {
                    sendText(ex, 500, "Internal error");
                } catch (IOException ignored) {
                    // response already started
                }
            }
        }
    }

    private void handleEvents(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJsonError(ex, 405, "METHOD_NOT_ALLOWED", "仅支持 GET");
            return;
        }
        UiEventBus.Client client = events.register(ex);
        events.send(client, "state", api.stateJson());
        events.send(client, "config", api.configJson());
        events.send(client, "launch", launch.statusJson());
    }

    private boolean authorized(HttpExchange ex, String path) {
        String tokenParam = queryParam(ex.getRequestURI().getRawQuery(), "token");
        if (tokenParam != null && constantEquals(token, tokenParam)) {
            ex.getResponseHeaders().add("Set-Cookie",
                    COOKIE_NAME + "=" + token + "; Path=/; HttpOnly; SameSite=Strict");
            return true;
        }
        String header = ex.getRequestHeaders().getFirst(TOKEN_HEADER);
        if (header != null && constantEquals(token, header.trim())) {
            return true;
        }
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies != null) {
            for (String headerValue : cookies) {
                if (headerValue == null) {
                    continue;
                }
                for (String part : headerValue.split(";")) {
                    String kv = part.trim();
                    int eq = kv.indexOf('=');
                    if (eq > 0 && COOKIE_NAME.equals(kv.substring(0, eq).trim())
                            && constantEquals(token, kv.substring(eq + 1).trim())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean allowedHost(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        if (host == null || host.isBlank()) {
            return true;
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            String addr = end > 0 ? h.substring(1, end) : h;
            return "::1".equals(addr) || "0:0:0:0:0:0:0:1".equals(addr);
        }
        int colon = h.indexOf(':');
        String name = colon >= 0 ? h.substring(0, colon) : h;
        return "127.0.0.1".equals(name) || "localhost".equals(name);
    }

    private void serveStatic(HttpExchange ex, String path) throws IOException {
        String method = ex.getRequestMethod();
        boolean head = "HEAD".equalsIgnoreCase(method);
        if (!head && !"GET".equalsIgnoreCase(method)) {
            sendText(ex, 405, "Method Not Allowed");
            return;
        }
        String p = path;
        if (p.isEmpty() || "/".equals(p)) {
            p = "/index.html";
        }
        if (p.contains("..") || p.contains("\\") || p.contains("\0")) {
            sendText(ex, 404, "Not Found");
            return;
        }
        byte[] body;
        try (InputStream in = UiServer.class.getResourceAsStream("/web" + p)) {
            if (in == null) {
                sendText(ex, 404, "Not Found");
                return;
            }
            body = in.readAllBytes();
        }
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", ThemeService.contentTypeFor(p));
        h.set("Cache-Control", "no-cache");
        if (head || body.length == 0) {
            ex.sendResponseHeaders(200, -1);
            ex.close();
            return;
        }
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }

    // ------------------------------------------------------------------ small helpers

    private void sendText(HttpExchange ex, int status, String message) throws IOException {
        byte[] body = (message == null ? "" : message).getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", "text/plain; charset=utf-8");
        h.set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }

    private void sendJsonError(HttpExchange ex, int status, String code, String message) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message == null ? "" : message);
        body.put("code", code);
        byte[] bytes = mapper.writeValueAsBytes(body);
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", "application/json; charset=utf-8");
        h.set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static boolean constantEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String queryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                if (key.equals(URLDecoder.decode(k, StandardCharsets.UTF_8))) {
                    return URLDecoder.decode(v, StandardCharsets.UTF_8);
                }
            } catch (IllegalArgumentException ignored) {
                // skip malformed pair
            }
        }
        return null;
    }

    private static ThreadFactory daemonFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + counter.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}

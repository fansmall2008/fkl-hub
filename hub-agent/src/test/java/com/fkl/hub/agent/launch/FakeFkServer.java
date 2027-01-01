package com.fkl.hub.agent.launch;

import com.fkl.sdk.FkClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Minimal mock of the FK Agent API used by the launch tests. */
final class FakeFkServer implements AutoCloseable {

    static final String TOKEN = "fka_" + "b".repeat(64);

    private final HttpServer server;
    private final String baseUrl;
    final Map<String, byte[]> files = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> fileHits = new ConcurrentHashMap<>();

    volatile String gameJson = "{\"success\":true,\"game\":{\"id\":101,\"gameId\":\"g101\",\"name\":\"Test Game\","
            + "\"platformId\":3,\"platformName\":\"Sony PlayStation\",\"systemKey\":\"psx\","
            + "\"fileName\":\"game.cue\",\"multiFile\":false,\"versions\":[]}}";
    volatile String manifestJson = "{\"success\":true,\"gameId\":101,\"version\":\"\",\"versionLabel\":\"Original\","
            + "\"multiFile\":false,\"files\":[{\"fileId\":\"f-rom\",\"role\":\"main\",\"fileName\":\"game.cue\","
            + "\"relativePath\":\"game.cue\",\"sizeBytes\":4,\"modifiedAt\":1700000000000,\"md5\":null,\"crc32\":null}]}";
    volatile String biosJson = "{\"success\":true,\"platformId\":3,\"systemKey\":\"psx\",\"hasBiosTable\":true,"
            + "\"biosRequiredSatisfied\":true,\"missingRequired\":[],\"entries\":[]}";
    volatile int gameStatus = 200;
    volatile int biosStatus = 200;
    volatile String lastVersionQuery;

    FakeFkServer() throws IOException {
        files.put("f-rom", "ROM!".getBytes(StandardCharsets.UTF_8));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fkl-hub-test-fk-files");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    String baseUrl() {
        return baseUrl;
    }

    FkClient client() {
        return FkClient.builder().baseUrl(baseUrl).token(TOKEN).build();
    }

    void setGame(long id, String name, long platformId, String systemKey) {
        setGame(id, name, platformId, null, systemKey);
    }

    void setGame(long id, String name, long platformId, Long systemId, String systemKey) {
        gameJson = "{\"success\":true,\"game\":{\"id\":" + id + ",\"gameId\":\"g" + id
                + "\",\"name\":\"" + name + "\",\"platformId\":" + platformId
                + ",\"platformName\":\"Platform\",\"systemId\":" + systemId
                + ",\"systemKey\":\"" + systemKey
                + "\",\"fileName\":\"game.cue\",\"multiFile\":false,\"versions\":[]}}";
    }

    int hits(String fileId) {
        AtomicInteger counter = fileHits.get(fileId);
        return counter == null ? 0 : counter.get();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        exchange.getRequestBody().readAllBytes();
        if ("GET".equals(method) && path.matches("/api/agent/v1/games/\\d+")) {
            if (gameStatus == 200) {
                respond(exchange, 200, gameJson);
            } else {
                respond(exchange, gameStatus,
                        "{\"success\":false,\"code\":\"GAME_NOT_FOUND\",\"message\":\"game not found\"}");
            }
            return;
        }
        if ("GET".equals(method) && path.matches("/api/agent/v1/games/\\d+/files")) {
            lastVersionQuery = exchange.getRequestURI().getQuery();
            respond(exchange, 200, manifestJson);
            return;
        }
        if ("GET".equals(method) && path.matches("/api/agent/v1/platforms/\\d+/bios")) {
            if (biosStatus == 200) {
                respond(exchange, 200, biosJson);
            } else {
                respond(exchange, biosStatus,
                        "{\"success\":false,\"code\":\"PLATFORM_NOT_FOUND\",\"message\":\"no such platform\"}");
            }
            return;
        }
        if ("GET".equals(method) && path.startsWith("/api/agent/v1/files/")) {
            String fileId = path.substring("/api/agent/v1/files/".length());
            fileHits.computeIfAbsent(fileId, k -> new AtomicInteger()).incrementAndGet();
            byte[] data = files.get(fileId);
            if (data == null) {
                respond(exchange, 404, "{\"success\":false,\"code\":\"FILE_NOT_FOUND\",\"message\":\"missing\"}");
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            exchange.getResponseHeaders().set("ETag", "\"etag-" + fileId + "\"");
            exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + fileId + "\"");
            exchange.sendResponseHeaders(200, data.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(data);
            }
            return;
        }
        respond(exchange, 404, "{\"success\":false,\"code\":\"NOT_FOUND\",\"message\":\"not found\"}");
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}

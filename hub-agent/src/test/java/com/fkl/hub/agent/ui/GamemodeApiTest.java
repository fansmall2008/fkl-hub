package com.fkl.hub.agent.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.fk.FkAgentLink;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End-to-end coverage of the game-mode endpoints served by {@link UiApi} through {@link UiServer}. */
class GamemodeApiTest {

    private static final String FK_TOKEN = "fka_" + "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @TempDir
    Path tempDir;

    private HubAgent agent;
    private UiServer server;
    private Path home;

    private void start() throws Exception {
        home = tempDir.resolve("home");
        agent = HubAgent.open(home);
        server = agent.uiServer();
    }

    @AfterEach
    void tearDown() {
        if (agent != null) {
            agent.close();
        }
    }

    private HttpResponse<String> request(String method, String pathAndQuery, String body, String contentType)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(server.baseUrl() + pathAndQuery))
                .header("X-Hub-Token", server.token());
        if (body == null) {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            b.method(method, HttpRequest.BodyPublishers.ofString(body));
            if (contentType != null) {
                b.header("Content-Type", contentType);
            }
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> json(String method, String pathAndQuery, String body) throws Exception {
        return request(method, pathAndQuery, body, "application/json");
    }

    private JsonNode parse(HttpResponse<String> response) throws Exception {
        return mapper.readTree(response.body());
    }

    @Test
    void profileScopeEndpointReplacesAndClearsLayers() throws Exception {
        start();

        HttpResponse<String> put = json("PUT", "/api/profile/scope?scope=system&key=nes",
                "{\"core\":\"fceumm\",\"fullscreen\":false,\"extraArgs\":\"--test\",\"bios\":{\"main\":\"a.bin\"}}");
        assertEquals(200, put.statusCode(), put.body());
        JsonNode profile = parse(put).path("profile");
        assertEquals("fceumm", profile.path("systems").path("nes").path("core").asText());
        assertFalse(profile.path("systems").path("nes").path("fullscreen").asBoolean(true));
        assertEquals("--test", profile.path("systems").path("nes").path("extraArgs").asText());
        assertEquals("a.bin", profile.path("systems").path("nes").path("bios").path("main").asText());
        assertTrue(Files.isRegularFile(home.resolve("launch-profile.json")));

        assertEquals(200, json("PUT", "/api/profile/scope?scope=platform&key=12",
                "{\"core\":\"nestopia\"}").statusCode());
        assertEquals(200, json("PUT", "/api/profile/scope?scope=game&key=34",
                "{\"fullscreen\":true}").statusCode());

        JsonNode stored = parse(json("GET", "/api/profile", null)).path("profile");
        assertEquals("nestopia", stored.path("platforms").path("12").path("core").asText());
        assertTrue(stored.path("games").path("34").path("fullscreen").asBoolean(false));

        HttpResponse<String> cleared = json("PUT", "/api/profile/scope?scope=system&key=nes", "{\"clear\":true}");
        assertEquals(200, cleared.statusCode(), cleared.body());
        assertTrue(parse(cleared).path("profile").path("systems").path("nes").isMissingNode());

        HttpResponse<String> badScope = json("PUT", "/api/profile/scope?scope=nope&key=1", "{}");
        assertEquals(400, badScope.statusCode());
        assertEquals("INVALID_SCOPE", parse(badScope).path("code").asText());

        HttpResponse<String> unknown = json("PUT", "/api/profile/scope?scope=system&key=nope", "{}");
        assertEquals(404, unknown.statusCode());
        assertEquals("UNKNOWN_SYSTEM", parse(unknown).path("code").asText());
    }

    @Test
    void localBiosImportListAndDelete() throws Exception {
        start();
        byte[] data = "BIOS-DATA".getBytes(StandardCharsets.UTF_8);
        String q = "?systemKey=nes&name=" + URLEncoder.encode("my bios.bin", StandardCharsets.UTF_8);

        HttpRequest.Builder importReq = HttpRequest.newBuilder(
                        URI.create(server.baseUrl() + "/api/bios/local/import" + q))
                .header("X-Hub-Token", server.token())
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(data));
        HttpResponse<String> imported = http.send(importReq.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, imported.statusCode(), imported.body());
        JsonNode imp = parse(imported);
        assertEquals("my bios.bin", imp.path("imported").asText());
        assertTrue(imp.path("cached").toString().contains("my bios.bin"), imported.body());
        assertTrue(imp.path("files").toString().contains("my bios.bin"), imported.body());
        Path saved = home.resolve("cache").resolve("bios").resolve("nes").resolve("my bios.bin");
        assertTrue(Files.isRegularFile(saved));
        assertArrayEquals(data, Files.readAllBytes(saved));

        HttpResponse<String> listed = request("GET", "/api/bios/local?systemKey=nes", null, null);
        assertEquals(200, listed.statusCode(), listed.body());
        assertEquals("nes", parse(listed).path("systemKey").asText());
        assertTrue(parse(listed).path("cached").toString().contains("my bios.bin"));

        HttpResponse<String> deleted = request("DELETE", "/api/bios/local" + q, null, null);
        assertEquals(200, deleted.statusCode(), deleted.body());
        assertTrue(parse(deleted).path("removed").asBoolean(false));
        assertFalse(Files.exists(saved));

        HttpResponse<String> missing = request("DELETE", "/api/bios/local" + q, null, null);
        assertEquals(404, missing.statusCode());
        assertEquals("BIOS_NOT_FOUND", parse(missing).path("code").asText());
    }

    @Test
    void biosImportSanitizesTraversalNames() throws Exception {
        start();
        String q = "?systemKey=nes&name=" + URLEncoder.encode("../../evil.bin", StandardCharsets.UTF_8);
        HttpRequest.Builder req = HttpRequest.newBuilder(
                        URI.create(server.baseUrl() + "/api/bios/local/import" + q))
                .header("X-Hub-Token", server.token())
                .POST(HttpRequest.BodyPublishers.ofByteArray("X".getBytes(StandardCharsets.UTF_8)));
        HttpResponse<String> imported = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, imported.statusCode(), imported.body());
        assertEquals("evil.bin", parse(imported).path("imported").asText());
        assertTrue(Files.isRegularFile(home.resolve("cache").resolve("bios").resolve("nes").resolve("evil.bin")));
        assertFalse(Files.exists(home.resolve("evil.bin")));
        assertFalse(Files.exists(tempDir.resolve("evil.bin")));
    }

    @Test
    void platformSystemOverridesPersistAndValidate() throws Exception {
        start();

        HttpResponse<String> set = json("PUT", "/api/platform-systems",
                "{\"platformId\":5,\"systemKey\":\"nes\"}");
        assertEquals(200, set.statusCode(), set.body());
        assertEquals("nes", parse(set).path("overrides").path("5").asText());
        assertTrue(Files.isRegularFile(home.resolve("platform-systems.json")));

        JsonNode got = parse(json("GET", "/api/platform-systems", null));
        assertEquals("nes", got.path("overrides").path("5").asText());

        HttpResponse<String> cleared = json("PUT", "/api/platform-systems",
                "{\"platformId\":5,\"systemKey\":\"\"}");
        assertEquals(200, cleared.statusCode(), cleared.body());
        assertTrue(parse(cleared).path("overrides").isEmpty());

        HttpResponse<String> unsupported = json("PUT", "/api/platform-systems",
                "{\"platformId\":5,\"systemKey\":\"mame\"}");
        assertEquals(400, unsupported.statusCode());
        assertEquals("UNSUPPORTED_SYSTEM", parse(unsupported).path("code").asText());

        HttpResponse<String> unknown = json("PUT", "/api/platform-systems",
                "{\"platformId\":5,\"systemKey\":\"nope\"}");
        assertEquals(404, unknown.statusCode());
        assertEquals("UNKNOWN_SYSTEM", parse(unknown).path("code").asText());
    }

    @Test
    void biosEndpointsReportLocalOnlySourcesWithoutFk() throws Exception {
        start();
        String q = "?systemKey=nes&name=" + URLEncoder.encode("my bios.bin", StandardCharsets.UTF_8);
        HttpRequest.Builder importReq = HttpRequest.newBuilder(
                        URI.create(server.baseUrl() + "/api/bios/local/import" + q))
                .header("X-Hub-Token", server.token())
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray("BIOS".getBytes(StandardCharsets.UTF_8)));
        HttpResponse<String> imported = http.send(importReq.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, imported.statusCode(), imported.body());
        JsonNode imp = parse(imported);
        assertTrue(imp.path("serverBios").isArray(), imported.body());
        assertEquals(0, imp.path("serverBios").size(), imported.body());
        JsonNode src = imp.path("biosSources").path("my bios.bin");
        assertTrue(src.path("local").asBoolean(false), imported.body());
        assertFalse(src.path("server").asBoolean(true), imported.body());
        assertEquals("my bios.bin", src.path("name").asText());

        HttpResponse<String> listed = request("GET", "/api/bios/local?systemKey=nes", null, null);
        assertEquals(200, listed.statusCode(), listed.body());
        JsonNode local = parse(listed);
        assertTrue(local.path("serverBios").isArray());
        assertEquals(0, local.path("serverBios").size());
        assertTrue(local.path("biosSources").path("my bios.bin").path("local").asBoolean(false));
        assertFalse(local.path("biosSources").path("my bios.bin").path("server").asBoolean(true));

        HttpResponse<String> resolved = request("GET", "/api/resolve?systemKey=nes", null, null);
        assertEquals(200, resolved.statusCode(), resolved.body());
        JsonNode res = parse(resolved);
        assertTrue(res.path("availableBios").toString().contains("my bios.bin"), resolved.body());
        assertTrue(res.path("serverBios").isArray());
        assertEquals(0, res.path("serverBios").size());
        assertTrue(res.path("biosSources").path("my bios.bin").path("local").asBoolean(false));
    }

    @Test
    void resolveAndLocalBiosMergeServerBiosFromFk() throws Exception {
        HttpServer fk = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fk.createContext("/", this::handleFakeFk);
        fk.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fkl-hub-test-fk-gamemode");
            t.setDaemon(true);
            return t;
        }));
        fk.start();
        try {
            String baseUrl = "http://127.0.0.1:" + fk.getAddress().getPort();
            home = tempDir.resolve("home-fk");
            agent = HubAgent.open(home);
            agent.config().setFkUrl(baseUrl);
            agent.config().save(home.resolve("hub.properties"));
            agent.start();
            agent.fkLink().pair("abcd2345");
            await(() -> agent.fkLink().status().state() == FkAgentLink.State.CONNECTED, 5000, "CONNECTED");
            server = agent.uiServer();

            // Platform-scoped resolve: only installed entries carrying a downloadable file id.
            HttpResponse<String> platformScoped = request("GET",
                    "/api/resolve?systemKey=nes&platformId=11", null, null);
            assertEquals(200, platformScoped.statusCode(), platformScoped.body());
            JsonNode ps = parse(platformScoped);
            assertEquals(2, ps.path("serverBios").size(), platformScoped.body());
            assertEquals("disksys.rom", ps.path("serverBios").get(0).asText());
            assertEquals("gamegenie.nes", ps.path("serverBios").get(1).asText());
            JsonNode serverOnly = ps.path("biosSources").path("disksys.rom");
            assertFalse(serverOnly.path("local").asBoolean(true));
            assertTrue(serverOnly.path("server").asBoolean(false));

            // System-scoped resolve aggregates every FK platform whose systemId maps to nes.
            HttpResponse<String> systemScoped = request("GET", "/api/resolve?systemKey=nes", null, null);
            assertEquals(200, systemScoped.statusCode(), systemScoped.body());
            JsonNode ss = parse(systemScoped);
            assertEquals(2, ss.path("serverBios").size(), systemScoped.body());
            assertTrue(ss.path("biosSources").path("gamegenie.nes").path("server").asBoolean(false));

            // Importing a file the server also offers reports both sources.
            String q = "?systemKey=nes&name=" + URLEncoder.encode("disksys.rom", StandardCharsets.UTF_8);
            HttpRequest.Builder importReq = HttpRequest.newBuilder(
                            URI.create(server.baseUrl() + "/api/bios/local/import" + q))
                    .header("X-Hub-Token", server.token())
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray("BIOS".getBytes(StandardCharsets.UTF_8)));
            HttpResponse<String> imported = http.send(importReq.build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, imported.statusCode(), imported.body());
            JsonNode both = parse(imported).path("biosSources").path("disksys.rom");
            assertTrue(both.path("local").asBoolean(false), imported.body());
            assertTrue(both.path("server").asBoolean(false), imported.body());

            HttpResponse<String> localListed = request("GET", "/api/bios/local?systemKey=nes", null, null);
            assertEquals(200, localListed.statusCode(), localListed.body());
            JsonNode local = parse(localListed);
            assertEquals(2, local.path("serverBios").size(), localListed.body());
            assertTrue(local.path("biosSources").path("gamegenie.nes").path("server").asBoolean(false));
            assertFalse(local.path("biosSources").path("gamegenie.nes").path("local").asBoolean(true));
        } finally {
            fk.stop(0);
        }
    }

    private void handleFakeFk(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        exchange.getRequestBody().readAllBytes();
        if ("POST".equals(method) && "/api/agent/v1/register".equals(path)) {
            respondJson(exchange, 200, "{\"success\":true,\"protocol\":\"v1\","
                    + "\"server\":{\"name\":\"Frontend-Killer\",\"version\":\"2.1\"},"
                    + "\"device\":{\"id\":\"dev_test01\",\"name\":\"测试设备\",\"createdAt\":\"2026-12-30T00:00:00Z\"},"
                    + "\"token\":\"" + FK_TOKEN + "\"}");
        } else if ("GET".equals(method) && "/api/agent/v1/meta".equals(path)) {
            respondJson(exchange, 200, "{\"success\":true,\"protocol\":\"v1\","
                    + "\"server\":{\"name\":\"Frontend-Killer\",\"version\":\"2.1\"},"
                    + "\"serviceEnabled\":true,"
                    + "\"capabilities\":[\"platforms\",\"bios\",\"heartbeat\"],"
                    + "\"libraryRevision\":\"rev1\",\"counts\":{\"platforms\":2,\"games\":10},"
                    + "\"serverTime\":1700000000000}");
        } else if ("POST".equals(method) && "/api/agent/v1/heartbeat".equals(path)) {
            respondJson(exchange, 200, "{\"success\":true,\"serverTime\":1700000000123,\"protocol\":\"v1\"}");
        } else if ("GET".equals(method) && "/api/agent/v1/platforms".equals(path)) {
            respondJson(exchange, 200, "{\"success\":true,\"platforms\":["
                    + "{\"id\":11,\"name\":\"Nintendo Entertainment System\",\"system\":\"nes\","
                    + "\"systemId\":3,\"systemKey\":\"nes\",\"gameCount\":8,\"iconUrl\":null},"
                    + "{\"id\":12,\"name\":\"Other\",\"system\":\"snes\","
                    + "\"systemId\":4,\"systemKey\":\"snes\",\"gameCount\":2,\"iconUrl\":null}]}");
        } else if ("GET".equals(method) && "/api/agent/v1/platforms/11/bios".equals(path)) {
            respondJson(exchange, 200, "{\"success\":true,\"platformId\":11,\"systemKey\":\"nes\","
                    + "\"hasBiosTable\":true,\"biosRequiredSatisfied\":true,\"missingRequired\":[],"
                    + "\"entries\":["
                    + "{\"file\":\"disksys.rom\",\"desc\":\"FDS BIOS\",\"requirement\":\"conditional\",\"installed\":true,\"fileId\":\"f-1\"},"
                    + "{\"file\":\"missing.rom\",\"installed\":false,\"fileId\":null},"
                    + "{\"file\":\"gamegenie.nes\",\"installed\":true,\"fileId\":\"f-2\"}]}");
        } else {
            respondJson(exchange, 404, "{\"success\":false,\"code\":\"NOT_FOUND\",\"message\":\"nope\"}");
        }
    }

    private static void respondJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void await(BooleanSupplier condition, long timeoutMillis, String what) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Timed out waiting for " + what);
    }
}

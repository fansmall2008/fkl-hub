package com.fkl.hub.agent.fk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fkl.hub.agent.HubInfo;
import com.fkl.hub.agent.config.HubConfig;
import com.fkl.hub.agent.config.HubPaths;
import com.fkl.sdk.exception.FkApiException;
import com.fkl.sdk.model.CommandResult;
import com.fkl.sdk.model.ControlCommand;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FkAgentLinkTest {

    private static final String TOKEN = "fka_" + "a".repeat(64);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private HttpServer server;
    private String baseUrl;
    private final List<JsonNode> heartbeatBodies = Collections.synchronizedList(new ArrayList<>());
    private final List<String> heartbeatAuth = Collections.synchronizedList(new ArrayList<>());
    private final List<JsonNode> registerBodies = Collections.synchronizedList(new ArrayList<>());
    private volatile int heartbeatStatus = 200;
    private volatile int registerStatus = 200;
    private volatile int metaStatus = 200;
    private volatile int metaCount = 0;
    private final List<JsonNode> commandResults = Collections.synchronizedList(new ArrayList<>());
    private final List<String> commandResultAuth = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger controlConnections = new AtomicInteger();
    private volatile ControlExchange activeControl;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fkl-hub-test-fk");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        byte[] body = exchange.getRequestBody().readAllBytes();
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if ("POST".equals(method) && path.equals("/api/agent/v1/register")) {
            if (body.length > 0) {
                registerBodies.add(MAPPER.readTree(body));
            }
            if (registerStatus == 200) {
                respond(exchange, 200, "{\"success\":true,\"protocol\":\"v1\","
                        + "\"server\":{\"name\":\"Frontend-Killer\",\"version\":\"2.1\"},"
                        + "\"device\":{\"id\":\"dev_test01\",\"name\":\"测试设备\",\"createdAt\":\"2026-12-30T00:00:00Z\"},"
                        + "\"token\":\"" + TOKEN + "\"}");
            } else {
                respond(exchange, registerStatus,
                        "{\"success\":false,\"code\":\"PAIR_CODE_INVALID\",\"message\":\"注册码无效\"}");
            }
            return;
        }
        if ("GET".equals(method) && path.equals("/api/agent/v1/meta")) {
            metaCount++;
            if (metaStatus != 200) {
                respond(exchange, metaStatus, "{\"success\":false,\"code\":\"UNAUTHORIZED\",\"message\":\"bad token\"}");
            } else {
                respond(exchange, 200, "{\"success\":true,\"protocol\":\"v1\","
                        + "\"server\":{\"name\":\"Frontend-Killer\",\"version\":\"2.1\"},"
                        + "\"serviceEnabled\":true,"
                        + "\"capabilities\":[\"platforms\",\"games\",\"gameFiles\",\"bios\",\"files\",\"media\",\"heartbeat\",\"control\"],"
                        + "\"libraryRevision\":\"rev1\","
                        + "\"counts\":{\"platforms\":3,\"games\":120,\"variants\":5},"
                        + "\"serverTime\":1700000000000}");
            }
            return;
        }
        if ("POST".equals(method) && path.equals("/api/agent/v1/heartbeat")) {
            heartbeatAuth.add(auth == null ? "" : auth);
            if (body.length > 0) {
                heartbeatBodies.add(MAPPER.readTree(body));
            }
            if (heartbeatStatus == 200) {
                respond(exchange, 200, "{\"success\":true,\"serverTime\":1700000000123,\"protocol\":\"v1\"}");
            } else {
                respond(exchange, heartbeatStatus,
                        "{\"success\":false,\"code\":\"UNAUTHORIZED\",\"message\":\"invalid token\"}");
            }
            return;
        }
        if ("GET".equals(method) && path.equals("/api/agent/v1/control/stream")) {
            controlConnections.incrementAndGet();
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.sendResponseHeaders(200, 0);
            ControlExchange ce = new ControlExchange(exchange.getResponseBody());
            activeControl = ce;
            try {
                ce.send("connected", "{\"serverTime\":1700000000200,\"protocol\":\"v1\"}");
                ce.awaitEnd();
            } catch (IOException ignored) {
                // client closed the stream
            } finally {
                ce.end();
                if (activeControl == ce) {
                    activeControl = null;
                }
                exchange.close();
            }
            return;
        }
        if ("POST".equals(method) && path.startsWith("/api/agent/v1/control/") && path.endsWith("/result")) {
            commandResultAuth.add(auth == null ? "" : auth);
            JsonNode resultBody = body.length > 0 ? MAPPER.readTree(body) : MAPPER.nullNode();
            if (body.length > 0) {
                commandResults.add(resultBody);
            }
            String commandId = path.substring("/api/agent/v1/control/".length(),
                    path.length() - "/result".length());
            respond(exchange, 200, "{\"success\":true,\"commandId\":\"" + commandId + "\",\"status\":\""
                    + resultBody.path("status").asText() + "\"}");
            return;
        }
        respond(exchange, 404, "{\"success\":false,\"code\":\"NOT_FOUND\",\"message\":\"not found\"}");
    }

    private static final class ControlExchange {
        private final OutputStream out;
        private final Object lock = new Object();
        private boolean closed;

        ControlExchange(OutputStream out) {
            this.out = out;
        }

        void send(String event, String data) throws IOException {
            synchronized (lock) {
                if (closed) {
                    throw new IOException("control stream closed");
                }
                out.write(("event:" + event + "\ndata:" + data + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        }

        void end() {
            synchronized (lock) {
                closed = true;
                lock.notifyAll();
            }
            try {
                out.close();
            } catch (IOException ignored) {
                // best effort
            }
        }

        void awaitEnd() {
            synchronized (lock) {
                while (!closed) {
                    try {
                        lock.wait(100);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    private void respond(HttpExchange exchange, int status, String json) throws IOException {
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

    @Test
    void pairThenHeartbeatReportsSystemsAndRunningGame() throws Exception {
        HubPaths paths = new HubPaths(tempDir);
        paths.ensureDirectories();
        HubConfig config = new HubConfig();
        config.setFkUrl(baseUrl);
        config.setFkDeviceName("书房 PC");
        FkAgentLink link = new FkAgentLink(paths, config);
        link.setPlayableSystemsSupplier(() -> List.of("psx", "nes"));
        link.setRunningGameIdSupplier(() -> 101L);
        link.start();
        try {
            assertEquals(FkAgentLink.State.UNCONFIGURED, link.status().state());
            assertFalse(link.hasToken());

            var response = link.pair("abcd2345");
            assertEquals("dev_test01", response.device().id());
            assertTrue(link.hasToken());
            assertTrue(Files.isRegularFile(paths.tokenFile()));
            assertEquals(TOKEN, Files.readString(paths.tokenFile()).trim());
            assertEquals("dev_test01", config.getFkDeviceId());

            await(() -> link.status().state() == FkAgentLink.State.CONNECTED, 5000, "CONNECTED");
            FkAgentLink.Status st = link.status();
            assertTrue(st.lastHeartbeatAt() > 0);
            assertEquals(Long.valueOf(1700000000123L), st.serverTime());
            assertEquals("2.1", st.serverVersion());
            assertTrue(st.controlSupported());
            assertEquals(List.of("psx", "nes"), st.playableSystems());
            assertTrue(metaCount >= 1);

            // Register request carries the pair code and agent identity.
            assertEquals(1, registerBodies.size());
            JsonNode reg = registerBodies.get(0);
            assertEquals("ABCD2345", reg.path("pairCode").asText());
            assertEquals("书房 PC", reg.path("name").asText());
            assertEquals(HubInfo.VERSION, reg.path("agentVersion").asText());
            assertFalse(reg.path("os").asText().isBlank());
            assertFalse(reg.path("arch").asText().isBlank());
            assertFalse(reg.path("hostname").asText().isBlank());

            // Heartbeat request carries the bearer token, playable systems and running game.
            await(() -> !heartbeatBodies.isEmpty(), 5000, "first heartbeat");
            assertEquals("Bearer " + TOKEN, heartbeatAuth.get(0));
            JsonNode hb = heartbeatBodies.get(0);
            assertEquals(HubInfo.VERSION, hb.path("agentVersion").asText());
            assertEquals(2, hb.path("playableSystems").size());
            assertEquals("psx", hb.path("playableSystems").get(0).asText());
            assertEquals("nes", hb.path("playableSystems").get(1).asText());
            assertEquals(101L, hb.path("runningGameId").asLong());

            // Idle: runningGameId must be sent as explicit null, playableSystems stays.
            link.setRunningGameIdSupplier(() -> null);
            int before = heartbeatBodies.size();
            link.heartbeatNow();
            await(() -> heartbeatBodies.size() > before, 5000, "idle heartbeat");
            JsonNode idle = heartbeatBodies.get(heartbeatBodies.size() - 1);
            assertTrue(idle.has("runningGameId"));
            assertTrue(idle.get("runningGameId").isNull());
            assertEquals(2, idle.path("playableSystems").size());

            // 401 from FK switches to UNAUTHORIZED, then recovers once FK accepts again.
            heartbeatStatus = 401;
            int before401 = heartbeatBodies.size();
            link.heartbeatNow();
            await(() -> link.status().state() == FkAgentLink.State.UNAUTHORIZED, 5000, "UNAUTHORIZED");
            assertTrue(link.hasToken());
            heartbeatStatus = 200;
            link.heartbeatNow();
            await(() -> link.status().state() == FkAgentLink.State.CONNECTED, 5000, "CONNECTED again");

            // Unpair removes the token and returns to UNCONFIGURED.
            link.unpair();
            assertFalse(link.hasToken());
            assertFalse(Files.exists(paths.tokenFile()));
            assertEquals("", config.getFkDeviceId());
            assertEquals(FkAgentLink.State.UNCONFIGURED, link.status().state());
            assertTrue(heartbeatBodies.size() > before401);
        } finally {
            link.stop();
        }
        assertEquals(FkAgentLink.State.STOPPED, link.status().state());
    }

    @Test
    void controlStreamDispatchesCommandsAndReconnects() throws Exception {
        HubPaths paths = new HubPaths(tempDir);
        paths.ensureDirectories();
        HubConfig config = new HubConfig();
        config.setFkUrl(baseUrl);
        FkAgentLink link = new FkAgentLink(paths, config);
        List<ControlCommand> received = Collections.synchronizedList(new ArrayList<>());
        link.setCommandHandler((command, reporter) -> {
            received.add(command);
            reporter.report(CommandResult.accepted("ok"));
        });
        link.setPlayableSystemsSupplier(() -> List.of("psx"));
        link.start();
        try {
            link.pair("ABCD2345");
            await(() -> link.status().state() == FkAgentLink.State.CONNECTED, 5000, "CONNECTED");
            await(link::isControlConnected, 5000, "control connected");
            await(() -> activeControl != null, 5000, "active control exchange");

            // A command event pushed by FK reaches the handler and its result is posted back.
            activeControl.send("command", "{\"id\":\"cmd_0123456789abcdef\",\"type\":\"launch\","
                    + "\"gameId\":101,\"gameName\":\"测试游戏\",\"platformId\":3,\"systemKey\":\"psx\","
                    + "\"version\":\"\",\"issuedAt\":1700000000000,\"expiresAt\":1700000003000}");
            await(() -> !received.isEmpty(), 5000, "command dispatch");
            ControlCommand command = received.get(0);
            assertEquals("cmd_0123456789abcdef", command.id());
            assertEquals(ControlCommand.TYPE_LAUNCH, command.type());
            assertEquals(Long.valueOf(101L), command.gameId());
            assertEquals("psx", command.systemKey());

            await(() -> !commandResults.isEmpty(), 5000, "result report");
            JsonNode reported = commandResults.get(0);
            assertEquals("ACCEPTED", reported.path("status").asText());
            assertEquals("ok", reported.path("message").asText());
            assertEquals("Bearer " + TOKEN, commandResultAuth.get(0));

            // When FK closes the stream the link notices and reconnects after the backoff.
            int connectionsBefore = controlConnections.get();
            activeControl.end();
            await(() -> !link.isControlConnected(), 5000, "control disconnected");
            await(() -> controlConnections.get() > connectionsBefore, 8000, "control reconnect");
            await(link::isControlConnected, 8000, "control connected again");
        } finally {
            link.stop();
        }
        assertFalse(link.isControlConnected());
    }

    @Test
    void pairFailureDoesNotStoreToken() throws Exception {
        registerStatus = 400;
        HubPaths paths = new HubPaths(tempDir);
        HubConfig config = new HubConfig();
        config.setFkUrl(baseUrl);
        FkAgentLink link = new FkAgentLink(paths, config);
        try {
            FkApiException ex = assertThrows(FkApiException.class, () -> link.pair("ZZZZ9999"));
            assertEquals(400, ex.httpStatus());
            assertEquals("PAIR_CODE_INVALID", ex.code());
            assertFalse(link.hasToken());
            assertFalse(Files.exists(paths.tokenFile()));
            assertEquals("", config.getFkDeviceId());
            // Missing pair code / FK url are rejected before any HTTP call.
            assertThrows(IllegalArgumentException.class, () -> link.pair("  "));
        } finally {
            link.stop();
        }
    }

    @Test
    void unconfiguredWhenNoUrlOrToken() {
        HubPaths paths = new HubPaths(tempDir);
        HubConfig config = new HubConfig();
        FkAgentLink link = new FkAgentLink(paths, config);
        link.start();
        try {
            assertEquals(FkAgentLink.State.UNCONFIGURED, link.status().state());
            assertNotNull(link.status().playableSystems());
            config.setFkUrl("not a url at all :::");
            link.reload();
            assertEquals(FkAgentLink.State.UNCONFIGURED, link.status().state());
        } finally {
            link.stop();
        }
    }

    @Test
    void detectsPlatformIdentity() {
        assertFalse(FkAgentLink.detectOs().isBlank());
        assertFalse(FkAgentLink.detectArch().isBlank());
        assertFalse(FkAgentLink.localHostname().isBlank());
    }
}

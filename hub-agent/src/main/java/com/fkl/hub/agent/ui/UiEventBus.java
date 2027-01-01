package com.fkl.hub.agent.ui;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Fan-out of Server-Sent Events to connected big-screen UI clients.
 *
 * <p>Each client is an open {@link HttpExchange} registered through {@link #register}. Events are
 * written as {@code event: <name>\ndata: <single-line json>\n\n}; a client whose write fails is
 * dropped. A periodic SSE comment ({@link #ping()}) lets dead connections surface so they can be
 * cleaned up even when no event is published.</p>
 */
public final class UiEventBus {

    /** One open SSE stream. Writes are serialized per client. */
    public static final class Client {
        private final HttpExchange exchange;
        private final OutputStream out;
        private final Object writeLock = new Object();
        private volatile boolean closed;

        private Client(HttpExchange exchange, OutputStream out) {
            this.exchange = exchange;
            this.out = out;
        }

        public boolean isClosed() {
            return closed;
        }
    }

    private final ObjectMapper mapper;
    private final CopyOnWriteArrayList<Client> clients = new CopyOnWriteArrayList<>();

    public UiEventBus(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    /** Take over the exchange as an SSE stream: sends headers and the initial retry hint. */
    public Client register(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache, no-transform");
        exchange.getResponseHeaders().set("Connection", "close");
        exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
        exchange.sendResponseHeaders(200, 0);
        OutputStream out = exchange.getResponseBody();
        Client client = new Client(exchange, out);
        if (!writeRaw(client, "retry: 3000\n\n")) {
            closeQuietly(client);
            throw new IOException("SSE client closed during handshake");
        }
        clients.add(client);
        return client;
    }

    /** Send one named event to a single client. */
    public void send(Client client, String event, Object data) {
        if (client == null || client.closed) {
            return;
        }
        String json = serialize(data);
        if (json == null) {
            return;
        }
        if (!writeRaw(client, frame(event, json))) {
            remove(client);
        }
    }

    /** Broadcast one named event to every connected client. */
    public void publish(String event, Object data) {
        if (clients.isEmpty()) {
            return;
        }
        String json = serialize(data);
        if (json == null) {
            return;
        }
        String frame = frame(event, json);
        for (Client client : clients) {
            if (!writeRaw(client, frame)) {
                remove(client);
            }
        }
    }

    /** SSE comment keep-alive; also prunes clients that disconnected silently. */
    public void ping() {
        if (clients.isEmpty()) {
            return;
        }
        for (Client client : clients) {
            if (!writeRaw(client, ": ping\n\n")) {
                remove(client);
            }
        }
    }

    public int clientCount() {
        return clients.size();
    }

    /** Close every stream and drop all clients (server shutdown). */
    public void closeAll() {
        for (Client client : clients) {
            remove(client);
        }
    }

    private static String frame(String event, String json) {
        return "event: " + event + "\ndata: " + json + "\n\n";
    }

    private String serialize(Object data) {
        if (data instanceof String s) {
            return s;
        }
        try {
            return mapper.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private boolean writeRaw(Client client, String text) {
        synchronized (client.writeLock) {
            if (client.closed) {
                return false;
            }
            try {
                client.out.write(text.getBytes(StandardCharsets.UTF_8));
                client.out.flush();
                return true;
            } catch (IOException e) {
                client.closed = true;
                return false;
            }
        }
    }

    private void remove(Client client) {
        if (clients.remove(client)) {
            closeQuietly(client);
        }
    }

    private static void closeQuietly(Client client) {
        client.closed = true;
        try {
            client.out.close();
        } catch (IOException ignored) {
            // already broken
        }
        try {
            client.exchange.close();
        } catch (RuntimeException ignored) {
            // already closed
        }
    }
}

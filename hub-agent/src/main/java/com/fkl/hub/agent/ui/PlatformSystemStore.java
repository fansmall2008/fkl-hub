package com.fkl.hub.agent.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persistent per-platform system overrides stored in {@code platform-systems.json}.
 *
 * <p>Each entry maps a FK platform id to a catalog system key chosen by the user. The store is
 * loaded lazily and every mutation rewrites the file atomically; an unreadable file degrades to
 * an empty override map instead of failing the API.</p>
 */
public final class PlatformSystemStore {

    private static final int SCHEMA_VERSION = 1;

    private final Path file;
    private final ObjectMapper mapper;
    private final Object lock = new Object();
    private Map<Long, String> overrides;

    public PlatformSystemStore(Path file, ObjectMapper mapper) {
        this.file = file;
        this.mapper = mapper == null ? new ObjectMapper() : mapper;
    }

    /** Snapshot of the stored overrides (platform id to catalog system key). */
    public Map<Long, String> snapshot() {
        synchronized (lock) {
            return Collections.unmodifiableMap(new LinkedHashMap<>(loadLocked()));
        }
    }

    /** Set or clear (blank key) the override of a platform; persisted immediately. */
    public void set(long platformId, String systemKey) throws IOException {
        String value = systemKey == null ? "" : systemKey.trim();
        synchronized (lock) {
            Map<Long, String> map = new LinkedHashMap<>(loadLocked());
            boolean changed;
            if (value.isEmpty()) {
                changed = map.remove(platformId) != null;
            } else {
                changed = !value.equals(map.put(platformId, value));
            }
            if (changed) {
                saveLocked(map);
            }
        }
    }

    /** File backing the store. */
    public Path file() {
        return file;
    }

    private Map<Long, String> loadLocked() {
        if (overrides != null) {
            return overrides;
        }
        Map<Long, String> map = new LinkedHashMap<>();
        if (file != null && Files.isRegularFile(file)) {
            try {
                JsonNode root = mapper.readTree(Files.readAllBytes(file));
                JsonNode platforms = root == null ? null : root.get("platforms");
                if (platforms != null && platforms.isObject()) {
                    platforms.fields().forEachRemaining(e -> {
                        String key = e.getKey() == null ? "" : e.getKey().trim();
                        String value = e.getValue() == null || e.getValue().isNull()
                                ? "" : e.getValue().asText("").trim();
                        if (key.isEmpty() || value.isEmpty()) {
                            return;
                        }
                        try {
                            map.put(Long.parseLong(key), value);
                        } catch (NumberFormatException ignored) {
                            // skip malformed entry
                        }
                    });
                }
            } catch (IOException | RuntimeException ignored) {
                // Corrupt file: start from an empty map; the next write repairs it.
            }
        }
        overrides = map;
        return overrides;
    }

    private void saveLocked(Map<Long, String> map) throws IOException {
        ObjectNode root = mapper.createObjectNode();
        root.put("schemaVersion", SCHEMA_VERSION);
        ObjectNode platforms = root.putObject("platforms");
        for (Map.Entry<Long, String> e : map.entrySet()) {
            platforms.put(String.valueOf(e.getKey()), e.getValue());
        }
        byte[] bytes = mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root);
        Path target = file.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
        overrides = new LinkedHashMap<>(map);
    }
}

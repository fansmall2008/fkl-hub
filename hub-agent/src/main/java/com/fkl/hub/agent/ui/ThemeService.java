package com.fkl.hub.agent.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fkl.hub.agent.config.HubPaths;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Big-screen themes.
 *
 * <p>Built-in themes live on the classpath under {@code /web/themes/<id>/} and are listed by
 * {@code /web/themes/index.json}. Users drop {@code theme.json} (plus optional {@code theme.css}
 * and assets) into {@code <home>/themes/<id>/}; a user directory with the same id overrides the
 * built-in theme. Themes may {@code extends} another theme: parent and child documents are deep
 * merged (objects recursively, scalars/arrays replaced by the child) and every {@code theme.css}
 * of the chain is applied base-first.</p>
 *
 * <p>No JavaScript is ever loaded from a theme; only declarative JSON and CSS/assets are served.</p>
 */
public final class ThemeService {

    private static final String BUILTIN_PREFIX = "/web/themes/";
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    private static final int MAX_DEPTH = 8;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> FALLBACK_BUILTINS = List.of("default");

    /** Raw asset of a theme directory (CSS, images, fonts, ...). */
    public record Asset(byte[] bytes, String contentType) {
    }

    private final Path themesDir;

    public ThemeService(HubPaths paths) {
        this.themesDir = paths.themesDir();
    }

    public static boolean isValidId(String id) {
        return id != null && ID_PATTERN.matcher(id).matches();
    }

    /** Directory holding user themes ({@code <home>/themes}). */
    public Path themesDir() {
        return themesDir;
    }

    /** Whether the theme (user or built-in) exists and parses as a JSON object. */
    public boolean exists(String id) {
        return isValidId(id) && loadRaw(id) != null;
    }

    /** Summaries of all available themes: built-ins first, then user themes. Bad user files are listed with an error. */
    public synchronized List<Map<String, Object>> list() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String id : builtinIds()) {
            if (loadBuiltin(id) != null) {
                ids.add(id);
            }
        }
        for (String id : userThemeIds()) {
            ids.add(id);
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (String id : ids) {
            result.add(summary(id));
        }
        return result;
    }

    /** Effective theme document of {@code id} (following {@code extends}); unknown ids fall back to {@code default}. */
    public synchronized ObjectNode resolve(String id) {
        String requested = id == null ? "" : id.trim();
        String wanted = exists(requested) ? requested : "default";
        Map<String, ObjectNode> loaded = new HashMap<>();
        LinkedList<String> chain = new LinkedList<>();
        Set<String> seen = new HashSet<>();
        String cur = wanted;
        while (cur != null && isValidId(cur) && chain.size() < MAX_DEPTH && seen.add(cur)) {
            ObjectNode doc = loaded.get(cur);
            if (doc == null) {
                doc = loadRaw(cur);
                if (doc == null) {
                    break;
                }
                loaded.put(cur, doc);
            }
            chain.addFirst(cur);
            String parent = text(doc, "extends").trim().toLowerCase(Locale.ROOT);
            cur = parent.isEmpty() || parent.equals(cur) ? null : parent;
        }
        ObjectNode merged = MAPPER.createObjectNode();
        for (String cid : chain) {
            ObjectNode doc = loaded.get(cid);
            if (doc != null) {
                mergeRoot(merged, doc);
            }
        }
        ArrayNode sheets = MAPPER.createArrayNode();
        for (String cid : chain) {
            if (hasCss(cid)) {
                ObjectNode sheet = MAPPER.createObjectNode();
                sheet.put("id", cid);
                sheet.put("url", "/api/themes/" + cid + "/theme.css");
                sheets.add(sheet);
            }
        }
        merged.set("stylesheets", sheets);
        merged.put("id", wanted);
        if (!requested.isEmpty() && !wanted.equals(requested)) {
            merged.put("requested", requested);
        }
        return merged;
    }

    /** Read a theme asset ({@code theme.css}, images, fonts...); user directory overrides classpath. */
    public Asset readAsset(String id, String restPath) {
        if (!isValidId(id) || restPath == null) {
            return null;
        }
        String rel = restPath.replace('\\', '/');
        while (rel.startsWith("/")) {
            rel = rel.substring(1);
        }
        if (rel.isEmpty()) {
            return null;
        }
        for (String seg : rel.split("/")) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                return null;
            }
        }
        Path base = themesDir.resolve(id).toAbsolutePath().normalize();
        Path candidate = base.resolve(rel).normalize();
        if (candidate.startsWith(base) && Files.isRegularFile(candidate)) {
            try {
                return new Asset(Files.readAllBytes(candidate), contentTypeFor(rel));
            } catch (IOException e) {
                return null;
            }
        }
        try (InputStream in = ThemeService.class.getResourceAsStream(BUILTIN_PREFIX + id + "/" + rel)) {
            if (in == null) {
                return null;
            }
            return new Asset(in.readAllBytes(), contentTypeFor(rel));
        } catch (IOException e) {
            return null;
        }
    }

    public boolean hasCss(String id) {
        if (!isValidId(id)) {
            return false;
        }
        if (Files.isRegularFile(themesDir.resolve(id).resolve("theme.css"))) {
            return true;
        }
        return ThemeService.class.getResource(BUILTIN_PREFIX + id + "/theme.css") != null;
    }

    // ------------------------------------------------------------------ internals

    private Map<String, Object> summary(String id) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        Path userFile = themesDir.resolve(id).resolve("theme.json");
        ObjectNode doc;
        String error = null;
        if (Files.isRegularFile(userFile)) {
            doc = null;
            try {
                JsonNode node = MAPPER.readTree(Files.readAllBytes(userFile));
                if (node instanceof ObjectNode obj) {
                    doc = obj;
                } else {
                    error = "theme.json 必须是 JSON 对象";
                }
            } catch (IOException e) {
                error = "theme.json 解析失败：" + e.getMessage();
            }
        } else {
            doc = loadBuiltin(id);
        }
        out.put("id", id);
        out.put("name", doc != null && !text(doc, "name").isBlank() ? text(doc, "name") : id);
        out.put("author", doc != null ? text(doc, "author") : "");
        out.put("version", doc != null && !text(doc, "version").isBlank() ? text(doc, "version") : "1.0");
        out.put("description", doc != null ? text(doc, "description") : "");
        out.put("extends", doc != null ? text(doc, "extends") : "");
        out.put("builtin", !Files.isRegularFile(userFile) && loadBuiltin(id) != null);
        out.put("hasCss", hasCss(id));
        out.put("error", error);
        return out;
    }

    private List<String> userThemeIds() {
        List<String> ids = new ArrayList<>();
        if (!Files.isDirectory(themesDir)) {
            return ids;
        }
        try (Stream<Path> stream = Files.list(themesDir)) {
            stream.filter(Files::isDirectory)
                    .map(p -> p.getFileName().toString())
                    .filter(ThemeService::isValidId)
                    .filter(id -> Files.isRegularFile(themesDir.resolve(id).resolve("theme.json")))
                    .sorted()
                    .forEach(ids::add);
        } catch (IOException ignored) {
            // unreadable user theme directory: behave as if empty
        }
        return ids;
    }

    private List<String> builtinIds() {
        try (InputStream in = ThemeService.class.getResourceAsStream(BUILTIN_PREFIX + "index.json")) {
            if (in != null) {
                JsonNode root = MAPPER.readTree(in.readAllBytes());
                List<String> ids = new ArrayList<>();
                for (JsonNode n : root.path("themes")) {
                    String id = n.asText("").trim();
                    if (isValidId(id) && !ids.contains(id)) {
                        ids.add(id);
                    }
                }
                if (!ids.isEmpty()) {
                    return ids;
                }
            }
        } catch (IOException ignored) {
            // fall through to defaults
        }
        return FALLBACK_BUILTINS;
    }

    /** Load the document of {@code id}; a broken user theme falls back to the built-in of the same id. */
    private ObjectNode loadRaw(String id) {
        if (!isValidId(id)) {
            return null;
        }
        Path userFile = themesDir.resolve(id).resolve("theme.json");
        if (Files.isRegularFile(userFile)) {
            try {
                JsonNode node = MAPPER.readTree(Files.readAllBytes(userFile));
                if (node instanceof ObjectNode obj) {
                    return obj;
                }
            } catch (IOException ignored) {
                // fall through to built-in
            }
        }
        return loadBuiltin(id);
    }

    private ObjectNode loadBuiltin(String id) {
        try (InputStream in = ThemeService.class.getResourceAsStream(BUILTIN_PREFIX + id + "/theme.json")) {
            if (in == null) {
                return null;
            }
            JsonNode node = MAPPER.readTree(in.readAllBytes());
            return node instanceof ObjectNode obj ? obj : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static void mergeRoot(ObjectNode base, ObjectNode overlay) {
        Iterator<Map.Entry<String, JsonNode>> it = overlay.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            String key = e.getKey();
            if ("extends".equals(key)) {
                continue;
            }
            JsonNode value = e.getValue();
            if ("layout".equals(key) || "style".equals(key) || "sounds".equals(key)) {
                JsonNode existing = base.get(key);
                if (existing instanceof ObjectNode existingObj && value instanceof ObjectNode valueObj) {
                    deepMerge(existingObj, valueObj);
                    continue;
                }
            }
            base.set(key, value.deepCopy());
        }
    }

    private static void deepMerge(ObjectNode base, ObjectNode overlay) {
        Iterator<Map.Entry<String, JsonNode>> it = overlay.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            JsonNode value = e.getValue();
            JsonNode existing = base.get(e.getKey());
            if (existing instanceof ObjectNode existingObj && value instanceof ObjectNode valueObj) {
                deepMerge(existingObj, valueObj);
            } else {
                base.set(e.getKey(), value.deepCopy());
            }
        }
    }

    private static String text(ObjectNode node, String field) {
        JsonNode n = node.get(field);
        return n == null || n.isNull() ? "" : n.asText("");
    }

    /** Content type by file extension; unknown extensions get {@code application/octet-stream}. */
    public static String contentTypeFor(String path) {
        String lower = path == null ? "" : path.toLowerCase(Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        String name = slash >= 0 ? lower.substring(slash + 1) : lower;
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1) : "";
        return switch (ext) {
            case "css" -> "text/css; charset=utf-8";
            case "json" -> "application/json; charset=utf-8";
            case "js" -> "application/javascript; charset=utf-8";
            case "html", "htm" -> "text/html; charset=utf-8";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            case "gif" -> "image/gif";
            case "svg" -> "image/svg+xml";
            case "ico" -> "image/x-icon";
            case "avif" -> "image/avif";
            case "mp4" -> "video/mp4";
            case "webm" -> "video/webm";
            case "mp3" -> "audio/mpeg";
            case "ogg" -> "audio/ogg";
            case "wav" -> "audio/wav";
            case "woff" -> "font/woff";
            case "woff2" -> "font/woff2";
            case "ttf" -> "font/ttf";
            case "otf" -> "font/otf";
            default -> "application/octet-stream";
        };
    }
}

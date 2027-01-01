package com.fkl.hub.agent.retro;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parser for RetroArch-style {@code key = "value"} configuration files
 * (retroarch.cfg, libretro {@code *.info}). Lines starting with {@code #} are comments;
 * surrounding double quotes of a value are stripped.
 */
final class ConfigFileParser {

    private ConfigFileParser() {
    }

    static Map<String, String> parseFile(Path file) throws IOException {
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    static Map<String, String> parse(String text) {
        Map<String, String> result = new LinkedHashMap<>();
        if (text == null) {
            return result;
        }
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            value = unquote(value);
            if (!key.isEmpty()) {
                result.put(key, value);
            }
        }
        return result;
    }

    private static String unquote(String value) {
        if (value.length() >= 2 && value.charAt(0) == '"') {
            // Find the closing quote; anything after it (e.g. a trailing comment) is ignored.
            StringBuilder sb = new StringBuilder();
            boolean escaped = false;
            for (int i = 1; i < value.length(); i++) {
                char c = value.charAt(i);
                if (escaped) {
                    sb.append(c);
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    return sb.toString();
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
        return value;
    }
}

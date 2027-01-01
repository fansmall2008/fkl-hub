package com.fkl.hub.agent.launch;

import java.util.ArrayList;
import java.util.List;

/**
 * Argument template expansion for the emulator command line.
 *
 * <p>Placeholders: {@code {core}} (core library path), {@code {rom}} (ROM or playlist path) and
 * {@code {fullscreen}} (expands to {@code --fullscreen} when enabled and to nothing when
 * disabled). Everything else is passed through verbatim; core options and shaders stay the
 * responsibility of RetroArch's own configuration.</p>
 */
public final class ArgsTemplate {

    public static final String PLACEHOLDER_CORE = "{core}";
    public static final String PLACEHOLDER_ROM = "{rom}";
    public static final String PLACEHOLDER_FULLSCREEN = "{fullscreen}";

    private ArgsTemplate() {
    }

    /**
     * Splits a command line string on whitespace; single or double quotes group whitespace into
     * one token. Backslashes are kept as-is so Windows paths need no escaping.
     */
    public static List<String> tokenize(String raw) {
        List<String> tokens = new ArrayList<>();
        if (raw == null) {
            return tokens;
        }
        StringBuilder current = new StringBuilder();
        boolean hasToken = false;
        char quote = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
                hasToken = true;
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (hasToken) {
                    tokens.add(current.toString());
                    current.setLength(0);
                    hasToken = false;
                }
                continue;
            }
            current.append(c);
            hasToken = true;
        }
        if (hasToken) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    /**
     * Expands the placeholders of {@code template}. Tokens that become empty after expansion
     * (e.g. a lone {@code {fullscreen}} with {@code fullscreen == false}) are dropped.
     */
    public static List<String> expand(String template, String corePath, String romPath, boolean fullscreen) {
        List<String> result = new ArrayList<>();
        String core = corePath == null ? "" : corePath;
        String rom = romPath == null ? "" : romPath;
        String full = fullscreen ? "--fullscreen" : "";
        for (String token : tokenize(template)) {
            String expanded = token
                    .replace(PLACEHOLDER_CORE, core)
                    .replace(PLACEHOLDER_ROM, rom)
                    .replace(PLACEHOLDER_FULLSCREEN, full);
            if (!expanded.isEmpty()) {
                result.add(expanded);
            }
        }
        return result;
    }
}

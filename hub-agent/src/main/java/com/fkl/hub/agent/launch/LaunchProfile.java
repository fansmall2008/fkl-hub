package com.fkl.hub.agent.launch;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Layered launch configuration stored in {@code launch-profile.json}.
 *
 * <p>Four sparse layers; every layer only overrides the fields it sets:</p>
 * <ol>
 *   <li><b>provider defaults</b>: RetroArch executable, cores directory, argument template and the
 *       default fullscreen mode</li>
 *   <li><b>system defaults</b> ({@code systems}, keyed by FK {@code systemKey}): core, fullscreen,
 *       extra args and BIOS group selections</li>
 *   <li><b>platform overrides</b> ({@code platforms}, keyed by FK platform id): same fields</li>
 *   <li><b>game overrides</b> ({@code games}, keyed by FK game id): core, fullscreen, extra args
 *       and BIOS group selections (version selection is per launch and never persisted)</li>
 * </ol>
 *
 * <p>Resolution order is game &gt; platform &gt; system &gt; provider/catalog default. BIOS group
 * values: {@code one} groups take a file name, {@code profile} groups a profile id, and
 * {@code multi}/{@code all} groups a comma-separated file list. The JSON is human readable and can
 * be imported/exported through {@link #toJson()} and {@link #fromJson(String)}.</p>
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public class LaunchProfile {

    public static final int SCHEMA_VERSION = 1;
    public static final String DEFAULT_ARGS_TEMPLATE = "-L {core} {rom} {fullscreen}";

    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    private int schemaVersion = SCHEMA_VERSION;
    private Provider provider = new Provider();
    private Map<String, Layer> systems = new LinkedHashMap<>();
    private Map<String, Layer> platforms = new LinkedHashMap<>();
    private Map<String, GameLayer> games = new LinkedHashMap<>();

    /** Fields shared by all layers; a blank/absent value inherits from the layer below. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public static class Overrides {
        private String core = "";
        private Boolean fullscreen;
        private String extraArgs = "";

        public String getCore() {
            return core;
        }

        public void setCore(String core) {
            this.core = core == null ? "" : core.trim();
        }

        public Boolean getFullscreen() {
            return fullscreen;
        }

        public void setFullscreen(Boolean fullscreen) {
            this.fullscreen = fullscreen;
        }

        public String getExtraArgs() {
            return extraArgs;
        }

        public void setExtraArgs(String extraArgs) {
            this.extraArgs = extraArgs == null ? "" : extraArgs.trim();
        }

        @JsonIgnore
        public boolean isEmpty() {
            return (core == null || core.isBlank()) && fullscreen == null
                    && (extraArgs == null || extraArgs.isBlank());
        }
    }

    /** System or platform layer: adds per-group BIOS selections on top of {@link Overrides}. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public static class Layer extends Overrides {
        private Map<String, String> bios = new LinkedHashMap<>();

        public Map<String, String> getBios() {
            if (bios == null) {
                bios = new LinkedHashMap<>();
            }
            return bios;
        }

        public void setBios(Map<String, String> bios) {
            this.bios = bios == null ? new LinkedHashMap<>() : new LinkedHashMap<>(bios);
        }

        public void putBios(String groupId, String value) {
            if (groupId != null && value != null && !value.isBlank()) {
                getBios().put(groupId.trim(), value.trim());
            }
        }

        @Override
        @JsonIgnore
        public boolean isEmpty() {
            return super.isEmpty() && (bios == null || bios.isEmpty());
        }
    }

    /** Game layer: per-game overrides for core, fullscreen, extra args and BIOS group selections. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public static class GameLayer extends Layer {
    }

    /** Provider defaults: the emulator binary and the base command line template. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public static class Provider {
        private String executable = "";
        private String coresDir = "";
        private String argsTemplate = DEFAULT_ARGS_TEMPLATE;
        private Boolean fullscreen;

        public String getExecutable() {
            return executable;
        }

        public void setExecutable(String executable) {
            this.executable = executable == null ? "" : executable.trim();
        }

        public String getCoresDir() {
            return coresDir;
        }

        public void setCoresDir(String coresDir) {
            this.coresDir = coresDir == null ? "" : coresDir.trim();
        }

        public String getArgsTemplate() {
            return argsTemplate;
        }

        public void setArgsTemplate(String argsTemplate) {
            this.argsTemplate = argsTemplate == null ? "" : argsTemplate.trim();
        }

        public Boolean getFullscreen() {
            return fullscreen;
        }

        public void setFullscreen(Boolean fullscreen) {
            this.fullscreen = fullscreen;
        }

        /** Template to use, falling back to {@link #DEFAULT_ARGS_TEMPLATE} when blank. */
        @JsonIgnore
        public String effectiveArgsTemplate() {
            return argsTemplate == null || argsTemplate.isBlank() ? DEFAULT_ARGS_TEMPLATE : argsTemplate.trim();
        }
    }

    /** Load the profile from disk; a missing file yields default settings. */
    public static LaunchProfile load(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return new LaunchProfile();
        }
        String json;
        try {
            json = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read launch profile " + file + ": " + e.getMessage(), e);
        }
        return fromJson(json);
    }

    /** Parse a profile from JSON; blank input yields default settings. */
    public static LaunchProfile fromJson(String json) {
        if (json == null || json.isBlank()) {
            return new LaunchProfile();
        }
        try {
            LaunchProfile profile = MAPPER.readValue(json, LaunchProfile.class);
            if (profile == null) {
                throw new IllegalArgumentException("Launch profile JSON must be an object");
            }
            profile.normalize();
            return profile;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid launch profile JSON: " + e.getOriginalMessage(), e);
        }
    }

    /** Serialize to pretty-printed JSON (export). */
    public String toJson() {
        normalize();
        try {
            return MAPPER.writeValueAsString(this) + "\n";
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize launch profile", e);
        }
    }

    /** Persist to {@code file} atomically (temp file + move). */
    public void save(Path file) throws IOException {
        Path target = file.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, toJson(), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Fill in missing defaults and drop layers that carry no override. */
    public void normalize() {
        if (provider == null) {
            provider = new Provider();
        }
        if (provider.getArgsTemplate() == null || provider.getArgsTemplate().isBlank()) {
            provider.setArgsTemplate(DEFAULT_ARGS_TEMPLATE);
        }
        if (systems != null) {
            systems.forEach((k, v) -> cleanBios(v));
            systems.entrySet().removeIf(e -> e.getKey() == null || e.getValue() == null || e.getValue().isEmpty());
        }
        if (platforms != null) {
            platforms.forEach((k, v) -> cleanBios(v));
            platforms.entrySet().removeIf(e -> e.getKey() == null || e.getValue() == null || e.getValue().isEmpty());
        }
        if (games != null) {
            games.forEach((k, v) -> cleanBios(v));
            games.entrySet().removeIf(e -> e.getKey() == null || e.getValue() == null || e.getValue().isEmpty());
        }
    }

    private static void cleanBios(Layer layer) {
        if (layer != null && layer.bios != null) {
            layer.bios.entrySet().removeIf(e -> e.getKey() == null || e.getKey().isBlank()
                    || e.getValue() == null || e.getValue().isBlank());
        }
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(int schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    public Provider getProvider() {
        if (provider == null) {
            provider = new Provider();
        }
        return provider;
    }

    public void setProvider(Provider provider) {
        this.provider = provider == null ? new Provider() : provider;
    }

    public Map<String, Layer> getSystems() {
        if (systems == null) {
            systems = new LinkedHashMap<>();
        }
        return systems;
    }

    public void setSystems(Map<String, Layer> systems) {
        this.systems = systems == null ? new LinkedHashMap<>() : new LinkedHashMap<>(systems);
    }

    public Map<String, Layer> getPlatforms() {
        if (platforms == null) {
            platforms = new LinkedHashMap<>();
        }
        return platforms;
    }

    public void setPlatforms(Map<String, Layer> platforms) {
        this.platforms = platforms == null ? new LinkedHashMap<>() : new LinkedHashMap<>(platforms);
    }

    public Map<String, GameLayer> getGames() {
        if (games == null) {
            games = new LinkedHashMap<>();
        }
        return games;
    }

    public void setGames(Map<String, GameLayer> games) {
        this.games = games == null ? new LinkedHashMap<>() : new LinkedHashMap<>(games);
    }

    public Layer findSystem(String systemKey) {
        return systemKey == null || systems == null ? null : systems.get(systemKey);
    }

    public Layer ensureSystem(String systemKey) {
        return getSystems().computeIfAbsent(systemKey, k -> new Layer());
    }

    public Layer removeSystem(String systemKey) {
        return systemKey == null || systems == null ? null : systems.remove(systemKey);
    }

    public Layer findPlatform(long platformId) {
        return platforms == null ? null : platforms.get(String.valueOf(platformId));
    }

    public Layer ensurePlatform(long platformId) {
        return getPlatforms().computeIfAbsent(String.valueOf(platformId), k -> new Layer());
    }

    public Layer removePlatform(long platformId) {
        return platforms == null ? null : platforms.remove(String.valueOf(platformId));
    }

    public GameLayer findGame(long gameId) {
        return games == null ? null : games.get(String.valueOf(gameId));
    }

    public GameLayer ensureGame(long gameId) {
        return getGames().computeIfAbsent(String.valueOf(gameId), k -> new GameLayer());
    }

    public GameLayer removeGame(long gameId) {
        return games == null ? null : games.remove(String.valueOf(gameId));
    }
}

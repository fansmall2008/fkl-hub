package com.fkl.hub.agent.launch;

import com.fkl.hub.agent.retro.CoreInfo;
import com.fkl.hub.agent.retro.SystemCatalog;
import com.fkl.hub.agent.retro.SystemCatalog.SystemDef;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves the effective core, fullscreen mode, extra arguments and BIOS overrides across the
 * layers of a {@link LaunchProfile}: game &gt; platform &gt; system &gt; catalog/provider default.
 */
public final class LaunchResolver {

    private LaunchResolver() {
    }

    /** Effective core plus non-fatal remarks collected while resolving it. */
    public record CoreResolution(CoreInfo core, List<String> warnings) {
        public CoreResolution {
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    /**
     * Pick the core for a launch: the configured layer wins when that core is installed,
     * otherwise fall back to the catalog default, the catalog alternatives and finally any
     * installed core mapped to the system.
     */
    public static CoreResolution resolveCore(SystemDef system, LaunchProfile profile,
                                             Long platformId, Long gameId, Collection<CoreInfo> installed)
            throws LaunchException {
        List<CoreInfo> available = installedOnly(installed);
        List<String> warnings = new ArrayList<>();
        String configured = configuredCore(profile, system.key(), platformId, gameId);
        if (!configured.isEmpty()) {
            CoreInfo match = findInstalled(configured, available);
            if (match != null) {
                return new CoreResolution(match, warnings);
            }
            warnings.add("配置的核心 " + configured + " 未安装，已回退到推荐的可用核心");
        }
        List<String> candidates = new ArrayList<>();
        if (!isBlank(system.defaultCore())) {
            candidates.add(system.defaultCore());
        }
        for (String core : system.cores()) {
            if (!isBlank(core)) {
                candidates.add(core);
            }
        }
        for (String candidate : candidates) {
            CoreInfo match = findInstalled(candidate, available);
            if (match != null) {
                return new CoreResolution(match, warnings);
            }
        }
        for (CoreInfo core : available) {
            if (core.systemKeys() != null && core.systemKeys().contains(system.key())) {
                warnings.add("未找到推荐核心，使用已安装的 " + core.coreId());
                return new CoreResolution(core, warnings);
            }
        }
        throw new LaunchException(LaunchException.CORE_MISSING,
                "系统「" + system.name() + "」没有可用的已安装核心，请在 RetroArch 中安装对应核心");
    }

    /** Installed cores that can run the system, recommended ones first (for pickers). */
    public static List<CoreInfo> candidateCores(SystemDef system, Collection<CoreInfo> installed) {
        List<CoreInfo> result = new ArrayList<>();
        if (system == null) {
            return result;
        }
        List<CoreInfo> available = installedOnly(installed);
        List<String> names = new ArrayList<>();
        if (!isBlank(system.defaultCore())) {
            names.add(system.defaultCore());
        }
        for (String core : system.cores()) {
            if (!isBlank(core)) {
                names.add(core);
            }
        }
        for (String name : names) {
            CoreInfo match = findInstalled(name, available);
            if (match != null && !result.contains(match)) {
                result.add(match);
            }
        }
        for (CoreInfo core : available) {
            if (core.systemKeys() != null && core.systemKeys().contains(system.key()) && !result.contains(core)) {
                result.add(core);
            }
        }
        return result;
    }

    /** Core id configured on the most specific layer, or {@code ""} when none is set. */
    public static String configuredCore(LaunchProfile profile, String systemKey, Long platformId, Long gameId) {
        if (profile == null) {
            return "";
        }
        if (gameId != null) {
            LaunchProfile.GameLayer game = profile.findGame(gameId);
            if (game != null && !isBlank(game.getCore())) {
                return game.getCore().trim();
            }
        }
        if (platformId != null) {
            LaunchProfile.Layer platform = profile.findPlatform(platformId);
            if (platform != null && !isBlank(platform.getCore())) {
                return platform.getCore().trim();
            }
        }
        if (systemKey != null) {
            LaunchProfile.Layer system = profile.findSystem(systemKey);
            if (system != null && !isBlank(system.getCore())) {
                return system.getCore().trim();
            }
        }
        return "";
    }

    /** Effective fullscreen flag: game &gt; platform &gt; system &gt; provider default ({@code true}). */
    public static boolean resolveFullscreen(LaunchProfile profile, String systemKey,
                                            Long platformId, Long gameId) {
        Boolean value = null;
        if (profile != null) {
            if (gameId != null) {
                LaunchProfile.GameLayer game = profile.findGame(gameId);
                if (game != null && game.getFullscreen() != null) {
                    value = game.getFullscreen();
                }
            }
            if (value == null && platformId != null) {
                LaunchProfile.Layer platform = profile.findPlatform(platformId);
                if (platform != null && platform.getFullscreen() != null) {
                    value = platform.getFullscreen();
                }
            }
            if (value == null && systemKey != null) {
                LaunchProfile.Layer system = profile.findSystem(systemKey);
                if (system != null && system.getFullscreen() != null) {
                    value = system.getFullscreen();
                }
            }
            if (value == null) {
                LaunchProfile.Provider provider = profile.getProvider();
                value = provider.getFullscreen();
            }
        }
        return value == null || value;
    }

    /** Effective extra arguments: first non-blank value of game &gt; platform &gt; system. */
    public static String resolveExtraArgs(LaunchProfile profile, String systemKey,
                                          Long platformId, Long gameId) {
        if (profile == null) {
            return "";
        }
        if (gameId != null) {
            LaunchProfile.GameLayer game = profile.findGame(gameId);
            if (game != null && !isBlank(game.getExtraArgs())) {
                return game.getExtraArgs().trim();
            }
        }
        if (platformId != null) {
            LaunchProfile.Layer platform = profile.findPlatform(platformId);
            if (platform != null && !isBlank(platform.getExtraArgs())) {
                return platform.getExtraArgs().trim();
            }
        }
        if (systemKey != null) {
            LaunchProfile.Layer system = profile.findSystem(systemKey);
            if (system != null && !isBlank(system.getExtraArgs())) {
                return system.getExtraArgs().trim();
            }
        }
        return "";
    }

    /**
     * BIOS group selections merged per group id: game entries override platform entries, which
     * override system entries.
     */
    public static Map<String, String> resolveBiosOverrides(LaunchProfile profile, String systemKey,
                                                           Long platformId, Long gameId) {
        Map<String, String> merged = new LinkedHashMap<>();
        if (profile == null) {
            return merged;
        }
        if (systemKey != null) {
            collectBios(profile.findSystem(systemKey), merged);
        }
        if (platformId != null) {
            collectBios(profile.findPlatform(platformId), merged);
        }
        if (gameId != null) {
            collectBios(profile.findGame(gameId), merged);
        }
        return merged;
    }

    /**
     * BIOS group selections merged per group id: platform entries override system entries.
     */
    public static Map<String, String> resolveBiosOverrides(LaunchProfile profile, String systemKey, Long platformId) {
        return resolveBiosOverrides(profile, systemKey, platformId, null);
    }

    private static void collectBios(LaunchProfile.Layer layer, Map<String, String> target) {
        if (layer == null || layer.getBios() == null) {
            return;
        }
        for (Map.Entry<String, String> e : layer.getBios().entrySet()) {
            if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null && !e.getValue().isBlank()) {
                target.put(e.getKey().trim(), e.getValue().trim());
            }
        }
    }

    /** Installed cores only, preserving order and dropping duplicates. */
    static List<CoreInfo> installedOnly(Collection<CoreInfo> cores) {
        List<CoreInfo> result = new ArrayList<>();
        if (cores == null) {
            return result;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (CoreInfo core : cores) {
            if (core != null && core.installed() && seen.add(normKey(core.coreId()))) {
                result.add(core);
            }
        }
        return result;
    }

    static CoreInfo findInstalled(String coreName, List<CoreInfo> available) {
        String wanted = normKey(coreName);
        if (wanted.isEmpty()) {
            return null;
        }
        for (CoreInfo core : available) {
            if (normKey(core.coreId()).equals(wanted)
                    || normKey(core.coreName()).equals(wanted)
                    || normKey(core.libraryName()).equals(wanted)) {
                return core;
            }
        }
        return null;
    }

    /** Normalized comparison key: lower case, {@code _libretro} stripped, dashes as underscores. */
    static String normKey(String id) {
        if (id == null || id.isBlank()) {
            return "";
        }
        return SystemCatalog.normalizeCoreId(id).replace('-', '_');
    }

    static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

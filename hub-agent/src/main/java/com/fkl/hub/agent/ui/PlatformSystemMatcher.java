package com.fkl.hub.agent.ui;

import com.fkl.hub.agent.launch.LaunchResolver;
import com.fkl.hub.agent.retro.CoreInfo;
import com.fkl.hub.agent.retro.SystemCatalog;
import com.fkl.hub.agent.retro.SystemCatalog.SystemDef;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves the catalog system a FK platform belongs to.
 *
 * <p>Priority: manual override ({@code platform-systems.json}) &gt; FK system key (or FK baseline
 * system id when the key is not known to the catalog) &gt; automatic match. The automatic match
 * first looks for unambiguous platform name keywords (curated aliases and catalog names, then
 * the FK baseline aliases) and otherwise votes with the ROM file extensions against the
 * extensions supported by the installed candidate cores of every system.</p>
 */
public final class PlatformSystemMatcher {

    /** Extensions that carry no system information (archives and cross-system disk images). */
    private static final Set<String> IGNORED_EXTENSIONS = Set.of("zip", "7z", "rar", "gz", "tar", "chd");

    /** Vendor prefixes stripped from catalog system names to build extra name aliases. */
    private static final List<String> VENDOR_PREFIXES = List.of(
            "sony ", "nintendo ", "sega ", "atari ", "commodore ", "nec ", "snk ", "bandai ");

    /** Curated abbreviations and colloquial names that catalog names alone do not cover. */
    private static final Map<String, String> MANUAL_ALIASES = buildManualAliases();

    private static final Map<SystemCatalog, List<Alias>> ALIAS_CACHE = new ConcurrentHashMap<>();

    /** Effective system key plus how it was chosen ({@code override}/{@code fk}/{@code auto}/{@code none}). */
    public record Resolution(String systemKey, String source, String fkSystemKey, String overrideSystemKey) {
    }

    private record Alias(String phrase, String systemKey) {
    }

    private PlatformSystemMatcher() {
    }

    /**
     * Resolve the effective system of one platform without a FK baseline system id.
     */
    public static Resolution resolve(SystemCatalog catalog, Map<Long, String> overrides, long platformId,
                                     String platformName, String fkSystemKey,
                                     List<String> fileNames, List<CoreInfo> cores) {
        return resolve(catalog, overrides, platformId, platformName, fkSystemKey, null, fileNames, cores);
    }

    /**
     * Resolve the effective system of one platform.
     *
     * @param overrides   manual overrides keyed by platform id
     * @param fkSystemKey system key reported by FK (may be blank or unknown to the catalog)
     * @param fkSystemId  FK baseline system id reported by FK (may be null); used when the key is
     *                    unknown to the catalog, e.g. systems beyond the original web-player list
     * @param fileNames   sample ROM file names of the platform (used for extension voting)
     * @param cores       scanned libretro cores, installed or not
     */
    public static Resolution resolve(SystemCatalog catalog, Map<Long, String> overrides, long platformId,
                                     String platformName, String fkSystemKey, Long fkSystemId,
                                     List<String> fileNames, List<CoreInfo> cores) {
        String override = validKey(catalog, overrides == null ? null : overrides.get(platformId));
        String fk = validKey(catalog, fkSystemKey);
        if (fk == null) {
            fk = validKeyForFkId(catalog, fkSystemId);
        }
        if (override != null) {
            return new Resolution(override, "override", fk == null ? "" : fk, override);
        }
        if (fk != null) {
            return new Resolution(fk, "fk", fk, "");
        }
        String auto = autoMatch(catalog, platformName, fileNames, cores);
        if (auto != null) {
            return new Resolution(auto, "auto", "", "");
        }
        return new Resolution("", "none", "", "");
    }

    /** Catalog key when {@code systemKey} names a known system that is mapped to FK platforms. */
    static String validKey(SystemCatalog catalog, String systemKey) {
        if (catalog == null || systemKey == null || systemKey.isBlank()) {
            return null;
        }
        SystemDef def = catalog.find(systemKey.trim());
        if (def == null || !def.fkMapped()) {
            return null;
        }
        return def.key();
    }

    /** Catalog key owning a FK baseline system id when that system is mapped to FK platforms. */
    static String validKeyForFkId(SystemCatalog catalog, Long fkSystemId) {
        if (catalog == null || fkSystemId == null) {
            return null;
        }
        SystemDef def = catalog.findByFkId(fkSystemId);
        if (def == null || !def.fkMapped()) {
            return null;
        }
        return def.key();
    }

    /** Automatic match: platform name keywords first, ROM file extension voting as fallback. */
    public static String autoMatch(SystemCatalog catalog, String platformName, List<String> fileNames,
                                   List<CoreInfo> cores) {
        if (catalog == null) {
            return null;
        }
        String normalized = normalize(platformName);
        if (!normalized.isEmpty()) {
            for (Alias alias : aliases(catalog)) {
                if (containsPhrase(normalized, alias.phrase())) {
                    return alias.systemKey();
                }
            }
        }
        return voteByExtension(catalog, fileNames, cores);
    }

    private static String voteByExtension(SystemCatalog catalog, List<String> fileNames, List<CoreInfo> cores) {
        if (fileNames == null || fileNames.isEmpty() || cores == null || cores.isEmpty()) {
            return null;
        }
        Map<String, Integer> extCounts = new LinkedHashMap<>();
        for (String fileName : fileNames) {
            String ext = extensionOf(fileName);
            if (ext.isEmpty() || IGNORED_EXTENSIONS.contains(ext)) {
                continue;
            }
            extCounts.merge(ext, 1, Integer::sum);
        }
        if (extCounts.isEmpty()) {
            return null;
        }
        Map<String, Integer> scores = new LinkedHashMap<>();
        for (SystemDef sys : catalog.systems()) {
            if (!sys.fkMapped()) {
                continue;
            }
            Set<String> supported = supportedExtensions(sys, cores);
            if (supported.isEmpty()) {
                continue;
            }
            int score = 0;
            for (Map.Entry<String, Integer> e : extCounts.entrySet()) {
                if (supported.contains(e.getKey())) {
                    score += e.getValue();
                }
            }
            if (score > 0) {
                scores.put(sys.key(), score);
            }
        }
        int best = 0;
        String bestKey = null;
        boolean tie = false;
        for (Map.Entry<String, Integer> e : scores.entrySet()) {
            if (e.getValue() > best) {
                best = e.getValue();
                bestKey = e.getKey();
                tie = false;
            } else if (e.getValue() == best) {
                tie = true;
            }
        }
        return tie ? null : bestKey;
    }

    private static Set<String> supportedExtensions(SystemDef sys, List<CoreInfo> cores) {
        Set<String> out = new HashSet<>();
        for (CoreInfo core : LaunchResolver.candidateCores(sys, cores)) {
            if (core.supportedExtensions() == null) {
                continue;
            }
            for (String ext : core.supportedExtensions()) {
                if (ext != null && !ext.isBlank()) {
                    out.add(ext.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return out;
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        String name = fileName.trim();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
    }

    private static List<Alias> aliases(SystemCatalog catalog) {
        return ALIAS_CACHE.computeIfAbsent(catalog, PlatformSystemMatcher::buildAliases);
    }

    private static List<Alias> buildAliases(SystemCatalog catalog) {
        List<Alias> result = new ArrayList<>();
        // Curated aliases come first so a generic vendor-qualified baseline alias (e.g.
        // "sony playstation") cannot shadow a more specific curated one (e.g. "playstation 2").
        Map<String, String> manual = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : MANUAL_ALIASES.entrySet()) {
            SystemDef sys = catalog.find(e.getValue());
            if (sys != null && sys.fkMapped()) {
                addAlias(manual, normalize(e.getKey()), sys.key(), 2);
            }
        }
        appendSorted(result, manual);

        Map<String, String> derived = new LinkedHashMap<>();
        for (SystemDef sys : catalog.systems()) {
            if (!sys.fkMapped()) {
                continue;
            }
            addAlias(derived, normalize(sys.key()), sys.key(), 2);
            String name = sys.name() == null ? "" : sys.name();
            for (String part : name.split("/")) {
                String normalized = normalize(part);
                if (normalized.isEmpty()) {
                    continue;
                }
                addAlias(derived, normalized, sys.key(), 2);
                String stripped = stripVendor(normalized);
                if (!stripped.isEmpty() && !stripped.equals(normalized)) {
                    addAlias(derived, stripped, sys.key(), 3);
                }
            }
        }
        // FK baseline aliases: only long enough phrases that identify one system unambiguously.
        Map<String, Set<String>> aliasOwners = new LinkedHashMap<>();
        for (SystemDef sys : catalog.systems()) {
            if (!sys.fkMapped()) {
                continue;
            }
            for (String alias : sys.aliases()) {
                String normalized = normalize(alias);
                if (normalized.length() < 4) {
                    continue;
                }
                aliasOwners.computeIfAbsent(normalized, k -> new LinkedHashSet<>()).add(sys.key());
            }
        }
        for (SystemDef sys : catalog.systems()) {
            if (!sys.fkMapped()) {
                continue;
            }
            for (String alias : sys.aliases()) {
                String normalized = normalize(alias);
                if (normalized.length() < 4) {
                    continue;
                }
                Set<String> owners = aliasOwners.get(normalized);
                if (owners == null || owners.size() != 1) {
                    continue;
                }
                addAlias(derived, normalized, sys.key(), 4);
            }
        }
        appendSorted(result, derived);
        return List.copyOf(result);
    }

    private static void appendSorted(List<Alias> result, Map<String, String> phrases) {
        List<Alias> list = new ArrayList<>();
        for (Map.Entry<String, String> e : phrases.entrySet()) {
            list.add(new Alias(e.getKey(), e.getValue()));
        }
        list.sort(Comparator.comparingInt((Alias a) -> a.phrase().length()).reversed()
                .thenComparing(Alias::phrase));
        result.addAll(list);
    }

    private static void addAlias(Map<String, String> phrases, String phrase, String systemKey, int minLength) {
        if (phrase == null) {
            return;
        }
        String p = phrase.trim();
        if (p.length() < minLength) {
            return;
        }
        phrases.putIfAbsent(p, systemKey);
    }

    private static String stripVendor(String normalized) {
        for (String prefix : VENDOR_PREFIXES) {
            if (normalized.startsWith(prefix)) {
                return normalized.substring(prefix.length()).trim();
            }
        }
        return normalized;
    }

    /** Lower-case and collapse every run of non-ASCII-alphanumeric characters into one space. */
    static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        boolean pendingSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = Character.toLowerCase(raw.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                if (pendingSpace && sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(c);
                pendingSpace = false;
            } else {
                pendingSpace = true;
            }
        }
        return sb.toString();
    }

    /** Phrase occurrence bounded by spaces (the normalized string has single-space separators). */
    private static boolean containsPhrase(String normalizedName, String phrase) {
        int from = 0;
        while (true) {
            int idx = normalizedName.indexOf(phrase, from);
            if (idx < 0) {
                return false;
            }
            int before = idx - 1;
            int after = idx + phrase.length();
            boolean leftOk = before < 0 || normalizedName.charAt(before) == ' ';
            boolean rightOk = after >= normalizedName.length() || normalizedName.charAt(after) == ' ';
            if (leftOk && rightOk) {
                return true;
            }
            from = idx + 1;
        }
    }

    private static Map<String, String> buildManualAliases() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("fc", "nes");
        m.put("famicom", "nes");
        m.put("nes", "nes");
        m.put("sfc", "snes");
        m.put("super famicom", "snes");
        m.put("super nintendo", "snes");
        m.put("snes", "snes");
        m.put("gb", "gb");
        m.put("gameboy", "gb");
        m.put("game boy", "gb");
        m.put("gbc", "gb");
        m.put("gba", "gba");
        m.put("game boy advance", "gba");
        m.put("n64", "n64");
        m.put("nintendo 64", "n64");
        m.put("nds", "nds");
        m.put("nintendo ds", "nds");
        m.put("ps1", "psx");
        m.put("psx", "psx");
        m.put("playstation", "psx");
        m.put("psp", "psp");
        m.put("playstation portable", "psp");
        m.put("md", "segaMD");
        m.put("genesis", "segaMD");
        m.put("megadrive", "segaMD");
        m.put("mega drive", "segaMD");
        m.put("sega mega drive", "segaMD");
        m.put("sms", "segaMS");
        m.put("master system", "segaMS");
        m.put("gg", "segaGG");
        m.put("game gear", "segaGG");
        m.put("sega cd", "segaCD");
        m.put("segacd", "segaCD");
        m.put("mega cd", "segaCD");
        m.put("32x", "sega32x");
        m.put("sega 32x", "sega32x");
        m.put("saturn", "segaSaturn");
        m.put("pce", "pce");
        m.put("pc engine", "pce");
        m.put("turbografx", "pce");
        m.put("turbografx 16", "pce");
        m.put("pcfx", "pcfx");
        m.put("pc fx", "pcfx");
        m.put("ws", "ws");
        m.put("wonderswan", "ws");
        m.put("ngp", "ngp");
        m.put("ngpc", "ngp");
        m.put("neogeo pocket", "ngp");
        m.put("vb", "vb");
        m.put("virtual boy", "vb");
        m.put("atari 2600", "atari2600");
        m.put("2600", "atari2600");
        m.put("atari 5200", "atari5200");
        m.put("5200", "atari5200");
        m.put("atari 7800", "atari7800");
        m.put("7800", "atari7800");
        m.put("jaguar", "jaguar");
        m.put("lynx", "lynx");
        m.put("coleco", "coleco");
        m.put("colecovision", "coleco");
        m.put("c64", "c64");
        m.put("commodore 64", "c64");
        m.put("amiga", "amiga");
        m.put("pet", "pet");
        m.put("plus4", "plus4");
        m.put("plus 4", "plus4");
        m.put("vic20", "vic20");
        m.put("vic 20", "vic20");
        m.put("3do", "3do");
        m.put("3ds", "3ds");
        m.put("dos", "dos");
        m.put("ms dos", "dos");
        m.put("arcade", "arcade");
        m.put("capcom", "arcade");
        m.put("cps", "arcade");
        m.put("neogeo", "arcade");
        m.put("neo geo", "arcade");
        m.put("fbneo", "arcade");
        m.put("finalburn", "arcade");
        // PlayStation family
        m.put("ps2", "ps2");
        m.put("playstation 2", "ps2");
        m.put("playstation ii", "ps2");
        m.put("ps3", "ps3");
        m.put("playstation 3", "ps3");
        m.put("playstation iii", "ps3");
        m.put("ps4", "ps4");
        m.put("playstation 4", "ps4");
        m.put("playstation iv", "ps4");
        m.put("ps5", "ps5");
        m.put("playstation 5", "ps5");
        m.put("playstation v", "ps5");
        m.put("psvita", "psvita");
        m.put("ps vita", "psvita");
        m.put("playstation vita", "psvita");
        // Sega Dreamcast
        m.put("dc", "dreamcast");
        m.put("dreamcast", "dreamcast");
        m.put("sega dreamcast", "dreamcast");
        // Nintendo GameCube / Wii / Switch
        m.put("ngc", "gc");
        m.put("gc", "gc");
        m.put("gamecube", "gc");
        m.put("game cube", "gc");
        m.put("nintendo gamecube", "gc");
        m.put("wii", "wii");
        m.put("wii u", "wiiu");
        m.put("wiiu", "wiiu");
        m.put("switch", "switch");
        m.put("switch 2", "switch2");
        m.put("switch2", "switch2");
        // Xbox
        m.put("xbox", "xbox");
        m.put("xbox 360", "xbox360");
        m.put("x360", "xbox360");
        m.put("xbox one", "xboxone");
        // MSX / NEC / Sharp Japanese computers
        m.put("msx", "msx1");
        m.put("msx2", "msx2");
        m.put("msx turbo r", "msxturbor");
        m.put("msxturbor", "msxturbor");
        m.put("x68000", "x68000");
        m.put("x68k", "x68000");
        m.put("sharp x68000", "x68000");
        m.put("pc98", "pc98");
        m.put("pc 98", "pc98");
        m.put("pc 9801", "pc98");
        m.put("nec pc 9801", "pc98");
        m.put("pc88", "pc88");
        m.put("pc 88", "pc88");
        m.put("pc 8801", "pc88");
        m.put("nec pc 8801", "pc88");
        // ScummVM / Neo Geo CD / Intellivision / CD-i
        m.put("scummvm", "scummvm");
        m.put("ngcd", "neogeocd");
        m.put("neo geo cd", "neogeocd");
        m.put("neogeo cd", "neogeocd");
        m.put("intv", "intellivision");
        m.put("intellivision", "intellivision");
        m.put("cdi", "cdi");
        m.put("cd i", "cdi");
        m.put("philips cd i", "cdi");
        // 8/16-bit home computers
        m.put("zx spectrum", "zxspectrum");
        m.put("zx81", "zx81");
        m.put("zx 81", "zx81");
        m.put("atari st", "atarist");
        m.put("atarist", "atarist");
        m.put("atari 800", "atari800");
        m.put("atari800", "atari800");
        m.put("apple ii", "apple2");
        m.put("apple 2", "apple2");
        m.put("appleii", "apple2");
        m.put("apple iigs", "apple2gs");
        m.put("apple 2 gs", "apple2gs");
        m.put("amstrad cpc", "amstradcpc");
        m.put("cpc", "amstradcpc");
        m.put("gx4000", "gx4000");
        m.put("sg 1000", "sg1000");
        m.put("sg1000", "sg1000");
        // Handhelds / others
        m.put("game watch", "gw");
        m.put("gw", "gw");
        m.put("ngage", "ngage");
        m.put("n gage", "ngage");
        m.put("vectrex", "vectrex");
        m.put("jaguar cd", "atarijaguarcd");
        return Collections.unmodifiableMap(m);
    }
}

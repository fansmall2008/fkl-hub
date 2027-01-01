package com.fkl.hub.agent.retro;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Built-in system catalogue derived from the Frontend-Killer {@code webplayer-systems.json}
 * and extended with the full FK baseline ({@code systems-catalog-fk.json}).
 * Provides per-system recommended cores, BIOS tables and BIOS groups, plus the mapping from
 * libretro core ids to FK system keys ({@code systemKey}).
 */
public final class SystemCatalog {

    private static final String RESOURCE = "/com/fkl/hub/agent/systems-catalog.json";

    /**
     * FK baseline systems ({@code system-baseline.json}): one entry per FK system id with
     * {@code id}, {@code key}, {@code name}, {@code extensions} and {@code aliases}.
     */
    private static final String FK_RESOURCE = "/com/fkl/hub/agent/systems-catalog-fk.json";

    /**
     * Extra libretro core ids that are not listed verbatim in the EmulatorJS-derived catalog
     * but are commonly installed in RetroArch and can run the given systems.
     */
    private static final Map<String, List<String>> EXTRA_CORE_SYSTEMS = buildExtraCoreSystems();

    /** Folded {@code .info} systemid / systemname tokens that differ from every catalog key. */
    private static final Map<String, List<String>> DERIVE_HINTS = buildDeriveHints();

    private static final class Holder {
        private static final SystemCatalog INSTANCE = loadDefaultInternal();
    }

    private final List<SystemDef> systems;
    private final Map<String, SystemDef> byKey;
    private final Map<Long, SystemDef> byFkId;
    private final Map<String, List<String>> coreToSystemKeys;
    /** Folded alias (key/name/baseline alias) → FK-mapped system keys, for dynamic core derivation. */
    private final Map<String, Set<String>> fkAliasIndex;

    public record BiosSpec(String file, String desc, String requirement, String md5,
                           String region, String alias, String coreOnly) {
    }

    public record BiosProfile(String id, String title, List<String> items,
                              List<String> optionalItems, Map<String, String> options) {
    }

    public record BiosGroup(String id, String type, String title, boolean required,
                            String defaultFile, String defaultProfile, List<String> items,
                            List<String> optionalItems, boolean allowCustom,
                            List<String> customExtensions, List<BiosProfile> profiles,
                            Map<String, String> options) {
    }

    public record SystemDef(String key, String name, String defaultCore, List<String> cores,
                            List<Long> fkSystemIds, List<BiosSpec> bios, String biosCoreOnly,
                            List<BiosGroup> biosGroups, List<String> extensions,
                            List<String> aliases) {

        /** Whether any FK platform (scraper system) maps to this system key. */
        public boolean fkMapped() {
            return fkSystemIds != null && !fkSystemIds.isEmpty();
        }
    }

    public static SystemCatalog getDefault() {
        return Holder.INSTANCE;
    }

    SystemCatalog(List<SystemDef> systems, Map<String, List<String>> extraCoreSystems) {
        this.systems = Collections.unmodifiableList(new ArrayList<>(systems));
        Map<String, SystemDef> map = new LinkedHashMap<>();
        Map<Long, SystemDef> idMap = new LinkedHashMap<>();
        Map<String, Set<String>> coreMap = new LinkedHashMap<>();
        for (SystemDef def : systems) {
            map.put(def.key(), def);
            if (def.fkSystemIds() != null) {
                for (Long id : def.fkSystemIds()) {
                    if (id != null) {
                        idMap.putIfAbsent(id, def);
                    }
                }
            }
            if (!def.fkMapped()) {
                // Systems without any FK platform mapping (e.g. "mame", "c128") can never be a
                // platform systemKey, so they are not part of playableSystems.
                continue;
            }
            for (String core : def.cores()) {
                registerCore(coreMap, core, def.key());
            }
            if (def.defaultCore() != null && !def.defaultCore().isBlank()) {
                registerCore(coreMap, def.defaultCore(), def.key());
            }
        }
        for (Map.Entry<String, List<String>> e : extraCoreSystems.entrySet()) {
            for (String systemKey : e.getValue()) {
                SystemDef def = map.get(systemKey);
                if (def != null && def.fkMapped()) {
                    registerCore(coreMap, e.getKey(), systemKey);
                }
            }
        }
        this.byKey = Collections.unmodifiableMap(map);
        this.byFkId = Collections.unmodifiableMap(idMap);
        Map<String, List<String>> frozen = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> e : coreMap.entrySet()) {
            frozen.put(e.getKey(), Collections.unmodifiableList(new ArrayList<>(e.getValue())));
        }
        this.coreToSystemKeys = Collections.unmodifiableMap(frozen);
        this.fkAliasIndex = buildFkAliasIndex(this.systems);
    }

    private static void registerCore(Map<String, Set<String>> coreMap, String core, String systemKey) {
        if (core == null || core.isBlank()) {
            return;
        }
        coreMap.computeIfAbsent(normalizeCoreId(core), k -> new LinkedHashSet<>()).add(systemKey);
    }

    private static SystemCatalog loadDefaultInternal() {
        ObjectMapper mapper = new ObjectMapper();
        try (InputStream in = SystemCatalog.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing resource " + RESOURCE);
            }
            JsonNode root = mapper.readTree(in);
            List<SystemDef> systems = new ArrayList<>();
            for (JsonNode s : root.path("systems")) {
                String key = s.path("key").asText("");
                String name = s.path("name").asText("");
                String defaultCore = s.path("defaultCore").asText("");
                List<String> cores = new ArrayList<>();
                for (JsonNode c : s.path("cores")) {
                    cores.add(c.asText());
                }
                List<Long> fkIds = new ArrayList<>();
                for (JsonNode id : s.path("fkSystemIds")) {
                    fkIds.add(id.asLong());
                }
                List<BiosSpec> bios = new ArrayList<>();
                for (JsonNode b : s.path("bios")) {
                    bios.add(new BiosSpec(
                            text(b, "file"), text(b, "desc"), text(b, "requirement"),
                            text(b, "md5"), text(b, "region"), text(b, "alias"), text(b, "coreOnly")));
                }
                List<BiosGroup> groups = new ArrayList<>();
                for (JsonNode g : s.path("biosGroups")) {
                    List<String> items = strList(g.path("items"));
                    List<String> optionalItems = strList(g.path("optionalItems"));
                    List<String> customExt = strList(g.path("customExtensions"));
                    List<BiosProfile> profiles = new ArrayList<>();
                    for (JsonNode p : g.path("profiles")) {
                        profiles.add(new BiosProfile(
                                text(p, "id"), text(p, "title"), strList(p.path("items")),
                                strList(p.path("optionalItems")), strMap(p.path("options"))));
                    }
                    groups.add(new BiosGroup(
                            text(g, "id"), text(g, "type"), text(g, "title"),
                            g.path("required").asBoolean(false),
                            text(g, "defaultFile"), text(g, "defaultProfile"),
                            items, optionalItems, g.path("allowCustom").asBoolean(false),
                            customExt, profiles, strMap(g.path("options"))));
                }
                systems.add(new SystemDef(key, name, defaultCore, Collections.unmodifiableList(cores),
                        Collections.unmodifiableList(fkIds), Collections.unmodifiableList(bios),
                        text(s, "biosCoreOnly"), Collections.unmodifiableList(groups),
                        Collections.emptyList(), Collections.emptyList()));
            }
            mergeFkCatalog(mapper, systems);
            return new SystemCatalog(systems, EXTRA_CORE_SYSTEMS);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load system catalog " + RESOURCE, e);
        }
    }

    /**
     * Merge the FK baseline catalog into the hand-curated one: existing keys receive the baseline
     * extensions and aliases, uncovered baseline ids become additional systems that are mapped to
     * FK (and therefore resolvable) but carry no recommended cores or BIOS of their own.
     */
    private static void mergeFkCatalog(ObjectMapper mapper, List<SystemDef> systems) {
        try (InputStream in = SystemCatalog.class.getResourceAsStream(FK_RESOURCE)) {
            if (in == null) {
                return;
            }
            JsonNode root = mapper.readTree(in);
            Map<String, Integer> indexByKey = new LinkedHashMap<>();
            for (int i = 0; i < systems.size(); i++) {
                indexByKey.put(systems.get(i).key(), i);
            }
            Set<String> knownKeys = new LinkedHashSet<>(indexByKey.keySet());
            Map<String, List<String>> extraExtensions = new LinkedHashMap<>();
            Map<String, List<String>> extraAliases = new LinkedHashMap<>();
            List<SystemDef> additions = new ArrayList<>();
            for (JsonNode s : root.path("systems")) {
                String key = text(s, "key");
                if (key.isBlank()) {
                    continue;
                }
                List<String> extensions = strList(s.path("extensions"));
                List<String> aliases = strList(s.path("aliases"));
                if (indexByKey.containsKey(key)) {
                    mergeInto(extraExtensions.computeIfAbsent(key, k -> new ArrayList<>()), extensions);
                    mergeInto(extraAliases.computeIfAbsent(key, k -> new ArrayList<>()), aliases);
                } else if (knownKeys.add(key)) {
                    long id = s.path("id").asLong();
                    additions.add(new SystemDef(key, text(s, "name"), "", Collections.emptyList(),
                            Collections.singletonList(id), Collections.emptyList(), "",
                            Collections.emptyList(), extensions, aliases));
                }
            }
            for (int i = 0; i < systems.size(); i++) {
                SystemDef sys = systems.get(i);
                List<String> ext = extraExtensions.get(sys.key());
                List<String> aliases = extraAliases.get(sys.key());
                if (ext == null && aliases == null) {
                    continue;
                }
                systems.set(i, new SystemDef(sys.key(), sys.name(), sys.defaultCore(), sys.cores(),
                        sys.fkSystemIds(), sys.bios(), sys.biosCoreOnly(), sys.biosGroups(),
                        ext == null ? sys.extensions() : Collections.unmodifiableList(ext),
                        aliases == null ? sys.aliases() : Collections.unmodifiableList(aliases)));
            }
            systems.addAll(additions);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load FK system catalog " + FK_RESOURCE, e);
        }
    }

    private static void mergeInto(List<String> target, List<String> values) {
        for (String value : values) {
            if (value != null && !value.isBlank() && !target.contains(value)) {
                target.add(value);
            }
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? "" : v.asText("");
    }

    private static List<String> strList(JsonNode arr) {
        List<String> list = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode n : arr) {
                list.add(n.asText());
            }
        }
        return Collections.unmodifiableList(list);
    }

    private static Map<String, String> strMap(JsonNode obj) {
        if (obj == null || !obj.isObject() || obj.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> map = new LinkedHashMap<>();
        obj.fields().forEachRemaining(e -> map.put(e.getKey(), e.getValue().asText()));
        return Collections.unmodifiableMap(map);
    }

    public List<SystemDef> systems() {
        return systems;
    }

    public SystemDef find(String systemKey) {
        return systemKey == null ? null : byKey.get(systemKey);
    }

    /**
     * Catalog system owning a FK baseline system id, or {@code null} when the id is unknown.
     */
    public SystemDef findByFkId(Long fkSystemId) {
        return fkSystemId == null ? null : byFkId.get(fkSystemId);
    }

    /**
     * FK system keys runnable by the given libretro core id. The id is matched
     * case-insensitively against the catalog cores and the built-in alias table.
     * Only systems mapped to FK platforms are returned.
     */
    public List<String> systemKeysForCore(String coreId) {
        if (coreId == null || coreId.isBlank()) {
            return Collections.emptyList();
        }
        List<String> keys = coreToSystemKeys.get(normalizeCoreId(coreId));
        return keys != null ? keys : Collections.emptyList();
    }

    /**
     * Derive the FK system keys a libretro core can run from the {@code systemid} / {@code systemname}
     * fields of its {@code .info} file.
     *
     * <p>Supported extensions are deliberately ignored: values such as {@code bin}, {@code game} or
     * media formats are shared by too many unrelated systems and produce false positives.</p>
     */
    public List<String> deriveSystemKeysForCore(String systemId, String systemName) {
        boolean hasId = systemId != null && !systemId.isBlank();
        boolean hasName = systemName != null && !systemName.isBlank();
        if (!hasId && !hasName) {
            return Collections.emptyList();
        }
        Set<String> keys = new LinkedHashSet<>();
        if (hasId) {
            String folded = foldAlias(systemId.trim());
            lookupDerived(folded, keys);
            if (folded.startsWith("commodore")) {
                // VICE .info files use ids such as "commodore_c64".
                lookupDerived(folded.substring("commodore".length()), keys);
            }
        }
        if (hasName) {
            String name = systemName.trim();
            for (String part : name.split("[/()|]")) {
                lookupDerived(foldAlias(part), keys);
            }
            lookupDerived(foldAlias(name), keys);
        }
        if (keys.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        for (String key : keys) {
            SystemDef def = byKey.get(key);
            if (def != null && def.fkMapped()) {
                out.add(key);
            }
        }
        Collections.sort(out);
        return Collections.unmodifiableList(out);
    }

    private void lookupDerived(String folded, Set<String> keys) {
        if (folded == null || folded.length() < 2) {
            return;
        }
        Set<String> hit = fkAliasIndex.get(folded);
        if (hit != null) {
            keys.addAll(hit);
        }
        List<String> hints = DERIVE_HINTS.get(folded);
        if (hints != null) {
            keys.addAll(hints);
        }
    }

    public static String normalizeCoreId(String coreId) {
        String id = coreId.trim().toLowerCase(Locale.ROOT);
        if (id.endsWith("_libretro")) {
            id = id.substring(0, id.length() - "_libretro".length());
        }
        return id;
    }

    /** Lower-case ASCII letters and digits only, used to match {@code .info} tokens loosely. */
    private static String foldAlias(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = Character.toLowerCase(raw.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static Map<String, Set<String>> buildFkAliasIndex(List<SystemDef> systems) {
        Map<String, String> keyOwner = new LinkedHashMap<>();
        for (SystemDef def : systems) {
            keyOwner.put(foldAlias(def.key()), def.key());
        }
        Map<String, Set<String>> index = new LinkedHashMap<>();
        for (SystemDef def : systems) {
            if (!def.fkMapped()) {
                continue;
            }
            addFkAlias(index, keyOwner, def.key(), def.key());
            String name = def.name() == null ? "" : def.name();
            for (String part : name.split("[/()|]")) {
                addFkAlias(index, keyOwner, part, def.key());
            }
            addFkAlias(index, keyOwner, name, def.key());
            for (String alias : def.aliases()) {
                addFkAlias(index, keyOwner, alias, def.key());
            }
        }
        Map<String, Set<String>> frozen = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> e : index.entrySet()) {
            frozen.put(e.getKey(), Collections.unmodifiableSet(e.getValue()));
        }
        return Collections.unmodifiableMap(frozen);
    }

    private static void addFkAlias(Map<String, Set<String>> index, Map<String, String> keyOwner,
                                   String raw, String systemKey) {
        String folded = foldAlias(raw);
        if (folded.length() < 2) {
            return;
        }
        String owner = keyOwner.get(folded);
        if (owner != null && !owner.equals(systemKey)) {
            // A stray alias that equals another system key (e.g. vic20's legacy "c64" nom).
            return;
        }
        index.computeIfAbsent(folded, k -> new LinkedHashSet<>()).add(systemKey);
    }

    private static Map<String, List<String>> buildDeriveHints() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("supernes", List.of("snes"));
        m.put("intv", List.of("intellivision"));
        m.put("handheldelectronic", List.of("gw"));
        m.put("bk0010", List.of("bk"));
        m.put("bk0011m", List.of("bk"));
        m.put("rpgmaker20002003gameengine", List.of("easyrpg"));
        m.put("palmos", List.of("palm"));
        m.put("lutro", List.of("lutro"));
        m.put("j2me", List.of("j2me"));
        m.put("necpc9801", List.of("pc98"));
        m.put("necpc8801", List.of("pc88"));
        m.put("doom", List.of("prboom"));
        m.put("mame", List.of("arcade"));
        m.put("mess", List.of("arcade"));
        m.put("fbalpha", List.of("arcade"));
        m.put("cpsystemi", List.of("arcade"));
        m.put("cpsystemii", List.of("arcade"));
        m.put("cpsystemiii", List.of("arcade"));
        m.put("neocd", List.of("neogeocd"));
        m.put("samcoupe", List.of("samcoupe"));
        m.put("supercassettevision", List.of("scv"));
        m.put("pcxt", List.of("dos"));
        return Collections.unmodifiableMap(m);
    }

    private static Map<String, List<String>> buildExtraCoreSystems() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        // PlayStation
        m.put("beetle_psx_hw", List.of("psx"));
        m.put("beetle_psx", List.of("psx"));
        m.put("mednafen_psx", List.of("psx"));
        // Saturn
        m.put("beetle_saturn", List.of("segaSaturn"));
        m.put("mednafen_saturn", List.of("segaSaturn"));
        m.put("yabasanshiro", List.of("segaSaturn"));
        m.put("kronos", List.of("segaSaturn"));
        // SNES
        m.put("snes9x2010", List.of("snes"));
        m.put("snes9x_next", List.of("snes"));
        m.put("bsnes", List.of("snes"));
        m.put("bsnes_hd_beta", List.of("snes"));
        m.put("bsnes_mercury_balanced", List.of("snes"));
        m.put("mesen-s", List.of("snes"));
        // NES
        m.put("quicknes", List.of("nes"));
        m.put("mesen", List.of("nes"));
        // N64
        m.put("mupen64plus", List.of("n64"));
        // Game Boy / GBA
        m.put("sameboy", List.of("gb"));
        m.put("vba_next", List.of("gba"));
        m.put("vbam", List.of("gba"));
        // Sega
        m.put("genesis_plus_gx_wide", List.of("segaMD", "segaGG", "segaCD", "segaMS"));
        m.put("blastem", List.of("segaMD"));
        // Commodore
        m.put("vice_x64", List.of("c64"));
        // Arcade
        m.put("mame2000", List.of("arcade"));
        m.put("mame", List.of("arcade"));
        m.put("fbalpha2012", List.of("arcade"));
        m.put("fbalpha", List.of("arcade"));
        m.put("mame2003_midway", List.of("arcade"));
        // Atari
        m.put("stella", List.of("atari2600"));
        // NEC
        m.put("beetle_ngp", List.of("ngp"));
        m.put("beetle_pce", List.of("pce"));
        m.put("beetle_pce_fast", List.of("pce"));
        m.put("mednafen_pce_fast", List.of("pce"));
        m.put("mednafen_supergrafx", List.of("pce"));
        m.put("beetle_supergrafx", List.of("pce"));
        m.put("beetle_pcfx", List.of("pcfx"));
        m.put("beetle_wswan", List.of("ws"));
        m.put("mednafen_vb", List.of("vb"));
        // Atari Lynx
        m.put("beetle_lynx", List.of("lynx"));
        // DOS
        m.put("dosbox_core", List.of("dos"));
        return Collections.unmodifiableMap(m);
    }
}

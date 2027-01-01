package com.fkl.hub.agent.launch;

import com.fkl.hub.agent.retro.SystemCatalog;
import com.fkl.hub.agent.retro.SystemCatalog.BiosGroup;
import com.fkl.hub.agent.retro.SystemCatalog.BiosProfile;
import com.fkl.hub.agent.retro.SystemCatalog.BiosSpec;
import com.fkl.hub.agent.retro.SystemCatalog.SystemDef;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Resolves which BIOS files a launch needs from the built-in catalog, the local availability set
 * and the user's per-group overrides. Group rules mirror the Frontend-Killer web player
 * ({@code WebPlayerBiosSchemaSupport}):
 *
 * <ul>
 *   <li>{@code one}: exactly one file out of {@code items} (override, then {@code defaultFile},
 *       then the first available item; with {@code allowCustom} an available file with a matching
 *       extension is used as a last resort)</li>
 *   <li>{@code all}: every item is required</li>
 *   <li>{@code multi}: any subset of {@code items}, at least one when the group is required</li>
 *   <li>{@code profile}: items, optional items and core options of the selected profile</li>
 * </ul>
 *
 * <p>Staging: when the group was overridden or the core has a built-in core-option mapping
 * (e.g. {@code pcsx_rearmed_bios} for PCSX-ReARMed) only the selected files are staged and the
 * option is written into the appendconfig; otherwise every available file of the group (plus
 * unreferenced catalog entries) is staged and the core picks the right one by itself
 * ({@link BiosPlan#coreAutoSelect()}).</p>
 */
public final class BiosResolver {

    /** Built-in mapping: a catalog group feeds one libretro core option. */
    public record CoreOptionRule(String groupId, String optionKey) {
    }

    /**
     * Result of BIOS resolution.
     *
     * @param applicable       false when the system has no BIOS or its {@code biosCoreOnly} core
     *                         does not match the running core
     * @param selectedFiles    files chosen by the group rules (catalog canonical names)
     * @param stagedFiles      files to expose to the core through the staged system directory
     * @param configOverrides  RetroArch config keys to write into the appendconfig
     * @param missingRequired  required BIOS files that are not available; blocks the launch
     * @param coreAutoSelect   true when the core receives several candidates and picks one itself
     * @param notes            human readable remarks (warnings) for the user
     */
    public record BiosPlan(
            boolean applicable,
            List<String> selectedFiles,
            List<String> stagedFiles,
            Map<String, String> configOverrides,
            List<String> missingRequired,
            boolean coreAutoSelect,
            List<String> notes) {

        public BiosPlan {
            selectedFiles = List.copyOf(selectedFiles == null ? List.of() : selectedFiles);
            stagedFiles = List.copyOf(stagedFiles == null ? List.of() : stagedFiles);
            configOverrides = Collections.unmodifiableMap(new LinkedHashMap<>(
                    configOverrides == null ? Map.of() : configOverrides));
            missingRequired = List.copyOf(missingRequired == null ? List.of() : missingRequired);
            notes = List.copyOf(notes == null ? List.of() : notes);
        }
    }

    /** Plan for systems without applicable BIOS. */
    public static final BiosPlan NONE = new BiosPlan(false, List.of(), List.of(), Map.of(), List.of(), false, List.of());

    private static final Map<String, Map<String, CoreOptionRule>> CORE_OPTION_RULES = buildCoreOptionRules();

    private BiosResolver() {
    }

    private static Map<String, Map<String, CoreOptionRule>> buildCoreOptionRules() {
        Map<String, Map<String, CoreOptionRule>> rules = new LinkedHashMap<>();
        // PCSX-ReARMed picks its PlayStation BIOS through the pcsx_rearmed_bios core option.
        rules.put("psx", Map.of("pcsx_rearmed", new CoreOptionRule("main", "pcsx_rearmed_bios")));
        return Collections.unmodifiableMap(rules);
    }

    /** Built-in core option rule for the pair ({@code systemKey}, {@code coreId}), or {@code null}. */
    public static CoreOptionRule coreOptionRule(String systemKey, String coreId) {
        if (systemKey == null || coreId == null) {
            return null;
        }
        Map<String, CoreOptionRule> byCore = CORE_OPTION_RULES.get(systemKey);
        return byCore == null ? null : byCore.get(normCore(coreId));
    }

    /**
     * Resolve the BIOS plan of one launch.
     *
     * @param system         catalog entry of the game's system
     * @param coreId         libretro core id about to run
     * @param availableNames base names of BIOS files available locally (cache and RetroArch
     *                       system directory) or downloadable from FK
     * @param overrides      group id to selection ({@code syskey}/{@code platform} merged)
     */
    public static BiosPlan resolve(SystemDef system, String coreId, Collection<String> availableNames,
                                   Map<String, String> overrides) {
        if (system == null) {
            return NONE;
        }
        String core = normCore(coreId);
        if (!isBlank(system.biosCoreOnly()) && !normCore(system.biosCoreOnly()).equals(core)) {
            return NONE;
        }
        boolean hasTable = system.bios() != null && !system.bios().isEmpty();
        boolean hasGroups = system.biosGroups() != null && !system.biosGroups().isEmpty();
        if (!hasTable && !hasGroups) {
            return NONE;
        }
        Resolution resolution = new Resolution(system, core, availableNames, overrides);
        return resolution.run();
    }

    /**
     * Actual available file name satisfying {@code file} (exact match, or the catalog alias of the
     * entry), or {@code null} when the file is not available.
     */
    public static String resolveAvailableName(SystemDef system, String file, Collection<String> availableNames) {
        return new Availability(availableNames).resolve(system, file);
    }

    private static String normCore(String id) {
        return SystemCatalog.normalizeCoreId(id == null ? "" : id).replace('-', '_');
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** Strips any directory part; returns {@code null} for empty or traversal names. */
    private static String baseName(String name) {
        if (name == null) {
            return null;
        }
        String s = name.trim().replace('\\', '/');
        int slash = s.lastIndexOf('/');
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        s = s.trim();
        if (s.isEmpty() || ".".equals(s) || "..".equals(s)) {
            return null;
        }
        return s;
    }

    private static BiosSpec findSpec(SystemDef system, String file) {
        if (system == null || system.bios() == null || file == null) {
            return null;
        }
        for (BiosSpec spec : system.bios()) {
            if (spec != null && spec.file() != null && spec.file().equalsIgnoreCase(file.trim())) {
                return spec;
            }
        }
        return null;
    }

    /** Available BIOS names indexed case-insensitively, mapping to the actual local spelling. */
    private static final class Availability {
        private final Map<String, String> byLower = new LinkedHashMap<>();

        Availability(Collection<String> names) {
            if (names != null) {
                for (String n : names) {
                    String base = baseName(n);
                    if (base != null) {
                        byLower.putIfAbsent(base.toLowerCase(Locale.ROOT), base);
                    }
                }
            }
        }

        String resolve(SystemDef system, String file) {
            String name = baseName(file);
            if (name == null) {
                return null;
            }
            String direct = byLower.get(name.toLowerCase(Locale.ROOT));
            if (direct != null) {
                return direct;
            }
            BiosSpec spec = findSpec(system, name);
            if (spec != null && !isBlank(spec.alias())) {
                String alias = baseName(spec.alias());
                if (alias != null) {
                    return byLower.get(alias.toLowerCase(Locale.ROOT));
                }
            }
            return null;
        }
    }

    /** Mutable working state of one {@link #resolve} call. */
    private static final class Resolution {
        private final SystemDef system;
        private final String coreId;
        private final Availability avail;
        private final Map<String, String> overrides;
        private final Set<String> selected = new LinkedHashSet<>();
        private final Set<String> staged = new LinkedHashSet<>();
        private final Map<String, String> config = new LinkedHashMap<>();
        private final Set<String> missing = new LinkedHashSet<>();
        private final Set<String> referenced = new LinkedHashSet<>();
        private final List<String> notes = new ArrayList<>();
        private boolean coreAutoSelect;
        private boolean includeLeftovers;

        Resolution(SystemDef system, String coreId, Collection<String> available, Map<String, String> overrides) {
            this.system = system;
            this.coreId = coreId;
            this.avail = new Availability(available);
            this.overrides = overrides == null ? Map.of() : overrides;
        }

        BiosPlan run() {
            List<BiosGroup> groups = system.biosGroups() == null ? List.of() : system.biosGroups();
            if (groups.isEmpty()) {
                resolvePlainTable();
            } else {
                for (BiosGroup group : groups) {
                    if (group != null) {
                        resolveGroup(group);
                    }
                }
                if (includeLeftovers) {
                    addLeftovers();
                }
            }
            return new BiosPlan(true, new ArrayList<>(selected), new ArrayList<>(staged), config,
                    new ArrayList<>(missing), coreAutoSelect, notes);
        }

        private void resolvePlainTable() {
            List<BiosSpec> table = system.bios() == null ? List.of() : system.bios();
            for (BiosSpec spec : table) {
                if (spec == null || isBlank(spec.file()) || !coreOnlyMatches(spec.coreOnly())) {
                    continue;
                }
                String file = spec.file().trim();
                if (isAvailable(file)) {
                    selected.add(file);
                    staged.add(file);
                } else if ("required".equalsIgnoreCase(spec.requirement())) {
                    missing.add(file);
                }
            }
            if (!staged.isEmpty()) {
                coreAutoSelect = true;
                notes.add("未内置核心选项映射：已将本机可用的 " + staged.size()
                        + " 个 BIOS 提供给核心，由核心按文件名/区域自动选择");
            }
        }

        private void resolveGroup(BiosGroup group) {
            for (String item : safe(group.items())) {
                markReferenced(item);
            }
            for (String item : safe(group.optionalItems())) {
                markReferenced(item);
            }
            for (BiosProfile profile : safe(group.profiles())) {
                if (profile == null) {
                    continue;
                }
                for (String item : safe(profile.items())) {
                    markReferenced(item);
                }
                for (String item : safe(profile.optionalItems())) {
                    markReferenced(item);
                }
            }
            String type = group.type() == null ? "" : group.type().trim().toLowerCase(Locale.ROOT);
            switch (type) {
                case "profile" -> resolveProfileGroup(group);
                case "one" -> resolveOneGroup(group);
                case "all" -> resolveAllGroup(group);
                case "multi" -> resolveMultiGroup(group);
                default -> resolveMultiGroup(group);
            }
        }

        private void resolveOneGroup(BiosGroup group) {
            List<String> items = safe(group.items());
            String override = overrideValue(group);
            String chosen = null;
            boolean viaOverride = false;
            if (!override.isEmpty()) {
                String canonical = canonicalItem(items, override);
                if (canonical != null && isAvailable(canonical)) {
                    chosen = canonical;
                    viaOverride = true;
                } else if (canonical == null && group.allowCustom()
                        && matchesCustomExtension(group, override) && isAvailable(override)) {
                    chosen = avail.resolve(system, override);
                    viaOverride = true;
                } else {
                    notes.add("BIOS 分组 " + groupLabel(group) + " 的配置值 " + override + " 不可用，已回退到自动选择");
                }
            }
            if (chosen == null) {
                String defaultFile = isBlank(group.defaultFile()) ? "" : group.defaultFile().trim();
                if (!defaultFile.isEmpty()) {
                    String canonical = canonicalItem(items, defaultFile);
                    String candidate = canonical != null ? canonical : defaultFile;
                    if (isAvailable(candidate)) {
                        chosen = candidate;
                    }
                }
            }
            if (chosen == null) {
                for (String item : items) {
                    if (isAvailable(item)) {
                        chosen = item;
                        break;
                    }
                }
            }
            if (chosen == null && group.allowCustom()) {
                chosen = firstCustomFile(group, items);
            }
            if (chosen == null) {
                if (group.required()) {
                    addMissingGroup(group, items);
                }
                return;
            }
            selected.add(chosen);
            CoreOptionRule rule = coreOptionRule(system.key(), coreId);
            boolean mapped = rule != null && rule.groupId() != null && rule.groupId().equalsIgnoreCase(group.id());
            if (viaOverride || mapped) {
                staged.add(chosen);
                if (mapped) {
                    config.put(rule.optionKey(), chosen);
                }
            } else {
                autoStageGroup(group, List.of(chosen));
            }
        }

        private void resolveMultiGroup(BiosGroup group) {
            List<String> items = safe(group.items());
            String override = overrideValue(group);
            List<String> chosen = new ArrayList<>();
            boolean viaOverride = false;
            if (!override.isEmpty()) {
                List<String> requested = splitList(override);
                boolean anyValid = false;
                for (String name : requested) {
                    String canonical = canonicalItem(items, name);
                    if (canonical != null) {
                        if (isAvailable(canonical)) {
                            if (!chosen.contains(canonical)) {
                                chosen.add(canonical);
                            }
                            anyValid = true;
                        } else {
                            notes.add("BIOS 分组 " + groupLabel(group) + " 配置的 " + canonical + " 在本地不可用");
                        }
                    } else if (group.allowCustom() && matchesCustomExtension(group, name) && isAvailable(name)) {
                        String actual = avail.resolve(system, name);
                        if (actual != null && !chosen.contains(actual)) {
                            chosen.add(actual);
                        }
                        anyValid = true;
                    } else {
                        notes.add("BIOS 分组 " + groupLabel(group) + " 的配置值 " + name + " 无效");
                    }
                }
                if (anyValid) {
                    viaOverride = true;
                } else if (!requested.isEmpty()) {
                    notes.add("BIOS 分组 " + groupLabel(group) + " 的配置值不可用，已回退到自动选择");
                }
            }
            if (!viaOverride) {
                chosen.clear();
                for (String item : items) {
                    if (isAvailable(item) && !chosen.contains(item)) {
                        chosen.add(item);
                    }
                }
            }
            if (chosen.isEmpty()) {
                if (group.required()) {
                    addMissingGroup(group, items);
                }
                return;
            }
            selected.addAll(chosen);
            if (viaOverride) {
                staged.addAll(chosen);
            } else {
                autoStageGroup(group, chosen);
            }
        }

        private void resolveAllGroup(BiosGroup group) {
            List<String> items = safe(group.items());
            List<String> chosen = new ArrayList<>();
            for (String item : items) {
                if (isAvailable(item)) {
                    chosen.add(item);
                } else if (group.required()) {
                    missing.add(item);
                }
            }
            selected.addAll(chosen);
            for (String item : chosen) {
                staged.add(item);
            }
            for (String item : safe(group.optionalItems())) {
                if (isAvailable(item)) {
                    staged.add(item);
                }
            }
        }

        private void resolveProfileGroup(BiosGroup group) {
            List<BiosProfile> profiles = safe(group.profiles());
            if (profiles.isEmpty()) {
                return;
            }
            String override = overrideValue(group);
            BiosProfile profile = null;
            if (!override.isEmpty()) {
                profile = findProfile(profiles, override);
                if (profile == null) {
                    notes.add("BIOS 分组 " + groupLabel(group) + " 的配置值 " + override + " 无效，已回退到默认配置");
                }
            }
            if (profile == null) {
                profile = findProfile(profiles, group.defaultProfile());
            }
            if (profile == null) {
                profile = profiles.get(0);
            }
            List<String> items = safe(profile.items());
            for (String item : items) {
                if (isAvailable(item)) {
                    selected.add(item);
                    staged.add(item);
                } else if (group.required()) {
                    missing.add(item);
                }
            }
            for (String item : safe(profile.optionalItems())) {
                if (isAvailable(item)) {
                    selected.add(item);
                    staged.add(item);
                }
            }
            if (group.options() != null) {
                putNonBlank(group.options(), config);
            }
            if (profile.options() != null) {
                putNonBlank(profile.options(), config);
            }
        }

        /** Stage every available file of the group plus the chosen files; core picks itself. */
        private void autoStageGroup(BiosGroup group, List<String> chosen) {
            boolean any = false;
            for (String item : safe(group.items())) {
                if (isAvailable(item)) {
                    staged.add(item);
                    any = true;
                }
            }
            for (String item : safe(group.optionalItems())) {
                if (isAvailable(item)) {
                    staged.add(item);
                    any = true;
                }
            }
            for (String item : chosen) {
                if (!isBlank(item) && isAvailable(item)) {
                    staged.add(item);
                    any = true;
                }
            }
            if (any) {
                coreAutoSelect = true;
                includeLeftovers = true;
                notes.add("BIOS 分组 " + groupLabel(group) + "：未内置核心选项映射，已将可用的 BIOS 提供给核心，由核心按文件名/区域自动选择");
            }
        }

        private void addLeftovers() {
            List<BiosSpec> table = system.bios() == null ? List.of() : system.bios();
            for (BiosSpec spec : table) {
                if (spec == null || isBlank(spec.file()) || !coreOnlyMatches(spec.coreOnly())) {
                    continue;
                }
                String file = spec.file().trim();
                if (referenced.contains(file.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                if (isAvailable(file)) {
                    staged.add(file);
                }
            }
        }

        private void addMissingGroup(BiosGroup group, List<String> items) {
            if (items.isEmpty()) {
                missing.add(groupLabel(group));
            } else {
                missing.addAll(items);
            }
        }

        private String firstCustomFile(BiosGroup group, List<String> items) {
            Set<String> itemLower = new LinkedHashSet<>();
            for (String item : items) {
                String base = baseName(item);
                if (base != null) {
                    itemLower.add(base.toLowerCase(Locale.ROOT));
                }
            }
            List<String> candidates = new ArrayList<>();
            for (String actual : avail.byLower.values()) {
                if (itemLower.contains(actual.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                if (matchesCustomExtension(group, actual)) {
                    candidates.add(actual);
                }
            }
            candidates.sort(String.CASE_INSENSITIVE_ORDER);
            return candidates.isEmpty() ? null : candidates.get(0);
        }

        private boolean isAvailable(String file) {
            return avail.resolve(system, file) != null;
        }

        private boolean coreOnlyMatches(String coreOnly) {
            return isBlank(coreOnly) || normCore(coreOnly).equals(coreId);
        }

        private String overrideValue(BiosGroup group) {
            String value = group.id() == null ? null : overrides.get(group.id());
            return value == null ? "" : value.trim();
        }

        private String groupLabel(BiosGroup group) {
            return isBlank(group.title()) ? group.id() : group.title();
        }

        private void markReferenced(String item) {
            String base = baseName(item);
            if (base != null) {
                referenced.add(base.toLowerCase(Locale.ROOT));
            }
        }
    }

    private static boolean matchesCustomExtension(BiosGroup group, String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return false;
        }
        List<String> extensions = group.customExtensions();
        if (extensions == null || extensions.isEmpty()) {
            return true;
        }
        String lower = fileName.trim().toLowerCase(Locale.ROOT);
        for (String raw : extensions) {
            String ext = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (ext.startsWith(".")) {
                ext = ext.substring(1);
            }
            if (!ext.isEmpty() && lower.endsWith("." + ext)) {
                return true;
            }
        }
        return false;
    }

    private static String canonicalItem(List<String> items, String name) {
        if (name == null) {
            return null;
        }
        String wanted = name.trim();
        for (String item : items) {
            if (item != null && item.trim().equalsIgnoreCase(wanted)) {
                return item.trim();
            }
        }
        return null;
    }

    private static BiosProfile findProfile(List<BiosProfile> profiles, String id) {
        if (isBlank(id)) {
            return null;
        }
        String wanted = id.trim();
        for (BiosProfile profile : profiles) {
            if (profile != null && profile.id() != null && profile.id().equalsIgnoreCase(wanted)) {
                return profile;
            }
        }
        return null;
    }

    private static List<String> splitList(String value) {
        List<String> result = new ArrayList<>();
        if (value == null) {
            return result;
        }
        for (String part : value.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    private static void putNonBlank(Map<String, String> source, Map<String, String> target) {
        for (Map.Entry<String, String> e : source.entrySet()) {
            if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null) {
                target.put(e.getKey().trim(), e.getValue().trim());
            }
        }
    }

    private static <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }
}

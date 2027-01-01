package com.gamelist.guardian.i18n;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * 桌面端国际化（zh / en / ja）。
 *
 * 文案存放在 classpath:/i18n/messages_{lang}.properties（UTF-8）。
 * 占位符使用 {0}、{1} 由参数依次替换，不走 MessageFormat，避免单引号被吞。
 * 未初始化时默认简体中文（保证单元测试输出稳定），启动时由
 * {@link #applySetting(String)} 按 guardian.properties 的 ui.language 切换。
 */
public final class I18n {

    public static final String SETTING_AUTO = "auto";

    public enum Lang {
        ZH("zh", "简体中文"),
        EN("en", "English"),
        JA("ja", "日本語");

        private final String code;
        private final String nativeName;

        Lang(String code, String nativeName) {
            this.code = code;
            this.nativeName = nativeName;
        }

        public String code() {
            return code;
        }

        public String nativeName() {
            return nativeName;
        }

        /** 解析显式语言设置；auto / 未知值返回 null。 */
        public static Lang fromSetting(String setting) {
            String s = setting == null ? "" : setting.trim().toLowerCase(Locale.ROOT);
            return switch (s) {
                case "zh", "zh-cn", "zh_cn", "cn", "chinese" -> ZH;
                case "en", "en-us", "en_us", "english" -> EN;
                case "ja", "ja-jp", "ja_jp", "jp", "japanese" -> JA;
                default -> null;
            };
        }

        /** 跟随系统语言的默认选择：中文 → 简体中文，日文 → 日本語，其余 → English。 */
        public static Lang systemDefault() {
            String language = Locale.getDefault().getLanguage();
            if (language == null) {
                return EN;
            }
            return switch (language.toLowerCase(Locale.ROOT)) {
                case "zh" -> ZH;
                case "ja" -> JA;
                default -> EN;
            };
        }
    }

    private static volatile Lang current = Lang.ZH;
    private static final Map<Lang, Map<String, String>> CACHE = new HashMap<>();

    private I18n() {
    }

    /**
     * 按配置值切换当前语言：auto 跟随系统语言，zh / en / ja 显式指定。
     *
     * @return 实际生效的语言
     */
    public static Lang applySetting(String setting) {
        Lang lang = Lang.fromSetting(setting);
        if (lang == null) {
            lang = Lang.systemDefault();
        }
        current = lang;
        return lang;
    }

    /** 归一化配置值：只保留 auto / zh / en / ja。 */
    public static String normalizeSetting(String setting) {
        Lang lang = Lang.fromSetting(setting);
        return lang == null ? SETTING_AUTO : lang.code();
    }

    public static Lang lang() {
        return current;
    }

    public static void setLang(Lang lang) {
        if (lang != null) {
            current = lang;
        }
    }

    /** 取当前语言文案并替换 {0}、{1}… 占位符；缺失的 key 先回退简体中文，再回退 key 本身。 */
    public static String t(String key, Object... args) {
        return t(current, key, args);
    }

    /**
     * 按指定语言取文案，不受当前语言影响；缺失的 key 同样先回退简体中文，再回退 key 本身。
     * 用于跨语言识别状态快照中按旧语言保存的占位消息。
     */
    public static String t(Lang lang, String key, Object... args) {
        if (key == null) {
            return "";
        }
        Lang target = lang == null ? current : lang;
        String pattern = bundle(target).get(key);
        if (pattern == null) {
            pattern = bundle(Lang.ZH).get(key);
        }
        if (pattern == null) {
            return key;
        }
        if (args == null || args.length == 0 || pattern.indexOf('{') < 0) {
            return pattern;
        }
        String result = pattern;
        for (int i = 0; i < args.length; i++) {
            result = result.replace("{" + i + "}", args[i] == null ? "" : String.valueOf(args[i]));
        }
        return result;
    }

    private static Map<String, String> bundle(Lang lang) {
        Map<String, String> cached = CACHE.get(lang);
        if (cached != null) {
            return cached;
        }
        synchronized (CACHE) {
            cached = CACHE.get(lang);
            if (cached != null) {
                return cached;
            }
            cached = load(lang);
            CACHE.put(lang, cached);
        }
        return cached;
    }

    private static Map<String, String> load(Lang lang) {
        Map<String, String> map = new HashMap<>();
        String resource = "/i18n/messages_" + lang.code() + ".properties";
        try (InputStream in = I18n.class.getResourceAsStream(resource)) {
            if (in == null) {
                return map;
            }
            Properties props = new Properties();
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                props.load(reader);
            }
            for (String name : props.stringPropertyNames()) {
                map.put(name, props.getProperty(name));
            }
        } catch (IOException ignored) {
            // 文案资源读取失败时回退到 key 本身
        }
        return map;
    }
}

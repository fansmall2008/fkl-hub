package com.gamelist.guardian.i18n;

import com.gamelist.guardian.core.GuardianConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 桌面端国际化（zh / en / ja）的单元测试 */
class I18nTest {

    /** 其他测试（如 AgentTextsTest）默认依赖中文文案，测试结束后必须恢复默认语言 */
    @AfterEach
    void restoreDefaultLanguage() {
        I18n.setLang(I18n.Lang.ZH);
    }

    private static Properties load(String lang) throws Exception {
        Properties props = new Properties();
        try (InputStream in = I18n.class.getResourceAsStream("/i18n/messages_" + lang + ".properties")) {
            assertNotNull(in, "缺少文案资源: " + lang);
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                props.load(reader);
            }
        }
        return props;
    }

    private static <T> T withLang(I18n.Lang lang, Supplier<T> supplier) {
        I18n.Lang before = I18n.lang();
        I18n.setLang(lang);
        try {
            return supplier.get();
        } finally {
            I18n.setLang(before);
        }
    }

    @Test
    void allBundlesHaveSameKeysAndNoBlankValues() throws Exception {
        Properties zh = load("zh");
        Properties en = load("en");
        Properties ja = load("ja");
        Set<String> zhKeys = new TreeSet<>(zh.stringPropertyNames());
        assertFalse(zhKeys.isEmpty(), "中文文案不应为空");
        assertEquals(zhKeys, new TreeSet<>(en.stringPropertyNames()), "英文文案 key 应与中文一致");
        assertEquals(zhKeys, new TreeSet<>(ja.stringPropertyNames()), "日文文案 key 应与中文一致");
        for (Properties props : new Properties[]{zh, en, ja}) {
            for (String key : props.stringPropertyNames()) {
                assertFalse(props.getProperty(key).isBlank(), "文案值不应为空: " + key);
            }
        }
    }

    @Test
    void placeholderSubstitution() {
        assertEquals("fkl-hub：当前 0.1.0 → 新版本 0.2.0",
                I18n.t("update.line", "fkl-hub", "当前 0.1.0 → 新版本 0.2.0"));
        assertEquals("New version 0.2.0 available",
                withLang(I18n.Lang.EN, () -> I18n.t("update.summary.available", "0.2.0")));
        assertEquals("新バージョン 0.2.0 があります",
                withLang(I18n.Lang.JA, () -> I18n.t("update.summary.available", "0.2.0")));
        // 参数为 null 时替换为空串
        assertEquals("fkl-hub: ",
                withLang(I18n.Lang.EN, () -> I18n.t("update.line", "fkl-hub", null)));
    }

    @Test
    void explicitLanguageOverridesCurrentLanguage() {
        I18n.setLang(I18n.Lang.ZH);
        assertEquals("Stopped", I18n.t(I18n.Lang.EN, "proc.msg.notRunning"));
        assertEquals("停止", I18n.t(I18n.Lang.JA, "proc.msg.notRunning"));
        assertEquals("未运行", I18n.t(I18n.Lang.ZH, "proc.msg.notRunning"));
        // 指定语言下同样替换占位符，且不改变当前语言
        assertEquals("New version 0.2.0 available", I18n.t(I18n.Lang.EN, "update.summary.available", "0.2.0"));
        assertEquals(I18n.Lang.ZH, I18n.lang());
        // 缺失 key 回退 key 本身；null key 返回空串；lang 为 null 时退回当前语言
        assertEquals("i18n.no.such.key", I18n.t(I18n.Lang.JA, "i18n.no.such.key"));
        assertEquals("", I18n.t(I18n.Lang.EN, null));
        assertEquals("未运行", I18n.t((I18n.Lang) null, "proc.msg.notRunning"));
    }

    @Test
    void missingKeyReturnsKeyAndNullKeyReturnsEmpty() {
        I18n.setLang(I18n.Lang.EN);
        assertEquals("i18n.no.such.key", I18n.t("i18n.no.such.key"));
        assertEquals("", I18n.t(null));
    }

    @Test
    void switchLanguageAtRuntime() {
        I18n.setLang(I18n.Lang.ZH);
        assertEquals("保存", I18n.t("common.save"));
        assertEquals("设置", I18n.t("settings.title"));
        I18n.setLang(I18n.Lang.EN);
        assertEquals("Save", I18n.t("common.save"));
        assertEquals("Settings", I18n.t("settings.title"));
        assertEquals("(not found)", I18n.t("cli.notFound"));
        I18n.setLang(I18n.Lang.JA);
        assertEquals("保存", I18n.t("common.save"));
        assertEquals("設定", I18n.t("settings.title"));
        assertEquals("(未検出)", I18n.t("cli.notFound"));
    }

    @Test
    void applySettingAndNormalize() {
        assertEquals(I18n.Lang.EN, I18n.applySetting("en"));
        assertEquals(I18n.Lang.EN, I18n.lang());
        assertEquals(I18n.Lang.JA, I18n.applySetting("ja-JP"));
        assertEquals(I18n.Lang.ZH, I18n.applySetting("zh-CN"));
        assertEquals(I18n.Lang.systemDefault(), I18n.applySetting("auto"));
        assertEquals(I18n.Lang.systemDefault(), I18n.applySetting(""));
        assertEquals(I18n.Lang.systemDefault(), I18n.applySetting(null));

        assertEquals("auto", I18n.normalizeSetting(null));
        assertEquals("auto", I18n.normalizeSetting(""));
        assertEquals("auto", I18n.normalizeSetting("fr"));
        assertEquals("auto", I18n.normalizeSetting("auto"));
        assertEquals("zh", I18n.normalizeSetting("zh-CN"));
        assertEquals("en", I18n.normalizeSetting("EN"));
        assertEquals("ja", I18n.normalizeSetting("jp"));

        assertNull(I18n.Lang.fromSetting("auto"));
        assertNull(I18n.Lang.fromSetting("fr"));
        assertEquals(I18n.Lang.JA, I18n.Lang.fromSetting("Japanese"));
        assertNotNull(I18n.Lang.systemDefault());
        assertEquals("zh", I18n.Lang.ZH.code());
        assertEquals("简体中文", I18n.Lang.ZH.nativeName());
    }

    @Test
    void uiLanguagePersistsInGuardianConfig(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("guardian.properties");
        GuardianConfig config = new GuardianConfig();
        assertEquals("auto", config.getUiLanguage());
        config.setUiLanguage("en");
        config.save(file);
        assertEquals("en", GuardianConfig.load(file).getUiLanguage());

        // 非法值归一化为 auto
        config.setUiLanguage("klingon");
        assertEquals("auto", config.getUiLanguage());
        config.setUiLanguage("ja");
        config.save(file);
        assertEquals("ja", GuardianConfig.load(file).getUiLanguage());
    }
}

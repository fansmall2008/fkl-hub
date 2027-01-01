package com.gamelist.guardian.core;

import com.gamelist.guardian.i18n.I18n;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 守护程序配置，保存在 guardian.properties（UTF-8）。
 */
public class GuardianConfig {

    public static final String DEFAULT_UPDATE_API_BASE = "https://api.github.com";
    public static final String DEFAULT_UPDATE_HUB_REPO = "fansmall2008/fkl-hub";
    public static final String DEFAULT_UPDATE_FK_REPO = "fansmall2008/Frontend-Killer";

    private String fkDir = "";
    private String fkJar = "";
    private String javaPath = "";
    private int portMin = 8080;
    private int portMax = 8085;
    private boolean autoStart = false;
    private boolean autoRestart = true;
    private int healthTimeoutSeconds = 120;
    private boolean updateAutoCheck = true;
    private String updateApiBase = DEFAULT_UPDATE_API_BASE;
    private String updateHubRepo = DEFAULT_UPDATE_HUB_REPO;
    private String updateFkRepo = DEFAULT_UPDATE_FK_REPO;
    private String githubToken = "";
    private String uiLanguage = I18n.SETTING_AUTO;

    public static GuardianConfig load(Path file) {
        GuardianConfig config = new GuardianConfig();
        if (file == null || !Files.isRegularFile(file)) {
            return config;
        }
        Properties props = new Properties();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException ignored) {
            return config;
        }
        config.fkDir = props.getProperty("fk.dir", "").trim();
        config.fkJar = props.getProperty("fk.jar", "").trim();
        config.javaPath = props.getProperty("java.path", "").trim();
        config.portMin = parseInt(props.getProperty("port.min"), config.portMin);
        config.portMax = parseInt(props.getProperty("port.max"), config.portMax);
        config.autoStart = Boolean.parseBoolean(props.getProperty("auto.start", String.valueOf(config.autoStart)).trim());
        config.autoRestart = Boolean.parseBoolean(props.getProperty("auto.restart", String.valueOf(config.autoRestart)).trim());
        config.healthTimeoutSeconds = parseInt(props.getProperty("health.timeout.seconds"), config.healthTimeoutSeconds);
        config.updateAutoCheck = Boolean.parseBoolean(
                props.getProperty("update.auto.check", String.valueOf(config.updateAutoCheck)).trim());
        config.setUpdateApiBase(props.getProperty("update.api.base", config.updateApiBase));
        config.setUpdateHubRepo(props.getProperty("update.hub.repo", config.updateHubRepo));
        config.setUpdateFkRepo(props.getProperty("update.fk.repo", config.updateFkRepo));
        config.setGithubToken(props.getProperty("update.github.token", config.githubToken));
        config.setUiLanguage(props.getProperty("ui.language", config.uiLanguage));
        return config;
    }

    public void save(Path file) throws IOException {
        Properties props = new Properties();
        props.setProperty("fk.dir", nullToEmpty(fkDir));
        props.setProperty("fk.jar", nullToEmpty(fkJar));
        props.setProperty("java.path", nullToEmpty(javaPath));
        props.setProperty("port.min", String.valueOf(portMin));
        props.setProperty("port.max", String.valueOf(portMax));
        props.setProperty("auto.start", String.valueOf(autoStart));
        props.setProperty("auto.restart", String.valueOf(autoRestart));
        props.setProperty("health.timeout.seconds", String.valueOf(healthTimeoutSeconds));
        props.setProperty("update.auto.check", String.valueOf(updateAutoCheck));
        props.setProperty("update.api.base", nullToEmpty(updateApiBase));
        props.setProperty("update.hub.repo", nullToEmpty(updateHubRepo));
        props.setProperty("update.fk.repo", nullToEmpty(updateFkRepo));
        props.setProperty("update.github.token", nullToEmpty(githubToken));
        props.setProperty("ui.language", nullToEmpty(uiLanguage));
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            props.store(writer, "Frontend-Killer Guard configuration");
        }
    }

    private static int parseInt(String value, int fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    public String getFkDir() {
        return fkDir;
    }

    public void setFkDir(String fkDir) {
        this.fkDir = nullToEmpty(fkDir).trim();
    }

    public String getFkJar() {
        return fkJar;
    }

    public void setFkJar(String fkJar) {
        this.fkJar = nullToEmpty(fkJar).trim();
    }

    public String getJavaPath() {
        return javaPath;
    }

    public void setJavaPath(String javaPath) {
        this.javaPath = nullToEmpty(javaPath).trim();
    }

    public int getPortMin() {
        return portMin;
    }

    public void setPortMin(int portMin) {
        this.portMin = portMin;
    }

    public int getPortMax() {
        return portMax;
    }

    public void setPortMax(int portMax) {
        this.portMax = portMax;
    }

    public boolean isAutoStart() {
        return autoStart;
    }

    public void setAutoStart(boolean autoStart) {
        this.autoStart = autoStart;
    }

    public boolean isAutoRestart() {
        return autoRestart;
    }

    public void setAutoRestart(boolean autoRestart) {
        this.autoRestart = autoRestart;
    }

    public int getHealthTimeoutSeconds() {
        return healthTimeoutSeconds;
    }

    public void setHealthTimeoutSeconds(int healthTimeoutSeconds) {
        this.healthTimeoutSeconds = healthTimeoutSeconds;
    }

    public boolean isUpdateAutoCheck() {
        return updateAutoCheck;
    }

    public void setUpdateAutoCheck(boolean updateAutoCheck) {
        this.updateAutoCheck = updateAutoCheck;
    }

    public String getUpdateApiBase() {
        return updateApiBase;
    }

    public void setUpdateApiBase(String updateApiBase) {
        String v = nullToEmpty(updateApiBase).trim();
        this.updateApiBase = v.isEmpty() ? DEFAULT_UPDATE_API_BASE : v;
    }

    public String getUpdateHubRepo() {
        return updateHubRepo;
    }

    public void setUpdateHubRepo(String updateHubRepo) {
        String v = nullToEmpty(updateHubRepo).trim();
        this.updateHubRepo = v.isEmpty() ? DEFAULT_UPDATE_HUB_REPO : v;
    }

    public String getUpdateFkRepo() {
        return updateFkRepo;
    }

    public void setUpdateFkRepo(String updateFkRepo) {
        String v = nullToEmpty(updateFkRepo).trim();
        this.updateFkRepo = v.isEmpty() ? DEFAULT_UPDATE_FK_REPO : v;
    }

    public String getGithubToken() {
        return githubToken;
    }

    /** 可选 GitHub API Token：去掉首尾空白与粘贴时可能带上的 "Bearer " 前缀，空表示匿名访问。 */
    public void setGithubToken(String githubToken) {
        String v = nullToEmpty(githubToken).trim();
        if (v.regionMatches(true, 0, "bearer ", 0, 7)) {
            v = v.substring(7).trim();
        }
        this.githubToken = v;
    }

    public String getUiLanguage() {
        return uiLanguage;
    }

    /** 界面语言：auto（跟随系统）/ zh / en / ja，非法值归一化为 auto。 */
    public void setUiLanguage(String uiLanguage) {
        this.uiLanguage = I18n.normalizeSetting(uiLanguage);
    }
}

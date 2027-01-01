package com.gamelist.guardian.ui;

import com.fkl.hub.agent.fk.FkAgentLink;
import com.fkl.hub.agent.launch.LaunchManager;
import com.gamelist.guardian.i18n.I18n;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 把 agent 的状态快照格式化为界面文案（主窗口状态区与环境设置共用）。
 */
final class AgentTexts {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private AgentTexts() {
    }

    /** 简短状态（环境设置 › FK 对接）。 */
    static String fkStatusShort(FkAgentLink.Status s) {
        if (s == null) {
            return "-";
        }
        switch (s.state()) {
            case CONNECTED:
                int count = s.playableSystems() == null ? 0 : s.playableSystems().size();
                return I18n.t("agent.fk.connected", count);
            case CONNECTING:
                return I18n.t("agent.fk.connecting");
            case UNCONFIGURED:
                return nonBlank(s.message(), I18n.t("agent.fk.unconfigured"));
            case UNAUTHORIZED:
                return nonBlank(s.message(), I18n.t("agent.fk.unauthorized"));
            case ERROR:
                return I18n.t("agent.fk.error", nonBlank(s.message(), I18n.t("agent.fk.unknownError")));
            case STOPPED:
                return I18n.t("agent.fk.stopped");
            default:
                return String.valueOf(s.state());
        }
    }

    /** 主窗口指标用的超短状态。 */
    static String fkStatusMetric(FkAgentLink.Status s) {
        if (s == null) {
            return I18n.t("agent.fk.dash");
        }
        switch (s.state()) {
            case CONNECTED:
                return I18n.t("agent.short.connected");
            case CONNECTING:
                return I18n.t("agent.short.connecting");
            case UNCONFIGURED:
                return I18n.t("agent.short.unconfigured");
            case UNAUTHORIZED:
                return I18n.t("agent.short.unauthorized");
            case ERROR:
                return I18n.t("agent.short.error");
            case STOPPED:
                return I18n.t("agent.short.stopped");
            default:
                return String.valueOf(s.state());
        }
    }

    /** 详细状态（环境设置 › FK 对接）。 */
    static String fkStatusDetail(FkAgentLink.Status s) {
        String base = fkStatusShort(s);
        if (s == null || s.state() != FkAgentLink.State.CONNECTED) {
            return base;
        }
        StringBuilder sb = new StringBuilder(base);
        if (s.serverVersion() != null && !s.serverVersion().isBlank()) {
            sb.append(" · FK ").append(s.serverVersion());
        }
        if (s.controlSupported()) {
            sb.append(" · ").append(I18n.t("agent.fk.controlReady"));
        }
        if (s.lastHeartbeatAt() > 0) {
            sb.append(" · ").append(I18n.t("agent.fk.lastHeartbeat", TIME_FORMAT.format(
                    Instant.ofEpochMilli(s.lastHeartbeatAt()).atZone(ZoneId.systemDefault()))));
        }
        return sb.toString();
    }

    /** 当前由本机启动的游戏。 */
    static String gameStatus(LaunchManager.Status s) {
        if (s == null || !s.running()) {
            return I18n.t("agent.game.idle");
        }
        return I18n.t("agent.game.running", s.gameName(), s.systemKey(), s.coreId());
    }

    private static String nonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}

package com.gamelist.guardian.ui;

import com.fkl.hub.agent.fk.FkAgentLink;
import com.fkl.hub.agent.launch.LaunchManager;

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

    /** 简短状态（主窗口状态区）。 */
    static String fkStatusShort(FkAgentLink.Status s) {
        if (s == null) {
            return "-";
        }
        switch (s.state()) {
            case CONNECTED:
                int count = s.playableSystems() == null ? 0 : s.playableSystems().size();
                return "已连接 FK（可游玩 " + count + " 个系统）";
            case CONNECTING:
                return "正在连接 FK…";
            case UNCONFIGURED:
                return nonBlank(s.message(), "未配置 FK 连接");
            case UNAUTHORIZED:
                return nonBlank(s.message(), "设备令牌失效，请重新配对");
            case ERROR:
                return "连接异常：" + nonBlank(s.message(), "未知错误");
            case STOPPED:
                return "已停止";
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
            sb.append(" · 控制通道可用");
        }
        if (s.lastHeartbeatAt() > 0) {
            sb.append(" · 最近心跳 ").append(TIME_FORMAT.format(
                    Instant.ofEpochMilli(s.lastHeartbeatAt()).atZone(ZoneId.systemDefault())));
        }
        return sb.toString();
    }

    /** 当前由本机启动的游戏。 */
    static String gameStatus(LaunchManager.Status s) {
        if (s == null || !s.running()) {
            return "未运行";
        }
        return s.gameName() + "（" + s.systemKey() + " · " + s.coreId() + "）";
    }

    private static String nonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}

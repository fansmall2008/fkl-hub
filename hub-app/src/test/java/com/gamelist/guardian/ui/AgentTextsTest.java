package com.gamelist.guardian.ui;

import com.fkl.hub.agent.fk.FkAgentLink;
import com.fkl.hub.agent.launch.LaunchManager;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentTextsTest {

    @Test
    void fkStatusShortCoversAllStates() {
        assertEquals("已连接 FK（可游玩 2 个系统）", AgentTexts.fkStatusShort(new FkAgentLink.Status(
                FkAgentLink.State.CONNECTED, "已连接 FK", 1L, null, "2.2.0", true, List.of("psx", "snes"))));
        assertEquals("正在连接 FK…", AgentTexts.fkStatusShort(new FkAgentLink.Status(
                FkAgentLink.State.CONNECTING, "正在连接 FK…", 0L, null, null, false, List.of())));
        assertEquals("未配置 FK 地址", AgentTexts.fkStatusShort(new FkAgentLink.Status(
                FkAgentLink.State.UNCONFIGURED, "未配置 FK 地址", 0L, null, null, false, List.of())));
        assertEquals("尚未配对：请在 FK 生成注册码后完成配对", AgentTexts.fkStatusShort(new FkAgentLink.Status(
                FkAgentLink.State.UNCONFIGURED, "尚未配对：请在 FK 生成注册码后完成配对", 0L, null, null, false,
                List.of())));
        assertEquals("连接异常：无法连接 FK", AgentTexts.fkStatusShort(new FkAgentLink.Status(
                FkAgentLink.State.ERROR, "无法连接 FK", 0L, null, null, false, List.of())));
        assertEquals("已停止", AgentTexts.fkStatusShort(new FkAgentLink.Status(
                FkAgentLink.State.STOPPED, "已停止", 0L, null, null, false, List.of())));
        assertEquals("-", AgentTexts.fkStatusShort(null));
    }

    @Test
    void fkStatusDetailAddsServerInfoOnlyWhenConnected() {
        String detail = AgentTexts.fkStatusDetail(new FkAgentLink.Status(
                FkAgentLink.State.CONNECTED, "已连接 FK", 0L, null, "2.2.0", true, List.of("psx")));
        assertTrue(detail.startsWith("已连接 FK（可游玩 1 个系统）"), detail);
        assertTrue(detail.contains("FK 2.2.0"), detail);
        assertTrue(detail.contains("控制通道可用"), detail);

        String error = AgentTexts.fkStatusDetail(new FkAgentLink.Status(
                FkAgentLink.State.ERROR, "无法连接 FK", 0L, null, "2.2.0", true, List.of("psx")));
        assertEquals("连接异常：无法连接 FK", error);
    }

    @Test
    void gameStatusShowsRunningGame() {
        assertEquals("未运行", AgentTexts.gameStatus(LaunchManager.Status.idle()));
        assertEquals("未运行", AgentTexts.gameStatus(null));
        assertEquals("Test Game（psx · pcsx-rearmed）", AgentTexts.gameStatus(new LaunchManager.Status(
                true, 101L, "Test Game", "psx", "pcsx-rearmed", 4321L, 1700000000000L, true)));
    }
}

package com.fkl.hub.agent;

import com.fkl.hub.agent.fk.FkAgentLink;
import com.fkl.hub.agent.launch.LaunchException;
import com.fkl.hub.agent.launch.LaunchManager;
import com.fkl.sdk.model.CommandResult;
import com.fkl.sdk.model.ControlCommand;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlCommandHandlerTest {

    private static ControlCommand launchCommand(String id, Long gameId, String systemKey, long expiresAt) {
        long now = System.currentTimeMillis();
        return new ControlCommand(id, ControlCommand.TYPE_LAUNCH, gameId, "测试游戏", 3L, systemKey, "",
                now, expiresAt);
    }

    private static ControlCommand validLaunch(String id) {
        return launchCommand(id, 101L, "psx", System.currentTimeMillis() + 30_000L);
    }

    private static LaunchManager.LaunchResult result(long gameId, String gameName) {
        return new LaunchManager.LaunchResult(gameId, gameName, "psx", "pcsx-rearmed",
                Path.of("pcsx_rearmed_libretro.dll"), Path.of("game.cue"), true,
                List.of("retroarch"), List.of(), false, Map.of(), List.of(), null, null, 4321L);
    }

    private static LaunchManager.Status runningStatus() {
        return new LaunchManager.Status(true, 101L, "测试游戏", "psx", "pcsx-rearmed", 4321L,
                System.currentTimeMillis(), true);
    }

    private static List<CommandResult> recorder() {
        return new ArrayList<>();
    }

    private static FkAgentLink.CommandReporter reporter(List<CommandResult> results) {
        return results::add;
    }

    @Test
    void rejectsUnknownTypeExpiredAndMissingGameId() {
        AtomicInteger launches = new AtomicInteger();
        ControlCommandHandler handler = new ControlCommandHandler((gameId, version, progress) -> {
            launches.incrementAndGet();
            return result(gameId, "测试游戏");
        }, () -> List.of("psx"), () -> false);

        List<CommandResult> unknown = recorder();
        long now = System.currentTimeMillis();
        handler.handle(new ControlCommand("cmd_1", "shutdown", 101L, "x", 3L, "psx", "", now, now + 30_000L),
                reporter(unknown));
        assertEquals(1, unknown.size());
        assertEquals(CommandResult.REJECTED, unknown.get(0).status());
        assertTrue(unknown.get(0).message().contains("不支持的指令类型"), unknown.get(0).message());

        List<CommandResult> expired = recorder();
        handler.handle(launchCommand("cmd_2", 101L, "psx", now - 1_000L), reporter(expired));
        assertEquals(1, expired.size());
        assertEquals(CommandResult.REJECTED, expired.get(0).status());
        assertTrue(expired.get(0).message().contains("已过期"), expired.get(0).message());

        List<CommandResult> missingGame = recorder();
        handler.handle(launchCommand("cmd_3", null, "psx", now + 30_000L), reporter(missingGame));
        assertEquals(1, missingGame.size());
        assertEquals(CommandResult.REJECTED, missingGame.get(0).status());
        assertEquals(0, launches.get());
    }

    @Test
    void rejectsUnsupportedSystemAndRunningConflict() {
        AtomicInteger launches = new AtomicInteger();
        AtomicBoolean running = new AtomicBoolean(false);
        ControlCommandHandler handler = new ControlCommandHandler((gameId, version, progress) -> {
            launches.incrementAndGet();
            return result(gameId, "测试游戏");
        }, () -> List.of("psx", "nes"), running::get);

        List<CommandResult> unsupported = recorder();
        handler.handle(launchCommand("cmd_1", 101L, "gba", System.currentTimeMillis() + 30_000L),
                reporter(unsupported));
        assertEquals(1, unsupported.size());
        assertEquals(CommandResult.REJECTED, unsupported.get(0).status());
        assertTrue(unsupported.get(0).message().contains("不支持该系统"), unsupported.get(0).message());

        running.set(true);
        List<CommandResult> busy = recorder();
        handler.handle(validLaunch("cmd_2"), reporter(busy));
        assertEquals(1, busy.size());
        assertEquals(CommandResult.REJECTED, busy.get(0).status());
        assertTrue(busy.get(0).message().contains("正在运行"), busy.get(0).message());
        assertEquals(0, launches.get());

        // A blank systemKey hint is not checked and a matching hint is compared case-insensitively.
        running.set(false);
        List<CommandResult> blankHint = recorder();
        handler.handle(launchCommand("cmd_3", 101L, null, System.currentTimeMillis() + 30_000L),
                reporter(blankHint));
        assertEquals(2, blankHint.size());
        assertEquals(CommandResult.ACCEPTED, blankHint.get(0).status());
        assertEquals(CommandResult.RUNNING, blankHint.get(1).status());
        assertEquals(1, launches.get());

        List<CommandResult> caseHint = recorder();
        handler.handle(launchCommand("cmd_4", 101L, " PSX ", System.currentTimeMillis() + 30_000L),
                reporter(caseHint));
        assertEquals(2, caseHint.size());
        assertEquals(CommandResult.RUNNING, caseHint.get(1).status());
        assertEquals(2, launches.get());
    }

    @Test
    void acceptedRunningCompletedLifecycle() {
        List<CommandResult> results = recorder();
        AtomicReference<ControlCommandHandler> holder = new AtomicReference<>();
        ControlCommandHandler handler = new ControlCommandHandler((gameId, version, progress) -> {
            // Mimics LaunchManager: the running status arrives before launch() returns.
            holder.get().onLaunchStatus(runningStatus());
            return result(gameId, "最终幻想 VII");
        }, () -> List.of("psx"), () -> false);
        holder.set(handler);

        handler.handle(validLaunch("cmd_life"), reporter(results));
        assertEquals(2, results.size());
        assertEquals(CommandResult.ACCEPTED, results.get(0).status());
        assertEquals(CommandResult.RUNNING, results.get(1).status());
        assertTrue(results.get(1).message().contains("最终幻想 VII"), results.get(1).message());

        handler.onLaunchStatus(LaunchManager.Status.idle());
        assertEquals(3, results.size());
        assertEquals(CommandResult.COMPLETED, results.get(2).status());
    }

    @Test
    void launchFailuresReportFailedOrRejected() {
        ControlCommandHandler noRetroArch = new ControlCommandHandler((gameId, version, progress) -> {
            throw new LaunchException(LaunchException.NO_RETROARCH, "未找到 RetroArch");
        }, () -> List.of("psx"), () -> false);
        List<CommandResult> failed = recorder();
        noRetroArch.handle(validLaunch("cmd_f1"), reporter(failed));
        assertEquals(2, failed.size());
        assertEquals(CommandResult.ACCEPTED, failed.get(0).status());
        assertEquals(CommandResult.FAILED, failed.get(1).status());
        assertEquals("未找到 RetroArch", failed.get(1).message());

        ControlCommandHandler alreadyRunning = new ControlCommandHandler((gameId, version, progress) -> {
            throw new LaunchException(LaunchException.ALREADY_RUNNING, "已有游戏正在启动");
        }, () -> List.of("psx"), () -> false);
        List<CommandResult> rejected = recorder();
        alreadyRunning.handle(validLaunch("cmd_f2"), reporter(rejected));
        assertEquals(2, rejected.size());
        assertEquals(CommandResult.REJECTED, rejected.get(1).status());
        assertTrue(rejected.get(1).message().contains("正在运行"), rejected.get(1).message());

        ControlCommandHandler crashed = new ControlCommandHandler((gameId, version, progress) -> {
            throw new IllegalStateException("boom");
        }, () -> List.of("psx"), () -> false);
        List<CommandResult> crashedResults = recorder();
        crashed.handle(validLaunch("cmd_f3"), reporter(crashedResults));
        assertEquals(2, crashedResults.size());
        assertEquals(CommandResult.FAILED, crashedResults.get(1).status());
        assertTrue(crashedResults.get(1).message().contains("boom"), crashedResults.get(1).message());
    }

    @Test
    void localLaunchTransitionsDoNotCompleteCommands() {
        List<CommandResult> results = recorder();
        ControlCommandHandler handler = new ControlCommandHandler((gameId, version, progress) -> {
            throw new AssertionError("launcher must not be called");
        }, () -> List.of("psx"), () -> false);

        handler.onLaunchStatus(runningStatus());
        handler.onLaunchStatus(LaunchManager.Status.idle());
        assertTrue(results.isEmpty());
    }
}

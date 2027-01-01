package com.fkl.hub.agent;

import com.fkl.hub.agent.fk.FkAgentLink;
import com.fkl.hub.agent.launch.LaunchException;
import com.fkl.hub.agent.launch.LaunchManager;
import com.fkl.sdk.model.CommandResult;
import com.fkl.sdk.model.ControlCommand;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Executes {@code launch} control commands pushed by FK over the control stream and reports the
 * command lifecycle ({@code ACCEPTED} &rarr; {@code RUNNING} &rarr; {@code COMPLETED} / {@code FAILED}
 * / {@code REJECTED}) back to FK.
 *
 * <p>Commands are validated in order: type, expiry, game id, playable system hint and whether a game
 * is already running. A successful launch binds the command to the running session so the
 * {@code COMPLETED} result is reported when the emulator process exits (see {@link #onLaunchStatus}).</p>
 */
final class ControlCommandHandler {

    /** Starts a game on this device; implemented by {@link HubAgent#launchGame}. */
    @FunctionalInterface
    interface Launcher {
        LaunchManager.LaunchResult launch(long gameId, String version, LaunchManager.ProgressListener progress)
                throws LaunchException;
    }

    private record ActiveCommand(String commandId, FkAgentLink.CommandReporter reporter) {
    }

    private final Launcher launcher;
    private final Supplier<List<String>> playableSystems;
    private final BooleanSupplier running;
    private final Object lock = new Object();
    private ActiveCommand pending;
    private ActiveCommand active;

    ControlCommandHandler(Launcher launcher, Supplier<List<String>> playableSystems, BooleanSupplier running) {
        this.launcher = Objects.requireNonNull(launcher, "launcher");
        this.playableSystems = playableSystems != null ? playableSystems : List::of;
        this.running = running != null ? running : () -> false;
    }

    void handle(ControlCommand command, FkAgentLink.CommandReporter reporter) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(reporter, "reporter");
        if (!command.isLaunch()) {
            reporter.report(CommandResult.rejected("不支持的指令类型："
                    + (command.type() == null ? "未知" : command.type())));
            return;
        }
        if (command.isExpiredAt(System.currentTimeMillis())) {
            reporter.report(CommandResult.rejected("指令已过期"));
            return;
        }
        if (command.gameId() == null) {
            reporter.report(CommandResult.rejected("指令缺少 gameId"));
            return;
        }
        String systemKey = command.systemKey() == null ? "" : command.systemKey().trim().toLowerCase(Locale.ROOT);
        if (!systemKey.isEmpty() && !isPlayable(systemKey)) {
            reporter.report(CommandResult.rejected("本机不支持该系统：" + command.systemKey().trim()));
            return;
        }
        synchronized (lock) {
            if (pending != null || running.getAsBoolean()) {
                reporter.report(CommandResult.rejected("本机正在运行其他游戏"));
                return;
            }
        }
        reporter.report(CommandResult.accepted("已接受指令，开始准备"));
        ActiveCommand current = new ActiveCommand(command.id(), reporter);
        synchronized (lock) {
            pending = current;
        }
        try {
            LaunchManager.LaunchResult result = launcher.launch(command.gameId(), command.version(), message -> {
            });
            String gameName = result != null && result.gameName() != null && !result.gameName().isBlank()
                    ? result.gameName()
                    : (command.gameName() != null && !command.gameName().isBlank()
                            ? command.gameName()
                            : "#" + command.gameId());
            synchronized (lock) {
                if (pending == current) {
                    pending = null;
                }
            }
            reporter.report(CommandResult.running("已启动 " + gameName));
        } catch (LaunchException e) {
            clearCommand(current);
            if (LaunchException.ALREADY_RUNNING.equals(e.code())) {
                reporter.report(CommandResult.rejected("本机正在运行其他游戏"));
            } else {
                reporter.report(CommandResult.failed(messageOr(e.getMessage(), "启动失败")));
            }
        } catch (RuntimeException e) {
            clearCommand(current);
            reporter.report(CommandResult.failed("启动失败：" + messageOr(e.getMessage(), e.getClass().getSimpleName())));
        }
    }

    /**
     * Tracks running/idle transitions of {@link LaunchManager}. The pending command becomes the
     * active one once the launcher reports a running session; when the session exits the active
     * command is reported as {@code COMPLETED}. Local (non-command) launches are ignored.
     */
    void onLaunchStatus(LaunchManager.Status status) {
        if (status == null) {
            return;
        }
        ActiveCommand completed = null;
        synchronized (lock) {
            if (status.running()) {
                if (pending != null) {
                    active = pending;
                    pending = null;
                }
            } else {
                completed = active;
                active = null;
            }
        }
        if (completed != null) {
            completed.reporter().report(CommandResult.completed("游戏已退出"));
        }
    }

    private boolean isPlayable(String systemKey) {
        List<String> systems = playableSystems.get();
        if (systems == null) {
            return false;
        }
        for (String candidate : systems) {
            if (candidate != null && candidate.trim().toLowerCase(Locale.ROOT).equals(systemKey)) {
                return true;
            }
        }
        return false;
    }

    private void clearCommand(ActiveCommand current) {
        synchronized (lock) {
            if (pending == current) {
                pending = null;
            }
            if (active == current) {
                active = null;
            }
        }
    }

    private static String messageOr(String message, String fallback) {
        return message == null || message.isBlank() ? fallback : message;
    }
}

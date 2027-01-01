package com.gamelist.guardian;

import com.fkl.hub.agent.HubAgent;
import com.formdev.flatlaf.FlatDarkLaf;
import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.core.GuardianPaths;
import com.gamelist.guardian.core.ProcessManager;
import com.gamelist.guardian.core.SingleInstanceLock;
import com.gamelist.guardian.i18n.I18n;
import com.gamelist.guardian.ui.MainFrame;
import com.gamelist.guardian.ui.TrayManager;
import com.gamelist.guardian.ui.UiTheme;
import com.gamelist.guardian.update.HubInstaller;
import com.gamelist.guardian.update.UpdateService;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Font;
import java.nio.file.Path;
import java.util.List;

/**
 * fkl-hub 入口（桌面中枢，原 Frontend-Killer 守护）。
 *
 * 用法：fkl-hub [--minimized] [--bigscreen] [--fk-dir=路径] [--home=路径] [--check-updates] [--version]
 * - 默认显示单窗口（状态 / 按钮 / 日志 / 设置）；关窗口缩到系统托盘继续守护；
 * - --minimized：启动后不显示窗口，直接驻留托盘（开机自启时使用）；
 * - --bigscreen：启动后直接进入大屏模式（环境设置勾选「启动后自动进入大屏模式」也会如此）；
 * - --check-updates：仅检查 fkl-hub 与 FK 内核更新并打印结果后退出（不弹窗、不启动守护）。
 */
public final class GuardianApp {

    public static final String VERSION = "0.1.0";

    private static volatile List<String> rawLaunchArgs = List.of();

    private GuardianApp() {
    }

    /** 本次启动的原始参数（自更新重启时原样传递） */
    public static List<String> launchArgsList() {
        return rawLaunchArgs;
    }

    public static void main(String[] args) {
        rawLaunchArgs = List.of(args);
        boolean minimized = false;
        boolean bigScreenFlag = false;
        boolean checkUpdates = false;
        String fkDirArg = null;
        String homeArg = null;
        for (String arg : args) {
            if ("--minimized".equals(arg) || "--tray".equals(arg)) {
                minimized = true;
            } else if ("--bigscreen".equals(arg) || "--big-screen".equals(arg)) {
                bigScreenFlag = true;
            } else if (arg.startsWith("--fk-dir=")) {
                fkDirArg = arg.substring("--fk-dir=".length());
            } else if (arg.startsWith("--home=")) {
                homeArg = arg.substring("--home=".length());
            } else if ("--check-updates".equals(arg)) {
                checkUpdates = true;
            } else if ("--version".equals(arg)) {
                System.out.println("Frontend-Killer Guard " + VERSION);
                return;
            }
            // 忽略 jpackage 可能传入的其他参数
        }

        Path home = GuardianPaths.resolveHome(homeArg);
        try {
            GuardianPaths.ensureDir(home);
            GuardianPaths.ensureDir(home.resolve("logs"));
        } catch (Exception e) {
            System.err.println("无法创建守护目录: " + home + " (" + e.getMessage() + ")");
        }
        Log.init(home.resolve("logs").resolve("guardian.log"));
        Log.info("Frontend-Killer Guard " + VERSION + " 启动，home=" + home);

        Path configFile = home.resolve("guardian.properties");

        // --check-updates：只做更新检查并打印结果，不占用单实例锁、不启动 hub-agent 与界面
        if (checkUpdates) {
            GuardianConfig config = GuardianConfig.load(configFile);
            I18n.applySetting(config.getUiLanguage());
            if (fkDirArg != null && !fkDirArg.isBlank()) {
                config.setFkDir(fkDirArg);
            }
            ProcessManager manager = new ProcessManager(config, home);
            try {
                UpdateService service = new UpdateService(config, manager, home);
                UpdateService.CheckResult result = service.checkAll();
                String fkVersion = result.fk().currentVersion().isBlank()
                        ? I18n.t("cli.notFound") : result.fk().currentVersion();
                System.out.println(I18n.t("cli.hub", VERSION, result.hub().summary()));
                System.out.println(I18n.t("cli.fk", fkVersion, result.fk().summary()));
            } finally {
                manager.shutdown();
            }
            return;
        }

        // 单实例锁：避免两个守护同时管一个 FK
        SingleInstanceLock lock = SingleInstanceLock.acquire(home.resolve("guardian.lock"));
        if (lock == null) {
            Log.warn("已有另一个守护实例在运行，本次启动退出");
            return;
        }

        // hub-agent 门面：环境设置、FK 配对/心跳与游戏启动共用同一实例（与守护共享 home 目录）
        HubAgent hub = HubAgent.open(home);
        hub.start();
        Log.info("hub-agent 已启动（FK 状态: " + hub.fkLink().status().state() + "）");

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Log.info("Frontend-Killer Guard 退出");
            try {
                hub.close();
            } catch (RuntimeException ignored) {
                // 关闭 agent 失败不应阻止进程退出
            }
            lock.release();
        }, "guardian-shutdown-hook"));

        GuardianConfig config = GuardianConfig.load(configFile);
        I18n.applySetting(config.getUiLanguage());
        if (fkDirArg != null && !fkDirArg.isBlank()) {
            config.setFkDir(fkDirArg);
            try {
                config.save(configFile);
                Log.info("已通过命令行设置 FK 目录: " + fkDirArg);
            } catch (Exception e) {
                Log.warn("保存配置失败: " + e.getMessage());
            }
        }

        // fkl-hub 自更新重启后若之前 FK 在运行，自动恢复启动；标记消费后即失效
        boolean restartFkAfterUpdate = HubInstaller.consumeRestartFkFlag(home);
        if (restartFkAfterUpdate) {
            Log.info("检测到 fkl-hub 自更新完成标记，将自动恢复启动 FK");
        }

        ProcessManager manager = new ProcessManager(config, home);
        manager.init();

        boolean startMinimized = minimized;
        boolean autoBigScreen = bigScreenFlag || hub.config().isBigScreenAutoStart();
        SwingUtilities.invokeLater(() -> {
            try {
                FlatDarkLaf.setup();
            } catch (Throwable t) {
                Log.warn("FlatLaf 初始化失败，使用默认外观: " + t.getMessage());
            }
            UIManager.put("defaultFont", UiTheme.font(Font.PLAIN, 13f));
            MainFrame frame = new MainFrame(manager, config, home, hub);
            TrayManager tray = TrayManager.install(frame, manager);
            frame.setTrayManager(tray);
            if (autoBigScreen) {
                Log.info("启动后自动进入大屏模式");
                frame.openBigScreen();
            } else if (startMinimized && tray != null) {
                Log.info("以最小化模式启动，驻留系统托盘");
            } else {
                frame.setVisible(true);
            }
            if (restartFkAfterUpdate) {
                manager.requestStart();
            }
            frame.autoCheckUpdates();
        });
    }
}

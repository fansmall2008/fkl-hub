package com.gamelist.guardian.ui;

import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.fk.FkAgentLink;
import com.gamelist.guardian.Log;
import com.gamelist.guardian.bigscreen.BigScreenShell;
import com.gamelist.guardian.core.FkState;
import com.gamelist.guardian.gamemode.GameModeShell;
import com.gamelist.guardian.core.FkStatus;
import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.core.LogTailer;
import com.gamelist.guardian.core.ProcessManager;
import com.gamelist.guardian.update.UpdateService;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JSeparator;
import javax.swing.JTextArea;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * 主窗口（fkl-hub）：
 * 1) 状态区：FK 状态、PID、端口、运行时长、探活、FK 程序路径，以及 Agent / 游戏运行状态
 * 2) 按钮区：启动 / 停止 / 重启、打开首页 / 游戏模式 / 大屏模式 v2、打开日志 / 数据目录、守护设置 / 环境设置
 * 3) 日志区：显示 FK 的 logs/application.log 尾部，自动刷新
 * 关窗口默认缩到托盘继续守护；通过托盘「退出守护」或窗口退出时询问是否同时停止 FK。
 */
public class MainFrame extends JFrame {

    private static final Color COLOR_RUNNING = new Color(0x16A34A);
    private static final Color COLOR_STARTING = new Color(0xD97706);
    private static final Color COLOR_STOPPED = new Color(0x6B7280);
    private static final Color COLOR_ERROR = new Color(0xDC2626);
    private static final Color COLOR_TEXT = new Color(0x111827);
    private static final Color COLOR_MUTED = new Color(0x6B7280);

    private final ProcessManager manager;
    private final GuardianConfig config;
    private final Path home;
    private final HubAgent hub;
    private final BigScreenShell bigScreenShell;
    private final GameModeShell gameModeShell;
    private final UpdateService updateService;

    private TrayManager trayManager;

    private final JLabel dotLabel = new JLabel("●");
    private final JLabel stateLabel = new JLabel("未运行");
    private final JLabel messageLabel = new JLabel("");
    private final JLabel pidValue = new JLabel("-");
    private final JLabel portValue = new JLabel("-");
    private final JLabel uptimeValue = new JLabel("-");
    private final JLabel healthValue = new JLabel("-");
    private final JLabel programValue = new JLabel("-");
    private final JLabel agentValue = new JLabel("-");
    private final JLabel gameValue = new JLabel("-");

    private final JButton startButton = new JButton("启动");
    private final JButton stopButton = new JButton("停止");
    private final JButton restartButton = new JButton("重启");
    private final JButton homeButton = new JButton("打开首页");
    private final JButton gamemodeButton = new JButton("游戏模式");
    private final JButton bigscreenButton = new JButton("大屏");
    private final JButton openLogButton = new JButton("打开日志");
    private final JButton openDataButton = new JButton("数据目录");
    private final JButton settingsButton = new JButton("守护设置");
    private final JButton envSettingsButton = new JButton("环境设置");
    private final JButton checkUpdateButton = new JButton("检查更新");

    private final JLabel logPathLabel = new JLabel("运行日志");
    private final JTextArea logArea = new JTextArea();
    private final JScrollPane logScroll;

    private String lastLogText = "";
    private boolean trayHintShown = false;
    private int tickCounter = 0;

    public MainFrame(ProcessManager manager, GuardianConfig config, Path home, HubAgent hub) {
        super("fkl-hub — Frontend-Killer 桌面中枢");
        this.manager = manager;
        this.config = config;
        this.home = home;
        this.hub = hub;
        this.bigScreenShell = new BigScreenShell(hub, this::showFromTray);
        this.gameModeShell = new GameModeShell(hub, this::showFromTray, this::openEnvironmentSettings);
        this.updateService = new UpdateService(config, manager, home);

        setIconImage(Icons.loadImage(64));
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(900, 580));
        setSize(1040, 700);
        setLocationRelativeTo(null);

        logScroll = new JScrollPane(logArea);
        buildUi();
        bindActions();

        manager.addListener(status -> SwingUtilities.invokeLater(this::updateStatusView));
        hub.fkLink().addListener(status -> SwingUtilities.invokeLater(this::updateStatusView));
        hub.launchManager().addListener(status -> SwingUtilities.invokeLater(this::updateStatusView));
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                handleCloseRequest();
            }
        });

        Timer timer = new Timer(1000, e -> onTick());
        timer.setRepeats(true);
        timer.start();

        updateStatusView();
        refreshLog();
    }

    public void setTrayManager(TrayManager trayManager) {
        this.trayManager = trayManager;
    }

    private void buildUi() {
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBorder(new EmptyBorder(14, 14, 12, 14));
        setContentPane(root);

        // ---- 状态卡片 ----
        JPanel statusCard = new JPanel(new BorderLayout(0, 10));
        statusCard.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(new Color(0xE5E7EB), 1, true),
                new EmptyBorder(12, 14, 12, 14)));

        dotLabel.setFont(dotLabel.getFont().deriveFont(Font.PLAIN, 22f));
        dotLabel.setForeground(COLOR_STOPPED);
        stateLabel.setFont(stateLabel.getFont().deriveFont(Font.BOLD, 20f));
        stateLabel.setForeground(COLOR_TEXT);
        messageLabel.setForeground(COLOR_MUTED);

        JPanel stateLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        stateLeft.add(dotLabel);
        stateLeft.add(stateLabel);
        stateLeft.add(messageLabel);
        JPanel stateRow = new JPanel(new BorderLayout(8, 0));
        stateRow.add(stateLeft, BorderLayout.CENTER);
        stateRow.add(checkUpdateButton, BorderLayout.EAST);
        statusCard.add(stateRow, BorderLayout.NORTH);

        JPanel info = new JPanel();
        info.setLayout(new javax.swing.BoxLayout(info, javax.swing.BoxLayout.Y_AXIS));
        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 26, 2));
        row1.add(cell("PID", pidValue));
        row1.add(cell("端口", portValue));
        row1.add(cell("运行时长", uptimeValue));
        row1.add(cell("探活", healthValue));
        row1.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        JLabel programKey = new JLabel("FK 程序");
        programKey.setForeground(new Color(0x9CA3AF));
        programValue.setFont(programValue.getFont().deriveFont(12f));
        programValue.setForeground(COLOR_MUTED);
        row2.add(programKey);
        row2.add(programValue);
        row2.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel row3 = new JPanel(new FlowLayout(FlowLayout.LEFT, 26, 2));
        row3.add(cell("Agent", agentValue));
        row3.add(cell("游戏", gameValue));
        row3.setAlignmentX(Component.LEFT_ALIGNMENT);

        info.add(row1);
        info.add(row2);
        info.add(row3);
        statusCard.add(info, BorderLayout.CENTER);

        JPanel buttonBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        buttonBar.add(startButton);
        buttonBar.add(stopButton);
        buttonBar.add(restartButton);
        buttonBar.add(verticalSeparator());
        buttonBar.add(homeButton);
        buttonBar.add(gamemodeButton);
        buttonBar.add(bigscreenButton);
        buttonBar.add(verticalSeparator());
        buttonBar.add(openLogButton);
        buttonBar.add(openDataButton);
        buttonBar.add(verticalSeparator());
        buttonBar.add(settingsButton);
        buttonBar.add(envSettingsButton);

        JPanel north = new JPanel(new BorderLayout(0, 8));
        north.add(statusCard, BorderLayout.CENTER);
        north.add(buttonBar, BorderLayout.SOUTH);
        root.add(north, BorderLayout.NORTH);

        // ---- 日志区 ----
        JPanel logPanel = new JPanel(new BorderLayout(0, 6));
        logPathLabel.setForeground(COLOR_MUTED);
        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        logArea.setBackground(new Color(0x111827));
        logArea.setForeground(new Color(0xE5E7EB));
        logArea.setCaretColor(new Color(0xE5E7EB));
        logArea.setMargin(new Insets(8, 10, 8, 10));
        logArea.setText("守护程序已启动。点击「启动」运行 FK 主程序。");
        logScroll.setBorder(new LineBorder(new Color(0x1F2937), 1));
        logPanel.add(logPathLabel, BorderLayout.NORTH);
        logPanel.add(logScroll, BorderLayout.CENTER);
        root.add(logPanel, BorderLayout.CENTER);
    }

    private JPanel cell(String key, JLabel value) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        JLabel keyLabel = new JLabel(key);
        keyLabel.setForeground(new Color(0x9CA3AF));
        value.setFont(value.getFont().deriveFont(Font.BOLD, 13f));
        panel.add(keyLabel);
        panel.add(value);
        return panel;
    }

    private JSeparator verticalSeparator() {
        JSeparator separator = new JSeparator(SwingConstants.VERTICAL);
        separator.setPreferredSize(new Dimension(1, 24));
        return separator;
    }

    private void bindActions() {
        startButton.addActionListener(e -> manager.requestStart());
        stopButton.addActionListener(e -> manager.requestStop());
        restartButton.addActionListener(e -> manager.requestRestart());
        homeButton.addActionListener(e -> openPage("/"));
        gamemodeButton.addActionListener(e -> openGameMode());
        bigscreenButton.addActionListener(e -> openBigScreen());
        openLogButton.addActionListener(e -> openLogs());
        openDataButton.addActionListener(e -> openDataDir());
        settingsButton.addActionListener(e -> openSettings());
        envSettingsButton.addActionListener(e -> openEnvironmentSettings());
        checkUpdateButton.addActionListener(e -> openUpdateDialog(null));
    }

    private void onTick() {
        tickCounter++;
        updateStatusView();
        if (tickCounter % 2 == 0) {
            refreshLog();
        }
    }

    private void updateStatusView() {
        FkStatus s = manager.status();

        Color color;
        switch (s.state) {
            case RUNNING -> color = s.healthy ? COLOR_RUNNING : COLOR_STARTING;
            case STARTING, STOPPING -> color = COLOR_STARTING;
            case ERROR -> color = COLOR_ERROR;
            default -> color = COLOR_STOPPED;
        }
        dotLabel.setForeground(color);

        String stateText = s.state.getLabel();
        if (s.adopted && s.state == FkState.RUNNING) {
            stateText = "运行中（外部实例）";
        }
        stateLabel.setText(stateText);
        stateLabel.setForeground(s.state == FkState.ERROR ? COLOR_ERROR : COLOR_TEXT);
        messageLabel.setText(s.message == null ? "" : s.message);

        pidValue.setText(s.pid > 0 ? String.valueOf(s.pid) : "-");
        portValue.setText(s.port > 0 ? String.valueOf(s.port) : "-");
        if (s.startedAt > 0 && (s.state == FkState.RUNNING || s.state == FkState.STOPPING)) {
            uptimeValue.setText(formatDuration(System.currentTimeMillis() - s.startedAt));
        } else {
            uptimeValue.setText("-");
        }
        if (s.healthy) {
            healthValue.setText("正常");
            healthValue.setForeground(COLOR_RUNNING);
        } else if (s.state == FkState.RUNNING) {
            healthValue.setText("无响应");
            healthValue.setForeground(COLOR_STARTING);
        } else {
            healthValue.setText("-");
            healthValue.setForeground(COLOR_MUTED);
        }

        Path fkDir = manager.resolveFkDir();
        Path jar = fkDir != null ? manager.resolveFkJar(fkDir) : null;
        if (jar != null) {
            programValue.setText(jar.toString());
            programValue.setToolTipText(jar.toString());
        } else {
            programValue.setText("未找到 FK 程序：可在「设置」指定 FK 目录，或在「检查更新」中补齐本地组件");
            programValue.setToolTipText(null);
        }

        boolean busy = s.state == FkState.STARTING || s.state == FkState.STOPPING;
        startButton.setEnabled(!busy && s.pid == 0
                && (s.state == FkState.STOPPED || s.state == FkState.ERROR));
        stopButton.setEnabled(!busy && s.pid > 0
                && (s.state == FkState.RUNNING || s.state == FkState.ERROR));
        restartButton.setEnabled(!busy && s.pid > 0 && s.state == FkState.RUNNING);
        boolean pageAvailable = s.state == FkState.RUNNING && s.port > 0;
        homeButton.setEnabled(pageAvailable);
        // 游戏模式与大屏模式 v2 均由 fkl-hub 自带回环 UI 驱动，不依赖本地 FK 进程（仅绑定远程 FK 时也可打开）
        gamemodeButton.setEnabled(true);
        bigscreenButton.setEnabled(true);
        openDataButton.setEnabled(fkDir != null);

        FkAgentLink.Status fk = hub.fkLink().status();
        agentValue.setText(AgentTexts.fkStatusShort(fk));
        agentValue.setToolTipText(AgentTexts.fkStatusDetail(fk));
        gameValue.setText(AgentTexts.gameStatus(hub.launchManager().status()));
    }

    private void refreshLog() {
        Path logFile = manager.primaryLogFile();
        List<String> lines = LogTailer.tail(logFile, 400);
        String text = String.join("\n", lines);
        if (text.equals(lastLogText)) {
            return;
        }
        lastLogText = text;
        JScrollBar bar = logScroll.getVerticalScrollBar();
        boolean atBottom = bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 48;
        logArea.setText(text.isEmpty() ? "(日志为空)" : text);
        if (atBottom) {
            logArea.setCaretPosition(logArea.getDocument().getLength());
            SwingUtilities.invokeLater(() -> bar.setValue(bar.getMaximum()));
        }
        logPathLabel.setText("运行日志：" + logFile + "（末尾 " + lines.size() + " 行，自动刷新）");
    }

    private void handleCloseRequest() {
        if (trayManager != null) {
            setVisible(false);
            if (!trayHintShown) {
                trayHintShown = true;
                trayManager.showMessage("Frontend-Killer 守护",
                        "已最小化到系统托盘，FK 继续由守护程序管理。双击托盘图标可重新打开，右键可退出。");
            }
        } else {
            // 无托盘环境：缩到任务栏，避免关闭窗口导致守护被误退出
            setExtendedState(getExtendedState() | Frame.ICONIFIED);
        }
    }

    /** 从托盘恢复并置前主窗口（可在 AWT 线程调用） */
    public void showFromTray() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::showFromTray);
            return;
        }
        setVisible(true);
        setExtendedState(getExtendedState() & ~Frame.ICONIFIED);
        toFront();
        requestFocus();
    }

    /** 请求退出守护。若 FK 正在运行，询问「停止并退出 / 仅退出守护 / 取消」 */
    public void requestExit() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::requestExit);
            return;
        }
        FkStatus s = manager.status();
        boolean running = s.pid > 0
                && (s.state == FkState.RUNNING || s.state == FkState.STARTING || s.state == FkState.STOPPING);
        if (running) {
            Object[] options = {"停止 FK 并退出", "仅退出守护", "取消"};
            int choice = JOptionPane.showOptionDialog(this,
                    "FK 主程序正在运行（PID " + s.pid + "）。\n退出守护时是否同时停止它？\n"
                            + "（选「仅退出守护」时 FK 继续运行，下次启动守护会自动接管它）",
                    "退出守护", JOptionPane.YES_NO_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE,
                    null, options, options[2]);
            if (choice == 2 || choice == JOptionPane.CLOSED_OPTION) {
                return;
            }
            if (choice == 0) {
                setVisible(false);
                if (trayManager != null) {
                    trayManager.remove();
                }
                Thread exitThread = new Thread(() -> {
                    gameModeShell.close();
                    bigScreenShell.close();
                    manager.stopForExit();
                    System.exit(0);
                }, "guardian-exit");
                exitThread.setDaemon(false);
                exitThread.start();
                return;
            }
            exitNow();
            return;
        }
        int confirm = JOptionPane.showConfirmDialog(this, "确定要退出守护程序吗？", "退出守护",
                JOptionPane.OK_CANCEL_OPTION);
        if (confirm == JOptionPane.OK_OPTION) {
            exitNow();
        }
    }

    private void exitNow() {
        gameModeShell.close();
        bigScreenShell.close();
        if (trayManager != null) {
            trayManager.remove();
        }
        manager.shutdown();
        dispose();
        System.exit(0);
    }

    // ------------------------------------------------------------------ 打开页面与目录

    /** 打开本机「游戏模式」窗口（JCEF 普通窗口；JCEF 不可用时回退系统浏览器），可在任意线程调用 */
    public void openGameMode() {
        gameModeShell.open();
    }

    /** 关闭游戏模式窗口（退出程序前调用）。 */
    public void closeGameMode() {
        gameModeShell.close();
    }

    /** 打开大屏模式 v2（JCEF 无边框窗口；JCEF 不可用时回退系统浏览器），可在任意线程调用 */
    public void openBigScreen() {
        bigScreenShell.open();
    }

    /** 关闭大屏窗口（退出程序前调用）。 */
    public void closeBigScreen() {
        bigScreenShell.close();
    }

    /** 打开 FK 页面（path 例如 "/"、"/gamemode"、"/bigscreen"），可在 AWT 线程调用 */
    public void openPage(String path) {
        FkStatus s = manager.status();
        if (s.port <= 0) {
            return;
        }
        String url = "http://127.0.0.1:" + s.port + path;
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return;
            }
            if (isWindows()) {
                new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
                return;
            }
            new ProcessBuilder("xdg-open", url).start();
        } catch (Exception e) {
            Log.warn("打开页面失败: " + e.getMessage());
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
                    "无法打开浏览器：\n" + url + "\n" + e.getMessage(), "打开页面", JOptionPane.WARNING_MESSAGE));
        }
    }

    private void openLogs() {
        Path fkDir = manager.resolveFkDir();
        if (fkDir != null && Files.isDirectory(fkDir.resolve("logs"))) {
            openPath(fkDir.resolve("logs"));
            return;
        }
        try {
            Path dir = home.resolve("logs");
            Files.createDirectories(dir);
            openPath(dir);
        } catch (Exception e) {
            showError("无法打开日志目录：" + e.getMessage());
        }
    }

    private void openDataDir() {
        Path fkDir = manager.resolveFkDir();
        if (fkDir == null) {
            showError("未找到 FK 主程序目录，请先在「设置」中指定");
            return;
        }
        Path data = fkDir.resolve("data");
        openPath(Files.isDirectory(data) ? data : fkDir);
    }

    private void openPath(Path path) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(path.toFile());
                return;
            }
            if (isWindows()) {
                new ProcessBuilder("explorer", path.toString()).start();
                return;
            }
            new ProcessBuilder("xdg-open", path.toString()).start();
        } catch (Exception e) {
            Log.warn("打开目录失败: " + e.getMessage());
            showError("无法打开目录：" + path + "\n" + e.getMessage());
        }
    }

    private void openSettings() {
        SettingsDialog dialog = new SettingsDialog(this, config, home);
        dialog.setVisible(true);
        if (dialog.isSaved()) {
            updateStatusView();
            refreshLog();
        }
    }

    private void openEnvironmentSettings() {
        EnvironmentSettingsDialog dialog = new EnvironmentSettingsDialog(this, hub, manager.status().port);
        dialog.setVisible(true);
        if (dialog.isSaved()) {
            updateStatusView();
        }
    }

    /** 打开检查更新对话框；preloaded 非空时直接展示该检查结果（自动检查发现更新时使用），可在任意线程调用 */
    public void openUpdateDialog(UpdateService.CheckResult preloaded) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> openUpdateDialog(preloaded));
            return;
        }
        UpdateDialog dialog = new UpdateDialog(this, updateService, manager, config, home, preloaded,
                this::onFkUpdated);
        dialog.setVisible(true);
        checkUpdateButton.setText(dialog.hasPendingUpdate() ? "检查更新（发现新版本）" : "检查更新");
    }

    private void onFkUpdated() {
        SwingUtilities.invokeLater(() -> {
            updateStatusView();
            refreshLog();
        });
    }

    /** 启动后台自动检查更新（配置 update.auto.check 开启时）；发现可安装的新版本时弹窗或托盘提示 */
    public void autoCheckUpdates() {
        if (!config.isUpdateAutoCheck()) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            UpdateService.CheckResult result = updateService.checkAll();
            if (!result.hasInstallableUpdate()) {
                Log.info("自动检查更新：" + result.summary());
                return;
            }
            Log.info("自动检查更新：发现新版本（" + result.summary() + "）");
            SwingUtilities.invokeLater(() -> {
                checkUpdateButton.setText("检查更新（发现新版本）");
                if (isVisible()) {
                    openUpdateDialog(result);
                } else if (trayManager != null) {
                    trayManager.showMessage("fkl-hub 发现新版本",
                            result.summary() + "。右键托盘选「检查更新」查看更新说明。");
                }
            });
        }, "update-auto-check");
        t.setDaemon(true);
        t.start();
    }

    private void showError(String message) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, message,
                    "Frontend-Killer 守护", JOptionPane.WARNING_MESSAGE));
            return;
        }
        JOptionPane.showMessageDialog(this, message, "Frontend-Killer 守护", JOptionPane.WARNING_MESSAGE);
    }

    private static String formatDuration(long millis) {
        long totalSeconds = Math.max(0, millis / 1000);
        long days = totalSeconds / 86400;
        long hours = (totalSeconds % 86400) / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        String hms = String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds);
        return days > 0 ? days + " 天 " + hms : hms;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}

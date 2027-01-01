package com.gamelist.guardian.ui;

import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.config.HubConfig;
import com.fkl.hub.agent.fk.FkAgentLink;
import com.fkl.hub.agent.launch.LaunchProfile;
import com.fkl.hub.agent.retro.CoreInfo;
import com.fkl.hub.agent.retro.CoreScanner;
import com.fkl.hub.agent.retro.RetroArchInstall;
import com.fkl.hub.agent.retro.RetroArchLocator;
import com.fkl.hub.agent.ui.ThemeService;
import com.fkl.hub.agent.ui.UiServer;
import com.fkl.sdk.exception.FkApiException;
import com.fkl.sdk.model.RegisterResponse;
import com.gamelist.guardian.Log;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;

/**
 * 环境设置对话框（三组）：
 * 1) FK 对接：FK 服务器地址、设备名称、心跳间隔、配对 / 解除配对；
 * 2) RetroArch：可执行文件、配置目录、核心目录、额外启动参数与探测结果；
 * 3) 游戏模式：大屏模式行为（全屏、自动进入、主题与显示器下拉选择、可游玩系统）与模拟器启动默认
 *    （launch-profile.json 的 Provider 默认层：默认全屏、启动命令模板）。
 *
 * 保存后写入 hub.properties 与 launch-profile.json，并立即重连 FK、清空核心扫描缓存；
 * 大屏 UI 服务已在运行时还会推送 config / state 事件，让打开着的大屏界面即时生效。
 */
public class EnvironmentSettingsDialog extends JDialog {

    private static final Color COLOR_OK = new Color(0x16A34A);
    private static final Color COLOR_ERROR = new Color(0xDC2626);
    private static final Color COLOR_MUTED = new Color(0x6B7280);

    private final HubAgent hub;
    private final int localFkPort;
    private boolean saved = false;
    /** True while a pairing request is in flight (guards the pair buttons). */
    private boolean pairing = false;

    // ---- FK 对接 ----
    private final JTextField fkUrlField = new JTextField(34);
    private final JTextField deviceNameField = new JTextField(34);
    private final JSpinner heartbeatSpinner = new JSpinner(
            new SpinnerNumberModel(HubConfig.DEFAULT_HEARTBEAT_SECONDS, HubConfig.MIN_HEARTBEAT_SECONDS,
                    HubConfig.MAX_HEARTBEAT_SECONDS, 5));
    private final JLabel fkStatusValue = new JLabel("-");
    private final JTextField pairCodeField = new JTextField(14);
    private final JButton pairButton = new JButton("配对");
    private final JButton unpairButton = new JButton("解除配对");

    // ---- RetroArch ----
    private final JTextField exeField = new JTextField(34);
    private final JTextField configDirField = new JTextField(34);
    private final JTextField coresDirField = new JTextField(34);
    private final JTextField extraArgsField = new JTextField(34);
    private final JTextArea probeArea = new JTextArea(6, 48);
    private final JButton probeButton = new JButton("重新探测");

    // ---- 游戏模式 ----
    private final JCheckBox bigScreenFullscreenCheck = new JCheckBox("全屏运行大屏界面");
    private final JCheckBox bigScreenAutoStartCheck = new JCheckBox("启动后自动进入大屏模式");
    private final JComboBox<ThemeChoice> themeCombo = new JComboBox<>();
    private final JComboBox<String> displayCombo = new JComboBox<>();
    private final JTextField systemsField = new JTextField(34);
    private final JCheckBox providerFullscreenCheck = new JCheckBox("启动游戏时默认全屏");
    private final JTextField argsTemplateField = new JTextField(34);
    private final JLabel profileCoverageLabel = new JLabel("-");
    private final JButton openProfileButton = new JButton("打开启动配置");

    private final FkAgentLink.Listener fkListener = s -> SwingUtilities.invokeLater(this::refreshFkStatus);

    public EnvironmentSettingsDialog(Frame owner, HubAgent hub, int localFkPort) {
        super(owner, "环境设置", true);
        this.hub = hub;
        this.localFkPort = localFkPort;
        buildUi();
        bindActions();
        loadValues();
        hub.fkLink().addListener(fkListener);
        refreshFkStatus();
        probeRetroArch();
        pack();
        setResizable(false);
        setLocationRelativeTo(owner);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    }

    public boolean isSaved() {
        return saved;
    }

    @Override
    public void dispose() {
        hub.fkLink().removeListener(fkListener);
        super.dispose();
    }

    // ------------------------------------------------------------------ UI 构建

    private void buildUi() {
        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBorder(new EmptyBorder(14, 14, 12, 14));

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("FK 对接", buildFkPanel());
        tabs.addTab("RetroArch", buildRetroArchPanel());
        tabs.addTab("游戏模式", buildGameModePanel());
        root.add(tabs, BorderLayout.CENTER);

        JButton cancelButton = new JButton("取消");
        cancelButton.addActionListener(e -> dispose());
        JButton saveButton = new JButton("保存");
        saveButton.addActionListener(e -> onSave());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.add(cancelButton);
        buttons.add(saveButton);
        root.add(buttons, BorderLayout.SOUTH);

        setContentPane(root);
        getRootPane().setDefaultButton(saveButton);
    }

    private void bindActions() {
        pairButton.addActionListener(e -> onPair());
        unpairButton.addActionListener(e -> onUnpair());
        probeButton.addActionListener(e -> probeRetroArch());
        openProfileButton.addActionListener(e -> openProfileFile());
    }

    private JPanel buildFkPanel() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(new EmptyBorder(12, 12, 12, 12));
        GridBagConstraints gc = baseConstraints();

        int row = 0;
        addFieldRow(form, gc, row++, "FK 服务器地址", fkUrlField, "填入本机端口", this::fillLocalFkUrl);
        addFieldRow(form, gc, row++, "设备名称（留空用主机名）", deviceNameField, null, null);

        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        form.add(keyLabel("心跳间隔"), gc);
        gc.gridx = 1;
        gc.gridy = row;
        gc.gridwidth = 2;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        JPanel heartbeatPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        heartbeatPanel.add(heartbeatSpinner);
        heartbeatPanel.add(new JLabel("秒（" + HubConfig.MIN_HEARTBEAT_SECONDS + "–"
                + HubConfig.MAX_HEARTBEAT_SECONDS + "）"));
        form.add(heartbeatPanel, gc);
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        row++;

        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        form.add(keyLabel("连接状态"), gc);
        gc.gridx = 1;
        gc.gridy = row;
        gc.gridwidth = 2;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(fkStatusValue, gc);
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        row++;

        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        form.add(keyLabel("注册码"), gc);
        gc.gridx = 1;
        gc.gridy = row;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(pairCodeField, gc);
        gc.gridx = 2;
        gc.gridy = row;
        gc.weightx = 0;
        gc.fill = GridBagConstraints.NONE;
        JPanel pairButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        pairButtons.add(pairButton);
        pairButtons.add(unpairButton);
        form.add(pairButtons, gc);
        row++;

        gc.gridx = 0;
        gc.gridy = row;
        gc.gridwidth = 3;
        gc.fill = GridBagConstraints.HORIZONTAL;
        JLabel hint = new JLabel("<html>在 FK「系统设置 › 游戏服务」中开启游戏服务并生成注册码，填入后点击「配对」。"
                + "配对成功后设备令牌保存在 fk-token.txt，心跳会自动上报可游玩机种与正在运行的游戏。</html>");
        hint.setForeground(COLOR_MUTED);
        form.add(hint, gc);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(form, BorderLayout.NORTH);
        return panel;
    }

    private JPanel buildRetroArchPanel() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(new EmptyBorder(12, 12, 12, 12));
        GridBagConstraints gc = baseConstraints();

        int row = 0;
        addFieldRow(form, gc, row++, "可执行文件路径（留空自动探测）", exeField, "浏览", this::browseExe);
        addFieldRow(form, gc, row++, "配置目录（含 retroarch.cfg）", configDirField, "浏览", browseDir(configDirField));
        addFieldRow(form, gc, row++, "核心目录（cores）", coresDirField, "浏览", browseDir(coresDirField));
        addFieldRow(form, gc, row++, "额外启动参数", extraArgsField, null, null);

        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        form.add(keyLabel("探测结果"), gc);
        gc.gridx = 1;
        gc.gridy = row;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        probeArea.setEditable(false);
        probeArea.setLineWrap(true);
        probeArea.setWrapStyleWord(true);
        probeArea.setBackground(new Color(0xF9FAFB));
        probeArea.setForeground(new Color(0x374151));
        probeArea.setBorder(new EmptyBorder(6, 8, 6, 8));
        JScrollPane probeScroll = new JScrollPane(probeArea);
        probeScroll.setBorder(BorderFactory.createLineBorder(new Color(0xE5E7EB)));
        form.add(probeScroll, gc);
        gc.gridx = 2;
        gc.gridy = row;
        gc.weightx = 0;
        gc.fill = GridBagConstraints.NONE;
        form.add(probeButton, gc);
        row++;

        gc.gridx = 0;
        gc.gridy = row;
        gc.gridwidth = 3;
        gc.fill = GridBagConstraints.HORIZONTAL;
        JLabel hint = new JLabel("<html>「额外启动参数」会追加到每次启动的命令行末尾（hub.properties 的 retroarch.extra.args），"
                + "例如 --verbose。核心目录与配置目录留空时会按 retroarch.cfg 与常见安装位置自动探测。</html>");
        hint.setForeground(COLOR_MUTED);
        form.add(hint, gc);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(form, BorderLayout.NORTH);
        return panel;
    }

    private JPanel buildGameModePanel() {
        JPanel content = new JPanel(new BorderLayout(0, 10));
        content.setBorder(new EmptyBorder(12, 12, 12, 12));

        JPanel bigScreen = new JPanel(new GridBagLayout());
        bigScreen.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(new Color(0xE5E7EB)), "大屏模式（游戏模式 v2）"));
        GridBagConstraints gc = baseConstraints();
        int row = 0;
        gc.gridx = 0;
        gc.gridy = row++;
        gc.gridwidth = 2;
        gc.fill = GridBagConstraints.HORIZONTAL;
        bigScreen.add(bigScreenFullscreenCheck, gc);
        gc.gridx = 0;
        gc.gridy = row++;
        gc.gridwidth = 2;
        bigScreen.add(bigScreenAutoStartCheck, gc);
        resetConstraints(gc);
        row = addComponentRow(bigScreen, gc, row, "主题", themeCombo);
        row = addComponentRow(bigScreen, gc, row, "显示大屏的显示器", displayCombo);
        row = addFieldRowWithRow(bigScreen, gc, row, "可游玩系统（逗号分隔，留空全部）", systemsField);

        gc.gridx = 0;
        gc.gridy = row;
        gc.gridwidth = 2;
        gc.fill = GridBagConstraints.HORIZONTAL;
        JLabel bigScreenHint = new JLabel("<html>大屏界面由内置 Chromium 无边框窗口显示（F11 切换全屏 / 窗口）。"
                + "主题来自内置主题与 home/themes 目录下的自定义主题；「启动后自动进入大屏模式」需重启生效。</html>");
        bigScreenHint.setForeground(COLOR_MUTED);
        bigScreen.add(bigScreenHint, gc);
        resetConstraints(gc);

        JPanel provider = new JPanel(new GridBagLayout());
        provider.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(new Color(0xE5E7EB)),
                "模拟器启动默认（launch-profile.json 的 Provider 默认层）"));
        GridBagConstraints pc = baseConstraints();
        int prow = 0;
        pc.gridx = 0;
        pc.gridy = prow++;
        pc.gridwidth = 3;
        pc.fill = GridBagConstraints.HORIZONTAL;
        provider.add(providerFullscreenCheck, pc);
        resetConstraints(pc);
        prow = addFieldRowWithRow(provider, pc, prow, "启动命令模板", argsTemplateField);

        pc.gridx = 0;
        pc.gridy = prow;
        pc.weightx = 0;
        pc.gridwidth = 1;
        pc.fill = GridBagConstraints.NONE;
        provider.add(keyLabel("覆盖情况"), pc);
        pc.gridx = 1;
        pc.gridy = prow;
        pc.weightx = 1;
        pc.fill = GridBagConstraints.HORIZONTAL;
        provider.add(profileCoverageLabel, pc);
        pc.gridx = 2;
        pc.gridy = prow;
        pc.weightx = 0;
        pc.fill = GridBagConstraints.NONE;
        provider.add(openProfileButton, pc);
        prow++;

        pc.gridx = 0;
        pc.gridy = prow;
        pc.gridwidth = 3;
        pc.fill = GridBagConstraints.HORIZONTAL;
        JLabel hint = new JLabel("<html>占位符：{core} 核心文件、{rom} 游戏文件、{fullscreen} 全屏参数（非全屏时为空）。"
                + "系统 / 平台 / 游戏三层的核心与 BIOS 覆盖在 launch-profile.json 中维护，本页只改默认层。</html>");
        hint.setForeground(COLOR_MUTED);
        provider.add(hint, pc);

        content.add(bigScreen, BorderLayout.NORTH);
        content.add(provider, BorderLayout.CENTER);
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(content, BorderLayout.NORTH);
        return panel;
    }

    private GridBagConstraints baseConstraints() {
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(6, 6, 6, 6);
        gc.anchor = GridBagConstraints.WEST;
        return gc;
    }

    private JLabel keyLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(new Color(0x374151));
        return label;
    }

    private void addFieldRow(JPanel form, GridBagConstraints gc, int row, String labelText,
                             JTextField field, String buttonText, Runnable action) {
        addFieldRowWithRow(form, gc, row, labelText, field);
        if (buttonText != null && action != null) {
            gc.gridx = 2;
            gc.gridy = row;
            gc.weightx = 0;
            gc.gridwidth = 1;
            gc.fill = GridBagConstraints.NONE;
            JButton button = new JButton(buttonText);
            button.addActionListener(e -> action.run());
            form.add(button, gc);
        }
        resetConstraints(gc);
    }

    /** 添加「标题 + 输入框」两列（不添加按钮列）并返回下一行行号。 */
    private int addFieldRowWithRow(JPanel form, GridBagConstraints gc, int row, String labelText, JTextField field) {
        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        form.add(keyLabel(labelText), gc);
        gc.gridx = 1;
        gc.gridy = row;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(field, gc);
        resetConstraints(gc);
        return row + 1;
    }

    /** 添加「标题 + 任意组件（下拉框等）」两列并返回下一行行号。 */
    private int addComponentRow(JPanel form, GridBagConstraints gc, int row, String labelText, JComponent field) {
        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        form.add(keyLabel(labelText), gc);
        gc.gridx = 1;
        gc.gridy = row;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(field, gc);
        resetConstraints(gc);
        return row + 1;
    }

    /** 让 GridBagConstraints 回到默认，避免上一次跨列/拉伸影响后续行。 */
    private void resetConstraints(GridBagConstraints gc) {
        gc.gridx = 0;
        gc.gridy = 0;
        gc.weightx = 0;
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
    }

    // ------------------------------------------------------------------ 数据填充

    private void loadValues() {
        HubConfig config = hub.config();
        fkUrlField.setText(config.getFkUrl());
        if (text(fkUrlField).isEmpty() && localFkPort > 0) {
            fkUrlField.setText("http://127.0.0.1:" + localFkPort);
        }
        deviceNameField.setText(config.getFkDeviceName());
        heartbeatSpinner.setValue(Math.max(HubConfig.MIN_HEARTBEAT_SECONDS,
                Math.min(HubConfig.MAX_HEARTBEAT_SECONDS, config.getFkHeartbeatSeconds())));

        LaunchProfile profile = loadProfile();

        String exe = text(profile.getProvider().getExecutable());
        if (exe.isEmpty()) {
            exe = config.getRetroArchPath() == null ? "" : config.getRetroArchPath();
        }
        exeField.setText(exe);
        configDirField.setText(config.getRetroArchConfigDir());
        String cores = config.getRetroArchCoresDir();
        if (cores == null || cores.isBlank()) {
            cores = profile.getProvider().getCoresDir();
        }
        coresDirField.setText(cores == null ? "" : cores);
        extraArgsField.setText(config.getRetroArchExtraArgs());

        bigScreenFullscreenCheck.setSelected(config.isBigScreenFullscreen());
        bigScreenAutoStartCheck.setSelected(config.isBigScreenAutoStart());
        populateThemeCombo(config.getBigScreenTheme());
        populateDisplayCombo(config.getBigScreenDisplay());
        systemsField.setText(config.getBigScreenSystems());
        Boolean providerFullscreen = profile.getProvider().getFullscreen();
        providerFullscreenCheck.setSelected(providerFullscreen == null || providerFullscreen);
        argsTemplateField.setText(profile.getProvider().effectiveArgsTemplate());
        refreshCoverage(profile);
    }

    private LaunchProfile loadProfile() {
        try {
            return LaunchProfile.load(hub.paths().launchProfileFile());
        } catch (IllegalArgumentException e) {
            Log.warn("读取启动配置失败，使用默认值: " + e.getMessage());
            return new LaunchProfile();
        }
    }

    private void refreshCoverage(LaunchProfile profile) {
        profileCoverageLabel.setText("系统覆盖 " + profile.getSystems().size() + " 项 · 平台覆盖 "
                + profile.getPlatforms().size() + " 项 · 游戏覆盖 " + profile.getGames().size() + " 项");
    }

    /** 用内置主题与 home/themes 自定义主题填充主题下拉框，并选中当前配置的主题。 */
    private void populateThemeCombo(String current) {
        themeCombo.removeAllItems();
        String wanted = text(current);
        if (wanted.isEmpty()) {
            wanted = "default";
        }
        boolean found = false;
        try {
            for (Map<String, Object> theme : new ThemeService(hub.paths()).list()) {
                String id = text(theme.get("id") == null ? "" : String.valueOf(theme.get("id")));
                if (id.isEmpty()) {
                    continue;
                }
                String name = text(theme.get("name") == null ? "" : String.valueOf(theme.get("name")));
                if (name.equals(id)) {
                    name = "";
                }
                ThemeChoice choice = new ThemeChoice(id, name);
                themeCombo.addItem(choice);
                if (id.equals(wanted)) {
                    themeCombo.setSelectedItem(choice);
                    found = true;
                }
            }
        } catch (RuntimeException e) {
            Log.warn("读取主题列表失败: " + e.getMessage());
        }
        if (!found) {
            ThemeChoice fallback = new ThemeChoice(wanted, "");
            themeCombo.addItem(fallback);
            themeCombo.setSelectedItem(fallback);
        }
    }

    /** 填充目标显示器下拉框（第一项为自动/主显示器），选中配置的显示器索引。 */
    private void populateDisplayCombo(int current) {
        displayCombo.removeAllItems();
        int selected = 0;
        try {
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            GraphicsDevice[] devices = env.getScreenDevices();
            GraphicsDevice primary = env.getDefaultScreenDevice();
            displayCombo.addItem("自动（主显示器）");
            for (int i = 0; i < devices.length; i++) {
                GraphicsConfiguration gc = devices[i].getDefaultConfiguration();
                Rectangle bounds = gc != null ? gc.getBounds() : new Rectangle(0, 0, 0, 0);
                displayCombo.addItem("显示器 " + (i + 1) + "：" + bounds.width + "×" + bounds.height
                        + (devices[i].equals(primary) ? "（主）" : ""));
            }
            if (current >= 0 && current < devices.length) {
                selected = current + 1;
            }
        } catch (RuntimeException e) {
            displayCombo.addItem("自动（主显示器）");
            Log.warn("读取显示器列表失败: " + e.getMessage());
        }
        displayCombo.setSelectedIndex(selected);
    }

    // ------------------------------------------------------------------ 交互动作

    private void fillLocalFkUrl() {
        fkUrlField.setText("http://127.0.0.1:" + (localFkPort > 0 ? localFkPort : 8080));
    }

    private void browseExe() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        chooser.setDialogTitle("选择 RetroArch 可执行文件");
        seedChooser(chooser, exeField);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            exeField.setText(chooser.getSelectedFile().getAbsolutePath());
            probeRetroArch();
        }
    }

    private Runnable browseDir(JTextField field) {
        return () -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            chooser.setDialogTitle("选择目录");
            seedChooser(chooser, field);
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                field.setText(chooser.getSelectedFile().getAbsolutePath());
                probeRetroArch();
            }
        };
    }

    private void seedChooser(JFileChooser chooser, JTextField field) {
        String text = text(field);
        if (!text.isEmpty()) {
            File f = new File(text);
            if (f.exists()) {
                chooser.setSelectedFile(f);
            }
        }
    }

    private void probeRetroArch() {
        HubConfig probe = new HubConfig();
        probe.setRetroArchPath(text(exeField));
        probe.setRetroArchConfigDir(text(configDirField));
        probe.setRetroArchCoresDir(text(coresDirField));
        RetroArchInstall install = RetroArchLocator.detect(probe);
        if (install == null) {
            probeArea.setText("未找到 RetroArch：请填写可执行文件路径，或确认已安装（PATH 与常见安装目录会被自动探测）。");
            return;
        }
        List<CoreInfo> cores = CoreScanner.scan(install.coresDir(), install.infoDir(), hub.catalog());
        long installed = cores.stream().filter(CoreInfo::installed).count();
        List<String> systems = CoreScanner.playableSystems(cores);
        probeArea.setText("可执行文件：" + install.executable() + "\n"
                + "配置目录：" + install.configDir() + "\n"
                + "核心目录：" + install.coresDir() + "\n"
                + "已安装核心：" + installed + " 个（识别 .info " + cores.size() + " 个）\n"
                + "可游玩系统：" + (systems.isEmpty() ? "（无）" : String.join(", ", systems)));
        probeArea.setCaretPosition(0);
    }

    private void refreshFkStatus() {
        FkAgentLink.Status status = hub.fkLink().status();
        fkStatusValue.setText(AgentTexts.fkStatusDetail(status));
        FkAgentLink.State state = status == null ? null : status.state();
        if (state == FkAgentLink.State.CONNECTED) {
            fkStatusValue.setForeground(COLOR_OK);
        } else if (state == FkAgentLink.State.ERROR || state == FkAgentLink.State.UNAUTHORIZED) {
            fkStatusValue.setForeground(COLOR_ERROR);
        } else {
            fkStatusValue.setForeground(COLOR_MUTED);
        }
        boolean idle = !pairing && state != FkAgentLink.State.STOPPED;
        pairButton.setEnabled(idle);
        unpairButton.setEnabled(idle && hub.fkLink().hasToken());
    }

    private void onPair() {
        String code = text(pairCodeField);
        if (code.isEmpty()) {
            showMessage("请输入 FK 生成的注册码");
            return;
        }
        if (text(fkUrlField).isEmpty()) {
            showMessage("请先填写 FK 服务器地址");
            return;
        }
        applyFkFields();
        pairing = true;
        refreshFkStatus();
        new SwingWorker<RegisterResponse, Void>() {
            @Override
            protected RegisterResponse doInBackground() {
                return hub.fkLink().pair(code);
            }

            @Override
            protected void done() {
                try {
                    RegisterResponse response = get();
                    String deviceId = response != null && response.device() != null
                            ? response.device().id() : null;
                    pairCodeField.setText("");
                    Log.info("FK 配对成功，设备 ID=" + deviceId);
                    JOptionPane.showMessageDialog(EnvironmentSettingsDialog.this,
                            "配对成功" + (deviceId != null ? "，设备 ID：" + deviceId : ""), "FK 对接",
                            JOptionPane.INFORMATION_MESSAGE);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    String message = cause instanceof FkApiException api
                            ? "FK 拒绝配对（" + api.code() + "）：" + api.getMessage()
                            : "配对失败：" + cause.getMessage();
                    Log.warn("FK 配对失败: " + cause.getMessage());
                    JOptionPane.showMessageDialog(EnvironmentSettingsDialog.this, message, "FK 对接",
                            JOptionPane.WARNING_MESSAGE);
                } finally {
                    pairing = false;
                    refreshFkStatus();
                }
            }
        }.execute();
    }

    private void onUnpair() {
        int confirm = JOptionPane.showConfirmDialog(this,
                "解除配对会删除本机的设备令牌（fk-token.txt），之后需要重新输入注册码配对。\n确定要解除配对吗？",
                "解除配对", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }
        try {
            hub.fkLink().unpair();
            Log.info("已解除 FK 配对");
            refreshFkStatus();
        } catch (RuntimeException e) {
            showMessage("解除配对失败：" + e.getMessage());
        }
    }

    private void applyFkFields() {
        HubConfig config = hub.config();
        config.setFkUrl(text(fkUrlField));
        config.setFkDeviceName(text(deviceNameField));
        config.setFkHeartbeatSeconds((Integer) heartbeatSpinner.getValue());
    }

    private void onSave() {
        HubConfig config = hub.config();
        applyFkFields();

        config.setRetroArchPath(text(exeField));
        config.setRetroArchConfigDir(text(configDirField));
        config.setRetroArchCoresDir(text(coresDirField));
        config.setRetroArchExtraArgs(text(extraArgsField));

        config.setBigScreenFullscreen(bigScreenFullscreenCheck.isSelected());
        config.setBigScreenAutoStart(bigScreenAutoStartCheck.isSelected());
        Object themeChoice = themeCombo.getSelectedItem();
        config.setBigScreenTheme(themeChoice instanceof ThemeChoice choice ? choice.id() : "default");
        int displayIndex = displayCombo.getSelectedIndex();
        config.setBigScreenDisplay(displayIndex <= 0 ? HubConfig.DISPLAY_AUTO : displayIndex - 1);
        config.setBigScreenSystems(text(systemsField));

        LaunchProfile profile;
        try {
            profile = LaunchProfile.load(hub.paths().launchProfileFile());
        } catch (IllegalArgumentException e) {
            profile = new LaunchProfile();
        }
        LaunchProfile.Provider provider = profile.getProvider();
        // hub.properties is the single place edited here for the RetroArch binary and cores dir;
        // provider overrides from launch-profile.json are migrated into the environment settings.
        provider.setExecutable("");
        provider.setCoresDir("");
        provider.setFullscreen(providerFullscreenCheck.isSelected());
        String template = text(argsTemplateField);
        provider.setArgsTemplate(template.isEmpty() ? LaunchProfile.DEFAULT_ARGS_TEMPLATE : template);
        profile.normalize();

        try {
            profile.save(hub.paths().launchProfileFile());
            hub.saveConfig();
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "保存设置失败：" + e.getMessage(),
                    "环境设置", JOptionPane.ERROR_MESSAGE);
            return;
        }
        saved = true;
        notifyUiServer();
        Log.info("环境设置已保存：fkUrl=" + config.getFkUrl() + "，retroarch=" + config.getRetroArchPath()
                + "，fullscreen=" + config.isBigScreenFullscreen() + "，autoStart=" + config.isBigScreenAutoStart()
                + "，theme=" + config.getBigScreenTheme() + "，display=" + config.getBigScreenDisplay());
        dispose();
    }

    /** 大屏 UI 服务已在运行时，推送最新 config / state，让打开着的大屏界面立即生效。 */
    private void notifyUiServer() {
        UiServer server = hub.existingUiServer();
        if (server == null) {
            return;
        }
        try {
            server.events().publish("config", server.api().configJson());
            server.events().publish("state", server.api().stateJson());
        } catch (RuntimeException e) {
            Log.warn("推送大屏配置更新失败: " + e.getMessage());
        }
    }

    private void showMessage(String message) {
        JOptionPane.showMessageDialog(this, message, "环境设置", JOptionPane.WARNING_MESSAGE);
    }

    private void openProfileFile() {
        Path file = hub.paths().launchProfileFile();
        if (!Files.isRegularFile(file)) {
            showMessage("尚未生成 launch-profile.json，保存环境设置后会写入默认配置。");
            return;
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(file.toFile());
                return;
            }
            showMessage("当前系统不支持直接打开文件，请手动编辑：\n" + file);
        } catch (Exception e) {
            showMessage("无法打开文件：" + file + "\n" + e.getMessage() + "\n请手动编辑，或检查 .json 文件的默认打开方式。");
        }
    }

    private static String text(JTextField field) {
        return text(field.getText());
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    /** 主题下拉项：id + 显示名（显示名与 id 相同则只显示 id）。 */
    private record ThemeChoice(String id, String name) {
        @Override
        public String toString() {
            return name == null || name.isBlank() || name.equals(id) ? id : id + " — " + name;
        }
    }
}

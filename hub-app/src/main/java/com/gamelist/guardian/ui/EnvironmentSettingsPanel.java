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
import com.gamelist.guardian.i18n.I18n;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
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
import java.awt.Font;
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
 * 环境设置页（统一设置 › 环境设置，三组）：
 * 1) FK 对接：FK 服务器地址、设备名称、心跳间隔、配对 / 解除配对；
 * 2) RetroArch：可执行文件、配置目录、核心目录、额外启动参数与探测结果；
 * 3) 游戏模式：大屏模式行为（全屏、自动进入、主题与显示器下拉选择、可游玩系统）与模拟器启动默认
 *    （launch-profile.json 的 Provider 默认层：默认全屏、启动命令模板）。
 *
 * 保存后写入 hub.properties 与 launch-profile.json，并立即重连 FK、清空核心扫描缓存；
 * 大屏 UI 服务已在运行时还会推送 config / state 事件，让打开着的大屏界面即时生效。
 */
public class EnvironmentSettingsPanel extends JPanel {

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
    private final JButton pairButton = new JButton(I18n.t("env.fk.pair"));
    private final JButton unpairButton = new JButton(I18n.t("env.fk.unpair"));

    // ---- RetroArch ----
    private final JTextField exeField = new JTextField(34);
    private final JTextField configDirField = new JTextField(34);
    private final JTextField coresDirField = new JTextField(34);
    private final JTextField extraArgsField = new JTextField(34);
    private final JTextArea probeArea = new JTextArea(6, 48);
    private final JButton probeButton = new JButton(I18n.t("env.ra.probe"));

    // ---- 游戏模式 ----
    private final JCheckBox bigScreenFullscreenCheck = new JCheckBox(I18n.t("env.gm.fullscreen"));
    private final JCheckBox bigScreenAutoStartCheck = new JCheckBox(I18n.t("env.gm.autoStart"));
    private final JComboBox<ThemeChoice> themeCombo = new JComboBox<>();
    private final JComboBox<String> displayCombo = new JComboBox<>();
    private final JTextField systemsField = new JTextField(34);
    private final JCheckBox providerFullscreenCheck = new JCheckBox(I18n.t("env.gm.provider.fullscreen"));
    private final JTextField argsTemplateField = new JTextField(34);
    private final JLabel profileCoverageLabel = new JLabel("-");
    private final JButton openProfileButton = new JButton(I18n.t("env.gm.provider.openProfile"));

    private final FkAgentLink.Listener fkListener = s -> SwingUtilities.invokeLater(this::refreshFkStatus);

    public EnvironmentSettingsPanel(HubAgent hub, int localFkPort) {
        super(new BorderLayout());
        this.hub = hub;
        this.localFkPort = localFkPort;
        setOpaque(false);
        buildUi();
        bindActions();
        loadValues();
        hub.fkLink().addListener(fkListener);
        refreshFkStatus();
        probeRetroArch();
    }

    public boolean isSaved() {
        return saved;
    }

    /** 面板关闭时移除监听（由统一设置对话框在 dispose 时调用）。 */
    public void close() {
        hub.fkLink().removeListener(fkListener);
    }

    // ------------------------------------------------------------------ UI 构建

    private void buildUi() {
        setBorder(new EmptyBorder(12, 14, 10, 14));
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab(I18n.t("env.tab.fk"), buildFkPanel());
        tabs.addTab(I18n.t("env.tab.retroarch"), buildRetroArchPanel());
        tabs.addTab(I18n.t("env.tab.gamemode"), buildGameModePanel());
        add(tabs, BorderLayout.CENTER);
    }

    private void bindActions() {
        pairButton.addActionListener(e -> onPair());
        unpairButton.addActionListener(e -> onUnpair());
        probeButton.addActionListener(e -> probeRetroArch());
        openProfileButton.addActionListener(e -> openProfileFile());
    }

    private JPanel buildFkPanel() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setOpaque(false);
        form.setBorder(new EmptyBorder(12, 12, 12, 12));
        GridBagConstraints gc = baseConstraints();

        int row = 0;
        addFieldRow(form, gc, row++, I18n.t("env.fk.url"), fkUrlField, I18n.t("env.fk.fillLocal"),
                this::fillLocalFkUrl);
        addFieldRow(form, gc, row++, I18n.t("env.fk.deviceName"), deviceNameField, null, null);

        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        form.add(keyLabel(I18n.t("env.fk.heartbeat")), gc);
        gc.gridx = 1;
        gc.gridy = row;
        gc.gridwidth = 2;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        JPanel heartbeatPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        heartbeatPanel.setOpaque(false);
        heartbeatPanel.add(heartbeatSpinner);
        heartbeatPanel.add(new JLabel(I18n.t("env.fk.heartbeat.unit",
                HubConfig.MIN_HEARTBEAT_SECONDS, HubConfig.MAX_HEARTBEAT_SECONDS)));
        form.add(heartbeatPanel, gc);
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        row++;

        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        form.add(keyLabel(I18n.t("env.fk.status")), gc);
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
        form.add(keyLabel(I18n.t("env.fk.pairCode")), gc);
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
        pairButtons.setOpaque(false);
        pairButtons.add(pairButton);
        pairButtons.add(unpairButton);
        form.add(pairButtons, gc);
        row++;

        gc.gridx = 0;
        gc.gridy = row;
        gc.gridwidth = 3;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(hintLabel(I18n.t("env.fk.hint")), gc);

        JPanel panel = new JPanel(new BorderLayout());
        panel.setOpaque(false);
        panel.add(form, BorderLayout.NORTH);
        return panel;
    }

    private JPanel buildRetroArchPanel() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setOpaque(false);
        form.setBorder(new EmptyBorder(12, 12, 12, 12));
        GridBagConstraints gc = baseConstraints();

        int row = 0;
        addFieldRow(form, gc, row++, I18n.t("env.ra.exe"), exeField, I18n.t("common.browse"), this::browseExe);
        addFieldRow(form, gc, row++, I18n.t("env.ra.configDir"), configDirField, I18n.t("common.browse"),
                browseDir(configDirField));
        addFieldRow(form, gc, row++, I18n.t("env.ra.coresDir"), coresDirField, I18n.t("common.browse"),
                browseDir(coresDirField));
        addFieldRow(form, gc, row++, I18n.t("env.ra.extraArgs"), extraArgsField, null, null);

        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        form.add(keyLabel(I18n.t("env.ra.probeResult")), gc);
        gc.gridx = 1;
        gc.gridy = row;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        probeArea.setEditable(false);
        probeArea.setLineWrap(true);
        probeArea.setWrapStyleWord(true);
        probeArea.setBackground(UiTheme.DRAWER_BG);
        probeArea.setForeground(UiTheme.LOG_TEXT);
        probeArea.setCaretColor(UiTheme.LOG_TEXT);
        probeArea.setFont(UiTheme.font(Font.PLAIN, 12f));
        probeArea.setBorder(new EmptyBorder(6, 8, 6, 8));
        JScrollPane probeScroll = new JScrollPane(probeArea);
        probeScroll.setBorder(BorderFactory.createLineBorder(new Color(0x263140)));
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
        form.add(hintLabel(I18n.t("env.ra.hint")), gc);

        JPanel panel = new JPanel(new BorderLayout());
        panel.setOpaque(false);
        panel.add(form, BorderLayout.NORTH);
        return panel;
    }

    private JPanel buildGameModePanel() {
        JPanel content = new JPanel(new BorderLayout(0, 10));
        content.setOpaque(false);
        content.setBorder(new EmptyBorder(12, 12, 12, 12));

        JPanel bigScreen = new JPanel(new GridBagLayout());
        bigScreen.setOpaque(false);
        bigScreen.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(new Color(0x2a3645)), I18n.t("env.gm.bigscreen.title")));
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
        row = addComponentRow(bigScreen, gc, row, I18n.t("env.gm.theme"), themeCombo);
        row = addComponentRow(bigScreen, gc, row, I18n.t("env.gm.display"), displayCombo);
        row = addFieldRowWithRow(bigScreen, gc, row, I18n.t("env.gm.systems"), systemsField);

        gc.gridx = 0;
        gc.gridy = row;
        gc.gridwidth = 2;
        gc.fill = GridBagConstraints.HORIZONTAL;
        bigScreen.add(hintLabel(I18n.t("env.gm.bigscreen.hint")), gc);
        resetConstraints(gc);

        JPanel provider = new JPanel(new GridBagLayout());
        provider.setOpaque(false);
        provider.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(new Color(0x2a3645)), I18n.t("env.gm.provider.title")));
        GridBagConstraints pc = baseConstraints();
        int prow = 0;
        pc.gridx = 0;
        pc.gridy = prow++;
        pc.gridwidth = 3;
        pc.fill = GridBagConstraints.HORIZONTAL;
        provider.add(providerFullscreenCheck, pc);
        resetConstraints(pc);
        prow = addFieldRowWithRow(provider, pc, prow, I18n.t("env.gm.provider.template"), argsTemplateField);

        pc.gridx = 0;
        pc.gridy = prow;
        pc.weightx = 0;
        pc.gridwidth = 1;
        pc.fill = GridBagConstraints.NONE;
        provider.add(keyLabel(I18n.t("env.gm.provider.coverage")), pc);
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
        provider.add(hintLabel(I18n.t("env.gm.provider.hint")), pc);

        content.add(bigScreen, BorderLayout.NORTH);
        content.add(provider, BorderLayout.CENTER);
        JPanel panel = new JPanel(new BorderLayout());
        panel.setOpaque(false);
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
        label.setForeground(UiTheme.TEXT_SOFT);
        return label;
    }

    private JLabel hintLabel(String text) {
        JLabel hint = new JLabel(text);
        hint.setForeground(UiTheme.TEXT_DIM);
        hint.setFont(UiTheme.font(Font.PLAIN, 12f));
        return hint;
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
        profileCoverageLabel.setText(I18n.t("env.gm.provider.coverageValue",
                profile.getSystems().size(), profile.getPlatforms().size(), profile.getGames().size()));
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
        String autoLabel = I18n.t("env.gm.display.auto");
        try {
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            GraphicsDevice[] devices = env.getScreenDevices();
            GraphicsDevice primary = env.getDefaultScreenDevice();
            displayCombo.addItem(autoLabel);
            for (int i = 0; i < devices.length; i++) {
                GraphicsConfiguration gc = devices[i].getDefaultConfiguration();
                Rectangle bounds = gc != null ? gc.getBounds() : new Rectangle(0, 0, 0, 0);
                String label = I18n.t("env.gm.display.item", i + 1, bounds.width, bounds.height)
                        + (devices[i].equals(primary) ? I18n.t("env.gm.display.primary") : "");
                displayCombo.addItem(label);
            }
            if (current >= 0 && current < devices.length) {
                selected = current + 1;
            }
        } catch (RuntimeException e) {
            displayCombo.addItem(autoLabel);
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
        chooser.setDialogTitle(I18n.t("env.ra.chooseExe"));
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
            chooser.setDialogTitle(I18n.t("env.ra.chooseDir"));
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
            probeArea.setText(I18n.t("env.ra.notFound"));
            return;
        }
        List<CoreInfo> cores = CoreScanner.scan(install.coresDir(), install.infoDir(), hub.catalog());
        long installed = cores.stream().filter(CoreInfo::installed).count();
        List<String> systems = CoreScanner.playableSystems(cores);
        String systemsText = systems.isEmpty() ? I18n.t("env.ra.result.none") : String.join(", ", systems);
        probeArea.setText(I18n.t("env.ra.result", install.executable(), install.configDir(),
                install.coresDir(), installed, cores.size(), systemsText));
        probeArea.setCaretPosition(0);
    }

    private void refreshFkStatus() {
        FkAgentLink.Status status = hub.fkLink().status();
        fkStatusValue.setText(AgentTexts.fkStatusDetail(status));
        FkAgentLink.State state = status == null ? null : status.state();
        if (state == FkAgentLink.State.CONNECTED) {
            fkStatusValue.setForeground(UiTheme.GREEN_BRIGHT);
        } else if (state == FkAgentLink.State.ERROR || state == FkAgentLink.State.UNAUTHORIZED) {
            fkStatusValue.setForeground(UiTheme.RED_LIGHT);
        } else {
            fkStatusValue.setForeground(UiTheme.TEXT_MUTED);
        }
        boolean idle = !pairing && state != FkAgentLink.State.STOPPED;
        pairButton.setEnabled(idle);
        unpairButton.setEnabled(idle && hub.fkLink().hasToken());
    }

    private void onPair() {
        String code = text(pairCodeField);
        if (code.isEmpty()) {
            showMessage(I18n.t("env.fk.msg.needCode"));
            return;
        }
        if (text(fkUrlField).isEmpty()) {
            showMessage(I18n.t("env.fk.msg.needUrl"));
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
                    String msg = deviceId != null ? I18n.t("env.fk.msg.pairedId", deviceId)
                            : I18n.t("env.fk.msg.paired");
                    JOptionPane.showMessageDialog(EnvironmentSettingsPanel.this, msg, I18n.t("env.tab.fk"),
                            JOptionPane.INFORMATION_MESSAGE);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    String message = cause instanceof FkApiException api
                            ? I18n.t("env.fk.msg.rejected", api.code(), api.getMessage())
                            : I18n.t("env.fk.msg.pairFailed", cause.getMessage());
                    Log.warn("FK 配对失败: " + cause.getMessage());
                    JOptionPane.showMessageDialog(EnvironmentSettingsPanel.this, message, I18n.t("env.tab.fk"),
                            JOptionPane.WARNING_MESSAGE);
                } finally {
                    pairing = false;
                    refreshFkStatus();
                }
            }
        }.execute();
    }

    private void onUnpair() {
        int confirm = JOptionPane.showConfirmDialog(this, I18n.t("env.fk.unpair.confirm"),
                I18n.t("env.fk.unpair.title"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }
        try {
            hub.fkLink().unpair();
            Log.info("已解除 FK 配对");
            refreshFkStatus();
        } catch (RuntimeException e) {
            showMessage(I18n.t("env.fk.msg.unpairFailed", e.getMessage()));
        }
    }

    private void applyFkFields() {
        HubConfig config = hub.config();
        config.setFkUrl(text(fkUrlField));
        config.setFkDeviceName(text(deviceNameField));
        config.setFkHeartbeatSeconds((Integer) heartbeatSpinner.getValue());
    }

    /**
     * 校验并保存环境设置（hub.properties 与 launch-profile.json）。
     *
     * @return 保存成功返回 true；失败时已弹出提示并返回 false
     */
    public boolean save() {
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
            JOptionPane.showMessageDialog(this, I18n.t("env.save.failed", e.getMessage()),
                    I18n.t("env.title"), JOptionPane.ERROR_MESSAGE);
            return false;
        }
        saved = true;
        notifyUiServer();
        Log.info("环境设置已保存：fkUrl=" + config.getFkUrl() + "，retroarch=" + config.getRetroArchPath()
                + "，fullscreen=" + config.isBigScreenFullscreen() + "，autoStart=" + config.isBigScreenAutoStart()
                + "，theme=" + config.getBigScreenTheme() + "，display=" + config.getBigScreenDisplay());
        return true;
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
        JOptionPane.showMessageDialog(this, message, I18n.t("env.title"), JOptionPane.WARNING_MESSAGE);
    }

    private void openProfileFile() {
        Path file = hub.paths().launchProfileFile();
        if (!Files.isRegularFile(file)) {
            showMessage(I18n.t("env.profile.missing"));
            return;
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(file.toFile());
                return;
            }
            showMessage(I18n.t("env.profile.noDesktop", file));
        } catch (Exception e) {
            showMessage(I18n.t("env.profile.openFailed", file, e.getMessage()));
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

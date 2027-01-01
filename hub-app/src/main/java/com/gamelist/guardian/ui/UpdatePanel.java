package com.gamelist.guardian.ui;

import com.formdev.flatlaf.FlatClientProperties;
import com.gamelist.guardian.GuardianApp;
import com.gamelist.guardian.Log;
import com.gamelist.guardian.core.FkState;
import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.core.ProcessManager;
import com.gamelist.guardian.i18n.I18n;
import com.gamelist.guardian.update.FkInstaller;
import com.gamelist.guardian.update.HubInstaller;
import com.gamelist.guardian.update.ReleaseInfo;
import com.gamelist.guardian.update.UpdateService;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Insets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 检查更新页（统一设置 › 检查更新）：
 * - 展示 fkl-hub 与 FK 内核的当前版本 / 最新版本，并提示本地 FK 组件是否完整；
 * - 「更新 FK 内核」：下载 JAR 安装包，停止 FK → 备份并替换 → 重启探活，失败自动回滚（未安装时直接安装）；
 * - 「更新 fkl-hub」：下载平台安装包，生成替换脚本并在退出后自动替换程序文件、补齐缺失的 fk/ 本地组件、重启自身；
 * - 「补齐本地组件」：下载当前 fkl-hub 安装包，只补缺合并缺失的 FK 主程序与本地规则/主题，不覆盖已有文件。
 *
 * 面板惰性激活：只有切换到本页签时才真正触发检查（或应用预加载结果），避免每次打开设置都访问网络。
 */
public class UpdatePanel extends JPanel {

    private static final Color LINE_BORDER = new Color(0x263140);

    private final UpdateService service;
    private final ProcessManager manager;
    private final GuardianConfig config;
    private final Path home;
    private final Runnable onFkUpdated;
    private final UpdateService.CheckResult preloaded;

    private final JLabel hubLine = new JLabel();
    private final JLabel fkLine = new JLabel();
    private final JTextArea notesArea = new JTextArea(10, 64);
    private final JButton recheckButton = new JButton(I18n.t("update.recheck"));
    private final JButton repairFkButton = new JButton(I18n.t("update.repair"));
    private final JButton installHubButton = new JButton(I18n.t("update.installHub"));
    private final JButton installFkButton = new JButton(I18n.t("update.installFk"));
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final JLabel statusLabel = new JLabel(" ");
    private final JPasswordField tokenField = new JPasswordField();
    private final JCheckBox tokenShowCheck = new JCheckBox(I18n.t("update.token.show"));

    private UpdateService.CheckResult result;
    private UpdateService.LocalFkState localFk;
    private volatile boolean busy = false;
    private volatile boolean activated = false;
    private volatile boolean pendingUpdate = false;
    private Consumer<Boolean> busyListener;

    public UpdatePanel(UpdateService service, ProcessManager manager, GuardianConfig config, Path home,
                       Runnable onFkUpdated, UpdateService.CheckResult preloaded) {
        super(new BorderLayout(0, 12));
        this.service = service;
        this.manager = manager;
        this.config = config;
        this.home = home;
        this.onFkUpdated = onFkUpdated;
        this.preloaded = preloaded;

        buildUi();
        bindActions();
        installHubButton.setEnabled(false);
        installFkButton.setEnabled(false);
        repairFkButton.setEnabled(false);
        recheckButton.setEnabled(false);
    }

    // ------------------------------------------------------------------ 对外状态

    /** 页签首次显示时调用：应用预加载结果或发起一次更新检查。 */
    public void activate() {
        if (activated) {
            return;
        }
        activated = true;
        recheckButton.setEnabled(true);
        if (preloaded != null) {
            applyResult(preloaded);
        } else {
            startCheck();
        }
    }

    public boolean isActivated() {
        return activated;
    }

    /** 关闭设置对话框后仍有可安装的更新（主窗口据此显示「发现新版本」）。 */
    public boolean hasPendingUpdate() {
        return pendingUpdate;
    }

    public boolean isBusy() {
        return busy;
    }

    /** 安装/检查进行中时通知外部（用于禁用保存与取消按钮）。 */
    public void setBusyListener(Consumer<Boolean> listener) {
        this.busyListener = listener;
    }

    /** 保存本页配置（GitHub Token，可选）；写入 guardian.properties 失败时弹窗提示并返回 false。 */
    public boolean save() {
        return applyToken(true);
    }

    // ------------------------------------------------------------------ 界面

    private void buildUi() {
        setOpaque(false);
        setBorder(new EmptyBorder(14, 16, 12, 16));

        JPanel header = new JPanel();
        header.setOpaque(false);
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));

        JLabel title = new JLabel(I18n.t("update.header"));
        title.setFont(UiTheme.font(Font.BOLD, 16f));
        title.setForeground(UiTheme.TEXT_STRONG);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel source = new JLabel(I18n.t("update.source", service.hubRepo(), service.fkRepo()));
        source.setForeground(UiTheme.TEXT_DIM);
        source.setFont(UiTheme.font(Font.PLAIN, 12f));
        source.setAlignmentX(Component.LEFT_ALIGNMENT);

        hubLine.setText(I18n.t("update.checking.line", "fkl-hub"));
        hubLine.setFont(UiTheme.font(Font.BOLD, 13f));
        hubLine.setForeground(UiTheme.TEXT_STRONG);
        hubLine.setAlignmentX(Component.LEFT_ALIGNMENT);

        fkLine.setText(I18n.t("update.checking.line", I18n.t("update.display.fk")));
        fkLine.setFont(UiTheme.font(Font.BOLD, 13f));
        fkLine.setForeground(UiTheme.TEXT_STRONG);
        fkLine.setAlignmentX(Component.LEFT_ALIGNMENT);

        header.add(title);
        header.add(Box.createVerticalStrut(4));
        header.add(source);
        header.add(Box.createVerticalStrut(10));
        header.add(hubLine);
        header.add(Box.createVerticalStrut(4));
        header.add(fkLine);
        header.add(Box.createVerticalStrut(10));
        header.add(buildTokenRow());
        header.add(Box.createVerticalStrut(4));

        JLabel tokenHint = new JLabel(I18n.t("update.token.hint"));
        tokenHint.setFont(UiTheme.font(Font.PLAIN, 11.5f));
        tokenHint.setForeground(UiTheme.TEXT_DIM);
        tokenHint.setAlignmentX(Component.LEFT_ALIGNMENT);
        header.add(tokenHint);

        JPanel notesPanel = new JPanel(new BorderLayout(0, 6));
        notesPanel.setOpaque(false);
        JLabel notesTitle = new JLabel(I18n.t("update.notes"));
        notesTitle.setForeground(UiTheme.TEXT_SOFT);
        notesTitle.setFont(UiTheme.font(Font.BOLD, 13f));

        notesArea.setText(I18n.t("update.notes.checking"));
        notesArea.setEditable(false);
        notesArea.setLineWrap(true);
        notesArea.setWrapStyleWord(true);
        notesArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        notesArea.setForeground(UiTheme.LOG_TEXT);
        notesArea.setCaretColor(UiTheme.LOG_TEXT);
        notesArea.setBackground(UiTheme.DRAWER_BG);
        notesArea.setBorder(null);
        notesArea.setMargin(new Insets(8, 10, 8, 10));
        JScrollPane scroll = new JScrollPane(notesArea);
        scroll.setPreferredSize(new Dimension(620, 220));
        scroll.setBorder(BorderFactory.createLineBorder(LINE_BORDER, 1));
        scroll.getViewport().setBackground(UiTheme.DRAWER_BG);
        notesPanel.add(notesTitle, BorderLayout.NORTH);
        notesPanel.add(scroll, BorderLayout.CENTER);

        JPanel progressRow = new JPanel(new BorderLayout(0, 4));
        progressRow.setOpaque(false);
        progressBar.setStringPainted(true);
        statusLabel.setForeground(UiTheme.TEXT_MUTED);
        statusLabel.setFont(UiTheme.font(Font.PLAIN, 12f));
        progressRow.add(progressBar, BorderLayout.CENTER);
        progressRow.add(statusLabel, BorderLayout.SOUTH);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(recheckButton);
        buttons.add(repairFkButton);
        buttons.add(installFkButton);
        buttons.add(installHubButton);

        JPanel footer = new JPanel(new BorderLayout(0, 10));
        footer.setOpaque(false);
        footer.add(progressRow, BorderLayout.CENTER);
        footer.add(buttons, BorderLayout.SOUTH);

        add(header, BorderLayout.NORTH);
        add(notesPanel, BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);
    }

    /** 可选 GitHub Token 输入行：留空为匿名 API 访问，填写后限额 5000 次/小时。 */
    private JPanel buildTokenRow() {
        JLabel label = new JLabel(I18n.t("update.token.label"));
        label.setFont(UiTheme.font(Font.PLAIN, 12f));
        label.setForeground(UiTheme.TEXT_SOFT);
        label.setAlignmentY(Component.CENTER_ALIGNMENT);

        tokenField.setText(config.getGithubToken());
        tokenField.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        tokenField.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, I18n.t("update.token.placeholder"));
        tokenField.setToolTipText(I18n.t("update.token.hint"));
        tokenField.setPreferredSize(new Dimension(320, 30));
        tokenField.setMinimumSize(new Dimension(200, 30));
        tokenField.setMaximumSize(new Dimension(320, 30));
        tokenField.setAlignmentY(Component.CENTER_ALIGNMENT);

        tokenShowCheck.setOpaque(false);
        tokenShowCheck.setFont(UiTheme.font(Font.PLAIN, 12f));
        tokenShowCheck.setForeground(UiTheme.TEXT_SOFT);
        tokenShowCheck.setFocusPainted(false);
        tokenShowCheck.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
        tokenShowCheck.setAlignmentY(Component.CENTER_ALIGNMENT);
        char hiddenEcho = tokenField.getEchoChar();
        tokenShowCheck.addActionListener(e ->
                tokenField.setEchoChar(tokenShowCheck.isSelected() ? (char) 0 : hiddenEcho));

        JPanel row = new JPanel() {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        row.setLayout(new BoxLayout(row, BoxLayout.X_AXIS));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.add(label);
        row.add(Box.createHorizontalStrut(8));
        row.add(tokenField);
        row.add(Box.createHorizontalStrut(8));
        row.add(tokenShowCheck);
        return row;
    }

    /** 把输入框里的 Token 应用到配置并落盘；未变化时不写文件，showError=false 时失败只记日志。 */
    private boolean applyToken(boolean showError) {
        char[] chars = tokenField.getPassword();
        String raw = new String(chars).trim();
        Arrays.fill(chars, '\0');
        String before = config.getGithubToken();
        config.setGithubToken(raw);
        if (before.equals(config.getGithubToken())) {
            return true;
        }
        try {
            config.save(home.resolve("guardian.properties"));
            return true;
        } catch (IOException e) {
            Log.warn("保存 GitHub Token 失败: " + e.getMessage());
            if (showError) {
                JOptionPane.showMessageDialog(this, I18n.t("update.token.saveFailed", e.getMessage()),
                        I18n.t("settings.tab.update"), JOptionPane.ERROR_MESSAGE);
            }
            return false;
        }
    }

    private void bindActions() {
        recheckButton.addActionListener(e -> startCheck());
        repairFkButton.addActionListener(e -> repairLocalComponents());
        installHubButton.addActionListener(e -> installHub());
        installFkButton.addActionListener(e -> installFk());
    }

    // ------------------------------------------------------------------ 检查

    private void startCheck() {
        if (busy) {
            return;
        }
        // 输入框里填/改了 Token 时先应用，点「重新检查」立即生效（无需先点保存）
        applyToken(false);
        setBusy(true);
        progressBar.setIndeterminate(true);
        statusLabel.setText(I18n.t("update.status.checking"));
        hubLine.setText(I18n.t("update.checking.line", "fkl-hub"));
        hubLine.setForeground(UiTheme.TEXT_STRONG);
        fkLine.setText(I18n.t("update.checking.line", I18n.t("update.display.fk")));
        fkLine.setForeground(UiTheme.TEXT_STRONG);
        notesArea.setText(I18n.t("update.notes.checking"));
        installHubButton.setEnabled(false);
        installFkButton.setEnabled(false);
        repairFkButton.setEnabled(false);
        Thread t = new Thread(() -> {
            UpdateService.CheckResult r = service.checkAll();
            SwingUtilities.invokeLater(() -> {
                setBusy(false);
                progressBar.setIndeterminate(false);
                progressBar.setValue(0);
                applyResult(r);
                setStatus(I18n.t("update.status.done"));
            });
        }, "update-check");
        t.setDaemon(true);
        t.start();
    }

    private void applyResult(UpdateService.CheckResult r) {
        this.result = r;
        this.localFk = service.localFkState();
        hubLine.setText(formatLine(r.hub()));
        hubLine.setForeground(statusColor(r.hub()));
        fkLine.setText(formatLine(r.fk()));
        fkLine.setForeground(statusColor(r.fk()));
        notesArea.setText(buildNotes(r, localFk));
        notesArea.setCaretPosition(0);
        pendingUpdate = r.hasInstallableUpdate();
        installHubButton.setToolTipText(r.hub().hasUpdate() && !HubInstaller.isSupported()
                ? I18n.t("update.dev.hubTooltip") : null);
        repairFkButton.setToolTipText(localFk.needsRepair() && !HubInstaller.isSupported()
                ? I18n.t("update.dev.repairTooltip") : null);
        refreshInstallButtons();
        if (pendingUpdate) {
            setStatus(I18n.t("update.status.installable"));
        } else if (canRepairLocal(r, localFk)) {
            setStatus(I18n.t("update.status.repairHint"));
        } else if (localFk.needsRepair()) {
            setStatus(I18n.t("update.status.noUpdateWithDesc", localFk.description()));
        } else {
            setStatus(I18n.t("update.status.noUpdate"));
        }
    }

    private void setBusy(boolean b) {
        busy = b;
        recheckButton.setEnabled(!b);
        refreshInstallButtons();
        Consumer<Boolean> listener = busyListener;
        if (listener != null) {
            listener.accept(b);
        }
    }

    private void refreshInstallButtons() {
        boolean hubOk = !busy && result != null && result.hub().hasUpdate() && HubInstaller.isSupported();
        boolean fkOk = !busy && result != null && result.fk().hasUpdate();
        boolean repairOk = !busy && canRepairLocal(result, localFk);
        installHubButton.setEnabled(hubOk);
        installFkButton.setEnabled(fkOk);
        repairFkButton.setEnabled(repairOk);
    }

    /** 是否可用当前 fkl-hub 安装包补齐本地缺失组件（需打包模式、本地不完整且已选到安装包资产） */
    private static boolean canRepairLocal(UpdateService.CheckResult r, UpdateService.LocalFkState local) {
        return HubInstaller.isSupported()
                && local != null && local.needsRepair()
                && r != null && r.hub() != null && r.hub().asset() != null;
    }

    private void setStatus(String text) {
        statusLabel.setText(text == null ? " " : text);
    }

    private static Color statusColor(UpdateService.ComponentUpdate u) {
        return switch (u.status()) {
            case UPDATE_AVAILABLE -> UiTheme.BLUE_LIGHT;
            case UP_TO_DATE -> UiTheme.GREEN_BRIGHT;
            case ERROR -> UiTheme.RED_LIGHT;
            case NO_RELEASE -> UiTheme.TEXT_MUTED;
        };
    }

    private static String formatLine(UpdateService.ComponentUpdate u) {
        return I18n.t("update.line", u.displayName(), formatStatus(u));
    }

    private static String formatStatus(UpdateService.ComponentUpdate u) {
        return switch (u.status()) {
            case UPDATE_AVAILABLE -> u.currentVersion().isEmpty()
                    ? I18n.t("update.state.availableNotInstalled", u.latestVersion())
                    : I18n.t("update.state.available", u.currentVersion(), u.latestVersion());
            case UP_TO_DATE -> I18n.t("update.state.latest", u.currentVersion());
            case NO_RELEASE -> I18n.t("update.state.noRelease");
            case ERROR -> u.message() == null || u.message().isBlank()
                    ? I18n.t("update.state.failed") : u.message();
        };
    }

    private static String buildNotes(UpdateService.CheckResult r, UpdateService.LocalFkState local) {
        StringBuilder sb = new StringBuilder();
        appendNotes(sb, r.hub());
        appendNotes(sb, r.fk());
        if (local != null) {
            StringBuilder block = new StringBuilder(I18n.t("update.notes.local", local.description()));
            if (local.needsRepair()) {
                if (r.hub().hasUpdate() && HubInstaller.isSupported()) {
                    block.append("\n").append(I18n.t("update.notes.local.update"));
                } else if (HubInstaller.isSupported() && r.hub() != null && r.hub().asset() != null) {
                    block.append("\n").append(I18n.t("update.notes.local.repair"));
                } else if (!HubInstaller.isSupported()) {
                    block.append("\n").append(I18n.t("update.notes.local.dev"));
                }
            }
            appendBlock(sb, block.toString());
        }
        if (sb.length() == 0) {
            sb.append(I18n.t("update.status.noUpdate"));
        }
        return sb.toString().trim();
    }

    private static void appendNotes(StringBuilder sb, UpdateService.ComponentUpdate u) {
        if (!u.isNewerAvailable()) {
            if (u.status() == UpdateService.Status.ERROR && u.message() != null && !u.message().isBlank()) {
                appendBlock(sb, I18n.t("update.notes.block", u.displayName(), u.message()));
            }
            return;
        }
        StringBuilder block = new StringBuilder();
        block.append(I18n.t("update.notes.block", u.displayName(), u.latestVersion()));
        ReleaseInfo rel = u.release();
        if (rel != null) {
            if (rel.name() != null && !rel.name().isBlank() && !rel.name().equals(rel.tagName())) {
                block.append("（").append(rel.name()).append("）");
            }
            block.append("\n");
            if (rel.publishedAt() != null && !rel.publishedAt().isBlank()) {
                block.append(I18n.t("update.notes.published", rel.publishedAt())).append("\n");
            }
            if (rel.body() != null && !rel.body().isBlank()) {
                block.append(rel.body().trim()).append("\n");
            }
            if (u.asset() != null) {
                block.append(u.asset().size() > 0
                        ? I18n.t("update.notes.assetWithSize", u.asset().name(), formatSize(u.asset().size()))
                        : I18n.t("update.notes.asset", u.asset().name()));
                block.append("\n");
            }
            if (rel.htmlUrl() != null && !rel.htmlUrl().isBlank()) {
                block.append(I18n.t("update.notes.page", rel.htmlUrl()));
            }
        }
        appendBlock(sb, block.toString());
    }

    private static void appendBlock(StringBuilder sb, String block) {
        if (sb.length() > 0) {
            sb.append("\n\n");
        }
        sb.append(block);
    }

    // ------------------------------------------------------------------ 安装 FK 内核

    private void installFk() {
        if (busy || result == null) {
            return;
        }
        UpdateService.ComponentUpdate fk = result.fk();
        if (!fk.hasUpdate()) {
            return;
        }
        Path backupDir = home.resolve("backups").resolve("fk");
        String assetName = fk.asset().name();
        String confirmMsg = fk.currentVersion().isEmpty()
                ? I18n.t("update.fk.confirm.install", fk.latestVersion(), assetName, backupDir)
                : I18n.t("update.fk.confirm.update", fk.latestVersion(), fk.currentVersion(), assetName, backupDir);
        int confirm = JOptionPane.showConfirmDialog(this, confirmMsg, I18n.t("update.fk.title"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }

        setBusy(true);
        progressBar.setIndeterminate(true);
        progressBar.setValue(0);
        setStatus(I18n.t("update.status.preparing"));
        Thread t = new Thread(() -> {
            FkInstaller.Result installResult;
            try {
                Path dir = home.resolve("update").resolve("downloads");
                Files.createDirectories(dir);
                Path target = dir.resolve(assetName);
                setStatus(I18n.t("update.status.downloading", assetName));
                service.downloadAsset(fk.asset(), target,
                        (done, total) -> updateProgress(assetName, done, total));
                installResult = FkInstaller.install(manager, config, home, target,
                        msg -> SwingUtilities.invokeLater(() -> setStatus(msg)));
            } catch (Exception e) {
                Log.error("更新 FK 内核失败", e);
                String err = e.getMessage();
                SwingUtilities.invokeLater(() -> {
                    setBusy(false);
                    setStatus(I18n.t("update.status.failed"));
                    JOptionPane.showMessageDialog(this, I18n.t("update.fk.failed", err),
                            I18n.t("update.fk.title"), JOptionPane.ERROR_MESSAGE);
                });
                return;
            }
            FkInstaller.Result finalResult = installResult;
            SwingUtilities.invokeLater(() -> finishFk(fk, finalResult));
        }, "fk-update-install");
        t.setDaemon(true);
        t.start();
    }

    private void finishFk(UpdateService.ComponentUpdate fk, FkInstaller.Result r) {
        setBusy(false);
        progressBar.setIndeterminate(false);
        if (r.success()) {
            progressBar.setValue(100);
            UpdateService.ComponentUpdate updated = new UpdateService.ComponentUpdate(
                    fk.component(), fk.displayName(), fk.latestVersion(), fk.latestVersion(),
                    UpdateService.Status.UP_TO_DATE, I18n.t("update.summary.latest"), fk.release(), null);
            result = new UpdateService.CheckResult(result.hub(), updated);
        }
        applyResult(result);
        setStatus(I18n.t(r.success() ? "update.fk.done" : "update.fk.incomplete"));
        JOptionPane.showMessageDialog(this, r.message(), I18n.t("update.fk.title"),
                r.success() ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.WARNING_MESSAGE);
        if (r.success() && onFkUpdated != null) {
            onFkUpdated.run();
        }
    }

    // ------------------------------------------------------------------ 更新 fkl-hub 自身

    private void installHub() {
        if (busy || result == null) {
            return;
        }
        UpdateService.ComponentUpdate hub = result.hub();
        if (!hub.hasUpdate()) {
            return;
        }
        if (!HubInstaller.isSupported()) {
            JOptionPane.showMessageDialog(this, I18n.t("update.hub.devUnsupported"),
                    I18n.t("update.hub.title"), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String assetName = hub.asset().name();
        String confirmMsg = I18n.t("update.hub.confirm", hub.latestVersion(), hub.currentVersion(), assetName);
        int confirm = JOptionPane.showConfirmDialog(this, confirmMsg, I18n.t("update.hub.title"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }

        setBusy(true);
        progressBar.setIndeterminate(true);
        progressBar.setValue(0);
        setStatus(I18n.t("update.status.preparing"));
        Thread t = new Thread(() -> {
            boolean fkStopped = false;
            try {
                Path dir = home.resolve("update").resolve("downloads");
                Files.createDirectories(dir);
                Path target = dir.resolve(assetName);
                setStatus(I18n.t("update.status.downloading", assetName));
                service.downloadAsset(hub.asset(), target,
                        (done, total) -> updateProgress(assetName, done, total));
                SwingUtilities.invokeLater(() -> setStatus(I18n.t("update.hub.preparing")));
                HubInstaller.Prepared prepared = HubInstaller.prepare(target, home,
                        msg -> SwingUtilities.invokeLater(() -> setStatus(msg)));
                FkState state = manager.status().state;
                if (state == FkState.STARTING || state == FkState.STOPPING) {
                    throw new IOException(I18n.t("update.hub.fkBusy"));
                }
                SwingUtilities.invokeLater(() -> setStatus(I18n.t("update.hub.stoppingFk")));
                fkStopped = manager.stopForUpgrade();
                if (fkStopped) {
                    HubInstaller.markRestartFk(home);
                }
                Path script = HubInstaller.writeApplyScript(prepared, ProcessHandle.current().pid(),
                        GuardianApp.launchArgsList());
                Log.info("fkl-hub 自更新：已生成替换脚本 " + script + "，即将退出当前进程");
                HubInstaller.launchScript(script, prepared.updateDir());
                Thread.sleep(600);
                SwingUtilities.invokeLater(() -> System.exit(0));
            } catch (Exception e) {
                Log.error("更新 fkl-hub 失败", e);
                if (fkStopped) {
                    HubInstaller.consumeRestartFkFlag(home);
                    manager.requestStart();
                }
                String err = e.getMessage();
                SwingUtilities.invokeLater(() -> {
                    setBusy(false);
                    setStatus(I18n.t("update.status.failed"));
                    JOptionPane.showMessageDialog(this, I18n.t("update.hub.failed", err),
                            I18n.t("update.hub.title"), JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "hub-update-install");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ 补齐本地组件

    private void repairLocalComponents() {
        if (busy || result == null || !canRepairLocal(result, localFk)) {
            return;
        }
        UpdateService.ComponentUpdate hub = result.hub();
        UpdateService.LocalFkState local = localFk;
        String assetName = hub.asset().name();
        String confirmMsg = I18n.t("update.repair.confirm", assetName, local.description(), local.fkDir());
        int confirm = JOptionPane.showConfirmDialog(this, confirmMsg, I18n.t("update.repair.title"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }

        setBusy(true);
        progressBar.setIndeterminate(true);
        progressBar.setValue(0);
        setStatus(I18n.t("update.status.preparing"));
        Thread t = new Thread(() -> {
            HubInstaller.RepairResult repairResult;
            try {
                Path dir = home.resolve("update").resolve("downloads");
                Files.createDirectories(dir);
                Path target = dir.resolve(assetName);
                setStatus(I18n.t("update.status.downloading", assetName));
                service.downloadAsset(hub.asset(), target,
                        (done, total) -> updateProgress(assetName, done, total));
                repairResult = HubInstaller.repairFkComponents(target, home, local.fkDir(),
                        msg -> SwingUtilities.invokeLater(() -> setStatus(msg)));
            } catch (Exception e) {
                Log.error("补齐本地组件失败", e);
                String err = e.getMessage();
                SwingUtilities.invokeLater(() -> {
                    setBusy(false);
                    setStatus(I18n.t("update.repair.failed"));
                    JOptionPane.showMessageDialog(this, I18n.t("update.repair.error", err),
                            I18n.t("update.repair.title"), JOptionPane.ERROR_MESSAGE);
                });
                return;
            }
            HubInstaller.RepairResult finalResult = repairResult;
            SwingUtilities.invokeLater(() -> finishRepair(finalResult));
        }, "fk-repair-components");
        t.setDaemon(true);
        t.start();
    }

    private void finishRepair(HubInstaller.RepairResult r) {
        setBusy(false);
        progressBar.setIndeterminate(false);
        UpdateService.CheckResult current = result;
        if (r.success() && current != null) {
            progressBar.setValue(100);
            Path fkDir = r.fkDir() != null ? r.fkDir() : localFk != null ? localFk.fkDir() : null;
            try {
                // 配置中失效的 fk.dir / fkJar 顺手修正并保存
                if (FkInstaller.repairStaleConfig(config, home, fkDir)) {
                    config.save(home.resolve("guardian.properties"));
                }
            } catch (IOException e) {
                Log.warn("保存 guardian.properties 失败: " + e.getMessage());
            }
            applyResult(current);
            setStatus(I18n.t("update.repair.done"));
            JOptionPane.showMessageDialog(this, r.message(), I18n.t("update.repair.title"),
                    JOptionPane.INFORMATION_MESSAGE);
            if (onFkUpdated != null) {
                onFkUpdated.run();
            }
            return;
        }
        if (current != null) {
            applyResult(current);
        } else {
            refreshInstallButtons();
        }
        setStatus(I18n.t("update.repair.incomplete"));
        JOptionPane.showMessageDialog(this, r.message(), I18n.t("update.repair.title"),
                JOptionPane.WARNING_MESSAGE);
    }

    // ------------------------------------------------------------------ 进度与格式化

    private void updateProgress(String assetName, long done, long total) {
        SwingUtilities.invokeLater(() -> {
            if (total > 0) {
                int pct = (int) Math.min(100L, done * 100L / total);
                progressBar.setIndeterminate(false);
                progressBar.setValue(pct);
                setStatus(I18n.t("update.status.downloadingPct", assetName, pct,
                        formatSize(done), formatSize(total)));
            } else {
                progressBar.setIndeterminate(true);
                setStatus(I18n.t("update.status.downloadingBytes", assetName, formatSize(done)));
            }
        });
    }

    private static String formatSize(long bytes) {
        if (bytes < 0) {
            return "?";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.ROOT, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.ROOT, "%.1f MB", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }
}

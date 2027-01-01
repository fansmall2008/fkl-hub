package com.gamelist.guardian.ui;

import com.gamelist.guardian.GuardianApp;
import com.gamelist.guardian.Log;
import com.gamelist.guardian.core.FkState;
import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.core.ProcessManager;
import com.gamelist.guardian.update.FkInstaller;
import com.gamelist.guardian.update.HubInstaller;
import com.gamelist.guardian.update.ReleaseInfo;
import com.gamelist.guardian.update.UpdateService;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 检查更新对话框：
 * - 展示 fkl-hub 与 FK 内核的当前版本 / 最新版本，并提示本地 FK 组件是否完整；
 * - 「更新 FK 内核」：下载 JAR 安装包，停止 FK → 备份并替换 → 重启探活，失败自动回滚（未安装时直接安装）；
 * - 「更新 fkl-hub」：下载平台安装包，生成替换脚本并在退出后自动替换程序文件、补齐缺失的 fk/ 本地组件、重启自身；
 * - 「补齐本地组件」：下载当前 fkl-hub 安装包，只补缺合并缺失的 FK 主程序与本地规则/主题，不覆盖已有文件。
 */
public class UpdateDialog extends JDialog {

    private static final Color COLOR_UPDATE = new Color(0x2563EB);
    private static final Color COLOR_OK = new Color(0x16A34A);
    private static final Color COLOR_ERROR = new Color(0xDC2626);
    private static final Color COLOR_MUTED = new Color(0x6B7280);
    private static final Color COLOR_TEXT = new Color(0x111827);

    private final UpdateService service;
    private final ProcessManager manager;
    private final GuardianConfig config;
    private final Path home;
    private final Runnable onFkUpdated;

    private final JLabel hubLine = new JLabel("fkl-hub：正在检查…");
    private final JLabel fkLine = new JLabel("FK 内核：正在检查…");
    private final JTextArea notesArea = new JTextArea(10, 64);
    private final JButton recheckButton = new JButton("重新检查");
    private final JButton repairFkButton = new JButton("补齐本地组件");
    private final JButton installHubButton = new JButton("更新 fkl-hub");
    private final JButton installFkButton = new JButton("更新 FK 内核");
    private final JButton closeButton = new JButton("关闭");
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final JLabel statusLabel = new JLabel(" ");

    private UpdateService.CheckResult result;
    private UpdateService.LocalFkState localFk;
    private volatile boolean busy = false;
    private volatile boolean pendingUpdate = false;

    public UpdateDialog(Frame owner, UpdateService service, ProcessManager manager, GuardianConfig config,
                        Path home, UpdateService.CheckResult preloaded, Runnable onFkUpdated) {
        super(owner, "检查更新", true);
        this.service = service;
        this.manager = manager;
        this.config = config;
        this.home = home;
        this.onFkUpdated = onFkUpdated;

        buildUi();
        bindActions();
        installHubButton.setEnabled(false);
        installFkButton.setEnabled(false);
        repairFkButton.setEnabled(false);
        recheckButton.setEnabled(false);
        closeButton.setEnabled(false);
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (!busy) {
                    dispose();
                }
            }
        });
        pack();
        setResizable(false);
        setLocationRelativeTo(owner);
        getRootPane().setDefaultButton(closeButton);

        if (preloaded != null) {
            applyResult(preloaded);
        } else {
            startCheck();
        }
    }

    /** 对话框关闭后仍有可安装的更新（主窗口据此显示“发现新版本”） */
    public boolean hasPendingUpdate() {
        return pendingUpdate;
    }

    // ------------------------------------------------------------------ 界面

    private void buildUi() {
        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBorder(new EmptyBorder(16, 16, 12, 16));

        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("检查 fkl-hub 与 FK 内核更新");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        title.setForeground(COLOR_TEXT);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel source = new JLabel("更新源：GitHub Releases（" + service.hubRepo() + " / " + service.fkRepo() + "）");
        source.setForeground(COLOR_MUTED);
        source.setFont(source.getFont().deriveFont(12f));
        source.setAlignmentX(Component.LEFT_ALIGNMENT);
        hubLine.setFont(hubLine.getFont().deriveFont(Font.BOLD, 13f));
        hubLine.setAlignmentX(Component.LEFT_ALIGNMENT);
        fkLine.setFont(fkLine.getFont().deriveFont(Font.BOLD, 13f));
        fkLine.setAlignmentX(Component.LEFT_ALIGNMENT);
        header.add(title);
        header.add(Box.createVerticalStrut(4));
        header.add(source);
        header.add(Box.createVerticalStrut(10));
        header.add(hubLine);
        header.add(Box.createVerticalStrut(4));
        header.add(fkLine);

        JPanel notesPanel = new JPanel(new BorderLayout(0, 6));
        JLabel notesTitle = new JLabel("更新说明");
        notesTitle.setForeground(new Color(0x374151));
        notesArea.setEditable(false);
        notesArea.setLineWrap(true);
        notesArea.setWrapStyleWord(true);
        notesArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        notesArea.setForeground(COLOR_TEXT);
        notesArea.setBackground(new Color(0xF9FAFB));
        notesArea.setMargin(new Insets(8, 10, 8, 10));
        JScrollPane scroll = new JScrollPane(notesArea);
        scroll.setPreferredSize(new Dimension(620, 220));
        scroll.setBorder(new LineBorder(new Color(0xE5E7EB), 1));
        notesPanel.add(notesTitle, BorderLayout.NORTH);
        notesPanel.add(scroll, BorderLayout.CENTER);

        JPanel progressRow = new JPanel(new BorderLayout(0, 4));
        progressBar.setStringPainted(true);
        statusLabel.setForeground(COLOR_MUTED);
        progressRow.add(progressBar, BorderLayout.CENTER);
        progressRow.add(statusLabel, BorderLayout.SOUTH);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.add(recheckButton);
        buttons.add(repairFkButton);
        buttons.add(installFkButton);
        buttons.add(installHubButton);
        buttons.add(closeButton);

        JPanel footer = new JPanel(new BorderLayout(0, 10));
        footer.add(progressRow, BorderLayout.CENTER);
        footer.add(buttons, BorderLayout.SOUTH);

        root.add(header, BorderLayout.NORTH);
        root.add(notesPanel, BorderLayout.CENTER);
        root.add(footer, BorderLayout.SOUTH);
        setContentPane(root);
    }

    private void bindActions() {
        recheckButton.addActionListener(e -> startCheck());
        repairFkButton.addActionListener(e -> repairLocalComponents());
        installHubButton.addActionListener(e -> installHub());
        installFkButton.addActionListener(e -> installFk());
        closeButton.addActionListener(e -> {
            if (!busy) {
                dispose();
            }
        });
    }

    // ------------------------------------------------------------------ 检查

    private void startCheck() {
        if (busy) {
            return;
        }
        setBusy(true);
        progressBar.setIndeterminate(true);
        statusLabel.setText("正在检查更新…");
        hubLine.setText("fkl-hub：正在检查…");
        hubLine.setForeground(COLOR_TEXT);
        fkLine.setText("FK 内核：正在检查…");
        fkLine.setForeground(COLOR_TEXT);
        notesArea.setText("正在从 GitHub Releases 获取最新版本信息…");
        installHubButton.setEnabled(false);
        installFkButton.setEnabled(false);
        repairFkButton.setEnabled(false);
        Thread t = new Thread(() -> {
            UpdateService.CheckResult r = service.checkAll();
            SwingUtilities.invokeLater(() -> {
                busy = false;
                recheckButton.setEnabled(true);
                closeButton.setEnabled(true);
                progressBar.setIndeterminate(false);
                progressBar.setValue(0);
                applyResult(r);
                setStatus("检查完成。");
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
                ? "当前为开发模式（非安装包运行），不支持自更新" : null);
        repairFkButton.setToolTipText(localFk.needsRepair() && !HubInstaller.isSupported()
                ? "当前为开发模式（非安装包运行），不支持自动补齐" : null);
        refreshInstallButtons();
        if (pendingUpdate) {
            setStatus("发现可安装的更新，点击「更新 FK 内核」或「更新 fkl-hub」开始安装。");
        } else if (canRepairLocal(r, localFk)) {
            setStatus("当前没有可安装的更新；检测到本地 FK 组件不完整，可点击「补齐本地组件」。");
        } else if (localFk.needsRepair()) {
            setStatus("当前没有可安装的更新；" + localFk.description() + "。");
        } else {
            setStatus("当前没有可安装的更新。");
        }
    }

    private void setBusy(boolean b) {
        busy = b;
        recheckButton.setEnabled(!b);
        closeButton.setEnabled(!b);
        refreshInstallButtons();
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
            case UPDATE_AVAILABLE -> COLOR_UPDATE;
            case UP_TO_DATE -> COLOR_OK;
            case ERROR -> COLOR_ERROR;
            case NO_RELEASE -> COLOR_MUTED;
        };
    }

    private static String formatLine(UpdateService.ComponentUpdate u) {
        return u.displayName() + "：" + formatStatus(u);
    }

    private static String formatStatus(UpdateService.ComponentUpdate u) {
        return switch (u.status()) {
            case UPDATE_AVAILABLE -> (u.currentVersion().isEmpty() ? "未安装" : "当前 " + u.currentVersion())
                    + " → 新版本 " + u.latestVersion();
            case UP_TO_DATE -> "当前 " + u.currentVersion() + "，已是最新";
            case NO_RELEASE -> "暂无发布版本";
            case ERROR -> u.message() == null ? "检查失败" : u.message();
        };
    }

    private static String buildNotes(UpdateService.CheckResult r, UpdateService.LocalFkState local) {
        StringBuilder sb = new StringBuilder();
        appendNotes(sb, r.hub());
        appendNotes(sb, r.fk());
        if (local != null) {
            StringBuilder block = new StringBuilder("【本地组件】").append(local.description());
            if (local.needsRepair()) {
                if (r.hub().hasUpdate() && HubInstaller.isSupported()) {
                    block.append("\n更新 fkl-hub 时将同时补齐缺失的 FK 主程序与本地规则/主题（只补缺，不覆盖已有文件）。");
                } else if (HubInstaller.isSupported() && r.hub() != null && r.hub().asset() != null) {
                    block.append("\n可点击「补齐本地组件」从 fkl-hub 安装包补齐（只补缺，不覆盖已有文件）。");
                } else if (!HubInstaller.isSupported()) {
                    block.append("\n当前为开发模式（非安装包运行），请手动补齐 FK 主程序/规则文件。");
                }
            }
            appendBlock(sb, block.toString());
        }
        if (sb.length() == 0) {
            sb.append("当前没有可安装的更新。");
        }
        return sb.toString().trim();
    }

    private static void appendNotes(StringBuilder sb, UpdateService.ComponentUpdate u) {
        if (!u.isNewerAvailable()) {
            if (u.status() == UpdateService.Status.ERROR && u.message() != null && !u.message().isBlank()) {
                appendBlock(sb, "【" + u.displayName() + "】" + u.message());
            }
            return;
        }
        StringBuilder block = new StringBuilder();
        block.append("【").append(u.displayName()).append("】").append(u.latestVersion());
        ReleaseInfo rel = u.release();
        if (rel != null) {
            if (rel.name() != null && !rel.name().isBlank() && !rel.name().equals(rel.tagName())) {
                block.append("（").append(rel.name()).append("）");
            }
            block.append("\n");
            if (rel.publishedAt() != null && !rel.publishedAt().isBlank()) {
                block.append("发布时间：").append(rel.publishedAt()).append("\n");
            }
            if (rel.body() != null && !rel.body().isBlank()) {
                block.append(rel.body().trim()).append("\n");
            }
            if (u.asset() != null) {
                block.append("安装包：").append(u.asset().name());
                if (u.asset().size() > 0) {
                    block.append("（").append(formatSize(u.asset().size())).append("）");
                }
                block.append("\n");
            }
            if (rel.htmlUrl() != null && !rel.htmlUrl().isBlank()) {
                block.append("发布页面：").append(rel.htmlUrl());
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
        String confirmMsg = "确定要" + (fk.currentVersion().isEmpty() ? "安装" : "更新")
                + " FK 内核到 " + fk.latestVersion() + " 吗？\n\n"
                + "当前版本：" + (fk.currentVersion().isEmpty() ? "未安装" : fk.currentVersion()) + "\n"
                + "安装包：" + fk.asset().name() + "\n"
                + "备份目录：" + home.resolve("backups").resolve("fk") + "\n\n"
                + "安装时会先停止 FK，替换 JAR（并只补缺合并安装包内已有的规则/主题、创建数据目录骨架）后自动重启；\n"
                + "若新版本启动失败，会自动回滚到旧版本并重新启动。";
        int confirm = JOptionPane.showConfirmDialog(this, confirmMsg, "更新 FK 内核",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }

        setBusy(true);
        progressBar.setIndeterminate(true);
        progressBar.setValue(0);
        setStatus("准备下载…");
        Thread t = new Thread(() -> {
            FkInstaller.Result installResult;
            try {
                Path dir = home.resolve("update").resolve("downloads");
                Files.createDirectories(dir);
                Path target = dir.resolve(fk.asset().name());
                setStatus("正在下载 " + fk.asset().name() + "…");
                service.downloadAsset(fk.asset(), target,
                        (done, total) -> updateProgress("正在下载 " + fk.asset().name(), done, total));
                installResult = FkInstaller.install(manager, config, home, target,
                        msg -> SwingUtilities.invokeLater(() -> setStatus(msg)));
            } catch (Exception e) {
                Log.error("更新 FK 内核失败", e);
                String err = e.getMessage();
                SwingUtilities.invokeLater(() -> {
                    setBusy(false);
                    setStatus("更新失败。");
                    JOptionPane.showMessageDialog(this, "更新 FK 内核失败：\n" + err,
                            "更新 FK 内核", JOptionPane.ERROR_MESSAGE);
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
        busy = false;
        recheckButton.setEnabled(true);
        closeButton.setEnabled(true);
        progressBar.setIndeterminate(false);
        if (r.success()) {
            progressBar.setValue(100);
            UpdateService.ComponentUpdate updated = new UpdateService.ComponentUpdate(
                    fk.component(), fk.displayName(), fk.latestVersion(), fk.latestVersion(),
                    UpdateService.Status.UP_TO_DATE, "已是最新", fk.release(), null);
            result = new UpdateService.CheckResult(result.hub(), updated);
        }
        applyResult(result);
        setStatus(r.success() ? "FK 内核更新完成。" : "FK 内核更新未完成，可重试。");
        JOptionPane.showMessageDialog(this, r.message(), "更新 FK 内核",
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
            JOptionPane.showMessageDialog(this,
                    "当前以脚本方式运行（通用发行包或开发模式），不支持自更新。\n请下载新版安装包手动替换程序文件。",
                    "更新 fkl-hub", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String confirmMsg = "确定要更新 fkl-hub 到 " + hub.latestVersion() + " 吗？\n\n"
                + "当前版本：" + hub.currentVersion() + "\n"
                + "安装包：" + hub.asset().name() + "\n\n"
                + "只替换程序文件（fkl-hub.exe / app / runtime 或 bin / lib），并补齐缺失的 fk/ 主程序与本地规则/主题（只补缺，不覆盖已有文件）；\n"
                + "保留 fk/ 数据、配置、缓存与日志。\n"
                + "更新时 FK 会先停止，新版本启动后自动恢复运行；fkl-hub 将自动退出并重启。";
        int confirm = JOptionPane.showConfirmDialog(this, confirmMsg, "更新 fkl-hub",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }

        setBusy(true);
        progressBar.setIndeterminate(true);
        progressBar.setValue(0);
        setStatus("准备下载…");
        Thread t = new Thread(() -> {
            boolean fkStopped = false;
            try {
                Path dir = home.resolve("update").resolve("downloads");
                Files.createDirectories(dir);
                Path target = dir.resolve(hub.asset().name());
                setStatus("正在下载 " + hub.asset().name() + "…");
                service.downloadAsset(hub.asset(), target,
                        (done, total) -> updateProgress("正在下载 " + hub.asset().name(), done, total));
                SwingUtilities.invokeLater(() -> setStatus("正在准备更新包…"));
                HubInstaller.Prepared prepared = HubInstaller.prepare(target, home,
                        msg -> SwingUtilities.invokeLater(() -> setStatus(msg)));
                FkState state = manager.status().state;
                if (state == FkState.STARTING || state == FkState.STOPPING) {
                    throw new IOException("FK 正在启动或停止中，请稍后再试");
                }
                SwingUtilities.invokeLater(() -> setStatus("正在停止 FK…"));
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
                    setStatus("更新失败。");
                    JOptionPane.showMessageDialog(this, "更新 fkl-hub 失败：\n" + err,
                            "更新 fkl-hub", JOptionPane.ERROR_MESSAGE);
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
        String confirmMsg = "将使用 " + hub.asset().name() + " 补齐缺失的本地 FK 组件：\n\n"
                + "当前状态：" + local.description() + "\n"
                + "下载安装包：" + hub.asset().name() + "\n"
                + "目标目录：" + local.fkDir() + "\n\n"
                + "只补缺合并：缺失的 FK 主程序（webGamelistOper-*.jar）与本地规则/主题会被复制；\n"
                + "已有文件一律不覆盖，不触碰 data/database 等本地数据，也不会停止正在运行的 FK。";
        int confirm = JOptionPane.showConfirmDialog(this, confirmMsg, "补齐本地组件",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }

        setBusy(true);
        progressBar.setIndeterminate(true);
        progressBar.setValue(0);
        setStatus("准备下载…");
        Thread t = new Thread(() -> {
            HubInstaller.RepairResult repairResult;
            try {
                Path dir = home.resolve("update").resolve("downloads");
                Files.createDirectories(dir);
                Path target = dir.resolve(hub.asset().name());
                setStatus("正在下载 " + hub.asset().name() + "…");
                service.downloadAsset(hub.asset(), target,
                        (done, total) -> updateProgress("正在下载 " + hub.asset().name(), done, total));
                repairResult = HubInstaller.repairFkComponents(target, home, local.fkDir(),
                        msg -> SwingUtilities.invokeLater(() -> setStatus(msg)));
            } catch (Exception e) {
                Log.error("补齐本地组件失败", e);
                String err = e.getMessage();
                SwingUtilities.invokeLater(() -> {
                    setBusy(false);
                    setStatus("补齐本地组件失败。");
                    JOptionPane.showMessageDialog(this, "补齐本地组件失败：\n" + err,
                            "补齐本地组件", JOptionPane.ERROR_MESSAGE);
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
        busy = false;
        recheckButton.setEnabled(true);
        closeButton.setEnabled(true);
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
            setStatus("本地组件补齐完成。");
            JOptionPane.showMessageDialog(this, r.message(), "补齐本地组件", JOptionPane.INFORMATION_MESSAGE);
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
        setStatus("补齐本地组件未完成，可重试。");
        JOptionPane.showMessageDialog(this, r.message(), "补齐本地组件", JOptionPane.WARNING_MESSAGE);
    }

    // ------------------------------------------------------------------ 进度与格式化

    private void updateProgress(String prefix, long done, long total) {
        SwingUtilities.invokeLater(() -> {
            if (total > 0) {
                int pct = (int) Math.min(100L, done * 100L / total);
                progressBar.setIndeterminate(false);
                progressBar.setValue(pct);
                setStatus(prefix + "… " + pct + "%（" + formatSize(done) + " / " + formatSize(total) + "）");
            } else {
                progressBar.setIndeterminate(true);
                setStatus(prefix + "… " + formatSize(done));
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

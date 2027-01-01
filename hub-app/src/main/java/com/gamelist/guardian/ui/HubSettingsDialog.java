package com.gamelist.guardian.ui;

import com.fkl.hub.agent.HubAgent;
import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.core.ProcessManager;
import com.gamelist.guardian.i18n.I18n;
import com.gamelist.guardian.update.UpdateService;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;

/**
 * 统一设置对话框：环境设置 / 守护设置 / 检查更新 三个页签，底部「取消 / 保存」。
 *
 * - 环境设置与守护设置只在点击「保存」时写入配置（任一页签保存失败则停留在对应页签）；
 * - 检查更新页签惰性激活：切到该页签才发起检查（或应用预加载结果），安装进行中禁用保存与取消；
 * - 保存成功会立即应用界面语言（guardian.properties 的 ui.language），主窗口在对话框关闭后重建界面。
 */
public class HubSettingsDialog extends JDialog {

    private final EnvironmentSettingsPanel envPanel;
    private final GuardianSettingsPanel guardPanel;
    private final UpdatePanel updatePanel;
    private final JTabbedPane tabs = new JTabbedPane();
    private final JButton cancelButton = new JButton(I18n.t("common.cancel"));
    private final JButton saveButton = new JButton(I18n.t("common.save"));

    private boolean saved = false;
    private boolean disposed = false;

    public HubSettingsDialog(Frame owner, GuardianConfig config, Path home, HubAgent hub, ProcessManager manager,
                             UpdateService updateService, UpdateService.CheckResult preloaded, Runnable onFkUpdated,
                             int initialTab) {
        super(owner, I18n.t("settings.title"), true);

        int localFkPort = manager == null ? 0 : manager.status().port;
        envPanel = new EnvironmentSettingsPanel(hub, localFkPort);
        guardPanel = new GuardianSettingsPanel(config, home);
        updatePanel = new UpdatePanel(updateService, manager, config, home, onFkUpdated, preloaded);

        tabs.addTab(I18n.t("settings.tab.env"), envPanel);
        tabs.addTab(I18n.t("settings.tab.guard"), guardPanel);
        tabs.addTab(I18n.t("settings.tab.update"), updatePanel);
        tabs.addChangeListener(e -> {
            if (tabs.getSelectedIndex() == 2) {
                updatePanel.activate();
            }
        });
        updatePanel.setBusyListener(busy -> {
            saveButton.setEnabled(!busy);
            cancelButton.setEnabled(!busy);
        });

        JPanel root = new JPanel(new BorderLayout());
        root.setBorder(new EmptyBorder(12, 14, 10, 14));
        root.add(tabs, BorderLayout.CENTER);

        cancelButton.addActionListener(e -> onCancel());
        saveButton.addActionListener(e -> onSave());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.add(cancelButton);
        buttons.add(saveButton);
        root.add(buttons, BorderLayout.SOUTH);

        setContentPane(root);
        getRootPane().setDefaultButton(saveButton);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                onCancel();
            }
        });
        setSize(880, 660);
        setMinimumSize(new Dimension(820, 600));
        setLocationRelativeTo(owner);

        int tab = Math.max(0, Math.min(2, initialTab));
        tabs.setSelectedIndex(tab);
        if (tab == 2) {
            updatePanel.activate();
        }
    }

    /** 用户是否点击了「保存」并保存成功 */
    public boolean isSaved() {
        return saved;
    }

    /** 关闭对话框时是否仍有可安装的更新 */
    public boolean hasPendingUpdate() {
        return updatePanel.hasPendingUpdate();
    }

    /** 检查更新页签是否已被激活过（未检查时 hasPendingUpdate 不可信） */
    public boolean isUpdateChecked() {
        return updatePanel.isActivated();
    }

    /** 是否正在检查或安装（进行中不允许关闭） */
    public boolean isBusy() {
        return updatePanel.isBusy();
    }

    private void onCancel() {
        if (updatePanel.isBusy()) {
            return;
        }
        dispose();
    }

    private void onSave() {
        if (updatePanel.isBusy()) {
            return;
        }
        if (!envPanel.save()) {
            tabs.setSelectedIndex(0);
            return;
        }
        if (!guardPanel.save()) {
            tabs.setSelectedIndex(1);
            return;
        }
        if (!updatePanel.save()) {
            tabs.setSelectedIndex(2);
            return;
        }
        saved = true;
        dispose();
    }

    @Override
    public void dispose() {
        if (!disposed) {
            disposed = true;
            envPanel.close();
        }
        super.dispose();
    }
}

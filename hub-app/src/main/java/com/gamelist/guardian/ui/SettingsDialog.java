package com.gamelist.guardian.ui;

import com.gamelist.guardian.Log;
import com.gamelist.guardian.core.AutoStartManager;
import com.gamelist.guardian.core.GuardianConfig;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 守护设置对话框：FK 目录、FK JAR、Java 路径、端口范围、开机自启、崩溃自动重启。
 */
public class SettingsDialog extends JDialog {

    private final GuardianConfig config;
    private final Path home;

    private final JTextField fkDirField = new JTextField(34);
    private final JTextField fkJarField = new JTextField(34);
    private final JTextField javaField = new JTextField(34);
    private final JSpinner portMinSpinner = new JSpinner(new SpinnerNumberModel(8080, 1, 65535, 1));
    private final JSpinner portMaxSpinner = new JSpinner(new SpinnerNumberModel(8085, 1, 65535, 1));
    private final JCheckBox autoStartCheck = new JCheckBox("登录系统后自动启动守护程序（启动后最小化到托盘）");
    private final JCheckBox autoRestartCheck = new JCheckBox("FK 异常退出后自动重启（带退避，最多连续 5 次）");
    private final JCheckBox updateAutoCheckCheck = new JCheckBox("启动时自动检查更新（发现新版本时提示，不自动安装）");

    private boolean saved = false;

    public SettingsDialog(Frame owner, GuardianConfig config, Path home) {
        super(owner, "守护设置", true);
        this.config = config;
        this.home = home;
        buildUi();
        loadValues();
        pack();
        setResizable(false);
        setLocationRelativeTo(owner);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    }

    public boolean isSaved() {
        return saved;
    }

    private void buildUi() {
        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBorder(new EmptyBorder(16, 16, 12, 16));

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(6, 6, 6, 6);
        gc.anchor = GridBagConstraints.WEST;

        int row = 0;
        addFieldRow(form, gc, row++, "FK 主程序目录", fkDirField, "选择目录", this::browseFkDir);
        addFieldRow(form, gc, row++, "FK JAR（留空自动查找）", fkJarField, "选择文件", this::browseFkJar);
        addFieldRow(form, gc, row++, "Java 可执行文件（留空用内置）", javaField, "选择文件", this::browseJava);

        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        form.add(keyLabel("端口范围"), gc);
        JPanel portPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        portPanel.add(new JLabel("起始"));
        portPanel.add(portMinSpinner);
        portPanel.add(new JLabel("结束"));
        portPanel.add(portMaxSpinner);
        portPanel.add(new JLabel("（挑范围内第一个空闲端口）"));
        gc.gridx = 1;
        gc.gridy = row;
        gc.gridwidth = 2;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(portPanel, gc);
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        row++;

        gc.gridx = 0;
        gc.gridy = row++;
        gc.gridwidth = 3;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(autoStartCheck, gc);
        if (!AutoStartManager.isSupported()) {
            autoStartCheck.setEnabled(false);
            autoStartCheck.setText("登录系统后自动启动守护程序（当前系统不支持）");
        }

        gc.gridx = 0;
        gc.gridy = row++;
        gc.gridwidth = 3;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(autoRestartCheck, gc);

        gc.gridx = 0;
        gc.gridy = row++;
        gc.gridwidth = 3;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(updateAutoCheckCheck, gc);

        gc.gridx = 0;
        gc.gridy = row;
        gc.gridwidth = 3;
        gc.fill = GridBagConstraints.HORIZONTAL;
        JLabel hint = new JLabel("<html>提示：FK 目录与 FK JAR 留空会自动探测；打包版自带运行时，"
                + "Java 路径一般留空即可。保存后下次启动 FK 生效。</html>");
        hint.setForeground(new Color(0x6B7280));
        form.add(hint, gc);

        root.add(form, BorderLayout.CENTER);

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

    private JLabel keyLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(new Color(0x374151));
        return label;
    }

    private void addFieldRow(JPanel form, GridBagConstraints gc, int row, String labelText,
                             JTextField field, String buttonText, Runnable browseAction) {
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

        gc.gridx = 2;
        gc.gridy = row;
        gc.weightx = 0;
        gc.fill = GridBagConstraints.NONE;
        JButton browseButton = new JButton(buttonText);
        browseButton.addActionListener(e -> browseAction.run());
        form.add(browseButton, gc);
    }

    private void loadValues() {
        fkDirField.setText(config.getFkDir());
        fkJarField.setText(config.getFkJar());
        javaField.setText(config.getJavaPath());
        portMinSpinner.setValue(config.getPortMin());
        portMaxSpinner.setValue(config.getPortMax());
        boolean autoStartEnabled = AutoStartManager.isSupported() && AutoStartManager.isEnabled();
        autoStartCheck.setSelected(autoStartEnabled);
        autoRestartCheck.setSelected(config.isAutoRestart());
        updateAutoCheckCheck.setSelected(config.isUpdateAutoCheck());
    }

    private void browseFkDir() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setDialogTitle("选择 FK 主程序目录");
        if (seedChooserFromField(chooser, fkDirField) && chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            fkDirField.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void browseFkJar() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("JAR 文件 (*.jar)", "jar"));
        chooser.setDialogTitle("选择 FK JAR 文件");
        if (seedChooserFromField(chooser, fkJarField) && chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            fkJarField.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void browseJava() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        chooser.setDialogTitle("选择 Java 可执行文件");
        if (seedChooserFromField(chooser, javaField) && chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            javaField.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    /** 若输入框里的路径存在，则把文件选择器定位到该路径 */
    private boolean seedChooserFromField(JFileChooser chooser, JTextField field) {
        String text = field.getText() == null ? "" : field.getText().trim();
        if (!text.isEmpty()) {
            File f = new File(text);
            if (f.exists()) {
                chooser.setSelectedFile(f);
            }
        }
        return true;
    }

    private void onSave() {
        int min = (Integer) portMinSpinner.getValue();
        int max = (Integer) portMaxSpinner.getValue();
        if (min > max) {
            JOptionPane.showMessageDialog(this, "起始端口不能大于结束端口", "设置", JOptionPane.WARNING_MESSAGE);
            return;
        }
        boolean wantAutoStart = autoStartCheck.isSelected();
        if (AutoStartManager.isSupported()) {
            boolean currentlyEnabled = AutoStartManager.isEnabled();
            if (wantAutoStart != currentlyEnabled) {
                try {
                    AutoStartManager.setEnabled(wantAutoStart);
                } catch (Exception e) {
                    JOptionPane.showMessageDialog(this, "设置开机自启失败：" + e.getMessage(),
                            "设置", JOptionPane.ERROR_MESSAGE);
                    return;
                }
            }
        }

        config.setFkDir(fkDirField.getText().trim());
        config.setFkJar(fkJarField.getText().trim());
        config.setJavaPath(javaField.getText().trim());
        config.setPortMin(min);
        config.setPortMax(max);
        config.setAutoStart(wantAutoStart);
        config.setAutoRestart(autoRestartCheck.isSelected());
        config.setUpdateAutoCheck(updateAutoCheckCheck.isSelected());
        try {
            config.save(home.resolve("guardian.properties"));
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "保存配置失败：" + e.getMessage(),
                    "设置", JOptionPane.ERROR_MESSAGE);
            return;
        }
        saved = true;
        Log.info("守护设置已保存：fkDir=" + config.getFkDir() + "，fkJar=" + config.getFkJar()
                + "，java=" + config.getJavaPath() + "，ports=" + min + "-" + max
                + "，autoStart=" + wantAutoStart + "，autoRestart=" + config.isAutoRestart()
                + "，updateAutoCheck=" + config.isUpdateAutoCheck());
        dispose();
    }
}

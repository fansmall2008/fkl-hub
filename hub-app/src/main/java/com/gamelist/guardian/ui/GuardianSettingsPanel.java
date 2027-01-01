package com.gamelist.guardian.ui;

import com.gamelist.guardian.Log;
import com.gamelist.guardian.core.AutoStartManager;
import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.i18n.I18n;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;
import java.nio.file.Path;

/**
 * 守护设置页（统一设置 › 守护设置）：界面语言、FK 目录、FK JAR、Java 路径、端口范围、
 * 开机自启、崩溃自动重启、启动时自动检查更新。
 */
public class GuardianSettingsPanel extends JPanel {

    private final GuardianConfig config;
    private final Path home;

    private final JComboBox<LanguageChoice> languageCombo = new JComboBox<>();
    private final JTextField fkDirField = new JTextField(34);
    private final JTextField fkJarField = new JTextField(34);
    private final JTextField javaField = new JTextField(34);
    private final JSpinner portMinSpinner = new JSpinner(new SpinnerNumberModel(8080, 1, 65535, 1));
    private final JSpinner portMaxSpinner = new JSpinner(new SpinnerNumberModel(8085, 1, 65535, 1));
    private final JCheckBox autoStartCheck = new JCheckBox();
    private final JCheckBox autoRestartCheck = new JCheckBox();
    private final JCheckBox updateAutoCheckCheck = new JCheckBox();

    private boolean saved = false;

    public GuardianSettingsPanel(GuardianConfig config, Path home) {
        super(new BorderLayout());
        this.config = config;
        this.home = home;
        setOpaque(false);
        buildUi();
        loadValues();
    }

    public boolean isSaved() {
        return saved;
    }

    // ------------------------------------------------------------------ UI 构建

    private void buildUi() {
        setBorder(new EmptyBorder(14, 16, 12, 16));
        JPanel form = new JPanel(new GridBagLayout());
        form.setOpaque(false);
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(7, 6, 7, 6);
        gc.anchor = GridBagConstraints.WEST;

        int row = 0;
        row = addFieldRow(form, gc, row, I18n.t("guard.language"), languageCombo, null, null);
        row = addFieldRow(form, gc, row, I18n.t("guard.fkDir"), fkDirField,
                I18n.t("guard.chooseDir"), this::browseFkDir);
        row = addFieldRow(form, gc, row, I18n.t("guard.fkJar"), fkJarField,
                I18n.t("guard.chooseFile"), this::browseFkJar);
        row = addFieldRow(form, gc, row, I18n.t("guard.javaPath"), javaField,
                I18n.t("guard.chooseFile"), this::browseJava);

        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        gc.gridwidth = 1;
        gc.fill = GridBagConstraints.NONE;
        form.add(keyLabel(I18n.t("guard.portRange")), gc);
        JPanel portPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        portPanel.setOpaque(false);
        portPanel.add(new JLabel(I18n.t("guard.port.from")));
        portPanel.add(portMinSpinner);
        portPanel.add(new JLabel(I18n.t("guard.port.to")));
        portPanel.add(portMaxSpinner);
        JLabel portHint = new JLabel(I18n.t("guard.port.hint"));
        portHint.setForeground(UiTheme.TEXT_DIM);
        portPanel.add(portHint);
        gc.gridx = 1;
        gc.gridy = row;
        gc.gridwidth = 2;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(portPanel, gc);
        row++;

        autoRestartCheck.setText(I18n.t("guard.autoRestart"));
        updateAutoCheckCheck.setText(I18n.t("guard.updateAutoCheck"));
        if (AutoStartManager.isSupported()) {
            autoStartCheck.setText(I18n.t("guard.autoStart"));
        } else {
            autoStartCheck.setText(I18n.t("guard.autoStart.unsupported"));
            autoStartCheck.setEnabled(false);
        }
        gc.gridx = 0;
        gc.gridy = row++;
        gc.gridwidth = 3;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        form.add(autoStartCheck, gc);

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
        JLabel hint = new JLabel(I18n.t("guard.hint"));
        hint.setForeground(UiTheme.TEXT_DIM);
        hint.setFont(UiTheme.font(Font.PLAIN, 12f));
        form.add(hint, gc);

        add(form, BorderLayout.NORTH);
    }

    private JLabel keyLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(UiTheme.TEXT_SOFT);
        return label;
    }

    private int addFieldRow(JPanel form, GridBagConstraints gc, int row, String labelText, JComponent field,
                            String buttonText, Runnable browseAction) {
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

        if (buttonText != null && browseAction != null) {
            gc.gridx = 2;
            gc.gridy = row;
            gc.weightx = 0;
            gc.fill = GridBagConstraints.NONE;
            JButton browseButton = new JButton(buttonText);
            browseButton.addActionListener(e -> browseAction.run());
            form.add(browseButton, gc);
        }
        return row + 1;
    }

    private void loadValues() {
        languageCombo.removeAllItems();
        languageCombo.addItem(new LanguageChoice(I18n.SETTING_AUTO, I18n.t("guard.language.auto")));
        for (I18n.Lang lang : I18n.Lang.values()) {
            languageCombo.addItem(new LanguageChoice(lang.code(), lang.nativeName()));
        }
        String current = I18n.normalizeSetting(config.getUiLanguage());
        for (int i = 0; i < languageCombo.getItemCount(); i++) {
            if (languageCombo.getItemAt(i).setting().equals(current)) {
                languageCombo.setSelectedIndex(i);
                break;
            }
        }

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

    // ------------------------------------------------------------------ 浏览与保存

    private void browseFkDir() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setDialogTitle(I18n.t("guard.choose.fkDir"));
        seedChooserFromField(chooser, fkDirField);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            fkDirField.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void browseFkJar() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        chooser.setFileFilter(new FileNameExtensionFilter(I18n.t("guard.jarFilter"), "jar"));
        chooser.setDialogTitle(I18n.t("guard.choose.fkJar"));
        seedChooserFromField(chooser, fkJarField);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            fkJarField.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void browseJava() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        chooser.setDialogTitle(I18n.t("guard.choose.java"));
        seedChooserFromField(chooser, javaField);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            javaField.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void seedChooserFromField(JFileChooser chooser, JTextField field) {
        String text = field.getText() == null ? "" : field.getText().trim();
        if (!text.isEmpty()) {
            File f = new File(text);
            if (f.exists()) {
                chooser.setSelectedFile(f);
            }
        }
    }

    /**
     * 校验并保存守护设置（含界面语言切换）。
     *
     * @return 保存成功返回 true；校验或写入失败时已弹出提示并返回 false
     */
    public boolean save() {
        int min = (Integer) portMinSpinner.getValue();
        int max = (Integer) portMaxSpinner.getValue();
        if (min > max) {
            JOptionPane.showMessageDialog(this, I18n.t("guard.err.portOrder"), I18n.t("guard.err.title"),
                    JOptionPane.WARNING_MESSAGE);
            return false;
        }
        boolean wantAutoStart = autoStartCheck.isSelected();
        if (AutoStartManager.isSupported()) {
            boolean currentlyEnabled = AutoStartManager.isEnabled();
            if (wantAutoStart != currentlyEnabled) {
                try {
                    AutoStartManager.setEnabled(wantAutoStart);
                } catch (Exception e) {
                    JOptionPane.showMessageDialog(this, I18n.t("guard.err.autoStart", e.getMessage()),
                            I18n.t("guard.err.title"), JOptionPane.ERROR_MESSAGE);
                    return false;
                }
            }
        }

        LanguageChoice langChoice = (LanguageChoice) languageCombo.getSelectedItem();
        config.setUiLanguage(langChoice == null ? I18n.SETTING_AUTO : langChoice.setting());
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
            JOptionPane.showMessageDialog(this, I18n.t("guard.err.save", e.getMessage()), I18n.t("guard.err.title"),
                    JOptionPane.ERROR_MESSAGE);
            return false;
        }
        I18n.applySetting(config.getUiLanguage());
        saved = true;
        Log.info("守护设置已保存：fkDir=" + config.getFkDir() + "，fkJar=" + config.getFkJar()
                + "，java=" + config.getJavaPath() + "，ports=" + min + "-" + max
                + "，autoStart=" + wantAutoStart + "，autoRestart=" + config.isAutoRestart()
                + "，updateAutoCheck=" + config.isUpdateAutoCheck()
                + "，language=" + config.getUiLanguage());
        return true;
    }

    /** 界面语言下拉项：配置值（auto / zh / en / ja）+ 显示文案。 */
    private record LanguageChoice(String setting, String label) {
        @Override
        public String toString() {
            return label;
        }
    }
}

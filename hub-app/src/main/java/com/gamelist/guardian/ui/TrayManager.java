package com.gamelist.guardian.ui;

import com.gamelist.guardian.Log;
import com.gamelist.guardian.core.FkState;
import com.gamelist.guardian.core.FkStatus;
import com.gamelist.guardian.core.ProcessManager;

import java.awt.AWTException;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;

/**
 * 系统托盘：菜单提供显示主窗口、启动/停止/重启 FK、打开页面、退出守护；图标提示显示当前状态。
 */
public class TrayManager {

    private final MainFrame frame;
    private final ProcessManager manager;

    private TrayIcon trayIcon;
    private MenuItem startItem;
    private MenuItem stopItem;
    private MenuItem restartItem;
    private MenuItem homeItem;
    private MenuItem gamemodeItem;
    private MenuItem bigscreenItem;

    private TrayManager(MainFrame frame, ProcessManager manager) {
        this.frame = frame;
        this.manager = manager;
    }

    /**
     * 安装托盘图标；当前系统不支持托盘时返回 null（界面会退化为最小化到任务栏）。
     */
    public static TrayManager install(MainFrame frame, ProcessManager manager) {
        if (!SystemTray.isSupported()) {
            Log.warn("当前系统不支持托盘图标，窗口关闭时将最小化到任务栏");
            return null;
        }
        try {
            TrayManager tray = new TrayManager(frame, manager);
            tray.create();
            return tray;
        } catch (Exception e) {
            Log.warn("创建托盘图标失败: " + e.getMessage());
            return null;
        }
    }

    private void create() throws AWTException {
        PopupMenu popup = new PopupMenu();

        MenuItem showItem = new MenuItem("显示主窗口");
        showItem.addActionListener(e -> frame.showFromTray());

        startItem = new MenuItem("启动 FK");
        startItem.addActionListener(e -> manager.requestStart());

        stopItem = new MenuItem("停止 FK");
        stopItem.addActionListener(e -> manager.requestStop());

        restartItem = new MenuItem("重启 FK");
        restartItem.addActionListener(e -> manager.requestRestart());

        homeItem = new MenuItem("打开首页");
        homeItem.addActionListener(e -> frame.openPage("/"));

        gamemodeItem = new MenuItem("打开游戏模式");
        gamemodeItem.addActionListener(e -> frame.openGameMode());

        bigscreenItem = new MenuItem("打开大屏模式");
        bigscreenItem.addActionListener(e -> frame.openBigScreen());

        MenuItem checkUpdateItem = new MenuItem("检查更新");
        checkUpdateItem.addActionListener(e -> {
            frame.showFromTray();
            frame.openUpdateDialog(null);
        });

        MenuItem exitItem = new MenuItem("退出守护");
        exitItem.addActionListener(e -> frame.requestExit());

        Font menuFont = resolveMenuFont();
        popup.setFont(menuFont);
        MenuItem[] items = {showItem, startItem, stopItem, restartItem, homeItem, gamemodeItem, bigscreenItem,
                checkUpdateItem, exitItem};
        for (MenuItem item : items) {
            item.setFont(menuFont);
        }

        popup.add(showItem);
        popup.addSeparator();
        popup.add(startItem);
        popup.add(stopItem);
        popup.add(restartItem);
        popup.addSeparator();
        popup.add(homeItem);
        popup.add(gamemodeItem);
        popup.add(bigscreenItem);
        popup.addSeparator();
        popup.add(checkUpdateItem);
        popup.add(exitItem);

        trayIcon = new TrayIcon(Icons.loadImage(32), "Frontend-Killer 守护程序", popup);
        trayIcon.setImageAutoSize(true);
        trayIcon.addActionListener(e -> frame.showFromTray());
        SystemTray.getSystemTray().add(trayIcon);

        manager.addListener(this::updateTray);
        updateTray(manager.status());
    }

    /**
     * 托盘弹出菜单由 AWT 原生渲染，默认菜单字体在部分系统上缺少中文字形，
     * 这里显式选择可用的中文字体，找不到时退回逻辑字体 Dialog。
     */
    private static Font resolveMenuFont() {
        String[] candidates = {"Microsoft YaHei UI", "Microsoft YaHei", "Noto Sans SC", "SimSun"};
        String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
        for (String candidate : candidates) {
            for (String family : available) {
                if (candidate.equalsIgnoreCase(family)) {
                    return new Font(candidate, Font.PLAIN, 12);
                }
            }
        }
        return new Font(Font.DIALOG, Font.PLAIN, 12);
    }

    private void updateTray(FkStatus status) {
        if (trayIcon == null) {
            return;
        }
        EventQueue.invokeLater(() -> {
            if (trayIcon == null) {
                return;
            }
            String tooltip = "Frontend-Killer 守护 - " + status.state.getLabel();
            if (status.port > 0) {
                tooltip = tooltip + "（端口 " + status.port + "）";
            }
            trayIcon.setToolTip(tooltip.length() > 120 ? tooltip.substring(0, 120) : tooltip);

            boolean pagesEnabled = status.state == FkState.RUNNING && status.port > 0;
            startItem.setEnabled(status.state == FkState.STOPPED
                    || (status.state == FkState.ERROR && status.pid == 0));
            stopItem.setEnabled(status.pid > 0 && status.state != FkState.STOPPED);
            restartItem.setEnabled((status.state == FkState.RUNNING || status.state == FkState.ERROR) && status.pid > 0);
            homeItem.setEnabled(pagesEnabled);
            // 游戏模式与大屏模式 v2 一样使用本机 agent 回环 UI，不依赖 FK 进程，始终可用
            gamemodeItem.setEnabled(true);
            bigscreenItem.setEnabled(true);
        });
    }

    public void showMessage(String caption, String text) {
        if (trayIcon != null) {
            trayIcon.displayMessage(caption, text, TrayIcon.MessageType.INFO);
        }
    }

    public void remove() {
        TrayIcon icon = trayIcon;
        trayIcon = null;
        if (icon != null) {
            try {
                SystemTray.getSystemTray().remove(icon);
            } catch (Exception ignored) {
            }
        }
    }
}

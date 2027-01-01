package com.gamelist.guardian.ui;

import com.formdev.flatlaf.FlatClientProperties;
import com.gamelist.guardian.Log;
import com.gamelist.guardian.core.FkState;
import com.gamelist.guardian.core.FkStatus;
import com.gamelist.guardian.core.ProcessManager;
import com.gamelist.guardian.i18n.I18n;

import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.AWTException;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/**
 * 系统托盘：菜单提供显示主窗口、启动/停止/重启 FK、打开页面、退出守护；图标提示显示当前状态。
 *
 * 右键菜单使用 Swing JPopupMenu（借助隐藏的 JWindow 作为 invoker），
 * 不再使用 AWT PopupMenu 的系统原生菜单，避免 Windows 上因代码页导致的中文乱码，
 * 并统一走界面字体与国际化文案。
 */
public class TrayManager {

    private static final long POPUP_DEBOUNCE_MS = 300;

    private final MainFrame frame;
    private final ProcessManager manager;

    private volatile TrayIcon trayIcon;
    private volatile FkStatus lastStatus;
    private long lastPopupAt;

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
        trayIcon = new TrayIcon(Icons.loadImage(32), I18n.t("tray.tooltip", FkState.STOPPED.getLabel()));
        trayIcon.setImageAutoSize(true);
        trayIcon.addActionListener(e -> frame.showFromTray());
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                maybeShowPopup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybeShowPopup(e);
            }

            private void maybeShowPopup(MouseEvent e) {
                if (e.isPopupTrigger() || e.getButton() == MouseEvent.BUTTON3) {
                    showPopup(e);
                }
            }
        };
        trayIcon.addMouseListener(mouse);
        SystemTray.getSystemTray().add(trayIcon);

        manager.addListener(this::updateTray);
        updateTray(manager.status());
    }

    /** 每次弹出时按当前状态与语言重建 Swing 菜单，老系统与高分屏下都不会出现原生菜单乱码。 */
    private void showPopup(MouseEvent e) {
        long now = System.currentTimeMillis();
        if (now - lastPopupAt < POPUP_DEBOUNCE_MS) {
            return;
        }
        lastPopupAt = now;

        JPopupMenu popup = buildPopup(manager.status());
        JWindow holder = new JWindow();
        try {
            holder.setType(Window.Type.POPUP);
        } catch (Exception ignored) {
            // 某些平台不支持 POPUP 类型时退回普通无装饰窗口
        }
        Point location = pointerLocation(e);
        holder.setBounds(location.x, location.y, 0, 0);
        holder.setAlwaysOnTop(true);
        holder.setVisible(true);
        popup.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent ev) {
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent ev) {
                SwingUtilities.invokeLater(holder::dispose);
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent ev) {
                SwingUtilities.invokeLater(holder::dispose);
            }
        });
        popup.show(holder, 0, 0);
    }

    private JPopupMenu buildPopup(FkStatus status) {
        JPopupMenu popup = new JPopupMenu();
        popup.setFont(UiTheme.font(Font.PLAIN, 12.5f));
        // 注意：JPopupMenu 的 FlatLaf 样式不支持 borderWidth，写入会抛 UnknownStyleException
        popup.putClientProperty(FlatClientProperties.STYLE,
                "background: #121a24; foreground: #e6ebf2; borderColor: #2a3645");

        JMenuItem showItem = menuItem("tray.show", frame::showFromTray);
        JMenuItem startItem = menuItem("tray.start", manager::requestStart);
        JMenuItem stopItem = menuItem("tray.stop", manager::requestStop);
        JMenuItem restartItem = menuItem("tray.restart", manager::requestRestart);
        JMenuItem homeItem = menuItem("tray.home", () -> frame.openPage("/"));
        JMenuItem gamemodeItem = menuItem("tray.gamemode", frame::openGameMode);
        JMenuItem bigscreenItem = menuItem("tray.bigscreen", frame::openBigScreen);
        JMenuItem checkUpdateItem = menuItem("tray.checkUpdate", () -> {
            frame.showFromTray();
            frame.openUpdateDialog(null);
        });
        JMenuItem exitItem = menuItem("tray.exit", frame::requestExit);

        boolean running = status != null && status.state == FkState.RUNNING;
        boolean pidActive = status != null && status.pid > 0;
        startItem.setEnabled(status == null
                || status.state == FkState.STOPPED
                || (status.state == FkState.ERROR && status.pid == 0));
        stopItem.setEnabled(pidActive && status.state != FkState.STOPPED);
        restartItem.setEnabled(pidActive && (running || status.state == FkState.ERROR));
        homeItem.setEnabled(running && status.port > 0);
        // 游戏模式与大屏模式使用本机 agent 回环 UI，不依赖 FK 进程，始终可用
        gamemodeItem.setEnabled(true);
        bigscreenItem.setEnabled(true);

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
        return popup;
    }

    private static JMenuItem menuItem(String key, Runnable action) {
        JMenuItem item = new JMenuItem(I18n.t(key));
        item.setFont(UiTheme.font(Font.PLAIN, 12.5f));
        item.setForeground(UiTheme.TEXT);
        item.putClientProperty(FlatClientProperties.STYLE,
                "selectionBackground: #1f2b3a; selectionForeground: #f4f8fc");
        item.addActionListener(e -> SwingUtilities.invokeLater(action));
        return item;
    }

    private static Point pointerLocation(MouseEvent e) {
        try {
            PointerInfo info = MouseInfo.getPointerInfo();
            Point location = info == null ? null : info.getLocation();
            if (location != null) {
                return location;
            }
        } catch (Exception ignored) {
        }
        if (e != null && e.getComponent() != null && e.getComponent().isShowing()) {
            Point origin = e.getComponent().getLocationOnScreen();
            return new Point(origin.x + e.getX(), origin.y + e.getY());
        }
        return new Point(0, 0);
    }

    private void updateTray(FkStatus status) {
        if (status == null) {
            return;
        }
        lastStatus = status;
        EventQueue.invokeLater(() -> applyTooltip(status));
    }

    private void applyTooltip(FkStatus status) {
        TrayIcon icon = trayIcon;
        if (icon == null || status == null) {
            return;
        }
        String tooltip = I18n.t("tray.tooltip", status.state.getLabel());
        if (status.port > 0) {
            tooltip = I18n.t("tray.tooltip.port", tooltip, status.port);
        }
        icon.setToolTip(tooltip.length() > 120 ? tooltip.substring(0, 120) : tooltip);
    }

    /** 界面语言切换后刷新托盘提示文案（右键菜单每次弹出时实时读取文案）。 */
    public void refresh() {
        FkStatus status = lastStatus;
        EventQueue.invokeLater(() -> applyTooltip(status != null ? status : manager.status()));
    }

    public void showMessage(String caption, String text) {
        TrayIcon icon = trayIcon;
        if (icon != null) {
            icon.displayMessage(caption, text, TrayIcon.MessageType.INFO);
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

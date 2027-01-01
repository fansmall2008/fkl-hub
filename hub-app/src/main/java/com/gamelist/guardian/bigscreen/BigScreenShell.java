package com.gamelist.guardian.bigscreen;

import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.ui.LaunchCoordinator;
import com.fkl.hub.agent.ui.UiServer;
import com.gamelist.guardian.Log;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;

/**
 * 大屏模式 v2 的桌面外壳入口。
 *
 * <p>懒启动 hub-agent 的回环 UI 服务并创建 {@link BigScreenWindow}（JCEF 无边框窗口）。
 * 由大屏界面启动 FK / 本地游戏时自动隐藏窗口，游戏运行结束后恢复；JCEF 初始化失败时回退到
 * 系统浏览器打开同一个回环地址。设置系统属性 {@code -Dhub.bigscreen.browser=browser} 可强制
 * 直接使用系统浏览器（调试或排障用）。</p>
 */
public final class BigScreenShell {

    private final HubAgent hub;
    private final Runnable returnToMain;

    private BigScreenWindow window;
    private boolean launchListenerAttached;
    private boolean hiddenForLaunch;
    private boolean closingForExit;

    /**
     * @param hub           agent 门面（回环 UI 服务由它懒创建）
     * @param returnToMain  大屏窗口关闭后回到主窗口的动作（例如显示主窗口/托盘恢复）
     */
    public BigScreenShell(HubAgent hub, Runnable returnToMain) {
        this.hub = hub;
        this.returnToMain = returnToMain;
    }

    /** 打开（或置前）大屏窗口，可在任意线程调用。 */
    public void open() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::open);
            return;
        }
        BigScreenWindow existing = window;
        if (existing != null && existing.isDisplayable()) {
            existing.restoreWindow();
            return;
        }
        UiServer server;
        try {
            server = hub.uiServer();
        } catch (IOException | RuntimeException e) {
            Log.warn("启动大屏 UI 服务失败: " + e);
            showMessage("无法启动大屏模式：" + describe(e));
            return;
        }
        attachLaunchListener(server);
        if (preferSystemBrowser()) {
            Log.info("已通过系统属性 hub.bigscreen.browser 指定使用系统浏览器打开大屏模式");
            if (!openInSystemBrowser(server.url())) {
                showMessage("无法打开系统浏览器，请手动访问：\n" + server.url());
            }
            if (returnToMain != null) {
                returnToMain.run();
            }
            return;
        }
        hiddenForLaunch = false;
        closingForExit = false;
        BigScreenWindow win = new BigScreenWindow(hub, server, this::handleWindowClosed,
                t -> handleWindowFailed(server, t));
        window = win;
        win.openWindow();
    }

    /** 退出程序前关闭大屏窗口（不触发返回主窗口）。 */
    public void close() {
        if (!SwingUtilities.isEventDispatchThread()) {
            try {
                SwingUtilities.invokeAndWait(this::close);
            } catch (Exception ignored) {
                // EDT 不可达（如正在退出）时忽略
            }
            return;
        }
        closingForExit = true;
        BigScreenWindow win = window;
        window = null;
        hiddenForLaunch = false;
        if (win != null) {
            win.requestClose();
        }
    }

    /** 大屏窗口是否正在显示（含启动中）。 */
    public boolean isOpen() {
        BigScreenWindow win = window;
        return win != null && win.isDisplayable();
    }

    // ------------------------------------------------------------------ 游戏运行时隐藏 / 恢复

    private void attachLaunchListener(UiServer server) {
        if (launchListenerAttached) {
            return;
        }
        launchListenerAttached = true;
        server.launch().addListener(() -> onLaunchChanged(server));
    }

    private void onLaunchChanged(UiServer server) {
        LaunchCoordinator.Snapshot snap = server.launch().snapshot();
        boolean uiGameRunning = snap.running() && "ui".equals(snap.origin());
        SwingUtilities.invokeLater(() -> {
            BigScreenWindow win = window;
            if (win == null || closingForExit) {
                return;
            }
            if (uiGameRunning) {
                if (win.isVisible()) {
                    win.setVisible(false);
                    hiddenForLaunch = true;
                    Log.info("游戏运行中，暂时隐藏大屏窗口"
                            + (snap.gameName() == null || snap.gameName().isBlank() ? "" : ": " + snap.gameName()));
                }
            } else if (hiddenForLaunch && !snap.launching() && !snap.running()) {
                hiddenForLaunch = false;
                win.restoreWindow();
                Log.info("游戏已退出，恢复大屏窗口");
            }
        });
    }

    // ------------------------------------------------------------------ 窗口生命周期回调

    private void handleWindowClosed() {
        window = null;
        hiddenForLaunch = false;
        if (!closingForExit && returnToMain != null) {
            returnToMain.run();
        }
    }

    private void handleWindowFailed(UiServer server, Throwable t) {
        window = null;
        hiddenForLaunch = false;
        closingForExit = false;
        Log.warn("JCEF 大屏窗口初始化失败，回退到系统浏览器: " + describe(t));
        boolean opened = openInSystemBrowser(server.url());
        if (returnToMain != null) {
            returnToMain.run();
        }
        if (!opened) {
            showMessage("大屏模式窗口初始化失败：" + describe(t) + "\n可手动在浏览器打开：\n" + server.url());
        }
    }

    // ------------------------------------------------------------------ 系统浏览器回退

    /** 系统属性 {@code hub.bigscreen.browser=browser|external|true} 时强制使用系统浏览器。 */
    static boolean preferSystemBrowser() {
        String prop = System.getProperty("hub.bigscreen.browser", "").trim().toLowerCase(Locale.ROOT);
        return "browser".equals(prop) || "external".equals(prop) || "true".equals(prop);
    }

    private boolean openInSystemBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return true;
            }
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("win")) {
                new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
                return true;
            }
            if (os.contains("mac") || os.contains("darwin")) {
                new ProcessBuilder("open", url).start();
                return true;
            }
            new ProcessBuilder("xdg-open", url).start();
            return true;
        } catch (Exception e) {
            Log.warn("打开系统浏览器失败: " + e.getMessage());
            return false;
        }
    }

    private static void showMessage(String message) {
        SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(null, message, "大屏模式",
                JOptionPane.WARNING_MESSAGE));
    }

    private static String describe(Throwable t) {
        if (t == null) {
            return "未知错误";
        }
        String message = t.getMessage();
        return message == null || message.isBlank() ? t.getClass().getSimpleName() : message;
    }
}

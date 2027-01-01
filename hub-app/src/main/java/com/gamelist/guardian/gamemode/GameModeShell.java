package com.gamelist.guardian.gamemode;

import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.ui.UiServer;
import com.gamelist.guardian.Log;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;

/**
 * 本机「游戏模式」的桌面外壳入口。
 *
 * <p>懒启动 hub-agent 的回环 UI 服务并创建 {@link GameModeWindow}（JCEF 普通窗口）。本模式
 * 独立于本地 FK 主程序进程：只绑定远程 {@code fk.url} 时同样可以打开并使用（未连接 FK 时页面
 * 会显示引导配对提示）。JCEF 初始化失败时回退到系统浏览器打开同一页面；系统属性
 * {@code -Dhub.gamemode.browser=browser}（或沿用 {@code hub.bigscreen.browser}）可强制直接使用
 * 系统浏览器。</p>
 */
public final class GameModeShell {

    private final HubAgent hub;
    private final Runnable returnToMain;
    private final Runnable openSettings;

    private GameModeWindow window;
    private boolean closingForExit;

    /**
     * @param hub           agent 门面（回环 UI 服务由它懒创建）
     * @param returnToMain  游戏模式窗口关闭后回到主窗口的动作（例如显示主窗口/托盘恢复）
     * @param openSettings  页面请求「打开环境设置」时执行的动作（可为 null）
     */
    public GameModeShell(HubAgent hub, Runnable returnToMain, Runnable openSettings) {
        this.hub = hub;
        this.returnToMain = returnToMain;
        this.openSettings = openSettings;
    }

    /** 打开（或置前）游戏模式窗口，可在任意线程调用。 */
    public void open() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::open);
            return;
        }
        GameModeWindow existing = window;
        if (existing != null && existing.isDisplayable()) {
            existing.restoreWindow();
            return;
        }
        UiServer server;
        try {
            server = hub.uiServer();
        } catch (IOException | RuntimeException e) {
            Log.warn("启动游戏模式 UI 服务失败: " + e);
            showMessage("无法启动游戏模式：" + describe(e));
            return;
        }
        if (preferSystemBrowser()) {
            Log.info("已通过系统属性指定使用系统浏览器打开游戏模式");
            if (!openInSystemBrowser(server.pageUrl("/gamemode.html"))) {
                showMessage("无法打开系统浏览器，请手动访问：\n" + server.pageUrl("/gamemode.html"));
            }
            if (returnToMain != null) {
                returnToMain.run();
            }
            return;
        }
        closingForExit = false;
        GameModeWindow win = new GameModeWindow(hub, server, this::handleWindowClosed,
                t -> handleWindowFailed(server, t), openSettings);
        window = win;
        win.openWindow();
    }

    /** 退出程序前关闭游戏模式窗口（不触发返回主窗口）。 */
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
        GameModeWindow win = window;
        window = null;
        if (win != null) {
            win.requestClose();
        }
    }

    /** 游戏模式窗口是否正在显示（含启动中）。 */
    public boolean isOpen() {
        GameModeWindow win = window;
        return win != null && win.isDisplayable();
    }

    // ------------------------------------------------------------------ 窗口生命周期回调

    private void handleWindowClosed() {
        window = null;
        if (!closingForExit && returnToMain != null) {
            returnToMain.run();
        }
    }

    private void handleWindowFailed(UiServer server, Throwable t) {
        window = null;
        closingForExit = false;
        Log.warn("JCEF 游戏模式窗口初始化失败，回退到系统浏览器: " + describe(t));
        boolean opened = openInSystemBrowser(server.pageUrl("/gamemode.html"));
        if (returnToMain != null) {
            returnToMain.run();
        }
        if (!opened) {
            showMessage("游戏模式窗口初始化失败：" + describe(t) + "\n可手动在浏览器打开：\n"
                    + server.pageUrl("/gamemode.html"));
        }
    }

    // ------------------------------------------------------------------ 系统浏览器回退

    /** 系统属性 {@code hub.gamemode.browser=browser|external|true} 时强制使用系统浏览器。 */
    static boolean preferSystemBrowser() {
        String prop = System.getProperty("hub.gamemode.browser", "").trim().toLowerCase(Locale.ROOT);
        if (prop.isEmpty()) {
            prop = System.getProperty("hub.bigscreen.browser", "").trim().toLowerCase(Locale.ROOT);
        }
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
        SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(null, message, "游戏模式",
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

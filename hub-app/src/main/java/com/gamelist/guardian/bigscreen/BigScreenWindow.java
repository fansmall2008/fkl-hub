package com.gamelist.guardian.bigscreen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.ui.UiServer;
import com.gamelist.guardian.Log;
import com.gamelist.guardian.ui.Icons;
import org.cef.CefApp;
import org.cef.CefClient;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.browser.CefMessageRouter;
import org.cef.callback.CefBeforeDownloadCallback;
import org.cef.callback.CefDownloadItem;
import org.cef.callback.CefDownloadItemCallback;
import org.cef.callback.CefQueryCallback;
import org.cef.handler.CefDownloadHandler;
import org.cef.handler.CefKeyboardHandler;
import org.cef.handler.CefLifeSpanHandlerAdapter;
import org.cef.handler.CefMessageRouterHandlerAdapter;
import org.cef.misc.BoolRef;

import javax.swing.BorderFactory;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.function.Consumer;

/**
 * 大屏模式 v2 的无边框窗口：用 JCEF（内嵌 Chromium）加载 hub-agent 的回环 UI。
 *
 * <p>窗口自管全屏（不用浏览器 Fullscreen API）：始终无边框，按 {@code bigscreen.fullscreen}
 * 在「整屏」与「居中窗口」两种尺寸间切换；F11 或设置页的全屏按钮可随时切换。前端通过
 * {@code cefQuery} 桥（{@code exit} / {@code toggleFullscreen} / {@code status}）控制窗口。
 * 下载（如导出设置 JSON）保存到用户「下载」目录。</p>
 */
public final class BigScreenWindow extends JFrame {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Color COLOR_BG = new Color(0x0D0F16);

    private final HubAgent hub;
    private final UiServer server;
    private final Runnable onClosed;
    private final Consumer<Throwable> onFailed;
    private final JLabel loadingLabel = new JLabel("正在启动大屏模式…", SwingConstants.CENTER);

    private CefClient client;
    private CefBrowser browser;
    private CefMessageRouter router;
    private boolean fullscreen;
    private Rectangle windowedBounds;
    private volatile boolean closed;

    BigScreenWindow(HubAgent hub, UiServer server, Runnable onClosed, Consumer<Throwable> onFailed) {
        super("fkl-hub 大屏模式");
        this.hub = hub;
        this.server = server;
        this.onClosed = onClosed;
        this.onFailed = onFailed;
        this.fullscreen = hub.config().isBigScreenFullscreen();
        setIconImage(Icons.loadImage(64));
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setUndecorated(true);
        setBackground(COLOR_BG);
        buildLoadingPanel();
        applyInitialBounds(fullscreen);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                requestClose();
            }
        });
    }

    // ------------------------------------------------------------------ 加载与浏览器挂载

    private void buildLoadingPanel() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(COLOR_BG);
        loadingLabel.setForeground(new Color(0xE5E7EB));
        loadingLabel.setFont(loadingLabel.getFont().deriveFont(Font.PLAIN, 20f));
        panel.add(loadingLabel, BorderLayout.CENTER);
        JLabel hint = new JLabel("首次启动会下载 Chromium 组件，请稍候", SwingConstants.CENTER);
        hint.setForeground(new Color(0x6B7280));
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 13f));
        hint.setBorder(BorderFactory.createEmptyBorder(0, 0, 48, 0));
        panel.add(hint, BorderLayout.SOUTH);
        setContentPane(panel);
    }

    /** 显示加载页并异步初始化 JCEF（必须在 EDT 调用）。 */
    void openWindow() {
        setVisible(true);
        toFront();
        Thread thread = new Thread(this::initCef, "fkl-hub-jcef-init");
        thread.setDaemon(true);
        thread.start();
    }

    private void initCef() {
        try {
            CefApp app = CefRuntime.get(hub.paths(), (progress, value) ->
                    SwingUtilities.invokeLater(() -> {
                        if (!closed) {
                            loadingLabel.setText(CefRuntime.describe(progress, value));
                        }
                    }));
            SwingUtilities.invokeLater(() -> attachBrowser(app));
        } catch (Throwable t) {
            Log.warn("JCEF 初始化失败: " + describe(t));
            SwingUtilities.invokeLater(() -> failAndDispose(t));
        }
    }

    private void attachBrowser(CefApp app) {
        if (closed) {
            return;
        }
        try {
            client = app.createClient();
            CefMessageRouter.CefMessageRouterConfig routerConfig =
                    new CefMessageRouter.CefMessageRouterConfig("cefQuery", "cefQueryCancel");
            router = CefMessageRouter.create(routerConfig);
            client.addMessageRouter(router);
            router.addHandler(new ShellQueryHandler(), true);
            client.addLifeSpanHandler(new CefLifeSpanHandlerAdapter() {
                @Override
                public boolean onBeforePopup(CefBrowser b, CefFrame frame, String targetUrl, String targetFrameName) {
                    Log.info("大屏模式拦截新窗口: " + targetUrl);
                    return true;
                }

                @Override
                public void onBeforeClose(CefBrowser b) {
                    Log.info("大屏浏览器已关闭");
                }
            });
            client.addKeyboardHandler(new CefKeyboardHandler() {
                @Override
                public boolean onPreKeyEvent(CefBrowser b, CefKeyEvent event, BoolRef isKeyboardShortcut) {
                    if (event != null && event.windows_key_code == KeyEvent.VK_F11
                            && (event.type == CefKeyEvent.EventType.KEYEVENT_RAWKEYDOWN
                            || event.type == CefKeyEvent.EventType.KEYEVENT_KEYDOWN)) {
                        SwingUtilities.invokeLater(BigScreenWindow.this::toggleFullscreen);
                        return true;
                    }
                    return false;
                }

                @Override
                public boolean onKeyEvent(CefBrowser b, CefKeyEvent event) {
                    return false;
                }
            });
            client.addDownloadHandler(new DownloadHandler());
            browser = client.createBrowser(server.url(), false, false);
            Component ui = browser.getUIComponent();
            getContentPane().removeAll();
            getContentPane().setLayout(new BorderLayout());
            getContentPane().add(ui, BorderLayout.CENTER);
            getContentPane().revalidate();
            getContentPane().repaint();
            browser.setFocus(true);
            Log.info("大屏模式页面已加载: " + server.baseUrl());
        } catch (Throwable t) {
            Log.warn("创建 JCEF 浏览器失败: " + describe(t));
            failAndDispose(t);
        }
    }

    private void failAndDispose(Throwable t) {
        if (closed) {
            return;
        }
        closed = true;
        dispose();
        if (onFailed != null) {
            onFailed.accept(t);
        }
    }

    // ------------------------------------------------------------------ 全屏切换 / 关闭

    private GraphicsConfiguration targetConfiguration() {
        try {
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            GraphicsDevice[] devices = env.getScreenDevices();
            int idx = hub.config().getBigScreenDisplay();
            if (idx >= 0 && idx < devices.length) {
                return devices[idx].getDefaultConfiguration();
            }
            return env.getDefaultScreenDevice().getDefaultConfiguration();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void applyInitialBounds(boolean fullScreen) {
        GraphicsConfiguration gc = targetConfiguration();
        Rectangle screen = gc != null ? gc.getBounds() : new Rectangle(0, 0, 1280, 800);
        windowedBounds = defaultWindowedBounds(screen);
        setBounds(fullScreen ? screen : windowedBounds);
    }

    /** 无边框窗口模式下的默认尺寸：目标显示器约 72% 居中，最小 960×600。 */
    static Rectangle defaultWindowedBounds(Rectangle screen) {
        int w = (int) Math.round(screen.width * 0.72);
        int h = (int) Math.round(screen.height * 0.72);
        w = Math.min(screen.width, Math.max(Math.min(960, screen.width), w));
        h = Math.min(screen.height, Math.max(Math.min(600, screen.height), h));
        int x = screen.x + (screen.width - w) / 2;
        int y = screen.y + (screen.height - h) / 2;
        return new Rectangle(x, y, w, h);
    }

    /** 在整屏与居中窗口两种尺寸间切换（可在任意线程调用）。 */
    void toggleFullscreen() {
        if (closed) {
            return;
        }
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::toggleFullscreen);
            return;
        }
        GraphicsConfiguration gc = getGraphicsConfiguration();
        if (gc == null) {
            gc = targetConfiguration();
        }
        Rectangle screen = gc != null ? gc.getBounds() : new Rectangle(0, 0, 1280, 800);
        if (fullscreen) {
            fullscreen = false;
            if (windowedBounds == null || !screen.contains(windowedBounds)) {
                windowedBounds = defaultWindowedBounds(screen);
            }
            setBounds(windowedBounds);
        } else {
            fullscreen = true;
            setBounds(screen);
        }
        validate();
        if (browser != null) {
            try {
                browser.setFocus(true);
            } catch (RuntimeException ignored) {
                // 浏览器可能正在关闭
            }
        }
        Log.info("大屏窗口切换为" + (fullscreen ? "全屏" : "窗口") + "模式");
    }

    /** 从启动游戏时的隐藏状态恢复窗口（由大屏壳在 EDT 调用）。 */
    void restoreWindow() {
        if (closed) {
            return;
        }
        setVisible(true);
        toFront();
        if (browser != null) {
            try {
                browser.setFocus(true);
            } catch (RuntimeException ignored) {
                // 浏览器可能正在关闭
            }
        }
    }

    /** 关闭大屏窗口并释放浏览器（可在任意线程调用）。 */
    void requestClose() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::requestClose);
            return;
        }
        if (closed) {
            return;
        }
        closed = true;
        try {
            if (browser != null) {
                browser.close(true);
            }
        } catch (RuntimeException | Error e) {
            Log.warn("关闭大屏浏览器失败: " + describe(e));
        }
        browser = null;
        try {
            if (router != null) {
                router.dispose();
            }
        } catch (RuntimeException | Error ignored) {
            // 路由释放失败不影响窗口关闭
        }
        router = null;
        try {
            if (client != null) {
                client.dispose();
            }
        } catch (RuntimeException | Error ignored) {
            // 客户端释放失败不影响窗口关闭
        }
        client = null;
        dispose();
        if (onClosed != null) {
            onClosed.run();
        }
    }

    // ------------------------------------------------------------------ cefQuery 桥

    /** 处理前端的 {@code cefQuery} 请求：exit / toggleFullscreen / status。 */
    private final class ShellQueryHandler extends CefMessageRouterHandlerAdapter {
        @Override
        public boolean onQuery(CefBrowser b, CefFrame frame, long queryId, String request, boolean persistent,
                               CefQueryCallback callback) {
            String action;
            try {
                JsonNode node = MAPPER.readTree(request == null || request.isBlank() ? "{}" : request);
                action = node != null && node.hasNonNull("action") ? node.get("action").asText("") : "";
            } catch (Exception e) {
                callback.failure(400, "invalid request");
                return true;
            }
            switch (action) {
                case "exit":
                    callback.success("{\"ok\":true}");
                    SwingUtilities.invokeLater(BigScreenWindow.this::requestClose);
                    return true;
                case "toggleFullscreen":
                    callback.success("{\"ok\":true}");
                    SwingUtilities.invokeLater(BigScreenWindow.this::toggleFullscreen);
                    return true;
                case "status":
                    callback.success("{\"ok\":true,\"fullscreen\":" + fullscreen + ",\"visible\":" + isVisible() + "}");
                    return true;
                default:
                    callback.failure(404, "unknown action: " + action);
                    return true;
            }
        }
    }

    // ------------------------------------------------------------------ 下载（导出配置等）

    private final class DownloadHandler implements CefDownloadHandler {
        @Override
        public boolean onBeforeDownload(CefBrowser b, CefDownloadItem item, String suggestedName,
                                        CefBeforeDownloadCallback callback) {
            Path dir = defaultDownloadDir();
            String name = suggestedName;
            if (name == null || name.isBlank()) {
                name = item != null ? item.getSuggestedFileName() : null;
            }
            Path target = uniqueFile(dir, sanitizeFileName(name));
            try {
                Files.createDirectories(dir);
            } catch (Exception ignored) {
                // 目录已存在或无权限时由 CEF 自行报错
            }
            callback.Continue(target.toString(), false);
            Log.info("大屏下载文件: " + target);
            return true;
        }

        @Override
        public void onDownloadUpdated(CefBrowser b, CefDownloadItem item, CefDownloadItemCallback callback) {
            if (item != null && item.isComplete()) {
                Log.info("大屏下载完成: " + item.getFullPath());
            }
        }
    }

    static Path defaultDownloadDir() {
        try {
            Path home = Paths.get(System.getProperty("user.home", ""));
            Path downloads = home.resolve("Downloads");
            return Files.isDirectory(downloads) ? downloads : home;
        } catch (RuntimeException e) {
            return Paths.get("").toAbsolutePath();
        }
    }

    /** 清理 CEF 建议的文件名：去掉路径与 Windows 非法字符，空名回退为 download.bin。 */
    static String sanitizeFileName(String name) {
        if (name == null) {
            return "download.bin";
        }
        String base = name.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (c < 0x20 || "<>:\"|?*".indexOf(c) >= 0) {
                continue;
            }
            sb.append(c);
        }
        String cleaned = sb.toString().trim();
        while (cleaned.endsWith(".") || cleaned.endsWith(" ")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "download.bin";
        }
        return cleaned;
    }

    /** 目标文件已存在时追加「 (1)」「 (2)」等后缀，避免覆盖已有下载。 */
    static Path uniqueFile(Path dir, String fileName) {
        Path candidate = dir.resolve(fileName);
        if (!Files.exists(candidate)) {
            return candidate;
        }
        String stem = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            stem = fileName.substring(0, dot);
            ext = fileName.substring(dot);
        }
        for (int i = 1; i < 10000; i++) {
            Path p = dir.resolve(stem + " (" + i + ")" + ext);
            if (!Files.exists(p)) {
                return p;
            }
        }
        return candidate;
    }

    private static String describe(Throwable t) {
        if (t == null) {
            return "未知错误";
        }
        String message = t.getMessage();
        return message == null || message.isBlank() ? t.getClass().getSimpleName() : message;
    }
}

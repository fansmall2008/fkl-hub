package com.gamelist.guardian.gamemode;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.ui.UiServer;
import com.gamelist.guardian.Log;
import com.gamelist.guardian.bigscreen.CefRuntime;
import com.gamelist.guardian.ui.Icons;
import org.cef.CefApp;
import org.cef.CefClient;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.browser.CefMessageRouter;
import org.cef.callback.CefQueryCallback;
import org.cef.handler.CefLifeSpanHandlerAdapter;
import org.cef.handler.CefMessageRouterHandlerAdapter;

import javax.swing.BorderFactory;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Frame;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 本机「游戏模式」窗口：用 JCEF（内嵌 Chromium）以普通桌面窗口（标题栏、可缩放、可最小化）
 * 加载 hub-agent 回环 UI 的 {@code /gamemode.html}。
 *
 * <p>与无边框的大屏窗口不同，游戏模式是常规窗口：窗口位置/尺寸保存在
 * {@code <home>/gamemode-window.json}，下次打开时恢复（若已移出屏幕则回退默认居中 1280×820）。
 * 前端通过 {@code cefQuery} 桥（{@code exit} / {@code minimize} / {@code openSettings} / {@code status}）
 * 控制窗口。启动游戏不会隐藏本窗口（窗口内展示进度与运行态）。</p>
 */
final class GameModeWindow extends JFrame {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Color COLOR_BG = new Color(0x0D0F16);
    private static final String WINDOW_STATE_FILE = "gamemode-window.json";
    private static final int DEFAULT_WIDTH = 1280;
    private static final int DEFAULT_HEIGHT = 820;

    private final HubAgent hub;
    private final UiServer server;
    private final Runnable onClosed;
    private final Consumer<Throwable> onFailed;
    private final Runnable openSettings;
    private final JLabel loadingLabel = new JLabel("正在启动游戏模式…", SwingConstants.CENTER);

    private CefClient client;
    private CefBrowser browser;
    private CefMessageRouter router;
    private volatile boolean closed;
    private Rectangle lastNormalBounds;

    GameModeWindow(HubAgent hub, UiServer server, Runnable onClosed, Consumer<Throwable> onFailed,
                   Runnable openSettings) {
        super("fkl-hub 游戏模式");
        this.hub = hub;
        this.server = server;
        this.onClosed = onClosed;
        this.onFailed = onFailed;
        this.openSettings = openSettings;
        setIconImage(Icons.loadImage(64));
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(1000, 640));
        setBackground(COLOR_BG);
        buildLoadingPanel();
        applyInitialBounds();
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                rememberNormalBounds();
            }

            @Override
            public void componentMoved(ComponentEvent e) {
                rememberNormalBounds();
            }
        });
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
        Thread thread = new Thread(this::initCef, "fkl-hub-gamemode-jcef-init");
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
            Log.warn("JCEF 初始化失败（游戏模式）: " + describe(t));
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
            router.addHandler(new WindowQueryHandler(), true);
            client.addLifeSpanHandler(new CefLifeSpanHandlerAdapter() {
                @Override
                public boolean onBeforePopup(CefBrowser b, CefFrame frame, String targetUrl, String targetFrameName) {
                    Log.info("游戏模式拦截新窗口: " + targetUrl);
                    return true;
                }

                @Override
                public void onBeforeClose(CefBrowser b) {
                    Log.info("游戏模式浏览器已关闭");
                }
            });
            browser = client.createBrowser(server.pageUrl("/gamemode.html"), false, false);
            Component ui = browser.getUIComponent();
            getContentPane().removeAll();
            getContentPane().setLayout(new BorderLayout());
            getContentPane().add(ui, BorderLayout.CENTER);
            getContentPane().revalidate();
            getContentPane().repaint();
            browser.setFocus(true);
            Log.info("游戏模式页面已加载: " + server.baseUrl() + "/gamemode.html");
        } catch (Throwable t) {
            Log.warn("创建 JCEF 浏览器失败（游戏模式）: " + describe(t));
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

    // ------------------------------------------------------------------ 窗口位置 / 尺寸记忆

    private Path windowStateFile() {
        try {
            Path home = hub.paths().home();
            return home == null ? null : home.resolve(WINDOW_STATE_FILE);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void applyInitialBounds() {
        Rectangle screen = screenBounds();
        Rectangle saved = null;
        boolean savedMaximized = false;
        Path file = windowStateFile();
        if (file != null && Files.isRegularFile(file)) {
            try {
                JsonNode node = MAPPER.readTree(file.toFile());
                if (node != null && node.hasNonNull("width") && node.hasNonNull("height")) {
                    Rectangle r = new Rectangle(
                            node.path("x").asInt(screen.x),
                            node.path("y").asInt(screen.y),
                            node.path("width").asInt(DEFAULT_WIDTH),
                            node.path("height").asInt(DEFAULT_HEIGHT));
                    Rectangle visible = r.intersection(screen);
                    if (r.width >= 600 && r.height >= 400 && visible.width >= 200 && visible.height >= 150) {
                        saved = r;
                        savedMaximized = node.path("maximized").asBoolean(false);
                    }
                }
            } catch (Exception e) {
                Log.warn("读取游戏模式窗口位置失败: " + e.getMessage());
            }
        }
        if (saved != null) {
            setBounds(saved);
            lastNormalBounds = saved;
            if (savedMaximized) {
                setExtendedState(getExtendedState() | Frame.MAXIMIZED_BOTH);
            }
        } else {
            Rectangle def = defaultBounds(screen);
            setBounds(def);
            lastNormalBounds = def;
        }
    }

    private void rememberNormalBounds() {
        if ((getExtendedState() & Frame.MAXIMIZED_BOTH) != 0) {
            return;
        }
        Rectangle b = getBounds();
        if (b.width > 0 && b.height > 0) {
            lastNormalBounds = b;
        }
    }

    private void saveWindowState() {
        Path file = windowStateFile();
        if (file == null) {
            return;
        }
        try {
            boolean maximized = (getExtendedState() & Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH;
            Rectangle r = (maximized && lastNormalBounds != null) ? lastNormalBounds : getBounds();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("x", r.x);
            data.put("y", r.y);
            data.put("width", r.width);
            data.put("height", r.height);
            data.put("maximized", maximized);
            Files.createDirectories(file.getParent());
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), data);
        } catch (Exception e) {
            Log.warn("保存游戏模式窗口位置失败: " + e.getMessage());
        }
    }

    private static GraphicsConfiguration targetConfiguration() {
        try {
            return GraphicsEnvironment.getLocalGraphicsEnvironment()
                    .getDefaultScreenDevice().getDefaultConfiguration();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Rectangle screenBounds() {
        GraphicsConfiguration gc = targetConfiguration();
        return gc != null ? gc.getBounds() : new Rectangle(0, 0, 1920, 1080);
    }

    /** 默认窗口尺寸：1280×820 居中，屏幕较小时留出边距。 */
    static Rectangle defaultBounds(Rectangle screen) {
        int w = Math.min(DEFAULT_WIDTH, Math.max(640, screen.width - 80));
        int h = Math.min(DEFAULT_HEIGHT, Math.max(420, screen.height - 80));
        int x = screen.x + (screen.width - w) / 2;
        int y = screen.y + (screen.height - h) / 2;
        return new Rectangle(x, y, w, h);
    }

    // ------------------------------------------------------------------ 恢复 / 关闭

    /** 从最小化或后台状态恢复并置前（由游戏模式壳在 EDT 调用）。 */
    void restoreWindow() {
        if (closed) {
            return;
        }
        setVisible(true);
        int state = getExtendedState();
        if ((state & Frame.ICONIFIED) != 0) {
            setExtendedState(state & ~Frame.ICONIFIED);
        }
        toFront();
        requestFocus();
        if (browser != null) {
            try {
                browser.setFocus(true);
            } catch (RuntimeException ignored) {
                // 浏览器可能正在关闭
            }
        }
    }

    /** 关闭游戏模式窗口并释放浏览器（可在任意线程调用）。 */
    void requestClose() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::requestClose);
            return;
        }
        if (closed) {
            return;
        }
        closed = true;
        saveWindowState();
        try {
            if (browser != null) {
                browser.close(true);
            }
        } catch (RuntimeException | Error e) {
            Log.warn("关闭游戏模式浏览器失败: " + describe(e));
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

    /** 处理前端的 {@code cefQuery} 请求：exit / minimize / openSettings / status。 */
    private final class WindowQueryHandler extends CefMessageRouterHandlerAdapter {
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
                    SwingUtilities.invokeLater(GameModeWindow.this::requestClose);
                    return true;
                case "minimize":
                    callback.success("{\"ok\":true}");
                    SwingUtilities.invokeLater(() -> setExtendedState(getExtendedState() | Frame.ICONIFIED));
                    return true;
                case "openSettings":
                    callback.success("{\"ok\":true}");
                    if (openSettings != null) {
                        SwingUtilities.invokeLater(openSettings);
                    }
                    return true;
                case "status":
                    callback.success("{\"ok\":true,\"visible\":" + isVisible() + "}");
                    return true;
                default:
                    callback.failure(404, "unknown action: " + action);
                    return true;
            }
        }
    }

    private static String describe(Throwable t) {
        if (t == null) {
            return "未知错误";
        }
        String message = t.getMessage();
        return message == null || message.isBlank() ? t.getClass().getSimpleName() : message;
    }
}

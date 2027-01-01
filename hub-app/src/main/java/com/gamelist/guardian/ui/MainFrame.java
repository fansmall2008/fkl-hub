package com.gamelist.guardian.ui;

import com.fkl.hub.agent.HubAgent;
import com.fkl.hub.agent.fk.FkAgentLink;
import com.fkl.hub.agent.launch.LaunchManager;
import com.gamelist.guardian.GuardianApp;
import com.gamelist.guardian.Log;
import com.gamelist.guardian.bigscreen.BigScreenShell;
import com.gamelist.guardian.core.FkState;
import com.gamelist.guardian.core.FkStatus;
import com.gamelist.guardian.core.GuardianConfig;
import com.gamelist.guardian.core.LogTailer;
import com.gamelist.guardian.core.ProcessManager;
import com.gamelist.guardian.gamemode.GameModeShell;
import com.gamelist.guardian.i18n.I18n;
import com.gamelist.guardian.update.UpdateService;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Frame;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.RoundRectangle2D;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 主窗口（fkl-hub）：
 * 1) 顶部栏：应用名 / 版本胶囊 / 检查更新入口；
 * 2) 状态大区：FK 状态、探活与提示消息、快捷操作（打开首页 / 重启 / 运行日志 / 数据目录）、
 *    六个运行指标（PID / 端口 / 运行时长 / 探活 / Agent / 当前游戏）、FK 程序与数据目录；
 * 3) 四张功能卡片：Frontend-Killer（启动 / 关闭）、游戏模式、大屏幕模式、设置；
 * 4) 底部可展开的日志抽屉与状态栏。
 * 关窗口默认缩到托盘继续守护；通过托盘「退出守护」或窗口退出时询问是否同时停止 FK。
 * 界面文案全部走 {@link I18n}，切换语言后 {@link #applyLanguage()} 重建界面并刷新托盘。
 */
public class MainFrame extends JFrame {

    private static final Pattern LOG_LINE = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?)(.*)$");
    private static final Set<String> LOG_LEVELS = Set.of("ERROR", "WARN", "WARNING", "INFO", "DEBUG", "TRACE", "FATAL");

    private final ProcessManager manager;
    private final GuardianConfig config;
    private final Path home;
    private final HubAgent hub;
    private final BigScreenShell bigScreenShell;
    private final GameModeShell gameModeShell;
    private final UpdateService updateService;

    private TrayManager trayManager;

    // ---- 自绘组件（rebuildUi 时重建，切换语言/状态刷新共用） ----
    private HeroPanel heroPanel;
    private UiWidgets.StatusDot statusDot;
    private JLabel stateLabel;
    private UiWidgets.Pill statusTag;
    private UiWidgets.ElidedLabel messageLabel;
    private UiWidgets.ElidedLabel fkPathChip;
    private UiWidgets.ElidedLabel dataPathChip;
    private UiWidgets.PillButton homeButton;
    private UiWidgets.PillButton restartButton;
    private UiWidgets.PillButton logsButton;
    private UiWidgets.PillButton dataDirButton;
    private UiWidgets.MetricTile pidTile;
    private UiWidgets.MetricTile portTile;
    private UiWidgets.MetricTile uptimeTile;
    private UiWidgets.MetricTile healthTile;
    private UiWidgets.MetricTile agentTile;
    private UiWidgets.MetricTile gameTile;
    private UiWidgets.Pill fkCardPill;
    private UiWidgets.PillButton startButton;
    private UiWidgets.PillButton stopButton;
    private UiWidgets.PillButton checkUpdateLink;
    private JPanel drawerWrap;
    private UiWidgets.ElidedLabel drawerSubLabel;
    private UiWidgets.PillButton copyButton;
    private JTextPane logPane;
    private JScrollPane logScroll;

    // ---- 运行状态 ----
    private boolean logDrawerOpen = false;
    private int savedHeightOnDrawer = -1;
    private String lastLogText = "";
    private boolean trayHintShown = false;
    private int tickCounter = 0;
    private boolean updateAvailable = false;

    private Path cachedVersionJar;
    private long cachedVersionModified = -1;
    private String cachedVersion = "";

    public MainFrame(ProcessManager manager, GuardianConfig config, Path home, HubAgent hub) {
        super(I18n.t("main.title"));
        this.manager = manager;
        this.config = config;
        this.home = home;
        this.hub = hub;
        this.bigScreenShell = new BigScreenShell(hub, this::showFromTray);
        this.gameModeShell = new GameModeShell(hub, this::showFromTray, this::openEnvironmentSettings);
        this.updateService = new UpdateService(config, manager, home);

        setIconImage(Icons.loadImage(64));
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(980, 620));
        setSize(1140, 660);
        setLocationRelativeTo(null);
        getContentPane().setBackground(UiTheme.BG);

        rebuildUi();

        manager.addListener(status -> SwingUtilities.invokeLater(this::updateStatusView));
        hub.fkLink().addListener(status -> SwingUtilities.invokeLater(this::updateStatusView));
        hub.launchManager().addListener(status -> SwingUtilities.invokeLater(this::updateStatusView));
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                handleCloseRequest();
            }
        });

        Timer timer = new Timer(1000, e -> onTick());
        timer.setRepeats(true);
        timer.start();
    }

    public void setTrayManager(TrayManager trayManager) {
        this.trayManager = trayManager;
    }

    /** 界面语言切换后重建整个主窗口并刷新托盘提示（可在任意线程调用）。 */
    public void applyLanguage() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::applyLanguage);
            return;
        }
        setTitle(I18n.t("main.title"));
        rebuildUi();
        if (trayManager != null) {
            trayManager.refresh();
        }
    }

    // ------------------------------------------------------------------ 界面构建

    private void rebuildUi() {
        lastLogText = "";
        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(UiTheme.BG);
        root.add(buildHeader(), BorderLayout.NORTH);
        root.add(buildContent(), BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout());
        south.setOpaque(false);
        south.add(buildDrawerWrap(), BorderLayout.NORTH);
        south.add(buildStatusBar(), BorderLayout.SOUTH);
        root.add(south, BorderLayout.SOUTH);

        setContentPane(root);
        bindActions();
        updateStatusView();
        if (logDrawerOpen) {
            refreshLog(true);
        }
        revalidate();
        repaint();
    }

    private JPanel buildHeader() {
        UiWidgets.SurfacePanel header = new UiWidgets.SurfacePanel(new BorderLayout()) {
            @Override
            protected void paintSurface(Graphics2D g, int w, int h) {
                g.setPaint(UiTheme.linear(0, 0, UiTheme.HEADER_TOP, 0, h, UiTheme.HEADER_BOTTOM));
                g.fillRect(0, 0, w, h);
                g.setColor(UiTheme.alpha(Color.WHITE, .06));
                g.fillRect(0, h - 1, w, 1);
            }
        };
        header.setPreferredSize(new Dimension(0, 48));

        JLabel logo = new JLabel(new ImageIcon(Icons.loadImage(22)));
        JLabel appName = new JLabel(I18n.t("main.header.appName"));
        appName.setFont(UiTheme.font(Font.BOLD, 13.5f));
        appName.setForeground(new Color(0xe4eaf2));
        UiWidgets.Pill verPill = new UiWidgets.Pill(UiWidgets.Pill.Variant.VERSION, false);
        verPill.setContent(I18n.t("main.header.version", GuardianApp.VERSION), UiWidgets.Pill.Variant.VERSION, false);
        JPanel left = hbox(10, logo, appName, verPill);
        left.setBorder(new EmptyBorder(0, 16, 0, 0));

        checkUpdateLink = new UiWidgets.PillButton(
                I18n.t(updateAvailable ? "main.header.updateAvailable" : "main.header.checkUpdate"),
                UiWidgets.PillButton.Style.LINK);
        JPanel right = hbox(6, checkUpdateLink);
        right.setBorder(new EmptyBorder(0, 0, 0, 12));

        header.add(left, BorderLayout.WEST);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    private JPanel buildContent() {
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setOpaque(false);
        content.setBorder(new EmptyBorder(16, 18, 12, 18));

        JPanel hero = buildHero();
        hero.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(hero);
        content.add(Box.createVerticalStrut(14));

        JPanel cards = buildCards();
        cards.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(cards);
        content.add(Box.createVerticalGlue());
        return content;
    }

    private JPanel buildHero() {
        heroPanel = new HeroPanel();
        heroPanel.setBorder(new EmptyBorder(18, 24, 14, 24));

        // ---- 第一行：状态 + 快捷操作 ----
        statusDot = new UiWidgets.StatusDot(17, true);
        stateLabel = new JLabel();
        stateLabel.setFont(UiTheme.font(Font.BOLD, 32f));
        stateLabel.setForeground(UiTheme.TEXT_STRONG);
        statusTag = new UiWidgets.Pill(UiWidgets.Pill.Variant.NEUTRAL, true);
        JPanel statusLine = hbox(10, statusDot, stateLabel, statusTag);
        statusLine.setAlignmentX(Component.LEFT_ALIGNMENT);

        messageLabel = new UiWidgets.ElidedLabel();
        messageLabel.setFont(UiTheme.font(Font.PLAIN, 13f));
        messageLabel.setForeground(new Color(0x8fa1b5));
        messageLabel.setBorder(new EmptyBorder(8, 30, 0, 0));
        messageLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel heroLeft = new JPanel();
        heroLeft.setLayout(new BoxLayout(heroLeft, BoxLayout.Y_AXIS));
        heroLeft.setOpaque(false);
        heroLeft.add(statusLine);
        heroLeft.add(messageLabel);

        homeButton = new UiWidgets.PillButton(I18n.t("main.action.home"), UiWidgets.PillButton.Style.GHOST_PRIMARY);
        restartButton = new UiWidgets.PillButton(I18n.t("main.action.restart"), UiWidgets.PillButton.Style.GHOST);
        logsButton = new UiWidgets.PillButton(I18n.t("main.action.logs"),
                logDrawerOpen ? UiWidgets.PillButton.Style.GHOST_ACTIVE : UiWidgets.PillButton.Style.GHOST);
        dataDirButton = new UiWidgets.PillButton(I18n.t("main.action.dataDir"), UiWidgets.PillButton.Style.GHOST);
        JPanel actionRow = hbox(8, homeButton, restartButton, logsButton, dataDirButton);
        JPanel actionsWrap = new JPanel(new BorderLayout());
        actionsWrap.setOpaque(false);
        actionsWrap.setBorder(new EmptyBorder(4, 0, 0, 0));
        actionsWrap.add(actionRow, BorderLayout.NORTH);

        JPanel heroTop = new JPanel(new BorderLayout(16, 0));
        heroTop.setOpaque(false);
        heroTop.add(heroLeft, BorderLayout.CENTER);
        heroTop.add(actionsWrap, BorderLayout.EAST);

        // ---- 第二行：运行指标 ----
        pidTile = new UiWidgets.MetricTile(I18n.t("main.metric.pid"));
        portTile = new UiWidgets.MetricTile(I18n.t("main.metric.port"));
        uptimeTile = new UiWidgets.MetricTile(I18n.t("main.metric.uptime"));
        healthTile = new UiWidgets.MetricTile(I18n.t("main.metric.health"));
        agentTile = new UiWidgets.MetricTile(I18n.t("main.metric.agent"));
        gameTile = new UiWidgets.MetricTile(I18n.t("main.metric.game"));
        UiWidgets.MetricTile[] tiles = {pidTile, portTile, uptimeTile, healthTile, agentTile, gameTile};
        double[] weights = {1.0, 0.9, 1.15, 0.95, 1.05, 1.05};
        JPanel metrics = new JPanel(new GridBagLayout());
        metrics.setOpaque(false);
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridy = 0;
        gc.fill = GridBagConstraints.BOTH;
        gc.weighty = 1;
        for (int i = 0; i < tiles.length; i++) {
            gc.gridx = i;
            gc.weightx = weights[i];
            gc.insets = new Insets(0, i == 0 ? 0 : 5, 0, i == tiles.length - 1 ? 0 : 5);
            metrics.add(tiles[i], gc);
        }

        // ---- 第三行：FK 程序与数据目录 ----
        fkPathChip = new UiWidgets.ElidedLabel();
        fkPathChip.setFont(UiTheme.font(Font.PLAIN, 11.5f));
        fkPathChip.setForeground(new Color(0x97aabf));
        fkPathChip.setPill(UiTheme.alpha(Color.WHITE, .045), null, 6f);
        fkPathChip.setBorder(new EmptyBorder(3, 8, 3, 8));
        fkPathChip.setMiddleElide(true);

        dataPathChip = new UiWidgets.ElidedLabel();
        dataPathChip.setFont(UiTheme.font(Font.PLAIN, 11.5f));
        dataPathChip.setForeground(new Color(0x97aabf));
        dataPathChip.setPill(UiTheme.alpha(Color.WHITE, .045), null, 6f);
        dataPathChip.setBorder(new EmptyBorder(3, 8, 3, 8));
        dataPathChip.setMiddleElide(true);

        JPanel heroFoot = new JPanel(new GridLayout(1, 2, 18, 0));
        heroFoot.setOpaque(false);
        heroFoot.add(footBlock("main.foot.fkProgram", fkPathChip));
        heroFoot.add(footBlock("main.foot.dataDir", dataPathChip));

        heroPanel.add(heroTop, BorderLayout.NORTH);
        heroPanel.add(metrics, BorderLayout.CENTER);
        heroPanel.add(heroFoot, BorderLayout.SOUTH);
        return heroPanel;
    }

    private JPanel footBlock(String key, UiWidgets.ElidedLabel chip) {
        JPanel block = new JPanel(new BorderLayout(8, 0));
        block.setOpaque(false);
        JLabel keyLabel = new JLabel(I18n.t(key));
        keyLabel.setFont(UiTheme.font(Font.PLAIN, 12f));
        keyLabel.setForeground(new Color(0x6d7f94));
        block.add(keyLabel, BorderLayout.WEST);
        block.add(chip, BorderLayout.CENTER);
        return block;
    }

    private JPanel buildCards() {
        JPanel cards = new JPanel(new GridLayout(1, 4, 14, 0));
        cards.setOpaque(false);
        cards.add(buildFkCard());
        cards.add(buildNavCard(UiWidgets.IconBadge.Kind.GAME, "main.card.gm.title", "main.card.gm.sub",
                "main.card.enter", this::openGameMode));
        cards.add(buildNavCard(UiWidgets.IconBadge.Kind.BIGSCREEN, "main.card.bs.title", "main.card.bs.sub",
                "main.card.enter", this::openBigScreen));
        cards.add(buildNavCard(UiWidgets.IconBadge.Kind.SETTINGS, "main.card.settings.title",
                "main.card.settings.sub", "main.card.settings.go", () -> openSettings(0)));
        cards.setPreferredSize(new Dimension(0, 204));
        cards.setMaximumSize(new Dimension(Integer.MAX_VALUE, 204));
        return cards;
    }

    private UiWidgets.CardPanel buildFkCard() {
        UiWidgets.CardPanel card = new UiWidgets.CardPanel();
        card.setBorder(new EmptyBorder(16, 18, 16, 18));

        fkCardPill = new UiWidgets.Pill(UiWidgets.Pill.Variant.NEUTRAL, true);
        fkCardPill.setContent(I18n.t("main.card.fk.pillOff"), UiWidgets.Pill.Variant.NEUTRAL, true);
        JPanel pillWrap = new JPanel(new BorderLayout());
        pillWrap.setOpaque(false);
        pillWrap.setBorder(new EmptyBorder(2, 0, 0, 0));
        pillWrap.add(fkCardPill, BorderLayout.EAST);
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.add(new UiWidgets.IconBadge(UiWidgets.IconBadge.Kind.FK), BorderLayout.WEST);
        top.add(pillWrap, BorderLayout.EAST);

        JPanel text = cardText("main.card.fk.title", "main.card.fk.sub");

        startButton = new UiWidgets.PillButton(I18n.t("main.card.fk.start"), UiWidgets.PillButton.Style.BTN_START);
        stopButton = new UiWidgets.PillButton(I18n.t("main.card.fk.stop"), UiWidgets.PillButton.Style.BTN_STOP);
        JPanel bottom = hbox(8, startButton, stopButton);
        bottom.setBorder(new EmptyBorder(10, 0, 0, 0));

        card.add(top, BorderLayout.NORTH);
        card.add(text, BorderLayout.CENTER);
        card.add(bottom, BorderLayout.SOUTH);
        return card;
    }

    private UiWidgets.CardPanel buildNavCard(UiWidgets.IconBadge.Kind kind, String titleKey, String subKey,
                                            String goKey, Runnable action) {
        UiWidgets.CardPanel card = new UiWidgets.CardPanel();
        card.setBorder(new EmptyBorder(16, 18, 16, 18));

        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.add(new UiWidgets.IconBadge(kind), BorderLayout.WEST);

        JPanel text = cardText(titleKey, subKey);

        JLabel go = new JLabel(I18n.t(goKey));
        go.setFont(UiTheme.font(Font.PLAIN, 12f));
        go.setForeground(new Color(0x8ea0b4));
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setOpaque(false);
        bottom.setBorder(new EmptyBorder(10, 0, 0, 0));
        bottom.add(go, BorderLayout.WEST);
        bottom.add(new UiWidgets.ArrowBadge(), BorderLayout.EAST);

        card.add(top, BorderLayout.NORTH);
        card.add(text, BorderLayout.CENTER);
        card.add(bottom, BorderLayout.SOUTH);
        UiWidgets.bindCardClick(card, action);
        return card;
    }

    private JPanel cardText(String titleKey, String subKey) {
        JPanel text = new JPanel();
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        text.setOpaque(false);
        text.setBorder(new EmptyBorder(12, 0, 0, 0));
        JLabel title = new JLabel(I18n.t(titleKey));
        title.setFont(UiTheme.font(Font.BOLD, 18f));
        title.setForeground(new Color(0xf1f5f9));
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel sub = new JLabel(I18n.t(subKey));
        sub.setFont(UiTheme.font(Font.PLAIN, 12.5f));
        sub.setForeground(new Color(0x8597ab));
        sub.setAlignmentX(Component.LEFT_ALIGNMENT);
        text.add(title);
        text.add(Box.createVerticalStrut(3));
        text.add(sub);
        return text;
    }

    private JPanel buildDrawerWrap() {
        UiWidgets.SurfacePanel drawer = new UiWidgets.SurfacePanel(new BorderLayout()) {
            @Override
            protected void paintSurface(Graphics2D g, int w, int h) {
                RoundRectangle2D shape = UiTheme.roundRect(0.5f, 0.5f, w - 1f, h - 1f, 14f);
                g.setColor(UiTheme.DRAWER_BG);
                g.fill(shape);
                g.setColor(UiTheme.alpha(Color.WHITE, .09));
                g.setStroke(new BasicStroke(1f));
                g.draw(shape);
            }
        };

        // ---- 抽屉标题栏 ----
        UiWidgets.SurfacePanel header = new UiWidgets.SurfacePanel(new BorderLayout(10, 0)) {
            @Override
            protected void paintSurface(Graphics2D g, int w, int h) {
                // 顶部圆角、底部直角：向下多画一段，覆盖到标题栏底边
                RoundRectangle2D shape = UiTheme.roundRect(0.5f, 0.5f, w - 1f, h + 24f, 14f);
                g.setColor(UiTheme.DRAWER_HEAD);
                g.fill(shape);
                g.setColor(UiTheme.alpha(Color.WHITE, .06));
                g.fillRect(0, h - 1, w, 1);
            }
        };
        header.setBorder(new EmptyBorder(9, 14, 9, 10));

        JLabel title = new JLabel(I18n.t("main.drawer.title"));
        title.setFont(UiTheme.font(Font.BOLD, 13f));
        title.setForeground(new Color(0xdbe4ee));
        JPanel titleGroup = hbox(6, new UiWidgets.DrawerIcon(), title);

        drawerSubLabel = new UiWidgets.ElidedLabel();
        drawerSubLabel.setFont(UiTheme.font(Font.PLAIN, 11.5f));
        drawerSubLabel.setForeground(new Color(0x6c7e93));
        drawerSubLabel.setBorder(new EmptyBorder(0, 10, 0, 0));

        JPanel titleWrap = new JPanel(new BorderLayout());
        titleWrap.setOpaque(false);
        titleWrap.add(titleGroup, BorderLayout.WEST);
        titleWrap.add(drawerSubLabel, BorderLayout.CENTER);

        copyButton = new UiWidgets.PillButton(I18n.t("main.drawer.copy"), UiWidgets.PillButton.Style.MINI);
        UiWidgets.PillButton openDirButton = new UiWidgets.PillButton(I18n.t("main.drawer.openDir"),
                UiWidgets.PillButton.Style.MINI);
        UiWidgets.PillButton collapseButton = new UiWidgets.PillButton(I18n.t("main.drawer.collapse"),
                UiWidgets.PillButton.Style.MINI_STRONG);
        openDirButton.addActionListener(e -> openLogs());
        collapseButton.addActionListener(e -> setLogDrawerOpen(false));
        copyButton.addActionListener(e -> copyLog());

        header.add(titleWrap, BorderLayout.CENTER);
        header.add(hbox(6, copyButton, openDirButton, collapseButton), BorderLayout.EAST);

        // ---- 日志正文 ----
        logPane = new JTextPane();
        logPane.setEditable(false);
        logPane.setBackground(UiTheme.DRAWER_BG);
        logPane.setForeground(UiTheme.LOG_TEXT);
        logPane.setCaretColor(UiTheme.GREEN_BRIGHT);
        logPane.setSelectionColor(new Color(0x1e2a3a));
        logPane.setSelectedTextColor(UiTheme.TEXT);
        logPane.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12).deriveFont(11.5f));
        logPane.setMargin(new Insets(10, 14, 12, 14));
        if (logPane.getCaret() != null) {
            logPane.getCaret().setBlinkRate(0);
        }

        logScroll = new JScrollPane(logPane);
        logScroll.setBorder(null);
        logScroll.setOpaque(false);
        logScroll.getViewport().setOpaque(false);
        logScroll.getViewport().setBackground(UiTheme.DRAWER_BG);
        logScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        logScroll.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        logScroll.getVerticalScrollBar().setUI(new UiWidgets.DarkScrollBarUI());
        logScroll.getVerticalScrollBar().setUnitIncrement(16);
        logScroll.getVerticalScrollBar().setOpaque(false);
        logScroll.setPreferredSize(new Dimension(0, 210));

        drawer.add(header, BorderLayout.NORTH);
        drawer.add(logScroll, BorderLayout.CENTER);

        drawerWrap = new JPanel(new BorderLayout());
        drawerWrap.setOpaque(false);
        drawerWrap.setBorder(new EmptyBorder(0, 18, 12, 18));
        drawerWrap.add(drawer, BorderLayout.CENTER);
        drawerWrap.setVisible(logDrawerOpen);
        return drawerWrap;
    }

    private JPanel buildStatusBar() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBackground(UiTheme.STATUS_BAR_BG);
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, UiTheme.alpha(Color.WHITE, .06)),
                new EmptyBorder(7, 20, 7, 20)));

        JLabel liveText = new JLabel(I18n.t("main.statusbar.guard"));
        liveText.setFont(UiTheme.font(Font.PLAIN, 11.5f));
        liveText.setForeground(UiTheme.RUNNING_LIGHT);
        bar.add(hbox(6, new UiWidgets.LiveDot(), liveText), BorderLayout.WEST);

        JLabel right = new JLabel(I18n.t("main.statusbar.right", GuardianApp.VERSION));
        right.setFont(UiTheme.font(Font.PLAIN, 11.5f));
        right.setForeground(new Color(0x64758a));
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    /** 横向排列子组件的透明容器：子组件垂直居中、不参与纵向拉伸。 */
    private static JPanel hbox(int gap, Component... items) {
        JPanel panel = new JPanel() {
            @Override
            public Dimension getMaximumSize() {
                Dimension pref = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, pref.height);
            }
        };
        panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
        panel.setOpaque(false);
        for (int i = 0; i < items.length; i++) {
            if (i > 0) {
                panel.add(Box.createHorizontalStrut(gap));
            }
            if (items[i] instanceof JComponent jc) {
                jc.setAlignmentY(Component.CENTER_ALIGNMENT);
            }
            panel.add(items[i]);
        }
        return panel;
    }

    private void bindActions() {
        homeButton.addActionListener(e -> openPage("/"));
        restartButton.addActionListener(e -> manager.requestRestart());
        logsButton.addActionListener(e -> setLogDrawerOpen(!logDrawerOpen));
        dataDirButton.addActionListener(e -> openDataDir());
        startButton.addActionListener(e -> manager.requestStart());
        stopButton.addActionListener(e -> manager.requestStop());
        checkUpdateLink.addActionListener(e -> openUpdateDialog(null));
    }

    /** 状态大区底板：随 FK 状态变色，带左上角柔和光晕。 */
    private final class HeroPanel extends UiWidgets.SurfacePanel {

        private Color stateColor = UiTheme.SLATE;
        private boolean muted = true;

        HeroPanel() {
            super(new BorderLayout(0, 14));
        }

        void setStateColor(Color color, boolean muted) {
            Color c = color == null ? UiTheme.SLATE : color;
            if (c.equals(stateColor) && muted == this.muted) {
                return;
            }
            stateColor = c;
            this.muted = muted;
            repaint();
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        @Override
        protected void paintSurface(Graphics2D g, int w, int h) {
            RoundRectangle2D shape = UiTheme.roundRect(0.5f, 0.5f, w - 1f, h - 1f, 18f);
            g.setPaint(UiTheme.linear(0, 0, UiTheme.HERO_TOP, 0, h, UiTheme.HERO_BOTTOM));
            g.fill(shape);

            Shape oldClip = g.getClip();
            g.clip(shape);
            Color glow = muted ? UiTheme.SLATE : stateColor;
            float radius = Math.min(520f, Math.max(160f, w * 0.55f));
            g.setPaint(UiTheme.radial(w * 0.08f, 0f, radius, UiTheme.alpha(glow, muted ? .16 : .17)));
            g.fillRect(0, 0, w, h);
            g.setClip(oldClip);

            g.setColor(muted ? UiTheme.alpha(Color.WHITE, .10) : UiTheme.alpha(stateColor, .30));
            g.setStroke(new BasicStroke(1f));
            g.draw(shape);
        }
    }

    // ------------------------------------------------------------------ 状态刷新

    private void onTick() {
        tickCounter++;
        updateStatusView();
        if (tickCounter % 2 == 0) {
            refreshLog(false);
        }
    }

    private void updateStatusView() {
        if (stateLabel == null) {
            return;
        }
        FkStatus s = manager.status();

        Color color;
        boolean muted = false;
        switch (s.state) {
            case RUNNING -> color = s.healthy ? UiTheme.RUNNING : UiTheme.AMBER;
            case STARTING, STOPPING -> color = UiTheme.AMBER;
            case ERROR -> color = UiTheme.RED;
            default -> {
                color = UiTheme.SLATE;
                muted = true;
            }
        }
        if (heroPanel != null) {
            heroPanel.setStateColor(color, muted);
        }
        if (statusDot != null) {
            statusDot.setColor(color);
        }

        String stateText = s.adopted && s.state == FkState.RUNNING
                ? I18n.t("main.status.adopted") : s.state.getLabel();
        stateLabel.setText(stateText);
        if (s.state == FkState.STOPPED) {
            stateLabel.setForeground(UiTheme.TEXT_STOPPED);
        } else if (s.state == FkState.ERROR) {
            stateLabel.setForeground(UiTheme.RED_LIGHT);
        } else {
            stateLabel.setForeground(UiTheme.TEXT_STRONG);
        }

        String msg;
        if (s.state == FkState.RUNNING && s.healthy) {
            msg = I18n.t("main.msg.runningHealthy");
        } else if (s.state == FkState.RUNNING) {
            // 状态消息是生成时的语言快照，切换语言后按接管标志实时翻译，避免残留旧语言
            msg = I18n.t(s.adopted ? "proc.msg.runningAdoptedUnhealthy" : "proc.msg.runningUnhealthy");
        } else if (s.state == FkState.ERROR) {
            msg = I18n.t("main.msg.errorPrefix", nonBlank(s.message, s.state.getLabel()));
        } else if (s.state == FkState.STOPPED) {
            String m = s.message == null ? "" : s.message.trim();
            if (!m.isEmpty() && !isStopPlaceholder(m)) {
                msg = I18n.t("main.msg.errorPrefix", m);
            } else {
                msg = I18n.t("main.msg.stopped");
            }
        } else {
            msg = s.message == null ? "" : s.message;
        }
        messageLabel.setText(msg);
        messageLabel.setToolTipText(msg.isEmpty() ? null : msg);

        Path fkDir = manager.resolveFkDir();
        Path jar = fkDir != null ? manager.resolveFkJar(fkDir) : null;

        // 状态胶囊：FK 版本名 + 与状态匹配的颜色
        String tagText = "Frontend-Killer";
        if (jar != null) {
            String ver = fkVersionFor(jar);
            if (!ver.isBlank()) {
                tagText = I18n.t("main.tag.fkName", ver);
            }
        }
        UiWidgets.Pill.Variant tagVariant;
        switch (s.state) {
            case RUNNING -> tagVariant = s.healthy ? UiWidgets.Pill.Variant.OK : UiWidgets.Pill.Variant.WARN;
            case STARTING, STOPPING -> tagVariant = UiWidgets.Pill.Variant.WARN;
            case ERROR -> tagVariant = UiWidgets.Pill.Variant.ERROR;
            default -> tagVariant = UiWidgets.Pill.Variant.NEUTRAL;
        }
        statusTag.setContent(tagText, tagVariant, true);

        // ---- 运行指标 ----
        pidTile.setValue(s.pid > 0 ? String.valueOf(s.pid) : "—",
                s.pid > 0 ? UiTheme.METRIC_VALUE : UiTheme.TEXT_FAINT);
        portTile.setValue(s.port > 0 ? String.valueOf(s.port) : "—",
                s.port > 0 ? UiTheme.METRIC_VALUE : UiTheme.TEXT_FAINT);
        if (s.startedAt > 0 && (s.state == FkState.RUNNING || s.state == FkState.STOPPING)) {
            uptimeTile.setValue(formatDuration(System.currentTimeMillis() - s.startedAt), UiTheme.METRIC_VALUE);
        } else {
            uptimeTile.setValue("—", UiTheme.TEXT_FAINT);
        }
        if (s.healthy) {
            healthTile.setValue(I18n.t("main.health.ok"), UiTheme.GREEN_BRIGHT);
        } else if (s.state == FkState.RUNNING) {
            healthTile.setValue(I18n.t("main.health.unresponsive"), UiTheme.AMBER_LIGHT);
        } else {
            healthTile.setValue("—", UiTheme.TEXT_FAINT);
        }

        FkAgentLink.Status fk = hub.fkLink().status();
        agentTile.setValue(AgentTexts.fkStatusMetric(fk), agentMetricColor(fk));
        agentTile.setToolTipText(AgentTexts.fkStatusDetail(fk));

        LaunchManager.Status game = hub.launchManager().status();
        if (game != null && game.running()) {
            String gameName = game.gameName() == null || game.gameName().isBlank() ? "—" : game.gameName();
            gameTile.setValue(gameName, UiTheme.GREEN_BRIGHT);
            gameTile.setToolTipText(AgentTexts.gameStatus(game));
        } else {
            gameTile.setValue("—", UiTheme.TEXT_FAINT);
            gameTile.setToolTipText(null);
        }

        // ---- 按钮启用规则 ----
        boolean busy = s.state == FkState.STARTING || s.state == FkState.STOPPING;
        startButton.setEnabled(!busy && s.pid == 0
                && (s.state == FkState.STOPPED || s.state == FkState.ERROR));
        stopButton.setEnabled(!busy && s.pid > 0
                && (s.state == FkState.RUNNING || s.state == FkState.ERROR));
        restartButton.setEnabled(!busy && s.pid > 0 && s.state == FkState.RUNNING);
        boolean pageAvailable = s.state == FkState.RUNNING && s.port > 0;
        homeButton.setEnabled(pageAvailable);
        dataDirButton.setEnabled(fkDir != null);

        // ---- FK 程序与数据目录 ----
        if (jar != null) {
            fkPathChip.setText(shortPath(jar));
            fkPathChip.setForeground(new Color(0x97aabf));
            fkPathChip.setMiddleElide(true);
            fkPathChip.setToolTipText(jar.toString());
        } else {
            String notFound = I18n.t("main.program.notFound");
            fkPathChip.setText(notFound);
            fkPathChip.setForeground(UiTheme.AMBER_LIGHT);
            fkPathChip.setMiddleElide(false);
            fkPathChip.setToolTipText(notFound);
        }
        if (fkDir != null) {
            Path dataDir = fkDir.resolve("data");
            dataPathChip.setText(shortPath(dataDir));
            dataPathChip.setForeground(new Color(0x97aabf));
            dataPathChip.setToolTipText(dataDir.toString());
        } else {
            dataPathChip.setText("—");
            dataPathChip.setForeground(UiTheme.TEXT_FAINT);
            dataPathChip.setToolTipText(null);
        }

        // ---- FK 卡片状态胶囊 ----
        switch (s.state) {
            case RUNNING -> fkCardPill.setContent(s.state.getLabel(),
                    s.healthy ? UiWidgets.Pill.Variant.OK : UiWidgets.Pill.Variant.WARN, true);
            case STARTING, STOPPING -> fkCardPill.setContent(s.state.getLabel(), UiWidgets.Pill.Variant.WARN, true);
            case ERROR -> fkCardPill.setContent(s.state.getLabel(), UiWidgets.Pill.Variant.ERROR, true);
            default -> fkCardPill.setContent(I18n.t("main.card.fk.pillOff"), UiWidgets.Pill.Variant.NEUTRAL, true);
        }

        if (checkUpdateLink != null) {
            checkUpdateLink.setText(I18n.t(updateAvailable
                    ? "main.header.updateAvailable" : "main.header.checkUpdate"));
        }
    }

    private static Color agentMetricColor(FkAgentLink.Status fk) {
        if (fk == null) {
            return UiTheme.TEXT_FAINT;
        }
        return switch (fk.state()) {
            case CONNECTED -> UiTheme.GREEN_BRIGHT;
            case CONNECTING, UNAUTHORIZED, ERROR -> UiTheme.AMBER_LIGHT;
            default -> UiTheme.TEXT_FAINT;
        };
    }

    private String fkVersionFor(Path jar) {
        try {
            long modified = Files.getLastModifiedTime(jar).toMillis();
            if (jar.equals(cachedVersionJar) && modified == cachedVersionModified) {
                return cachedVersion;
            }
            String ver = UpdateService.readFkVersion(jar);
            cachedVersionJar = jar;
            cachedVersionModified = modified;
            cachedVersion = ver == null ? "" : ver;
            return cachedVersion;
        } catch (Exception e) {
            return "";
        }
    }

    private static String nonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    /**
     * STOPPED 状态的占位消息（未运行 / 已停止 / 准备重启）：FkStatus 里保存的是生成时的语言快照，
     * 切换语言后与当前语言文案不再相等，因此跨所有语言识别，避免被误判为错误消息加上异常前缀。
     */
    private static boolean isStopPlaceholder(String message) {
        for (I18n.Lang lang : I18n.Lang.values()) {
            if (message.equals(I18n.t(lang, "proc.msg.notRunning"))
                    || message.equals(I18n.t(lang, "proc.msg.stopped"))
                    || message.equals(I18n.t(lang, "proc.msg.preparingRestart"))) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 日志抽屉

    private void setLogDrawerOpen(boolean open) {
        if (logDrawerOpen == open) {
            return;
        }
        logDrawerOpen = open;
        if (drawerWrap != null) {
            drawerWrap.setVisible(open);
        }
        if (logsButton != null) {
            logsButton.setButtonStyle(open ? UiWidgets.PillButton.Style.GHOST_ACTIVE : UiWidgets.PillButton.Style.GHOST);
        }
        // 打开抽屉时适当增高窗口，但不超出屏幕可用区域
        try {
            if (open) {
                if (savedHeightOnDrawer < 0) {
                    int base = getHeight();
                    Rectangle usable = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
                    int target = Math.min(base + 220, 900);
                    int maxByScreen = usable.y + usable.height - getLocation().y;
                    if (maxByScreen > 0 && target > maxByScreen) {
                        target = Math.max(base, maxByScreen);
                    }
                    if (target > base) {
                        savedHeightOnDrawer = base;
                        setSize(getWidth(), target);
                    }
                }
            } else {
                if (savedHeightOnDrawer > 0) {
                    setSize(getWidth(), savedHeightOnDrawer);
                }
                savedHeightOnDrawer = -1;
            }
        } catch (Exception ignored) {
            // 无图形环境时忽略高度调整
        }
        if (open) {
            refreshLog(true);
        }
        revalidate();
        repaint();
    }

    private void refreshLog(boolean force) {
        if (!logDrawerOpen || logPane == null) {
            return;
        }
        Path logFile = manager.primaryLogFile();
        List<String> lines = LogTailer.tail(logFile, 400);
        String text = String.join("\n", lines);
        if (!force && text.equals(lastLogText)) {
            return;
        }
        lastLogText = text;
        JScrollBar bar = logScroll.getVerticalScrollBar();
        boolean atBottom = bar == null || bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 48;
        renderLog(lines);
        String shownPath = logFile == null ? "-" : shortPath(logFile);
        if (drawerSubLabel != null) {
            drawerSubLabel.setText(lines.isEmpty()
                    ? I18n.t("main.drawer.subEmpty", shownPath)
                    : I18n.t("main.drawer.sub", shownPath, lines.size()));
            drawerSubLabel.setToolTipText(logFile == null ? null : logFile.toString());
        }
        if (atBottom) {
            logPane.setCaretPosition(logPane.getDocument().getLength());
            if (bar != null) {
                SwingUtilities.invokeLater(() -> bar.setValue(bar.getMaximum()));
            }
        }
    }

    private void renderLog(List<String> lines) {
        StyledDocument doc = logPane.getStyledDocument();
        try {
            doc.remove(0, doc.getLength());
            if (lines.isEmpty()) {
                insertLog(doc, I18n.t("main.log.empty"), UiTheme.TEXT_FAINT, false);
                return;
            }
            for (int i = 0; i < lines.size(); i++) {
                appendLogLine(doc, lines.get(i));
                if (i < lines.size() - 1) {
                    doc.insertString(doc.getLength(), "\n", null);
                }
            }
        } catch (BadLocationException ignored) {
            // 文档被并发修改时忽略本次渲染，下次刷新会重绘
        }
    }

    private void appendLogLine(StyledDocument doc, String line) throws BadLocationException {
        Matcher m = LOG_LINE.matcher(line);
        if (!m.matches()) {
            insertLog(doc, line, UiTheme.LOG_TEXT, false);
            return;
        }
        insertLog(doc, m.group(1), UiTheme.LOG_TIME, false);
        String rest = m.group(2);
        int start = 0;
        while (start < rest.length() && Character.isWhitespace(rest.charAt(start))) {
            start++;
        }
        int end = start;
        while (end < rest.length() && !Character.isWhitespace(rest.charAt(end)) && end - start < 8) {
            end++;
        }
        String token = rest.substring(start, end);
        String upper = token.toUpperCase(Locale.ROOT);
        if (!token.isEmpty() && LOG_LEVELS.contains(upper)) {
            Color levelColor = upper.startsWith("ERROR") || upper.startsWith("FATAL")
                    ? UiTheme.LOG_ERROR
                    : upper.startsWith("WARN") ? UiTheme.LOG_WARN : UiTheme.LOG_LEVEL;
            insertLog(doc, rest.substring(0, start), UiTheme.LOG_TEXT, false);
            insertLog(doc, token, levelColor, true);
            insertLog(doc, rest.substring(end), UiTheme.LOG_TEXT, false);
        } else {
            insertLog(doc, rest, UiTheme.LOG_TEXT, false);
        }
    }

    private static void insertLog(StyledDocument doc, String text, Color color, boolean bold)
            throws BadLocationException {
        if (text == null || text.isEmpty()) {
            return;
        }
        SimpleAttributeSet attrs = new SimpleAttributeSet();
        StyleConstants.setForeground(attrs, color);
        if (bold) {
            StyleConstants.setBold(attrs, true);
        }
        doc.insertString(doc.getLength(), text, attrs);
    }

    private void copyLog() {
        String text = lastLogText == null ? "" : lastLogText;
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
        } catch (Exception e) {
            Log.warn("复制日志失败: " + e.getMessage());
        }
        UiWidgets.PillButton btn = copyButton;
        if (btn == null) {
            return;
        }
        btn.setText(I18n.t("main.drawer.copied"));
        btn.revalidate();
        Timer timer = new Timer(1500, e -> {
            if (copyButton == btn) {
                btn.setText(I18n.t("main.drawer.copy"));
                btn.revalidate();
            }
        });
        timer.setRepeats(false);
        timer.start();
    }

    private String shortPath(Path path) {
        if (path == null) {
            return "";
        }
        try {
            Path abs = path.toAbsolutePath().normalize();
            Path homeAbs = home.toAbsolutePath().normalize();
            if (abs.startsWith(homeAbs)) {
                return homeAbs.relativize(abs).toString();
            }
            return abs.toString();
        } catch (Exception e) {
            return path.toString();
        }
    }

    // ------------------------------------------------------------------ 窗口关闭与退出

    private void handleCloseRequest() {
        if (trayManager != null) {
            setVisible(false);
            if (!trayHintShown) {
                trayHintShown = true;
                trayManager.showMessage(I18n.t("app.guard"), I18n.t("main.tray.minimized.msg"));
            }
        } else {
            // 无托盘环境：缩到任务栏，避免关闭窗口导致守护被误退出
            setExtendedState(getExtendedState() | Frame.ICONIFIED);
        }
    }

    /** 从托盘恢复并置前主窗口（可在 AWT 线程调用） */
    public void showFromTray() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::showFromTray);
            return;
        }
        setVisible(true);
        setExtendedState(getExtendedState() & ~Frame.ICONIFIED);
        toFront();
        requestFocus();
    }

    /** 请求退出守护。若 FK 正在运行，询问「停止并退出 / 仅退出守护 / 取消」 */
    public void requestExit() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::requestExit);
            return;
        }
        FkStatus s = manager.status();
        boolean running = s.pid > 0
                && (s.state == FkState.RUNNING || s.state == FkState.STARTING || s.state == FkState.STOPPING);
        if (running) {
            Object[] options = {I18n.t("main.exit.running.stopExit"), I18n.t("main.exit.running.guardOnly"),
                    I18n.t("common.cancel")};
            int choice = JOptionPane.showOptionDialog(this,
                    I18n.t("main.exit.running.msg", s.pid),
                    I18n.t("main.exit.title"), JOptionPane.YES_NO_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE,
                    null, options, options[2]);
            if (choice == 2 || choice == JOptionPane.CLOSED_OPTION) {
                return;
            }
            if (choice == 0) {
                setVisible(false);
                if (trayManager != null) {
                    trayManager.remove();
                }
                Thread exitThread = new Thread(() -> {
                    gameModeShell.close();
                    bigScreenShell.close();
                    manager.stopForExit();
                    System.exit(0);
                }, "guardian-exit");
                exitThread.setDaemon(false);
                exitThread.start();
                return;
            }
            exitNow();
            return;
        }
        int confirm = JOptionPane.showConfirmDialog(this, I18n.t("main.exit.confirm"), I18n.t("main.exit.title"),
                JOptionPane.OK_CANCEL_OPTION);
        if (confirm == JOptionPane.OK_OPTION) {
            exitNow();
        }
    }

    private void exitNow() {
        gameModeShell.close();
        bigScreenShell.close();
        if (trayManager != null) {
            trayManager.remove();
        }
        manager.shutdown();
        dispose();
        System.exit(0);
    }

    // ------------------------------------------------------------------ 打开页面与目录

    /** 打开本机「游戏模式」窗口（JCEF 普通窗口；JCEF 不可用时回退系统浏览器），可在任意线程调用 */
    public void openGameMode() {
        gameModeShell.open();
    }

    /** 关闭游戏模式窗口（退出程序前调用）。 */
    public void closeGameMode() {
        gameModeShell.close();
    }

    /** 打开大屏模式 v2（JCEF 无边框窗口；JCEF 不可用时回退系统浏览器），可在任意线程调用 */
    public void openBigScreen() {
        bigScreenShell.open();
    }

    /** 关闭大屏窗口（退出程序前调用）。 */
    public void closeBigScreen() {
        bigScreenShell.close();
    }

    /** 打开 FK 页面（path 例如 "/"、"/gamemode"、"/bigscreen"），可在 AWT 线程调用 */
    public void openPage(String path) {
        FkStatus s = manager.status();
        if (s.port <= 0) {
            return;
        }
        String url = "http://127.0.0.1:" + s.port + path;
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return;
            }
            if (isWindows()) {
                new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
                return;
            }
            new ProcessBuilder("xdg-open", url).start();
        } catch (Exception e) {
            Log.warn("打开页面失败: " + e.getMessage());
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
                    I18n.t("main.openPage.error", url, e.getMessage()),
                    I18n.t("main.openPage.title"), JOptionPane.WARNING_MESSAGE));
        }
    }

    private void openLogs() {
        Path fkDir = manager.resolveFkDir();
        if (fkDir != null && Files.isDirectory(fkDir.resolve("logs"))) {
            openPath(fkDir.resolve("logs"));
            return;
        }
        try {
            Path dir = home.resolve("logs");
            Files.createDirectories(dir);
            openPath(dir);
        } catch (Exception e) {
            showError(I18n.t("main.openLogs.error", e.getMessage()));
        }
    }

    private void openDataDir() {
        Path fkDir = manager.resolveFkDir();
        if (fkDir == null) {
            showError(I18n.t("main.dataDir.missing"));
            return;
        }
        Path data = fkDir.resolve("data");
        openPath(Files.isDirectory(data) ? data : fkDir);
    }

    private void openPath(Path path) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(path.toFile());
                return;
            }
            if (isWindows()) {
                new ProcessBuilder("explorer", path.toString()).start();
                return;
            }
            new ProcessBuilder("xdg-open", path.toString()).start();
        } catch (Exception e) {
            Log.warn("打开目录失败: " + e.getMessage());
            showError(I18n.t("main.openPath.error", path, e.getMessage()));
        }
    }

    // ------------------------------------------------------------------ 设置与更新

    private void openSettings(int initialTab) {
        openSettings(initialTab, null);
    }

    private void openSettings(int initialTab, UpdateService.CheckResult preloaded) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> openSettings(initialTab, preloaded));
            return;
        }
        I18n.Lang before = I18n.lang();
        HubSettingsDialog dialog = new HubSettingsDialog(this, config, home, hub, manager, updateService,
                preloaded, this::onFkUpdated, initialTab);
        dialog.setVisible(true);
        if (dialog.isUpdateChecked()) {
            updateAvailable = dialog.hasPendingUpdate();
        }
        if (I18n.lang() != before) {
            applyLanguage();
        } else {
            updateStatusView();
            if (logDrawerOpen) {
                refreshLog(true);
            }
        }
    }

    private void openEnvironmentSettings() {
        openSettings(0);
    }

    /** 打开检查更新面板（统一设置的第 3 页）；preloaded 非空时直接展示该检查结果，可在任意线程调用 */
    public void openUpdateDialog(UpdateService.CheckResult preloaded) {
        openSettings(2, preloaded);
    }

    private void onFkUpdated() {
        SwingUtilities.invokeLater(() -> {
            updateStatusView();
            refreshLog(false);
        });
    }

    /** 启动后台自动检查更新（配置 update.auto.check 开启时）；发现可安装的新版本时弹窗或托盘提示 */
    public void autoCheckUpdates() {
        if (!config.isUpdateAutoCheck()) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            UpdateService.CheckResult result = updateService.checkAll();
            if (!result.hasInstallableUpdate()) {
                Log.info("自动检查更新：" + result.summary());
                return;
            }
            Log.info("自动检查更新：发现新版本（" + result.summary() + "）");
            SwingUtilities.invokeLater(() -> {
                updateAvailable = true;
                updateStatusView();
                if (isVisible()) {
                    openUpdateDialog(result);
                } else if (trayManager != null) {
                    trayManager.showMessage(I18n.t("main.update.found.title"),
                            I18n.t("main.update.found.msg", result.summary()));
                }
            });
        }, "update-auto-check");
        t.setDaemon(true);
        t.start();
    }

    private void showError(String message) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> showError(message));
            return;
        }
        JOptionPane.showMessageDialog(this, message, I18n.t("main.error.title"), JOptionPane.WARNING_MESSAGE);
    }

    private static String formatDuration(long millis) {
        long totalSeconds = Math.max(0, millis / 1000);
        long days = totalSeconds / 86400;
        long hours = (totalSeconds % 86400) / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        String hms = String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds);
        return days > 0 ? I18n.t("main.duration.days", days) + " " + hms : hms;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}

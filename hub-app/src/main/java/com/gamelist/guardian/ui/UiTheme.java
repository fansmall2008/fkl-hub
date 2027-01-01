package com.gamelist.guardian.ui;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.LinearGradientPaint;
import java.awt.Paint;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;

/**
 * 主窗口与对话框的统一深色主题：配色、CJK 字体族与绘制辅助。
 *
 * 字体只使用单一字体族（优先微软雅黑 / 苹方 / Noto CJK），保证中英日文都不会出现豆腐块；
 * 图标全部用 Graphics2D 矢量绘制，不依赖 emoji 或特殊符号字形。
 */
public final class UiTheme {

    public static final Color BG = new Color(0x0a0d12);
    public static final Color HEADER_TOP = new Color(0x171e29);
    public static final Color HEADER_BOTTOM = new Color(0x11161e);
    public static final Color HERO_TOP = new Color(0x141b26);
    public static final Color HERO_BOTTOM = new Color(0x0f141c);
    public static final Color SURFACE_TOP = new Color(0x161d28);
    public static final Color SURFACE_BOTTOM = new Color(0x111621);
    public static final Color DRAWER_BG = new Color(0x0b0f15);
    public static final Color DRAWER_HEAD = new Color(0x10161f);
    public static final Color STATUS_BAR_BG = new Color(0x0c1016);

    public static final Color TEXT = new Color(0xe6ebf2);
    public static final Color TEXT_STRONG = new Color(0xf4f8fc);
    public static final Color TEXT_SOFT = new Color(0xcbd6e2);
    public static final Color TEXT_MUTED = new Color(0x8fa1b5);
    public static final Color TEXT_DIM = new Color(0x7b8da2);
    public static final Color TEXT_FAINT = new Color(0x5d6e82);
    public static final Color TEXT_STOPPED = new Color(0xaab7c7);

    public static final Color RUNNING = new Color(0x22c55e);
    public static final Color RUNNING_LIGHT = new Color(0x86efac);
    public static final Color GREEN_BRIGHT = new Color(0x4ade80);
    public static final Color AMBER = new Color(0xf59e0b);
    public static final Color AMBER_LIGHT = new Color(0xfbbf24);
    public static final Color RED = new Color(0xef4444);
    public static final Color RED_LIGHT = new Color(0xfca5a5);
    public static final Color SLATE = new Color(0x64748b);
    public static final Color BLUE = new Color(0x3b82f6);
    public static final Color BLUE_LIGHT = new Color(0x60a5fa);

    public static final Color METRIC_VALUE = new Color(0xeef3f9);
    public static final Color LOG_TIME = new Color(0x5f7186);
    public static final Color LOG_LEVEL = new Color(0x38bdf8);
    public static final Color LOG_WARN = new Color(0xfbbf24);
    public static final Color LOG_ERROR = new Color(0xf87171);
    public static final Color LOG_TEXT = new Color(0xb6c5d6);

    private static volatile String cachedFamily;

    private UiTheme() {
    }

    /** 可用的界面字体族：优先系统 CJK 字体，找不到时退回逻辑字体 Dialog。 */
    public static String fontFamily() {
        String family = cachedFamily;
        if (family != null) {
            return family;
        }
        family = Font.DIALOG;
        String[] candidates = {
                "Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC", "Hiragino Sans GB",
                "Noto Sans CJK SC", "Noto Sans SC", "Noto Sans JP", "Source Han Sans SC",
                "Source Han Sans JP", "WenQuanYi Micro Hei", "WenQuanYi Zen Hei", "DejaVu Sans"
        };
        try {
            String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
            outer:
            for (String candidate : candidates) {
                for (String name : available) {
                    if (candidate.equalsIgnoreCase(name)) {
                        family = name;
                        break outer;
                    }
                }
            }
        } catch (Exception ignored) {
            // 无图形环境时使用逻辑字体
        }
        cachedFamily = family;
        return family;
    }

    public static Font font(int style, float size) {
        return new Font(fontFamily(), style, 12).deriveFont(size);
    }

    public static Color alpha(Color color, double alpha) {
        double a = Math.max(0, Math.min(1, alpha));
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), (int) Math.round(255 * a));
    }

    public static Color mix(Color a, Color b, double ratio) {
        double r = Math.max(0, Math.min(1, ratio));
        return new Color(
                (int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * r),
                (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * r),
                (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * r),
                (int) Math.round(a.getAlpha() + (b.getAlpha() - a.getAlpha()) * r));
    }

    public static void antialias(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
    }

    public static Paint linear(float x1, float y1, Color c1, float x2, float y2, Color c2) {
        return new LinearGradientPaint(new Point2D.Float(x1, y1), new Point2D.Float(x2, y2),
                new float[]{0f, 1f}, new Color[]{c1, c2});
    }

    public static Paint radial(float cx, float cy, float radius, Color color) {
        return new RadialGradientPaint(new Point2D.Float(cx, cy), Math.max(1f, radius),
                new float[]{0f, 1f}, new Color[]{color, alpha(color, 0)});
    }

    public static RoundRectangle2D roundRect(float x, float y, float w, float h, float radius) {
        float arc = Math.min(radius, Math.min(w, h) / 2f) * 2f;
        return new RoundRectangle2D.Float(x, y, w, h, arc, arc);
    }
}

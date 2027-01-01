package com.gamelist.guardian.ui;

import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicScrollBarUI;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.Paint;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RadialGradientPaint;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;

/**
 * 主窗口自绘组件集合（配色与字体见 {@link UiTheme}）。
 */
final class UiWidgets {

    private UiWidgets() {
    }

    /** 把整张卡片的点击交给 action：递归绑定除按钮外的所有子组件。 */
    static void bindCardClick(Component component, Runnable onClick) {
        if (component instanceof AbstractButton) {
            return;
        }
        component.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        component.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e)) {
                    onClick.run();
                }
            }
        });
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                bindCardClick(child, onClick);
            }
        }
    }

    /** 自绘面板基类：子类实现 paintSurface。 */
    abstract static class SurfacePanel extends JPanel {

        SurfacePanel(LayoutManager layout) {
            super(layout);
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            paintSurface(g2, getWidth(), getHeight());
            g2.dispose();
        }

        protected abstract void paintSurface(Graphics2D g, int w, int h);
    }

    /** 胶囊标签。 */
    static class Pill extends JComponent {

        enum Variant { OK, NEUTRAL, WARN, ERROR, VERSION }

        private String text = "";
        private Variant variant;
        private boolean showDot;

        Pill(Variant variant, boolean showDot) {
            this.variant = variant;
            this.showDot = showDot;
            setOpaque(false);
            setFont(UiTheme.font(Font.BOLD, 11f));
        }

        void setContent(String text, Variant variant, boolean showDot) {
            String t = text == null ? "" : text;
            if (t.equals(this.text) && variant == this.variant && showDot == this.showDot) {
                return;
            }
            this.text = t;
            this.variant = variant;
            this.showDot = showDot;
            revalidate();
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            int w = 18 + fm.stringWidth(text) + (showDot ? 11 : 0);
            int h = Math.max(21, fm.getHeight() + 6);
            return new Dimension(w, h);
        }

        @Override
        public Dimension getMinimumSize() {
            return getPreferredSize();
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            int w = getWidth();
            int h = getHeight();
            Color fg;
            Color bg;
            Color border;
            Color dot;
            switch (variant) {
                case OK -> {
                    fg = UiTheme.RUNNING_LIGHT;
                    bg = UiTheme.alpha(UiTheme.RUNNING, .12);
                    border = UiTheme.alpha(UiTheme.RUNNING, .30);
                    dot = UiTheme.RUNNING;
                }
                case WARN -> {
                    fg = UiTheme.AMBER_LIGHT;
                    bg = UiTheme.alpha(UiTheme.AMBER, .12);
                    border = UiTheme.alpha(UiTheme.AMBER, .32);
                    dot = UiTheme.AMBER;
                }
                case ERROR -> {
                    fg = UiTheme.RED_LIGHT;
                    bg = UiTheme.alpha(UiTheme.RED, .12);
                    border = UiTheme.alpha(UiTheme.RED, .34);
                    dot = UiTheme.RED;
                }
                case VERSION -> {
                    fg = new Color(0x8494a8);
                    bg = UiTheme.alpha(Color.WHITE, .06);
                    border = UiTheme.alpha(Color.WHITE, .08);
                    dot = fg;
                }
                default -> {
                    Color slate = new Color(0x94a3b8);
                    fg = slate;
                    bg = UiTheme.alpha(slate, .09);
                    border = UiTheme.alpha(slate, .22);
                    dot = UiTheme.SLATE;
                }
            }
            RoundRectangle2D shape = UiTheme.roundRect(0.5f, 0.5f, w - 1f, h - 1f, h / 2f);
            g2.setColor(bg);
            g2.fill(shape);
            g2.setColor(border);
            g2.setStroke(new BasicStroke(1f));
            g2.draw(shape);

            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            int totalW = fm.stringWidth(text) + (showDot ? 11 : 0);
            int x = Math.max(8, (w - totalW) / 2);
            int centerY = h / 2;
            if (showDot) {
                if (variant == Variant.OK) {
                    g2.setColor(UiTheme.alpha(UiTheme.RUNNING, .45));
                    g2.fill(new Ellipse2D.Float(x - 1.5f, centerY - 4.5f, 9f, 9f));
                }
                g2.setColor(dot);
                g2.fill(new Ellipse2D.Float(x, centerY - 3f, 6f, 6f));
                x += 11;
            }
            int ty = centerY + (fm.getAscent() - fm.getDescent()) / 2;
            g2.setColor(fg);
            g2.drawString(text, x, ty);
            g2.dispose();
        }
    }

    /** 状态大点（带光晕环）。 */
    static class StatusDot extends JComponent {

        private final int diameter;
        private final boolean glow;
        private Color color = UiTheme.SLATE;

        StatusDot(int diameter, boolean glow) {
            this.diameter = diameter;
            this.glow = glow;
            setOpaque(false);
        }

        void setColor(Color c) {
            Color next = c == null ? UiTheme.SLATE : c;
            if (next.equals(color)) {
                return;
            }
            color = next;
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            int halo = glow ? 10 : 0;
            return new Dimension(diameter + halo, diameter + halo);
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float r = diameter / 2f;
            if (glow) {
                g2.setPaint(UiTheme.radial(cx, cy, r + 8f, UiTheme.alpha(color, .32)));
                g2.fill(new Ellipse2D.Float(cx - r - 8f, cy - r - 8f, (r + 8f) * 2f, (r + 8f) * 2f));
            }
            Color light = UiTheme.mix(color, Color.WHITE, .55);
            Color dark = UiTheme.mix(color, Color.BLACK, .42);
            g2.setPaint(new RadialGradientPaint(new Point2D.Float(cx - r * .25f, cy - r * .3f), r * 1.6f,
                    new float[]{0f, .55f, 1f}, new Color[]{light, color, dark}));
            g2.fill(new Ellipse2D.Float(cx - r, cy - r, diameter, diameter));
            g2.dispose();
        }
    }

    /** 状态栏的绿色小圆点。 */
    static class LiveDot extends JComponent {

        LiveDot() {
            setOpaque(false);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(14, 14);
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            g2.setPaint(UiTheme.radial(cx, cy, 6.5f, UiTheme.alpha(UiTheme.RUNNING, .5)));
            g2.fill(new Ellipse2D.Float(cx - 6.5f, cy - 6.5f, 13f, 13f));
            g2.setColor(UiTheme.RUNNING);
            g2.fill(new Ellipse2D.Float(cx - 3f, cy - 3f, 6f, 6f));
            g2.dispose();
        }
    }

    /** 功能卡片左上角的矢量图标徽章（不用 emoji，避免缺字）。 */
    static class IconBadge extends JComponent {

        enum Kind { FK, GAME, BIGSCREEN, SETTINGS }

        private final Kind kind;

        IconBadge(Kind kind) {
            this.kind = kind;
            setOpaque(false);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(44, 44);
        }

        @Override
        public Dimension getMinimumSize() {
            return getPreferredSize();
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            float w = getWidth();
            float h = getHeight();
            RoundRectangle2D bg = UiTheme.roundRect(0.5f, 0.5f, w - 1f, h - 1f, 12f);
            Color c1;
            Color c2;
            switch (kind) {
                case FK -> {
                    c1 = UiTheme.alpha(new Color(0x3b82f6), .30);
                    c2 = UiTheme.alpha(new Color(0x0ea5e9), .12);
                }
                case GAME -> {
                    c1 = UiTheme.alpha(new Color(0xf97316), .30);
                    c2 = UiTheme.alpha(new Color(0xef4444), .12);
                }
                case BIGSCREEN -> {
                    c1 = UiTheme.alpha(new Color(0x8b5cf6), .32);
                    c2 = UiTheme.alpha(new Color(0xd946ef), .12);
                }
                default -> {
                    c1 = UiTheme.alpha(new Color(0x64748b), .34);
                    c2 = UiTheme.alpha(new Color(0x334155), .14);
                }
            }
            g2.setPaint(UiTheme.linear(0, 0, c1, w, h, c2));
            g2.fill(bg);
            g2.setColor(UiTheme.alpha(Color.WHITE, .10));
            g2.setStroke(new BasicStroke(1f));
            g2.draw(bg);

            float cx = w / 2f;
            float cy = h / 2f;
            switch (kind) {
                case FK -> paintFolder(g2, cx, cy, new Color(0x60a5fa));
                case GAME -> paintGamepad(g2, cx, cy, new Color(0xfb923c));
                case BIGSCREEN -> paintMonitor(g2, cx, cy, new Color(0xc084fc));
                default -> paintGear(g2, cx, cy, new Color(0xcbd5e1));
            }
            g2.dispose();
        }

        private static void paintFolder(Graphics2D g, float cx, float cy, Color color) {
            float x = cx - 11f;
            float y = cy - 8f;
            Path2D.Float back = new Path2D.Float();
            back.moveTo(x, y + 3.5f);
            back.lineTo(x + 8f, y + 3.5f);
            back.lineTo(x + 10f, y);
            back.lineTo(x + 19f, y);
            back.quadTo(x + 22f, y, x + 22f, y + 3.5f);
            back.lineTo(x + 22f, y + 15f);
            back.quadTo(x + 22f, y + 17f, x + 20f, y + 17f);
            back.lineTo(x + 2f, y + 17f);
            back.quadTo(x, y + 17f, x, y + 15f);
            back.closePath();
            g.setColor(UiTheme.alpha(color, .85));
            g.fill(back);
            g.setColor(UiTheme.mix(color, Color.WHITE, .28));
            g.fill(UiTheme.roundRect(x + 1f, y + 7.5f, 20f, 9f, 2.2f));
        }

        private static void paintGamepad(Graphics2D g, float cx, float cy, Color color) {
            g.setColor(color);
            g.fill(new RoundRectangle2D.Float(cx - 11f, cy - 6.5f, 22f, 13f, 11f, 11f));
            g.fill(new Ellipse2D.Float(cx - 12.5f, cy - 1.5f, 9.5f, 10.5f));
            g.fill(new Ellipse2D.Float(cx + 3f, cy - 1.5f, 9.5f, 10.5f));
            g.setColor(UiTheme.alpha(Color.BLACK, .62));
            g.fill(new RoundRectangle2D.Float(cx - 8f, cy - 1.2f, 6.4f, 2.2f, 1.2f, 1.2f));
            g.fill(new RoundRectangle2D.Float(cx - 6f, cy - 3.2f, 2.2f, 6.4f, 1.2f, 1.2f));
            g.fill(new Ellipse2D.Float(cx + 3.6f, cy - 2.6f, 3f, 3f));
            g.fill(new Ellipse2D.Float(cx + 7f, cy - .3f, 3f, 3f));
        }

        private static void paintMonitor(Graphics2D g, float cx, float cy, Color color) {
            g.setColor(color);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float x = cx - 11f;
            float y = cy - 8.5f;
            g.draw(new RoundRectangle2D.Float(x, y, 22f, 13.5f, 3.6f, 3.6f));
            g.draw(new Line2D.Float(cx, y + 13.5f, cx, y + 17.5f));
            g.draw(new Line2D.Float(cx - 5.5f, y + 17.5f, cx + 5.5f, y + 17.5f));
            Path2D.Float tri = new Path2D.Float();
            tri.moveTo(cx - 2.5f, cy - 4.2f);
            tri.lineTo(cx + 3.6f, cy - 1.4f);
            tri.lineTo(cx - 2.5f, cy + 1.4f);
            tri.closePath();
            g.fill(tri);
        }

        private static void paintGear(Graphics2D g, float cx, float cy, Color color) {
            g.setColor(color);
            float r = 8.2f;
            g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (int i = 0; i < 8; i++) {
                double a = Math.PI * i / 4.0;
                float x1 = (float) (cx + Math.cos(a) * (r - .5f));
                float y1 = (float) (cy + Math.sin(a) * (r - .5f));
                float x2 = (float) (cx + Math.cos(a) * (r + 2.4f));
                float y2 = (float) (cy + Math.sin(a) * (r + 2.4f));
                g.draw(new Line2D.Float(x1, y1, x2, y2));
            }
            g.setStroke(new BasicStroke(2.7f));
            g.draw(new Ellipse2D.Float(cx - r + 1f, cy - r + 1f, r * 2f - 2f, r * 2f - 2f));
            g.setColor(new Color(0x1b232f));
            g.fill(new Ellipse2D.Float(cx - 3f, cy - 3f, 6f, 6f));
        }
    }

    /** 单行省略标签（尾部省略或中间省略，可带圆角底）。 */
    static class ElidedLabel extends JLabel {

        private boolean middle;
        private Color pillBg;
        private Color pillBorder;
        private float pillRadius = 6f;
        private boolean shrinkable = true;

        ElidedLabel() {
            setOpaque(false);
        }

        void setMiddleElide(boolean middle) {
            if (this.middle != middle) {
                this.middle = middle;
                repaint();
            }
        }

        void setPill(Color bg, Color border, float radius) {
            this.pillBg = bg;
            this.pillBorder = border;
            this.pillRadius = radius;
            repaint();
        }

        void setShrinkable(boolean shrinkable) {
            this.shrinkable = shrinkable;
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            Insets in = getInsets();
            int h = fm.getHeight() + in.top + in.bottom;
            int w;
            if (shrinkable) {
                w = in.left + in.right + 10;
            } else {
                String t = getText();
                w = (t == null ? 0 : fm.stringWidth(t)) + in.left + in.right;
            }
            return new Dimension(w, h);
        }

        @Override
        public Dimension getMinimumSize() {
            return new Dimension(10, getPreferredSize().height);
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            int w = getWidth();
            int h = getHeight();
            String text = getText();
            Insets in = getInsets();
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            String shown = null;
            if (text != null && !text.isEmpty()) {
                int avail = w - in.left - in.right;
                if (avail > 0) {
                    shown = middle ? middleElide(text, fm, avail) : endElide(text, fm, avail);
                }
            }
            if (pillBg != null || pillBorder != null) {
                // 胶囊底只包裹实际文字，避免在拉伸布局中留下过长的空底
                int pillW = shown == null ? w : Math.min(w, fm.stringWidth(shown) + in.left + in.right);
                RoundRectangle2D shape = UiTheme.roundRect(0.5f, 0.5f, Math.max(1f, pillW - 1f), h - 1f, pillRadius);
                if (pillBg != null) {
                    g2.setColor(pillBg);
                    g2.fill(shape);
                }
                if (pillBorder != null) {
                    g2.setColor(pillBorder);
                    g2.setStroke(new BasicStroke(1f));
                    g2.draw(shape);
                }
            }
            if (shown != null) {
                int y = in.top + (h - in.top - in.bottom - fm.getHeight()) / 2 + fm.getAscent();
                g2.setColor(getForeground());
                g2.drawString(shown, in.left, y);
            }
            g2.dispose();
        }

        static String endElide(String text, FontMetrics fm, int avail) {
            if (text == null || text.isEmpty() || avail <= 0) {
                return "";
            }
            if (fm.stringWidth(text) <= avail) {
                return text;
            }
            String ellipsis = "…";
            int ew = fm.stringWidth(ellipsis);
            if (avail <= ew) {
                return ellipsis;
            }
            int lo = 0;
            int hi = text.length();
            while (lo < hi) {
                int mid = (lo + hi + 1) / 2;
                if (fm.stringWidth(text.substring(0, mid)) + ew <= avail) {
                    lo = mid;
                } else {
                    hi = mid - 1;
                }
            }
            return text.substring(0, lo) + ellipsis;
        }

        static String middleElide(String text, FontMetrics fm, int avail) {
            if (text == null || text.isEmpty() || avail <= 0) {
                return "";
            }
            if (fm.stringWidth(text) <= avail) {
                return text;
            }
            String ellipsis = "…";
            int ew = fm.stringWidth(ellipsis);
            if (avail <= ew * 2) {
                return endElide(text, fm, avail);
            }
            int budget = avail - ew;
            int tailBudget = Math.max(0, (int) (budget * 0.45f));
            int tailChars = 0;
            int tailWidth = 0;
            for (int i = text.length() - 1; i > 0; i--) {
                int cw = fm.charWidth(text.charAt(i));
                if (tailWidth + cw > tailBudget) {
                    break;
                }
                tailWidth += cw;
                tailChars++;
            }
            int headBudget = budget - tailWidth;
            int headChars = 0;
            int headWidth = 0;
            int headLimit = text.length() - tailChars;
            for (int i = 0; i < headLimit; i++) {
                int cw = fm.charWidth(text.charAt(i));
                if (headWidth + cw > headBudget) {
                    break;
                }
                headWidth += cw;
                headChars++;
            }
            if (headChars <= 0) {
                return endElide(text, fm, avail);
            }
            return text.substring(0, headChars) + ellipsis + text.substring(text.length() - tailChars);
        }
    }

    /** 单个指标小格（键 + 值）。 */
    static class MetricTile extends JComponent {

        private final String keyText;
        private String valueText = "—";
        private Color valueColor = UiTheme.TEXT_FAINT;

        MetricTile(String keyText) {
            this.keyText = keyText;
            setOpaque(false);
        }

        void setValue(String value, Color color) {
            String v = value == null ? "" : value;
            Color c = color == null ? UiTheme.TEXT_FAINT : color;
            if (v.equals(valueText) && c.equals(valueColor)) {
                return;
            }
            valueText = v;
            valueColor = c;
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(96, 58);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            int w = getWidth();
            int h = getHeight();
            RoundRectangle2D shape = UiTheme.roundRect(0.5f, 0.5f, w - 1f, h - 1f, 12f);
            g2.setColor(UiTheme.alpha(Color.WHITE, .03));
            g2.fill(shape);
            g2.setColor(UiTheme.alpha(Color.WHITE, .065));
            g2.setStroke(new BasicStroke(1f));
            g2.draw(shape);

            g2.setFont(UiTheme.font(Font.PLAIN, 11f));
            g2.setColor(UiTheme.TEXT_DIM);
            FontMetrics kfm = g2.getFontMetrics();
            g2.drawString(keyText, 14, 11 + kfm.getAscent());

            g2.setFont(UiTheme.font(Font.BOLD, 15.5f));
            g2.setColor(valueColor);
            FontMetrics vfm = g2.getFontMetrics();
            String shown = ElidedLabel.endElide(valueText, vfm, w - 28);
            int baseline = 11 + kfm.getHeight() + 4 + vfm.getAscent();
            g2.drawString(shown, 14, Math.min(baseline, h - 8));
            g2.dispose();
        }
    }

    /** 自绘胶囊按钮。 */
    static class PillButton extends JButton {

        enum Style { GHOST, GHOST_PRIMARY, GHOST_ACTIVE, BTN_START, BTN_STOP, MINI, MINI_STRONG, LINK }

        private Style style;
        private boolean hover;

        PillButton(String text, Style style) {
            super(text);
            this.style = style;
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setFocusable(false);
            setRolloverEnabled(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            applyStyle();
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    setHover(true);
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    setHover(false);
                }
            });
        }

        /** 切换按钮样式（例如日志按钮在 GHOST / GHOST_ACTIVE 之间切换）。 */
        void setButtonStyle(Style next) {
            if (next == null || next == style) {
                return;
            }
            style = next;
            applyStyle();
            revalidate();
            repaint();
        }

        private void applyStyle() {
            switch (style) {
                case GHOST, GHOST_PRIMARY, GHOST_ACTIVE -> {
                    setFont(UiTheme.font(style == Style.GHOST ? Font.PLAIN : Font.BOLD, 13f));
                    setBorder(new EmptyBorder(8, 14, 8, 14));
                }
                case BTN_START, BTN_STOP -> {
                    setFont(UiTheme.font(Font.BOLD, 13f));
                    setBorder(new EmptyBorder(8, 18, 8, 18));
                }
                case MINI, MINI_STRONG -> {
                    setFont(UiTheme.font(Font.PLAIN, 11.5f));
                    setBorder(new EmptyBorder(4, 10, 4, 10));
                }
                default -> {
                    setFont(UiTheme.font(Font.PLAIN, 12f));
                    setBorder(new EmptyBorder(5, 10, 5, 10));
                }
            }
        }

        void setHover(boolean h) {
            if (hover != h) {
                hover = h;
                repaint();
            }
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            Insets in = getInsets();
            String t = getText();
            int tw = t == null ? 0 : fm.stringWidth(t);
            return new Dimension(in.left + in.right + tw, in.top + in.bottom + fm.getHeight());
        }

        @Override
        public Dimension getMinimumSize() {
            return getPreferredSize();
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            int w = getWidth();
            int h = getHeight();
            boolean on = isEnabled();
            boolean hov = on && hover;
            if (!on) {
                g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.32f));
            }
            Color bg = null;
            Color border = null;
            Paint bgPaint = null;
            Color fg;
            float radius = 9f;
            switch (style) {
                case GHOST -> {
                    bg = UiTheme.alpha(Color.WHITE, hov ? .08 : .045);
                    border = UiTheme.alpha(Color.WHITE, hov ? .17 : .10);
                    fg = UiTheme.TEXT_SOFT;
                    radius = 10f;
                }
                case GHOST_PRIMARY -> {
                    bg = UiTheme.alpha(new Color(0x10b981), hov ? .23 : .14);
                    border = UiTheme.alpha(new Color(0x34d399), hov ? .55 : .40);
                    fg = new Color(0xd6fbe6);
                    radius = 10f;
                }
                case GHOST_ACTIVE -> {
                    bg = UiTheme.alpha(new Color(0x3b82f6), hov ? .25 : .16);
                    border = UiTheme.alpha(new Color(0x60a5fa), hov ? .60 : .45);
                    fg = new Color(0xdbeafe);
                    radius = 10f;
                }
                case BTN_START -> {
                    bgPaint = UiTheme.linear(0, 0,
                            hov ? new Color(0x6ee7a0) : new Color(0x4ade80),
                            w, h, hov ? new Color(0x34d399) : new Color(0x22c55e));
                    fg = new Color(0x052e16);
                }
                case BTN_STOP -> {
                    bg = UiTheme.alpha(new Color(0xef4444), hov ? .17 : .09);
                    border = UiTheme.alpha(new Color(0xef4444), hov ? .50 : .36);
                    fg = UiTheme.RED_LIGHT;
                }
                case MINI -> {
                    bg = UiTheme.alpha(Color.WHITE, hov ? .09 : .04);
                    border = UiTheme.alpha(Color.WHITE, hov ? .16 : .10);
                    fg = new Color(0xa9b8c9);
                    radius = 7f;
                }
                case MINI_STRONG -> {
                    bg = UiTheme.alpha(new Color(0x3b82f6), hov ? .22 : .13);
                    border = UiTheme.alpha(new Color(0x60a5fa), hov ? .50 : .36);
                    fg = new Color(0xcfe8ff);
                    radius = 7f;
                }
                default -> {
                    bg = hov ? UiTheme.alpha(Color.WHITE, .06) : null;
                    border = null;
                    fg = hov ? new Color(0xdbeafe) : new Color(0x94a5b9);
                    radius = 8f;
                }
            }
            RoundRectangle2D shape = UiTheme.roundRect(0.5f, 0.5f, w - 1f, h - 1f, radius);
            if (bgPaint != null) {
                g2.setPaint(bgPaint);
                g2.fill(shape);
            } else if (bg != null) {
                g2.setColor(bg);
                g2.fill(shape);
            }
            if (border != null) {
                g2.setColor(border);
                g2.setStroke(new BasicStroke(1f));
                g2.draw(shape);
            }
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            String t = getText() == null ? "" : getText();
            int tx = (w - fm.stringWidth(t)) / 2;
            int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
            g2.setColor(fg);
            g2.drawString(t, tx, ty);
            g2.dispose();
        }
    }

    /** 功能卡片底板：悬停时边框与底色提亮。 */
    static class CardPanel extends SurfacePanel {

        private boolean hover;

        CardPanel() {
            super(null);
            setLayout(new java.awt.BorderLayout());
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    setHover(true);
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    Point p = getMousePosition(true);
                    if (p == null) {
                        setHover(false);
                    }
                }
            });
        }

        private void setHover(boolean h) {
            if (hover != h) {
                hover = h;
                repaint();
            }
        }

        @Override
        protected void paintSurface(Graphics2D g, int w, int h) {
            RoundRectangle2D shape = UiTheme.roundRect(0.5f, 0.5f, w - 1f, h - 1f, 16f);
            Color top = hover ? new Color(0x19212d) : UiTheme.SURFACE_TOP;
            Color bottom = hover ? new Color(0x131925) : UiTheme.SURFACE_BOTTOM;
            g.setPaint(UiTheme.linear(0, 0, top, w, h, bottom));
            g.fill(shape);
            g.setColor(UiTheme.alpha(Color.WHITE, hover ? .15 : .075));
            g.setStroke(new BasicStroke(1f));
            g.draw(shape);
        }
    }

    /** 卡片右下角的圆形箭头。 */
    static class ArrowBadge extends JComponent {

        ArrowBadge() {
            setOpaque(false);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(28, 28);
        }

        @Override
        public Dimension getMinimumSize() {
            return getPreferredSize();
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            float w = getWidth();
            float h = getHeight();
            g2.setColor(UiTheme.alpha(Color.WHITE, .06));
            g2.fill(new Ellipse2D.Float(0.5f, 0.5f, w - 1f, h - 1f));
            g2.setColor(UiTheme.alpha(Color.WHITE, .10));
            g2.setStroke(new BasicStroke(1f));
            g2.draw(new Ellipse2D.Float(0.5f, 0.5f, w - 1f, h - 1f));
            g2.setColor(new Color(0xcfdae7));
            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float cx = w / 2f;
            float cy = h / 2f;
            g2.draw(new Line2D.Float(cx - 4.5f, cy, cx + 4f, cy));
            Path2D.Float arrow = new Path2D.Float();
            arrow.moveTo(cx + 0.5f, cy - 3.6f);
            arrow.lineTo(cx + 4.2f, cy);
            arrow.lineTo(cx + 0.5f, cy + 3.6f);
            g2.draw(arrow);
            g2.dispose();
        }
    }

    /** 日志抽屉标题前的小图标。 */
    static class DrawerIcon extends JComponent {

        DrawerIcon() {
            setOpaque(false);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(14, 14);
        }

        @Override
        public Dimension getMinimumSize() {
            return getPreferredSize();
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            g2.setColor(new Color(0x7dd3fc));
            g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float x = 1.5f;
            float w = getWidth() - 3f;
            g2.draw(new Line2D.Float(x, 3f, x + w, 3f));
            g2.draw(new Line2D.Float(x, getHeight() / 2f, x + w, getHeight() / 2f));
            g2.draw(new Line2D.Float(x, getHeight() - 3f, x + w, getHeight() - 3f));
            g2.dispose();
        }
    }

    /** 深色细滚动条。 */
    static class DarkScrollBarUI extends BasicScrollBarUI {

        @Override
        protected void installDefaults() {
            super.installDefaults();
            scrollBarWidth = 10;
        }

        @Override
        protected JButton createDecreaseButton(int orientation) {
            return zeroButton();
        }

        @Override
        protected JButton createIncreaseButton(int orientation) {
            return zeroButton();
        }

        private static JButton zeroButton() {
            JButton b = new JButton();
            Dimension zero = new Dimension(0, 0);
            b.setPreferredSize(zero);
            b.setMinimumSize(zero);
            b.setMaximumSize(zero);
            b.setFocusable(false);
            return b;
        }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle r) {
            // 透明轨道，只画滑块
        }

        @Override
        protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty() || !scrollbar.isEnabled()) {
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            UiTheme.antialias(g2);
            g2.setColor(new Color(0x2a3543));
            int w = 6;
            int x = r.x + (r.width - w) / 2;
            int y = r.y + 2;
            int h = Math.max(10, r.height - 4);
            g2.fillRoundRect(x, y, w, h, w, w);
            g2.dispose();
        }
    }
}

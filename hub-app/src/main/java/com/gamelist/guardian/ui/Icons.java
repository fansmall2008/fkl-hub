package com.gamelist.guardian.ui;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.InputStream;

/**
 * 图标加载：优先使用打包资源 /icon/guardian.png，缺失时用代码绘制一个简单图标兜底。
 */
public final class Icons {

    private Icons() {
    }

    public static BufferedImage loadImage(int size) {
        try (InputStream in = Icons.class.getResourceAsStream("/icon/guardian.png")) {
            if (in != null) {
                BufferedImage src = ImageIO.read(in);
                if (src != null) {
                    BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
                    Graphics2D g = out.createGraphics();
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.drawImage(src, 0, 0, size, size, null);
                    g.dispose();
                    return out;
                }
            }
        } catch (Exception ignored) {
            // 使用兜底图标
        }
        return fallbackIcon(size);
    }

    private static BufferedImage fallbackIcon(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0x2563EB));
        g.fillRoundRect(0, 0, size, size, size / 4, size / 4);
        g.setColor(Color.WHITE);
        int[] xs = {size * 3 / 8, size * 3 / 8, size * 2 / 3};
        int[] ys = {size / 4, size * 3 / 4, size / 2};
        g.fillPolygon(xs, ys, 3);
        g.dispose();
        return img;
    }
}

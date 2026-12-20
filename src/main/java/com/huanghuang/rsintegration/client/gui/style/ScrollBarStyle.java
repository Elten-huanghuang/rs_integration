package com.huanghuang.rsintegration.client.gui.style;


import com.huanghuang.rsintegration.config.PlanUiConfig.Color;

import net.minecraft.client.gui.GuiGraphics;

/** 三栏共用的像素滚动条；短滑块的高度与 RS 原生滚动条一致。 */
public final class ScrollBarStyle {
    public static final int WIDTH = 12;
    public static final int COMPACT_WIDTH = 7;
    public static final int THUMB_HEIGHT = 15;
    public static final int CONTENT_GAP = 3;

    private ScrollBarStyle() {}

    public static int thumbHeight(int height) { return Math.min(height, THUMB_HEIGHT); }

    public static int thumbTop(int height, int offset, int maximum) {
        return maximum <= 0 ? 0 : (int) ((long) (height - thumbHeight(height))
                * Math.max(0, Math.min(offset, maximum)) / maximum);
    }

    public static void render(GuiGraphics graphics, int x, int y, int width, int height,
                              int offset, int maximum, boolean hovered) {
        if (maximum <= 0 || height <= 0) return;
        scrollRail(graphics, x, y, width, height, y + thumbTop(height, offset, maximum),
                thumbHeight(height), Color.BORDER.value(), (hovered ? Color.ACCENT : Color.MUTED).value());
    }
    /** Keep the one-pixel track centered within the visible grip, independent of the hit area. */
    public static void scrollRail(GuiGraphics g, int x, int top, int width, int height,
                                  int thumbY, int thumbH, int trackColor, int thumbColor) {
        if (height <= 0 || width <= 0 || thumbH <= 0) return;
        int center = x + width / 2;
        int y = Math.max(top, Math.min(top + height - thumbH, thumbY));
        g.fill(center, top, center + 1, top + height, trackColor);
        g.fill(center - 1, y, center + 2, Math.min(top + height, y + thumbH), thumbColor);
    }

}

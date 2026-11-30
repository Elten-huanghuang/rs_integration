package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.PlanUiDraw;
import net.minecraft.client.gui.GuiGraphics;

/** 三栏共用的工业像素滚动条；轨道采用内凹槽，滑块沿用统一斜角与主题高亮。 */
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
        if (width <= 2 || height <= 2) return;
        PlanUiDraw.well(graphics, x, y, width, height);
        boolean enabled = maximum > 0;
        int thumbH = thumbHeight(height - 2);
        int top = y + 1 + thumbTop(height - 2, offset, maximum);
        int fill = !enabled ? Color.SURFACE.value()
                : hovered ? Color.SELECTED.value() : Color.BUTTON.value();
        int border = !enabled ? Color.BORDER.value()
                : hovered ? Color.ACCENT.value() : Color.ACTIVE_BORDER.value();
        PlanUiDraw.bevelButton(graphics, x + 1, top, Math.max(2, width - 2), Math.max(4, thumbH), fill, border, false);
        if (width >= 7 && thumbH >= 10) {
            int grip = enabled ? (hovered ? Color.ACCENT.value() : Color.MUTED.value()) : Color.DISABLED.value();
            int middle = top + thumbH / 2;
            int inset = Math.min(3, Math.max(2, (width - 2) / 3));
            graphics.fill(x + inset, middle - 2, x + width - inset, middle - 1, grip);
            graphics.fill(x + inset, middle + 1, x + width - inset, middle + 2, grip);
        }
    }
}

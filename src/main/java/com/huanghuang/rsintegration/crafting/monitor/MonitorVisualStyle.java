package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.CraftingUiStyle;
import com.huanghuang.rsintegration.config.CraftingUiColors;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import net.minecraft.client.gui.GuiGraphics;

import javax.annotation.Nullable;

/** 监控器局部样式：统一细边框，用窄色条和浅底色表达状态。 */
public final class MonitorVisualStyle {
    private MonitorVisualStyle() {}

    public static int blend(int base, int tint, int percent) {
        int inverse = 100 - percent;
        int red = ((base >>> 16 & 255) * inverse + (tint >>> 16 & 255) * percent) / 100;
        int green = ((base >>> 8 & 255) * inverse + (tint >>> 8 & 255) * percent) / 100;
        int blue = ((base & 255) * inverse + (tint & 255) * percent) / 100;
        int alpha = ((base >>> 24) * inverse + (tint >>> 24) * percent) / 100;
        return alpha << 24 | red << 16 | green << 8 | blue;
    }

    public static void cell(GuiGraphics graphics, int x, int y, int width, int height,
                            int statusColor, boolean hovered) {
        drawCell(graphics, x, y, width, height, statusColor, hovered,
                CraftingUiStyle.canvas(), CraftingUiStyle.highlight(), CraftingUiStyle.border());
    }

    public static void materialCell(GuiGraphics graphics, int x, int y, int width, int height,
                                    @Nullable MonitorCellStyle style, boolean hovered) {
        // 石英机壳保留主分支的材料状态对比，其他主题仍使用自己的配色。
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.QUARTZ;
        int canvas = gridColor(CraftingUiColors.CANVAS, classic);
        int status = style == null ? canvas : gridColor(style.colorKey(), classic);
        drawCell(graphics, x, y, width, height, status, hovered, canvas,
                gridColor(CraftingUiColors.HIGHLIGHT, classic), gridColor(CraftingUiColors.BORDER, classic));
    }

    private static int gridColor(CraftingUiColors color, boolean classic) {
        return classic ? color.defaultArgb() : color.argb();
    }

    private static void drawCell(GuiGraphics graphics, int x, int y, int width, int height,
                                 int statusColor, boolean hovered, int canvas, int highlight, int border) {
        int base = blend(canvas, statusColor, 28);
        if (hovered) base = blend(base, highlight, 18);
        graphics.fill(x, y, x + width, y + height, base);
        graphics.fill(x, y, x + width, y + 1, blend(base, highlight, 30));
        graphics.fill(x, y + height - 1, x + width, y + height, blend(base, border, 38));
        graphics.fill(x + width - 1, y + 1, x + width, y + height - 1, blend(base, border, 25));
        graphics.fill(x, y + 1, x + 2, y + height - 1, statusColor);
    }
}

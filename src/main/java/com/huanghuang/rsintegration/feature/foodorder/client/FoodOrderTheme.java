package com.huanghuang.rsintegration.feature.foodorder.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderKind;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;

@OnlyIn(Dist.CLIENT)
public final class FoodOrderTheme {

    private FoodOrderTheme() {}

    public static void panel(GuiGraphics graphics, int x, int y, int width, int height) {
        PlanSurface.frame(graphics, x, y, width, height, Color.FRAME.value(), Color.NODE_BORDER.value());
    }

    public static void header(GuiGraphics graphics, Font font, Component title,
                              int x, int y, int width, int height) {
        PlanControlIcon.LIST.paint(graphics, x + 14, y + height / 2, 12, Color.ACCENT.value());
        graphics.drawString(font, title, x + 26, y + (height - 8) / 2, Color.TEXT.value(), false);
        int rim = PlanSurface.frameInset();
        divider(graphics, x + rim, y + height - 1, width - 2 * rim);
    }

    public static void led(GuiGraphics graphics, int x, int y, int color) {
        graphics.fill(x + 1, y, x + 3, y + 4, color);
        graphics.fill(x, y + 1, x + 4, y + 3, color);
    }

    public static void card(GuiGraphics graphics, int x, int y, int width, int height) {
        PlanSurface.button(graphics, x, y, width, height, Color.SURFACE.value(), Color.BORDER.value());
    }

    public static void listFrame(GuiGraphics graphics, int x, int y, int width, int height) {
        graphics.fill(x, y, x + width, y + height, Color.BACKGROUND.value());
        graphics.fill(x, y, x + width, y + 1, Color.BORDER.value());
        graphics.fill(x, y + height - 1, x + width, y + height, Color.BORDER.value());
    }

    public static void slot(GuiGraphics graphics, int x, int y, int size, boolean selected) {
        graphics.fill(x, y, x + size, y + size, selected ? Color.SELECTED.value() : Color.BACKGROUND.value());
        graphics.fill(x + 2, y + size - 1, x + size - 2, y + size,
                selected ? Color.ACCENT.value() : Color.NODE_BORDER.value());
    }

    public static void sectionLabel(GuiGraphics graphics, Font font, Component text,
                                    int x, int y, int color) {
        led(graphics, x, y + 2, Color.ACCENT.value());
        graphics.drawString(font, text, x + 7, y, color, false);
    }

    public static void divider(GuiGraphics graphics, int x, int y, int width) {
        graphics.fill(x, y, x + width, y + 1, Color.BORDER.value());
    }

    public static void progressBar(GuiGraphics graphics, int x, int y,
                                   int width, int height, int percent) {
        int filled = width * Math.max(0, Math.min(100, percent)) / 100;
        graphics.fill(x, y, x + width, y + height, Color.BORDER.value());
        if (filled > 0) {
            graphics.fill(x, y, x + filled, y + height, Color.READY.value());
        }
    }

    public static void scrollbar(GuiGraphics graphics, int x, int y, int height,
                                 int scroll, int total, int visible) {
        if (total > visible && visible > 0 && height > 0) {
            int maxScroll = Math.max(1, total - visible);
            int barHeight = Math.min(height, Math.max(12, height * visible / total));
            int barY = y + (height - barHeight) * Math.min(Math.max(scroll, 0), maxScroll) / maxScroll;
            UiDraw.scrollRail(graphics, x, y, 3, height, barY, barHeight, Color.BORDER.value(), Color.ACCENT.value());
        }
    }

    public static void emptyArt(GuiGraphics graphics, int x, int y) {
        graphics.fill(x - 12, y - 7, x + 12, y + 7, Color.BORDER.value());
        graphics.fill(x - 11, y - 8, x - 1, y + 5, Color.SURFACE.value());
        graphics.fill(x + 1, y - 8, x + 11, y + 5, Color.SURFACE.value());
        for (int row = 0; row < 3; row++) {
            graphics.fill(x - 9, y - 5 + row * 3, x - 3, y - 4 + row * 3, Color.BORDER.value());
            graphics.fill(x + 3, y - 5 + row * 3, x + 9, y - 4 + row * 3, Color.BORDER.value());
        }
        graphics.fill(x + 6, y - 8, x + 8, y - 2, Color.ACCENT.value());
    }

    public static void button(GuiGraphics graphics, Font font, Component message,
                              int x, int y, int width, int height,
                              boolean hovered, boolean active) {
        int fill = !active ? Color.BACKGROUND.value() : hovered ? Color.SELECTED.value() : Color.BUTTON.value();
        PlanSurface.button(graphics, x, y, width, height, fill, active && hovered ? Color.ACCENT.value() : Color.BORDER.value());
        String text = font.plainSubstrByWidth(message.getString(), width - 6);
        graphics.drawString(font, text, x + (width - font.width(text)) / 2,
                y + (height - 8) / 2, active ? Color.TEXT.value() : Color.MUTED.value(), false);
    }

    public static void bookmark(GuiGraphics graphics, Font font, Component message,
                                int x, int y, int width, int height,
                                boolean hovered, boolean favorite) {
        if (hovered) PlanSurface.button(graphics, x, y, width, height, Color.HOVER.value(), Color.BORDER.value());
        (favorite ? PlanControlIcon.STAR_FILLED : PlanControlIcon.STAR).paint(graphics,
                x + width / 2, y + height / 2, 12, favorite || hovered ? Color.WARNING.value() : Color.MUTED.value());
    }

    /** 与原版一致的状态颜色：就绪绿、缺料/机器蓝、等待/无配方红、索引灰。 */
    public static int statusColor(FoodOrderKind kind) {
        return switch (kind) {
            case READY -> Color.READY.value();
            case MISSING, NO_MACHINE -> Color.ACCENT.value();
            case WAITING, LOCKED, NORECIPE -> Color.ERROR.value();
            case INDEXING -> Color.MUTED.value();
        };
    }
}

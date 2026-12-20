package com.huanghuang.rsintegration.client.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** Leaf drawing primitives shared across all RSI client screens (scrollbars, ellipsize, borders, wrapping). */
@OnlyIn(Dist.CLIENT)
public final class UiDraw {
    private UiDraw() {}

    public static List<String> wrap(Font font, @Nullable String value, int width) {
        if (value == null || value.isEmpty()) return List.of();
        int maxW = Math.max(1, width);
        List<String> lines = new ArrayList<>();
        for (String paragraph : value.split("\\R", -1)) {
            if (paragraph.isEmpty()) { lines.add(""); continue; }
            String rem = paragraph;
            while (!rem.isEmpty()) {
                String line = font.plainSubstrByWidth(rem, maxW);
                if (line.isEmpty()) line = rem.substring(0, rem.offsetByCodePoints(0, 1));
                lines.add(line);
                rem = rem.substring(line.length()).stripLeading();
            }
        }
        return lines;
    }

    public static String ellipsize(Font font, @Nullable String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) return "";
        if (font.width(text) <= maxWidth) return text;
        String suffix = "…";
        int suffixWidth = font.width(suffix);
        if (maxWidth <= suffixWidth) return font.plainSubstrByWidth(suffix, maxWidth);
        return font.plainSubstrByWidth(text, maxWidth - suffixWidth) + suffix;
    }

    public static void scrollbar(GuiGraphics g, UiScroll scroll, int trackX, int trackTop,
                                 int trackHeight, int trackWidth, int minThumb, int trackColor, int thumbColor) {
        if (!scroll.canScroll() || trackHeight <= minThumb) return;
        int thumbH = scroll.thumbHeight(trackHeight, minThumb);
        int thumbY = scroll.thumbY(trackTop, trackHeight, thumbH);
        scrollRail(g, trackX, trackTop, trackWidth, trackHeight, thumbY, thumbH, trackColor, thumbColor);
    }

    /** Keep the one-pixel track centered within the visible grip, independent of the hit area. */
    public static void scrollRail(GuiGraphics g, int x, int top, int width, int height,
                                  int thumbY, int thumbH, int trackColor, int thumbColor) {
        com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle.scrollRail(
                g, x, top, width, height, thumbY, thumbH, trackColor, thumbColor);
    }

    public static void outline(GuiGraphics g, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0) return;
        g.fill(x, y, x + w, y + 1, color);
        g.fill(x, y + h - 1, x + w, y + h, color);
        g.fill(x, y + 1, x + 1, y + h - 1, color);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
    }

    public static void box(GuiGraphics g, UiRect r, int fill, int border) {
        if (r.isEmpty()) return;
        g.fill(r.x(), r.y(), r.right(), r.bottom(), border);
        if (r.w() > 2 && r.h() > 2) g.fill(r.x() + 1, r.y() + 1, r.right() - 1, r.bottom() - 1, fill);
    }

    public static void centeredText(GuiGraphics g, Font font, String text, UiRect r, int color) {
        String fit = ellipsize(font, text, Math.max(0, r.w() - 6));
        g.drawString(font, fit, r.x() + (r.w() - font.width(fit)) / 2,
                r.y() + (r.h() - font.lineHeight) / 2, color, false);
    }
}

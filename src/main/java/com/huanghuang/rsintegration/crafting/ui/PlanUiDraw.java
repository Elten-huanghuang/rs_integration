package com.huanghuang.rsintegration.crafting.ui;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundRenderer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** 使用原版 GUI 批次绘制 5 层明度工业斜角材质，避免即时三角扇受整合包深度/剔除状态影响而消失。 */
public final class PlanUiDraw {
    private PlanUiDraw() {}

    public static void rounded(GuiGraphics g, float x, float y, float w, float h, float radius, int color) {
        if (w <= 0 || h <= 0) return;
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) radius = 0;
        if (g instanceof PlanGraphics && radius >= 2 && w >= 8 && h >= 8) {
            PlanSurface.button(g, Math.round(x), Math.round(y), Math.round(w), Math.round(h), color, 0);
            return;
        }
        int left = Math.round(x), top = Math.round(y), right = Math.round(x + w), bottom = Math.round(y + h);
        int r = Math.max(0, Math.min(Math.round(radius), Math.min((right - left) / 2, (bottom - top) / 2)));
        if (r <= 1) { g.fill(left, top, right, bottom, color); return; }
        g.fill(left, top + r, right, bottom - r, color);
        for (int row = 0; row < r; row++) {
            double dy = r - row - 0.5;
            int inset = (int) Math.ceil(r - Math.sqrt(r * r - dy * dy));
            g.fill(left + inset, top + row, right - inset, top + row + 1, color);
            g.fill(left + inset, bottom - row - 1, right - inset, bottom - row, color);
        }
    }

    public static void roundedGradient(GuiGraphics g, float x, float y, float w, float h,
                                       float radius, int top, int bottom) {
        rounded(g, x, y, w, h, radius, top);
    }

    /** 锐利 1px 直角边框：无缺角锯齿，且在半透明玻璃主题下不在底板下重复铺色。 */
    public static void framed(GuiGraphics g, float x, float y, float w, float h,
                              float radius, int fill, int border) {
        if (w <= 0 || h <= 0) return;
        int left = Math.round(x), top = Math.round(y), right = Math.round(x + w), bottom = Math.round(y + h);
        if (right <= left || bottom <= top) return;
        if (radius >= 2 && w >= 8 && h >= 8 && g instanceof PlanGraphics) {
            PlanSurface.button(g, left, top, right - left, bottom - top, fill, border);
            return;
        }
        g.fill(left, top, right, top + 1, border);
        g.fill(left, bottom - 1, right, bottom, border);
        if (bottom - top > 2) {
            g.fill(left, top + 1, left + 1, bottom - 1, border);
            g.fill(right - 1, top + 1, right, bottom - 1, border);
            if (right - left > 2) {
                g.fill(left + 1, top + 1, right - 1, bottom - 1, fill);
            }
        }
    }

    /** 第 3 层：内凹容器 (MC Well) —— 左上深阴影 + 右下微光，建立仓储工业纵深。 */
    public static void well(GuiGraphics g, int x, int y, int w, int h) {
        if (w <= 2 || h <= 2) return;
        CraftingUiTheme theme = CraftingUiTheme.current();
        int bg = Color.BACKGROUND.value();
        if (theme.isGlass()) {
            framed(g, x, y, w, h, 2, bg, Color.BORDER.value());
            int innerEdge = theme.isLightGlass() ? 0x36FFFFFF : 0x20CBE7FF;
            g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, innerEdge);
            g.fill(x + w - 2, y + 1, x + w - 1, y + h - 2, innerEdge);
            return;
        }
        boolean light = isLight(bg);
        boolean windowImage = UiBackgroundRenderer.hasActiveRenderBackground();
        int wellFill = darken(bg, light ? 0.08f : 0.22f);
        if (windowImage) wellFill = withAlpha(wellFill, 0x52);
        int topLeft = darken(bg, light ? 0.36f : 0.55f);
        int bottomRight = light ? lighten(bg, 0.28f) : withAlpha(0xFFFFFFFF, 0x16);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, wellFill);
        g.fill(x, y, x + w, y + 1, topLeft);
        g.fill(x, y + 1, x + 1, y + h, topLeft);
        g.fill(x + 1, y + h - 1, x + w, y + h, bottomRight);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, bottomRight);
    }

    /** 第 5 层：1px 深凹物品槽 (MC Slot)，彻底替代亮白底板；可选语义边圈用于催化/燃料/输出槽。 */
    public static void slot(GuiGraphics g, int x, int y, int w, int h) {
        slot(g, x, y, w, h, 0);
    }

    public static void slot(GuiGraphics g, int x, int y, int w, int h, int rimColor) {
        if (w <= 2 || h <= 2) return;
        CraftingUiTheme theme = CraftingUiTheme.current();
        int bg = Color.BACKGROUND.value();
        boolean light = isLight(bg);
        if (theme == CraftingUiTheme.CLASSIC && rimColor == 0) {
            g.fill(x, y, x + w, y + h, 0xFFFFFFFF);
            g.fill(x, y, x + w - 1, y + h - 1, 0xFF373737);
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFF8B8B8B);
            return;
        }
        int slotFill = theme.isGlass()
                ? withAlpha(darken(bg, 0.30f), theme.isLightGlass() ? 0x5A : 0x72)
                : darken(bg, light ? 0.20f : 0.42f);
        int topLeft = darken(bg, light ? 0.52f : 0.72f);
        int bottomRight = light ? 0xCCFFFFFF : withAlpha(0xFFFFFFFF, 0x20);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, slotFill);
        if (rimColor != 0) {
            int rim = withAlpha(rimColor, 0xCC);
            g.fill(x, y, x + w, y + 1, rim);
            g.fill(x, y + h - 1, x + w, y + h, rim);
            g.fill(x, y + 1, x + 1, y + h - 1, rim);
            g.fill(x + w - 1, y + 1, x + w, y + h - 1, rim);
        } else {
            g.fill(x, y, x + w, y + 1, topLeft);
            g.fill(x, y + 1, x + 1, y + h, topLeft);
            g.fill(x + 1, y + h - 1, x + w, y + h, bottomRight);
            g.fill(x + w - 1, y + 1, x + w, y + h - 1, bottomRight);
        }
    }

    /** 第 4 层：微凸物料/步骤卡片，支持左侧 2px 状态色条。 */
    public static void card(GuiGraphics g, int x, int y, int w, int h,
                            int fill, int border, int accentStripe) {
        if (w <= 2 || h <= 2) return;
        CraftingUiTheme theme = CraftingUiTheme.current();
        boolean light = isLight(fill);
        if (theme.isGlass()) {
            framed(g, x, y, w, h, 2, fill, border);
            glassSpecular(g, x, y, w, h, theme.isLightGlass(), false);
        } else {
            g.fill(x, y, x + w, y + 1, border);
            g.fill(x, y + h - 1, x + w, y + h, border);
            g.fill(x, y + 1, x + 1, y + h - 1, border);
            g.fill(x + w - 1, y + 1, x + w, y + h - 1, border);
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
            int hi = light ? 0x60FFFFFF : 0x14FFFFFF;
            int lo = light ? 0x24000000 : 0x45000000;
            g.fill(x + 1, y + 1, x + w - 1, y + 2, hi);
            g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, lo);
        }
        if (accentStripe != 0 && w > 4 && h > 4) {
            g.fill(x + 1, y + 1, x + 3, y + h - 1, accentStripe);
        }
    }

    /** 工业立体斜角按钮（支持选中凹陷/微凸光泽）。 */
    public static void bevelButton(GuiGraphics g, int x, int y, int w, int h,
                                   int fill, int border, boolean pressed) {
        if (w <= 2 || h <= 2) return;
        if (PlanUiConfig.renderingMoonlight()) {
            framed(g, x, y, w, h, 3, fill, border);
            return;
        }
        CraftingUiTheme theme = CraftingUiTheme.current();
        if (theme.usesVanillaEdges()) {
            PlanSurface.button(g, x, y, w, h, fill, border);
            return;
        }
        if (theme.isGlass()) {
            framed(g, x, y, w, h, 2, fill, border);
            glassSpecular(g, x, y, w, h, theme.isLightGlass(), pressed);
            return;
        }
        boolean light = isLight(fill);
        g.fill(x, y, x + w, y + 1, border);
        g.fill(x, y + h - 1, x + w, y + h, border);
        g.fill(x, y + 1, x + 1, y + h - 1, border);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, border);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        int topEdge = pressed ? 0x38000000 : (light ? 0x70FFFFFF : 0x1FFFFFFF);
        int botEdge = pressed ? 0x16FFFFFF : (light ? 0x28000000 : 0x4A000000);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, topEdge);
        g.fill(x + 1, y + 2, x + 2, y + h - 1, topEdge);
        g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, botEdge);
        g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, botEdge);
    }

    /** 玻璃质感公共高光与表面光泽：顶/左晶亮边缘 + 顶部柔光渐变，强化玻璃折射与通透层次。 */
    public static void glassSpecular(GuiGraphics g, int x, int y, int w, int h,
                                     boolean lightGlass, boolean pressed) {
        com.huanghuang.rsintegration.client.gui.style.CraftingUiStyle.glassSpecular(
                g, x, y, w, h, lightGlass, pressed);
    }

    public static void textBackdrop(GuiGraphics g, Font font, int x, int y, String text, int color) {
        g.fill(x - 2, y - 1, x + font.width(text) + 2, y + font.lineHeight + 1, color);
    }

    /**
     * Minecraft 字体行高 9px 但实际字形视觉高度为 8px（含汉字与大写字母）。
     * 使用 (boxHeight - 8) / 2 确保所有按钮、胶囊、输入框、状态点与标题严格处于同一光学水平基线。
     */
    public static int textCenterY(Font font, int boxY, int boxHeight) {
        return textCenterY(font == null ? 9 : font.lineHeight, boxY, boxHeight);
    }

    public static int textCenterY(int lineHeight, int boxY, int boxHeight) {
        int glyphH = Math.max(1, lineHeight - 1);
        return boxY + (boxHeight - glyphH) / 2;
    }

    /** 单层克制像素投影，避免在浅色界面上堆叠出多层灰色阶梯外框。 */
    public static void dropShadow(GuiGraphics g, int x, int y, int w, int h, int layers) {
        if (w <= 0 || h <= 0 || layers <= 0) return;
        boolean light = isLight(Color.PANEL.value());
        int offset = Math.max(1, Math.min(layers, 3));
        int alpha = light ? 0x22 : 0x4A;
        g.fill(x + offset, y + offset, x + w + offset, y + h + offset, alpha << 24);
    }

    /** 指向右侧触发控件的 4px 像素指示三角，增强二级浮层与触发行的视觉归属感。 */
    public static void popoverCaretRight(GuiGraphics g, int rightX, int centerY, int fill, int border) {
        for (int i = 0; i < 4; i++) {
            int half = 3 - i;
            g.fill(rightX + i, centerY - half - 1, rightX + i + 1, centerY + half + 2, border);
            if (half > 0) {
                g.fill(rightX + i, centerY - half, rightX + i + 1, centerY + half + 1, fill);
            }
        }
    }

    /** 指向正上方或正下方触发按钮的 4px 像素指示三角。 */
    public static void popoverCaretVertical(GuiGraphics g, int centerX, int edgeY, boolean pointingUp, int fill, int border) {
        int dir = pointingUp ? -1 : 1;
        for (int i = 0; i < 4; i++) {
            int half = 3 - i;
            int py = edgeY + dir * i;
            g.fill(centerX - half - 1, py, centerX + half + 2, py + 1, border);
            if (half > 0) {
                g.fill(centerX - half, py, centerX + half + 1, py + 1, fill);
            }
        }
    }

    public static boolean isLight(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int gr = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return (r * 299 + gr * 587 + b * 114) / 1000 > 138;
    }

    public static int darken(int argb, float amount) {
        float keep = Math.max(0f, Math.min(1f, 1f - amount));
        int a = (argb >>> 24) & 0xFF;
        int r = Math.round(((argb >>> 16) & 0xFF) * keep);
        int gr = Math.round(((argb >>> 8) & 0xFF) * keep);
        int b = Math.round((argb & 0xFF) * keep);
        return (a << 24) | (r << 16) | (gr << 8) | b;
    }

    public static int lighten(int argb, float amount) {
        float k = Math.max(0f, Math.min(1f, amount));
        int a = (argb >>> 24) & 0xFF;
        int r = Math.min(255, Math.round(((argb >>> 16) & 0xFF) + (255 - ((argb >>> 16) & 0xFF)) * k));
        int gr = Math.min(255, Math.round(((argb >>> 8) & 0xFF) + (255 - ((argb >>> 8) & 0xFF)) * k));
        int b = Math.min(255, Math.round((argb & 0xFF) + (255 - (argb & 0xFF)) * k));
        return (a << 24) | (r << 16) | (gr << 8) | b;
    }

    public static int blend(int base, int tint, float ratio) {
        float t = Math.max(0f, Math.min(1f, ratio));
        float inv = 1f - t;
        int a = (base >>> 24) & 0xFF;
        int r = Math.round(((base >>> 16) & 0xFF) * inv + ((tint >>> 16) & 0xFF) * t);
        int gr = Math.round(((base >>> 8) & 0xFF) * inv + ((tint >>> 8) & 0xFF) * t);
        int b = Math.round((base & 0xFF) * inv + (tint & 0xFF) * t);
        return (a << 24) | (r << 16) | (gr << 8) | b;
    }

    public static int withAlpha(int argb, int alpha) {
        return (argb & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}

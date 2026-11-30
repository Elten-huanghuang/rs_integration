package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.PlanUiDraw;
import net.minecraft.client.gui.GuiGraphics;

import javax.annotation.Nullable;

/** 监控器统一 5 层工业卡片样式：左侧 2px 语义状态色条 + 克制语义微染，兼容全部 16 套主题。 */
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

    public static int stripeColor(@Nullable MonitorCellStyle style) {
        if (style == null) return Color.BORDER.value();
        return switch (style) {
            case RUNNING -> Color.ACCENT.value();
            case SCHEDULED -> Color.WARNING.value();
            case BLOCKED -> Color.ERROR.value();
            case COMPLETED -> Color.READY.value();
            case STOPPING -> Color.REFERENCE.value();
            case STORED -> Color.BORDER.value();
        };
    }

    public static void cell(GuiGraphics graphics, int x, int y, int width, int height,
                            int stripeColor, boolean hovered) {
        cell(graphics, x, y, width, height, stripeColor, false, hovered, false);
    }

    public static void cell(GuiGraphics graphics, int x, int y, int width, int height,
                            int stripeColor, boolean selected, boolean hovered, boolean alert) {
        if (width <= 2 || height <= 2) return;
        int fill = ControlCenterChrome.cardFill(selected, hovered, alert);
        int border = ControlCenterChrome.cardBorder(selected, hovered, alert);
        PlanUiDraw.card(graphics, x, y, width, height, fill, border, stripeColor);
    }

    public static void materialCell(GuiGraphics graphics, int x, int y, int width, int height,
                                    @Nullable MonitorCellStyle style, boolean hovered) {
        if (width <= 2 || height <= 2) return;
        if (style == null) {
            // 空占位格：低调内凹纹理，不抢占有效材料卡片视线
            boolean glass = CraftingUiTheme.current().isGlass();
            int emptyFill = glass
                    ? PlanUiDraw.withAlpha(Color.BACKGROUND.value(), 0x28)
                    : PlanUiDraw.darken(Color.BACKGROUND.value(), PlanUiDraw.isLight(Color.BACKGROUND.value()) ? 0.04f : 0.14f);
            int emptyBorder = PlanUiDraw.withAlpha(Color.BORDER.value(), glass ? 0x36 : 0x52);
            PlanUiDraw.framed(graphics, x, y, width, height, 0, emptyFill, emptyBorder);
            return;
        }
        boolean blocked = style == MonitorCellStyle.BLOCKED;
        boolean light = PlanUiDraw.isLight(Color.PANEL.value());
        int stripe = stripeColor(style);
        int baseFill = ControlCenterChrome.cardFill(false, hovered, blocked);
        int fill = switch (style) {
            case STORED, BLOCKED -> baseFill;
            case RUNNING, SCHEDULED, COMPLETED, STOPPING ->
                    PlanUiDraw.blend(baseFill, stripe, light ? 0.12f : 0.18f);
        };
        int border = blocked
                ? ControlCenterChrome.cardBorder(false, hovered, true)
                : (hovered ? Color.ACTIVE_BORDER.value()
                : style == MonitorCellStyle.STORED ? Color.BORDER.value()
                : PlanUiDraw.blend(Color.BORDER.value(), stripe, 0.45f));
        PlanUiDraw.card(graphics, x, y, width, height, fill, border, stripe);
    }
}

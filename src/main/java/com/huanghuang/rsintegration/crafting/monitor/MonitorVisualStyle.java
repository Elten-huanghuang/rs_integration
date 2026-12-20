package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.config.CraftingUiColors;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Shared monitor surfaces and semantic accents. */
public final class MonitorVisualStyle {
    static final int ROW_PROGRESS_HEIGHT = 3;
    static final int PROGRESS_BOTTOM_PAD = 2;

    private MonitorVisualStyle() {}

    static void overviewPlate(GuiGraphics g, int x, int y, int width, int height, int signal, boolean alert) {
        if (g instanceof PlanGraphics) {
            MonitorMoonlight.banner(g, x, y, width, height);
            return;
        }
        int surface = signal == 0 ? Color.SURFACE.value() : ControlCenterChrome.cardFill(false, false, alert);
        int border = ControlCenterChrome.cardBorder(false, false, alert);
        PlanUiDraw.framed(g, x, y, width, height, 0, surface, border);
        if (signal != 0) {
            g.fill(x, y + 1, x + 2, y + height - 1, signal);
        }
    }

    static void overviewBadge(GuiGraphics g, Font font, String label, int x, int y, int width, int color) {
        int surface = Color.PANEL.value();
        if (g instanceof PlanGraphics) {
            PlanSurface.button(g, x, y, width, 12, PlanUiDraw.blend(surface, color, 0.16f), 0);
        } else {
            PlanUiDraw.framed(g, x, y, width, 12, 0,
                    PlanUiDraw.blend(surface, color, 0.12f), PlanUiDraw.blend(surface, color, 0.40f));
        }
        g.drawString(font, label, x + 4, PlanUiDraw.textCenterY(font, y, 12), color, false);
    }

    static void well(GuiGraphics g, int x, int y, int width, int height) {
        if (g instanceof PlanGraphics) {
            PlanSurface.button(g, x, y, width, height, Color.BACKGROUND.value(), Color.BORDER.value());
        } else {
            PlanUiDraw.well(g, x, y, width, height);
        }
    }

    static void row(GuiGraphics g, int x, int y, int width, int height, int fill, int border, int stripe) {
        if (g instanceof PlanGraphics) {
            PlanSurface.button(g, x, y, width, height, fill, border);
            return;
        }
        PlanUiDraw.framed(g, x, y, width, height, 0, fill, border);
        if (stripe != 0) {
            g.fill(x + 1, y + 1, x + 3, y + height - 1, stripe);
        }
    }

    static void drawMaterialGridLines(GuiGraphics g, int x, int y, MonitorLayout layout) {
        if (g instanceof PlanGraphics) return;
        int color = CraftingUiColors.GRID_LINE.argb();
        if (CraftingUiTheme.current() == CraftingUiTheme.QUARTZ) {
            color = PlanUiDraw.blend(color, Color.BORDER.value(), 0.28f);
        }
        color = PlanUiDraw.withAlpha(color, Math.max(color >>> 24, 0x78));
        int left = x + layout.gridX();
        int top = y + layout.gridY();
        int right = x + layout.gridRight();
        int bottom = top + layout.gridHeight();
        g.renderOutline(left - 1, top - 1, right - left + 2, bottom - top + 2, color);
        for (int col = 1; col < MonitorLayout.COLUMNS; col++) {
            int edge = x + layout.cellX(col);
            g.fill(edge - MonitorLayout.CELL_GAP, top, edge, bottom, color);
        }
        for (int row = 1; row < layout.rows(); row++) {
            int edge = y + layout.cellY(row * MonitorLayout.COLUMNS);
            for (int col = 0; col < MonitorLayout.COLUMNS; col++) {
                int cellLeft = x + layout.cellX(col);
                g.fill(cellLeft, edge - MonitorLayout.CELL_GAP, cellLeft + layout.cellWidth(), edge, color);
            }
        }
    }

    public static void materialCell(GuiGraphics graphics, int x, int y, int width, int height,
                                    MonitorCellStyle style, boolean hovered) {
        if (width <= 2 || height <= 2) return;
        boolean blocked = style == MonitorCellStyle.BLOCKED;
        int stripe = materialStatusColor(style);
        int fill;
        if (CraftingUiTheme.current() == CraftingUiTheme.QUARTZ) {
            fill = PlanUiDraw.blend(Color.BACKGROUND.value(), stripe, 0.28f);
            if (hovered) fill = PlanUiDraw.blend(fill, CraftingUiColors.HIGHLIGHT.defaultArgb(), 0.18f);
        } else {
            fill = statusFill(style, stripe, false, hovered);
        }
        int border = blocked || hovered || style == MonitorCellStyle.STORED
                ? ControlCenterChrome.cardBorder(false, hovered, blocked)
                : PlanUiDraw.blend(Color.BORDER.value(), stripe, 0.45f);
        if (graphics instanceof PlanGraphics) {
            PlanSurface.button(graphics, x, y, width, height, fill, border);
            return;
        }
        graphics.fill(x, y, x + width, y + height, fill);
        graphics.fill(x, y, x + width, y + 1, PlanUiDraw.blend(fill, border, 0.20f));
        graphics.fill(x, y + height - 1, x + width, y + height, PlanUiDraw.blend(fill, border, 0.38f));
        graphics.fill(x + width - 1, y + 1, x + width, y + height - 1, PlanUiDraw.blend(fill, border, 0.25f));
        graphics.fill(x, y + 1, x + 2, y + height - 1, stripe);
    }

    static int statusFill(MonitorCellStyle style, int stripe, boolean selected, boolean hovered) {
        if (CraftingUiTheme.current() == CraftingUiTheme.QUARTZ) {
            int surface = ControlCenterChrome.cardFill(selected, hovered, false);
            return style == MonitorCellStyle.STORED ? surface : PlanUiDraw.blend(surface, stripe, 0.24f);
        }
        int surface = ControlCenterChrome.cardFill(selected, hovered, style == MonitorCellStyle.BLOCKED);
        if (style == MonitorCellStyle.STORED || style == MonitorCellStyle.BLOCKED) return surface;
        return PlanUiDraw.blend(surface, stripe, PlanUiDraw.isLight(Color.PANEL.value()) ? 0.12f : 0.18f);
    }

    static int materialStatusColor(MonitorCellStyle style) {
        var theme = CraftingUiTheme.current();
        if (theme == CraftingUiTheme.QUARTZ) return style.colorKey().defaultArgb();
        if (theme == CraftingUiTheme.CUSTOM) return style.color();
        return switch (style) {
            case STORED -> Color.BORDER.value();
            case RUNNING -> Color.ACCENT.value();
            case SCHEDULED -> Color.WARNING.value();
            case BLOCKED -> Color.ERROR.value();
            case STOPPING -> Color.REFERENCE.value();
            case COMPLETED -> Color.READY.value();
        };
    }
}

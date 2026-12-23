package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.config.CraftingUiColors;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import javax.annotation.Nullable;

/** 轮盘和编辑器共用同一个只读样板。外层负责选择预设或未保存的草稿。 */
final class ThemePreview {
    private static final Color[] BANDS = {Color.BACKGROUND, Color.SURFACE, Color.SELECTED, Color.ACCENT, Color.TEXT};
    private static final ItemStack IRON = new ItemStack(Items.IRON_INGOT);
    private static final ItemStack REDSTONE = new ItemStack(Items.REDSTONE);
    private static final ItemStack[] CHAIN = {new ItemStack(Items.RAW_IRON), IRON, new ItemStack(Items.IRON_BLOCK)};
    private static final Color[] NODES = {Color.LEAF, Color.STEP, Color.ROOT};

    private ThemePreview() {}

    static void swatches(GuiGraphics g, int x, int y, int w, int h) {
        for (int i = 0; i < BANDS.length; i++) {
            g.fill(x + i * w / BANDS.length, y, x + (i + 1) * w / BANDS.length, y + h,
                    PlanUiDraw.withAlpha(BANDS[i].value(), 255));
        }
    }

    static void draw(GuiGraphics g, Font font, UiRect area, String name, boolean shared, @Nullable Color editing) {
        if (area.w() < 60 || area.h() < 44) return;
        int panel = shared ? CraftingUiColors.PANEL.argb() : Color.PANEL.value();
        int border = shared ? CraftingUiColors.BORDER.argb() : Color.BORDER.value();
        int ink = shared ? CraftingUiColors.TEXT.argb() : Color.TEXT.value();
        int muted = shared ? CraftingUiColors.MUTED.argb() : Color.MUTED.value();
        boolean tree = editing != null && switch (editing) {
            case BACKGROUND, CONNECTOR, CONNECTOR_PENDING, ROOT, STEP, LEAF, GRID, NODE_BORDER,
                    REFERENCE_OVERLAY, HOVER_OVERLAY -> true;
            default -> false;
        };
        PlanSurface.frame(g, area.x(), area.y(), area.w(), area.h(), PlanUiDraw.withAlpha(panel, 255), border);
        UiRect inner = area.inset(5, 4);
        int header = area.h() < 60 ? 11 : 15;
        String legend = tree ? I18n.get("rsi.plan.workspace.heading") : I18n.get("rsi.plan.workspace.need_stock");
        int room = inner.w() - font.width(legend) - 8;
        int ty = inner.y() + (header - font.lineHeight) / 2;
        if (room >= font.width(name)) {
            g.drawString(font, legend, inner.right() - font.width(legend), ty, muted, false);
        } else room = inner.w();
        PlanSurface.strong(g, font, UiDraw.ellipsize(font, name, room), inner.x(), ty, ink);
        UiRect body = inner.trimTop(header);
        if (area.h() >= 78) {
            int height = area.h() >= 90 ? 18 : 15;
            UiRect buttons = body.bottom(height);
            int half = (buttons.w() - 4) / 2;
            button(g, font, buttons.left(half), "rsi.plan.cancel",
                    shared ? CraftingUiColors.BUTTON.argb() : Color.BUTTON.value(), border,
                    shared ? CraftingUiColors.BUTTON_TEXT.argb() : ink);
            button(g, font, buttons.right(half), "rsi.plan.confirm",
                    shared ? CraftingUiColors.primaryButtonArgb() : Color.PRIMARY.value(),
                    shared ? CraftingUiColors.ACCENT.argb() : Color.PRIMARY_BORDER.value(),
                    shared ? CraftingUiColors.BUTTON_TEXT.argb() : PlanUiConfig.primaryText());
            body = body.trimBottom(height + 4);
        }
        if (tree) {
            tree(g, body, editing);
            return;
        }
        int row = (body.h() - 2) / 2;
        material(g, font, body.top(row), IRON, "12 / 64", ink,
                shared ? CraftingUiColors.SELECTED_ROW.argb() : Color.SELECTED.value(),
                shared ? CraftingUiColors.ACCENT.argb() : Color.ACCENT.value(),
                shared ? CraftingUiColors.SUCCESS.argb() : Color.READY.value());
        boolean warn = editing == Color.WARNING || editing == Color.WARNING_BORDER || editing == Color.WARNING_SURFACE;
        material(g, font, body.bottom(row), REDSTONE, "8 / 4", ink,
                shared ? CraftingUiColors.ROW.argb() : (warn ? Color.WARNING_SURFACE : Color.ERROR_SURFACE).value(),
                warn ? Color.WARNING_BORDER.value() : border,
                shared ? CraftingUiColors.DANGER.argb() : (warn ? Color.WARNING : Color.ERROR).value());
    }

    private static void material(GuiGraphics g, Font font, UiRect r, ItemStack stack, String count,
                                 int ink, int fill, int border, int status) {
        PlanSurface.button(g, r.x(), r.y(), r.w(), r.h(), fill, border);
        int x = r.x() + 5, y = PlanUiDraw.textCenterY(font, r.y(), r.h());
        if (r.h() >= 18) {
            g.renderItem(stack, x - 2, r.y() + (r.h() - 16) / 2);
            x += 17;
        }
        int right = r.right() - 5 - font.width(count);
        g.drawString(font, UiDraw.ellipsize(font, stack.getHoverName().getString(), right - x - 4), x, y, ink, false);
        g.drawString(font, count, right, y, status, false);
    }

    private static void button(GuiGraphics g, Font font, UiRect r, String key, int fill, int border, int ink) {
        PlanSurface.button(g, r.x(), r.y(), r.w(), r.h(), fill, border);
        String label = UiDraw.ellipsize(font, I18n.get(key), r.w() - 6);
        g.drawString(font, label, r.x() + (r.w() - font.width(label)) / 2,
                PlanUiDraw.textCenterY(font, r.y(), r.h()), ink, false);
    }

    private static void tree(GuiGraphics g, UiRect r, Color editing) {
        g.fill(r.x(), r.y(), r.right(), r.bottom(), Color.BACKGROUND.value());
        int grid = Color.GRID.value();
        for (int x = r.x() + 4; x < r.right(); x += 7)
            for (int y = r.y() + 4; y < r.bottom(); y += 7) g.fill(x, y, x + 1, y + 1, grid);
        int cy = r.y() + r.h() / 2;
        for (int i = 0; i < 3; i++) {
            int cx = r.x() + r.w() * (1 + 2 * i) / 6;
            if (i > 0) g.fill(cx - r.w() / 3 + 11, cy - 1, cx - 11, cy + 1,
                    (i == 1 ? Color.CONNECTOR_PENDING : Color.CONNECTOR).value());
            PlanSurface.button(g, cx - 11, cy - 11, 22, 22, NODES[i].value(), Color.NODE_BORDER.value());
            g.renderItem(CHAIN[i], cx - 8, cy - 8);
            if (i == 1 && (editing == Color.REFERENCE_OVERLAY || editing == Color.HOVER_OVERLAY))
                g.fill(cx - 10, cy - 10, cx + 10, cy + 10, 200, editing.value());
        }
    }
}

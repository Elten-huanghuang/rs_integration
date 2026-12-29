package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection.Source;
import com.huanghuang.rsintegration.crafting.plan.client.PlanDetailsPanel.OrderControls;
import com.huanghuang.rsintegration.crafting.tree.PlanMachineLabels;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** 订单控件固定显示，不随详情栏滚动或翻页。 */
final class PlanOrderBar {
    private static final String[] KEYS = {"one", "plus10", "plus64", "max"};
    private static final String[] CHIPS = {"×1", "+10", "+64", "MAX"};
    private static final int[] OFFSETS = {0, 10, 64};
    private final Font font;
    private final PlanWorkspaceChrome chrome;
    @Nullable private Rect input, quantityAnchor, sourcesAnchor;
    private List<Component> tip = List.of();

    PlanOrderBar(Font font, PlanWorkspaceChrome chrome) {
        this.font = font;
        this.chrome = chrome;
    }

    @Nullable Rect input() { return input; }
    @Nullable Rect quantityAnchor() { return quantityAnchor; }
    @Nullable Rect sourcesAnchor() { return sourcesAnchor; }

    List<Component> render(GuiGraphics g, PlanWorkspaceLayout layout, OrderControls c,
                           MaterialSourceSelection enabled, Consumer<Source> toggle, int limit,
                           int mx, int my, float pt) {
        tip = List.of();
        input = quantityAnchor = sourcesAnchor = null;
        if (c.showQuantity() && c.repeatCountBox() != null) {
            quantity(g, layout, c, limit, mx, my, pt);
        }
        if (c.showSourcesAndMachines()) sources(g, layout, c, enabled, toggle, mx, my);
        return tip;
    }

    private void quantity(GuiGraphics g, PlanWorkspaceLayout layout, OrderControls c, int limit,
                          int mx, int my, float pt) {
        Rect area = layout.quantity();
        boolean stacked = layout.stackedQuantity();
        int h = stacked ? 18 : layout.compact() ? 19 : 22;
        int space = layout.compact() ? 2 : 3;
        int y = area.bottom() - h - (stacked ? h + space : 0);
        int captionH = y - area.y() - 1;
        int captionWidth = Math.min(area.width() / 2, font.width(I18n.get("rsi.plan.workspace.quantity")) + 14);
        quantityAnchor = new Rect(area.x(), area.y(), captionWidth, captionH);
        boolean hover = quantityAnchor.contains(mx, my);
        int baseline = PlanUiDraw.textCenterY(font, area.y(), captionH);
        chrome.label(g, I18n.get("rsi.plan.workspace.quantity"), area.x(), baseline, captionWidth - 9,
                hover || c.qtyPopoverOpen() ? Color.ACCENT : Color.TEXT);
        int arrowX = quantityAnchor.right() - 7;
        for (int i = 0; i < 3; i++) {
            g.fill(arrowX + i, baseline + 3 + i, arrowX + 5 - i, baseline + 4 + i, Color.MUTED.value());
        }
        chrome.registerHit(quantityAnchor, c.openQtyPopover(), null);
        if (hover) tip = PlanTooltips.action("rsi.plan.tooltip.qty_more_title", "rsi.plan.tooltip.qty_more", "rsi.plan.workspace.qty_tooltip");
        boolean max = c.maxCraftable() > 0;
        String amount = PlanMachineLabels.formatCompact(c.maxCraftable());
        String capacity = I18n.get("rsi.plan.workspace.capacity", amount);
        int room = area.width() - captionWidth - 3;
        if (font.width(capacity) > room) capacity = "MAX " + amount;
        boolean reduced = max && c.maxCraftable() < c.currentRepeat();
        Rect cap = new Rect(area.right() - room, area.y(), room, captionH);
        chrome.label(g, capacity, Math.max(cap.x(), cap.right() - font.width(capacity)), baseline,
                room, reduced ? Color.WARNING : Color.MUTED);
        if (max) chrome.registerHit(cap, c.applyMax(), null);
        if (cap.contains(mx, my)) tip = maxTip(c);

        int chipWidth = stacked ? (area.width() - 3 * space) / 4
                : Math.min(33, Math.max(25, (area.width() - 78 - 4 * space) / 4));
        int controlsW = stacked ? area.width() : area.width() - 4 * (chipWidth + space);
        int step = Math.min(h, (controlsW - 33) / 2);
        Rect minus = new Rect(area.x(), y, step, h);
        Rect plus = new Rect(area.x() + controlsW - step, y, step, h);
        boolean inc = c.currentRepeat() < limit, dec = c.currentRepeat() > 1;
        input = new Rect(minus.right(), y, plus.x() - minus.right(), h);
        EditBox box = c.repeatCountBox();
        boolean editing = box.isFocused();
        boolean highlight = editing || input.contains(mx, my);
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        if (g instanceof PlanGraphics && !classic) {
            int border = editing ? Color.ACCENT.value() : highlight ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
            PlanSurface.button(g, minus.x(), y, controlsW, h, Color.BACKGROUND.value(), border);
            stepButton(g, minus, PlanControlIcon.MINUS, dec, c.decQty(), mx, my);
            stepButton(g, plus, PlanControlIcon.PLUS, inc, c.incQty(), mx, my);
            int pad = h / 4;
            PlanSurface.line(g, input.x(), y + pad, input.x(), y + h - pad, Color.BORDER.value());
            PlanSurface.line(g, input.right(), y + pad, input.right(), y + h - pad, Color.BORDER.value());
        } else {
            chrome.button(g, minus, "−", false, dec, mx, my, c.decQty());
            chrome.button(g, plus, "+", false, inc, mx, my, c.incQty());
            if (classic) {
                // 铁砧式凹槽输入框使用深色数字和光标。
                PlanUiDraw.slot(g, input.x(), y, input.width(), h);
                g.fill(input.x() + 1, y + 1, input.right() - 1, y + h - 1,
                        editing ? 0xFFF4F4F4 : highlight ? 0xFFE3E3E3 : 0xFFD4D4D4);
            } else PlanUiDraw.framed(g, input.x(), y, input.width(), h, 0, Color.BACKGROUND.value(),
                    (highlight ? Color.ACTIVE_BORDER : Color.BORDER).value());
        }
        if (minus.contains(mx, my)) tip = PlanTooltips.action("rsi.plan.tooltip.qty_dec_title",
                dec ? "rsi.plan.tooltip.qty_dec_body" : "rsi.plan.tooltip.qty_dec_min");
        if (plus.contains(mx, my)) tip = PlanTooltips.action("rsi.plan.tooltip.qty_inc_title", "rsi.plan.tooltip.qty_inc_body");

        int valueWidth = font.width(box.getValue());
        int indent = editing && !(g instanceof PlanGraphics) ? 3 : Math.max(3, (input.width() - valueWidth) / 2);
        box.visible = true;
        box.setPosition(input.x() + indent, PlanUiDraw.textCenterY(font, y, h));
        box.setWidth(input.width() - indent - 2);
        if (g instanceof PlanGraphics && !editing) {
            drawCount(g, box.getValue(), valueWidth, classic);
        } else {
            box.setTextColor(classic ? 0xFF151515 : (editing ? Color.TEXT : Color.ACCENT).value());
            box.render(g, mx, my, pt);
        }
        if (input.contains(mx, my)) tip = PlanTooltips.action("rsi.plan.workspace.quantity", "rsi.plan.workspace.qty_tooltip");

        int sx = stacked ? area.x() : plus.right() + space;
        int span = area.right() - sx + space;
        for (int j = 0; j < CHIPS.length; j++) {
            int i = j, x = sx + i * span / CHIPS.length;
            int rightEdge = sx + (i + 1) * span / CHIPS.length - space;
            Rect cell = new Rect(x, area.bottom() - h, rightEdge - x, h);
            Runnable left = i == 3 ? c.applyMax() : () -> c.applyOffset().accept(OFFSETS[i]);
            Runnable right = i == 1 || i == 2 ? () -> c.applyOffset().accept(-OFFSETS[i]) : null;
            chrome.button(g, cell, CHIPS[i], !classic && i == 0 && !dec, i != 3 || max, mx, my, left, right);
            if (cell.contains(mx, my)) {
                String key = "rsi.plan.tooltip.qty_" + KEYS[i];
                tip = i == 3 ? maxTip(c) : PlanTooltips.of(PlanTooltips.title(ChatFormatting.AQUA, key + "_title"),
                        PlanTooltips.body(key + "_body"), right == null ? null : PlanTooltips.hint("rsi.plan.workspace.subtract", OFFSETS[i]));
            }
        }
    }

    private void stepButton(GuiGraphics g, Rect b, PlanControlIcon icon, boolean enabled, Runnable change, int mx, int my) {
        boolean hover = enabled && b.contains(mx, my);
        if (hover) PlanSurface.button(g, b.x() + 2, b.y() + 2, b.width() - 4, b.height() - 4, Color.SELECTED.value(), 0);
        int ink = (enabled ? hover ? Color.ACCENT : Color.TEXT : Color.DISABLED).value();
        icon.paint(g, b.x() + b.width() / 2, b.y() + b.height() / 2, Math.min(11, b.width() - 4), ink);
        if (enabled) chrome.registerHit(b, change, null);
    }

    /** 未编辑时显示所有数字，编辑时由输入框管理选区、横向滚动和光标。 */
    private void drawCount(GuiGraphics g, String value, int width, boolean classic) {
        float scale = Math.min(classic ? 1f : 1.12f, (input.width() - 4f) / Math.max(1, width));
        g.pose().pushPose();
        g.pose().translate(input.x() + (input.width() - width * scale) * .5f,
                input.y() + (input.height() - font.lineHeight * scale) * .5f, 0);
        g.pose().scale(scale, scale, 1);
        if (classic) g.drawString(font, value, 0, 0, 0xFF151515, false);
        else PlanSurface.strong(g, font, value, 0, 0, Color.TEXT.value());
        g.pose().popPose();
    }

    private List<Component> maxTip(OrderControls c) {
        return c.maxCraftable() > 0
                ? PlanTooltips.of(PlanTooltips.title(ChatFormatting.AQUA, "rsi.plan.tooltip.qty_max_title"),
                        PlanTooltips.body("rsi.plan.tooltip.qty_max", c.maxCraftable()))
                : PlanTooltips.action("rsi.plan.tooltip.qty_max_empty_title", "rsi.plan.tooltip.qty_max_empty");
    }


    private void sources(GuiGraphics g, PlanWorkspaceLayout layout, OrderControls c, MaterialSourceSelection enabled,
                         Consumer<Source> toggle, int mx, int my) {
        Rect area = layout.sourcesBar();
        int pad = g instanceof PlanGraphics ? (layout.compact() ? 8 : 12) : layout.compact() ? 4 : 7;
        int y = area.y() + (area.height() - (layout.compact() ? 17 : 20)) / 2;
        int h = layout.compact() ? 17 : 20;
        int x = area.x() + pad, right = area.right() - pad;
        boolean shortLabels = area.width() < 330;
        int destW = Math.min(91, Math.max(45, (right - x) / 4));
        int modeW = Math.min(78, Math.max(42, (right - x) / 5));
        if (c.showModeAndDest()) {
            Rect dest = new Rect(right - destW, y, destW, h);
            int labelSpace = area.width() >= 540 ? Math.min(70, font.width(I18n.get("rsi.plan.output.label"))) + 9 : 0;
            Rect mode = new Rect(dest.x() - modeW - 3 - labelSpace, y, modeW, h);
            String modeName = c.modeLabel();
            if (font.width(modeName) > modeW - 6) modeName = I18n.get("rsi.plan.workspace." + (c.prepareMode() ? "prep_short" : "strict_short"));
            chrome.iconChip(g, mode, c.prepareMode() ? PlanControlIcon.PLAYER : PlanControlIcon.CRAFT,
                    modeName, c.prepareMode(), c.toggleMode() != null, mx, my, c.toggleMode(), null);
            String destText = c.destLabel();
            if (font.width(destText) > destW - 6 && !c.canCycleStorage()) {
                destText = I18n.get(c.destToPlayer() ? "rsi.plan.workspace.player_short" : "rsi.plan.workspace.short_storage_network");
            }
            boolean destEnabled = !c.prepareMode() && (c.toggleDest() != null || c.canCycleStorage());
            chrome.iconChip(g, dest, c.destToPlayer() ? PlanControlIcon.PLAYER : PlanControlIcon.STORAGE, destText, false, destEnabled, mx, my, c.toggleDest(),
                    c.canCycleStorage() ? c.cycleStorage() : null);
            if (mode.contains(mx, my)) tip = PlanTooltips.of(
                    PlanTooltips.keyValueTitle(ChatFormatting.AQUA, "rsi.plan.workspace.mode_label", c.modeLabel()),
                    PlanTooltips.body(c.prepareMode() ? "rsi.plan.mode.prepare.tooltip" : "rsi.plan.mode.strict.tooltip"),
                    c.toggleMode() == null ? null : PlanTooltips.hint(c.prepareMode() ? "rsi.plan.mode.switch_to_strict" : "rsi.plan.mode.switch_to_prepare"));
            if (dest.contains(mx, my)) tip = PlanTooltips.of(
                    PlanTooltips.keyValueTitle(ChatFormatting.AQUA, "rsi.plan.workspace.destination_label", c.destLabel()),
                    PlanTooltips.body(c.prepareMode() ? "rsi.plan.output.prepare_locked" : c.destToPlayer()
                            ? "rsi.plan.tooltip.output_player_desc" : "rsi.plan.tooltip.output_storage_desc"),
                    !destEnabled ? null : PlanTooltips.hint(c.canCycleStorage() ? "rsi.plan.output.tooltip" : "rsi.plan.output.tooltip_single"));
            right = mode.x() - pad;
            if (area.width() >= 540) {
                String label = I18n.get("rsi.plan.output.label");
                int labelW = Math.min(70, font.width(label));
                chrome.label(g, label, dest.x() - labelW - 5, PlanUiDraw.textCenterY(font, y, h), labelW, Color.MUTED);
            }
        }
        int count = PlanPopovers.countEnabledSources(enabled);
        boolean individual = right - x >= 175;
        String text = I18n.get("rsi.plan.sources.label");
        if (!individual && (shortLabels || font.width(text) + 18 > right - x)) text = I18n.get("rsi.plan.workspace.sources_short", count);
        if (individual && right - x < 240) text = "...";
        int anchorW = individual ? Math.max(17, Math.min(font.width(text) + 10, right - x - 152)) : right - x;
        sourcesAnchor = new Rect(x, y, anchorW, h);
        if (g instanceof PlanGraphics && individual && !text.equals("...")) {
            chrome.label(g, text, x, PlanUiDraw.textCenterY(font, y, h), anchorW,
                    sourcesAnchor.contains(mx, my) ? Color.ACCENT : Color.MUTED);
            chrome.registerHit(sourcesAnchor, c.toggleSources(), null);
        } else chrome.button(g, sourcesAnchor, text, c.sourcesOpen(), true, mx, my, c.toggleSources());
        if (sourcesAnchor.contains(mx, my)) tip = PlanTooltips.of(
                PlanTooltips.keyValueTitle(ChatFormatting.AQUA, "rsi.plan.sources.label", c.sourcesSummary()),
                PlanTooltips.body("rsi.plan.sources.tooltip"), PlanTooltips.hint("rsi.plan.tooltip.sources_hint"));
        if (!individual) return;
        x = sourcesAnchor.right() + 3;
        int gap = g instanceof PlanGraphics ? 4 : 2;
        int cell = Math.min(64, (right - x - 2 * gap) / 3);
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        for (Source source : Source.values()) {
            Rect b = new Rect(x, y, cell, h);
            String key = "rsi.plan.sources." + source.name().toLowerCase(Locale.ROOT);
            String name = I18n.get(key);
            if (font.width(name) > cell - (classic ? 17 : 7)) name = I18n.get("rsi.plan.workspace.short_" + source.name().toLowerCase(Locale.ROOT));
            PlanControlIcon icon = switch (source) {
                case INVENTORY -> PlanControlIcon.PLAYER;
                case STORAGE_NETWORK -> PlanControlIcon.STORAGE;
                case BACKPACKS -> PlanControlIcon.BAG;
            };
            if (classic) {
                boolean hover = b.contains(mx, my);
                int top = y + (h - 12) / 2;
                g.fill(x, top, x + 12, top + 12, hover ? 0xFFFFFFFF : 0xFF666666);
                g.fill(x + 1, top + 1, x + 11, top + 11, 0xFF202020);
                if (enabled.includes(source)) PlanControlIcon.CHECK.paint(g, x + 6, top + 6, 9, 0xFFFFFFFF);
                chrome.label(g, name, x + 15, PlanUiDraw.textCenterY(font, y, h), cell - 15, Color.TEXT);
                chrome.registerHit(b, () -> toggle.accept(source), c.toggleSources());
            } else chrome.iconChip(g, b, icon, name, enabled.includes(source), true, mx, my, () -> toggle.accept(source), c.toggleSources());
            if (b.contains(mx, my)) tip = PlanTooltips.action(key, "rsi.plan.sources.tooltip");
            x += cell + gap;
        }
    }
}

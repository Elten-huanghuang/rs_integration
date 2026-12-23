package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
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
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Consumer;

/** 预览页签、撤销、筛选和搜索共用一套布局，返回可聚焦的搜索区域。 */
final class PlanToolbar {
    @FunctionalInterface
    interface HistoryButton {
        void draw(GuiGraphics graphics, Rect bounds, boolean redo);
    }

    record Actions(Runnable tree, Runnable materials, Runnable embers, Runnable toggleShortage,
                   Runnable focusSearch, HistoryButton history, Consumer<List<Component>> tooltip) {}

    private final Actions actions;
    private final Font font;
    private final PlanWorkspaceChrome chrome;
    private final PlanDetailsPanel detailsPanel;
    private final EditBox workspaceSearch;
    private int mouseX, mouseY;

    PlanToolbar(Font font, PlanWorkspaceChrome chrome, PlanDetailsPanel detailsPanel,
                EditBox workspaceSearch, Actions actions) {
        this.actions = actions;
        this.font = font;
        this.chrome = chrome;
        this.detailsPanel = detailsPanel;
        this.workspaceSearch = workspaceSearch;
    }

    static Component workspaceText(String key, Object... args) {
        return Component.translatable("rsi.plan.workspace." + key, args);
    }

    @Nullable
    Rect render(GuiGraphics g, PlanWorkspaceLayout workspace, int mouseX, int mouseY, float pt,
                boolean hasEmbers, boolean embersDetailsOpen, boolean materialView, boolean onlyMissing) {
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        Rect r = workspace.toolbar();
        boolean wrap = workspace.wrappedTools();
        int h = wrap ? 17 : r.height(), gap = workspace.compact() ? 2 : 4;
        int x = r.x(), y = wrap ? r.bottom() - h : r.y();
        int tabs = hasEmbers ? 3 : 2;
        int preferred = r.width() >= 425 ? 63 : 50;
        int undoW = h * 2 + gap;
        int tabW = Math.min(preferred, (r.width() - undoW - gap * (tabs + 1) - (wrap ? 0 : 161)) / tabs);
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        if (g instanceof PlanGraphics && !classic) PlanSurface.button(g, x, r.y(), tabW * tabs + (tabs - 1) * gap, h, Color.PANEL.value(), Color.BORDER.value());
        String[] labels = {"tree", "materials_tab", "embers"};
        for (int i = 0; i < tabs; i++) {
            Rect b = new Rect(x, r.y(), tabW, h);
            boolean selected = i == 2 ? embersDetailsOpen : !embersDetailsOpen && (i == 1) == materialView;
            String label = workspaceText(labels[i]).getString();
            if (font.width(label) > b.width() - 6) label = workspaceText(labels[i] + "_short").getString();
            Runnable switchTab = switch (i) {
                case 0 -> actions.tree();
                case 1 -> actions.materials();
                default -> actions.embers();
            };
            if (classic) chrome.button(g, b, label, selected, true, mouseX, mouseY, switchTab);
            else chrome.segmentedTab(g, b, label, selected, mouseX, mouseY, switchTab);
            x += tabW + gap;
        }
        if (wrap) x = r.right() - undoW;
        actions.history().draw(g, new Rect(x, r.y(), h, h), false);
        actions.history().draw(g, new Rect(x + h + gap, r.y(), h, h), true);
        x = wrap ? r.x() : x + undoW + gap;
        int remaining = r.right() - x;
        int size = Math.min(87, Math.max(42, (remaining - (remaining < 200 ? 56 : 92)) / 2));
        int searchW = Math.min(152, remaining - 2 * size - 2 * gap);
        x = r.right() - searchW - 2 * size - 2 * gap;
        Rect lack = new Rect(x, y, size, h);
        Rect issues = new Rect(lack.right() + gap, y, size, h);
        renderFilters(g, lack, issues, materialView, embersDetailsOpen, onlyMissing);
        workspaceSearch.visible = !embersDetailsOpen;
        if (embersDetailsOpen) return null;
        return renderSearch(g, new Rect(r.right() - searchW, y, searchW, h), materialView, classic, pt);
    }

    private void renderFilters(GuiGraphics g, Rect lack, Rect issues, boolean materialView,
                               boolean embersDetailsOpen, boolean onlyMissing) {
        int missing = detailsPanel.shortageCount(), conditions = detailsPanel.conditionCount();
        boolean filtering = !embersDetailsOpen && onlyMissing;
        statusButton(g, lack, "only_missing", "short_missing", missing, filtering,
                missing > 0 ? Color.ERROR : Color.MUTED, actions.toggleShortage());
        Color color = detailsPanel.hasErrorCondition() ? Color.ERROR : detailsPanel.hasWarningCondition() ? Color.WARNING : Color.MUTED;
        statusButton(g, issues, "issues", "short_issues", conditions, detailsPanel.showingConditions(), color, detailsPanel::toggleConditions);
        if (lack.contains(mouseX, mouseY)) {
            actions.tooltip().accept(PlanTooltips.of(PlanTooltips.title(missing > 0 ? ChatFormatting.RED : ChatFormatting.GREEN, "rsi.plan.workspace.shortage_status", missing),
                    PlanTooltips.body(!materialView && !embersDetailsOpen ? "rsi.plan.tooltip.pill_missing_desc_tree" : "rsi.plan.tooltip.pill_missing_desc_overview"),
                    PlanTooltips.hint(embersDetailsOpen ? "rsi.plan.tooltip.pill_missing_from_embers" : materialView ? "rsi.plan.tooltip.pill_missing_overview"
                            : onlyMissing ? "rsi.plan.tooltip.pill_missing_tree_off" : "rsi.plan.tooltip.pill_missing_tree_on")));
        }
        if (issues.contains(mouseX, mouseY)) {
            int e = detailsPanel.errorConditionCount(), w = detailsPanel.warningConditionCount();
            Component body = e > 0 ? PlanTooltips.body(ChatFormatting.RED, "rsi.plan.tooltip.pill_tips_errors", e)
                    : w > 0 ? PlanTooltips.body(ChatFormatting.GOLD, "rsi.plan.tooltip.pill_tips_warnings", w)
                    : detailsPanel.conditionCount() > 0 ? PlanTooltips.body("rsi.plan.tooltip.pill_tips_info", detailsPanel.conditionCount())
                    : PlanTooltips.body("rsi.plan.workspace.no_conditions");
            actions.tooltip().accept(PlanTooltips.of(PlanTooltips.title(e > 0 ? ChatFormatting.RED : w > 0 ? ChatFormatting.GOLD : ChatFormatting.AQUA,
                    "rsi.plan.tooltip.pill_tips_title"), body, PlanTooltips.hint("rsi.plan.tooltip.pill_tips")));
        }
    }

    private Rect renderSearch(GuiGraphics g, Rect box, boolean materialView, boolean classic, float pt) {
        int y = box.y(), h = box.height(), searchW = box.width();
        boolean filled = !workspaceSearch.getValue().isEmpty();
        int clearW = filled ? 14 : 0;
        Rect workspaceSearchBounds = new Rect(box.x(), y, box.width() - clearW, h);
        if (classic) {
            PlanUiDraw.slot(g, box.x(), y, searchW, h);
            g.fill(box.x() + 1, y + 1, box.right() - 1, y + h - 1,
                    workspaceSearch.isFocused() ? 0xFFE0E0E0 : 0xFFB4B4B4);
        } else PlanUiDraw.framed(g, box.x(), y, searchW, h, 3, Color.BACKGROUND.value(),
                (workspaceSearch.isFocused() ? Color.ACTIVE_BORDER : Color.BORDER).value());
        int pad = searchW > 84 ? 16 : 4;
        if (pad > 4) PlanControlIcon.SEARCH.draw(g, new Rect(box.x() + 1, y, 14, h), true, false);
        workspaceSearch.setPosition(box.x() + pad, PlanUiDraw.textCenterY(font, y, h));
        workspaceSearch.setWidth(Math.max(10, workspaceSearchBounds.width() - pad - 4));
        workspaceSearch.setTextColor(Color.TEXT.value());
        Component prompt = workspaceText(materialView ? "search_materials" : "search_tree");
        workspaceSearch.setHint(prompt);
        workspaceSearch.render(g, mouseX, mouseY, pt);
        if (!classic && g instanceof PlanGraphics && !filled && !workspaceSearch.isFocused()
                && font.width(prompt) + pad + 23 <= box.width()) {
            int cy = y + h / 2;
            PlanSurface.button(g, box.right() - 16, cy - 6, 12, 12, Color.PANEL.value(), Color.BORDER.value());
            g.drawString(font, "/", box.right() - 10 - font.width("/") / 2, cy - 4, Color.MUTED.value(), false);
        }
        if (filled) {
            Rect clear = new Rect(box.right() - 14, y, 14, h);
            if (g instanceof PlanGraphics) PlanControlIcon.CLOSE.draw(g, clear, true, clear.contains(mouseX, mouseY));
            else chrome.label(g, "×", clear.x() + 4, PlanUiDraw.textCenterY(font, y, h), 10, Color.MUTED);
            chrome.registerHit(clear, () -> { workspaceSearch.setValue(""); actions.focusSearch().run(); }, null);
        }
        if (workspaceSearchBounds.contains(mouseX, mouseY) && !workspaceSearch.isFocused())
            actions.tooltip().accept(PlanTooltips.action(materialView ? "rsi.plan.workspace.search_materials" : "rsi.plan.workspace.search_tree",
                    materialView ? "rsi.plan.workspace.search_materials_help" : "rsi.plan.workspace.search_tree_help",
                    "rsi.plan.workspace.find_hint"));
        return workspaceSearchBounds;
    }

    private void statusButton(GuiGraphics g, Rect b, String full, String brief, int n, boolean active, Color state, Runnable action) {
        String count = n > 99 ? "99+" : Integer.toString(n);
        int badge = font.width(count) + 6;
        String label = workspaceText(full).getString();
        int room = b.width() - badge - 9;
        if (font.width(label) > room) label = workspaceText(brief).getString();
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            boolean hover = b.contains(mouseX, mouseY);
            PlanSurface.nativeButton(g, b.x(), b.y(), b.width(), b.height(), hover, true);
            if (active) g.fill(b.x() + 2, b.y() + 2, b.right() - 2, b.bottom() - 2, 0x65000000);
            String text = chrome.fit(label, room);
            int tw = font.width(text);
            int x = b.x() + (b.width() - tw - 4 - font.width(count)) / 2;
            int y = PlanUiDraw.textCenterY(font, b.y(), b.height());
            int ink = n == 0 || state == Color.MUTED ? 0xFFFFFFFF : state == Color.WARNING ? 0xFFFFFF55 : 0xFFFF9999;
            g.drawString(font, text, x, y, 0xFFFFFFFF, true);
            g.drawString(font, count, x + tw + 4, y, ink, true);
            chrome.registerHit(b, action, null);
            return;
        }
        int fill = active ? Color.SELECTED.value() : b.contains(mouseX, mouseY) ? Color.HOVER.value() : Color.BUTTON.value();
        Color fg = n > 0 ? state : active ? Color.ACCENT : Color.TEXT;
        PlanUiDraw.framed(g, b.x(), b.y(), b.width(), b.height(), 3, fill,
                (active ? Color.ACCENT : n > 0 ? state : Color.BORDER).value());
        int ty = PlanUiDraw.textCenterY(font, b.y(), b.height());
        int iconSpace = g instanceof PlanGraphics && room >= font.width(label) + 14 ? 13 : 0;
        if (iconSpace > 0) (full.equals("issues") ? PlanControlIcon.ALERT : PlanControlIcon.FILTER)
                .paint(g, b.x() + 9, b.y() + b.height() / 2, 9, fg.value());
        chrome.label(g, label, b.x() + 4 + iconSpace, ty, room - iconSpace, fg);
        int bx = b.right() - badge - 3;
        PlanUiDraw.rounded(g, bx, b.y() + 3, badge, b.height() - 6, 2,
                PlanUiDraw.blend(fill, fg.value(), n > 0 ? .22f : .08f));
        chrome.label(g, count, bx + 3, ty, badge - 4, fg);
        chrome.registerHit(b, action, null);
    }
}

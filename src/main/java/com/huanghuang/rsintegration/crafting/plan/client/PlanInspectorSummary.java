package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.UiHitLayer;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.client.PlanMaterialTableModel.Cell;
import com.huanghuang.rsintegration.crafting.tree.PlanMachineLabels;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanMoonArt;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 右侧快捷导航复用材料清单的投影和增量更新。 */
final class PlanInspectorSummary {
    private enum Tab {
        MATERIALS("materials"), STEPS("steps"), RETURNS("returns");
        final String key;
        Tab(String key) { this.key = key; }
    }

    private final Font font;
    private final PlanWorkspaceChrome chrome;
    private final UiHitLayer hits;
    private final Consumer<PlanTreeNode> inspect;
    private final Runnable swapRoute;
    @Nullable private Runnable bannerEditor;
    private final BiConsumer<ItemStack, Long> bookmark;
    private final Runnable conditions;
    private final UiScroll materials = new UiScroll(), gaps = new UiScroll(), steps = new UiScroll(), returns = new UiScroll();
    private Tab selected = Tab.MATERIALS;
    private boolean onlyMissing;
    private int rowHeight = 20, revealStep = -1;
    private ItemStack hoveredStack = ItemStack.EMPTY;
    private boolean routeAvailable;
    private String targetMod = "";
    @Nullable private PlanMaterialTableModel model;

    PlanInspectorSummary(Font font, PlanWorkspaceChrome chrome, UiHitLayer hits, Consumer<PlanTreeNode> inspect,
                         BiConsumer<ItemStack, Long> bookmark, Runnable conditions, Runnable swapRoute) {
        this.font = font;
        this.chrome = chrome;
        this.hits = hits;
        this.inspect = inspect;
        this.bookmark = bookmark;
        this.conditions = conditions;
        this.swapRoute = swapRoute;
    }

    void setBannerEditor(Runnable editor) { bannerEditor = editor; }
    void setModel(PlanMaterialTableModel model) { this.model = model; }
    List<Cell> missingItems() { return model == null ? List.of() : model.missing(); }
    ItemStack hoveredStack() { return hoveredStack; }

    // 排除循环可能需要遍历整棵树，每份新计划只检查一次。
    void bindRoot(PlanTreeNode root) {
        routeAvailable = root.hasRecipeChoices();
        if (root.displayStack.isEmpty()) {
            targetMod = "";
            return;
        }
        String namespace = BuiltInRegistries.ITEM.getKey(root.displayStack.getItem()).getNamespace();
        var mods = ModList.get();
        targetMod = mods == null ? namespace : mods.getModContainerById(namespace)
                .map(c -> c.getModInfo().getDisplayName()).orElse(namespace);
    }

    void setOnlyMissing(boolean value) {
        if (value && !onlyMissing) {
            selected = Tab.MATERIALS;
            gaps.reset();
        }
        onlyMissing = value;
    }

    void showSteps(int current) {
        selected = Tab.STEPS;
        revealStep = current;
    }

    void showMaterials() {
        selected = Tab.MATERIALS;
        activeScroll().reset();
    }

    private UiScroll activeScroll() {
        return switch (selected) {
            case MATERIALS -> onlyMissing ? gaps : materials;
            case STEPS -> steps;
            case RETURNS -> returns;
        };
    }

    void wheel(double delta) { activeScroll().wheel(delta, rowHeight); }

    @FunctionalInterface
    interface RailPainter {
        void draw(GuiGraphics g, UiScroll scroll, int x, int top, int height);
    }

    void render(GuiGraphics g, RailPainter railPainter, PlanInspectorLayout layout, PlanResponse plan, PlanTreeNode root, List<PlanTreeNode> ordered,
                List<PlanTreeNode> blocked, int shortageCount, boolean hasError, boolean waiting, int mx, int my) {
        hoveredStack = ItemStack.EMPTY;
        target(g, layout, plan, root, shortageCount, hasError, waiting, mx, my);
        if (model == null) return;
        List<Cell> missing = model.missing(), stock = model.stock(), extra = model.returns();
        int shortages = missing.size();
        int count = shortages + (onlyMissing ? blocked.size() : stock.size());
        if (PlanUiConfig.renderingMoonlight()) {
            var rail = layout.tabs();
            PlanSurface.button(g, rail.x(), rail.y(), rail.width(), rail.height(), Color.BACKGROUND.value(), 0xFF2B2F43);
        }
        tab(g, layout, Tab.MATERIALS, count, mx, my);
        tab(g, layout, Tab.STEPS, ordered.size(), mx, my);
        tab(g, layout, Tab.RETURNS, extra.size(), mx, my);

        int size = switch (selected) {
            case MATERIALS -> count;
            case STEPS -> ordered.size();
            case RETURNS -> extra.size();
        };
        Rect box = layout.rows();
        rowHeight = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC ? Math.min(21, layout.rowHeight()) : layout.rowHeight();
        UiScroll scroll = activeScroll();
        scroll.setExtent(size * rowHeight, box.height());
        if (selected == Tab.STEPS && revealStep >= 0) {
            scroll.ensureVisible(revealStep * rowHeight, rowHeight, box.height());
            revealStep = -1;
        }
        if (layout.columns().height() > 0) renderColumns(g, layout.columns(), plan);
        if (size == 0) {
            Component empty = switch (selected) {
                case RETURNS -> workspace("no_leftovers");
                case STEPS -> label("no_steps");
                case MATERIALS -> shortageCount > 0 ? workspace("shortages", shortageCount)
                        : onlyMissing ? Component.translatable(plan.outcome().incomplete()
                        ? "rsi.plan.details.no_draft_gaps" : "rsi.plan.tooltip.pill_missing_ok_title")
                        : plan.outcome().incomplete() ? workspace("no_settled_materials") : label("no_inputs");
            };
            boolean showAlerts = selected == Tab.MATERIALS && shortageCount > 0;
            int h = Math.min(box.height(), 26);
            if (showAlerts) hits.addClick(box.x(), box.y(), box.width(), h, conditions);
            chrome.label(g, empty.getString(), box.x() + 3, PlanUiDraw.textCenterY(font, box.y(), h),
                    box.width() - 6, showAlerts ? Color.ERROR : Color.MUTED);
            return;
        }
        // 只为可见行创建点击区、绘制物品并格式化数量。
        g.enableScissor(box.x(), box.y(), box.right(), box.bottom());
        try {
            int first = scroll.firstVisibleRow(rowHeight), end = scroll.lastVisibleRow(rowHeight, box.height(), size);
            for (int index = first; index < end; index++) {
                int y = box.y() + index * rowHeight - scroll.offset();
                if (selected == Tab.STEPS) {
                    step(g, box, y, ordered.get(index), index + 1, mx, my);
                } else if (selected == Tab.RETURNS) {
                    returned(g, box, y, extra.get(index), mx, my);
                } else if (index < shortages) {
                    input(g, box, y, missing.get(index), plan.outcome().incomplete(), mx, my);
                } else if (onlyMissing) {
                    step(g, box, y, blocked.get(index - shortages), 0, mx, my);
                } else {
                    input(g, box, y, stock.get(index - shortages), plan.outcome().incomplete(), mx, my);
                }
            }
        } finally {
            g.disableScissor();
        }
        railPainter.draw(g, scroll, box.right() + 1, box.y(), box.height());
    }

    private void target(GuiGraphics g, PlanInspectorLayout layout, PlanResponse plan, PlanTreeNode root,
                        int shortageCount, boolean hasError, boolean waiting, int mx, int my) {
        Rect labelBox = layout.status(), card = layout.target();
        boolean blocked = hasError || plan.executionBlocked();
        boolean draft = plan.outcome().incomplete();
        Component status = waiting ? workspace("status_recalc") : draft ? workspace("status_draft")
                : blocked ? workspace("status_blocked") : shortageCount > 0 ? workspace("status_missing", shortageCount)
                : workspace("status_ready");
        Color color = waiting || draft ? Color.WARNING : blocked || shortageCount > 0 ? Color.ERROR : Color.READY;
        boolean separateStatus = labelBox.height() > 0;
        boolean moon = PlanUiConfig.renderingMoonlight();
        if (moon && color == Color.READY) {
            Component ready = Component.translatable("rsi.plan.tooltip.pill_missing_ok_title");
            if (font.width(ready.getString()) + 16 + font.width(workspace("search_root").getString()) <= card.width()) status = ready;
        }
        if (separateStatus) {
            int sy = PlanUiDraw.textCenterY(font, labelBox.y(), labelBox.height());
            int iconW = moon && !waiting ? 11 : 0;
            String right = chrome.fit(status.getString(), labelBox.width() * 3 / 5 - iconW);
            int sw = font.width(right) + iconW;
            int editWidth = bannerEditor != null ? 16 : 0;
            String title = chrome.fit(workspace("search_root").getString(), labelBox.width() - sw - 6 - editWidth);
            if (editWidth > 0) {
                editButton(g, new Rect(labelBox.x() + font.width(title) + 2, labelBox.y(), 14, 14), mx, my, false);
            }
            if (moon) {
                PlanSurface.strong(g, font, title, labelBox.x(), sy, Color.TEXT.value());
                if (iconW > 0) {
                    (color == Color.READY ? PlanControlIcon.CIRCLE_CHECK : PlanControlIcon.ALERT)
                            .paint(g, labelBox.right() - sw + 4, sy + 4, 9, color.value());
                }
                PlanSurface.strong(g, font, right, labelBox.right() - sw + iconW, sy, color.value());
            } else {
                chrome.label(g, title, labelBox.x(), sy, labelBox.width() - sw - 6, Color.TEXT);
                g.drawString(font, right, labelBox.right() - sw, sy, color.value(), false);
            }
            hits.addClick(labelBox.right() - sw - 4, labelBox.y(), sw + 4, labelBox.height(), conditions);
            if (labelBox.contains(mx, my)) hits.addClippedTip(labelBox.right() - sw - 4, labelBox.y(), sw + 4, labelBox.height(),
                    labelBox.y(), labelBox.bottom(), List.of(status, workspace("conditions_short").withStyle(ChatFormatting.GRAY)));
        }
        boolean hover = card.contains(mx, my);
        ItemStack stack = root.displayStack;
        if (hover) hoveredStack = stack;
        String name = plan.isQuestSubmission() ? plan.targetName() : stack.getHoverName().getString();
        String quantity = "×" + quantity(stack, root.amount);
        hits.addClick(card.x(), card.y(), card.width(), card.height(), () -> inspect.accept(root));
        if (hover) hits.addClippedTip(card.x(), card.y(), card.width(), card.height(), card.y(), card.bottom(),
                List.of(Component.literal(name + " " + quantity), status, workspace("inspect_step").withStyle(ChatFormatting.GRAY)));
        banner(g, card, stack, name, quantity, !separateStatus,
                separateStatus ? (targetMod.isEmpty() ? plan.targetName() : targetMod) : status.getString(),
                separateStatus ? 0xFFE5E1F3 : 0xFFFFFFFF, mx, my);
    }

    boolean canEditBanner() { return bannerEditor != null; }

    private void editButton(GuiGraphics g, Rect box, int mx, int my, boolean dark) {
        editButton(g, box, mx, my, dark, box.y(), box.bottom());
    }

    void editButton(GuiGraphics g, Rect box, int mx, int my, boolean dark, int top, int bottom) {
        boolean hover = box.contains(mx, my);
        int ink = dark ? (hover ? 0xFFFFFFFF : 0xFFE5E1F3) : (hover ? Color.ACCENT : Color.MUTED).value();
        PlanControlIcon.EDIT.paint(g, box.x() + 7, box.y() + 7, 10, ink);
        hits.addClippedAction(box.x(), box.y(), 14, 14, top, bottom, bannerEditor, null);
        if (hover) hits.addClippedTip(box.x(), box.y(), 14, 14, top, bottom,
                List.of(Component.translatable("rsi.ui.edit_banner")));
    }

    private void banner(GuiGraphics g, Rect card, ItemStack stack, String name, String quantity, boolean inlineEditor,
                        String subtitle, int subColor, int mx, int my) {
        int x = card.x(), y = card.y(), w = card.width(), h = card.height(), mid = y + h / 2;
        boolean art = PlanUiConfig.renderingMoonlight() || PlanMoonArt.hasCustomBanner();
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        if (!classic || art) PlanSurface.card(g, x, y, w, h, art ? 0xFF24213D : Color.SURFACE.value(),
                card.contains(mx, my) ? Color.ACCENT.value() : art ? 0xFF554C81 : Color.BORDER.value(), false);
        if (art) PlanMoonArt.banner(g, x + 1, y + 1, w - 2, h - 2);
        boolean large = h >= 34 && w >= 155, twoLines = h >= 26;
        int pad = large ? 8 : 5, size = large ? 24 : 16;
        int labelX;
        if (classic && !art) {
            // 即使布局增高，工作台输出槽仍按原版尺寸绘制物品。
            int side = h >= 26 ? 26 : 18;
            int slotY = mid - side / 2;
            PlanUiDraw.slot(g, x, slotY, side, side);
            if (card.contains(mx, my)) g.fill(x + 1, slotY + 1, x + side - 1, slotY + side - 1, 0x70FFFFFF);
            FluidTokenRenderer.render(g, stack, x + side / 2 - 8, mid - 8);
            labelX = x + side + 5;
        } else {
            FluidTokenRenderer.render(g, stack, x + pad, mid - size / 2, size);
            labelX = x + pad * 2 + size;
        }
        int right = card.right() - (classic && !art ? 0 : pad);
        if (routeAvailable && (twoLines || right - labelX > 67)) {
            int side = large ? 17 : 15;
            Rect action = new Rect(right - side, mid - side / 2, side, side);
            boolean hover = action.contains(mx, my);
            if (classic) PlanSurface.nativeButton(g, action.x(), action.y(), side, side, hover, true);
            else PlanSurface.button(g, action.x(), action.y(), side, side,
                    art ? (hover ? 0xFF64538F : 0xBB211D39) : (hover ? Color.HOVER : Color.BUTTON).value(),
                    hover ? Color.ACCENT.value() : art ? 0x775F567E : Color.BORDER.value());
            PlanControlIcon.SWAP.paint(g, action.x() + side / 2, mid, 10, classic ? 0xFFFFFFFF : art ? 0xFFF4F2FF : Color.TEXT.value());
            hits.addClick(action.x(), action.y(), side, side, swapRoute);
            if (hover) hits.addClippedTip(action.x(), action.y(), side, side, y, y + h,
                    List.of(Component.translatable("rsi.plan.tooltip.switch_recipe_hint")));
            right = action.x() - 4;
        }
        if (inlineEditor && bannerEditor != null) {
            editButton(g, new Rect(right - 14, mid - 7, 14, 14), mx, my, art);
            right -= 16;
        }
        int available = right - labelX;
        String amount = chrome.fit(quantity, available / 2);
        int nameRoom = available - font.width(amount) - 4;
        float scale = !classic && large && font.width(name) * 1.2f <= nameRoom ? 1.2f : 1f;
        String fitted = chrome.fit(name, (int) (nameRoom / scale));
        int nameY = mid - (twoLines ? large ? 11 : 10 : 4);
        g.pose().pushPose();
        g.pose().translate(labelX, nameY, 0);
        g.pose().scale(scale, scale, 1);
        PlanSurface.strong(g, font, fitted, 0, 0, art ? 0xFFFFFFFF : Color.TEXT.value());
        g.pose().popPose();
        int amountX = labelX + Math.round(font.width(fitted) * scale) + 4;
        PlanSurface.strong(g, font, amount, amountX, nameY + (scale > 1 ? 1 : 0), art ? 0xFFECE4FF : Color.ACCENT.value());
        if (twoLines) chrome.label(g, subtitle, labelX, mid + (large ? 3 : 1), available, art ? subColor : Color.MUTED.value());
    }

    private void tab(GuiGraphics g, PlanInspectorLayout layout, Tab tab, int count, int mx, int my) {
        Rect hit = layout.tab(tab.ordinal()), r = layout.tabFace(tab.ordinal());
        boolean active = selected == tab, hover = hit.contains(mx, my);
        Component title = label(tab.key);
        String full = title.getString() + " " + count;
        int ty = PlanUiDraw.textCenterY(font, r.y(), r.height());
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            String display = font.width(full) <= r.width() - 7 ? full : chrome.fit(title.getString(), r.width() - 7);
            chrome.classicTab(g, r, display, active, hover);
        } else if (PlanUiConfig.renderingMoonlight()) {
            int inset = r.height() < 20 ? 1 : 2;
            if (active || hover) {
                PlanSurface.button(g, r.x() + inset, r.y() + inset, r.width() - inset * 2, r.height() - inset * 2,
                        active ? 0xFF383251 : Color.HOVER.value(), active ? 0xFF574A80 : 0);
            }
            String number = Integer.toString(count);
            int nw = font.width(number);
            String text = chrome.fit(title.getString(), r.width() - 6);
            int tw = font.width(text);
            // 标签和数量在点击区内居中，宽度不足时优先显示标签。
            int gap = r.width() >= 60 ? 5 : 3;
            int countWidth = tw + gap + nw + 6 <= r.width() ? gap + nw : 0;
            int start = r.x() + (r.width() - tw - countWidth) / 2;
            if (active) PlanSurface.strong(g, font, text, start, ty, 0xFFE3DAFF);
            else g.drawString(font, text, start, ty, (hover ? Color.TEXT : Color.MUTED).value(), false);
            if (countWidth > 0) {
                g.drawString(font, number, start + tw + gap, ty,
                        (active ? Color.ACCENT : hover ? Color.TEXT : Color.MUTED).value(), false);
            }
        } else {
            if (hover) PlanUiDraw.rounded(g, r.x(), r.y(), r.width(), r.height(), 3, Color.HOVER.value());
            if (active) g.fill(r.x(), r.bottom() - 1, r.right(), r.bottom(), Color.ACCENT.value());
            String display = font.width(full) <= r.width() - 3 ? full : chrome.fit(title.getString(), r.width() - 2);
            g.drawString(font, display, r.x() + (r.width() - font.width(display)) / 2, ty,
                    (hover || active ? Color.ACCENT : Color.MUTED).value(), false);
        }
        hits.addClick(hit.x(), hit.y(), hit.width(), hit.height(), () -> selected = tab);
        if (hover) hits.addClippedTip(hit.x(), hit.y(), hit.width(), hit.height(), hit.y(), hit.bottom(), List.of(Component.literal(full)));
    }

    private void renderColumns(GuiGraphics g, Rect r, PlanResponse plan) {
        String type = switch (selected) {
            case MATERIALS -> label("item").getString();
            case STEPS -> label("order").getString();
            case RETURNS -> workspace("auto_return").getString();
        };
        String value = switch (selected) {
            case MATERIALS -> (plan.outcome().incomplete() ? workspace("need_snapshot_stock") : label("need_stock")).getString();
            case STEPS -> label("batches").getString();
            case RETURNS -> label("returned").getString();
        };
        String right = chrome.fit(value, r.width() * 3 / 5);
        int ty = PlanUiDraw.textCenterY(font, r.y(), r.height());
        chrome.label(g, type, r.x() + 2, ty, r.width() - font.width(right) - 9, Color.MUTED);
        g.drawString(font, right, r.right() - 3 - font.width(right), ty, Color.MUTED.value(), false);
    }

    private void input(GuiGraphics g, Rect box, int y, Cell c, boolean draft, int mx, int my) {
        String stock = c.available() < 0 ? "—" : PlanMachineLabels.formatCompact(c.available());
        String need = c.needed() > 0 ? PlanMachineLabels.formatCompact(c.needed()) : "—";
        boolean missing = c.missing() > 0;
        Runnable mark = missing && !draft && !c.stack().isEmpty() ? () -> bookmark.accept(c.stack(), c.missing()) : null;
        List<Component> tips = List.of();
        if (hovered(box, y, mx, my)) {
            tips = new ArrayList<>(3);
            tips.add(c.stack().getHoverName());
            if (missing) {
                tips.add(workspace(draft ? "tt_draft_gap" : "tt_missing", quantity(c.stack(), c.missing()), stock)
                        .withStyle(ChatFormatting.RED));
            } else {
                tips.add(workspace(c.pendingRoot() ? "tt_pending_root" : "tt_stock_use", quantity(c.stack(), c.needed()), stock));
            }
            if (mark != null) tips.add(workspace("tt_bookmark").withStyle(ChatFormatting.GRAY));
        }
        String suffix = FluidTokenItem.isToken(c.stack()) ? " mB" : "";
        boolean gapOnly = draft && missing && c.needed() <= 0;
        String amount = c.pendingRoot() ? "… " + need + suffix : gapOnly
                ? workspace("short_missing").getString() + " " + quantity(c.stack(), c.missing()) : need;
        row(g, box, y, c.stack(), c.name(), amount, c.pendingRoot() || gapOnly ? null : stock + suffix,
                missing ? Color.ERROR : c.pendingRoot() ? Color.WARNING : Color.TEXT,
                c.node(), mark, tips, mx, my);
    }

    private void step(GuiGraphics g, Rect box, int y, PlanTreeNode step, int index, int mx, int my) {
        String count = step.prerequisiteBlocked ? workspace("tag_unbound").getString()
                : label("batch_count", PlanMachineLabels.formatCompact(step.step.batches())).getString();
        String prefix = index == 0 ? "" : index + "  ";
        row(g, box, y, step.displayStack, prefix + step.displayStack.getHoverName().getString(), count, null,
                step.prerequisiteBlocked ? Color.ERROR : Color.ACCENT, step, null,
                hovered(box, y, mx, my) ? List.of(step.displayStack.getHoverName(),
                        workspace("tt_craft_step_plain", quantity(step.displayStack, step.displayAmount())),
                        label("batch_count", step.step.batches()).withStyle(ChatFormatting.AQUA)) : List.of(), mx, my);
    }

    private void returned(GuiGraphics g, Rect box, int y, Cell c, int mx, int my) {
        row(g, box, y, c.stack(), c.name(), "×" + quantity(c.stack(), c.production()), null, Color.READY, c.node(), null,
                hovered(box, y, mx, my) ? List.of(c.stack().getHoverName(),
                        Component.translatable("rsi.plan.details.leftover", quantity(c.stack(), c.production())).withStyle(ChatFormatting.AQUA),
                        Component.translatable("rsi.plan.tooltip.leftover_return").withStyle(ChatFormatting.GRAY)) : List.of(), mx, my);
    }

    private boolean hovered(Rect box, int y, int mx, int my) {
        return box.contains(mx, my) && my >= y && my < y + rowHeight;
    }

    private void row(GuiGraphics g, Rect box, int y, ItemStack stack, String name, String amount, @Nullable String stock, Color color,
                     @Nullable PlanTreeNode node, @Nullable Runnable mark, List<Component> tooltip, int mx, int my) {
        boolean hovered = hovered(box, y, mx, my);
        boolean moon = PlanUiConfig.renderingMoonlight();
        if (hovered) hoveredStack = stack;
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        if (classic) {
            if (hovered) g.fill(box.x(), y, box.right(), y + rowHeight, Color.HOVER.value());
            else if (color == Color.ERROR) g.fill(box.x(), y, box.right(), y + rowHeight,
                    PlanUiDraw.withAlpha(color.value(), 0x14));
        } else if (hovered && (node != null || mark != null)) {
            if (moon) PlanSurface.button(g, box.x(), y, box.width(), rowHeight, Color.HOVER.value(), 0);
            else PlanUiDraw.rounded(g, box.x(), y, box.width(), rowHeight, 3, Color.HOVER.value());
        }
        int ty = PlanUiDraw.textCenterY(font, y, rowHeight);
        boolean compact = moon && box.width() < 160;
        if (classic) {
            PlanUiDraw.slot(g, box.x() + 1, y + (rowHeight - 18) / 2, 18, 18);
        }
        FluidTokenRenderer.render(g, stack, box.x() + (compact ? 0 : 2), y + (rowHeight - 16) / 2);
        int right = box.right() - 3;
        int favoriteX = -1, favoriteY = -1;
        if (mark != null) {
            // Expose the same favorite action as the right-click shortcut so it can be
            // discovered and used from the inspector without opening the full list.
            favoriteX = right - 16;
            favoriteY = y + (rowHeight - 16) / 2;
            boolean starHover = mx >= favoriteX && mx < favoriteX + 16 && my >= favoriteY && my < favoriteY + 16;
            if (starHover) PlanSurface.button(g, favoriteX, favoriteY, 16, 16, Color.HOVER.value(), 0);
            PlanControlIcon.STAR.paint(g, favoriteX + 8, favoriteY + 8, 10,
                    starHover ? Color.WARNING.value() : Color.MUTED.value());
            right -= 20;
        }
        // 目标处已显示成功状态，异常标在数量旁，缺料时另加文字或图标提示。
        boolean warning = selected == Tab.MATERIALS && color == Color.ERROR;
        int max = box.width() * 3 / 5, nameX = box.x() + (compact ? 18 : 21);
        int valX;
        if (!moon && stock != null && font.width(amount) + font.width(" / ") + Math.max(18, font.width(stock)) <= max) {
            int divider = right - Math.max(18, font.width(stock)) - font.width(" / ");
            valX = divider - font.width(amount);
            g.drawString(font, amount, valX, ty, Color.TEXT.value(), false);
            g.drawString(font, " / ", divider, ty, Color.MUTED.value(), false);
            g.drawString(font, stock, right - font.width(stock), ty, color.value(), false);
        } else if (moon && stock != null) {
            int room = Math.min(right - nameX - font.width(name) - (warning ? 18 : 6), max);
            valX = drawAmounts(g, right, ty, room, max, amount, stock, color);
        } else {
            String value = chrome.fit(stock == null ? amount : amount + " / " + stock, max);
            valX = right - font.width(value);
            if (moon) PlanSurface.strong(g, font, value, valX, ty, color.value());
            else g.drawString(font, value, valX, ty, color.value(), false);
        }
        if (warning && valX - nameX >= 25) {
            PlanControlIcon.ALERT.paint(g, valX - 7, y + rowHeight / 2, 10, Color.ERROR.value());
            valX -= 12;
        }
        chrome.label(g, name, nameX, ty, valX - nameX - (moon ? 6 : 3), Color.TEXT);
        hits.addClippedAction(box.x(), y, box.width(), rowHeight, box.y(), box.bottom(),
                node == null ? null : () -> inspect.accept(node), mark);
        // Register after the row so the visible star wins hit testing over its broad row action.
        if (mark != null) {
            UiRect star = new UiRect(favoriteX, favoriteY, 16, 16);
            hits.addAction(star, mark, null);
            if (mx >= favoriteX && mx < favoriteX + 16 && my >= favoriteY && my < favoriteY + 16)
                hits.addTip(star, List.of(workspace("tt_bookmark").withStyle(ChatFormatting.GRAY)));
        }
        if (hovered) hits.addClippedTip(box.x(), y, box.width(), rowHeight, box.y(), box.bottom(), tooltip);
    }

    /** 常规库存列保持对齐，长名称优先利用剩余空间再截断。 */
    private int drawAmounts(GuiGraphics g, int right, int ty, int room, int max, String need, String stock, Color color) {
        int nw = font.width(need), sw = font.width(stock), slash = font.width("/");
        int slot = Math.max(18, sw), pad = 3;
        if (nw + slot + slash + 2 * pad > room) {
            slot = sw;
            pad = 2;
        }
        int width = nw + slot + slash + 2 * pad;
        int displayed = Math.min(width, Math.max((int) Math.ceil(width * .8), room));
        if (displayed > max) {
            String text = chrome.fit(need + " / " + stock, max);
            int x = right - font.width(text);
            g.drawString(font, text, x, ty, color.value(), false);
            return x;
        }
        int x = right, y = ty;
        if (displayed < width) {
            float scale = displayed / (float) width;
            g.pose().pushPose();
            g.pose().translate(right, ty + (1f - scale) * 4f, 0);
            g.pose().scale(scale, scale, 1);
            x = y = 0;
        }
        PlanSurface.strong(g, font, need, x - width, y, color.value());
        g.drawString(font, "/", x - slot - slash - pad, y, Color.MUTED.value(), false);
        int stockColor = color == Color.ERROR ? color.value() : stock.startsWith("—") ? Color.MUTED.value() : 0xFFA7D9CD;
        g.drawString(font, stock, x - sw, y, stockColor, false);
        if (displayed < width) g.pose().popPose();
        return right - displayed;
    }

    private static String quantity(ItemStack stack, long amount) {
        return PlanMachineLabels.formatCompact(amount) + (FluidTokenItem.isToken(stack) ? " mB" : "");
    }

    private static MutableComponent label(String key, Object... args) {
        return Component.translatable("rsi.plan.inspector." + key, args);
    }

    private static MutableComponent workspace(String key, Object... args) {
        return Component.translatable("rsi.plan.workspace." + key, args);
    }
}

package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.api.RSIPlanExtensions.MaterialNote;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.client.PlanMaterialTableModel.Cell;
import com.huanghuang.rsintegration.crafting.plan.client.PlanMaterialTableModel.Kind;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Storage-first material card grid partitioned into Missing / Craft / Stock (UiScroll-backed). */
public final class PlanMaterialTable {
    public enum Filter { ALL, MISSING, CRAFT, STOCK }

    private record CellHit(Rect bounds, Rect starBounds, Cell cell) {}
    private record RichPart(String text, int color, boolean bold) {}

    private final Font font;
    private final PlanWorkspaceChrome chrome;
    private final Consumer<IngredientKey> locate;
    private final BiConsumer<ItemStack, Long> bookmark;
    private final Runnable bookmarkAll;
    private final UiScroll scroller = new UiScroll();
    private final List<CellHit> hits = new ArrayList<>();
    private final PlanMaterialTableModel model;

    @Nullable private Consumer<PlanTreeNode> inspectNode;
    @Nullable private RecipePreviewRenderer recipePreview;
    @Nullable private PlanTreeNode selectedNode;
    private List<Cell> missingFiltered = List.of(), craftFiltered = List.of(), stockFiltered = List.of();
    private boolean filterDirty = true, incomplete;
    private Rect bounds;
    private Filter filter = Filter.ALL;
    private String query = "";
    @Nullable private Cell hoveredCell, hoveredStarCell;
    private List<MaterialNote> hoveredNotes = List.of();
    private List<Component> hoveredToolbarTip = List.of();

    public PlanMaterialTable(Font font, Consumer<IngredientKey> locate,
                             BiConsumer<ItemStack, Long> bookmark, Runnable bookmarkAll) {
        this(font, locate, bookmark, bookmarkAll, null);
    }

    PlanMaterialTable(Font font, Consumer<IngredientKey> locate,
                      BiConsumer<ItemStack, Long> bookmark, Runnable bookmarkAll,
                      @Nullable Supplier<Object> localeTokenSupplier) {
        this.font = font; this.chrome = new PlanWorkspaceChrome(font);
        this.locate = locate; this.bookmark = bookmark; this.bookmarkAll = bookmarkAll;
        this.model = localeTokenSupplier == null
                ? new PlanMaterialTableModel(this::resolveWorkstationLabel)
                : new PlanMaterialTableModel(this::resolveWorkstationLabel, localeTokenSupplier);
    }

    public void setInspectNode(@Nullable Consumer<PlanTreeNode> fn) { this.inspectNode = fn; }
    public void setRecipePreview(@Nullable RecipePreviewRenderer p) {
        if (this.recipePreview != p) {
            this.recipePreview = p;
            model.invalidateWorkstations();
        }
    }
    public void setSelectedNode(@Nullable PlanTreeNode n) { this.selectedNode = n; }

    public void setFilter(Filter next) {
        this.filter = next == null ? Filter.ALL : next;
        scroller.reset();
        filterDirty = true;
    }

    public void toggleMissingFilter() {
        setFilter(filter == Filter.MISSING || model.missing().isEmpty() ? Filter.ALL : Filter.MISSING);
    }

    public void update(PlanResponse plan) { update(plan, null); }

    public void update(PlanResponse plan, @Nullable PlanTreeNode root) {
        model.update(plan, root);
        syncModelState();
    }

    /**
     * 只有库存数量变化时增量更新材料表。调用方须先更新计划材料视图与对应树节点可用量，
     * 这里只重建变更条目及其祖先上的生产卡片；若结构或环境变化则回退完整重建。
     */
    public void updateInventory(PlanResponse plan, @Nullable PlanTreeNode root,
                                Collection<IngredientKey> changedKeys) {
        if (model.updateInventory(plan, root, changedKeys)) {
            syncModelState();
        }
    }

    PlanMaterialTableModel model() { return model; }

    List<Cell> filteredMissing() { ensureFiltered(); return missingFiltered; }
    List<Cell> filteredCraft() { ensureFiltered(); return craftFiltered; }
    List<Cell> filteredStock() { ensureFiltered(); return stockFiltered; }

    private void syncModelState() {
        incomplete = model.incomplete();
        if (incomplete && filter == Filter.MISSING) filter = Filter.ALL;
        filterDirty = true;
    }

    private void ensureFiltered() {
        if (model.refreshIfLocaleChanged()) syncModelState();
        if (filterDirty) {
            missingFiltered = filterList(model.missing());
            craftFiltered = filterList(model.craft());
            stockFiltered = filterList(model.stock());
            filterDirty = false;
        }
    }

    static String materialSourceKey(PlanResponse.Availability value, boolean unresolved) {
        if (value.missingCount() > 0) return "missing_source";
        if (unresolved || value.available() < value.needed()) return "unconfirmed_source";
        return "ready_source";
    }

    static long stockToConsume(PlanResponse.Availability value) { return PlanMaterialTableModel.stockToConsume(value); }

    public void search(String query) {
        String norm = query == null ? "" : query;
        if (!this.query.equals(norm)) { this.query = norm; scroller.reset(); filterDirty = true; }
    }

    public Rect render(GuiGraphics g, Rect bounds, EditBox searchBox, int mx, int my, float pt, PlanExtensionViewState ext) {
        this.bounds = bounds;
        hits.clear(); hoveredCell = null; hoveredStarCell = null; hoveredNotes = List.of(); hoveredToolbarTip = List.of();
        chrome.resetActions();
        ensureFiltered();

        List<Cell> missingAll = model.missing(), craftAll = model.craft(), stockAll = model.stock();
        int barH = 20, x = bounds.x(), y = bounds.y(), w = bounds.width();
        int totalAll = missingAll.size() + craftAll.size() + stockAll.size();
        boolean canBm = !incomplete && !missingAll.isEmpty();
        String[] labels = {
                text("filter_all") + " " + totalAll,
                (incomplete ? text("draft_gap_short") : text("filter_missing")) + " " + missingAll.size(),
                text("sec_craft_short") + " " + craftAll.size(),
                text("sec_stock_short") + " " + stockAll.size()
        };
        Filter[] filters = Filter.values();
        String lblBm = "★ " + text("bookmark_short_btn");
        int[] widths = new int[4];
        int pillsW = 9 + (canBm ? font.width(lblBm) + 14 : 0);
        for (int i = 0; i < 4; i++) { widths[i] = font.width(labels[i]) + 10; pillsW += widths[i]; }

        boolean wrap = w < pillsW + 84;
        Rect searchRect = new Rect(x, y, wrap ? w : Math.min(200, Math.max(76, w - pillsW - 6)), barH);
        PlanUiDraw.well(g, searchRect.x(), searchRect.y(), searchRect.width(), barH);
        if (searchBox != null) {
            searchBox.setPosition(searchRect.x() + 6, PlanUiDraw.textCenterY(font, y, barH));
            searchBox.setWidth(Math.max(10, searchRect.width() - 12));
            searchBox.setTextColor(Color.TEXT.value());
            searchBox.setHint(Component.translatable("rsi.plan.workspace.search_materials"));
            searchBox.render(g, mx, my, pt);
        }

        int pillY = wrap ? y + barH + 4 : y;
        int px = wrap ? x : x + w - pillsW;
        for (int i = 0; i < 4; i++) {
            Filter f = filters[i];
            Rect r = new Rect(px, pillY, widths[i], barH);
            chrome.button(g, r, labels[i], filter == f, true, mx, my, () -> setFilter(f));
            if (r.contains(mx, my)) hoveredToolbarTip = filterTooltip(f);
            px += widths[i] + 3;
        }
        if (canBm) {
            Rect bmRect = new Rect(px + 1, pillY, font.width(lblBm) + 10, barH);
            chrome.button(g, bmRect, lblBm, false, true, mx, my, bookmarkAll);
            if (bmRect.contains(mx, my)) {
                hoveredToolbarTip = PlanTooltips.of(PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.bookmark_all"),
                        PlanTooltips.body("rsi.plan.bookmark_all.tooltip"));
            }
        }

        int wellTop = pillY + barH + 6;
        Rect well = new Rect(x, wellTop, w, Math.max(1, bounds.bottom() - wellTop));
        PlanUiDraw.well(g, well.x(), well.y(), well.width(), well.height());

        boolean showM = (filter == Filter.ALL || filter == Filter.MISSING) && !missingFiltered.isEmpty();
        boolean showC = (filter == Filter.ALL || filter == Filter.CRAFT) && !craftFiltered.isEmpty();
        boolean showS = (filter == Filter.ALL || filter == Filter.STOCK) && !stockFiltered.isEmpty();

        int pad = 7, gap = 5, innerW = Math.max(1, well.width() - pad * 2);
        int cols = Math.max(1, (innerW + gap) / ((innerW < 340 ? 124 : 148) + gap));
        int cellW = Math.max(82, (innerW - gap * (cols - 1)) / cols), cellH = ext.hasNotes() ? 40 : 36;
        int clipL = well.x() + 2, clipT = well.y() + 2, clipR = well.right() - 2, clipB = well.bottom() - 2;
        int vpH = Math.max(1, clipB - clipT), curY = well.y() + pad - scroller.offset(), startY = curY;

        if (clipB > clipT) {
            g.enableScissor(clipL, clipT, clipR, clipB);
            try {
                if (!showM && !showC && !showS) {
                    chrome.label(g, text(incomplete && totalAll == 0 ? "no_settled_materials" : "empty"), well.x() + 10, well.y() + 14, well.width() - 20, Color.MUTED);
                } else {
                    if (showM) curY = renderSection(g, well.x() + pad, curY, innerW, cols, cellW, cellH, gap,
                            incomplete ? text("sec_draft_missing") : text("sec_missing"),
                            incomplete ? text("sec_draft_hint") : text("sec_missing_hint"),
                            incomplete ? Color.WARNING : Color.ERROR, missingFiltered, clipT, clipB, mx, my, ext) + 10;
                    if (showC) curY = renderSection(g, well.x() + pad, curY, innerW, cols, cellW, cellH, gap,
                            text("sec_craft"), text("sec_craft_hint"), Color.ACCENT, craftFiltered, clipT, clipB, mx, my, ext) + 10;
                    if (showS) curY = renderSection(g, well.x() + pad, curY, innerW, cols, cellW, cellH, gap,
                            incomplete ? text("settled_materials") : text("sec_stock"), text("sec_stock_hint"), Color.MUTED,
                            stockFiltered, clipT, clipB, mx, my, ext);
                }
            } finally { g.disableScissor(); }
        }

        scroller.setExtent(curY - startY + pad, vpH);
        UiDraw.scrollbar(g, scroller, well.right() - 4, well.y() + 4, well.height() - 8, 2, 12, Color.SURFACE.value(), Color.ACCENT.value());
        return searchRect;
    }

    private List<Component> filterTooltip(Filter f) {
        return switch (f) {
            case ALL -> PlanTooltips.action("rsi.plan.workspace.filter_all", "rsi.plan.tooltip.filter_all");
            case MISSING -> PlanTooltips.of(PlanTooltips.title(incomplete ? ChatFormatting.GOLD : ChatFormatting.RED,
                    incomplete ? "rsi.plan.workspace.sec_draft_missing" : "rsi.plan.workspace.sec_missing"),
                    PlanTooltips.body(incomplete ? "rsi.plan.tooltip.filter_draft_gap" : "rsi.plan.tooltip.filter_missing"));
            case CRAFT -> PlanTooltips.action("rsi.plan.workspace.sec_craft", "rsi.plan.tooltip.filter_craft");
            case STOCK -> PlanTooltips.action("rsi.plan.workspace.sec_stock", "rsi.plan.tooltip.filter_stock");
        };
    }

    private List<Cell> filterList(List<Cell> src) {
        if (query.isEmpty()) return src;
        List<Cell> out = new ArrayList<>();
        for (Cell c : src) {
            if (MaterialSearchMatcher.matches(c.name() + " " + c.machineLabel(),
                    BuiltInRegistries.ITEM.getKey(c.stack().getItem()).toString(), query)) out.add(c);
        }
        return out;
    }

    public void renderTooltip(GuiGraphics g, int mx, int my) {
        if (bounds == null || !bounds.contains(mx, my)) return;
        if (!hoveredToolbarTip.isEmpty()) { g.renderComponentTooltip(font, hoveredToolbarTip, mx, my); return; }
        if (hoveredStarCell != null) {
            g.renderComponentTooltip(font, PlanTooltips.of(PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.tooltip.bookmark_item_title"),
                    PlanTooltips.body("rsi.plan.tooltip.bookmark_item_body", plainQty(hoveredStarCell.stack(), hoveredStarCell.missing()))), mx, my);
            return;
        }
        if (hoveredCell != null) renderCellTooltip(g, hoveredCell, hoveredNotes, mx, my);
    }

    private int renderSection(GuiGraphics g, int x, int y, int w, int cols, int cellW, int cellH, int gap,
                              String title, String hint, Color titleColor, List<Cell> items,
                              int clipT, int clipB, int mx, int my, PlanExtensionViewState ext) {
        if (y + 14 > clipT && y < clipB) {
            int ty = PlanUiDraw.textCenterY(font, y, 12);
            Component tc = Component.literal(title).withStyle(ChatFormatting.BOLD);
            g.drawString(font, tc, x, ty, titleColor.value(), false);
            int cx = x + font.width(tc);
            g.drawString(font, " · ", cx, ty, Color.MUTED.value(), false); cx += font.width(" · ");
            Component nc = Component.literal(String.valueOf(items.size())).withStyle(ChatFormatting.BOLD);
            g.drawString(font, nc, cx, ty, (titleColor == Color.MUTED ? Color.TEXT : titleColor).value(), false); cx += font.width(nc);
            String unit = text("section_unit");
            if (!unit.isEmpty()) { g.drawString(font, unit, cx, ty, Color.MUTED.value(), false); cx += font.width(unit); }
            int hintW = font.width(hint), ruleStart = cx + 8;
            boolean showHint = ruleStart + 8 + hintW <= x + w;
            int ruleEnd = showHint ? x + w - hintW - 6 : x + w;
            if (ruleEnd - ruleStart >= 12) g.fill(ruleStart, y + 6, ruleEnd, y + 7, PlanUiDraw.withAlpha(Color.BORDER.value(), 0x80));
            if (showHint) chrome.label(g, hint, x + w - hintW, ty, hintW + 2, Color.MUTED);
        }
        y += 16;
        int rows = (items.size() + cols - 1) / cols;
        for (int r = 0; r < rows; r++) {
            int cy = y + r * (cellH + gap);
            if (cy + cellH > clipT && cy < clipB) {
                for (int c = 0; c < cols && r * cols + c < items.size(); c++) {
                    renderCell(g, items.get(r * cols + c), x + c * (cellW + gap), cy, cellW, cellH, clipT, clipB, mx, my, ext);
                }
            }
        }
        return y + rows * cellH + Math.max(0, rows - 1) * gap;
    }

    private void renderCell(GuiGraphics g, Cell cell, int cx, int cy, int cellW, int cellH,
                            int clipT, int clipB, int mx, int my, PlanExtensionViewState ext) {
        int hitT = Math.max(cy, clipT), hitB = Math.min(cy + cellH, clipB);
        if (hitB <= hitT) return;
        Rect vis = new Rect(cx, hitT, cellW, hitB - hitT);
        boolean hover = vis.contains(mx, my), selected = selectedNode != null && cell.node() == selectedNode;
        int stripe = 0, fill = Color.SURFACE.value(), border = Color.BORDER.value();
        if (cell.kind() == Kind.MISSING) {
            stripe = (incomplete ? Color.WARNING : Color.ERROR).value();
            fill = incomplete ? Color.WARNING_SURFACE.value() : PlanUiDraw.blend(Color.SURFACE.value(), Color.ERROR.value(), 0.14f);
            border = incomplete ? Color.WARNING_BORDER.value() : PlanUiDraw.blend(Color.BORDER.value(), Color.ERROR.value(), 0.45f);
        } else if (cell.kind() == Kind.CRAFT) {
            boolean bad = cell.blocked() || cell.missingChild();
            stripe = (bad ? Color.ERROR : Color.ACCENT).value();
            if (bad) {
                fill = PlanUiDraw.blend(Color.SURFACE.value(), Color.ERROR.value(), 0.11f);
                border = PlanUiDraw.blend(Color.BORDER.value(), Color.ERROR.value(), 0.35f);
            }
        }
        if (selected) { fill = Color.SELECTED.value(); border = Color.ACCENT.value(); }
        else if (hover) { fill = Color.HOVER.value(); border = Color.ACTIVE_BORDER.value(); }
        PlanUiDraw.card(g, cx, cy, cellW, cellH, fill, border, stripe);

        int slotX = cx + 6, slotY = cy + (cellH - 22) / 2;
        PlanUiDraw.slot(g, slotX, slotY, 22, 22);
        FluidTokenRenderer.render(g, cell.stack(), slotX + 3, slotY + 3);
        String badge = cell.kind() == Kind.MISSING ? "-" + PlanRenderEngine.formatCompact(cell.missing())
                : cell.kind() == Kind.CRAFT ? "×" + PlanRenderEngine.formatCompact(cell.production()) : PlanRenderEngine.formatCompact(cell.needed());
        g.pose().pushPose(); g.pose().translate(0, 0, 200);
        g.drawString(font, badge, slotX + 21 - font.width(badge), slotY + 14,
                cell.kind() == Kind.MISSING ? (incomplete ? 0xFFFCD34D : 0xFFFDA4AF) : 0xFFFFFFFF, true);
        g.pose().popPose();

        int textX = slotX + 28, rightEdge = cx + cellW - 5, badgeRight = rightEdge;
        int line1Y = cy + (cellH >= 40 ? 5 : 7), line2Y = cy + (cellH >= 40 ? 16 : 19);
        Rect starRect = new Rect(0, 0, 0, 0);
        if (cell.kind() == Kind.MISSING && !incomplete) {
            starRect = new Rect(badgeRight - 10, Math.max(line1Y - 2, clipT), 10, Math.min(12, hitB - Math.max(line1Y - 2, clipT)));
            boolean sh = starRect.contains(mx, my);
            if (sh) hoveredStarCell = cell;
            g.drawString(font, "★", badgeRight - 9, line1Y, (sh ? Color.WARNING : Color.MUTED).value(), false);
            badgeRight -= 12;
        }
        if (cell.isRoot()) badgeRight = drawMicroTag(g, text("tag_final"), Color.READY.value(), textX, line1Y, badgeRight);
        String tag = cell.blocked() ? text("tag_unbound") : (cell.hasAlt() || cell.hasUpstreamAlt()) ? text("tag_alt")
                : cell.parallelWorkers() > 1 ? cell.parallelWorkers() + "×"
                : cell.role() == DemandRole.CATALYST ? text("tag_catalyst") : cell.role() == DemandRole.FUEL ? text("tag_fuel") : null;
        int tagCol = cell.blocked() ? Color.ERROR.value() : (cell.hasAlt() || cell.hasUpstreamAlt() || cell.role() == DemandRole.FUEL)
                ? Color.WARNING.value() : cell.parallelWorkers() > 1 ? Color.ACCENT.value() : Color.REFERENCE.value();
        if (tag != null) badgeRight = drawMicroTag(g, tag, tagCol, textX, line1Y, badgeRight);
        chrome.label(g, cell.name(), textX, line1Y, Math.max(10, badgeRight - textX), Color.TEXT);

        int line2W = Math.max(10, rightEdge - textX);
        renderLine2(g, cell, textX, line2Y, line2W);
        List<MaterialNote> notes = ext.notes(cell.stack());
        if (!notes.isEmpty() && cellH >= 36) {
            for (MaterialNote n : notes) if (!n.note().isBlank()) { chrome.label(g, n.note(), textX, cy + 27, line2W, Color.REFERENCE); break; }
        }
        hits.add(new CellHit(vis, starRect, cell));
        if (hover) { hoveredCell = cell; hoveredNotes = notes; }
    }

    private void renderLine2(GuiGraphics g, Cell cell, int x, int y, int w) {
        if (cell.kind() == Kind.MISSING) {
            int mc = (incomplete ? Color.WARNING : Color.ERROR).value();
            String lbl = (incomplete ? text("draft_gap_short") : text("short_missing")) + " ";
            String qty = plainQty(cell.stack(), cell.missing());
            if (incomplete && cell.available() < 0) drawRichLine(g, x, y, w, new RichPart(lbl, mc, false), new RichPart(qty, mc, true));
            else drawRichLine(g, x, y, w, new RichPart(lbl, mc, false), new RichPart(qty, mc, true),
                    new RichPart(" · " + text("label_stock") + " ", Color.MUTED.value(), false),
                    new RichPart(cell.available() < 0 ? "—" : plainQty(cell.stack(), cell.available()),
                            (cell.available() < 0 ? Color.MUTED : Color.TEXT).value(), cell.available() >= 0));
        } else if (cell.kind() == Kind.CRAFT) {
            int blue = PlanUiDraw.isLight(Color.SURFACE.value()) ? 0xFF0284C7 : 0xFF38BDF8;
            drawRichLine(g, x, y, w, new RichPart(text("short_need") + " ", blue, false),
                    new RichPart(plainQty(cell.stack(), cell.production()), blue, true),
                    cell.machineLabel().isEmpty() ? null : new RichPart(" · " + cell.machineLabel(), Color.MUTED.value(), false));
        } else if (cell.pendingRoot()) {
            drawRichLine(g, x, y, w, new RichPart(text("pending_root") + " ", Color.MUTED.value(), false),
                    new RichPart(plainQty(cell.stack(), cell.needed()), Color.TEXT.value(), true));
        } else {
            drawRichLine(g, x, y, w, new RichPart(text("label_consume") + " ", Color.MUTED.value(), false),
                    new RichPart(plainQty(cell.stack(), cell.needed()), Color.TEXT.value(), true),
                    new RichPart(" · " + text("label_stock") + " ", Color.MUTED.value(), false),
                    new RichPart(cell.available() < 0 ? "—" : plainQty(cell.stack(), cell.available()),
                            (cell.available() < 0 ? Color.MUTED : Color.TEXT).value(), cell.available() >= 0));
        }
    }

    private void renderCellTooltip(GuiGraphics g, Cell cell, List<MaterialNote> notes, int mx, int my) {
        List<Component> lines = new ArrayList<>(Screen.getTooltipFromItem(Minecraft.getInstance(), cell.stack()));
        String avail = cell.available() < 0 ? "—" : plainQty(cell.stack(), cell.available());
        if (cell.kind() == Kind.MISSING) {
            lines.add(Component.translatable(incomplete ? "rsi.plan.workspace.tt_draft_gap" : "rsi.plan.workspace.tt_missing",
                    plainQty(cell.stack(), cell.missing()), avail).withStyle(incomplete ? ChatFormatting.YELLOW : ChatFormatting.RED));
            if (cell.hasUpstreamAlt()) lines.add(Component.translatable("rsi.plan.workspace.tt_upstream_alt").withStyle(ChatFormatting.GOLD));
            if (!incomplete) lines.add(Component.translatable("rsi.plan.workspace.tt_bookmark").withStyle(ChatFormatting.GRAY));
        } else if (cell.kind() == Kind.CRAFT) {
            String prod = plainQty(cell.stack(), cell.production());
            lines.add((cell.machineLabel().isEmpty() ? Component.translatable("rsi.plan.workspace.tt_craft_step_plain", prod)
                    : Component.translatable("rsi.plan.workspace.tt_craft_step", prod, cell.machineLabel())).withStyle(ChatFormatting.AQUA));
            if (cell.blocked()) lines.add(Component.translatable("rsi.plan.details.blocked").withStyle(ChatFormatting.RED));
            if (cell.hasAlt()) lines.add(Component.translatable("rsi.plan.workspace.tt_has_alt").withStyle(ChatFormatting.GOLD));
        } else if (cell.pendingRoot()) {
            lines.add(Component.translatable("rsi.plan.workspace.tt_pending_root", plainQty(cell.stack(), cell.needed())).withStyle(ChatFormatting.GRAY));
        } else {
            lines.add(Component.translatable("rsi.plan.workspace.tt_stock_use", plainQty(cell.stack(), cell.needed()), avail).withStyle(ChatFormatting.GREEN));
        }
        for (MaterialNote note : notes) {
            if (!note.note().isBlank()) lines.add(Component.literal(note.note()).withStyle(ChatFormatting.LIGHT_PURPLE));
            note.tooltipLines().forEach(l -> lines.add(Component.literal(l).withStyle(ChatFormatting.GRAY)));
        }
        g.renderComponentTooltip(font, lines, mx, my);
    }

    public boolean click(double x, double y, int button) {
        if (bounds == null || !bounds.contains(x, y)) return false;
        if (chrome.click(x, y, button)) return true;
        for (CellHit hit : hits) {
            if (!hit.bounds().contains(x, y)) continue;
            Cell c = hit.cell();
            if (!incomplete && c.kind() == Kind.MISSING && (button == 1 || button == 2 || (button == 0 && hit.starBounds().contains(x, y)))) {
                bookmark.accept(c.stack().copy(), c.missing()); return true;
            }
            if (button == 0) {
                if (inspectNode != null && c.node() != null) inspectNode.accept(c.node()); else locate.accept(c.key());
                return true;
            }
        }
        return true;
    }

    public void scroll(double delta) { scroller.wheel(delta, 38); }

    private void drawRichLine(GuiGraphics g, int x, int y, int maxW, RichPart... parts) {
        int curX = x, limit = x + maxW;
        for (RichPart p : parts) {
            if (p == null || p.text() == null || p.text().isEmpty()) continue;
            int rem = limit - curX;
            if (rem <= 4) break;
            Component full = p.bold() ? Component.literal(p.text()).withStyle(ChatFormatting.BOLD) : Component.literal(p.text());
            int w = font.width(full);
            if (w <= rem) { g.drawString(font, full, curX, y, p.color(), false); curX += w; }
            else {
                String fit = chrome.fit(p.text(), rem);
                g.drawString(font, p.bold() ? Component.literal(fit).withStyle(ChatFormatting.BOLD) : Component.literal(fit), curX, y, p.color(), false);
                break;
            }
        }
    }

    private int drawMicroTag(GuiGraphics g, String label, int color, int minLeft, int lineY, int rightEdge) {
        int tagW = font.width(label) + 6;
        if (rightEdge - tagW - minLeft < 28) return rightEdge;
        int tagX = rightEdge - tagW;
        g.fill(tagX, lineY - 1, rightEdge, lineY + 9, PlanUiDraw.withAlpha(color, 0x26));
        g.drawString(font, label, tagX + 3, lineY, color, false);
        return tagX - 3;
    }

    private String resolveWorkstationLabel(PlanTreeNode sn) {
        if (sn.step == null) return "";
        if (sn.step.modType() != null) {
            String bound = PlanRenderEngine.findBoundMachineLabel(sn.step.modType().id(), sn.step.recipeId());
            if (bound != null && !bound.isBlank()) return bound;
        }
        if (recipePreview != null) {
            var st = recipePreview.workstationName(sn.step.recipeId());
            if (st.isPresent() && !st.get().getString().isBlank()) return st.get().getString();
        }
        return sn.step.modType() != null ? PlanRenderEngine.formatMachineLabel(sn.step) : text("recursive_crafting");
    }

    private static String plainQty(ItemStack stack, long amount) {
        String n = PlanRenderEngine.formatCompact(amount);
        return FluidTokenItem.isToken(stack) ? n + " mB" : n;
    }

    private static String text(String key) { return Component.translatable("rsi.plan.workspace." + key).getString(); }
}

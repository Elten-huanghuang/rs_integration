package com.huanghuang.rsintegration.crafting.plan.client;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.plan.PlanMaterialBill;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.MaterialNote;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Storage-First 默认视图（对齐 mc_ui.html）：
 * 搜索栏 + 筛选胶囊 + 内凹容器内按三大清晰分区排列的高密度卡片网格：
 * 1. 缺少材料（强置顶） → 2. 待加工步骤 → 3. 消耗现有库存。
 */
public final class PlanMaterialTable {
    public enum Filter { ALL, MISSING, CRAFT, STOCK }
    private enum Kind { MISSING, CRAFT, STOCK }

    private record Cell(
            Kind kind,
            IngredientKey key,
            ItemStack stack,
            @Nullable PlanTreeNode node,
            long needed,
            long available,
            long missing,
            long production,
            String machineLabel,
            boolean blocked,
            boolean missingChild,
            boolean hasAlt,
            boolean hasUpstreamAlt,
            int parallelWorkers,
            DemandRole role,
            boolean pendingRoot,
            boolean isRoot
    ) {}

    private record CellHit(Rect bounds, Rect starBounds, Cell cell) {}
    private record RichPart(String text, int color, boolean bold) {}

    private final Font font;
    private final PlanWorkspaceChrome chrome;
    private final Consumer<IngredientKey> locate;
    private final BiConsumer<ItemStack, Long> bookmark;
    private final Runnable bookmarkAll;
    @Nullable
    private Consumer<PlanTreeNode> inspectNode;
    @Nullable
    private RecipePreviewRenderer recipePreview;
    @Nullable
    private PlanTreeNode selectedNode;

    private List<Cell> missingAll = List.of();
    private List<Cell> craftAll = List.of();
    private List<Cell> stockAll = List.of();
    private List<Cell> missingFiltered = List.of();
    private List<Cell> craftFiltered = List.of();
    private List<Cell> stockFiltered = List.of();
    private boolean filterDirty = true;
    private final List<CellHit> hits = new ArrayList<>();
    private Rect bounds;
    @Nullable
    private Rect bookmarkAllBounds;
    private Filter filter = Filter.ALL;
    private boolean incomplete;
    private String query = "";
    private int scroll, maxScroll;
    @Nullable
    private Cell hoveredCell;
    @Nullable
    private Cell hoveredStarCell;
    private List<MaterialNote> hoveredNotes = List.of();
    private List<Component> hoveredToolbarTip = List.of();

    public PlanMaterialTable(Font font, Consumer<IngredientKey> locate,
                             BiConsumer<ItemStack, Long> bookmark, Runnable bookmarkAll) {
        this.font = font;
        this.chrome = new PlanWorkspaceChrome(font);
        this.locate = locate;
        this.bookmark = bookmark;
        this.bookmarkAll = bookmarkAll;
    }

    public void setInspectNode(@Nullable Consumer<PlanTreeNode> inspectNode) { this.inspectNode = inspectNode; }
    public void setRecipePreview(@Nullable RecipePreviewRenderer recipePreview) { this.recipePreview = recipePreview; }
    public void setSelectedNode(@Nullable PlanTreeNode selectedNode) { this.selectedNode = selectedNode; }

    public void setFilter(Filter next) {
        this.filter = next == null ? Filter.ALL : next;
        this.scroll = 0;
        this.filterDirty = true;
    }

    public void toggleMissingFilter() {
        if (filter == Filter.MISSING) setFilter(Filter.ALL);
        else setFilter(missingAll.isEmpty() ? Filter.ALL : Filter.MISSING);
    }

    public void update(PlanResponse plan) {
        update(plan, null);
    }

    public void update(PlanResponse plan, @Nullable PlanTreeNode root) {
        incomplete = plan.outcome().incomplete();
        if (incomplete && filter == Filter.MISSING) filter = Filter.ALL;
        Map<IngredientKey, PlanTreeNode> firstNodeByKey = new HashMap<>();
        Map<IngredientKey, DemandRole> roleByKey = new HashMap<>();
        Set<IngredientKey> upstreamAltKeys = new HashSet<>();
        Map<Object, PlanTreeNode> craftSteps = new LinkedHashMap<>();
        Set<PlanTreeNode> missingChildNodes = new HashSet<>();
        if (root != null) {
            indexTree(root, null, firstNodeByKey, roleByKey, upstreamAltKeys, craftSteps, missingChildNodes);
        }

        List<Cell> missing = new ArrayList<>();
        List<Cell> craft = new ArrayList<>();
        List<Cell> stock = new ArrayList<>();
        var gaps = PlanMaterialBill.draftGaps(plan);

        plan.materials().forEach((key, value) -> {
            long miss = incomplete ? gaps.getOrDefault(key, 0L) : value.missingCount();
            boolean isMiss = miss > 0;
            long stockUse = stockToConsume(value);
            if (!isMiss && stockUse == 0L) return;
            PlanTreeNode node = firstNodeByKey.get(key);
            DemandRole role = roleByKey.getOrDefault(key, DemandRole.CONSUMED);
            Cell cell = new Cell(
                    isMiss ? Kind.MISSING : Kind.STOCK,
                    key, key.stack(1), node,
                    isMiss ? value.needed() : stockUse, value.available(), miss, 0L, "",
                    false, false, false, isMiss && upstreamAltKeys.contains(key),
                    0, role, false, false
            );
            if (isMiss) missing.add(cell);
            else stock.add(cell);
        });

        gaps.forEach((key, quantity) -> {
            if (!plan.materials().containsKey(key) && quantity > 0) {
                missing.add(new Cell(Kind.MISSING, key, key.stack(1), firstNodeByKey.get(key),
                        0L, -1L, quantity, 0L, "", false, false, false,
                        upstreamAltKeys.contains(key), 0, DemandRole.CONSUMED, false, false));
            }
        });

        PlanMaterialBill.pendingRoots(plan).forEach((key, quantity) -> {
            if (quantity > 0) {
                stock.add(new Cell(Kind.STOCK, key, key.stack(1), firstNodeByKey.get(key),
                        quantity, -1L, 0L, 0L, "", false, false, false, false,
                        0, DemandRole.CONSUMED, true, false));
            }
        });

        for (PlanTreeNode stepNode : craftSteps.values()) {
            boolean blocked = stepNode.prerequisiteBlocked;
            boolean hasMissChild = missingChildNodes.contains(stepNode);
            boolean isRoot = stepNode.depth == 0;
            String machine = resolveWorkstationLabel(stepNode);
            int workers = stepNode.parallelPlan == null ? 0 : stepNode.parallelPlan.workerCount();
            long prod = stepNode.productionAmount > 0 ? stepNode.productionAmount : stepNode.amount;
            PlanResponse.Availability avail = plan.materials().get(stepNode.key);
            long stockAvail = avail != null ? avail.available() : stepNode.available;
            craft.add(new Cell(
                    Kind.CRAFT, stepNode.key, stepNode.displayStack, stepNode,
                    stepNode.amount, stockAvail, 0L, prod, machine,
                    blocked, hasMissChild, stepNode.hasAlternatives(), false,
                    workers, stepNode.demandRole, false, isRoot
            ));
        }

        missing.sort(Comparator.comparing(c -> c.stack().getHoverName().getString()));
        // 最终产物固定排在待加工步骤首位
        craft.sort(Comparator.comparing((Cell c) -> !c.isRoot())
                .thenComparing(c -> !c.blocked())
                .thenComparing(c -> !c.missingChild())
                .thenComparing(c -> c.stack().getHoverName().getString()));
        stock.sort(Comparator.comparing(c -> c.stack().getHoverName().getString()));

        missingAll = List.copyOf(missing);
        craftAll = List.copyOf(craft);
        stockAll = List.copyOf(stock);
        filterDirty = true;
    }

    private static boolean indexTree(PlanTreeNode node, @Nullable PlanTreeNode parent,
                                     Map<IngredientKey, PlanTreeNode> firstNodeByKey,
                                     Map<IngredientKey, DemandRole> roleByKey,
                                     Set<IngredientKey> upstreamAltKeys,
                                     Map<Object, PlanTreeNode> craftSteps,
                                     Set<PlanTreeNode> missingChildNodes) {
        firstNodeByKey.putIfAbsent(node.key, node);
        if (node.demandRole != DemandRole.CONSUMED) roleByKey.putIfAbsent(node.key, node.demandRole);
        if (parent != null && parent.hasAlternatives() && node.step == null) upstreamAltKeys.add(node.key);
        if (node.step != null && !node.referenceOnly) {
            Object dedupKey = node.graphNodeId != null ? node.graphNodeId : node;
            craftSteps.putIfAbsent(dedupKey, node);
        }
        boolean anyMissingChild = false;
        for (PlanTreeNode child : node.children) {
            if (indexTree(child, node, firstNodeByKey, roleByKey, upstreamAltKeys, craftSteps, missingChildNodes)) {
                anyMissingChild = true;
            }
        }
        if (anyMissingChild) missingChildNodes.add(node);
        return anyMissingChild || node.missingCount > 0 || node.prerequisiteBlocked;
    }

    static String materialSourceKey(PlanResponse.Availability value, boolean unresolved) {
        if (value.missingCount() > 0) return "missing_source";
        if (unresolved || value.available() < value.needed()) return "unconfirmed_source";
        return "ready_source";
    }

    static long stockToConsume(PlanResponse.Availability value) {
        return Math.max(0L, Math.min(value.needed(), value.available()));
    }

    public void search(String query) {
        String normalized = query == null ? "" : query;
        if (!this.query.equals(normalized)) {
            this.query = normalized;
            scroll = 0;
            filterDirty = true;
        }
    }

    public Rect render(GuiGraphics g, Rect bounds, EditBox searchBox, int mouseX, int mouseY,
                       float partialTick, PlanExtensionViewState extensions) {
        this.bounds = bounds;
        hits.clear();
        hoveredCell = null;
        hoveredStarCell = null;
        hoveredNotes = List.of();
        hoveredToolbarTip = List.of();
        bookmarkAllBounds = null;
        chrome.resetActions();

        int barH = 20;
        int x = bounds.x();
        int y = bounds.y();
        int width = bounds.width();

        int totalAll = missingAll.size() + craftAll.size() + stockAll.size();
        boolean canBookmark = !incomplete && !missingAll.isEmpty();
        String lblAll = text("filter_all") + " " + totalAll;
        String lblMiss = (incomplete ? text("draft_gap_short") : text("filter_missing")) + " " + missingAll.size();
        String lblCraft = text("sec_craft_short") + " " + craftAll.size();
        String lblStock = text("sec_stock_short") + " " + stockAll.size();
        String lblBm = "★ " + text("bookmark_short_btn");

        int wAll = font.width(lblAll) + 10;
        int wMiss = font.width(lblMiss) + 10;
        int wCraft = font.width(lblCraft) + 10;
        int wStock = font.width(lblStock) + 10;
        int wBm = canBookmark ? font.width(lblBm) + 10 : 0;
        int pillsW = wAll + wMiss + wCraft + wStock + 9 + (canBookmark ? wBm + 4 : 0);

        boolean wrapBar = width < pillsW + 84;
        int searchW = wrapBar ? width : Math.min(200, Math.max(76, width - pillsW - 6));
        Rect searchBounds = new Rect(x, y, searchW, barH);
        PlanUiDraw.well(g, searchBounds.x(), searchBounds.y(), searchBounds.width(), searchBounds.height());
        if (searchBox != null) {
            searchBox.setPosition(searchBounds.x() + 6, PlanUiDraw.textCenterY(font, searchBounds.y(), barH));
            searchBox.setWidth(Math.max(10, searchBounds.width() - 12));
            searchBox.setTextColor(Color.TEXT.value());
            searchBox.setHint(Component.translatable("rsi.plan.workspace.search_materials"));
            searchBox.render(g, mouseX, mouseY, partialTick);
        }

        int pillY = wrapBar ? y + barH + 4 : y;
        int px = wrapBar ? x : x + width - pillsW;
        Rect allRect = new Rect(px, pillY, wAll, barH);
        chrome.button(g, allRect, lblAll, filter == Filter.ALL, true, mouseX, mouseY,
                () -> setFilter(Filter.ALL));
        if (allRect.contains(mouseX, mouseY)) {
            hoveredToolbarTip = PlanTooltips.action("rsi.plan.workspace.filter_all", "rsi.plan.tooltip.filter_all");
        }
        px += wAll + 3;
        Rect missRect = new Rect(px, pillY, wMiss, barH);
        chrome.button(g, missRect, lblMiss, filter == Filter.MISSING, true, mouseX, mouseY,
                () -> setFilter(Filter.MISSING));
        if (missRect.contains(mouseX, mouseY)) {
            hoveredToolbarTip = PlanTooltips.of(
                    PlanTooltips.title(incomplete ? ChatFormatting.GOLD : ChatFormatting.RED,
                            incomplete ? "rsi.plan.workspace.sec_draft_missing" : "rsi.plan.workspace.sec_missing"),
                    PlanTooltips.body(incomplete ? "rsi.plan.tooltip.filter_draft_gap" : "rsi.plan.tooltip.filter_missing"));
        }
        px += wMiss + 3;
        Rect craftRect = new Rect(px, pillY, wCraft, barH);
        chrome.button(g, craftRect, lblCraft, filter == Filter.CRAFT, true, mouseX, mouseY,
                () -> setFilter(Filter.CRAFT));
        if (craftRect.contains(mouseX, mouseY)) {
            hoveredToolbarTip = PlanTooltips.action("rsi.plan.workspace.sec_craft", "rsi.plan.tooltip.filter_craft");
        }
        px += wCraft + 3;
        Rect stockRect = new Rect(px, pillY, wStock, barH);
        chrome.button(g, stockRect, lblStock, filter == Filter.STOCK, true, mouseX, mouseY,
                () -> setFilter(Filter.STOCK));
        if (stockRect.contains(mouseX, mouseY)) {
            hoveredToolbarTip = PlanTooltips.action("rsi.plan.workspace.sec_stock", "rsi.plan.tooltip.filter_stock");
        }
        px += wStock + 4;
        if (canBookmark) {
            bookmarkAllBounds = new Rect(px, pillY, wBm, barH);
            chrome.button(g, bookmarkAllBounds, lblBm, false, true, mouseX, mouseY, bookmarkAll);
            if (bookmarkAllBounds.contains(mouseX, mouseY)) {
                hoveredToolbarTip = PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.bookmark_all"),
                        PlanTooltips.body("rsi.plan.bookmark_all.tooltip"));
            }
        }

        // 内凹大容器 (Well)
        int wellTop = pillY + barH + 6;
        int wellH = Math.max(1, bounds.bottom() - wellTop);
        Rect well = new Rect(x, wellTop, width, wellH);
        PlanUiDraw.well(g, well.x(), well.y(), well.width(), well.height());

        if (filterDirty) {
            missingFiltered = missingAll.stream().filter(this::matchesSearch).toList();
            craftFiltered = craftAll.stream().filter(this::matchesSearch).toList();
            stockFiltered = stockAll.stream().filter(this::matchesSearch).toList();
            filterDirty = false;
        }

        boolean showM = (filter == Filter.ALL || filter == Filter.MISSING) && !missingFiltered.isEmpty();
        boolean showC = (filter == Filter.ALL || filter == Filter.CRAFT) && !craftFiltered.isEmpty();
        boolean showS = (filter == Filter.ALL || filter == Filter.STOCK) && !stockFiltered.isEmpty();

        int pad = 7;
        int gap = 5;
        int innerW = Math.max(1, well.width() - pad * 2);
        int minCellW = innerW < 340 ? 124 : 148;
        int cols = Math.max(1, (innerW + gap) / (minCellW + gap));
        int cellW = Math.max(82, (innerW - gap * (cols - 1)) / cols);
        int cellH = extensions.hasNotes() ? 40 : 36;

        int clipLeft = well.x() + 2;
        int clipTop = well.y() + 2;
        int clipRight = well.right() - 2;
        int clipBottom = well.bottom() - 2;
        int viewportH = Math.max(1, clipBottom - clipTop);

        int curY = well.y() + pad - scroll;
        int startY = curY;
        if (clipBottom > clipTop) {
            g.enableScissor(clipLeft, clipTop, clipRight, clipBottom);
            try {
                if (!showM && !showC && !showS) {
                    String empty = text(incomplete && totalAll == 0 ? "no_settled_materials" : "empty");
                    chrome.label(g, empty, well.x() + 10, well.y() + 14, well.width() - 20, Color.MUTED);
                } else {
                    if (showM) {
                        curY = renderSection(g, well.x() + pad, curY, innerW, cols, cellW, cellH, gap,
                                incomplete ? text("sec_draft_missing") : text("sec_missing"),
                                incomplete ? text("sec_draft_hint") : text("sec_missing_hint"),
                                incomplete ? Color.WARNING : Color.ERROR,
                                missingFiltered, clipTop, clipBottom, mouseX, mouseY, extensions);
                        curY += 10;
                    }
                    if (showC) {
                        curY = renderSection(g, well.x() + pad, curY, innerW, cols, cellW, cellH, gap,
                                text("sec_craft"), text("sec_craft_hint"), Color.ACCENT,
                                craftFiltered, clipTop, clipBottom, mouseX, mouseY, extensions);
                        curY += 10;
                    }
                    if (showS) {
                        curY = renderSection(g, well.x() + pad, curY, innerW, cols, cellW, cellH, gap,
                                incomplete ? text("settled_materials") : text("sec_stock"),
                                text("sec_stock_hint"), Color.MUTED,
                                stockFiltered, clipTop, clipBottom, mouseX, mouseY, extensions);
                    }
                }
            } finally {
                g.disableScissor();
            }
        }

        int totalContentH = curY - startY + pad;
        maxScroll = Math.max(0, totalContentH - viewportH);
        scroll = Math.max(0, Math.min(scroll, maxScroll));

        if (maxScroll > 0 && viewportH > 12) {
            int trackX = well.right() - 4;
            int trackTop = well.y() + 4;
            int trackH = well.height() - 8;
            int thumbH = Math.min(trackH, Math.max(12, trackH * viewportH / (viewportH + maxScroll)));
            int thumbY = trackTop + (trackH - thumbH) * scroll / maxScroll;
            g.fill(trackX, trackTop, trackX + 2, trackTop + trackH, Color.SURFACE.value());
            g.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, Color.ACCENT.value());
        }
        return searchBounds;
    }

    /** 在外层浮层与全部裁剪结束后绘制物料卡片与顶部操作悬浮提示，避免穿透或被二级弹窗遮挡。 */
    public void renderTooltip(GuiGraphics g, int mouseX, int mouseY) {
        if (!hoveredToolbarTip.isEmpty() && bounds != null && bounds.contains(mouseX, mouseY)) {
            g.renderComponentTooltip(font, hoveredToolbarTip, mouseX, mouseY);
            return;
        }
        if (hoveredStarCell != null && bounds != null && bounds.contains(mouseX, mouseY)) {
            g.renderComponentTooltip(font, PlanTooltips.of(
                    PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.tooltip.bookmark_item_title"),
                    PlanTooltips.body("rsi.plan.tooltip.bookmark_item_body",
                            plainQty(hoveredStarCell.stack(), hoveredStarCell.missing()))), mouseX, mouseY);
            return;
        }
        if (hoveredCell != null && bounds != null && bounds.contains(mouseX, mouseY)) {
            renderCellTooltip(g, hoveredCell, hoveredNotes, mouseX, mouseY);
        }
    }

    private int renderSection(GuiGraphics g, int x, int y, int width, int cols, int cellW, int cellH, int gap,
                              String title, String rightHint, Color titleColor, List<Cell> items,
                              int clipTop, int clipBottom, int mouseX, int mouseY, PlanExtensionViewState extensions) {
        // 分区标题行（无前置方块图标、无数量背景框）：使用 · 分割，数字加粗并标记语义色（如「缺少材料 · 2 项」）
        int hdrH = 12;
        if (y + hdrH + 2 > clipTop && y < clipBottom) {
            int textY = PlanUiDraw.textCenterY(font, y, hdrH);
            Component titleComp = Component.literal(title).withStyle(ChatFormatting.BOLD);
            g.drawString(font, titleComp, x, textY, titleColor.value(), false);
            int cx = x + font.width(titleComp);

            String sep = " · ";
            g.drawString(font, sep, cx, textY, Color.MUTED.value(), false);
            cx += font.width(sep);

            Component numComp = Component.literal(String.valueOf(items.size())).withStyle(ChatFormatting.BOLD);
            int numColor = titleColor == Color.MUTED ? Color.TEXT.value() : titleColor.value();
            g.drawString(font, numComp, cx, textY, numColor, false);
            cx += font.width(numComp);

            String unit = text("section_unit");
            if (!unit.isEmpty()) {
                g.drawString(font, unit, cx, textY, Color.MUTED.value(), false);
                cx += font.width(unit);
            }

            int hintW = font.width(rightHint);
            int ruleStart = cx + 8;
            boolean showHint = ruleStart + 8 + hintW <= x + width;
            int ruleEnd = showHint ? x + width - hintW - 6 : x + width;
            if (ruleEnd - ruleStart >= 12) {
                g.fill(ruleStart, y + hdrH / 2, ruleEnd, y + hdrH / 2 + 1,
                        PlanUiDraw.withAlpha(Color.BORDER.value(), 0x80));
            }
            if (showHint) {
                chrome.label(g, rightHint, x + width - hintW, textY, hintW + 2, Color.MUTED);
            }
        }
        y += 16;

        int rows = (items.size() + cols - 1) / cols;
        for (int r = 0; r < rows; r++) {
            int cy = y + r * (cellH + gap);
            if (cy + cellH > clipTop && cy < clipBottom) {
                for (int c = 0; c < cols; c++) {
                    int idx = r * cols + c;
                    if (idx >= items.size()) break;
                    int cx = x + c * (cellW + gap);
                    renderCell(g, items.get(idx), cx, cy, cellW, cellH, clipTop, clipBottom, mouseX, mouseY, extensions);
                }
            }
        }
        return y + rows * cellH + Math.max(0, rows - 1) * gap;
    }

    private void renderCell(GuiGraphics g, Cell cell, int cx, int cy, int cellW, int cellH,
                            int clipTop, int clipBottom, int mouseX, int mouseY, PlanExtensionViewState extensions) {
        int hitTop = Math.max(cy, clipTop);
        int hitBot = Math.min(cy + cellH, clipBottom);
        if (hitBot <= hitTop) return;

        Rect visibleRect = new Rect(cx, hitTop, cellW, hitBot - hitTop);
        boolean hover = visibleRect.contains(mouseX, mouseY);
        boolean selected = selectedNode != null && cell.node() != null && cell.node() == selectedNode;

        int stripe = 0;
        int fill = Color.SURFACE.value();
        int border = Color.BORDER.value();

        if (cell.kind() == Kind.MISSING) {
            stripe = incomplete ? Color.WARNING.value() : Color.ERROR.value();
            fill = incomplete ? Color.WARNING_SURFACE.value()
                    : PlanUiDraw.blend(Color.SURFACE.value(), Color.ERROR.value(), 0.14f);
            border = incomplete ? Color.WARNING_BORDER.value()
                    : PlanUiDraw.blend(Color.BORDER.value(), Color.ERROR.value(), 0.45f);
        } else if (cell.kind() == Kind.CRAFT) {
            boolean bad = cell.blocked() || cell.missingChild();
            stripe = bad ? Color.ERROR.value() : Color.ACCENT.value();
            if (bad) {
                fill = PlanUiDraw.blend(Color.SURFACE.value(), Color.ERROR.value(), 0.11f);
                border = PlanUiDraw.blend(Color.BORDER.value(), Color.ERROR.value(), 0.35f);
            }
        }

        if (selected) {
            fill = Color.SELECTED.value();
            border = Color.ACCENT.value();
        } else if (hover) {
            fill = Color.HOVER.value();
            border = Color.ACTIVE_BORDER.value();
        }

        PlanUiDraw.card(g, cx, cy, cellW, cellH, fill, border, stripe);

        int slotSize = 22;
        int slotX = cx + 6;
        int slotY = cy + (cellH - slotSize) / 2;
        PlanUiDraw.slot(g, slotX, slotY, slotSize, slotSize);
        FluidTokenRenderer.render(g, cell.stack(), slotX + 3, slotY + 3);

        // 槽位右下角数量角标（对齐 mc_ui.html）
        String slotBadge = cell.kind() == Kind.MISSING
                ? "-" + PlanRenderEngine.formatCompact(cell.missing())
                : cell.kind() == Kind.CRAFT
                        ? "×" + PlanRenderEngine.formatCompact(cell.production())
                        : PlanRenderEngine.formatCompact(cell.needed());
        int badgeCol = cell.kind() == Kind.MISSING ? (incomplete ? 0xFFFCD34D : 0xFFFDA4AF) : 0xFFFFFFFF;
        g.pose().pushPose();
        g.pose().translate(0, 0, 200);
        g.drawString(font, slotBadge, slotX + slotSize - 1 - font.width(slotBadge), slotY + slotSize - 8, badgeCol, true);
        g.pose().popPose();

        int textX = slotX + slotSize + 6;
        int rightEdge = cx + cellW - 5;
        int badgeRight = rightEdge;
        Rect starBounds = new Rect(0, 0, 0, 0);
        boolean hasNoteRow = cellH >= 40;
        int line1Y = cy + (hasNoteRow ? 5 : 7);
        int line2Y = cy + (hasNoteRow ? 16 : 19);

        if (cell.kind() == Kind.MISSING && !incomplete) {
            int starW = 10;
            starBounds = new Rect(badgeRight - starW, Math.max(line1Y - 2, clipTop), starW,
                    Math.min(12, hitBot - Math.max(line1Y - 2, clipTop)));
            boolean starHover = starBounds.contains(mouseX, mouseY);
            if (starHover) hoveredStarCell = cell;
            g.drawString(font, "★", badgeRight - starW + 1, line1Y,
                    (starHover ? Color.WARNING : Color.MUTED).value(), false);
            badgeRight -= starW + 2;
        }

        // 右上状态微标（最终产物与可换路样式一致，可同时并排展示）
        if (cell.isRoot()) {
            badgeRight = drawMicroTag(g, text("tag_final"), Color.READY.value(), textX, line1Y, badgeRight);
        }
        String microTag = null;
        int microColor = Color.MUTED.value();
        if (cell.blocked()) { microTag = text("tag_unbound"); microColor = Color.ERROR.value(); }
        else if (cell.hasAlt() || cell.hasUpstreamAlt()) { microTag = text("tag_alt"); microColor = Color.WARNING.value(); }
        else if (cell.parallelWorkers() > 1) { microTag = cell.parallelWorkers() + "×"; microColor = Color.ACCENT.value(); }
        else if (cell.role() == DemandRole.CATALYST) { microTag = text("tag_catalyst"); microColor = Color.REFERENCE.value(); }
        else if (cell.role() == DemandRole.FUEL) { microTag = text("tag_fuel"); microColor = Color.WARNING.value(); }
        if (microTag != null) {
            badgeRight = drawMicroTag(g, microTag, microColor, textX, line1Y, badgeRight);
        }

        chrome.label(g, cell.stack().getHoverName().getString(), textX, line1Y, Math.max(10, badgeRight - textX), Color.TEXT);

        int line2W = Math.max(10, rightEdge - textX);
        if (cell.kind() == Kind.MISSING) {
            String qty = plainQty(cell.stack(), cell.missing());
            int missColor = (incomplete ? Color.WARNING : Color.ERROR).value();
            String missLbl = incomplete ? text("draft_gap_short") : text("short_missing");
            if (incomplete && cell.available() < 0) {
                drawRichLine(g, textX, line2Y, line2W,
                        new RichPart(missLbl + " ", missColor, false),
                        new RichPart(qty, missColor, true));
            } else {
                String avail = cell.available() < 0 ? "—" : plainQty(cell.stack(), cell.available());
                drawRichLine(g, textX, line2Y, line2W,
                        new RichPart(missLbl + " ", missColor, false),
                        new RichPart(qty, missColor, true),
                        new RichPart(" · " + text("label_stock") + " ", Color.MUTED.value(), false),
                        new RichPart(avail, cell.available() < 0 ? Color.MUTED.value() : Color.TEXT.value(), cell.available() >= 0));
            }
        } else if (cell.kind() == Kind.CRAFT) {
            String prodQty = plainQty(cell.stack(), cell.production());
            int craftBlue = PlanUiDraw.isLight(Color.SURFACE.value()) ? 0xFF0284C7 : 0xFF38BDF8;
            if (cell.machineLabel().isEmpty()) {
                drawRichLine(g, textX, line2Y, line2W,
                        new RichPart(text("short_need") + " ", craftBlue, false),
                        new RichPart(prodQty, craftBlue, true));
            } else {
                drawRichLine(g, textX, line2Y, line2W,
                        new RichPart(text("short_need") + " ", craftBlue, false),
                        new RichPart(prodQty, craftBlue, true),
                        new RichPart(" · " + cell.machineLabel(), Color.MUTED.value(), false));
            }
        } else if (cell.pendingRoot()) {
            drawRichLine(g, textX, line2Y, line2W,
                    new RichPart(text("pending_root") + " ", Color.MUTED.value(), false),
                    new RichPart(plainQty(cell.stack(), cell.needed()), Color.TEXT.value(), true));
        } else {
            String need = plainQty(cell.stack(), cell.needed());
            String avail = cell.available() < 0 ? "—" : plainQty(cell.stack(), cell.available());
            drawRichLine(g, textX, line2Y, line2W,
                    new RichPart(text("label_consume") + " ", Color.MUTED.value(), false),
                    new RichPart(need, Color.TEXT.value(), true),
                    new RichPart(" · " + text("label_stock") + " ", Color.MUTED.value(), false),
                    new RichPart(avail, cell.available() < 0 ? Color.MUTED.value() : Color.TEXT.value(), cell.available() >= 0));
        }

        List<MaterialNote> notes = extensions.notes(cell.stack());
        if (!notes.isEmpty() && cellH >= 36) {
            String noteText = notes.stream().map(MaterialNote::note).filter(s -> !s.isBlank()).findFirst().orElse("");
            if (!noteText.isEmpty()) chrome.label(g, noteText, textX, cy + 27, line2W, Color.REFERENCE);
        }

        hits.add(new CellHit(visibleRect, starBounds, cell));
        if (hover) {
            hoveredCell = cell;
            hoveredNotes = notes;
        }
    }

    private void renderCellTooltip(GuiGraphics g, Cell cell, List<MaterialNote> notes, int mouseX, int mouseY) {
        List<Component> lines = new ArrayList<>(Screen.getTooltipFromItem(Minecraft.getInstance(), cell.stack()));
        if (cell.kind() == Kind.MISSING) {
            String miss = plainQty(cell.stack(), cell.missing());
            String avail = cell.available() < 0 ? "—" : plainQty(cell.stack(), cell.available());
            if (incomplete) {
                lines.add(Component.translatable("rsi.plan.workspace.tt_draft_gap", miss, avail)
                        .withStyle(ChatFormatting.YELLOW));
            } else {
                lines.add(Component.translatable("rsi.plan.workspace.tt_missing", miss, avail)
                        .withStyle(ChatFormatting.RED));
            }
            if (cell.hasUpstreamAlt()) {
                lines.add(Component.translatable("rsi.plan.workspace.tt_upstream_alt").withStyle(ChatFormatting.GOLD));
            }
            if (!incomplete) lines.add(Component.translatable("rsi.plan.workspace.tt_bookmark").withStyle(ChatFormatting.GRAY));
        } else if (cell.kind() == Kind.CRAFT) {
            String prod = plainQty(cell.stack(), cell.production());
            if (cell.machineLabel().isEmpty()) {
                lines.add(Component.translatable("rsi.plan.workspace.tt_craft_step_plain", prod)
                        .withStyle(ChatFormatting.AQUA));
            } else {
                lines.add(Component.translatable("rsi.plan.workspace.tt_craft_step", prod, cell.machineLabel())
                        .withStyle(ChatFormatting.AQUA));
            }
            if (cell.blocked()) lines.add(Component.translatable("rsi.plan.details.blocked").withStyle(ChatFormatting.RED));
            if (cell.hasAlt()) lines.add(Component.translatable("rsi.plan.workspace.tt_has_alt").withStyle(ChatFormatting.GOLD));
        } else if (cell.pendingRoot()) {
            lines.add(Component.translatable("rsi.plan.workspace.tt_pending_root",
                    plainQty(cell.stack(), cell.needed())).withStyle(ChatFormatting.GRAY));
        } else {
            String need = plainQty(cell.stack(), cell.needed());
            String avail = cell.available() < 0 ? "—" : plainQty(cell.stack(), cell.available());
            lines.add(Component.translatable("rsi.plan.workspace.tt_stock_use", need, avail).withStyle(ChatFormatting.GREEN));
        }
        for (MaterialNote note : notes) {
            if (!note.note().isBlank()) lines.add(Component.literal(note.note()).withStyle(ChatFormatting.LIGHT_PURPLE));
            note.tooltipLines().forEach(line -> lines.add(Component.literal(line).withStyle(ChatFormatting.GRAY)));
        }
        g.renderComponentTooltip(font, lines, mouseX, mouseY);
    }

    private boolean matchesSearch(Cell cell) {
        if (query.isEmpty()) return true;
        String name = cell.stack().getHoverName().getString() + " " + cell.machineLabel();
        String id = BuiltInRegistries.ITEM.getKey(cell.stack().getItem()).toString();
        return MaterialSearchMatcher.matches(name, id, query);
    }

    public boolean click(double x, double y, int button) {
        if (bounds == null || !bounds.contains(x, y)) return false;
        if (chrome.click(x, y, button)) return true;
        for (CellHit hit : hits) {
            if (!hit.bounds().contains(x, y)) continue;
            Cell cell = hit.cell();
            if (!incomplete && cell.kind() == Kind.MISSING
                    && (button == 1 || button == 2 || (button == 0 && hit.starBounds().contains(x, y)))) {
                bookmark.accept(cell.stack(), cell.missing());
                return true;
            }
            if (button == 0) {
                if (inspectNode != null && cell.node() != null) inspectNode.accept(cell.node());
                else locate.accept(cell.key());
                return true;
            }
        }
        return true;
    }

    public void scroll(double delta) {
        scroll = Math.max(0, Math.min(maxScroll, scroll - (int) (delta * 38)));
    }

    /** 绘制带局部语义配色与加粗的复合单行文本，超出可用宽度自动省略。 */
    private void drawRichLine(GuiGraphics g, int x, int y, int maxWidth, RichPart... parts) {
        int curX = x;
        int limit = x + maxWidth;
        for (RichPart part : parts) {
            if (part == null || part.text() == null || part.text().isEmpty()) continue;
            int remain = limit - curX;
            if (remain <= 4) break;
            Component full = part.bold()
                    ? Component.literal(part.text()).withStyle(ChatFormatting.BOLD)
                    : Component.literal(part.text());
            int w = font.width(full);
            if (w <= remain) {
                g.drawString(font, full, curX, y, part.color(), false);
                curX += w;
            } else {
                String fitted = chrome.fit(part.text(), remain);
                Component clipped = part.bold()
                        ? Component.literal(fitted).withStyle(ChatFormatting.BOLD)
                        : Component.literal(fitted);
                g.drawString(font, clipped, curX, y, part.color(), false);
                break;
            }
        }
    }

    private int drawMicroTag(GuiGraphics g, String label, int color, int minLeft, int lineY, int rightEdge) {
        int tagW = font.width(label) + 6;
        if (rightEdge - tagW - minLeft < 28) return rightEdge;
        int tagX = rightEdge - tagW;
        int tagY = lineY - 1;
        g.fill(tagX, tagY, rightEdge, tagY + 10, PlanUiDraw.withAlpha(color, 0x26));
        g.drawString(font, label, tagX + 3, lineY, color, false);
        return tagX - 3;
    }

    private String resolveWorkstationLabel(PlanTreeNode stepNode) {
        if (stepNode.step == null) return "";
        if (stepNode.step.modType() != null) {
            String bound = PlanRenderEngine.findBoundMachineLabel(stepNode.step.modType().id(), stepNode.step.recipeId());
            if (bound != null && !bound.isBlank()) return bound;
        }
        if (recipePreview != null) {
            var station = recipePreview.workstationName(stepNode.step.recipeId());
            if (station.isPresent() && !station.get().getString().isBlank()) {
                return station.get().getString();
            }
        }
        return stepNode.step.modType() != null
                ? PlanRenderEngine.formatMachineLabel(stepNode.step)
                : text("recursive_crafting");
    }

    private static String plainQty(ItemStack stack, long amount) {
        String num = PlanRenderEngine.formatCompact(amount);
        return FluidTokenItem.isToken(stack) ? num + " mB" : num;
    }

    private static String text(String key) {
        return Component.translatable("rsi.plan.workspace." + key).getString();
    }
}

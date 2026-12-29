package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;

import com.huanghuang.rsintegration.api.RSIPlanExtensions.MaterialNote;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.client.PlanMaterialTableModel.Alternative;
import com.huanghuang.rsintegration.crafting.plan.client.PlanMaterialTableModel.Cell;
import com.huanghuang.rsintegration.crafting.plan.client.PlanMaterialTableModel.Kind;
import com.huanghuang.rsintegration.crafting.tree.PlanMachineLabels;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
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
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 服务端材料清单，支持分组折叠、固定筛选和按需绘制卡片。 */
public final class PlanMaterialTable {
    public enum Filter { ALL, MISSING, CRAFT, STOCK, RETURN, FAVORITES }

    private record CellHit(Rect bounds, Cell cell) {}
    private record RichPart(String text, int color, boolean bold) {}
    private static final Rect EMPTY = new Rect(0, 0, 0, 0);
    private static final int ACTION_SIZE = 14;
    private static final int ACTION_STEP = ACTION_SIZE + 1;
    private static final int ACTION_PAIR = ACTION_STEP + ACTION_SIZE;
    private static final int FAVORITE_SNAPSHOT_LIMIT = 4096;

    private final Font font;
    private final PlanWorkspaceChrome chrome;
    private final Consumer<IngredientKey> locate;
    private final BiConsumer<ItemStack, Long> bookmark;
    private final Runnable bookmarkAll;
    private static final int THUMB_HEIGHT = 15;
    private Rect rail = EMPTY;
    private int railThumbHeight = THUMB_HEIGHT;
    private boolean nativeRail;
    private final UiScroll scroller = new UiScroll();
    private final List<CellHit> hits = new ArrayList<>();
    private final PlanMaterialTableModel model;
    private final Map<Kind, List<Cell>> filtered = new EnumMap<>(Kind.class);
    private final Map<Kind, List<Cell>> favoriteGroups = new EnumMap<>(Kind.class);
    private final Set<Kind> folded = EnumSet.noneOf(Kind.class);
    private final Set<IngredientKey> favorites = new HashSet<>();
    private final Set<IngredientKey> favoriteView = Collections.unmodifiableSet(favorites);
    private final Set<IngredientKey> sessionBookmarks = new HashSet<>();
    /** 按条目身份缓存 SearchText，避免每次按键或库存刷新重算全表 4,096 项的拼音与首字母。 */
    private final Map<SearchCacheKey, MaterialSearchMatcher.SearchText> searchTextCache = new HashMap<>();

    private record SearchCacheKey(Kind kind, IngredientKey key, String name, String machineLabel,
                                  DemandRole role, boolean isRoot, @Nullable Object recipeId) {}

    @Nullable private Consumer<PlanTreeNode> inspectNode, locateNode, chooseRecipe, chooseMaterial;
    @Nullable private Consumer<List<ItemStack>> bookmarkMatches;
    @Nullable private Runnable machines, embers;
    @Nullable private RecipePreviewRenderer recipePreview;
    @Nullable private PlanTreeNode selectedNode;
    private boolean filterDirty = true, incomplete, favoritesLoaded, hasMachines, hasEmbers;
    private Rect bounds = EMPTY;
    private Filter filter = Filter.ALL, beforeMissing = Filter.ALL;
    private String query = "";
    @Nullable private PlanExtensionViewState extensions;
    private long decorationRevision;
    @Nullable private Cell hoveredCell;
    private List<MaterialNote> hoveredNotes = List.of();
    private List<Component> hoveredToolbarTip = List.of();
    @Nullable private PlanMaterialGrid grid;
    private int cursor = -1;
    private List<Alternative> picker = List.of();
    private int firstChoice, choiceCursor, choiceRows = 1;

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

    public void setShortcuts(Consumer<PlanTreeNode> locateNode, Consumer<PlanTreeNode> chooseRecipe,
                             Consumer<PlanTreeNode> chooseMaterial, Runnable machines, Runnable embers) {
        this.locateNode = locateNode;
        this.chooseRecipe = chooseRecipe;
        this.chooseMaterial = chooseMaterial;
        this.machines = machines;
        this.embers = embers;
    }

    public void setBookmarkMatches(Consumer<List<ItemStack>> fn) { bookmarkMatches = fn; }

    /** 材料页与合成树共用已确认的收藏，避免轮询配方浏览器。 */
    Set<IngredientKey> favoriteKeys() {
        if (!favoritesLoaded) refreshFavorites();
        return favoriteView;
    }

    /** 仅记录浏览器已确认的收藏结果。 */
    public void rememberBookmark(ItemStack stack) {
        if (stack.isEmpty()) return;
        IngredientKey key = IngredientKey.of(stack);
        sessionBookmarks.add(key);
        if (favorites.add(key)) filterDirty = true;
    }

    private void refreshFavorites() {
        favoritesLoaded = true;
        try {
            Set<IngredientKey> snapshot = new HashSet<>(sessionBookmarks);
            for (ItemStack stack : RecipeBrowserBridge.favoriteItems(FAVORITE_SNAPSHOT_LIMIT)) {
                if (!stack.isEmpty()) snapshot.add(IngredientKey.of(stack));
            }
            if (!favorites.equals(snapshot)) {
                favorites.clear();
                favorites.addAll(snapshot);
                filterDirty = true;
            }
        } catch (LinkageError | RuntimeException failure) {
            RsiCore.LOGGER.debug("[RSI-Plan] Cannot read recipe browser bookmarks", failure);
        }
    }

    public void setFilter(Filter next) {
        if (next == null) next = Filter.ALL;
        if (next == Filter.MISSING && filter != Filter.MISSING) beforeMissing = filter;
        filter = next;
        if (filter == Filter.FAVORITES) favoritesLoaded = false;
        folded.clear();
        scroller.reset();
        invalidateGrid();
    }

    public boolean isOnlyMissing() { return filter == Filter.MISSING; }

    public void setOnlyMissing(boolean only) {
        if (only == isOnlyMissing()) return;
        if (only && model.missing().isEmpty()) return;
        setFilter(only ? Filter.MISSING : beforeMissing);
    }

    public void toggleMissingFilter() { setOnlyMissing(!isOnlyMissing()); }

    public void update(PlanResponse plan) { update(plan, null); }

    public void update(PlanResponse plan, @Nullable PlanTreeNode root) {
        searchTextCache.clear();
        model.update(plan, root);
        hasMachines = !plan.machineCandidates().isEmpty();
        hasEmbers = plan.embersCode() != null && plan.embersCode().length > 0
                && plan.embersAspectNames() != null && plan.embersInputNames() != null;
        syncModelState();
    }

    boolean ownsTree(@Nullable PlanTreeNode root) { return model.ownsTree(root); }

    Set<PlanTreeNode> missingChain() { return model.missingChain(); }

    /**
     * 只有库存数量变化时增量更新材料表。调用方须先更新计划材料视图与对应树节点可用量，
     * 这里只重建变更条目及其祖先上的生产卡片；若结构或环境变化则回退完整重建。
     */
    public void updateInventory(PlanResponse plan, @Nullable PlanTreeNode root,
                                Collection<IngredientKey> changedKeys) {
        List<Alternative> choices = model.ownsTree(root) ? picker : List.of();
        if (model.updateInventory(plan, root, changedKeys)) {
            syncModelState();
            // 库存更新不会改变配方锁定或其所属节点。
            if (!choices.isEmpty()) picker = choices;
        }
    }

    PlanMaterialTableModel model() { return model; }

    List<Cell> filteredMissing() { ensureFiltered(); return filtered.get(Kind.MISSING); }
    List<Cell> filteredCraft() { ensureFiltered(); return filtered.get(Kind.CRAFT); }
    List<Cell> filteredStock() { ensureFiltered(); return filtered.get(Kind.STOCK); }

    private void syncModelState() {
        incomplete = model.incomplete();
        if (isOnlyMissing() && model.missing().isEmpty()) setOnlyMissing(false);
        filterDirty = true;
        invalidateGrid();
    }

    private void invalidateGrid() {
        releaseScrollbar();
        rail = EMPTY;
        grid = null;
        cursor = -1;
        picker = List.of();
        hits.clear();
        chrome.resetActions();
        hoveredCell = null;
    }

    private void ensureFiltered() {
        if (model.refreshIfLocaleChanged()) syncModelState();
        if (!filterDirty) return;
        filtered.put(Kind.MISSING, filterList(model.missing()));
        filtered.put(Kind.CRAFT, filterList(model.craft()));
        filtered.put(Kind.STOCK, filterList(model.stock()));
        filtered.put(Kind.RETURN, filterList(model.returns()));
        favoriteGroups.clear();
        if (!favorites.isEmpty()) {
            // 同一材料可同时来自库存和合成。
            Set<IngredientKey> seen = new HashSet<>();
            filtered.forEach((kind, cells) -> {
                for (Cell cell : cells) if (favorites.contains(cell.key()) && seen.add(cell.key())) {
                    favoriteGroups.computeIfAbsent(kind, ignored -> new ArrayList<>()).add(cell);
                }
            });
        }
        filterDirty = false;
    }

    static String materialSourceKey(PlanResponse.Availability value, boolean unresolved) {
        if (value.missingCount() > 0) return "missing_source";
        if (unresolved || value.available() < value.needed()) return "unconfirmed_source";
        return "ready_source";
    }

    static long stockToConsume(PlanResponse.Availability value) { return PlanMaterialTableModel.stockToConsume(value); }

    public void search(String query) {
        String norm = MaterialSearchMatcher.normalizeQuery(query);
        if (!this.query.equals(norm)) {
            this.query = norm;
            folded.clear();
            scroller.reset();
            filterDirty = true;
            invalidateGrid();
        }
    }

    private List<Cell> filterList(List<Cell> src) {
        if (query.isEmpty()) return src;
        List<Cell> out = new ArrayList<>();
        for (Cell c : src) {
            if (searchTextFor(c).matches(query)) out.add(c);
        }
        return out;
    }

    private MaterialSearchMatcher.SearchText searchTextFor(Cell c) {
        Object recipeId = c.kind() == Kind.CRAFT && c.node() != null && c.node().step != null
                ? c.node().step.recipeId() : null;
        // 含外部扩展注释时按扩展修订号区分，普通无扩展材料直接稳定命中缓存。
        if (extensions != null && !extensions.notes(c.stack()).isEmpty()) {
            return buildSearchText(c, recipeId, true);
        }
        SearchCacheKey cacheKey = new SearchCacheKey(c.kind(), c.key(), c.name(), c.machineLabel(),
                c.role(), c.isRoot(), recipeId);
        return searchTextCache.computeIfAbsent(cacheKey, ignored -> buildSearchText(c, recipeId, false));
    }

    private MaterialSearchMatcher.SearchText buildSearchText(Cell c, @Nullable Object recipeId, boolean includeNotes) {
        StringBuilder name = new StringBuilder(c.name()).append(' ').append(c.machineLabel());
        if (c.isRoot()) name.append(' ').append(text("tag_final"));
        if (c.role() == DemandRole.CATALYST) name.append(' ').append(text("tag_catalyst"));
        if (c.role() == DemandRole.FUEL) name.append(' ').append(text("tag_fuel"));
        if (includeNotes && extensions != null) {
            for (MaterialNote note : extensions.notes(c.stack())) name.append(' ').append(note.note());
        }
        String registry = BuiltInRegistries.ITEM.getKey(c.stack().getItem()).toString();
        if (FluidTokenItem.isToken(c.stack())) {
            var fluid = FluidTokenItem.resource(c.stack());
            if (fluid != null) registry += " " + fluid.id();
        }
        if (recipeId != null) {
            registry += " " + recipeId;
        }
        return MaterialSearchMatcher.prepare(name.toString(), registry);
    }

    private Map<Kind, List<Cell>> visibleGroups() {
        return switch (filter) {
            case ALL -> filtered;
            case FAVORITES -> favoriteGroups;
            case MISSING -> Map.of(Kind.MISSING, filtered.get(Kind.MISSING));
            case CRAFT -> Map.of(Kind.CRAFT, filtered.get(Kind.CRAFT));
            case STOCK -> Map.of(Kind.STOCK, filtered.get(Kind.STOCK));
            case RETURN -> Map.of(Kind.RETURN, filtered.get(Kind.RETURN));
        };
    }

    private static int total(Map<Kind, List<Cell>> groups) {
        int n = 0;
        for (List<Cell> group : groups.values()) n += group.size();
        return n;
    }

    /** 搜索已移入工作区工具栏，保留旧签名供嵌入页调用。 */
    public Rect render(GuiGraphics g, Rect bounds, EditBox searchBox, int mx, int my, float pt, PlanExtensionViewState ext) {
        if (!bounds.equals(this.bounds)) releaseScrollbar();
        this.bounds = bounds;
        hits.clear(); hoveredCell = null; hoveredNotes = List.of(); hoveredToolbarTip = List.of();
        chrome.resetActions();
        rail = EMPTY;
        if (bounds.width() <= 0 || bounds.height() <= 0) return EMPTY;
        if (!favoritesLoaded) refreshFavorites();
        if (ext != extensions || decorationRevision != ext.decorationRevision()) {
            extensions = ext;
            decorationRevision = ext.decorationRevision();
            if (!query.isEmpty()) filterDirty = true;
        }
        ensureFiltered();
        if (!picker.isEmpty()) {
            renderPicker(g, mx, my);
            return EMPTY;
        }
        int bar = bounds.height() < 150 ? 16 : 19;
        int gap = bounds.height() < 150 ? 2 : 4;
        Rect body = new Rect(bounds.x(), bounds.y() + bar + gap, bounds.width(), Math.max(0, bounds.height() - bar - gap));
        renderTabs(g, bar, mx, my);
        if (body.height() < 3) return EMPTY;
        PlanSurface.line(g, body.x(), body.y(), body.right(), body.y(), Color.BORDER.value());
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC && body.height() > THUMB_HEIGHT + 6 && body.width() > 48) {
            // 单列布局也要保留收藏和定位的点击区。
            if (body.width() < 180) {
                rail = new Rect(body.right() - 5, body.y() + 3, 4, body.height() - 6);
            } else {
                rail = new Rect(body.right() - 13, body.y() + 3, 12, body.height() - 6);
                body = new Rect(body.x(), body.y(), body.width() - 14, body.height());
            }
        }
        nativeRail = rail != EMPTY;
        railThumbHeight = THUMB_HEIGHT;
        if (rail == EMPTY) {
            rail = new Rect(body.right() - 6, body.y() + 3, 6, Math.max(1, body.height() - 6));
            railThumbHeight = 0;
        }
        grid = new PlanMaterialGrid(body, ext.hasNotes(), visibleGroups(), folded);
        if (cursor >= grid.count) cursor = -1;
        scroller.setExtent(grid.height, body.height());
        if (railThumbHeight == 0) railThumbHeight = scroller.thumbHeight(rail.height(), 12);
        int clipT = body.y() + 1, clipB = body.bottom() - 1;
        g.enableScissor(body.x() + 1, clipT, body.right() - 1, clipB);
        try {
            if (grid.sections.isEmpty()) {
                String key = incomplete && total(filtered) == 0 && query.isEmpty() ? "no_settled_materials"
                        : !query.isEmpty() ? "empty" : filter == Filter.FAVORITES ? "bill_no_favorites"
                        : filter == Filter.RETURN ? "no_leftovers" : "empty";
                chrome.label(g, text(key), body.x() + 7, body.y() + 9, body.width() - 14, Color.MUTED);
            }
            for (PlanMaterialGrid.Section section : grid.sections) {
                int x = body.x() + grid.padding;
                int y = body.y() + section.top() - scroller.offset();
                if (y + grid.header > clipT && y < clipB) {
                    renderGroupHeader(g, section, x, y, body.width() - 2 * grid.padding - 3, clipT, clipB, mx, my);
                }
                int first = Math.max(0, (clipT - y - grid.header) / grid.stride());
                for (int row = first; row < section.rows(); row++) {
                    int cy = body.y() + grid.rowY(section, row) - scroller.offset();
                    if (cy >= clipB) break;
                    for (int col = 0; col < grid.columns; col++) {
                        int local = row * grid.columns + col;
                        if (local >= section.items().size()) break;
                        int cx = x + col * (grid.cellWidth + grid.gap);
                        renderCell(g, section.items().get(local), section.start() + local,
                                cx, cy, grid.cellWidth, grid.cellHeight, clipT, clipB, mx, my, ext);
                    }
                }
            }
        } finally { g.disableScissor(); }
        if (nativeRail) {
            if (!scroller.canScroll()) releaseScrollbar();
            if (rail.width() == 12) {
                PlanUiDraw.slot(g, rail.x() - 1, rail.y() - 1, 14, rail.height() + 2);
                PlanSurface.creativeThumb(g, rail.x(), thumbTop(), scroller.canScroll());
            } else if (scroller.canScroll()) {
                UiDraw.scrollRail(g, rail.x(), rail.y(), rail.width(), rail.height(), thumbTop(), THUMB_HEIGHT,
                        Color.BORDER.value(), Color.MUTED.value());
            }
        } else UiDraw.scrollbar(g, scroller, body.right() - 4, body.y() + 3, Math.max(1, body.height() - 6), 2, 12,
                Color.SURFACE.value(), Color.ACCENT.value());
        return EMPTY;
    }

    private void renderTabs(GuiGraphics g, int bar, int mx, int my) {
        boolean lunar = PlanUiConfig.renderingMoonlight();
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        Filter[] tabs = Filter.values();
        String[] labels = {text("filter_all"), text(incomplete ? "draft_gap_short" : "filter_missing"),
                text("sec_craft_short"), text("filter_stock"), text("bill_return"), text("bookmark_short_btn")};
        String[] compact = {labels[0], labels[1], text("filter_craft"), labels[3], labels[4], "★"};
        int[] counts = {total(filtered), filtered.get(Kind.MISSING).size(), filtered.get(Kind.CRAFT).size(),
                filtered.get(Kind.STOCK).size(), filtered.get(Kind.RETURN).size(), total(favoriteGroups)};
        int gap = bounds.width() < 250 ? 1 : 3, required = gap * (tabs.length - 1);
        int[] widths = new int[tabs.length];
        for (int i = 0; i < tabs.length; i++) {
            String count = PlanMachineLabels.formatCompact(counts[i]);
            if (lunar || (!classic && tabs[i] == Filter.FAVORITES)) widths[i] = font.width(labels[i]) + font.width(count) + (tabs[i] == Filter.FAVORITES ? 28 : 17);
            else {
                labels[i] += " " + count;
                widths[i] = font.width(labels[i]) + 12;
            }
            required += widths[i];
        }
        boolean tight = required > bounds.width();
        int width = (bounds.width() - gap * (tabs.length - 1)) / tabs.length;
        int x = bounds.x();
        for (int i = 0; i < tabs.length; i++) {
            Filter target = tabs[i];
            int w = tight ? (i + 1 == tabs.length ? bounds.right() - x : width) : widths[i];
            Rect r = new Rect(x, bounds.y(), w, bar);
            String label = labels[i];
            if (tight && font.width(label) > w - 6) {
                label = compact[i];
                if (font.width(label) > w - 6) label = font.plainSubstrByWidth(label, Math.max(1, w - 6));
            }
            Runnable select = () -> {
                if (target == Filter.MISSING) toggleMissingFilter();
                else setFilter(target);
            };
            if (lunar || (!classic && target == Filter.FAVORITES)) {
                renderChip(g, r, target, label, counts[i], r.contains(mx, my));
                chrome.registerHit(r, select, null);
            } else chrome.segmentedTab(g, r, label, filter == target, mx, my, select);
            if (r.contains(mx, my)) {
                if (target == Filter.MISSING && incomplete) {
                    hoveredToolbarTip = PlanTooltips.action("rsi.plan.workspace.sec_draft_missing",
                            model.missing().isEmpty() ? "rsi.plan.details.shortage_unknown_hint" : "rsi.plan.tooltip.filter_draft_gap");
                } else if (w < widths[i]) {
                    // 紧凑页签可省略计数或缩短筛选名。
                    String full = labels[i] + (lunar || (!classic && target == Filter.FAVORITES) ? " " + counts[i] : "");
                    hoveredToolbarTip = List.of(Component.literal(full));
                }
            }
            x += w + gap;
        }
    }

    private void renderChip(GuiGraphics g, Rect r, Filter target, String label, int count, boolean hover) {
        boolean active = filter == target, favorite = target == Filter.FAVORITES;
        int ink = (active ? Color.ACCENT : hover ? Color.TEXT : Color.MUTED).value();
        if (active || hover) {
            int fill = active ? PlanUiDraw.blend(Color.BACKGROUND.value(), ink, .14f) : Color.HOVER.value();
            PlanSurface.button(g, r.x(), r.y(), r.width(), r.height(), fill, 0);
        }
        String number = PlanMachineLabels.formatCompact(count);
        int badgeW = font.width(number) + 5;
        if (favorite && ("★".equals(label) || font.width(label) + 17 > r.width())) label = "";
        int labelW = font.width(label) + (favorite ? 11 : 0);
        boolean badge = labelW + badgeW + 10 <= r.width();
        int start = r.x() + (r.width() - labelW - (badge ? badgeW + 4 : 0)) / 2;
        int line = PlanUiDraw.textCenterY(font, r.y(), r.height());
        if (favorite) (active ? PlanControlIcon.STAR_FILLED : PlanControlIcon.STAR)
                .paint(g, start + 5, r.y() + r.height() / 2, 10, active ? Color.WARNING.value() : ink);
        if (!label.isEmpty()) PlanSurface.strong(g, font, label, start + (favorite ? 11 : 0), line, ink);
        if (badge) {
            int badgeX = start + labelW + 4;
            int tint = target == Filter.MISSING && count > 0 ? (incomplete ? Color.WARNING : Color.ERROR).value() : ink;
            int fill = PlanUiDraw.blend(Color.BACKGROUND.value(), tint, active ? .28f : .11f);
            PlanSurface.button(g, badgeX, line - 2, badgeW, 12, fill, 0);
            g.drawString(font, number, badgeX + 3, line, tint, false);
        }
    }

    public void renderTooltip(GuiGraphics g, int mx, int my) {
        if (!bounds.contains(mx, my)) return;
        if (!hoveredToolbarTip.isEmpty()) g.renderComponentTooltip(font, hoveredToolbarTip, mx, my);
        else if (hoveredCell != null) renderCellTooltip(g, hoveredCell, hoveredNotes, mx, my);
    }

    private void renderGroupHeader(GuiGraphics g, PlanMaterialGrid.Section group, int x, int y, int w,
                                   int clipT, int clipB, int mx, int my) {
        Kind kind = group.kind();
        String title = switch (kind) {
            case MISSING -> text(incomplete ? "sec_draft_missing" : "sec_missing");
            case CRAFT -> text("sec_craft");
            case STOCK -> text(incomplete ? "settled_materials" : "sec_stock");
            case RETURN -> text("leftovers");
        };
        String hint = switch (kind) {
            case MISSING -> text(incomplete ? "sec_draft_hint" : "sec_missing_hint");
            case CRAFT -> text("sec_craft_hint");
            case STOCK -> text("sec_stock_hint");
            case RETURN -> text("auto_return");
        };
        Color color = switch (kind) {
            case MISSING -> incomplete ? Color.WARNING : Color.ERROR;
            case CRAFT -> Color.ACCENT;
            case STOCK -> Color.READY;
            case RETURN -> Color.REFERENCE;
        };
        boolean collapsed = folded.contains(kind);
        int h = grid.header - 1, ty = PlanUiDraw.textCenterY(font, y, h);
        int right = x + w;
        boolean lunar = PlanUiConfig.renderingMoonlight();
        if (kind == Kind.MISSING && !incomplete && filter != Filter.FAVORITES) {
            boolean matched = !query.isEmpty() && bookmarkMatches != null;
            boolean saved = favoriteGroups.getOrDefault(Kind.MISSING, List.of()).size() == group.items().size();
            String action = text(saved ? "bookmark_short_btn" : matched ? "bill_bookmark_matches" : "bookmark_all_short");
            int iconW = 11;
            int buttonW = Math.min(w / 2, font.width(action) + iconW + 8);
            if (font.width(action) + iconW > buttonW - 6) action = text("bookmark_short_btn");
            Rect button = new Rect(right - buttonW, y, buttonW, h);
            Rect hit = clip(button, clipT, clipB);
            boolean hover = hit.contains(mx, my);
            if (hover && !saved) {
                PlanUiDraw.rounded(g, button.x(), y, buttonW, h, 2, Color.HOVER.value());
                hoveredToolbarTip = PlanTooltips.action(matched ? "rsi.plan.workspace.bill_bookmark_matches" : "rsi.plan.bookmark_all",
                        matched ? "rsi.plan.workspace.bill_bookmark_hint" : "rsi.plan.bookmark_all.tooltip");
            }
            Color ink = saved ? Color.READY : Color.ACCENT;
            int textW = buttonW - 6 - iconW;
            int textX = right - Math.min(font.width(action), textW) - 3;
            (saved ? PlanControlIcon.CHECK : PlanControlIcon.STAR).paint(g, textX - 7, y + h / 2, 9, ink.value());
            chrome.label(g, action, textX, ty, textW, ink);
            if (!saved) chrome.registerHit(hit, matched
                    ? () -> bookmarkMatches.accept(group.items().stream().map(c -> c.stack().copyWithCount(1)).toList())
                    : bookmarkAll, null);
            right -= buttonW + 3;
        }
        Rect header = new Rect(x, y, right - x, h);
        Rect hit = clip(header, clipT, clipB);
        if (hit.contains(mx, my)) {
            PlanUiDraw.rounded(g, x, y, header.width(), h, 2, Color.HOVER.value());
            hoveredToolbarTip = PlanTooltips.of(PlanTooltips.titleText(ChatFormatting.AQUA, title),
                    PlanTooltips.bodyText(hint), PlanTooltips.hint(collapsed ? "rsi.plan.workspace.bill_expand" : "rsi.plan.workspace.bill_collapse"));
        }
        chrome.registerHit(hit, () -> {
            if (!folded.remove(kind)) folded.add(kind);
            if (group.top() < scroller.offset()) scroller.setOffset(group.top());
            invalidateGrid();
        }, null);
        if (lunar) {
            String count = Integer.toString(group.items().size());
            int room = header.width() - font.width(count) - 7;
            int center = y + h / 2;
            (collapsed ? PlanControlIcon.CHEVRON_RIGHT : PlanControlIcon.CHEVRON)
                    .paint(g, x + 5, center, 8, Color.MUTED.value());
            int inset = 12;
            if (room >= 56) {
                PlanControlIcon icon = switch (kind) {
                    case MISSING -> PlanControlIcon.ALERT;
                    case CRAFT -> PlanControlIcon.CRAFT;
                    case STOCK -> PlanControlIcon.STORAGE;
                    case RETURN -> PlanControlIcon.BAG;
                };
                icon.paint(g, x + 16, center, 10, color.value());
                inset = 24;
            }
            String heading = chrome.fit(title, room - inset);
            PlanSurface.strong(g, font, heading, x + inset, ty, color.value());
            g.drawString(font, count, x + inset + font.width(heading) + 4, ty, Color.MUTED.value(), false);
        } else {
            String count = " · " + group.items().size();
            String heading = (collapsed ? "+ " : "− ") + chrome.fit(title, header.width() - font.width(count) - 16) + count;
            chrome.label(g, heading, x + 2, ty, header.width() - 4, color);
        }
    }

    private static Rect clip(Rect r, int top, int bottom) {
        int y = Math.max(top, r.y());
        return new Rect(r.x(), y, r.width(), Math.max(0, Math.min(bottom, r.bottom()) - y));
    }

    private void renderCell(GuiGraphics g, Cell cell, int index, int cx, int cy, int cellW, int cellH,
                            int clipT, int clipB, int mx, int my, PlanExtensionViewState ext) {
        Rect vis = clip(new Rect(cx, cy, cellW, cellH), clipT, clipB);
        if (vis.height() <= 0) return;
        boolean hover = vis.contains(mx, my), selected = cursor == index || selectedNode != null && selectedNode == cell.node();
        boolean lunar = PlanUiConfig.renderingMoonlight();
        int fill = Color.SURFACE.value(), border = Color.BORDER.value();
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        boolean gap = cell.kind() == Kind.MISSING;
        if (gap || cell.blocked() || cell.missingChild()) {
            int tone = (incomplete && gap ? Color.WARNING : Color.ERROR).value();
            if (!classic) fill = PlanUiDraw.blend(fill, tone, gap ? (lunar ? .09f : .13f) : .07f);
            border = PlanUiDraw.blend(border, tone, lunar ? .32f : (gap ? .5f : .29f));
        }
        if (selected) { fill = Color.SELECTED.value(); border = Color.ACCENT.value(); }
        else if (hover) { fill = Color.HOVER.value(); border = Color.ACTIVE_BORDER.value(); }
        PlanSurface.card(g, cx, cy, cellW, cellH, fill, border, selected);
        int iconX = cx + 8;
        int iconY = cy + (cellH - 16) / 2;
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) PlanUiDraw.slot(g, iconX - 1, iconY - 1, 18, 18);
        FluidTokenRenderer.render(g, cell.stack(), iconX, iconY);
        int textX = iconX + 20, right = cx + cellW - 3;
        int top = cy + (cellH <= 34 ? 2 : 4);
        int line1 = PlanUiDraw.textCenterY(font, top, 14), line2 = PlanUiDraw.textCenterY(font, top + 15, 14);
        int badgeRight = right;
        boolean bookmarkable = !cell.isRoot() && !incomplete && !cell.stack().isEmpty();
        if (cell.node() != null) {
            Rect locateBox = new Rect(badgeRight - ACTION_SIZE, top, ACTION_SIZE, ACTION_SIZE);
            boolean active = action(g, locateBox, clipT, clipB, mx, my, () -> {
                if (locateNode != null) locateNode.accept(cell.node());
                else locate.accept(cell.key());
            });
            if (active) hoveredToolbarTip = PlanTooltips.action("rsi.plan.details.locate_short", "rsi.plan.tooltip.locate_step");
            int ink = (active ? Color.ACCENT : Color.MUTED).value();
            if (classic) ink = active ? 0xFFFFFFA0 : 0xFFFFFFFF;
            if (lunar) PlanControlIcon.LOCATE.paint(g, locateBox.x() + 7, top + 7, 10, ink);
            else drawCrosshair(g, locateBox, ink);
            badgeRight -= ACTION_STEP;
        }
        if (bookmarkable) {
            boolean saved = favorites.contains(cell.key());
            Rect starBox = new Rect(badgeRight - ACTION_SIZE, top, ACTION_SIZE, ACTION_SIZE);
            boolean active = action(g, starBox, clipT, clipB, mx, my, () -> addBookmark(cell));
            if (active) hoveredToolbarTip = PlanTooltips.of(PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.tooltip.bookmark_item_title"),
                    saved ? PlanTooltips.body("rsi.plan.workspace.bill_bookmarked") : gap
                    ? PlanTooltips.body("rsi.plan.tooltip.bookmark_item_body", plainQty(cell.stack(), cell.missing()))
                    : PlanTooltips.bodyText(cell.name()));
            int ink = (active || saved ? Color.WARNING : Color.MUTED).value();
            if (classic) ink = saved ? 0xFFFFD641 : active ? 0xFFFFFFA0 : 0xFFFFFFFF;
            (saved ? PlanControlIcon.STAR_FILLED : PlanControlIcon.STAR).paint(g, starBox.x() + 7, top + 7, 10, ink);
            badgeRight -= ACTION_STEP;
        }
        if (cell.isRoot()) badgeRight = drawMicroTag(g, text("tag_final"), Color.READY.value(), textX, line1, badgeRight);
        String tag = cell.blocked() ? text("tag_unbound") : cell.missingChild() ? text("bill_waiting")
                : cell.parallelWorkers() > 1 ? cell.parallelWorkers() + "×"
                : cell.role() == DemandRole.CATALYST ? text("tag_catalyst") : cell.role() == DemandRole.FUEL ? text("tag_fuel") : null;
        int tagCol = cell.blocked() || cell.missingChild() ? Color.ERROR.value() : cell.role() == DemandRole.FUEL
                ? Color.WARNING.value() : cell.parallelWorkers() > 1 ? Color.ACCENT.value() : Color.REFERENCE.value();
        if (tag != null) badgeRight = drawMicroTag(g, tag, tagCol, textX, line1, badgeRight);
        int nameW = badgeRight - textX - 1;
        if (lunar) PlanSurface.strong(g, font, chrome.fit(cell.name(), nameW), textX, line1, Color.TEXT.value());
        else chrome.label(g, cell.name(), textX, line1, nameW, Color.TEXT);

        boolean paired = bookmarkable && cell.node() != null;
        int detailRight = renderQuick(g, cell, textX, right, top + ACTION_STEP, clipT, clipB, mx, my, paired);
        renderLine2(g, cell, textX, line2, detailRight - textX - 1);
        List<MaterialNote> notes = ext.notes(cell.stack());
        for (MaterialNote n : notes) if (!n.note().isBlank()) {
            chrome.label(g, n.note(), textX, cy + cellH - 12, right - textX - 2, Color.REFERENCE);
            break;
        }
        hits.add(new CellHit(vis, cell));
        if (hover) { hoveredCell = cell; hoveredNotes = notes; }
    }

    private boolean action(GuiGraphics g, Rect r, int clipT, int clipB, int mx, int my, Runnable callback) {
        Rect visible = clip(r, clipT, clipB);
        if (visible.height() == 0) return false;
        chrome.registerHit(visible, callback, null);
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            boolean hovered = visible.contains(mx, my);
            PlanSurface.nativeButton(g, r.x(), r.y(), r.width(), r.height(), hovered, true);
            return hovered;
        }
        if (!visible.contains(mx, my)) return false;
        if (PlanUiConfig.renderingMoonlight()) {
            PlanSurface.button(g, r.x(), r.y(), r.width(), r.height(), Color.SELECTED.value(), 0);
        } else PlanUiDraw.rounded(g, r.x(), r.y(), r.width(), r.height(), 2, Color.SELECTED.value());
        return true;
    }

    private static void drawCrosshair(GuiGraphics g, Rect r, int color) {
        int x = r.x() + r.width() / 2, y = r.y() + r.height() / 2;
        g.fill(x - 2, y - 3, x + 3, y - 2, color);
        g.fill(x - 2, y + 3, x + 3, y + 4, color);
        g.fill(x - 3, y - 2, x - 2, y + 3, color);
        g.fill(x + 3, y - 2, x + 4, y + 3, color);
        g.fill(x, y, x + 1, y + 1, color);
        g.fill(x, y - 5, x + 1, y - 2, color);
        g.fill(x, y + 3, x + 1, y + 6, color);
        g.fill(x - 5, y, x - 2, y + 1, color);
        g.fill(x + 3, y, x + 6, y + 1, color);
    }

    private int renderQuick(GuiGraphics g, Cell cell, int left, int right, int y, int clipT, int clipB, int mx, int my, boolean paired) {
        Runnable callback;
        String label, tip;
        PlanControlIcon symbol;
        if (cell.isRoot() && hasEmbers && embers != null) {
            callback = embers;
            symbol = PlanControlIcon.FIRE;
            label = text("embers");
            tip = "rsi.plan.tooltip.tab_embers";
        } else if (cell.isRoot() && hasMachines && machines != null) {
            callback = machines;
            symbol = PlanControlIcon.CHEVRON;
            label = text("machines");
            tip = "rsi.plan.tooltip.machines_pool_desc";
        } else if (cell.kind() == Kind.CRAFT && cell.hasAlt() && chooseRecipe != null) {
            callback = () -> chooseRecipe.accept(cell.node());
            symbol = PlanControlIcon.SWAP;
            label = text("tag_alt");
            tip = "rsi.plan.tooltip.switch_recipe";
        } else if ((cell.kind() == Kind.MISSING || cell.kind() == Kind.STOCK) && chooseMaterial != null && chooseRecipe != null) {
            List<Alternative> options = model.alternatives(cell.key());
            if (options.isEmpty()) return right;
            callback = () -> {
                if (options.size() == 1) choose(options.get(0));
                else { picker = options; firstChoice = choiceCursor = 0; }
            };
            boolean material = options.get(0).material();
            symbol = options.size() > 1 ? PlanControlIcon.LIST : PlanControlIcon.SWAP;
            label = text(options.size() > 1 ? "bill_choices" : material ? "bill_replace" : "tag_alt");
            tip = options.size() > 1 ? "rsi.plan.workspace.bill_choose_parent" :
                    material ? "rsi.plan.tooltip.material_choices" : "rsi.plan.tooltip.switch_recipe";
        } else return right;
        boolean lunar = PlanUiConfig.renderingMoonlight();
        int room = Math.max(0, right - left - 42);
        // Keep the lower action flush with both upper buttons, even for short labels.
        int labelWidth = font.width(label);
        boolean icon = lunar && (paired ? ACTION_PAIR : room) >= labelWidth + 18;
        boolean dropdown = icon && symbol == PlanControlIcon.CHEVRON;
        int width = paired ? ACTION_PAIR : Math.min(room, labelWidth + (icon ? 18 : 9));
        if (width < 15 || width > right - left) return right;
        Rect r = new Rect(right - width, y, width, ACTION_SIZE);
        boolean hover = action(g, r, clipT, clipB, mx, my, callback);
        if (hover) hoveredToolbarTip = PlanTooltips.of(PlanTooltips.titleText(ChatFormatting.AQUA, label), PlanTooltips.body(tip));
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        boolean symbolOnly = paired && labelWidth > width - 7;
        if (classic) {
            if (symbolOnly) symbol.paint(g, r.x() + width / 2, y + 7, 10, 0xFFFFFFFF);
            else {
                String visible = chrome.fit(label, width - 6);
                g.drawString(font, visible, r.x() + (width - font.width(visible)) / 2,
                        PlanUiDraw.textCenterY(font, y, r.height()), 0xFFFFFFFF, true);
            }
            return r.x() - 2;
        }
        int accent = Color.ACCENT.value();
        if (lunar) {
            PlanSurface.button(g, r.x(), r.y(), r.width(), r.height(),
                    PlanUiDraw.blend(Color.SURFACE.value(), accent, hover ? .22f : .10f),
                    PlanUiDraw.blend(Color.BORDER.value(), accent, hover ? .85f : .24f));
            if (icon) symbol.paint(g, dropdown ? r.right() - 7 : r.x() + 7, y + 7, 9, accent);
        } else {
            PlanUiDraw.framed(g, r.x(), r.y(), r.width(), r.height(), 2, PlanUiDraw.withAlpha(accent, hover ? 0x35 : 0x14),
                    PlanUiDraw.withAlpha(accent, hover ? 0xBB : 0x50));
        }
        if (symbolOnly) {
            symbol.paint(g, r.x() + width / 2, y + 7, 10, accent);
            return r.x() - 2;
        }
        int inset = paired && !icon ? (width - labelWidth) / 2 : icon && !dropdown ? 14 : 4;
        chrome.label(g, label, r.x() + inset, PlanUiDraw.textCenterY(font, y, r.height()), width - (icon ? 17 : 7), Color.ACCENT);
        return r.x() - 2;
    }

    private void renderLine2(GuiGraphics g, Cell cell, int x, int y, int w) {
        boolean lunar = PlanUiConfig.renderingMoonlight();
        if (cell.kind() == Kind.MISSING) {
            int mc = (incomplete ? Color.WARNING : Color.ERROR).value();
            String lbl = (incomplete ? text("draft_gap_short") : text("short_missing")) + " ";
            String qty = plainQty(cell.stack(), cell.missing());
            if (incomplete && cell.available() < 0) {
                drawRichLine(g, x, y, w, new RichPart(lbl, mc, false), new RichPart(qty, mc, true));
                return;
            }
            String stock = (lunar ? "  " : " · ") + text("label_stock") + " ";
            String available = cell.available() < 0 ? "—" : plainQty(cell.stack(), cell.available());
            String need = lunar && cell.needed() > 0 ? "  " + text("column_need") + " " : "";
            String needed = need.isEmpty() ? "" : plainQty(cell.stack(), cell.needed());
            boolean showNeed = !need.isEmpty() && font.width(lbl) + font.width(qty) + font.width(need) + font.width(needed)
                    + font.width(stock) + font.width(available) <= w;
            drawRichLine(g, x, y, w, new RichPart(lbl, mc, false), new RichPart(qty, mc, true),
                    showNeed ? new RichPart(need, Color.MUTED.value(), false) : null,
                    showNeed ? new RichPart(needed, Color.TEXT.value(), true) : null,
                    new RichPart(stock, Color.MUTED.value(), false),
                    new RichPart(available, (cell.available() < 0 ? Color.MUTED : Color.TEXT).value(), cell.available() >= 0));
        } else if (cell.kind() == Kind.CRAFT) {
            int blue = Color.ACCENT.value();
            drawRichLine(g, x, y, w, new RichPart(text("bill_made") + " ", blue, false),
                    new RichPart(plainQty(cell.stack(), cell.production()), blue, true),
                    cell.machineLabel().isEmpty() ? null : new RichPart((lunar ? "  " : " · ") + cell.machineLabel(), Color.MUTED.value(), false));
        } else if (cell.kind() == Kind.RETURN) {
            drawRichLine(g, x, y, w, new RichPart(text("bill_surplus") + " ", Color.REFERENCE.value(), false),
                    new RichPart(plainQty(cell.stack(), cell.production()), Color.REFERENCE.value(), true));
        } else if (cell.pendingRoot()) {
            drawRichLine(g, x, y, w, new RichPart(text("pending_root") + " ", Color.MUTED.value(), false),
                    new RichPart(plainQty(cell.stack(), cell.needed()), Color.TEXT.value(), true));
        } else {
            drawRichLine(g, x, y, w, new RichPart(text("label_consume") + " ", (lunar ? Color.READY : Color.MUTED).value(), false),
                    new RichPart(plainQty(cell.stack(), cell.needed()), (lunar ? Color.READY : Color.TEXT).value(), true),
                    new RichPart((lunar ? "  " : " · ") + text("label_stock") + " ", Color.MUTED.value(), false),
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
            if (cell.needed() > 0) lines.add(PlanTooltips.bodyText(text("label_need") + " " + plainQty(cell.stack(), cell.needed())));
            if (cell.hasUpstreamAlt()) lines.add(Component.translatable("rsi.plan.workspace.tt_upstream_alt").withStyle(ChatFormatting.GOLD));
            if (!incomplete) lines.add(Component.translatable("rsi.plan.workspace.tt_bookmark").withStyle(ChatFormatting.GRAY));
        } else if (cell.kind() == Kind.CRAFT) {
            String prod = plainQty(cell.stack(), cell.production());
            lines.add((cell.machineLabel().isEmpty() ? Component.translatable("rsi.plan.workspace.tt_craft_step_plain", prod)
                    : Component.translatable("rsi.plan.workspace.tt_craft_step", prod, cell.machineLabel())).withStyle(ChatFormatting.AQUA));
            if (cell.blocked()) lines.add(Component.translatable("rsi.plan.details.blocked").withStyle(ChatFormatting.RED));
            if (cell.hasAlt()) lines.add(Component.translatable("rsi.plan.workspace.tt_has_alt").withStyle(ChatFormatting.GOLD));
        } else if (cell.kind() == Kind.RETURN) {
            lines.add(Component.translatable("rsi.plan.details.leftover", plainQty(cell.stack(), cell.production())).withStyle(ChatFormatting.AQUA));
            lines.add(PlanTooltips.body("rsi.plan.tooltip.leftover_return"));
        } else if (cell.pendingRoot()) {
            lines.add(Component.translatable("rsi.plan.workspace.tt_pending_root", plainQty(cell.stack(), cell.needed())).withStyle(ChatFormatting.GRAY));
        } else {
            lines.add(Component.translatable("rsi.plan.workspace.tt_stock_use", plainQty(cell.stack(), cell.needed()), avail).withStyle(ChatFormatting.GREEN));
        }
        if (cell.role() == DemandRole.CATALYST || cell.role() == DemandRole.FUEL) {
            lines.add(PlanTooltips.bodyText(text(cell.role() == DemandRole.CATALYST ? "tag_catalyst" : "tag_fuel")));
        }
        for (MaterialNote note : notes) {
            if (!note.note().isBlank()) lines.add(Component.literal(note.note()).withStyle(ChatFormatting.LIGHT_PURPLE));
            note.tooltipLines().forEach(l -> lines.add(Component.literal(l).withStyle(ChatFormatting.GRAY)));
        }
        g.renderComponentTooltip(font, lines, mx, my);
    }


    private void addBookmark(Cell cell) {
        if (!incomplete && !cell.isRoot() && !cell.stack().isEmpty()) {
            bookmark.accept(cell.stack().copyWithCount(1), cell.kind() == Kind.MISSING ? cell.missing() : 1L);
        }
    }

    private void inspect(Cell cell) {
        if (inspectNode != null && cell.node() != null) inspectNode.accept(cell.node());
        else if (cell.kind() == Kind.RETURN && cell.node() == null) PlanRecipeLookup.open(cell.stack(), true);
        else locate.accept(cell.key());
    }

    public ItemStack hoveredStack() {
        if (picker.isEmpty() && grid != null && cursor >= 0 && cursor < grid.count) return grid.cell(cursor).stack();
        return hoveredCell == null ? ItemStack.EMPTY : hoveredCell.stack();
    }

    public boolean click(double x, double y, int button) {
        if (!bounds.contains(x, y)) return false;
        cursor = -1;
        if (button == 0 && scroller.beginDrag(new UiRect(rail.x(), rail.y(), rail.width(), rail.height()),
                railThumbHeight, x, y)) return true;
        if (chrome.click(x, y, button)) return true;
        for (CellHit hit : hits) {
            if (!hit.bounds().contains(x, y)) continue;
            Cell c = hit.cell();
            if (c.kind() == Kind.MISSING && (button == 1 || button == 2)) addBookmark(c);
            else if (button == 0) inspect(c);
            return true;
        }
        return true;
    }

    private int thumbTop() {
        return rail.y() + (int) Math.round((rail.height() - THUMB_HEIGHT) * (double) scroller.offset()
                / Math.max(1, scroller.maxOffset()));
    }

    boolean dragScrollbar(double mx, double my, int button) {
        if (button != 0 || !scroller.drag(my)) return false;
        cursor = -1;
        return true;
    }

    void releaseScrollbar() {
        scroller.endDrag();
    }

    public void scroll(double delta) {
        if (!picker.isEmpty()) {
            if (choiceRows <= 0) return;
            firstChoice = Math.max(0, Math.min(picker.size() - choiceRows, firstChoice - (int) Math.signum(delta)));
            choiceCursor = Math.max(firstChoice, Math.min(choiceCursor, firstChoice + choiceRows - 1));
        } else if (grid != null && scroller.wheel(delta, grid.stride())) {
            cursor = -1;
        }
    }

    public boolean keyPressed(int key) {
        return keyPressed(key, false);
    }

    public boolean keyPressed(int key, boolean searchFocused) {
        boolean enter = key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER;
        if (!picker.isEmpty()) {
            if (key == GLFW.GLFW_KEY_ESCAPE) picker = List.of();
            else if (enter) choose(picker.get(choiceCursor));
            else if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
                choiceCursor = Math.max(0, Math.min(picker.size() - 1, choiceCursor + (key == GLFW.GLFW_KEY_UP ? -1 : 1)));
                firstChoice = Math.max(choiceCursor - choiceRows + 1, Math.min(choiceCursor, firstChoice));
            } else return false;
            return true;
        }
        // 仅保留筛选条件时，回车仍应交给订单确认处理。
        boolean searchResult = searchFocused && !query.isEmpty();
        if (grid == null || grid.count == 0) return enter && searchResult;
        if (enter) {
            if (cursor < 0 && !searchResult) return false;
            inspect(grid.cell(Math.max(0, cursor)));
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE && cursor >= 0) {
            cursor = -1;
            return true;
        }
        switch (key) {
            case GLFW.GLFW_KEY_UP -> cursor = grid.vertical(cursor, -1);
            case GLFW.GLFW_KEY_DOWN -> cursor = grid.vertical(cursor, 1);
            case GLFW.GLFW_KEY_LEFT -> cursor = Math.max(cursor - 1, 0);
            case GLFW.GLFW_KEY_RIGHT -> cursor = Math.min(cursor + 1, grid.count - 1);
            case GLFW.GLFW_KEY_HOME -> cursor = 0;
            case GLFW.GLFW_KEY_END -> cursor = grid.count - 1;
            default -> { return false; }
        }
        scroller.ensureVisible(grid.cellY(cursor) - 1, grid.cellHeight + 2, grid.body.height());
        return true;
    }

    private void choose(Alternative option) {
        picker = List.of();
        if (option.material()) chooseMaterial.accept(option.node());
        else chooseRecipe.accept(option.node());
    }

    /** 同一物品可能对应多个锁定键，在清单内选择要修改的使用方。 */
    private void renderPicker(GuiGraphics g, int mx, int my) {
        int x = bounds.x(), y = bounds.y(), w = bounds.width(), h = bounds.height();
        boolean lunar = PlanUiConfig.renderingMoonlight();
        if (lunar) g.fill(x, y, x + w, y + h, Color.BACKGROUND.value());
        else PlanUiDraw.well(g, x, y, w, h);
        Rect back = new Rect(x + 3, y + 3, Math.min(47, w / 3), 16);
        chrome.button(g, back, text("bill_back"), false, true, mx, my, () -> picker = List.of());
        chrome.label(g, text("bill_choose"), back.right() + 6, y + 7, bounds.right() - back.right() - 9, Color.TEXT);
        choiceRows = Math.max(1, (h - 24) / 24);
        firstChoice = Math.max(0, Math.min(picker.size() - choiceRows, firstChoice));
        for (int row = 0; row < choiceRows && row + firstChoice < picker.size(); row++) {
            int index = firstChoice + row;
            Alternative alt = picker.get(index);
            PlanTreeNode node = alt.parent() == null ? alt.node() : alt.parent();
            int top = y + 22 + row * 24;
            Rect r = new Rect(x + 4, top, w - 12, Math.min(21, bounds.bottom() - top - 2));
            if (r.height() < 16) break;
            boolean hovered = r.contains(mx, my);
            int fill = (hovered ? Color.HOVER : Color.SURFACE).value();
            int stroke = (hovered || index == choiceCursor ? Color.ACTIVE_BORDER : Color.BORDER).value();
            if (lunar) PlanSurface.button(g, r.x(), top, r.width(), r.height(), fill, stroke);
            else PlanUiDraw.card(g, r.x(), top, r.width(), r.height(), fill, stroke, 0);
            FluidTokenRenderer.render(g, node.displayStack, r.x() + 4, top + 2);
            String label = text(alt.material() ? "bill_replace" : "tag_alt");
            int labelW = Math.min(font.width(label), r.width() / 3);
            int ty = PlanUiDraw.textCenterY(font, top, r.height());
            chrome.label(g, node.displayStack.getHoverName().getString(), r.x() + 24, ty, r.width() - labelW - 37, Color.TEXT);
            chrome.label(g, label, r.right() - labelW - 5, ty, labelW, Color.ACCENT);
            chrome.registerHit(r, () -> choose(alt), null);
            if (hovered) hoveredToolbarTip = PlanTooltips.of(PlanTooltips.titleText(ChatFormatting.AQUA, node.displayStack.getHoverName().getString()),
                    PlanTooltips.body(alt.material() ? "rsi.plan.tooltip.material_choices" : "rsi.plan.tooltip.switch_recipe"));
        }
        if (choiceRows < picker.size()) {
            int track = Math.max(1, h - 28), thumb = Math.max(6, track * choiceRows / picker.size());
            int top = y + 22 + (track - thumb) * firstChoice / (picker.size() - choiceRows);
            g.fill(bounds.right() - 5, top, bounds.right() - 3, top + thumb, Color.ACCENT.value());
        }
    }

    private void drawRichLine(GuiGraphics g, int x, int y, int maxW, RichPart... parts) {
        int curX = x, limit = x + maxW;
        boolean lunar = PlanUiConfig.renderingMoonlight();
        for (RichPart p : parts) {
            if (p == null || p.text() == null || p.text().isEmpty()) continue;
            int rem = limit - curX;
            if (rem <= 4) break;
            Component full = !lunar && p.bold() ? Component.literal(p.text()).withStyle(ChatFormatting.BOLD) : null;
            int w = full == null ? font.width(p.text()) : font.width(full);
            if (w <= rem) {
                if (full != null) g.drawString(font, full, curX, y, p.color(), false);
                else if (p.bold()) PlanSurface.strong(g, font, p.text(), curX, y, p.color());
                else g.drawString(font, p.text(), curX, y, p.color(), false);
                curX += w;
            } else {
                // 加粗字形可能比截断时测量的普通字形更宽。
                if (rem >= font.width("…")) g.drawString(font, chrome.fit(p.text(), rem), curX, y, p.color(), false);
                break;
            }
        }
    }

    private int drawMicroTag(GuiGraphics g, String label, int color, int minLeft, int lineY, int rightEdge) {
        // 目标和等待是两个独立状态，字号均小于标题。
        float scale = PlanUiConfig.renderingMoonlight() ? .75f : 1f;
        int tagW = (int) Math.ceil(font.width(label) * scale) + (scale < 1 ? 5 : 6);
        if (rightEdge - tagW - minLeft < 28) return rightEdge;
        int tagX = rightEdge - tagW;
        if (scale < 1) {
            int fill = PlanUiDraw.blend(Color.SURFACE.value(), color, .14f);
            PlanSurface.button(g, tagX, lineY - 1, tagW, 10, fill, 0);
            g.pose().pushPose();
            g.pose().translate(tagX + 2.5f, lineY + 1, 0);
            g.pose().scale(scale, scale, 1);
            PlanSurface.strong(g, font, label, 0, 0, color);
            g.pose().popPose();
        } else {
            if (CraftingUiTheme.current() != CraftingUiTheme.CLASSIC)
                g.fill(tagX, lineY - 1, rightEdge, lineY + 9, PlanUiDraw.withAlpha(color, 0x26));
            g.drawString(font, label, tagX + 3, lineY, color, false);
        }
        return tagX - 3;
    }

    private String resolveWorkstationLabel(PlanTreeNode sn) {
        if (sn.step == null) return "";
        if (sn.step.modType() != null) {
            String bound = PlanMachineLabels.findBoundMachineLabel(sn.step.modType().id(), sn.step.recipeId());
            if (bound != null && !bound.isBlank()) return bound;
        }
        if (recipePreview != null) {
            var st = recipePreview.workstationName(sn.step.recipeId());
            if (st.isPresent() && !st.get().getString().isBlank()) return st.get().getString();
        }
        return sn.step.modType() != null ? PlanMachineLabels.formatMachineLabel(sn.step) : text("recursive_crafting");
    }

    private static String plainQty(ItemStack stack, long amount) {
        String n = PlanMachineLabels.formatCompact(amount);
        return FluidTokenItem.isToken(stack) ? n + " mB" : n;
    }

    private static String text(String key) { return Component.translatable("rsi.plan.workspace." + key).getString(); }
}

package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.plan.client.RecipeCandidatePickerModel.Bounds;
import com.huanghuang.rsintegration.crafting.plan.client.RecipeCandidatePickerModel.Candidate;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.tree.PlanMachineLabels;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.crafting.ui.CraftingPlanPreferences;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Right-side recipe candidate & diagnostics panel backed by UiKit (UiRect / UiScroll / UiDraw). */
@OnlyIn(Dist.CLIENT)
public final class RecipeCandidatePanel {
    private enum Tab { NODE, DIAGNOSTICS }

    private static final int CARD_COLLAPSED_HEIGHT = 30;
    private static final int CARD_HEADER_HEIGHT = 30;
    private static final int CARD_FOOTER_HEIGHT = 21;
    private static final int CARD_GAP = 4;
    private static final int INPUT_HEIGHT = 19;
    private static final int DEFAULT_PREVIEW_HEIGHT = 40;
    static final int MAX_PREVIEW_WIDTH = 116;
    static final int MAX_PREVIEW_HEIGHT = 112;

    private final Font font;
    private final RecipePreviewRenderer preview;
    private final BiConsumer<PlanTreeNode, ResourceLocation> onSelect;
    private final BiConsumer<PlanTreeNode, ResourceLocation> onCancelStockOnly;
    private final Consumer<PlanTreeNode> onForgetPreference;
    private final Consumer<PlanTreeNode> onExclusionChanged;
    private final Path preferencesPath;
    private final Runnable onBookmarkAll;
    private final BooleanSupplier canBookmarkAll;
    private final Map<ResourceLocation, RecipePreviewRenderer.PreviewBounds> previewSizeCache = new LinkedHashMap<>();
    private final Map<ResourceLocation, Long> previewRetryAt = new LinkedHashMap<>();
    private final Map<ResourceLocation, Optional<RecipeCandidateBatch>> comparisons = new LinkedHashMap<>();
    private final EditBox search;
    private final UiScroll cardScroller = new UiScroll();
    private final UiScroll diagScroller = new UiScroll();
    private final List<CardHit> cardHits = new ArrayList<>();
    private final Map<String, List<ResourceLocation>> stableOrderByKey = new LinkedHashMap<>();

    private PlanTreeNode node;
    private PlanTreeNode selectedNode;
    private long demand;
    private RecipeCandidatePickerModel model;
    private Bounds bounds;
    private RecipeCandidateLayout toolbar;
    private boolean batchView, revealAfterLayout;
    private boolean embedded;
    private Set<String> boundMachines = Set.of();
    private int rowsTop, cardViewportTop, cardViewportBottom, preferredWidth;
    private int lastMouseX = Integer.MIN_VALUE, lastMouseY = Integer.MIN_VALUE;
    private boolean keyboardNavigation, noRecipeSelected, suppressSearchResponder;
    private String preferenceKey, defaultRecipeId;
    @Nullable private String lastOrderKey;
    @Nullable private ResourceLocation pendingRecipeId;
    private Set<String> excludedRecipes = Set.of();
    private UiRect noRecipeRect = UiRect.EMPTY, forgetRect = UiRect.EMPTY, bookmarkAllRect = UiRect.EMPTY;
    private UiRect nodeTabRect = UiRect.EMPTY, diagTabRect = UiRect.EMPTY;
    private Tab activeTab = Tab.NODE;
    private List<MissingMaterialBookmarkList.TextEntry> planMissing = List.of();
    private List<Component> planWarnings = List.of();
    private ItemStack hoveredCardItem = ItemStack.EMPTY;
    private Candidate hoveredCardCandidate;
    private RecipeCandidateBatch.Input hoveredInput;

    private record CardHit(int index, ResourceLocation recipeId, UiRect area) {}

    private static UiRect exclusionButton(UiRect area) {
        int width = area.w() < 120 ? 38 : 44;
        return new UiRect(area.right() - width - 4, area.bottom() - 18, width, 15);
    }
    private record DiagnosticLine(String text, int color, int indent) {}

    public RecipeCandidatePanel(Font font, RecipePreviewRenderer preview,
                                BiConsumer<PlanTreeNode, ResourceLocation> onSelect,
                                BiConsumer<PlanTreeNode, ResourceLocation> onCancelStockOnly,
                                Consumer<PlanTreeNode> onForgetPreference,
                                Consumer<PlanTreeNode> onExclusionChanged,
                                Path preferencesPath, Runnable onBookmarkAll,
                                BooleanSupplier canBookmarkAll) {
        this.font = font; this.preview = preview;
        this.onSelect = onSelect; this.onCancelStockOnly = onCancelStockOnly;
        this.onForgetPreference = onForgetPreference; this.onExclusionChanged = onExclusionChanged;
        this.preferencesPath = preferencesPath; this.onBookmarkAll = onBookmarkAll;
        this.canBookmarkAll = canBookmarkAll;
        search = new PlanFlatEditBox(font, 0, 0, 100, 16, Component.translatable("rsi.plan.recipe_picker.search"));
        search.setHint(Component.translatable("rsi.plan.recipe_picker.search"));
        search.setMaxLength(100);
        search.setBordered(false);
        search.setResponder(query -> {
            if (suppressSearchResponder) return;
            if (model != null) model.search(query);
            cardScroller.reset();
            cardHits.clear();
            revealAfterLayout = true;
            keyboardNavigation = true;
        });
        close();
    }

    public EditBox searchBox() { return search; }
    void focusSearch() {
        search.setFocused(true);
        search.setCursorPosition(search.getValue().length());
        search.setHighlightPos(0);
        keyboardNavigation = true;
        revealAfterLayout = true;
    }

    // 纯库存节点的打开参数可能含有历史步骤。
    // 比较用量和当前状态必须读取最新合成树。
    void setComparisonContext(PlanTreeNode root, PlanTreeNode selected) {
        selectedNode = selected;
        demand = RecipeCandidateBatch.demand(root, selected);
        comparisons.clear();
        cardHits.clear();
    }
    public boolean isOpen() { return node != null; }
    public boolean contains(double x, double y) { return isOpen() && bounds != null && bounds.contains(x, y); }
    public int contentRight(int fallback) { return isOpen() && bounds != null ? bounds.contentRight() : fallback; }
    public void tick() { if (isOpen()) search.tick(); }

    public void setPlanDiagnostics(List<MissingMaterialBookmarkList.TextEntry> missing, List<Component> warnings) {
        planMissing = missing == null ? List.of() : List.copyOf(missing);
        planWarnings = warnings == null ? List.of() : List.copyOf(warnings);
        diagScroller.reset(); diagScroller.setMaxOffset(0);
    }

    public void showDiagnostics() { if (isOpen()) { activeTab = Tab.DIAGNOSTICS; search.setFocused(false); } }
    public void open(PlanTreeNode node, Set<String> machines) { open(node, machines, true); }
    public void bind(PlanTreeNode node, Set<String> machines) { open(node, machines, false); embedded = true; }

    private void open(PlanTreeNode node, Set<String> machines, boolean loadPreviews) {
        if (node == null) return;
        if (loadPreviews && RecipeCandidateRules.isPatternLeaf(node)) {
            close();
            return;
        }
        this.node = node;
        this.selectedNode = node;
        this.demand = node.amount;
        comparisons.clear();
        this.boundMachines = Set.copyOf(machines);
        ResourceLocation pref = PlanningPreferences.preferenceKey(node.key.stack(1));
        this.preferenceKey = pref == null ? null : pref.toString();
        var prefs = CraftingPlanPreferences.load(preferencesPath);
        RecipeChoice defChoice = preferenceKey == null ? null : prefs.recipeChoices().get(preferenceKey);
        this.defaultRecipeId = defChoice == null ? null : defChoice.serialize();
        this.noRecipeSelected = defChoice == RecipeChoice.NoRecipe.INSTANCE;
        this.excludedRecipes = new LinkedHashSet<>(prefs.excludedRecipes());
        String orderKey = preferenceKey != null ? preferenceKey : node.key.toString();
        boolean sameKey = orderKey.equals(lastOrderKey);
        boolean restoreFocus = loadPreviews && sameKey && search.isFocused();
        if (!sameKey) batchView = false;
        revealAfterLayout = !sameKey;
        int preservedScroll = sameKey ? cardScroller.offset() : 0;

        Map<ResourceLocation, String> options = applyStableOrder(orderKey, RecipeCandidateRules.optionsFor(node));
        List<Candidate> candidates = new ArrayList<>(options.size());
        int widest = 0;
        for (var opt : options.entrySet()) {
            ResourceLocation id = opt.getKey();
            String mod = opt.getValue();
            if (!loadPreviews) {
                candidates.add(new Candidate(id, mod, id.toString(), "", id.toString(), 1));
                continue;
            }
            var details = preview.candidateDetails(id, node.displayStack);
            var station = preview.workstationName(id);
            Component title = (station != null && station.isPresent()) ? station.get() : preview.categoryTitle(id).orElse(null);
            String boundLabel = PlanMachineLabels.findBoundMachineLabel(mod, id);
            String machine = boundLabel != null ? boundLabel
                    : title != null ? title.getString() : PlanMachineLabels.formatModTypeLabel(mod);
            candidates.add(new Candidate(id, mod, details.name(), machine, details.searchText(), details.outputCount()));
            widest = Math.max(widest, Math.min(MAX_PREVIEW_WIDTH, preview.previewWidthHint(id)));
        }
        if (!RecipeCandidateRules.canChooseStockOnly(node, candidates.size())) {
            noRecipeSelected = false;
            if (RecipeChoice.NoRecipe.INSTANCE.serialize().equals(defaultRecipeId)) defaultRecipeId = null;
        }
        if (loadPreviews && node.step != null) {
            widest = Math.max(widest, constrainPreviewBounds(preview.previewBounds(node.step.recipeId())).width());
        }
        preferredWidth = widest <= 0 ? 0 : widest + 34;
        model = new RecipeCandidatePickerModel(candidates, node.step == null ? null : node.step.recipeId());
        pendingRecipeId = null;
        String preservedQuery = sameKey ? search.getValue() : "";
        if (!sameKey) setSearchValueSilently("");
        else if (!preservedQuery.isEmpty()) model.search(preservedQuery);
        search.visible = search.active = true;
        search.setFocused(restoreFocus);
        keyboardNavigation = restoreFocus;
        cardScroller.setMaxOffset(Math.max(preservedScroll, 0));
        cardScroller.setOffset(preservedScroll);
        diagScroller.reset(); diagScroller.setMaxOffset(0);
        planMissing = List.of(); planWarnings = List.of();
        cardHits.clear(); previewSizeCache.clear(); previewRetryAt.clear();
        activeTab = Tab.NODE; lastOrderKey = orderKey;
        noRecipeRect = UiRect.EMPTY; forgetRect = UiRect.EMPTY; bookmarkAllRect = UiRect.EMPTY;
    }

    private void setSearchValueSilently(String value) {
        suppressSearchResponder = true;
        try { search.setValue(value); } finally { suppressSearchResponder = false; }
    }

    private Map<ResourceLocation, String> applyStableOrder(String key, Map<ResourceLocation, String> raw) {
        if (raw.size() <= 1) return raw;
        List<ResourceLocation> remembered = stableOrderByKey.get(key);
        if (remembered == null) { stableOrderByKey.put(key, List.copyOf(raw.keySet())); return raw; }
        Map<ResourceLocation, String> ordered = new LinkedHashMap<>();
        for (ResourceLocation id : remembered) if (raw.containsKey(id)) ordered.put(id, raw.get(id));
        List<ResourceLocation> updated = null;
        for (var e : raw.entrySet()) {
            if (ordered.putIfAbsent(e.getKey(), e.getValue()) == null) {
                if (updated == null) updated = new ArrayList<>(remembered);
                updated.add(e.getKey());
            }
        }
        if (updated != null) stableOrderByKey.put(key, List.copyOf(updated));
        return ordered;
    }

    public void close() {
        node = selectedNode = null; model = null; bounds = null; pendingRecipeId = null;
        comparisons.clear(); toolbar = null;
        search.visible = search.active = false; search.setFocused(false);
        preferenceKey = null; defaultRecipeId = null; noRecipeSelected = false; excludedRecipes = Set.of();
        cardScroller.reset(); cardScroller.setMaxOffset(0);
        diagScroller.reset(); diagScroller.setMaxOffset(0);
        preferredWidth = 0; planMissing = List.of(); planWarnings = List.of();
        cardHits.clear(); previewSizeCache.clear(); previewRetryAt.clear(); activeTab = Tab.NODE;
        noRecipeRect = UiRect.EMPTY; forgetRect = UiRect.EMPTY; bookmarkAllRect = UiRect.EMPTY;
    }

    public void layout(int screenW, int screenH, int contentTop, int contentBottom) {
        if (!isOpen()) return;
        embedded = false;
        Bounds next = RecipeCandidatePickerModel.layout(screenW, screenH, contentTop, contentBottom, preferredWidth);
        if (!next.equals(bounds)) { releaseScrollbar(); cardHits.clear(); }
        bounds = next;
        layoutContents();
    }

    public void layoutEmbedded(int x, int y, int width, int height) {
        if (!isOpen()) return;
        embedded = true;
        Bounds next = new Bounds(x, y, Math.max(1, width), Math.max(1, height), 30, 1);
        if (!next.equals(bounds)) {
            releaseScrollbar();
            cardHits.clear();
            revealAfterLayout = true;
        }
        bounds = next;
        toolbar = RecipeCandidateLayout.embedded(bounds,
                RecipeCandidateRules.canChooseStockOnly(node, model.total()), model.total());
        noRecipeRect = toolbar.stock(); forgetRect = UiRect.EMPTY;
        rowsTop = cardViewportTop = toolbar.cardsTop();
        cardViewportBottom = y + bounds.height() - 2;
        UiRect box = toolbar.search();
        int inset = PlanUiConfig.renderingMoonlight() && box.w() >= 100 ? 15 : 4;
        search.setPosition(box.x() + inset, PlanUiDraw.textCenterY(font, box.y(), box.h()));
        search.setWidth(Math.max(1, box.w() - inset - 4 - (search.getValue().isEmpty() ? 0 : toolbar.clearButton().w())
                - searchCountWidth()));
    }

    private String searchCount() { return model.filtered().size() + "/" + model.total(); }

    private int searchCountWidth() {
        int width = font.width(searchCount()) + 4;
        return toolbar.search().w() >= width + 64 ? width : 0;
    }

    private void layoutContents() {
        int x = bounds.x(), y = bounds.y(), w = bounds.width();
        noRecipeRect = new UiRect(x + 5, y + RecipeCandidatePickerModel.HEADER_HEIGHT, w - 14, 24);
        rowsTop = cardViewportTop = noRecipeRect.bottom() + 5;
        cardViewportBottom = y + bounds.height() - RecipeCandidatePickerModel.FOOTER_HEIGHT;
        search.setPosition(x + 10, y + 26);
        search.setWidth(Math.max(1, w - 20));
        int fw = font.width(Component.translatable("rsi.plan.recipe_picker.forget").getString()) + 12;
        forgetRect = new UiRect(x + 8, y + bounds.height() - RecipeCandidatePickerModel.FOOTER_HEIGHT + 2, fw, 14);
        int tabW = Math.max(28, Math.min(64, (x + w - 24 - (x + 6) - 2) / 2));
        nodeTabRect = new UiRect(x + 6, y + 2, tabW, 17);
        diagTabRect = new UiRect(nodeTabRect.right() + 2, y + 2, tabW, 17);
    }

    // ── Package-private state accessors (used by tests & screen) ─

    List<Candidate> visibleCandidates() { return model == null ? List.of() : model.filtered(); }
    int totalCandidates() { return model == null ? 0 : model.total(); }
    void clearSearch() {
        setSearchValueSilently("");
        if (model != null) model.search("");
        cardScroller.reset(); cardHits.clear();
        revealAfterLayout = true;
    }
    boolean stockOnlySelected() { return noRecipeSelected; }
    boolean canForgetPreference() { return !RecipeCandidateRules.isPatternLeaf(node) && (defaultRecipeId != null || noRecipeSelected); }
    void forgetCurrentPreference() { if (canForgetPreference()) forgetPreference(); }
    boolean scrolledToTop() { return cardScroller.offset() == 0; }
    int cardScroll() { return cardScroller.offset(); }
    void resumeCrafting() { if (noRecipeSelected) selectNoRecipe(); }

    @Nullable ResourceLocation displayedActiveRecipeId() {
        if (RecipeCandidateRules.isPatternLeaf(selectedNode)) return null;
        if (pendingRecipeId != null) return pendingRecipeId;
        if (noRecipeSelected || node == null) return null;
        if (selectedNode.step != null) return selectedNode.step.recipeId();
        return defaultRecipeId == null ? null : ResourceLocation.tryParse(defaultRecipeId);
    }

    CraftingPlanPreferences.Snapshot draftPreferences() {
        var stored = CraftingPlanPreferences.load(preferencesPath);
        Map<String, RecipeChoice> choices = new LinkedHashMap<>(stored.recipeChoices());
        if (preferenceKey != null) {
            RecipeChoice c = RecipeChoice.parse(defaultRecipeId);
            if (c == null) choices.remove(preferenceKey); else choices.put(preferenceKey, c);
        }
        return new CraftingPlanPreferences.Snapshot(stored.outputDestination(), choices,
                stored.ingredientChoices(), excludedRecipes, stored.materialSources());
    }

    public ItemStack renderCurrentRecipe(GuiGraphics g, PlanTreeNode owner, int x, int y, int w, int h, int mx, int my) {
        return owner.step == null ? ItemStack.EMPTY
                : preview.renderRecipeInArea(g, font, owner.step.recipeId(), x, y, w, h, mx, my, owner.displayStack);
    }

    // ── Rendering ───────────────────────────────────────────────

    public void render(GuiGraphics g, int mouseX, int mouseY) {
        if (!isOpen() || bounds == null) return;
        if (mouseX != lastMouseX || mouseY != lastMouseY) keyboardNavigation = false;
        lastMouseX = mouseX; lastMouseY = mouseY;
        int x = bounds.x(), y = bounds.y(), w = bounds.width(), h = bounds.height();
        hoveredCardItem = ItemStack.EMPTY; hoveredCardCandidate = null; hoveredInput = null;
        g.flush();
        g.pose().pushPose();
        if (!embedded) g.pose().translate(0, 0, 500);
        try {
            if (embedded) {
                g.enableScissor(x, y, x + w, y + h);
                try {
                    renderTools(g, mouseX, mouseY);
                    renderCandidateCards(g, mouseX, mouseY);
                    g.flush();
                } finally { g.disableScissor(); }
                return;
            }
            boolean lunar = PlanUiConfig.renderingMoonlight();
            if (lunar) {
                PlanSurface.card(g, x, y, w, h, Color.PANEL.value(), Color.NODE_BORDER.value(), false);
            } else {
                g.fill(x + 3, y + 3, x + w + 3, y + h + 3, Color.SHADOW.value());
                g.fill(x, y, x + w, y + h, Color.ACCENT.value());
                g.fill(x + 1, y + 1, x + w - 1, y + h - 1, Color.BORDER.value());
                g.fill(x + 2, y + 2, x + w - 2, y + h - 2, Color.PANEL.value());
                g.fill(x + 2, y + 2, x + w - 2, y + 20, Color.SURFACE.value());
            }
            g.flush();
            String nodeLabel = Component.translatable("rsi.plan.recipe_picker.tab.node").getString();
            String diagLabel = Component.translatable("rsi.plan.recipe_picker.tab.diagnostics").getString();
            renderTab(g, nodeLabel, nodeTabRect, activeTab == Tab.NODE, mouseX, mouseY);
            renderTab(g, diagLabel, diagTabRect, activeTab == Tab.DIAGNOSTICS, mouseX, mouseY);
            if (lunar) PlanControlIcon.CLOSE.paint(g, x + w - 13, y + 10, 10, Color.MUTED.value());
            else g.drawString(font, "×", x + w - 17, y + 6, Color.MUTED.value(), false);
            search.visible = activeTab == Tab.NODE;
            if (lunar) PlanSurface.button(g, x + 6, y + 23, w - 12, 16, Color.BACKGROUND.value(),
                    (search.isFocused() ? Color.ACCENT : Color.BORDER).value());
            else UiDraw.box(g, new UiRect(x + 6, y + 23, w - 12, 16), Color.SURFACE.value(), Color.BORDER.value());
            if (activeTab == Tab.NODE) search.render(g, mouseX, mouseY, 0);
            else g.drawString(font, UiDraw.ellipsize(font, diagLabel, w - 20), x + 10, y + 27, Color.MUTED.value(), false);
            g.flush();
            if (activeTab == Tab.NODE) { renderNoRecipeRow(g, mouseX, mouseY); renderCandidateCards(g, mouseX, mouseY); }
            else renderDiagnosticsTab(g);

            if (RecipeCandidateRules.showsForget(activeTab == Tab.DIAGNOSTICS)) renderForgetButton(g, mouseX, mouseY);
            else if (RecipeCandidateRules.showsBookmarkAll(activeTab == Tab.DIAGNOSTICS)) renderBookmarkAllButton(g, mouseX, mouseY);
            if (activeTab == Tab.NODE) {
                int hintX = forgetRect.right() + 6;
                g.drawString(font, UiDraw.ellipsize(font, Component.translatable("rsi.plan.recipe_picker.hint").getString(),
                        x + w - 8 - hintX), hintX, y + h - 11, Color.MUTED.value(), false);
            }
            g.flush();
            renderHoveredTooltip(g, mouseX, mouseY);
        } finally {
            g.flush();
            g.pose().popPose();
        }
    }

    public void renderEmbeddedTooltip(GuiGraphics g, int mouseX, int mouseY) {
        if (embedded && isOpen()) renderHoveredTooltip(g, mouseX, mouseY);
    }

    private static String label(String suffix, Object... args) {
        return Component.translatable("rsi.plan.recipe_picker." + suffix, args).getString();
    }

    private void renderTools(GuiGraphics g, int mx, int my) {
        UiRect box = toolbar.search();
        boolean lunar = PlanUiConfig.renderingMoonlight();
        int stroke = (search.isFocused() ? Color.ACCENT : Color.BORDER).value();
        if (lunar) {
            PlanSurface.button(g, box.x(), box.y(), box.w(), box.h(), Color.BACKGROUND.value(), stroke);
            if (search.getX() - box.x() >= 15)
                PlanControlIcon.SEARCH.paint(g, box.x() + 8, box.y() + box.h() / 2, 10, Color.MUTED.value());
        } else PlanUiDraw.framed(g, box.x(), box.y(), box.w(), box.h(), 2, Color.BACKGROUND.value(), stroke);
        search.visible = search.active = true;
        search.setTextColor(Color.TEXT.value());
        search.render(g, mx, my, 0);
        if (!search.getValue().isEmpty()) {
            UiRect clear = toolbar.clearButton();
            int ink = (clear.contains(mx, my) ? Color.ACCENT : Color.MUTED).value();
            if (lunar) PlanControlIcon.CLOSE.paint(g, clear.x() + clear.w() / 2, clear.y() + clear.h() / 2, 9, ink);
            else UiDraw.centeredText(g, font, "×", clear, ink);
        }
        if (searchCountWidth() > 0) {
            int right = search.getValue().isEmpty() ? box.right() : toolbar.clearButton().x();
            g.drawString(font, searchCount(), right - searchCountWidth(), search.getY(), Color.MUTED.value(), false);
        }
        boolean compact = toolbar.single().isEmpty();
        if (!compact) renderTab(g, label("single"), toolbar.single(), !batchView, mx, my);
        if (!toolbar.batch().isEmpty()) renderTab(g, label(compact && !batchView ? "single" : "batch"),
                toolbar.batch(), batchView, mx, my);
        if (!toolbar.stock().isEmpty()) renderTab(g, label(noRecipeSelected ? "resume" : "stock"),
                toolbar.stock(), noRecipeSelected, mx, my);
    }

    private boolean isCandidateBound(Candidate c) {
        ModType mt = ModType.findById(c.modTypeId());
        return c.modTypeId().isEmpty() || "generic".equals(c.modTypeId())
                || (mt != null && mt.isVirtual()) || boundMachines.contains(c.modTypeId());
    }

    private void renderHoveredTooltip(GuiGraphics g, int mouseX, int mouseY) {
        if (!contains(mouseX, mouseY)) return;
        if (embedded && toolbar != null && mouseY < cardViewportTop) {
            if (toolbar.search().contains(mouseX, mouseY)) {
                g.renderComponentTooltip(font, PlanTooltips.of(
                        PlanTooltips.title("rsi.plan.recipe_picker.title", model.filtered().size(), model.total()),
                        PlanTooltips.hint("rsi.plan.recipe_picker.search_hint")), mouseX, mouseY);
            } else if (toolbar.batch().contains(mouseX, mouseY) || toolbar.single().contains(mouseX, mouseY)) {
                g.renderComponentTooltip(font, PlanTooltips.action("rsi.plan.recipe_picker.compare",
                        "rsi.plan.recipe_picker.compare_hint"), mouseX, mouseY);
            } else if (toolbar.stock().contains(mouseX, mouseY)) {
                g.renderComponentTooltip(font, noRecipeSelected
                        ? PlanTooltips.action("rsi.plan.details.craft", "rsi.plan.tooltip.policy_craft")
                        : PlanTooltips.action("rsi.plan.details.stock", "rsi.plan.tooltip.policy_stock"), mouseX, mouseY);
            }
            return;
        }
        if (hoveredInput != null) {
            var row = hoveredInput;
            List<Component> tip = new ArrayList<>(Screen.getTooltipFromItem(Minecraft.getInstance(), row.stack()));
            String role = switch (row.role()) {
                case CATALYST -> "rsi.plan.details.parallel_catalyst";
                case FUEL -> "rsi.plan.details.parallel_fuel";
                case DURABILITY -> "rsi.plan.details.parallel_tool";
                default -> "rsi.plan.recipe_picker.consumption";
            };
            tip.add(PlanTooltips.title(role, FluidTokenRenderer.compactQuantity(row.stack(), row.quantity())));
            if (row.variants() > 1) tip.add(PlanTooltips.hint("rsi.plan.recipe_picker.variants", row.variants()));
            g.renderComponentTooltip(font, tip, mouseX, mouseY);
            return;
        }
        if (!hoveredCardItem.isEmpty() && contains(mouseX, mouseY)) {
            if (FluidTokenItem.isToken(hoveredCardItem)) {
                g.renderComponentTooltip(font, List.of(hoveredCardItem.getHoverName(),
                        Component.literal(hoveredCardItem.getCount() + " mB").withStyle(ChatFormatting.AQUA)), mouseX, mouseY);
            } else g.renderTooltip(font, hoveredCardItem, mouseX, mouseY);
            return;
        }
        if (hoveredCardCandidate == null) return;
        boolean bound = isCandidateBound(hoveredCardCandidate);
        boolean canExclude = node != null && RecipeCandidateRules.canExclude(node, model.total());
        boolean excluded = canExclude && excludedRecipes.contains(hoveredCardCandidate.recipeId().toString());
        CardHit hit = cardHitAt(mouseX, mouseY);
        if (canExclude && hit != null && exclusionButton(screenCard(hit)).contains(mouseX, mouseY)) {
            g.renderComponentTooltip(font, PlanTooltips.of(
                    PlanTooltips.title(excluded ? "rsi.plan.recipe_picker.restore" : "rsi.plan.recipe_picker.disable"),
                    PlanTooltips.bodyText(hoveredCardCandidate.name())), mouseX, mouseY);
            return;
        }
        List<Component> lines = new ArrayList<>(4);
        lines.add(Component.literal(hoveredCardCandidate.name()).withStyle(ChatFormatting.WHITE));
        String ml = hoveredCardCandidate.machine() + " · ×" + hoveredCardCandidate.outputCount()
                + (bound ? "" : " · " + Component.translatable("rsi.plan.recipe_picker.unbound").getString())
                + (excluded ? " · " + Component.translatable("rsi.plan.recipe_picker.excluded").getString() : "");
        lines.add(Component.literal(ml).withStyle(excluded ? ChatFormatting.RED : bound ? ChatFormatting.AQUA : ChatFormatting.GOLD));
        if (embedded) {
            var result = comparison(hoveredCardCandidate);
            if (result != null) lines.add(PlanTooltips.bodyText(summary(result)));
            else if (batchView) lines.add(PlanTooltips.body("rsi.plan.recipe_picker.pending"));
        }
        lines.add(PlanTooltips.hint(excluded ? "rsi.plan.recipe_picker.tip_excluded"
                : canExclude ? "rsi.plan.recipe_picker.tip_interact" : "rsi.plan.recipe_picker.tip_select"));
        if (Minecraft.getInstance().options.advancedItemTooltips) {
            lines.add(Component.literal(hoveredCardCandidate.recipeId().toString()).withStyle(ChatFormatting.DARK_GRAY));
        }
        g.renderComponentTooltip(font, lines, mouseX, mouseY);
    }

    private void renderForgetButton(GuiGraphics g, int mx, int my) {
        boolean canForget = canForgetPreference();
        boolean hover = canForget && forgetRect.contains(mx, my);
        PlanUiDraw.bevelButton(g, forgetRect.x(), forgetRect.y(), forgetRect.w(), forgetRect.h(),
                !canForget ? Color.SURFACE.value() : hover ? Color.HOVER.value() : Color.BUTTON.value(),
                !canForget ? Color.BORDER.value() : hover ? Color.ACCENT.value() : Color.ACTIVE_BORDER.value(), false);
        UiDraw.centeredText(g, font, Component.translatable("rsi.plan.recipe_picker.forget").getString(), forgetRect,
                canForget ? (hover ? Color.TEXT.value() : Color.MUTED.value()) : Color.DISABLED.value());
    }

    private void renderBookmarkAllButton(GuiGraphics g, int mx, int my) {
        bookmarkAllRect = UiRect.EMPTY;
        if (!canBookmarkAll.getAsBoolean()) return;
        String label = Component.translatable("rsi.plan.bookmark_all.action").getString();
        bookmarkAllRect = new UiRect(bounds.x() + 8, forgetRect.y(), 12 + font.width(label), 14);
        boolean hover = bookmarkAllRect.contains(mx, my);
        PlanUiDraw.bevelButton(g, bookmarkAllRect.x(), bookmarkAllRect.y(), bookmarkAllRect.w(), bookmarkAllRect.h(),
                hover ? Color.HOVER.value() : Color.SELECTED.value(),
                hover ? Color.ACCENT.value() : Color.ACTIVE_BORDER.value(), false);
        UiDraw.centeredText(g, font, label, bookmarkAllRect, hover ? Color.ACCENT.value() : Color.READY.value());
    }

    private void renderTab(GuiGraphics g, String label, UiRect r, boolean active, int mx, int my) {
        boolean hover = r.contains(mx, my);
        if (PlanUiConfig.renderingMoonlight()) {
            int fill = (active ? Color.SELECTED : hover ? Color.HOVER : Color.BACKGROUND).value();
            int stroke = (hover ? Color.ACTIVE_BORDER : active ? Color.NODE_BORDER : Color.BORDER).value();
            PlanSurface.button(g, r.x(), r.y(), r.w(), r.h(), fill, stroke);
            int ink = (active ? Color.ACCENT : hover ? Color.TEXT : Color.MUTED).value();
            String fit = UiDraw.ellipsize(font, label, r.w() - 6);
            int x = r.x() + (r.w() - font.width(fit)) / 2;
            int y = PlanUiDraw.textCenterY(font, r.y(), r.h());
            if (active) PlanSurface.strong(g, font, fit, x, y, ink);
            else g.drawString(font, fit, x, y, ink, false);
            return;
        }
        PlanUiDraw.bevelButton(g, r.x(), r.y(), r.w(), r.h(),
                active ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.SURFACE.value(),
                active ? Color.ACCENT.value() : hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
        UiDraw.centeredText(g, font, label, r, active ? Color.TEXT.value() : Color.MUTED.value());
        if (active) g.fill(r.x() + 2, r.bottom() - 2, r.right() - 2, r.bottom() - 1, Color.ACCENT.value());
    }

    private void renderNoRecipeRow(GuiGraphics g, int mx, int my) {
        if (!RecipeCandidateRules.canChooseStockOnly(node, model.total())) return;
        boolean hover = noRecipeRect.contains(mx, my);
        int stroke = (noRecipeSelected || hover ? Color.ERROR : Color.BORDER).value();
        if (PlanUiConfig.renderingMoonlight()) {
            PlanSurface.button(g, noRecipeRect.x(), noRecipeRect.y(), noRecipeRect.w(), noRecipeRect.h(),
                    Color.ERROR_SURFACE.value(), stroke);
        } else PlanUiDraw.card(g, noRecipeRect.x(), noRecipeRect.y(), noRecipeRect.w(), noRecipeRect.h(),
                Color.ERROR_SURFACE.value(), stroke, noRecipeSelected ? Color.ERROR.value() : 0);
        int textY = PlanUiDraw.textCenterY(font, noRecipeRect.y(), noRecipeRect.h());
        int boxY = noRecipeRect.y() + (noRecipeRect.h() - 10) / 2;
        if (PlanUiConfig.renderingMoonlight()) {
            PlanControlIcon.STORAGE.paint(g, noRecipeRect.x() + 11, boxY + 5, 11, Color.ERROR.value());
        } else {
            g.fill(noRecipeRect.x() + 6, boxY, noRecipeRect.x() + 16, boxY + 10,
                    noRecipeSelected ? Color.ERROR.value() : Color.ERROR_SURFACE.value());
            g.drawString(font, "×", noRecipeRect.x() + 8, textY, Color.ERROR_SURFACE.value(), false);
        }
        String current = Component.translatable("rsi.plan.recipe_picker.current").getString();
        int curW = noRecipeSelected ? font.width(current) : 0;
        int labelW = noRecipeRect.w() - 22 - (noRecipeSelected ? curW + 14 : 7);
        g.drawString(font, UiDraw.ellipsize(font, Component.translatable("rsi.plan.recipe_picker.stock_only").getString(), labelW),
                noRecipeRect.x() + 22, textY, Color.ERROR.value(), false);
        if (noRecipeSelected) g.drawString(font, current, noRecipeRect.right() - curW - 7, textY, Color.ERROR.value(), false);
        g.fill(noRecipeRect.x(), rowsTop - 3, noRecipeRect.right(), rowsTop - 2, Color.BORDER.value());
    }

    private void renderDiagnosticsTab(GuiGraphics g) {
        int left = bounds.x() + 8, w = bounds.width() - 16;
        int top = noRecipeRect.y() + 2, bottom = bounds.y() + bounds.height() - RecipeCandidatePickerModel.FOOTER_HEIGHT - 4;
        List<DiagnosticLine> lines = buildDiagnosticLines(w);
        int lineH = font.lineHeight + 1;
        diagScroller.setExtent(lines.size() * lineH, bottom - top);
        g.enableScissor(bounds.x() + 4, top, bounds.x() + bounds.width() - 4, bottom);
        try {
            int y = top - diagScroller.offset();
            for (DiagnosticLine line : lines) {
                if (y + font.lineHeight > top && y < bottom) {
                    g.drawString(font, UiDraw.ellipsize(font, line.text(), w - line.indent()), left + line.indent(), y, line.color(), false);
                }
                y += lineH;
            }
        } finally { g.disableScissor(); }
        UiDraw.scrollbar(g, diagScroller, bounds.x() + bounds.width() - 7, top, Math.max(1, bottom - top), 2, 10,
                Color.SURFACE.value(), Color.ACCENT.value());
    }

    private List<DiagnosticLine> buildDiagnosticLines(int width) {
        List<DiagnosticLine> lines = new ArrayList<>();
        lines.add(new DiagnosticLine(Component.translatable("rsi.plan.missing_summary", planMissing.size()).getString(), Color.MUTED.value(), 0));
        if (planMissing.isEmpty()) lines.add(new DiagnosticLine("-", Color.DISABLED.value(), 8));
        else for (var e : planMissing) {
            String count = "×" + e.missingCount();
            lines.add(new DiagnosticLine(UiDraw.ellipsize(font, e.label(), width - 14 - font.width(count)) + "  " + count, Color.WARNING.value(), 8));
        }
        lines.add(new DiagnosticLine("", 0, 0));
        lines.add(new DiagnosticLine(Component.translatable("rsi.plan.warning_summary", planWarnings.size()).getString(), Color.MUTED.value(), 0));
        if (planWarnings.isEmpty()) lines.add(new DiagnosticLine("-", Color.DISABLED.value(), 8));
        else for (Component w : planWarnings) {
            String prefix = "· "; int contIndent = font.width(prefix);
            List<String> wrapped = UiDraw.wrap(font, ChatFormatting.stripFormatting(w.getString()), Math.max(1, width - 8 - contIndent));
            for (int i = 0; i < wrapped.size(); i++) {
                lines.add(new DiagnosticLine(i == 0 ? prefix + wrapped.get(i) : wrapped.get(i), Color.ERROR.value(), 8 + (i == 0 ? 0 : contIndent)));
            }
            lines.add(new DiagnosticLine("", 0, 0));
        }
        return lines;
    }

    int cardHeight(Candidate c) {
        if (embedded && batchView) {
            RecipeCandidateBatch batch = comparison(c);
            if (batch != null && !batch.inputs().isEmpty())
                return CARD_HEADER_HEIGHT + batch.inputs().size() * INPUT_HEIGHT + CARD_FOOTER_HEIGHT;
        }
        // 虚拟化布局：未进入过视口的卡片直接使用默认估算高度，绝不提前为视口外所有候选创建 JEI Drawable。
        var size = previewSizeCache.get(c.recipeId());
        int previewH = (size != null && size.height() > 1) ? size.height() : DEFAULT_PREVIEW_HEIGHT;
        int available = cardViewportBottom - cardViewportTop - CARD_HEADER_HEIGHT - CARD_FOOTER_HEIGHT;
        int height = Math.max(18, Math.min(previewH, Math.max(36, available)));
        return CARD_HEADER_HEIGHT + height + CARD_FOOTER_HEIGHT;
    }

    /** 仅对当前视口内实际渲染的候选卡片惰性测量真实预览尺寸，尺寸有变化时返回 true 以触发轻度重排。 */
    boolean measureVisibleCard(Candidate c, long now) {
        if (embedded && batchView) return false;
        ResourceLocation id = c.recipeId();
        if (previewSizeCache.containsKey(id)) return false;
        Long retryAt = previewRetryAt.get(id);
        if (retryAt != null && now < retryAt) return false;
        var measured = constrainPreviewBounds(preview.previewBounds(id));
        if (measured.height() <= 1) {
            // 目录可能尚未同步完成，保留估算高度，每秒重试一次当前可见的候选。
            previewRetryAt.put(id, now + 1_000_000_000L);
            return false;
        }
        previewRetryAt.remove(id);
        previewSizeCache.put(id, measured);
        return measured.height() != DEFAULT_PREVIEW_HEIGHT;
    }

    @Nullable
    private RecipeCandidateBatch comparison(Candidate c) {
        return comparisons.computeIfAbsent(c.recipeId(), id -> {
            if (selectedNode.step != null && id.equals(selectedNode.step.recipeId()))
                return Optional.of(RecipeCandidateBatch.current(selectedNode, demand));
            if (demand <= 0L) return Optional.empty();
            var mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) return Optional.empty();
            var level = mc.level;
            return level.getRecipeManager().byKey(id).filter(RecipeCandidateBatch::supports).map(recipe ->
                    RecipeCandidateBatch.estimate(selectedNode, demand, recipe, recipe.getResultItem(level.registryAccess())));
        }).orElse(null);
    }

    private String summary(RecipeCandidateBatch batch) {
        String result = label("quantity", PlanMachineLabels.formatCompact(batch.batches()),
                FluidTokenRenderer.compactQuantity(selectedNode.displayStack, batch.output()));
        if (batch.surplus() > 0) result += " " + label("surplus", PlanMachineLabels.formatCompact(batch.surplus()));
        return (batch.estimate() ? "≈ " : "") + result;
    }

    static RecipePreviewRenderer.PreviewBounds constrainPreviewBounds(RecipePreviewRenderer.PreviewBounds b) {
        return b == null ? new RecipePreviewRenderer.PreviewBounds(1, 1)
                : new RecipePreviewRenderer.PreviewBounds(Math.max(1, Math.min(MAX_PREVIEW_WIDTH, b.width())),
                        Math.max(1, Math.min(MAX_PREVIEW_HEIGHT, b.height())));
    }

    void layoutCards() {
        if (selectedNode.step == null && demand != selectedNode.missingCount) {
            demand = selectedNode.missingCount;
            comparisons.clear();
            cardHits.clear();
        }
        if (!cardHits.isEmpty()) {
            if (revealAfterLayout) revealCursorCard();
            revealAfterLayout = false;
            return;
        }
        int height = 0;
        cardHits.clear();
        List<Candidate> filtered = model.filtered();
        for (int i = 0; i < filtered.size(); i++) {
            Candidate candidate = filtered.get(i);
            UiRect card = RecipeCandidateLayout.card(bounds, height, cardHeight(candidate));
            cardHits.add(new CardHit(i, candidate.recipeId(), card));
            height = card.bottom() + CARD_GAP;
        }
        cardScroller.setExtent(Math.max(0, height - CARD_GAP), cardViewportBottom - cardViewportTop);
        if (revealAfterLayout) revealCursorCard();
        revealAfterLayout = false;
    }

    /** 二分定位首张底部进入视口的卡片，避免长列表每帧 O(K) 线性跳过顶部不可见项。 */
    private int firstVisibleCardIndex() {
        int scrollY = cardScroller.offset();
        int low = 0, high = cardHits.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (cardHits.get(mid).area().bottom() <= scrollY) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    private UiRect screenCard(CardHit hit) {
        UiRect card = hit.area();
        return new UiRect(card.x(), cardViewportTop + card.y() - cardScroller.offset(), card.w(), card.h());
    }

    private void renderCandidateCards(GuiGraphics g, int mx, int my) {
        int x = bounds.x(), w = bounds.width(), vpH = cardViewportBottom - cardViewportTop;
        if (vpH <= 0) { cardHits.clear(); cardScroller.setMaxOffset(0); return; }
        List<Candidate> filtered = model.filtered();
        layoutCards();
        if (filtered.isEmpty()) {
            UiDraw.centeredText(g, font, label("empty"), new UiRect(x + 4, cardViewportTop, w - 8, Math.min(vpH, 26)),
                    Color.MUTED.value());
            return;
        }
        ResourceLocation activeId = displayedActiveRecipeId();
        boolean heightChanged = false;
        g.enableScissor(x + 4, cardViewportTop, x + w - 4, cardViewportBottom);
        try {
            for (int idx = firstVisibleCardIndex(), n = cardHits.size(); idx < n; idx++) {
                CardHit hit = cardHits.get(idx);
                UiRect card = screenCard(hit);
                if (card.y() >= cardViewportBottom) break;
                Candidate c = filtered.get(hit.index());
                if (measureVisibleCard(c, System.nanoTime())) heightChanged = true;
                boolean hover = card.contains(mx, my) && my >= cardViewportTop && my < cardViewportBottom;
                if (hover) {
                    if (!keyboardNavigation) model.hover(hit.index());
                    hoveredCardCandidate = c;
                }
                boolean focus = keyboardNavigation && hit.index() == model.cursor();
                renderCard(g, c, card, c.recipeId().equals(activeId), hover, focus, mx, my);
            }
        } finally { g.flush(); g.disableScissor(); }
        if (heightChanged) cardHits.clear();
        UiDraw.scrollbar(g, cardScroller, x + w - 7, cardViewportTop, vpH, 2, 10, Color.SURFACE.value(), Color.ACCENT.value());
    }

    private void renderCard(GuiGraphics g, Candidate candidate, UiRect card, boolean active,
                            boolean hover, boolean focus, int mx, int my) {
        boolean lunar = PlanUiConfig.renderingMoonlight();
        boolean current = active && selectedNode.step != null;
        boolean preferred = !noRecipeSelected && candidate.recipeId().toString().equals(defaultRecipeId);
        boolean canExclude = RecipeCandidateRules.canExclude(node, model.total());
        boolean excluded = canExclude && excludedRecipes.contains(candidate.recipeId().toString());
        int accent = excluded ? Color.ERROR.value() : active ? Color.ACCENT.value() : preferred ? Color.WARNING.value() : 0;
        int border = focus ? Color.ACCENT.value() : accent != 0 ? accent
                : hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
        int fill = excluded ? Color.ERROR_SURFACE.value()
                : active ? PlanUiDraw.blend(Color.SELECTED.value(), Color.ACCENT.value(), .12f)
                : hover || focus ? Color.HOVER.value() : Color.SURFACE.value();
        if (lunar) {
            if (active && !excluded) fill = PlanUiDraw.blend(Color.SURFACE.value(), accent, hover ? .15f : .075f);
            PlanSurface.card(g, card.x(), card.y(), card.w(), card.h(), fill, border, focus);
        } else {
            PlanUiDraw.card(g, card.x(), card.y(), card.w(), card.h(), fill, border, active ? accent : 0);
            if (focus) UiDraw.outline(g, card.x() + 2, card.y() + 2, card.w() - 4, card.h() - 4,
                    Color.ACTIVE_BORDER.value());
        }
        g.flush();
        boolean icon = preview.drawCategoryIcon(g, candidate.recipeId(), card.x() + 6, card.y() + 3, 13);
        boolean bound = isCandidateBound(candidate);
        String badge = excluded ? label("disabled") : active && pendingRecipeId != null ? label("switching")
                : current ? label("current") : preferred ? label("default") : "";
        if (!excluded && current && preferred && pendingRecipeId == null && card.w() >= 170)
            badge += " · " + label("default");
        int end = card.right() - 5;
        if (lunar && current && !excluded && pendingRecipeId == null && font.width(badge) + 14 <= card.w() / 2) {
            int labelX = end - font.width(badge);
            PlanControlIcon.CHECK.paint(g, labelX - 7, card.y() + 9, 10, accent);
            g.drawString(font, badge, labelX, card.y() + 5, accent, false);
            end = labelX - 15;
        } else if (!badge.isEmpty()) {
            int width = Math.min(card.w() / 2, font.width(badge) + 7);
            UiRect pill = new UiRect(end - width, card.y() + 3, width, 13);
            if (lunar) {
                int tint = PlanUiDraw.blend(fill, accent, .14f);
                PlanSurface.button(g, pill.x(), pill.y(), pill.w(), pill.h(), tint, 0);
            } else PlanUiDraw.rounded(g, pill.x(), pill.y(), pill.w(), pill.h(), 2, PlanUiDraw.withAlpha(accent, 0x27));
            UiDraw.centeredText(g, font, badge, pill, accent);
            end = pill.x() - 3;
        }
        int titleX = card.x() + (icon ? 22 : 6);
        String title = UiDraw.ellipsize(font, candidate.name(), end - titleX);
        if (lunar) PlanSurface.strong(g, font, title, titleX, card.y() + 5, Color.TEXT.value());
        else g.drawString(font, title, titleX, card.y() + 5, Color.TEXT.value(), false);
        String machine = (bound ? "" : label("unbound") + " · ") + candidate.machine();
        String unit = FluidTokenRenderer.compactQuantity(selectedNode.displayStack, candidate.outputCount());
        int unitX = card.right() - 6 - font.width(unit);
        g.drawString(font, UiDraw.ellipsize(font, machine, unitX - card.x() - 10),
                card.x() + 6, card.y() + 18, (bound ? Color.MUTED : Color.WARNING).value(), false);
        g.drawString(font, unit, unitX, card.y() + 18, Color.TEXT.value(), false);

        RecipeCandidateBatch batch = embedded ? comparison(candidate) : null;
        UiRect area = card.inset(5, CARD_HEADER_HEIGHT, 5, CARD_FOOTER_HEIGHT);
        if (area.bottom() > cardViewportTop && area.y() < cardViewportBottom) {
            if (lunar) PlanSurface.button(g, area.x(), area.y(), area.w(), area.h(),
                    Color.BACKGROUND.value(), 0);
            else PlanUiDraw.rounded(g, area.x(), area.y(), area.w(), area.h(), 3, Color.BACKGROUND.value());
            g.enableScissor(area.x(), area.y(), area.right(), area.bottom());
            try {
                if (embedded && batchView && batch != null && !batch.inputs().isEmpty()) {
                    renderInputs(g, batch, area, hover, mx, my);
                } else {
                    ItemStack item = preview.renderRecipeInArea(g, font, candidate.recipeId(),
                            area.x(), area.y(), area.w(), area.h(), mx, my, node.displayStack);
                    if (hover && item != null && !item.isEmpty()) hoveredCardItem = item;
                }
            } finally { g.flush(); g.disableScissor(); }
        }
        int footerEnd = card.right() - 5;
        if (canExclude) {
            UiRect toggle = exclusionButton(card);
            boolean over = hover && toggle.contains(mx, my);
            int color = (over ? Color.TEXT : excluded ? Color.READY : Color.MUTED).value();
            if (lunar) {
                if (over) {
                    int action = (excluded ? Color.READY : Color.ERROR).value();
                    int tint = PlanUiDraw.blend(fill, action, .15f);
                    PlanSurface.button(g, toggle.x(), toggle.y(), toggle.w(), toggle.h(), tint, 0);
                    color = action;
                }
            } else PlanUiDraw.framed(g, toggle.x(), toggle.y(), toggle.w(), toggle.h(), 2,
                    (over ? Color.HOVER : Color.PANEL).value(), (over ? Color.ACTIVE_BORDER : Color.BORDER).value());
            UiDraw.centeredText(g, font, label(excluded ? "restore" : "disable"), toggle, color);
            footerEnd = toggle.x() - 3;
        }
        String metrics = batch == null ? label("pending") : summary(batch);
        if (!embedded) metrics = label("single") + " " + unit;
        g.drawString(font, UiDraw.ellipsize(font, metrics, footerEnd - card.x() - 6),
                card.x() + 6, PlanUiDraw.textCenterY(font, area.bottom(), CARD_FOOTER_HEIGHT),
                (batch == null || batch.estimate() ? Color.MUTED : Color.TEXT).value(), false);
    }

    private void renderInputs(GuiGraphics g, RecipeCandidateBatch batch, UiRect area, boolean hover, int mx, int my) {
        int y = area.y();
        for (var input : batch.inputs()) {
            if (y >= cardViewportBottom) break;
            if (y + INPUT_HEIGHT > cardViewportTop) {
                UiRect row = new UiRect(area.x(), y, area.w(), INPUT_HEIGHT);
                if (hover && row.contains(mx, my)) {
                    hoveredInput = input;
                    PlanUiDraw.rounded(g, row.x(), row.y(), row.w(), row.h(), 2, Color.HOVER.value());
                }
                FluidTokenRenderer.render(g, input.stack(), row.x() + 2, y + 1);
                int ty = PlanUiDraw.textCenterY(font, y, INPUT_HEIGHT);
                String qty = FluidTokenRenderer.compactQuantity(input.stack(), input.quantity());
                int right = row.right() - 3 - font.width(qty);
                String title = (input.variants() > 1 ? "↔ " : "") + input.stack().getHoverName().getString();
                g.drawString(font, UiDraw.ellipsize(font, title, right - row.x() - 23), row.x() + 20, ty, Color.TEXT.value(), false);
                if (PlanUiConfig.renderingMoonlight()) PlanSurface.strong(g, font, qty, right, ty, Color.ACCENT.value());
                else g.drawString(font, qty, right, ty, Color.ACCENT.value(), false);
            }
            y += INPUT_HEIGHT;
        }
    }

    // ── Input Handling ──────────────────────────────────────────

    public boolean mouseClicked(double x, double y, int button) {
        if (!contains(x, y)) return false;
        if (button == 1) {
            CardHit hit = activeTab == Tab.NODE ? cardHitAt(x, y) : null;
            if (hit != null) toggleExcluded(hit.recipeId());
            return true;
        }
        if (button != 0) return true;
        if (!embedded) {
            if (nodeTabRect.contains(x, y)) { releaseScrollbar(); activeTab = Tab.NODE; return true; }
            if (diagTabRect.contains(x, y)) { releaseScrollbar(); activeTab = Tab.DIAGNOSTICS; search.setFocused(false); return true; }
            if (x >= bounds.x() + bounds.width() - 16 && y < bounds.y() + 22) { close(); return true; }
        }
        if (activeTab == Tab.NODE && canForgetPreference() && forgetRect.contains(x, y)) { forgetPreference(); return true; }
        if (activeTab == Tab.DIAGNOSTICS && bookmarkAllRect.contains(x, y)) { onBookmarkAll.run(); return true; }
        UiScroll rail = activeTab == Tab.NODE ? cardScroller : diagScroller;
        int railTop = activeTab == Tab.NODE ? cardViewportTop : noRecipeRect.y() + 2;
        int railBottom = activeTab == Tab.NODE ? cardViewportBottom : bounds.y() + bounds.height() - RecipeCandidatePickerModel.FOOTER_HEIGHT - 4;
        int railHeight = Math.max(1, railBottom - railTop);
        if (rail.beginDrag(new UiRect(bounds.x() + bounds.width() - 10, railTop, 7, railHeight),
                rail.thumbHeight(railHeight, 10), x, y)) {
            if (activeTab == Tab.NODE) { keyboardNavigation = false; syncVisibleCursor(); }
            return true;
        }
        if (activeTab != Tab.NODE) return true;
        if (noRecipeRect.contains(x, y)) { selectNoRecipe(); return true; }
        if (embedded && toolbar != null) {
            if (toolbar.single().contains(x, y) || toolbar.batch().contains(x, y)) {
                batchView = toolbar.single().isEmpty() ? !batchView : toolbar.batch().contains(x, y);
                cardHits.clear(); revealAfterLayout = true;
                return true;
            }
            if (!search.getValue().isEmpty() && toolbar.clearButton().contains(x, y)) {
                clearSearch(); focusSearch(); return true;
            }
        }
        boolean overSearch = embedded ? toolbar != null && toolbar.search().contains(x, y)
                : (y >= search.getY() - 2 && y < search.getY() + search.getHeight());
        if (overSearch) {
            search.setFocused(true);
            search.onClick(x, y);
            return true;
        }
        search.setFocused(false);
        CardHit hit = cardHitAt(x, y);
        if (hit != null) {
            model.hover(hit.index());
            if (RecipeCandidateRules.canExclude(node, model.total()) && exclusionButton(screenCard(hit)).contains(x, y))
                toggleExcluded(hit.recipeId());
            else chooseRecipe(hit.recipeId());
        }
        return true;
    }

    private void toggleExcluded(ResourceLocation recipe) {
        if (!RecipeCandidateRules.canExclude(node, model.total())) return;
        String id = recipe.toString();
        boolean exclude = !excludedRecipes.contains(id);
        excludedRecipes = new LinkedHashSet<>(excludedRecipes);
        if (exclude) excludedRecipes.add(id); else excludedRecipes.remove(id);
        if (!embedded) CraftingPlanPreferences.setExcluded(preferencesPath, id, exclude);
        onExclusionChanged.accept(node);
    }

    boolean dragScrollbar(double y, int button) {
        if (button != 0) return false;
        if (cardScroller.drag(y)) { keyboardNavigation = false; syncVisibleCursor(); return true; }
        return diagScroller.drag(y);
    }

    void releaseScrollbar() { cardScroller.endDrag(); diagScroller.endDrag(); }

    public boolean mouseScrolled(double x, double y, double delta) {
        if (!contains(x, y)) return false;
        if (activeTab == Tab.DIAGNOSTICS) { diagScroller.wheel(delta, (font.lineHeight + 1) * 3); return true; }
        if (cardScroller.wheel(delta, Math.min(CARD_COLLAPSED_HEIGHT, Math.max(8, (cardViewportBottom - cardViewportTop) / 2)))) {
            keyboardNavigation = false;
            syncVisibleCursor();
        }
        return true;
    }

    public boolean keyPressed(int key, int scan, int modifiers) {
        if (!isOpen()) return false;
        if (key == GLFW.GLFW_KEY_ESCAPE) { close(); return true; }
        if (activeTab != Tab.NODE) return true;
        if (key == GLFW.GLFW_KEY_F && (modifiers & GLFW.GLFW_MOD_CONTROL) != 0) {
            focusSearch(); return true;
        }
        if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN
                || ((!search.isFocused() || search.getValue().isEmpty())
                && (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT))) {
            keyboardNavigation = true;
            model.move(key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_LEFT ? -1 : 1);
            revealCursorCard();
            return true;
        }
        if (key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN) {
            keyboardNavigation = true;
            int visible = 0;
            for (CardHit hit : cardHits) if (onScreen(hit)) visible++;
            int move = Math.max(1, visible - 1) * (key == GLFW.GLFW_KEY_PAGE_UP ? -1 : 1);
            model.hover(Math.max(0, Math.min(model.cursor() + move, model.filtered().size() - 1)));
            revealCursorCard();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            Candidate c = model == null ? null : model.active();
            if (c != null) chooseRecipe(c.recipeId());
            return true;
        }
        return search.isFocused() && search.keyPressed(key, scan, modifiers);
    }

    public boolean charTyped(char ch, int mods) {
        return isOpen() && (activeTab != Tab.NODE || (search.isFocused() && search.charTyped(ch, mods)));
    }

    @Nullable private CardHit cardHitAt(double x, double y) {
        if (y < cardViewportTop || y >= cardViewportBottom) return null;
        double localY = y - cardViewportTop + cardScroller.offset();
        for (CardHit hit : cardHits) if (hit.area().contains(x, localY)) return hit;
        return null;
    }

    private boolean onScreen(CardHit hit) {
        int top = cardScroller.offset(), bottom = top + cardViewportBottom - cardViewportTop;
        return hit.area().bottom() > top && hit.area().y() < bottom;
    }

    private void syncVisibleCursor() {
        if (cardHits.isEmpty() || onScreen(cardHits.get(model.cursor()))) return;
        for (CardHit hit : cardHits) {
            if (onScreen(hit)) { model.hover(hit.index()); return; }
        }
    }

    private void revealCursorCard() {
        if (cardHits.isEmpty()) { revealAfterLayout = true; return; }
        UiRect card = cardHits.get(model.cursor()).area();
        int viewport = cardViewportBottom - cardViewportTop;
        cardScroller.ensureVisible(card.y(), Math.min(viewport, card.h()), viewport);
    }

    private void chooseRecipe(ResourceLocation recipeId) {
        PlanTreeNode owner = node;
        if (owner == null || recipeId == null || !RecipeCandidateRules.canSelect(owner, recipeId)) return;
        excludedRecipes = new LinkedHashSet<>(excludedRecipes);
        excludedRecipes.remove(recipeId.toString());
        defaultRecipeId = recipeId.toString();
        noRecipeSelected = false;
        pendingRecipeId = embedded ? recipeId : null;
        if (!embedded) close();
        onSelect.accept(owner, recipeId);
    }

    void selectNoRecipe() {
        if (!RecipeCandidateRules.canChooseStockOnly(node, model.total())) return;
        boolean cancel = noRecipeSelected;
        noRecipeSelected = !cancel;
        pendingRecipeId = null;
        defaultRecipeId = cancel ? null : RecipeChoice.NoRecipe.INSTANCE.serialize();
        if (!embedded) CraftingPlanPreferences.saveRecipeChoice(preferencesPath, preferenceKey,
                cancel ? null : RecipeChoice.NoRecipe.INSTANCE);
        PlanTreeNode owner = node;
        ResourceLocation fallback = owner.step == null ? null : owner.step.recipeId();
        if (!embedded) close();
        if (cancel && fallback != null) onCancelStockOnly.accept(owner, fallback);
        else onSelect.accept(owner, null);
    }

    private void forgetPreference() {
        PlanTreeNode owner = node;
        if (!canForgetPreference()) return;
        pendingRecipeId = null; defaultRecipeId = null; noRecipeSelected = false;
        if (!embedded) CraftingPlanPreferences.saveRecipeChoice(preferencesPath, preferenceKey, (RecipeChoice) null);
        if (!embedded) close();
        onForgetPreference.accept(owner);
    }
}

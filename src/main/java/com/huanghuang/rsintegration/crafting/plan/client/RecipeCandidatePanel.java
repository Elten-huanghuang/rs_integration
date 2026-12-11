package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.plan.client.RecipeCandidatePickerModel.Bounds;
import com.huanghuang.rsintegration.crafting.plan.client.RecipeCandidatePickerModel.Candidate;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.crafting.ui.CraftingPlanPreferences;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.UIRenderer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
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
    private static final int CARD_BOTTOM_PADDING = 5;
    private static final int CARD_GAP = 3;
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
    private final EditBox search;
    private final UiScroll cardScroller = new UiScroll();
    private final UiScroll diagScroller = new UiScroll();
    private final List<CardHit> cardHits = new ArrayList<>();
    private final Map<String, List<ResourceLocation>> stableOrderByKey = new LinkedHashMap<>();

    private PlanTreeNode node;
    private RecipeCandidatePickerModel model;
    private Bounds bounds;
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

    private record CardHit(int index, ResourceLocation recipeId, int y, int height) {}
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
            keyboardNavigation = true;
        });
        close();
    }

    public EditBox searchBox() { return search; }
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
        this.node = node;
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
            String boundLabel = PlanRenderEngine.findBoundMachineLabel(mod, id);
            String machine = boundLabel != null ? boundLabel
                    : title != null ? title.getString() : PlanRenderEngine.formatModTypeLabel(mod);
            candidates.add(new Candidate(id, mod, details.name(), machine, details.searchText(), details.outputCount()));
            widest = Math.max(widest, Math.min(MAX_PREVIEW_WIDTH, preview.previewWidthHint(id)));
        }
        if (!RecipeCandidateRules.canChooseStockOnly(node.depth, candidates.size())) {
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
        search.setFocused(false);
        keyboardNavigation = false;
        cardScroller.setMaxOffset(Math.max(preservedScroll, 0));
        cardScroller.setOffset(preservedScroll);
        diagScroller.reset(); diagScroller.setMaxOffset(0);
        planMissing = List.of(); planWarnings = List.of();
        cardHits.clear(); previewSizeCache.clear();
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
        node = null; model = null; bounds = null; pendingRecipeId = null;
        search.visible = search.active = false; search.setFocused(false);
        preferenceKey = null; defaultRecipeId = null; noRecipeSelected = false; excludedRecipes = Set.of();
        cardScroller.reset(); cardScroller.setMaxOffset(0);
        diagScroller.reset(); diagScroller.setMaxOffset(0);
        preferredWidth = 0; planMissing = List.of(); planWarnings = List.of();
        cardHits.clear(); previewSizeCache.clear(); activeTab = Tab.NODE;
        noRecipeRect = UiRect.EMPTY; forgetRect = UiRect.EMPTY; bookmarkAllRect = UiRect.EMPTY;
    }

    public void layout(int screenW, int screenH, int contentTop, int contentBottom) {
        if (!isOpen()) return;
        embedded = false;
        bounds = RecipeCandidatePickerModel.layout(screenW, screenH, contentTop, contentBottom, preferredWidth);
        layoutContents();
    }

    public void layoutEmbedded(int x, int y, int width, int height) {
        if (!isOpen()) return;
        embedded = true;
        bounds = new Bounds(x, y, Math.max(1, width), Math.max(1, height), 30, 1);
        layoutContents();
        noRecipeRect = UiRect.EMPTY; forgetRect = UiRect.EMPTY;
        rowsTop = cardViewportTop = y + 24;
        cardViewportBottom = y + bounds.height() - 2;
        search.setPosition(x + 12, PlanUiDraw.textCenterY(font, y + 2, 18));
        search.setWidth(Math.max(10, bounds.width() - 24));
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
    void clearSearch() { setSearchValueSilently(""); if (model != null) model.search(""); cardScroller.reset(); }
    boolean stockOnlySelected() { return noRecipeSelected; }
    boolean canForgetPreference() { return defaultRecipeId != null || noRecipeSelected; }
    void forgetCurrentPreference() { if (canForgetPreference()) forgetPreference(); }
    boolean scrolledToTop() { return cardScroller.offset() == 0; }
    int cardScroll() { return cardScroller.offset(); }
    void resumeCrafting() { if (noRecipeSelected) selectNoRecipe(); }

    @Nullable ResourceLocation displayedActiveRecipeId() {
        if (pendingRecipeId != null) return pendingRecipeId;
        if (noRecipeSelected || node == null) return null;
        if (node.step != null) return node.step.recipeId();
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
        hoveredCardItem = ItemStack.EMPTY; hoveredCardCandidate = null;
        g.flush();
        g.pose().pushPose();
        if (!embedded) g.pose().translate(0, 0, 500);
        try {
            if (embedded) {
                PlanUiDraw.well(g, x + 6, y + 2, Math.max(1, w - 12), 18);
                search.visible = search.active = true;
                search.setTextColor(Color.TEXT.value());
                search.render(g, mouseX, mouseY, 0);
                renderCandidateCards(g, mouseX, mouseY);
                g.flush();
                return;
            }
            g.fill(x + 3, y + 3, x + w + 3, y + h + 3, Color.SHADOW.value());
            g.fill(x, y, x + w, y + h, Color.ACCENT.value());
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, Color.BORDER.value());
            g.fill(x + 2, y + 2, x + w - 2, y + h - 2, Color.PANEL.value());
            g.fill(x + 2, y + 2, x + w - 2, y + 20, Color.SURFACE.value());
            g.flush();
            String nodeLabel = Component.translatable("rsi.plan.recipe_picker.tab.node").getString();
            String diagLabel = Component.translatable("rsi.plan.recipe_picker.tab.diagnostics").getString();
            renderTab(g, nodeLabel, nodeTabRect, activeTab == Tab.NODE, mouseX, mouseY);
            renderTab(g, diagLabel, diagTabRect, activeTab == Tab.DIAGNOSTICS, mouseX, mouseY);
            g.drawString(font, "×", x + w - 17, y + 6, Color.MUTED.value(), false);
            search.visible = activeTab == Tab.NODE;
            UiDraw.box(g, new UiRect(x + 6, y + 23, w - 12, 16), Color.SURFACE.value(), Color.BORDER.value());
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

    private boolean isCandidateBound(Candidate c) {
        ModType mt = ModType.findById(c.modTypeId());
        return c.modTypeId().isEmpty() || "generic".equals(c.modTypeId())
                || (mt != null && mt.isVirtual()) || boundMachines.contains(c.modTypeId());
    }

    private void renderHoveredTooltip(GuiGraphics g, int mouseX, int mouseY) {
        if (!hoveredCardItem.isEmpty() && contains(mouseX, mouseY)) {
            if (FluidTokenItem.isToken(hoveredCardItem)) {
                g.renderComponentTooltip(font, List.of(hoveredCardItem.getHoverName(),
                        Component.literal(hoveredCardItem.getCount() + " mB").withStyle(ChatFormatting.AQUA)), mouseX, mouseY);
            } else g.renderTooltip(font, hoveredCardItem, mouseX, mouseY);
            return;
        }
        if (hoveredCardCandidate == null) return;
        boolean bound = isCandidateBound(hoveredCardCandidate);
        boolean canExclude = node != null && RecipeCandidateRules.canExclude(node.depth, model.filtered().size());
        boolean excluded = canExclude && excludedRecipes.contains(hoveredCardCandidate.recipeId().toString());
        List<Component> lines = new ArrayList<>(4);
        lines.add(Component.literal(hoveredCardCandidate.name()).withStyle(ChatFormatting.WHITE));
        String ml = hoveredCardCandidate.machine() + " · ×" + hoveredCardCandidate.outputCount()
                + (bound ? "" : " · " + Component.translatable("rsi.plan.recipe_picker.unbound").getString())
                + (excluded ? " · " + Component.translatable("rsi.plan.recipe_picker.excluded").getString() : "");
        lines.add(Component.literal(ml).withStyle(excluded ? ChatFormatting.RED : bound ? ChatFormatting.AQUA : ChatFormatting.GOLD));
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
        PlanUiDraw.bevelButton(g, r.x(), r.y(), r.w(), r.h(),
                active ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.SURFACE.value(),
                active ? Color.ACCENT.value() : hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
        UiDraw.centeredText(g, font, label, r, active ? Color.TEXT.value() : Color.MUTED.value());
        if (active) g.fill(r.x() + 2, r.bottom() - 2, r.right() - 2, r.bottom() - 1, Color.ACCENT.value());
    }

    private void renderNoRecipeRow(GuiGraphics g, int mx, int my) {
        if (!RecipeCandidateRules.canChooseStockOnly(node.depth, model.total())) return;
        boolean hover = noRecipeRect.contains(mx, my);
        PlanUiDraw.card(g, noRecipeRect.x(), noRecipeRect.y(), noRecipeRect.w(), noRecipeRect.h(),
                Color.ERROR_SURFACE.value(), noRecipeSelected || hover ? Color.ERROR.value() : Color.BORDER.value(),
                noRecipeSelected ? Color.ERROR.value() : 0);
        int textY = PlanUiDraw.textCenterY(font, noRecipeRect.y(), noRecipeRect.h());
        int boxY = noRecipeRect.y() + (noRecipeRect.h() - 10) / 2;
        g.fill(noRecipeRect.x() + 6, boxY, noRecipeRect.x() + 16, boxY + 10,
                noRecipeSelected ? Color.ERROR.value() : Color.ERROR_SURFACE.value());
        g.drawString(font, "×", noRecipeRect.x() + 8, textY, Color.ERROR_SURFACE.value(), false);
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
            List<String> wrapped = UIRenderer.wrapLines(font, ChatFormatting.stripFormatting(w.getString()), Math.max(1, width - 8 - contIndent));
            for (int i = 0; i < wrapped.size(); i++) {
                lines.add(new DiagnosticLine(i == 0 ? prefix + wrapped.get(i) : wrapped.get(i), Color.ERROR.value(), 8 + (i == 0 ? 0 : contIndent)));
            }
            lines.add(new DiagnosticLine("", 0, 0));
        }
        return lines;
    }

    private static int indexOfRecipe(List<Candidate> list, @Nullable ResourceLocation id) {
        if (id == null) return -1;
        for (int i = 0; i < list.size(); i++) if (list.get(i).recipeId().equals(id)) return i;
        return -1;
    }

    int cardHeight(Candidate c) {
        var size = previewSizeCache.get(c.recipeId());
        if (size == null || size.height() <= 1) {
            size = constrainPreviewBounds(preview.previewBounds(c.recipeId()));
            if (size.height() > 1) previewSizeCache.put(c.recipeId(), size);
        }
        return CARD_HEADER_HEIGHT + size.height() + CARD_BOTTOM_PADDING;
    }

    static RecipePreviewRenderer.PreviewBounds constrainPreviewBounds(RecipePreviewRenderer.PreviewBounds b) {
        return b == null ? new RecipePreviewRenderer.PreviewBounds(1, 1)
                : new RecipePreviewRenderer.PreviewBounds(Math.max(1, Math.min(MAX_PREVIEW_WIDTH, b.width())),
                        Math.max(1, Math.min(MAX_PREVIEW_HEIGHT, b.height())));
    }

    private void renderCandidateCards(GuiGraphics g, int mx, int my) {
        cardHits.clear();
        int x = bounds.x(), w = bounds.width(), vpH = cardViewportBottom - cardViewportTop;
        if (vpH <= 0) { cardScroller.setMaxOffset(0); return; }
        List<Candidate> filtered = model.filtered();
        if (filtered.isEmpty()) {
            g.drawString(font, Component.translatable("rsi.plan.recipe_picker.empty"), x + 10, cardViewportTop + 8, Color.MUTED.value(), false);
            cardScroller.reset(); cardScroller.setMaxOffset(0); return;
        }
        int selectedIndex = indexOfRecipe(filtered, displayedActiveRecipeId());
        int contentH = 0;
        for (int i = 0; i < filtered.size(); i++) contentH += cardHeight(filtered.get(i)) + (i + 1 < filtered.size() ? CARD_GAP : 0);
        cardScroller.setExtent(contentH, vpH);

        int cardX = x + 5, cardW = w - 14;
        boolean light = PlanUiDraw.isLight(Color.PANEL.value());
        int unselectedFill = light ? Color.PANEL.value() : Color.SURFACE.value();
        int selectedFill = PlanUiDraw.blend(Color.SELECTED.value(), Color.ACCENT.value(), light ? 0.16f : 0.22f);
        g.enableScissor(x + 4, cardViewportTop, x + w - 4, cardViewportBottom);
        try {
            int cardY = cardViewportTop - cardScroller.offset();
            for (int index = 0; index < filtered.size(); index++) {
                Candidate c = filtered.get(index);
                int cardH = cardHeight(c);
                cardHits.add(new CardHit(index, c.recipeId(), cardY, cardH));
                if (cardY + cardH <= cardViewportTop || cardY >= cardViewportBottom) { cardY += cardH + CARD_GAP; continue; }

                boolean switching = pendingRecipeId != null && c.recipeId().equals(pendingRecipeId);
                boolean selected = pendingRecipeId == null && index == selectedIndex && node.step != null;
                boolean highlighted = switching || selected || (pendingRecipeId == null && index == selectedIndex && node.step == null);
                boolean hover = mx >= cardX && mx < cardX + cardW && my >= cardY && my < cardY + cardH
                        && my >= cardViewportTop && my < cardViewportBottom;
                if (hover) { if (!keyboardNavigation) model.hover(index); hoveredCardCandidate = c; }
                boolean focus = keyboardNavigation && index == model.cursor();
                boolean isDef = !noRecipeSelected && c.recipeId().toString().equals(defaultRecipeId);
                boolean excl = RecipeCandidateRules.canExclude(node.depth, filtered.size()) && excludedRecipes.contains(c.recipeId().toString());

                int border = excl ? Color.ERROR.value() : highlighted ? Color.ACCENT.value()
                        : isDef ? Color.WARNING.value() : (hover || focus) ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
                int fill = highlighted && !excl ? selectedFill : excl ? Color.ERROR_SURFACE.value()
                        : (hover || focus) ? Color.HOVER.value() : unselectedFill;
                int stripe = excl ? Color.ERROR.value() : highlighted ? Color.ACCENT.value() : isDef ? Color.WARNING.value() : 0;
                PlanUiDraw.card(g, cardX, cardY, cardW, cardH, fill, border, stripe);
                if (highlighted && !excl && cardW > 6 && cardH > 6) {
                    int acc = Color.ACCENT.value();
                    UiDraw.outline(g, cardX + 1, cardY + 1, cardW - 2, cardH - 2, acc);
                    g.fill(cardX + 1, cardY + 1, cardX + 4, cardY + cardH - 1, acc);
                }
                g.flush();
                boolean drewIcon = preview.drawCategoryIcon(g, c.recipeId(), cardX + 7, cardY + 4, 14);
                boolean bound = isCandidateBound(c);
                String machine = c.machine() + " · ×" + c.outputCount()
                        + (bound ? "" : " · " + Component.translatable("rsi.plan.recipe_picker.unbound").getString());
                List<String> badges = new ArrayList<>(3);
                if (switching) badges.add(Component.translatable("rsi.plan.recipe_picker.switching").getString());
                else {
                    if (selected) badges.add(Component.translatable("rsi.plan.recipe_picker.current").getString());
                    if (isDef) badges.add(Component.translatable("rsi.plan.recipe_picker.default").getString());
                }
                if (excl) badges.add(Component.translatable("rsi.plan.recipe_picker.excluded").getString());
                String badge = UiDraw.ellipsize(font, String.join(" · ", badges), Math.max(1, cardW / 2));
                int pillW = badge.isEmpty() ? 0 : font.width(badge) + 8;
                int machineX = drewIcon ? cardX + 24 : cardX + 8;
                g.drawString(font, UiDraw.ellipsize(font, machine, Math.max(1, cardX + cardW - 7 - pillW - machineX - (pillW > 0 ? 4 : 0))),
                        machineX, cardY + 6, bound ? Color.TEXT.value() : Color.WARNING.value(), false);
                g.drawString(font, UiDraw.ellipsize(font, c.name(), cardW - 16), cardX + 8, cardY + 19, Color.MUTED.value(), false);
                if (!badge.isEmpty()) {
                    int bc = excl ? Color.ERROR.value() : highlighted ? Color.ACCENT.value() : isDef ? Color.WARNING.value() : Color.ACCENT.value();
                    int px = cardX + cardW - pillW - 6, py = cardY + 4;
                    PlanUiDraw.framed(g, px, py, pillW, 12, 0, PlanUiDraw.withAlpha(bc, highlighted ? 0x30 : 0x20),
                            PlanUiDraw.withAlpha(bc, highlighted ? 0xCC : 0x80));
                    g.drawString(font, badge, px + 4, PlanUiDraw.textCenterY(font, py, 12), bc, false);
                }
                int px = cardX + 8, py = cardY + CARD_HEADER_HEIGHT, pw = Math.max(1, cardW - 16), ph = Math.max(1, cardH - CARD_HEADER_HEIGHT - CARD_BOTTOM_PADDING);
                g.enableScissor(px, py, px + pw, py + ph);
                try {
                    ItemStack hov = preview.renderRecipeInArea(g, font, c.recipeId(), px, py, pw, ph, mx, my, node.displayStack);
                    if (hover && !hov.isEmpty()) hoveredCardItem = hov;
                } finally { g.disableScissor(); }
                cardY += cardH + CARD_GAP;
            }
        } finally { g.flush(); g.disableScissor(); }
        UiDraw.scrollbar(g, cardScroller, x + w - 7, cardViewportTop, vpH, 2, 10, Color.SURFACE.value(), Color.ACCENT.value());
    }

    // ── Input Handling ──────────────────────────────────────────

    public boolean mouseClicked(double x, double y, int button) {
        if (!contains(x, y)) return false;
        if (button == 1) {
            if (activeTab == Tab.NODE && RecipeCandidateRules.canExclude(node.depth, model.filtered().size())) {
                CardHit hit = cardHitAt(y);
                if (hit != null && x >= bounds.x() + 5 && x < bounds.x() + bounds.width() - 9) {
                    String id = hit.recipeId().toString();
                    boolean excluded = !excludedRecipes.contains(id);
                    excludedRecipes = new LinkedHashSet<>(excludedRecipes);
                    if (excluded) excludedRecipes.add(id); else excludedRecipes.remove(id);
                    if (!embedded) CraftingPlanPreferences.setExcluded(preferencesPath, id, excluded);
                    onExclusionChanged.accept(node);
                }
            }
            return true;
        }
        if (button != 0) return true;
        if (!embedded) {
            if (nodeTabRect.contains(x, y)) { activeTab = Tab.NODE; return true; }
            if (diagTabRect.contains(x, y)) { activeTab = Tab.DIAGNOSTICS; search.setFocused(false); return true; }
            if (x >= bounds.x() + bounds.width() - 16 && y < bounds.y() + 22) { close(); return true; }
        }
        if (activeTab == Tab.NODE && canForgetPreference() && forgetRect.contains(x, y)) { forgetPreference(); return true; }
        if (activeTab == Tab.DIAGNOSTICS && bookmarkAllRect.contains(x, y)) { onBookmarkAll.run(); return true; }
        if (activeTab != Tab.NODE) return true;
        if (!embedded && noRecipeRect.contains(x, y)) { selectNoRecipe(); return true; }
        boolean overSearch = embedded ? (y >= bounds.y() + 2 && y < bounds.y() + 20)
                : (y >= search.getY() - 2 && y < search.getY() + search.getHeight());
        if (overSearch) { search.setFocused(true); search.mouseClicked(x, y, button); return true; }
        search.setFocused(false);
        if (x >= bounds.x() + bounds.width() - 9 && y >= rowsTop && y < cardViewportBottom) {
            cardScroller.setOffset((int) ((y - cardViewportTop) * cardScroller.maxOffset() / Math.max(1, cardViewportBottom - cardViewportTop)));
            return true;
        }
        CardHit hit = cardHitAt(y);
        if (hit != null && x >= bounds.x() + 5 && x < bounds.x() + bounds.width() - 9) {
            int idx = indexOfRecipe(model.filtered(), hit.recipeId());
            if (idx >= 0) { model.hover(idx); chooseRecipe(hit.recipeId()); }
        }
        return true;
    }

    public boolean mouseScrolled(double x, double y, double delta) {
        if (!contains(x, y)) return false;
        if (activeTab == Tab.DIAGNOSTICS) { diagScroller.wheel(delta, (font.lineHeight + 1) * 3); return true; }
        keyboardNavigation = false;
        cardScroller.wheel(delta, CARD_COLLAPSED_HEIGHT);
        return true;
    }

    public boolean keyPressed(int key, int scan, int modifiers) {
        if (!isOpen()) return false;
        if (key == GLFW.GLFW_KEY_ESCAPE) { close(); return true; }
        if (activeTab != Tab.NODE) return true;
        if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
            keyboardNavigation = true;
            model.move(key == GLFW.GLFW_KEY_UP ? -1 : 1);
            revealCursorCard();
            return true;
        }
        if (key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN) {
            keyboardNavigation = true;
            model.move((key == GLFW.GLFW_KEY_PAGE_UP ? -1 : 1) * Math.max(1, (cardViewportBottom - cardViewportTop) / CARD_COLLAPSED_HEIGHT));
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

    @Nullable private CardHit cardHitAt(double y) {
        if (y < cardViewportTop || y >= cardViewportBottom) return null;
        for (CardHit h : cardHits) if (y >= h.y() && y < h.y() + h.height()) return h;
        return null;
    }

    private void revealCursorCard() {
        int cursor = model.cursor();
        for (CardHit hit : cardHits) {
            if (hit.index() != cursor) continue;
            if (hit.y() < cardViewportTop) cardScroller.setOffset(cardScroller.offset() - (cardViewportTop - hit.y()));
            else if (hit.y() + hit.height() > cardViewportBottom) cardScroller.setOffset(cardScroller.offset() + hit.y() + hit.height() - cardViewportBottom);
            return;
        }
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
        if (!RecipeCandidateRules.canChooseStockOnly(node.depth, model.total())) return;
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
        pendingRecipeId = null; defaultRecipeId = null; noRecipeSelected = false;
        if (!embedded) CraftingPlanPreferences.saveRecipeChoice(preferencesPath, preferenceKey, (RecipeChoice) null);
        if (!embedded) close();
        onForgetPreference.accept(owner);
    }
}

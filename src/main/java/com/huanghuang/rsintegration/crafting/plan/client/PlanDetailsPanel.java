package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanMoonArt;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiHitLayer;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.ParallelPlan;
import com.huanghuang.rsintegration.crafting.plan.PlanMaterialBill;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.tree.PlanMachineLabels;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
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
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** 右侧详情栏展示订单、条件和步骤或材料详情。 */
public final class PlanDetailsPanel {
    private enum Mode { SUMMARY, DETAIL }
    private enum Severity { ERROR, WARNING, INFO }

    public interface MachineControl {
        MachineSelectionMode mode();
        int selectedIndex();
        void selectMode(MachineSelectionMode mode);
        void selectCandidate(int index);
        void openTarget();
    }

    public record OrderControls(
            boolean showQuantity, int currentRepeat, long maxCraftable, @Nullable EditBox repeatCountBox,
            Runnable decQty, Runnable incQty, IntConsumer applyOffset, Runnable applyMax,
            Runnable focusRepeatBox, Runnable openQtyPopover, boolean qtyPopoverOpen,
            boolean showModeAndDest, String modeLabel, boolean prepareMode, @Nullable Runnable toggleMode,
            String destLabel, boolean destToPlayer, @Nullable Runnable toggleDest, Runnable cycleStorage, boolean canCycleStorage,
            boolean showSourcesAndMachines, String sourcesSummary, boolean sourcesOpen, Runnable toggleSources,
            String machineSummary, int readyMachines, int totalMachines, boolean machinesOpen,
            boolean canOpenMachineGui, Runnable toggleMachines, Runnable openMachineGui
    ) {}

    public record Bounds(int x, int y, int width, int height) {
        public boolean contains(double mx, double my) { return UiRect.contains(mx, my, x, y, width, height); }
    }

    private record ConditionRow(String title, String detail, Severity severity, Color color, @Nullable PlanTreeNode target) {}
    private record ConsumerEntry(PlanTreeNode stepNode, long amountUsed, String machineLabel, boolean hasAlt) {}
    private record VariantRow(ItemStack stack, String title, String detail, Color color) {}

    private static final Set<String> ERROR_KEYS = Set.of(
            "rsi.cooler.fuel_shortage", "rsi.fa.warn.tier_insufficient", "rsi.fa.warn.essence_slot_empty",
            "rsi.goety.warn.no_ready_altar", "rsi.goety.warn.altar_candidate_unavailable",
            "rsi.goety.warn.totem_souls_insufficient", "rsi.goety.warn.bound_altar_invalid",
            "rsi.goety.warn.research_check_failed", "rsi.goety.warn.prerequisite_check_failed");
    private static final Set<String> INFO_KEYS = Set.of(
            "rsi.plan.machine_single_variant", "rsi.botania.warn.total_mana_required",
            "rsi.ars_nouveau.warn.total_source_required", "rsi.goety.warn.total_ritual_souls_required",
            "rsi.goety.warn.soul_plan", "rsi.goety.warn.total_totem_souls_required",
            "rsi.fa.warn.essence_required", "rsi.fa.warn.tier_required");

    private final Font font;
    private final PlanWorkspaceChrome chrome;
    private final RecipeCandidatePanel recipes;
    @Nullable private final RecipePreviewRenderer recipePreview;
    private final Function<PlanTreeNode, PlanTreeNode> candidateContext;
    private final BiConsumer<PlanTreeNode, ItemStack> onMaterial;
    private final Consumer<PlanTreeNode> onLocateInTree;
    private final BiConsumer<ItemStack, Long> onBookmark;
    private final Runnable bookmarkAll, recheck;
    private final BooleanSupplier waiting;
    private final Consumer<ResourceLocation> openRecipe;
    private final EditBox search;
    private final UiHitLayer hitLayer = new UiHitLayer();
    private final UiScroll mainScroll = new UiScroll(), variantScroll = new UiScroll(), conditionScroll = new UiScroll();
    private final PlanInspectorSummary summary;
    private final Map<Integer, PlanTreeNode> graphProducers = new HashMap<>();
    private final Map<PlanStep, PlanTreeNode> traceProducers = new IdentityHashMap<>();
    private List<PlanTreeNode> blockedSteps = List.of();
    private Runnable backAction = this::showSummary, beforeNavigate = () -> {};
    @Nullable private Runnable machineShortcut;
    private boolean conditions, autoConditions, totalView;
    private List<VariantRow> matchingVariants = List.of();
    private int variantIndex, variantViewport;
    private static final int VARIANT_HEIGHT = 28, VARIANT_STRIDE = VARIANT_HEIGHT + 3;
    private final Map<IngredientKey, List<ConsumerEntry>> consumersByKey = new HashMap<>();
    private final ShortageTracker shortageTracker = new ShortageTracker();

    private PlanResponse plan;
    private PlanTreeNode root;
    @Nullable private PlanTreeNode node;
    @Nullable private PlanNodeSelection selection;
    private boolean selectedWasStep, compact, variants, recipePage, tipsExpanded = true, keyboardFocus, recipeVisible;
    private boolean selectedContainsCycle;
    private Bounds bounds;
    private Mode mode = Mode.SUMMARY;
    @Nullable private Rect variantSearchBounds;
    private List<ConditionRow> conditionRows = List.of();
    private List<ConditionRow> wrappedConditions = List.of();
    private final Map<ConditionRow, List<String>> conditionLines = new IdentityHashMap<>();
    private int wrappedWidth;
    private List<PlanTreeNode> stepNodes = List.of();
    private int currentStepIndex = -1;
    @Nullable private RecipeCandidateBatch stepTotals;
    private ItemStack hoveredStack = ItemStack.EMPTY;
    private List<VariantRow> variantRows = List.of();
    private List<Component> previewFailure = List.of(), unitemizedShortages = List.of();
    private boolean hasBookmarkableShortage;
    private int shortageItemCount;
    @Nullable private Consumer<PlanTreeNode> onFocusTreeNode;

    public PlanDetailsPanel(Font font, RecipeCandidatePanel recipes, @Nullable RecipePreviewRenderer recipePreview,
                            Function<PlanTreeNode, PlanTreeNode> candidateContext, BiConsumer<PlanTreeNode, ItemStack> onMaterial,
                            Consumer<PlanTreeNode> onLocateInTree, BiConsumer<ItemStack, Long> onBookmark,
                            Runnable bookmarkAll, BooleanSupplier waiting, Runnable recheck,
                            Consumer<ResourceLocation> openRecipe, MachineControl machines) {
        this.font = font; this.chrome = new PlanWorkspaceChrome(font); this.recipes = recipes;
        this.recipePreview = recipePreview; this.candidateContext = candidateContext; this.onMaterial = onMaterial;
        this.onLocateInTree = onLocateInTree; this.onBookmark = onBookmark; this.bookmarkAll = bookmarkAll;
        this.waiting = waiting; this.recheck = recheck; this.openRecipe = openRecipe;
        search = new PlanFlatEditBox(font, 0, 0, 100, 14, text("search"));
        search.setHint(text("search")); search.setMaxLength(100); search.setBordered(false);
        summary = new PlanInspectorSummary(font, chrome, hitLayer, this::inspect, onBookmark, this::toggleConditions,
                () -> { beforeNavigate.run(); openRecipesFor(root); });
        search.setResponder(v -> filterVariants());
        search.visible = search.active = false;
    }

    public void setOrderControlsSupplier(@Nullable Supplier<OrderControls> supplier) {
        machineShortcut = supplier == null ? null : () -> supplier.get().toggleMachines().run();
    }
    public void setFocusTreeNode(@Nullable Consumer<PlanTreeNode> fn) { this.onFocusTreeNode = fn; }

    void setBannerEditor(Runnable editor) { summary.setBannerEditor(editor); }
    void setMaterialModel(PlanMaterialTableModel model) { summary.setModel(model); }
    public void setMachineShortcut(Runnable callback) { machineShortcut = callback; }
    public void setBackAction(Runnable callback) { backAction = callback; }
    public void setBeforeNavigate(Runnable callback) { beforeNavigate = callback; }
    public boolean editingSearch() {
        return !conditions && mode == Mode.DETAIL && ((variants && search.isFocused())
                || (recipePage && recipes.searchBox().isFocused()));
    }
    public boolean showingConditions() { return conditions; }
    public ItemStack hoveredStack() {
        return conditions || mode == Mode.DETAIL ? hoveredStack : summary.hoveredStack();
    }
    public void setOnlyMissing(boolean value) { summary.setOnlyMissing(value); }

    public void toggleConditions() {
        conditions = !conditions;
        autoConditions = false;
        releaseFocus();
        if (conditions) {
            conditionScroll.reset();
            tipsExpanded = true;
        } else if (mode == Mode.DETAIL && (recipePage || variants)) {
            keyboardFocus = true;
            if (variants) search.setFocused(true);
            else recipes.focusSearch();
        }
    }

    /** Retained static signature verified directly by PlanOutcomeAndDiagnosticTest. */
    static Component shortageTitle(PlanOutcome outcome, boolean unitemized, int count, boolean compact) {
        if (outcome.incomplete()) return count > 0 ? text("draft_gaps", count) : text("no_draft_gaps");
        if (unitemized) return text("shortage_detected");
        return compact ? text("shortages", count) : Component.translatable("rsi.plan.workspace.shortage_status", count);
    }

    Component shortageTitle(boolean compact) { return shortageTitle(plan.outcome(), !unitemizedShortages.isEmpty(), shortageCount(), compact); }
    public int shortageCount() { return shortageItemCount; }
    public int conditionCount() { return conditionRows.size() + unitemizedShortages.size() + shortageTracker.unlisted.size(); }
    public int errorConditionCount() {
        int c = unitemizedShortages.size() + shortageTracker.unlisted.size();
        for (ConditionRow r : conditionRows) if (r.severity() == Severity.ERROR) c++;
        return c;
    }
    public int warningConditionCount() {
        int c = 0; for (ConditionRow r : conditionRows) if (r.severity() == Severity.WARNING) c++; return c;
    }
    public int actionableConditionCount() { return errorConditionCount() + warningConditionCount(); }
    public boolean hasErrorCondition() { return errorConditionCount() > 0; }
    public boolean hasWarningCondition() { return warningConditionCount() > 0; }
    public void layout(Rect rect) { layout(rect, rect.width() < 215); }
    public void layout(Rect rect, boolean compact) {
        Bounds next = new Bounds(rect.x(), rect.y(), rect.width(), rect.height());
        if (!next.equals(bounds) || this.compact != compact) releaseScrollbar();
        this.bounds = next;
        this.compact = compact;
    }
    public EditBox searchBox() { return search; }
    public boolean isOpen() { return bounds != null; }
    public boolean isShowingDetail() { return !conditions && mode == Mode.DETAIL && node != null; }
    @Nullable public PlanTreeNode selectedNode() { return isShowingDetail() ? node : null; }
    public boolean contains(double x, double y) { return bounds != null && bounds.contains(x, y); }
    // 订单控件已移到固定工具栏，旧调用方可能查不到锚点。
    @Nullable public Rect qtyControlArea() { return null; }
    @Nullable public Rect repeatInputArea() { return null; }
    @Nullable public Rect qtyPopoverAnchor() { return null; }
    @Nullable public Rect sourcesPopoverAnchor() { return null; }
    @Nullable public Rect machinesPopoverAnchor() { return null; }

    public void showSummary() {
        conditions = false;
        autoConditions = false;
        mode = Mode.SUMMARY; variants = false; recipePage = false; mainScroll.reset();
        recipes.clearSearch(); resetSearch();
    }

    public void showOrderConfigAndExpandTips() {
        if (!conditions) toggleConditions();
        else autoConditions = false;
        tipsExpanded = true;
        conditionScroll.reset();
    }

    private void inspect(PlanTreeNode target) {
        beforeNavigate.run();
        open(target);
        if (onFocusTreeNode != null) onFocusTreeNode.accept(target);
    }

    @Nullable
    private PlanTreeNode batch(PlanTreeNode reference) {
        if (reference.step == null || !reference.referenceOnly) return null;
        for (int id : reference.producerNodeIds) {
            PlanTreeNode producer = graphProducers.get(id);
            if (producer != null) return producer;
        }
        return traceProducers.get(reference.step);
    }

    public void locateBatch(PlanTreeNode reference) {
        PlanTreeNode target = batch(reference);
        onLocateInTree.accept(target != null ? target : reference);
    }

    public void open(@Nullable PlanTreeNode selected) {
        if (selected == null) { showSummary(); return; }
        selectNode(selected); resetSearch(); bindRecipes();
    }

    public void openRecipesFor(@Nullable PlanTreeNode selected) {
        open(selected);
        if (selected != null && !selected.containsCycle()) openRecipes();
    }

    private void openRecipes() {
        if (RecipeCandidateRules.isPatternLeaf(node)) return;
        recipePage = true;
        variants = false;
        keyboardFocus = true;
        resetSearch();
        bindRecipes();
        recipes.focusSearch();
    }

    public void openMaterialsFor(@Nullable PlanTreeNode selected) {
        open(selected);
        if (selected != null && selected.materialLockKey != null && selected.materialOptions.size() > 1) openVariants();
    }

    private void openVariants() {
        variants = true;
        recipePage = false;
        keyboardFocus = true;
        resetSearch();
        filterVariants();
        search.setFocused(true);
    }

    private void filterVariants() {
        String query = search.getValue();
        matchingVariants = query.isBlank() ? variantRows : variantRows.stream()
                .filter(r -> MaterialSearchMatcher.matches(r.title() + " " + r.detail(), r.detail(), query)).toList();
        variantIndex = 0;
        variantScroll.reset();
    }

    public void locate(PlanTreeNode selected) {
        if (selected == null || (node == selected && isShowingDetail())) return;
        resetSearch(); selectNode(selected); bindRecipes();
    }

    private void selectNode(PlanTreeNode selected) {
        conditions = false;
        autoConditions = false;
        node = selected;
        selection = PlanNodeSelection.capture(root, selected);
        selectedWasStep = selected.step != null && !selected.referenceOnly;
        mode = Mode.DETAIL; variants = false; recipePage = false; mainScroll.reset();
    }

    public void update(PlanResponse plan, PlanResponse preview, PlanTreeNode root, List<Component> warnings) {
        boolean planChanged = plan != null && this.plan != plan;
        boolean openNativePreview = planChanged && !plan.canConfirmExecution()
                && plan.hasNativePatternPreview();
        this.plan = plan; this.root = root; previewFailure = List.of();
        summary.bindRoot(root);
        unitemizedShortages = MissingMaterialBookmarkList.unitemizedShortages(preview);
        if (selection != null) {
            node = selection.resolve(root, selectedWasStep);
            selection = PlanNodeSelection.capture(root, node);
        } else node = root;
        selectedWasStep = node != null && node.step != null && !node.referenceOnly;
        rebuildIndexes(warnings);
        if (mode == Mode.DETAIL && node != null) bindRecipes();
        if (openNativePreview) showReadOnlyConditions();
        else if (planChanged && autoConditions) {
            // 原生草稿自动展开的条件页在新计划不再是只读草稿时收起，避免遮挡摘要与回车确认。
            if (conditions) toggleConditions();
            else autoConditions = false;
        }
    }

    public void updateInventory(PlanResponse plan) { this.plan = plan; rebuildBlockers(); }

    public void updateInventory(PlanResponse plan, Collection<IngredientKey> changedKeys) {
        this.plan = plan;
        shortageTracker.updateInventory(plan, unitemizedShortages.size(), changedKeys);
        hasBookmarkableShortage = shortageTracker.hasBookmarkableShortage();
        shortageItemCount = shortageTracker.shortageItemCount();
    }

    public void showPreviewFailure(List<Component> messages) {
        List<Component> filtered = filterPreviewFailures(messages);
        if (filtered.stream().anyMatch(PlanDetailsPanel::isNativePreviewMessage)) {
            // 候选编辑失败时保留旧树供撤回；原生汇总仍完整显示在独立滚动详情页，
            // 不能把原生行指向旧树节点，也不把整个长报告塞进一个错误横幅 tooltip。
            previewFailure = List.of(filtered.get(0));
            var details = new ArrayList<ConditionRow>();
            String title = Component.translatable("rsi.plan.native_preview.read_only_title").getString();
            Set<String> seen = new HashSet<>();
            for (Component msg : filtered) {
                String value = cleanMessage(msg);
                if (!value.isEmpty() && seen.add(value)) {
                    Severity severity = classifySeverity(msg, false, Set.of());
                    details.add(new ConditionRow(title, value, severity, colorFor(severity), null));
                }
            }
            details.addAll(conditionRows);
            conditionRows = List.copyOf(details);
            showReadOnlyConditions();
            return;
        }
        previewFailure = filtered.isEmpty() ? List.of(text("switch_failed")) : filtered;
        List<ConditionRow> updated = new ArrayList<>(conditionRows);
        Set<String> existing = new HashSet<>();
        for (ConditionRow row : updated) existing.add(row.detail());
        for (Component msg : previewFailure) {
            String detail = cleanMessage(msg);
            if (!detail.isEmpty() && existing.add(detail)) {
                updated.add(0, new ConditionRow(text("switch_failed_title").getString(), detail, Severity.ERROR, Color.ERROR, node));
            }
        }
        conditionRows = List.copyOf(updated);
    }

    private void showReadOnlyConditions() {
        if (!conditions) {
            toggleConditions();
            autoConditions = true;
        } else {
            conditionScroll.reset();
            tipsExpanded = true;
        }
    }

    private static boolean isNativePreviewMessage(Component message) {
        return message.getContents() instanceof TranslatableContents contents
                && (contents.getKey().startsWith("rsi.plan.native_preview.")
                    || contents.getKey().startsWith("rsi.plan.failure.native_pattern_"));
    }

    private static List<Component> filterPreviewFailures(List<Component> messages) {
        if (messages == null || messages.isEmpty()) return List.of();
        boolean hasSpec = messages.stream().anyMatch(PlanDetailsPanel::isSpecificCycleWarning);
        List<Component> out = new ArrayList<>(messages.size());
        Set<String> seen = new HashSet<>();
        for (Component m : messages) {
            if (hasSpec && isGenericCycleWarning(m)) continue;
            String cleaned = cleanMessage(m);
            if (!cleaned.isEmpty() && seen.add(cleaned)) out.add(m);
        }
        return List.copyOf(out);
    }

    public void expectMaterial(ItemStack material) {
        if (!material.isEmpty() && selection != null) selection = selection.withMaterial(IngredientKey.of(material));
        variants = false; resetSearch();
    }

    public void releaseFocus() { keyboardFocus = false; search.setFocused(false); recipes.searchBox().setFocused(false); }
    public void tick() { if (search.visible) search.tick(); if (recipeVisible) recipes.tick(); }

    private void bindRecipes() {
        if (node == null) return;
        selectedContainsCycle = node.containsCycle();
        currentStepIndex = stepNodes.indexOf(node);
        stepTotals = null;
        List<VariantRow> list = new ArrayList<>();
        list.add(new VariantRow(ItemStack.EMPTY, text("auto_material").getString(), text("material_scope").getString(), Color.MUTED));
        for (ItemStack opt : node.materialOptions) {
            list.add(new VariantRow(opt, opt.getHoverName().getString(), BuiltInRegistries.ITEM.getKey(opt.getItem()).toString(),
                    ItemStack.isSameItemSameTags(opt, node.displayStack) ? Color.ACCENT : Color.TEXT));
        }
        variantRows = List.copyOf(list);
        if (variants) filterVariants();
        PlanTreeNode ctx = candidateContext.apply(node);
        Set<String> machines = plan.boundMachineTypes() == null ? Set.of() : plan.boundMachineTypes();
        if (recipePage) {
            recipes.open(ctx == null ? node : ctx, machines);
            recipes.setComparisonContext(root, node);
        }
        else recipes.bind(ctx == null ? node : ctx, machines);
    }

    private void rebuildIndexes(List<Component> warnings) {
        rebuildBlockers();
        List<PlanTreeNode> allNodes = new ArrayList<>(), steps = new ArrayList<>();
        consumersByKey.clear();
        collectTree(root, allNodes);

        List<ConditionRow> conds = new ArrayList<>();
        Set<String> attached = new HashSet<>(), seen = new HashSet<>(), diagErrors = new HashSet<>();
        Map<ResourceLocation, String> bindingMessages = new HashMap<>();
        boolean hasSpecCycle = false;
        for (Component s : unitemizedShortages) { String v = cleanMessage(s); if (!v.isEmpty()) attached.add(v); }
        if (plan != null && plan.diagnostics() != null) {
            for (IntegrationDiagnostic d : plan.diagnostics()) {
                if (d.severity() == IntegrationDiagnostic.Severity.INFO && d.patternReadOnly()) {
                    String value = cleanMessage(d.clientMessage());
                    if (!value.isEmpty() && attached.add(value)) conds.add(new ConditionRow(
                            severityTitle(Severity.INFO), value, Severity.INFO, colorFor(Severity.INFO), null));
                }
                if (d.severity() == IntegrationDiagnostic.Severity.ERROR) {
                    String v = cleanMessage(d.clientMessage()); if (!v.isEmpty()) diagErrors.add(v);
                    ResourceLocation material = d.blockedMaterial();
                    if (material != null) bindingMessages.put(material, v);
                }
            }
        }
        Set<ResourceLocation> stepRecipeIds = new HashSet<>();
        for (PlanTreeNode cur : allNodes) {
            // 绑定提示由材料节点负责，库存补足后不再从原始诊断重复显示。
            if (!bindingMessages.isEmpty() && cur.isLeaf()) {
                String message = bindingMessages.get(BuiltInRegistries.ITEM.getKey(cur.key.item()));
                if (message != null) attached.add(message);
            }
            String name = cur.displayStack.getHoverName().getString();
            if (cur.step != null) { stepRecipeIds.add(cur.step.recipeId()); if (!cur.referenceOnly) steps.add(cur); }
            String nk = cur.step == null ? cur.key.toString() : cur.step.recipeId().toString();
            for (Component w : cur.warnings) {
                if (isSpecificCycleWarning(w)) hasSpecCycle = true;
                String v = cleanMessage(w);
                if (v.isEmpty()) continue;
                attached.add(v);
                if (seen.add(nk + "|" + v)) {
                    Severity sev = classifySeverity(w, cur.prerequisiteBlocked, diagErrors);
                    conds.add(new ConditionRow(name, v, sev, colorFor(sev), cur));
                }
            }
            if (cur.prerequisiteBlocked && cur.warnings.isEmpty()) {
                String v = text("blocked_reason_generic").getString();
                if (seen.add(nk + "|" + v)) conds.add(new ConditionRow(name, v, Severity.ERROR, Color.ERROR, cur));
            }
            for (Component h : cur.hints) { String v = cleanMessage(h); if (!v.isEmpty()) attached.add(v); }
            if (cur.parallelPlan != null && ("rsi.plan.parallel.limit.fuel".equals(cur.parallelPlan.limitedBy())
                    || "rsi.plan.parallel.limit.infer".equals(cur.parallelPlan.limitedBy()))) {
                String v = PlanMachineLabels.formatParallelLimit(cur.parallelPlan.limitedBy());
                if (!v.isEmpty() && seen.add(nk + "|" + v)) {
                    attached.add(v); conds.add(new ConditionRow(name, v, Severity.WARNING, Color.WARNING, cur));
                }
            }
        }
        for (Component w : warnings) if (isSpecificCycleWarning(w)) hasSpecCycle = true;
        for (Component w : warnings) {
            if (isRedundantGlobalWarning(w) || (hasSpecCycle && isGenericCycleWarning(w))) continue;
            String v = cleanMessage(w);
            if (v.isEmpty() || !attached.add(v)) continue;
            Severity sev = classifySeverity(w, false, diagErrors);
            PlanTreeNode target = isAnyCycleWarning(w) ? findCycleTarget(allNodes) : null;
            conds.add(new ConditionRow(target != null ? target.displayStack.getHoverName().getString() : severityTitle(sev),
                    v, sev, colorFor(sev), target));
        }
        plan.stepIssues().forEach((recipe, issue) -> {
            if (stepRecipeIds.contains(recipe)) return;
            String title = resolveStepIssueTitle(recipe);
            for (Component w : issue.warnings()) {
                String v = cleanMessage(w);
                if (v.isEmpty() || !seen.add(recipe + "|" + v)) continue;
                Severity sev = classifySeverity(w, issue.blocked(), diagErrors);
                conds.add(new ConditionRow(title, v, sev, colorFor(sev), isAnyCycleWarning(w) ? findCycleTarget(allNodes) : null));
            }
            if (issue.blocked() && issue.warnings().isEmpty()) {
                String v = text("blocked_reason_generic").getString();
                if (seen.add(recipe + "|" + v)) conds.add(new ConditionRow(title, v, Severity.ERROR, Color.ERROR, null));
            }
        });
        conds.sort(Comparator.comparingInt(r -> r.severity().ordinal()));
        graphProducers.clear();
        traceProducers.clear();
        for (PlanTreeNode step : steps) {
            for (int id : step.producerNodeIds) graphProducers.putIfAbsent(id, step);
            if (step.producerNodeIds.isEmpty()) traceProducers.putIfAbsent(step.step, step);
        }
        // 按服务端生产顺序展示，合并的图节点只解析一次。
        Set<PlanTreeNode> ordered = new LinkedHashSet<>();
        if (plan.graph() != null) {
            for (int id : plan.graph().topologicalOrder()) {
                PlanTreeNode step = graphProducers.get(id);
                if (step != null) ordered.add(step);
            }
        }
        for (PlanStep card : plan.standaloneSteps()) {
            PlanTreeNode step = traceProducers.get(card);
            if (step != null) ordered.add(step);
        }
        for (int i = steps.size() - 1; i >= 0; i--) ordered.add(steps.get(i));
        stepNodes = List.copyOf(ordered);
        blockedSteps = stepNodes.stream().filter(step -> step.prerequisiteBlocked).toList();
        conditionRows = List.copyOf(conds);
    }

    private static boolean isSpecificCycleWarning(Component msg) {
        return msg.getContents() instanceof TranslatableContents tc
                && ("rsi.plan.failure.cyclic_dependency_chain".equals(tc.getKey()) || "rsi.plan.failure.cyclic_dependency_item".equals(tc.getKey()));
    }
    private static boolean isGenericCycleWarning(Component msg) {
        return msg.getContents() instanceof TranslatableContents tc && "rsi.plan.failure.cyclic_dependency".equals(tc.getKey());
    }
    private static boolean isAnyCycleWarning(Component msg) { return isSpecificCycleWarning(msg) || isGenericCycleWarning(msg); }

    @Nullable private PlanTreeNode findCycleTarget(List<PlanTreeNode> all) {
        for (PlanTreeNode n : all) if (n.cycle) return n;
        PlanTreeNode deepest = null;
        for (PlanTreeNode n : all) {
            if (n.depth > 0 && (n.unresolved > 0 || n.missingCount > 0) && (deepest == null || n.depth > deepest.depth)) deepest = n;
        }
        return deepest != null ? deepest : root;
    }

    private boolean isRedundantGlobalWarning(Component w) {
        if (!(w.getContents() instanceof TranslatableContents tc)) return false;
        String k = tc.getKey();
        return ("rsi.plan.failure.missing_materials".equals(k) && shortageItemCount > 0)
                || "rsi.plan.machine_single_variant".equals(k) || k.startsWith("rsi.embers_machine.hint.");
    }

    private static Severity classifySeverity(Component msg, boolean blocked, Set<String> diagErrors) {
        String raw = msg.getString();
        TextColor col = msg.getStyle().getColor();
        if (raw.startsWith("§c") || matchesColor(col, ChatFormatting.RED)) return Severity.ERROR;
        if (raw.startsWith("§7") || raw.startsWith("§a") || matchesColor(col, ChatFormatting.GRAY) || matchesColor(col, ChatFormatting.GREEN)) return Severity.INFO;
        if (raw.startsWith("§e") || raw.startsWith("§6") || matchesColor(col, ChatFormatting.YELLOW) || matchesColor(col, ChatFormatting.GOLD)) return Severity.WARNING;
        if (msg.getContents() instanceof TranslatableContents tc) {
            String k = tc.getKey();
            if (k.startsWith("rsi.plan.native_preview.conflict_") || k.equals("rsi.plan.native_preview.stock_conflict")) return Severity.ERROR;
            if (k.startsWith("rsi.plan.failure.") || k.startsWith("rsi.generic.error.") || k.contains(".error.")
                    || k.startsWith("rsi.fa.warn.insufficient_") || ERROR_KEYS.contains(k)) return Severity.ERROR;
            if (k.startsWith("rsi.embers_machine.hint.") || k.startsWith("rsi.embers.info.")
                    || k.startsWith("rsi.plan.details.parallel") || INFO_KEYS.contains(k)) return Severity.INFO;
        }
        return diagErrors.contains(cleanMessage(msg)) || blocked ? Severity.ERROR : Severity.WARNING;
    }

    private static boolean matchesColor(@Nullable TextColor tc, ChatFormatting fmt) {
        return tc != null && fmt.getColor() != null && tc.getValue() == fmt.getColor();
    }

    private static Color colorFor(Severity s) { return s == Severity.ERROR ? Color.ERROR : s == Severity.WARNING ? Color.WARNING : Color.ACCENT; }
    private static String severityTitle(Severity s) {
        return text(s == Severity.ERROR ? "condition_error_title" : s == Severity.WARNING ? "condition_warning_title" : "condition_info_title").getString();
    }

    private static String cleanMessage(Component msg) {
        String s = ChatFormatting.stripFormatting(msg.getString());
        if (s == null) return "";
        String t = s.trim();
        while (t.startsWith("⚠") || t.startsWith("✔")) t = t.substring(1).trim();
        return t;
    }

    private String resolveStepIssueTitle(ResourceLocation recipeId) {
        if (plan != null && plan.steps() != null) {
            for (PlanStep s : plan.steps()) if (recipeId.equals(s.recipeId()) && !s.output().isEmpty()) return s.output().getHoverName().getString();
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            var opt = mc.level.getRecipeManager().byKey(recipeId);
            if (opt.isPresent()) {
                ItemStack out = opt.get().getResultItem(mc.level.registryAccess());
                if (!out.isEmpty()) return out.getHoverName().getString();
            }
        }
        return recipeId.getPath();
    }

    private void collectTree(PlanTreeNode cur, List<PlanTreeNode> out) {
        out.add(cur);
        if (cur.step != null && !cur.children.isEmpty()) {
            // 按使用方合并重复输入槽，包括共享批次的引用。
            Map<IngredientKey, Long> totals = new HashMap<>();
            for (PlanTreeNode child : cur.children) totals.merge(child.key, child.amount, SaturatingLongMath::add);
            String machine = RecipePreviewRenderer.workstationLabel(cur.step, recipePreview);
            boolean hasAlt = cur.hasRecipeChoices();
            totals.forEach((key, amount) -> consumersByKey.computeIfAbsent(key, k -> new ArrayList<>())
                    .add(new ConsumerEntry(cur, amount, machine, hasAlt)));
        }
        for (PlanTreeNode child : cur.children) collectTree(child, out);
    }

    private void rebuildBlockers() {
        shortageTracker.rebuild(plan, unitemizedShortages.size());
        hasBookmarkableShortage = shortageTracker.hasBookmarkableShortage();
        shortageItemCount = shortageTracker.shortageItemCount();
    }

    /** 增量维护缺料计数与可收藏标记，避免常规库存更新全量扫描材料表与名称。 */
    static final class ShortageTracker {
        private final Set<IngredientKey> missingMaterialKeys = new HashSet<>();
        private List<MissingMaterialBookmarkList.TextEntry> unlisted = List.of();
        @Nullable private PlanResponse cachedPlan;
        private Set<IngredientKey> cachedMaterialKeys = Set.of();
        private int cachedUnitemizedCount;
        private int bookmarkableMissingCount;
        private boolean cacheValid;
        private boolean hasBookmarkableShortage;
        private int shortageItemCount;

        boolean hasBookmarkableShortage() { return hasBookmarkableShortage; }
        int shortageItemCount() { return shortageItemCount; }

        void rebuild(PlanResponse plan, int unitemizedCount) {
            cachedPlan = plan;
            cachedUnitemizedCount = unitemizedCount;
            unlisted = List.of();
            missingMaterialKeys.clear();
            bookmarkableMissingCount = 0;
            if (plan.outcome().incomplete()) {
                cacheValid = false;
                cachedMaterialKeys = Set.of();
                hasBookmarkableShortage = false;
                shortageItemCount = PlanMaterialBill.draftGaps(plan).size();
                return;
            }
            for (var entry : plan.materials().entrySet()) {
                if (entry.getValue().missingCount() > 0L) {
                    missingMaterialKeys.add(entry.getKey());
                    if (!entry.getKey().stack(1).isEmpty()) bookmarkableMissingCount++;
                }
            }
            cachedMaterialKeys = Set.copyOf(plan.materials().keySet());
            cacheValid = true;
            if (plan.missing() == null || plan.missing().isEmpty()) {
                hasBookmarkableShortage = bookmarkableMissingCount > 0;
                shortageItemCount = missingMaterialKeys.size() + unitemizedCount;
            } else {
                var entries = MissingMaterialBookmarkList.textEntries(plan);
                // 部分集成只报告物品或错误文本，没有对应的清单行。
                unlisted = entries.stream().filter(entry -> !entry.bookmarkable()
                        || !missingMaterialKeys.contains(IngredientKey.of(entry.bookmark()))).toList();
                hasBookmarkableShortage = entries.stream().anyMatch(MissingMaterialBookmarkList.TextEntry::bookmarkable);
                shortageItemCount = entries.size() + unitemizedCount;
            }
        }

        void updateInventory(PlanResponse plan, int unitemizedCount,
                             @Nullable Collection<IngredientKey> changedKeys) {
            if (!cacheValid || cachedPlan == null || cachedUnitemizedCount != unitemizedCount
                    || plan.outcome().incomplete() || cachedPlan.outcome().incomplete()) {
                rebuild(plan, unitemizedCount);
                return;
            }
            if (plan != cachedPlan) {
                if (cachedPlan.graph() != plan.graph()
                        || cachedPlan.steps() != plan.steps()
                        || cachedPlan.outcome() != plan.outcome()
                        || !Objects.equals(cachedPlan.missing(), plan.missing())
                        || plan.materials().size() != cachedMaterialKeys.size()
                        || !plan.materials().keySet().equals(cachedMaterialKeys)) {
                    rebuild(plan, unitemizedCount);
                    return;
                }
                cachedPlan = plan;
            } else if (plan.materials().size() != cachedMaterialKeys.size()) {
                rebuild(plan, unitemizedCount);
                return;
            }
            if (changedKeys == null || changedKeys.isEmpty()) return;

            boolean missingSetChanged = false;
            for (IngredientKey key : changedKeys) {
                if (key == null || !cachedMaterialKeys.contains(key)) {
                    rebuild(plan, unitemizedCount);
                    return;
                }
                PlanResponse.Availability value = plan.materials().get(key);
                if (value == null) {
                    rebuild(plan, unitemizedCount);
                    return;
                }
                boolean wasMissing = missingMaterialKeys.contains(key);
                boolean isMissing = value.missingCount() > 0L;
                if (wasMissing == isMissing) continue;
                missingSetChanged = true;
                boolean bookmarkable = !key.stack(1).isEmpty();
                if (isMissing) {
                    missingMaterialKeys.add(key);
                    if (bookmarkable) bookmarkableMissingCount++;
                } else {
                    missingMaterialKeys.remove(key);
                    if (bookmarkable) bookmarkableMissingCount--;
                }
            }
            if (!missingSetChanged) return;
            if (plan.missing() == null || plan.missing().isEmpty()) {
                hasBookmarkableShortage = bookmarkableMissingCount > 0;
                shortageItemCount = missingMaterialKeys.size() + unitemizedCount;
            } else {
                rebuild(plan, unitemizedCount);
            }
        }
    }

    // 切换详情页时，拖动仍应绑定到开始拖动的列表。
    private UiScroll visibleRail, grabbedRail;
    private int railLeft, railTop, railHeight, gripHeight;
    private double gripOffset;

    private final PlanInspectorSummary.RailPainter railPainter = this::drawRail;

    private void drawRail(GuiGraphics g, UiScroll scroll, int x, int top, int height) {
        if (!scroll.canScroll() || height < 4) return;
        visibleRail = scroll;
        railLeft = x - 1;
        railTop = top;
        railHeight = height;
        gripHeight = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC
                ? Math.min(height - 1, scroll.thumbHeight(height, Math.min(10, height / 2)))
                : scroll.thumbHeight(height, 10);
        if (CraftingUiTheme.current() != CraftingUiTheme.CLASSIC) {
            UiDraw.scrollbar(g, scroll, x, top, height, 2, 10, Color.SURFACE.value(), Color.ACCENT.value());
            return;
        }
        UiDraw.scrollRail(g, railLeft, top, 4, height, scroll.thumbY(top, height, gripHeight),
                gripHeight, Color.SURFACE.value(), Color.ACCENT.value());
    }

    private boolean grabScrollbar(double x, double y) {
        if (visibleRail == null || x < railLeft || x >= railLeft + 5 || y < railTop || y >= railTop + railHeight) return false;
        grabbedRail = visibleRail;
        gripOffset = y - grabbedRail.thumbY(railTop, railHeight, gripHeight);
        if (gripOffset < 0 || gripOffset >= gripHeight) {
            gripOffset = gripHeight / 2.0;
            dragScrollbar(y, 0);
        }
        return true;
    }

    boolean dragScrollbar(double y, int button) {
        if (button != 0) return false;
        if (recipeVisible && recipes.dragScrollbar(y, button)) return true;
        if (grabbedRail == null || visibleRail != grabbedRail) return false;
        double fraction = (y - railTop - gripOffset) / (railHeight - gripHeight);
        grabbedRail.setOffset((int) Math.round(Math.max(0, Math.min(1, fraction)) * grabbedRail.maxOffset()));
        if (grabbedRail == variantScroll) keepVariantCursorVisible();
        return true;
    }

    void releaseScrollbar() { grabbedRail = null; recipes.releaseScrollbar(); }

    public void render(GuiGraphics g, int mx, int my) {
        visibleRail = null;
        if (bounds == null) return;
        hoveredStack = ItemStack.EMPTY;
        hitLayer.clear();
        recipeVisible = false;
        variantSearchBounds = null;
        search.visible = search.active = false;
        recipes.searchBox().visible = recipes.searchBox().active = false;

        int x = bounds.x(), y = bounds.y(), w = bounds.width(), h = bounds.height();
        if (conditions) renderConditions(g, x, y, w, h, mx, my);
        else if (mode == Mode.DETAIL && node != null && (variants || recipePage)) renderDetailSubpage(g, x, y, w, h, mx, my);
        else if (mode == Mode.DETAIL && node != null) renderNodeDetail(g, x, y, w, h, mx, my);
        else summary.render(g, railPainter, PlanInspectorLayout.of(x, y, w, h, compact), plan, root, stepNodes, blockedSteps, shortageCount(),
                hasErrorCondition(), waiting.getAsBoolean(), mx, my);
        if (grabbedRail != visibleRail) grabbedRail = null;
        if (!recipeVisible) recipes.releaseScrollbar();
    }

    public void renderTooltip(GuiGraphics g, int mx, int my) {
        if (bounds == null || !bounds.contains(mx, my)) return;
        if (recipeVisible && recipes.contains(mx, my)) { recipes.renderEmbeddedTooltip(g, mx, my); return; }
        hitLayer.renderTooltip(g, font, mx, my);
    }

    // 独立告警页覆盖详情栏，保留原滚动位置。
    private void renderConditions(GuiGraphics g, int x, int y, int w, int h, int mx, int my) {
        int pad = compact ? 6 : 8, ix = x + pad, iw = Math.max(1, w - pad * 2);
        int top = y + 5, bottom = y + h - 3;
        if (PlanUiConfig.renderingMoonlight()) {
            top = renderLunarAlertBar(g, ix, top, iw, mx, my);
        }
        int viewport = Math.max(1, bottom - top);
        g.enableScissor(x + 1, top, x + w - 1, bottom);
        int start = top - conditionScroll.offset(), cy = start;
        try {
            cy = renderConditionsSection(g, ix, cy, iw, top, bottom, mx, my);
        } finally {
            g.disableScissor();
        }
        conditionScroll.setExtent(cy - start, viewport);
        drawRail(g, conditionScroll, x + w - 4, top, viewport);
    }

    /** 长诊断列表滚到底部后仍可关闭、复查和收藏。 */
    private int renderLunarAlertBar(GuiGraphics g, int x, int y, int width, int mx, int my) {
        int h = 17, right = x + width;
        int rw = width >= 164 ? 17 + font.width(text("recheck_short").getString()) : h;
        int bookmarkX = right - h - 2 - rw - (hasBookmarkableShortage ? h + 2 : 0);
        int tw = bookmarkX - x - 2;
        boolean hover = mx >= x && mx < x + tw && my >= y && my < y + h;
        int ty = PlanUiDraw.textCenterY(font, y, h), mid = y + h / 2;
        String title = chrome.fit(inspector("alerts"), tw - 13);
        PlanSurface.strong(g, font, title, x, ty, (hover ? Color.ACCENT : Color.TEXT).value());
        int left = x + font.width(title) + 3;
        (tipsExpanded ? PlanControlIcon.CHEVRON : PlanControlIcon.CHEVRON_RIGHT).paint(g, left + 4, mid, 9, Color.MUTED.value());
        String count = Integer.toString(conditionCount());
        if (left + 12 + font.width(count) < x + tw) {
            Color col = hasErrorCondition() ? Color.ERROR : hasWarningCondition() ? Color.WARNING : Color.MUTED;
            g.drawString(font, count, left + 12, ty, col.value(), false);
        }
        hitLayer.addClick(x, y, tw, h, () -> tipsExpanded = !tipsExpanded);
        if (hover) hitLayer.addClippedTip(x, y, tw, h, y, y + h, PlanTooltips.action("rsi.plan.tooltip.pill_tips_title",
                "rsi.plan.tooltip.conditions_desc", tipsExpanded ? "rsi.plan.tooltip.conditions_collapse" : "rsi.plan.tooltip.conditions_toggle"));
        if (hasBookmarkableShortage) {
            alertButton(g, PlanControlIcon.STAR, bookmarkX, y, h, true, mx, my, bookmarkAll, "rsi.plan.bookmark_all");
        }
        alertButton(g, PlanControlIcon.RECHECK, right - h - 2 - rw, y, rw, !waiting.getAsBoolean(), mx, my, recheck,
                "rsi.plan.tooltip.recheck_title");
        alertButton(g, PlanControlIcon.CLOSE, right - h, y, h, true, mx, my, this::toggleConditions, "rsi.plan.tooltip.close_title");
        PlanSurface.line(g, x, y + h + 2, right, y + h + 2, Color.BORDER.value());
        return y + h + 6;
    }

    private void alertButton(GuiGraphics g, PlanControlIcon icon, int x, int y, int w, boolean enabled,
                             int mx, int my, Runnable action, String tooltip) {
        int h = 17;
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + h;
        int ink = (!enabled ? Color.DISABLED : hover ? Color.ACCENT : Color.MUTED).value();
        if (enabled) hitLayer.addClick(x, y, w, h, action);
        if (hover) {
            PlanSurface.button(g, x, y, w, h, Color.HOVER.value(), 0);
            List<Component> lines = switch (icon) {
                case STAR -> PlanTooltips.action(tooltip, "rsi.plan.bookmark_all.tooltip");
                case RECHECK -> PlanTooltips.action(tooltip, "rsi.plan.tooltip.recheck");
                default -> List.of(Component.translatable(tooltip));
            };
            hitLayer.addClippedTip(x, y, w, h, y, y + h, lines);
        }
        icon.paint(g, x + 8, y + 8, 10, ink);
        if (w > h) g.drawString(font, text("recheck_short").getString(), x + 15, PlanUiDraw.textCenterY(font, y, h), ink, false);
    }

    private int renderConditionsSection(GuiGraphics g, int ix, int cy, int iw, int ct, int cb, int mx, int my) {
        boolean moon = PlanUiConfig.renderingMoonlight();
        if (!moon) cy = renderAlertBar(g, ix, cy, iw, ct, cb, mx, my);
        if (!tipsExpanded) return cy;
        return renderAlertRows(g, ix, cy, iw, ct, cb, mx, my, moon);
    }

    private int renderAlertBar(GuiGraphics g, int ix, int cy, int iw, int ct, int cb, int mx, int my) {
        int barH = 16, total = conditionCount();
        Color col = hasErrorCondition() ? Color.ERROR : hasWarningCondition() ? Color.WARNING : total > 0 ? Color.ACCENT : Color.MUTED;
        int rw = Math.max(30, font.width(text("recheck_short").getString()) + 10), bmW = hasBookmarkableShortage ? 24 : 0;
        int rightW = rw + (bmW > 0 ? bmW + 3 : 0), linkW = Math.max(20, iw - rightW - 4);
        drawConditionsLink(g, ix, cy, linkW, barH, total, col, mx, my, () -> tipsExpanded = !tipsExpanded, ct, cb);
        hitLayer.addClippedTip(ix, cy, linkW, barH, ct, cb, PlanTooltips.action("rsi.plan.tooltip.pill_tips_title", "rsi.plan.tooltip.conditions_desc",
                tipsExpanded ? "rsi.plan.tooltip.conditions_collapse" : "rsi.plan.tooltip.conditions_toggle"));
        if (bmW > 0) {
            drawBtn(g, "★", ix + iw - rightW, cy, bmW, barH, false, true, mx, my, bookmarkAll, null, ct, cb);
            hitLayer.addClippedTip(ix + iw - rightW, cy, bmW, barH, ct, cb,
                    PlanTooltips.of(PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.bookmark_all"), PlanTooltips.body("rsi.plan.bookmark_all.tooltip")));
        }
        drawBtn(g, text("recheck_short").getString(), ix + iw - rw, cy, rw, barH, false, !waiting.getAsBoolean(), mx, my, recheck, null, ct, cb);
        hitLayer.addClippedTip(ix + iw - rw, cy, rw, barH, ct, cb, PlanTooltips.action("rsi.plan.tooltip.recheck_title", "rsi.plan.tooltip.recheck"));
        return cy + barH + 5;
    }

    private void showShortages() {
        showSummary();
        summary.showMaterials();
    }

    /** 点击标题打开完整清单，点击行定位到对应原料。 */
    private int renderShortagePreview(GuiGraphics g, int x, int y, int w, int top, int bottom, int mx, int my) {
        var missing = summary.missingItems();
        int count = Math.min(bounds.height() < 180 ? 1 : 3, missing.size());
        int rowH = 23, h = 21 + rowH * count;
        if (y >= bottom || y + h <= top) return y + h + 5;
        boolean in = mx >= x && mx < x + w && my >= top && my < bottom;
        boolean overLink = in && my >= y && my < y + 20;
        int ink = plan.outcome().incomplete() ? Color.WARNING.value() : Color.ERROR.value();
        PlanSurface.button(g, x, y, w, h, PlanUiDraw.blend(Color.BACKGROUND.value(), ink, .09f),
                PlanUiDraw.blend(Color.BORDER.value(), ink, overLink ? .8f : .32f));
        PlanControlIcon.ALERT.paint(g, x + 10, y + 10, 10, ink);
        String title = shortageTitle(true).getString();
        String link = Component.translatable("rsi.plan.workspace.shortages_short").getString();
        PlanSurface.strong(g, font, chrome.fit(title, w - 36), x + 18, y + 6, ink);
        if (font.width(title) + font.width(link) < w - 39) {
            g.drawString(font, link, x + w - 16 - font.width(link), y + 6, ink, false);
        }
        PlanControlIcon.CHEVRON_RIGHT.paint(g, x + w - 9, y + 10, 9, ink);
        hitLayer.addClippedAction(x, y, w, 20, top, bottom, this::showShortages, null);
        for (int i = 0; i < count; i++) {
            int ry = y + 20 + i * rowH;
            if (ry >= bottom || ry + rowH <= top) continue;
            var cell = missing.get(i);
            boolean hover = in && my >= ry && my < ry + rowH;
            if (hover) {
                hoveredStack = cell.stack();
                PlanSurface.button(g, x + 2, ry, w - 4, rowH - 1, Color.HOVER.value(), 0);
            }
            FluidTokenRenderer.render(g, cell.stack(), x + 5, ry + 3);
            String amount = "−" + PlanMachineLabels.formatQuantity(cell.stack(), cell.missing());
            int right = x + w - 7;
            Runnable mark = plan.outcome().incomplete() || cell.stack().isEmpty() ? null
                    : () -> onBookmark.accept(cell.stack(), cell.missing());
            // Keep the shortage shortcut visible in the compact overview. It used to be
            // available only as a secondary mouse action, which made missing materials
            // look bookmarkable only after opening the materials page.
            if (mark != null) {
                int bx = x + w - 19;
                drawBtn(g, "★", bx, ry + 3, 16, 16, false, true, mx, my, mark, null, top, bottom);
                hitLayer.addClippedTip(bx, ry + 3, 16, 16, top, bottom,
                        PlanTooltips.of(PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.tooltip.bookmark_item_title"),
                                PlanTooltips.body("rsi.plan.workspace.tt_bookmark")));
                right = bx - 4;
            }
            if (cell.node() != null) {
                PlanControlIcon.LOCATE.paint(g, right - 4, ry + 11, 10, (hover ? Color.ACCENT : Color.MUTED).value());
                right -= 13;
            }
            int left = right - font.width(amount);
            chrome.label(g, cell.name(), x + 24, ry + 7, left - x - 28, Color.TEXT);
            PlanSurface.strong(g, font, amount, left, ry + 7, ink);
            hitLayer.addClippedAction(x, ry, w, rowH, top, bottom,
                    cell.node() == null ? this::showShortages : () -> onLocateInTree.accept(cell.node()), null);
            if (hover) {
                List<Component> tip = new ArrayList<>();
                tip.add(cell.stack().getHoverName());
                tip.add(Component.translatable(plan.outcome().incomplete() ? "rsi.plan.workspace.tt_draft_gap" : "rsi.plan.workspace.tt_missing",
                        PlanMachineLabels.formatQuantity(cell.stack(), cell.missing()), PlanMachineLabels.formatCompact(cell.available())));
                if (mark != null) tip.add(Component.translatable("rsi.plan.workspace.tt_bookmark").withStyle(ChatFormatting.GRAY));
                hitLayer.addClippedTip(x, ry, w, rowH, top, bottom, tip);
            }
        }
        return y + h + 5;
    }

    private int renderAlertRows(GuiGraphics g, int ix, int cy, int iw, int ct, int cb, int mx, int my, boolean moon) {
        if (shortageCount() > unitemizedShortages.size() + shortageTracker.unlisted.size()) {
            if (moon) cy = renderShortagePreview(g, ix, cy, iw, ct, cb, mx, my);
            else {
                drawBtn(g, shortageTitle(true).getString() + "  ›", ix, cy, iw, 17, false, true, mx, my,
                        this::showShortages, null, ct, cb);
                cy += 20;
            }
        }
        if (machineShortcut != null && !plan.machineCandidates().isEmpty()) {
            drawBtn(g, inspector("machine"), ix, cy, iw, 17, false, true, mx, my, machineShortcut, null, ct, cb);
            cy += 20;
        }
        if (conditionCount() == 0) {
            PlanUiDraw.well(g, ix, cy, iw, 20);
            chrome.label(g, Component.translatable("rsi.plan.workspace.no_conditions").getString(), ix + 6, PlanUiDraw.textCenterY(font, cy, 20), iw - 12, Color.MUTED);
            return cy + 24;
        }
        for (Component s : unitemizedShortages) {
            cy = drawWrappedCard(g, ix, cy, iw, text("unresolved").getString(), cleanMessage(s), Color.ERROR_SURFACE.value(), Color.ERROR.value(), Color.ERROR, Color.TEXT.value()) + 3;
        }
        for (var entry : shortageTracker.unlisted) {
            int start = cy;
            String title = text("unresolved").getString() + (entry.bookmarkable() ? "  ★" : "");
            cy = drawWrappedCard(g, ix, cy, iw, title, entry.label(), Color.ERROR_SURFACE.value(),
                    Color.ERROR.value(), Color.ERROR, Color.TEXT.value()) + 3;
            if (entry.bookmarkable()) {
                Runnable mark = () -> onBookmark.accept(entry.bookmark(), entry.missingCount());
                hitLayer.addClippedAction(ix, start, iw, cy - start - 3, ct, cb, mark, mark);
                hitLayer.addClippedTip(ix, start, iw, cy - start - 3, ct, cb,
                        PlanTooltips.action("rsi.plan.tooltip.bookmark_item_title", "rsi.plan.workspace.tt_bookmark"));
            }
        }
        if (conditionRows != wrappedConditions || wrappedWidth != iw) {
            conditionLines.clear();
            wrappedConditions = conditionRows;
            wrappedWidth = iw;
        }
        for (ConditionRow c : conditionRows) {
            List<String> lines = conditionLines.computeIfAbsent(c, row -> UiDraw.wrap(font, row.detail(), Math.max(20, iw - 14)));
            int rh = (moon ? 22 : 14) + lines.size() * (font.lineHeight + 1);
            int spacing = moon ? 5 : 3;
            if (cy >= cb || cy + rh <= ct) {
                cy += rh + spacing;
                continue;
            }
            boolean hov = mx >= ix && mx < ix + iw && my >= Math.max(cy, ct) && my < Math.min(cy + rh, cb);
            int titleX = ix + 6, titleY = cy + (moon ? 5 : 3);
            if (moon) {
                float tint = c.severity() == Severity.ERROR ? .10f : .055f;
                int bg = PlanUiDraw.blend(Color.BACKGROUND.value(), c.color().value(), hov && c.target() != null ? .16f : tint);
                int edge = PlanUiDraw.blend(Color.BORDER.value(), c.color().value(), hov && c.target() != null ? .8f : .32f);
                PlanSurface.button(g, ix, cy, iw, rh, bg, edge);
                (c.severity() == Severity.INFO ? PlanControlIcon.INFO : PlanControlIcon.ALERT)
                        .paint(g, titleX + 4, titleY + 4, 9, c.color().value());
                titleX += 12;
            } else {
                PlanUiDraw.card(g, ix, cy, iw, rh, hov ? Color.HOVER.value() : (c.severity() == Severity.ERROR ? Color.ERROR_SURFACE : Color.SURFACE).value(),
                        hov ? Color.ACTIVE_BORDER.value() : (c.severity() == Severity.ERROR ? Color.ERROR : Color.BORDER).value(), c.color().value());
            }
            int titleW = ix + iw - titleX - 5;
            if (c.target() != null) {
                String jl = Component.translatable(moon ? "rsi.plan.workspace.locate_short" : "rsi.plan.workspace.inspect_step").getString();
                int jw = font.width(jl);
                titleW -= jw + 4;
                if (moon) {
                    titleW -= 11;
                    PlanControlIcon.LOCATE.paint(g, ix + iw - 12 - jw, titleY + 4, 9, (hov ? Color.ACCENT : Color.MUTED).value());
                }
                g.drawString(font, jl, ix + iw - 5 - jw, titleY, (hov ? Color.ACCENT : Color.MUTED).value(), false);
            }
            if (moon) PlanSurface.strong(g, font, chrome.fit(c.title(), titleW), titleX, titleY, c.color().value());
            else chrome.label(g, c.title(), titleX, titleY, titleW, c.color());
            int ly = cy + (moon ? 18 : 13), dc = (c.severity() == Severity.ERROR ? Color.TEXT : Color.MUTED).value();
            for (String l : lines) { g.drawString(font, l, ix + 6, ly, dc, false); ly += font.lineHeight + 1; }
            if (c.target() != null) {
                hitLayer.addClippedAction(ix, cy, iw, rh, ct, cb, () -> inspect(c.target()), null);
                ChatFormatting tf = c.severity() == Severity.ERROR ? ChatFormatting.RED : c.severity() == Severity.WARNING ? ChatFormatting.GOLD : ChatFormatting.AQUA;
                hitLayer.addClippedTip(ix, cy, iw, rh, ct, cb, PlanTooltips.of(PlanTooltips.titleText(tf, c.title()),
                        PlanTooltips.bodyText(c.detail()), PlanTooltips.hint("rsi.plan.tooltip.condition_jump")));
            }
            cy += rh + spacing;
        }
        return cy;
    }

    // ── State B: Node / Step Detail ─────────────────────────────

    private void renderNodeDetail(GuiGraphics g, int x, int y, int w, int h, int mx, int my) {
        int pad = compact ? 6 : 8, ix = x + pad, iw = Math.max(1, w - pad * 2), hy = y + 6, navH = 18;
        String back = "‹ " + Component.translatable("gui.back").getString();
        int bw = Math.min(Math.max(32, font.width(back) + 8), Math.max(32, iw - 94));
        drawBtn(g, back, ix, hy, bw, navH, false, true, mx, my, backAction, null, y, y + h);
        hitLayer.addClippedTip(ix, hy, bw, navH, y, y + h, PlanTooltips.of(PlanTooltips.title(ChatFormatting.AQUA, "gui.back"),
                PlanTooltips.hint("rsi.plan.tooltip.shortcut_esc")));
        int nx = ix + bw + 3;
        drawBtn(g, "‹", nx, hy, 16, navH, false, !stepNodes.isEmpty(), mx, my, () -> navigateStep(-1), null, y, y + h);
        hitLayer.addClippedTip(nx, hy, 16, navH, y, y + h, PlanTooltips.action("rsi.plan.details.previous_step", "rsi.plan.tooltip.step_nav_body"));
        int stepsW = Math.min(51, Math.max(26, iw - bw - 68));
        String index = (currentStepIndex + 1) + "/" + stepNodes.size();
        String steps = currentStepIndex < 0 || font.width(index) > stepsW - 4 ? inspector("steps") : index;
        drawBtn(g, steps, nx + 18, hy, stepsW, navH, false, !stepNodes.isEmpty(), mx, my,
                () -> { showSummary(); summary.showSteps(currentStepIndex); }, null, y, y + h);
        hitLayer.addClippedTip(nx + 18, hy, stepsW, navH, y, y + h,
                PlanTooltips.action("rsi.plan.details.steps", "rsi.plan.details.navigate_hint"));
        int nextX = nx + 20 + stepsW;
        drawBtn(g, "›", nextX, hy, 16, navH, false, !stepNodes.isEmpty(), mx, my, () -> navigateStep(1), null, y, y + h);
        hitLayer.addClippedTip(nextX, hy, 16, navH, y, y + h, PlanTooltips.action("rsi.plan.details.next_step", "rsi.plan.tooltip.step_nav_body"));

        boolean isCraft = node.step != null && !node.referenceOnly;
        String roleText = Component.translatable(node.referenceOnly ? "rsi.plan.workspace.role_ref"
                : isCraft ? (node.prerequisiteBlocked ? "rsi.plan.workspace.tag_unbound" : "rsi.plan.workspace.role_craft")
                : (node.missingCount > 0 ? "rsi.plan.workspace.role_missing" : "rsi.plan.workspace.role_stock")).getString();
        Color roleCol = node.referenceOnly ? Color.REFERENCE : (node.prerequisiteBlocked || node.missingCount > 0) ? Color.ERROR : isCraft ? Color.ACCENT : Color.MUTED;
        int pw = Math.min(Math.max(32, font.width(roleText) + 10), Math.max(22, ix + iw - (nextX + 19))), px = ix + iw - pw;
        PlanUiDraw.framed(g, px, hy, pw, navH, 2, PlanUiDraw.withAlpha(roleCol.value(), 0x24), PlanUiDraw.withAlpha(roleCol.value(), 0x80));
        String fr = chrome.fit(roleText, pw - 6);
        g.drawString(font, fr, px + (pw - font.width(fr)) / 2, PlanUiDraw.textCenterY(font, hy, navH), roleCol.value(), false);
        hitLayer.addClippedTip(px, hy, pw, navH, y, y + h, PlanTooltips.of(
                PlanTooltips.titleText(node.referenceOnly ? ChatFormatting.AQUA : (node.prerequisiteBlocked || node.missingCount > 0) ? ChatFormatting.RED : isCraft ? ChatFormatting.AQUA : ChatFormatting.GREEN, roleText),
                PlanTooltips.body(node.referenceOnly ? "rsi.plan.tooltip.role_ref_desc" : isCraft ? (node.prerequisiteBlocked ? "rsi.plan.tooltip.role_blocked_desc" : "rsi.plan.tooltip.role_craft_desc")
                        : (node.missingCount > 0 ? "rsi.plan.tooltip.role_missing_desc" : "rsi.plan.tooltip.role_stock_desc"))));

        int divY = hy + navH + 5, ct = divY + 3, cb = y + h - 2, vpH = Math.max(1, cb - ct);
        if (PlanUiConfig.renderingMoonlight()) PlanSurface.line(g, ix, divY, ix + iw, divY, Color.BORDER.value());
        else g.fill(ix, divY, ix + iw, divY + 1, Color.BORDER.value());
        g.enableScissor(x + 1, ct, x + w - 1, cb);
        int cy = ct + 3 - mainScroll.offset(), startY = cy;
        try {
            cy = renderNodeHeaderCard(g, isCraft, ix, cy, iw, ct, cb, mx, my);
            if (!previewFailure.isEmpty()) cy = drawErrorBanner(g, cleanMessage(previewFailure.get(0)), ix, cy, iw) + 4;
            PlanTreeNode producer = batch(node);
            if (producer != null) {
                drawBtn(g, inspector("batch") + "  ›", ix, cy, iw, 18, false, true, mx, my, () -> locateBatch(node), null, ct, cb);
                hitLayer.addClippedTip(ix, cy, iw, 18, ct, cb, List.of(Component.translatable("rsi.plan.inspector.batch_tip",
                        PlanMachineLabels.formatQuantity(node.displayStack, node.amount), PlanMachineLabels.formatQuantity(producer.displayStack, producer.displayAmount()))));
                cy += 22;
            }
            if (!isCraft) cy = renderUpstreamConsumers(g, ix, cy, iw, ct, cb, mx, my);
            cy = renderNodeActions(g, isCraft, ix, cy, iw, ct, cb, mx, my);
            if (isCraft && !RecipeCandidateRules.isPatternLeaf(node)) {
                int half = (iw - 2) / 2;
                drawBtn(g, inspector("unit_recipe"), ix, cy, half, 16, !totalView, true, mx, my, () -> totalView = false, null, ct, cb);
                drawBtn(g, inspector("total_recipe"), ix + half + 2, cy, iw - half - 2, 16, totalView, true, mx, my, () -> totalView = true, null, ct, cb);
                cy += 20;
                String ml = RecipePreviewRenderer.workstationLabel(node.step, recipePreview);
                String title = totalView ? inspector("batch_count", PlanMachineLabels.formatCompact(node.step.batches()))
                        : text("current_recipe").getString();
                chrome.label(g, title, ix, cy, iw / 2, Color.MUTED);
                chrome.label(g, ml, ix + iw - Math.min(iw / 2, font.width(ml)), cy, iw / 2, node.prerequisiteBlocked ? Color.ERROR : Color.ACCENT);
                cy = (totalView ? renderStepTotals(g, ix, cy + 12, iw, ct, cb, mx, my)
                        : renderUnifiedSlotRecipe(g, node, ix, cy + 12, iw, ct, cb, mx, my)) + 6;
                if (machineShortcut != null && !plan.machineCandidates().isEmpty() && (node == root || node.parallelPlan != null)) {
                    drawBtn(g, inspector("machine"), ix, cy, iw, 17, false, true, mx, my, machineShortcut, null, ct, cb);
                    cy += 21;
                }
                if (consumersByKey.getOrDefault(node.key, List.of()).size() > 1) {
                    cy = renderUpstreamConsumers(g, ix, cy, iw, ct, cb, mx, my);
                }
            }
            List<ConditionRow> notes = buildStepNotes(node);
            if (!notes.isEmpty()) {
                g.fill(ix, cy, ix + iw, cy + 1, Color.BORDER.value());
                chrome.label(g, Component.translatable("rsi.plan.workspace.step_notes_header").getString(), ix, cy + 5, iw, Color.MUTED);
                cy += 17;
                for (ConditionRow n : notes) {
                    List<String> ls = UiDraw.wrap(font, n.detail(), Math.max(20, iw - 12));
                    int nh = 6 + ls.size() * (font.lineHeight + 1);
                    PlanUiDraw.card(g, ix, cy, iw, nh, Color.SURFACE.value(), Color.BORDER.value(), n.color().value());
                    int ly = cy + 3;
                    for (String l : ls) { g.drawString(font, l, ix + 6, ly, Color.TEXT.value(), false); ly += font.lineHeight + 1; }
                    cy += nh + 3;
                }
            }
        } finally { g.disableScissor(); }
        mainScroll.setExtent(cy - startY + 6, vpH);
        drawRail(g, mainScroll, x + w - 4, ct + 2, vpH - 4);
    }

    private int renderNodeHeaderCard(GuiGraphics g, boolean isCraft, int ix, int cy, int iw, int ct, int cb, int mx, int my) {
        if (cy + 52 <= ct || cy >= cb) return cy + 58;
        boolean moon = PlanUiConfig.renderingMoonlight();
        boolean art = moon || PlanMoonArt.hasCustomBanner();
        if (moon) {
            PlanSurface.card(g, ix, cy, iw, 52, 0xFF222538, Color.BORDER.value(), false);
        } else {
            PlanUiDraw.well(g, ix, cy, iw, 52);
            if (!art) PlanUiDraw.slot(g, ix + 5, cy + 5, 22, 22);
        }
        // Keep the button row outside the artwork, including while scrolled.
        if (art) PlanMoonArt.banner(g, ix + 1, cy + 1, iw - 2, 28);
        int editor = summary.canEditBanner() ? 16 : 0;
        int textWidth = iw - 35 - editor;
        ItemStack st = node.lockedMaterial != null && !node.lockedMaterial.isEmpty() ? node.lockedMaterial : node.displayStack;
        if (mx >= ix + 5 && mx < ix + iw - 5 - editor && my >= Math.max(ct, cy + 4) && my < Math.min(cb, cy + 28)) hoveredStack = st;
        FluidTokenRenderer.render(g, st, ix + 8, cy + 8);
        String heading = st.getHoverName().getString();
        if (art) PlanSurface.strong(g, font, chrome.fit(heading, textWidth), ix + 31, cy + 6, 0xFFFFFFFF);
        else chrome.label(g, heading, ix + 31, cy + 7, textWidth, Color.TEXT);
        hitLayer.addClippedItemTip(ix + 5, cy + 4, iw - 10 - editor, 24, ct, cb, st, List.of());
        PlanTreeNode producer = batch(node);
        String stat = node.referenceOnly ? inspector("batch_tip", PlanMachineLabels.formatQuantity(st, node.amount), PlanMachineLabels.formatQuantity(st, producer == null ? node.displayAmount() : producer.displayAmount()))
                : isCraft ? text("quantity", node.amount, node.productionAmount).getString()
                : node.missingCount > 0 ? Component.translatable("rsi.plan.workspace.short_missing").getString() + " " + PlanMachineLabels.formatQuantity(st, node.missingCount)
                        + " · " + Component.translatable("rsi.plan.workspace.label_stock").getString() + " " + PlanMachineLabels.formatQuantity(st, node.available)
                : text("availability", node.needed > 0 ? node.needed : node.amount, node.available, node.missingCount).getString();
        boolean missing = !isCraft && node.missingCount > 0;
        int ink = art ? (missing ? 0xFFFFBFBF : 0xFFE5E1F3) : (missing ? Color.ERROR : Color.MUTED).value();
        chrome.label(g, stat, ix + 31, cy + 18, textWidth, ink);
        if (editor > 0) summary.editButton(g, new Rect(ix + iw - 18, cy + 8, 14, 14), mx, my, art, ct, cb);

        boolean showBm = !isCraft && !node.referenceOnly && node.missingCount > 0 && !plan.outcome().incomplete();
        hitLayer.addClippedTip(ix + 30, cy + 16, iw - 34 - editor, 13, ct, cb, List.of(Component.literal(stat)));
        int by = cy + 31, bmW = showBm ? 18 : 0, jeiW = iw >= 168 ? 32 : 24, usesW = iw >= 168 ? 36 : 25;
        int locW = iw - 10 - jeiW - usesW - (showBm ? bmW + 3 : 0) - 6;
        drawBtn(g, text("locate_short").getString(), ix + 5, by, locW, 16, false, true, mx, my, () -> onLocateInTree.accept(node), null, ct, cb);
        hitLayer.addClippedTip(ix + 5, by, locW, 16, ct, cb, PlanTooltips.action("rsi.plan.details.locate_short", "rsi.plan.tooltip.locate_step"));
        drawBtn(g, "JEI", ix + 8 + locW, by, jeiW, 16, false, (node.step != null || !st.isEmpty()) && !RecipeCandidateRules.isPatternLeaf(node), mx, my,
                () -> { if (node.step != null) openRecipe.accept(node.step.recipeId()); else PlanRecipeLookup.open(st, false); }, null, ct, cb);
        if (!RecipeCandidateRules.isPatternLeaf(node)) hitLayer.addClippedTip(ix + 8 + locW, by, jeiW, 16, ct, cb, node.step != null
                ? PlanTooltips.action("rsi.plan.tooltip.open_jei_title", "rsi.plan.tooltip.open_jei")
                : List.of(PlanTooltips.title(ChatFormatting.AQUA, "rsi.plan.tooltip.open_jei_title")));
        int usesX = ix + 11 + locW + jeiW;
        drawBtn(g, inspector("uses"), usesX, by, usesW, 16, false, !st.isEmpty(), mx, my,
                () -> PlanRecipeLookup.open(st, true), null, ct, cb);
        hitLayer.addClippedTip(usesX, by, usesW, 16, ct, cb, List.of(Component.translatable("rsi.plan.inspector.uses_hint")));
        if (showBm) {
            int bmX = usesX + usesW + 3;
            drawBtn(g, "★", bmX, by, bmW, 16, false, true, mx, my, () -> onBookmark.accept(st, node.missingCount), null, ct, cb);
            hitLayer.addClippedTip(bmX, by, bmW, 16, ct, cb, PlanTooltips.of(PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.tooltip.bookmark_item_title"),
                    PlanTooltips.body("rsi.plan.tooltip.bookmark_item_body", PlanMachineLabels.formatQuantity(st, node.missingCount))));
        }
        return cy + 58;
    }

    private int renderUpstreamConsumers(GuiGraphics g, int ix, int cy, int iw, int ct, int cb, int mx, int my) {
        List<ConsumerEntry> consumers = consumersByKey.getOrDefault(node.key, List.of());
        if (consumers.isEmpty()) return cy;
        ItemStack st = node.lockedMaterial != null && !node.lockedMaterial.isEmpty() ? node.lockedMaterial : node.displayStack;
        chrome.label(g, Component.translatable("rsi.plan.workspace.upstream_consumers").getString(), ix, cy, iw, Color.WARNING);
        cy += 12;
        for (ConsumerEntry e : consumers) {
            int ch = 28;
            if (cy + ch <= ct || cy >= cb) { cy += ch + 3; continue; }
            boolean hov = mx >= ix && mx < ix + iw && my >= Math.max(cy, ct) && my < Math.min(cy + ch, cb);
            if (hov) hoveredStack = PlanRecipeLookup.displayedStack(e.stepNode());
            int fill = (hov ? Color.HOVER : e.hasAlt() ? Color.WARNING_SURFACE : Color.SURFACE).value();
            int stroke = (hov ? Color.ACTIVE_BORDER : e.hasAlt() ? Color.WARNING_BORDER : Color.BORDER).value();
            if (PlanUiConfig.renderingMoonlight()) PlanSurface.button(g, ix, cy, iw, ch, fill, stroke);
            else {
                PlanUiDraw.card(g, ix, cy, iw, ch, fill, stroke, (e.hasAlt() ? Color.WARNING : Color.ACCENT).value());
                PlanUiDraw.slot(g, ix + 5, cy + 4, 20, 20);
            }
            FluidTokenRenderer.render(g, e.stepNode().displayStack, ix + 7, cy + 6);
            String cta = Component.translatable(e.hasAlt() ? "rsi.plan.workspace.go_switch_route" : "rsi.plan.workspace.inspect_step").getString();
            cta = chrome.fit(cta, Math.max(24, iw / 3));
            int cw = font.width(cta) + 6, cx = ix + iw - 4 - cw;
            if (e.hasAlt()) g.fill(cx, cy + 4, cx + cw, cy + 14, PlanUiDraw.withAlpha(Color.WARNING.value(), 0x2D));
            g.drawString(font, cta, cx + 3, cy + 5, (e.hasAlt() ? Color.WARNING : Color.MUTED).value(), false);
            chrome.label(g, e.stepNode().displayStack.getHoverName().getString(), ix + 29, cy + 4, Math.max(10, cx - (ix + 31)), Color.TEXT);
            chrome.label(g, Component.translatable("rsi.plan.workspace.label_consume").getString() + " " + PlanMachineLabels.formatQuantity(st, e.amountUsed()) + " · " + e.machineLabel(), ix + 29, cy + 16, iw - 33, Color.MUTED);
            hitLayer.addClippedAction(ix, cy, iw, ch, ct, cb, () -> {
                beforeNavigate.run();
                if (e.hasAlt()) openRecipesFor(e.stepNode()); else open(e.stepNode());
                if (onFocusTreeNode != null) onFocusTreeNode.accept(e.stepNode());
            }, null);
            if (hov) hitLayer.addClippedTip(ix, cy, iw, ch, ct, cb, PlanTooltips.of(
                    PlanTooltips.title(e.hasAlt() ? ChatFormatting.GOLD : ChatFormatting.AQUA, "rsi.plan.tooltip.upstream_title", e.stepNode().displayStack.getHoverName()),
                    PlanTooltips.body(e.hasAlt() ? "rsi.plan.tooltip.upstream_switch_desc" : "rsi.plan.tooltip.upstream_inspect_desc"),
                    PlanTooltips.hint(e.hasAlt() ? "rsi.plan.tooltip.upstream_switch" : "rsi.plan.tooltip.upstream_inspect")));
            cy += ch + 3;
        }
        return cy + 3;
    }

    private int renderNodeActions(GuiGraphics g, boolean isCraft, int ix, int cy, int iw, int ct, int cb, int mx, int my) {
        boolean hasCycle = selectedContainsCycle;
        int candCount = recipes.totalCandidates();
        if (!RecipeCandidateRules.isPatternLeaf(node) && node.depth > 0 && !hasCycle && !node.referenceOnly && (isCraft || candCount > 0 || recipes.stockOnlySelected())) {
            boolean stockOnly = recipes.stockOnlySelected();
            int half = (iw - 3) / 2;
            drawBtn(g, text("craft").getString(), ix, cy, half, 17, !stockOnly, !waiting.getAsBoolean(), mx, my, recipes::resumeCrafting, null, ct, cb);
            hitLayer.addClippedTip(ix, cy, half, 17, ct, cb, PlanTooltips.of(PlanTooltips.title(ChatFormatting.AQUA, "rsi.plan.details.craft"),
                    PlanTooltips.body("rsi.plan.tooltip.policy_craft"), PlanTooltips.hint(!stockOnly ? "rsi.plan.tooltip.policy_craft_active" : "rsi.plan.tooltip.policy_craft_hint")));
            drawBtn(g, text("stock").getString(), ix + half + 3, cy, iw - half - 3, 17, stockOnly, !waiting.getAsBoolean(), mx, my,
                    () -> { if (!stockOnly) recipes.selectNoRecipe(); }, null, ct, cb);
            hitLayer.addClippedTip(ix + half + 3, cy, iw - half - 3, 17, ct, cb, PlanTooltips.of(
                    PlanTooltips.title(stockOnly ? ChatFormatting.GOLD : ChatFormatting.AQUA, "rsi.plan.details.stock"),
                    PlanTooltips.body("rsi.plan.tooltip.policy_stock"), PlanTooltips.hint(stockOnly ? "rsi.plan.tooltip.policy_stock_active" : "rsi.plan.tooltip.policy_stock_hint")));
            cy += 21;
        }
        boolean canMat = node.materialLockKey != null && node.materialOptions.size() > 1;
        boolean canRec = !RecipeCandidateRules.isPatternLeaf(node) && !hasCycle && !node.referenceOnly && (candCount > 0 || recipes.canForgetPreference());
        if (canMat || canRec) {
            String rl = text("recipes").getString() + (candCount > 0 ? " (" + candCount + ")" : "");
            var mTip = PlanTooltips.action("rsi.plan.details.material_choices", "rsi.plan.tooltip.material_choices", "rsi.plan.tooltip.material_choices_hint");
            var rTip = PlanTooltips.action("rsi.plan.details.recipes", "rsi.plan.tooltip.switch_recipe", "rsi.plan.tooltip.switch_recipe_hint");
            Runnable openMat = this::openVariants;
            Runnable openRec = this::openRecipes;
            if (canMat && canRec) {
                int half = (iw - 3) / 2;
                drawBtn(g, text("material_choices").getString(), ix, cy, half, 18, false, true, mx, my, openMat, null, ct, cb);
                hitLayer.addClippedTip(ix, cy, half, 18, ct, cb, mTip);
                drawBtn(g, rl, ix + half + 3, cy, iw - half - 3, 18, false, true, mx, my, openRec, null, ct, cb);
                hitLayer.addClippedTip(ix + half + 3, cy, iw - half - 3, 18, ct, cb, rTip);
            } else {
                drawBtn(g, canMat ? text("material_choices").getString() : rl, ix, cy, iw, 18, false, true, mx, my, canMat ? openMat : openRec, null, ct, cb);
                hitLayer.addClippedTip(ix, cy, iw, 18, ct, cb, canMat ? mTip : rTip);
            }
            cy += 23;
        }
        return cy;
    }

    private int renderStepTotals(GuiGraphics g, int x, int y, int width, int top, int bottom, int mx, int my) {
        if (stepTotals == null) stepTotals = RecipeCandidateBatch.current(node, node.amount);
        int row = 21;
        List<RecipeCandidateBatch.Input> inputs = stepTotals.inputs();
        int first = Math.max(0, (top - y) / row);
        int last = Math.min(inputs.size(), (bottom - y + row - 1) / row);
        for (int i = first; i < last; i++) {
            RecipeCandidateBatch.Input input = inputs.get(i);
            ItemStack stack = input.stack();
            PlanTreeNode child = matchingChild(node, stack, input.role());
            int ry = y + i * row;
            boolean hover = mx >= x && mx < x + width && my >= Math.max(top, ry) && my < Math.min(bottom, ry + row - 1);
            if (hover) hoveredStack = stack;
            Color color = child != null && child.missingCount > 0 ? Color.ERROR
                    : input.role() == DemandRole.CATALYST ? Color.REFERENCE
                    : input.role() == DemandRole.FUEL || input.role() == DemandRole.DURABILITY ? Color.WARNING : Color.TEXT;
            PlanUiDraw.rounded(g, x, ry, width, row - 1, 2, (hover ? Color.HOVER : Color.SURFACE).value());
            FluidTokenRenderer.render(g, stack, x + 2, ry + 2);
            int ty = PlanUiDraw.textCenterY(font, ry, row - 1);
            String amount = PlanMachineLabels.formatQuantity(stack, input.quantity());
            String value = chrome.fit("×" + amount, width / 2);
            int valueX = x + width - font.width(value) - 4;
            chrome.label(g, stack.getHoverName().getString(), x + 21, ty, valueX - x - 23, Color.TEXT);
            g.drawString(font, value, valueX, ty, color.value(), false);
            hitLayer.addClippedAction(x, ry, width, row - 1, top, bottom,
                    child == null ? () -> PlanRecipeLookup.open(stack, false) : () -> inspect(child),
                    () -> PlanRecipeLookup.open(stack, true));
            if (hover) hitLayer.addClippedTip(x, ry, width, row - 1, top, bottom, List.of(stack.getHoverName(),
                    Component.translatable("rsi.plan.inspector.total_input", amount).withStyle(ChatFormatting.AQUA)));
        }
        int by = y + inputs.size() * row;
        String out = inspector("total_output", PlanMachineLabels.formatQuantity(node.displayStack, stepTotals.output()));
        chrome.label(g, out, x + 2, by + 4, width - 4, Color.ACCENT);
        hitLayer.addClippedTip(x, by, width, 17, top, bottom, List.of(Component.literal(out)));
        return by + 17;
    }

    private int renderUnifiedSlotRecipe(GuiGraphics g, PlanTreeNode stepNode, int x, int y, int w, int ct, int cb, int mx, int my) {
        PlanStep step = stepNode.step;
        List<ItemStack> inputs = step.inputs();
        int slot = 20, gap = 2, outSize = 24, maxCols = Math.max(1, (Math.max(slot, w - 40 - outSize) + gap) / (slot + gap));
        boolean shaped = step.recipeWidth() > 0 && step.recipeWidth() <= 3 && step.recipeHeight() > 0 && step.recipeHeight() <= 3
                && inputs.size() <= step.recipeWidth() * step.recipeHeight() && maxCols >= step.recipeWidth();
        int cols = shaped ? step.recipeWidth() : Math.min(maxCols, Math.max(1, inputs.size()));
        int rows = shaped ? step.recipeHeight() : Math.max(1, (inputs.size() + cols - 1) / cols);
        int gridH = rows * slot + (rows - 1) * gap, boxH = Math.max(outSize + 10, gridH + 10);
        PlanUiDraw.well(g, x, y, w, boxH);
        int sx0 = x + 5, sy0 = y + (boxH - gridH) / 2, total = shaped ? step.recipeWidth() * step.recipeHeight() : inputs.size();
        int first = Math.max(0, (ct - sy0) / (slot + gap)) * cols;
        int end = Math.min(total, Math.max(0, (cb - sy0 + slot + gap - 1) / (slot + gap)) * cols);
        for (int i = first; i < end; i++) {
            int sx = sx0 + (i % cols) * (slot + gap), sy = sy0 + (i / cols) * (slot + gap);
            ItemStack st = i < inputs.size() ? inputs.get(i) : ItemStack.EMPTY;
            DemandRole role = step.inputRole(i);
            PlanTreeNode child = matchingChild(stepNode, st, role);
            int rim = child != null && child.missingCount > 0 ? Color.ERROR.value() :
                    role == DemandRole.CATALYST ? Color.REFERENCE.value() : role == DemandRole.FUEL ? Color.WARNING.value()
                    : role == DemandRole.DURABILITY ? Color.WARNING_BORDER.value() : 0;
            boolean hover = mx >= sx && mx < sx + slot && my >= Math.max(ct, sy) && my < Math.min(cb, sy + slot);
            PlanUiDraw.slot(g, sx, sy, slot, slot, hover && child != null ? Color.ACCENT.value() : rim);
            if (st.isEmpty()) continue;
            FluidTokenRenderer.render(g, st, sx + 2, sy + 2);
            long count = st.getCount();
            if (count > 1 || FluidTokenItem.isToken(st)) drawSlotOverlay(g, count, sx + slot - 1, sy + slot - 9);
            hitLayer.addClippedAction(sx, sy, slot, slot, ct, cb, child == null ? null : () -> inspect(child),
                    () -> PlanRecipeLookup.open(st, true));
            if (!hover) continue;
            hoveredStack = st;
            List<Component> tip = new ArrayList<>(Screen.getTooltipFromItem(Minecraft.getInstance(), st));
            String rk = switch (role) {
                case CATALYST -> "rsi.plan.workspace.role_catalyst";
                case FUEL -> "rsi.plan.workspace.role_fuel";
                case DURABILITY -> "rsi.plan.workspace.role_durability";
                default -> "rsi.plan.workspace.role_consumed";
            };
            tip.add(Component.translatable(rk, FluidTokenRenderer.compactQuantity(st, st.getCount()))
                    .withStyle(role == DemandRole.CONSUMED ? ChatFormatting.GRAY : ChatFormatting.AQUA));
            tip.add(Component.translatable("rsi.plan.inspector.total_input", FluidTokenRenderer.compactQuantity(st, step.totalInputCount(i, step.batches())))
                    .withStyle(ChatFormatting.AQUA));
            hitLayer.addClippedTip(sx, sy, slot, slot, ct, cb, tip);
        }
        int outX = x + w - 5 - outSize, inEnd = sx0 + cols * (slot + gap), midX = inEnd + Math.max(2, (outX - inEnd - 18) / 2), midY = y + boxH / 2;
        if (recipePreview != null) recipePreview.drawCategoryIcon(g, step.recipeId(), midX + 2, midY - 12, 14);
        int ay = midY + 4, ac = Color.ACCENT.value();
        g.fill(midX, ay, midX + 14, ay + 2, ac);
        g.fill(midX + 11, ay - 2, midX + 13, ay + 4, ac);
        g.fill(midX + 13, ay - 1, midX + 15, ay + 3, ac);

        int outY = y + (boxH - outSize) / 2;
        PlanUiDraw.slot(g, outX, outY, outSize, outSize, ac);
        ItemStack out = step.output().isEmpty() ? stepNode.displayStack : step.output();
        if (!out.isEmpty()) {
            FluidTokenRenderer.render(g, out, outX + 4, outY + 4);
            long count = out.getCount();
            if (count > 1) drawSlotOverlay(g, count, outX + outSize - 2, outY + outSize - 9);
            hitLayer.addClippedAction(outX, outY, outSize, outSize, ct, cb,
                    () -> openRecipe.accept(step.recipeId()), () -> PlanRecipeLookup.open(out, true));
            if (mx >= outX && mx < outX + outSize && my >= Math.max(ct, outY) && my < Math.min(cb, outY + outSize)) {
                hoveredStack = out;
                List<Component> tip = new ArrayList<>(Screen.getTooltipFromItem(Minecraft.getInstance(), out));
                tip.add(Component.translatable("rsi.plan.workspace.role_output", FluidTokenRenderer.compactQuantity(out, Math.max(1, out.getCount()))).withStyle(ChatFormatting.AQUA));
                tip.add(Component.translatable("rsi.plan.inspector.total_output", FluidTokenRenderer.compactQuantity(out, step.totalOutputCount())).withStyle(ChatFormatting.AQUA));
                hitLayer.addClippedTip(outX, outY, outSize, outSize, ct, cb, tip);
            }
        }
        return y + boxH;
    }

    private List<ConditionRow> buildStepNotes(PlanTreeNode t) {
        List<ConditionRow> notes = new ArrayList<>();
        if (t.prerequisiteBlocked && t.warnings.isEmpty()) notes.add(new ConditionRow("", text("blocked_reason_generic").getString(), Severity.ERROR, Color.ERROR, t));
        for (Component w : t.warnings) {
            String v = cleanMessage(w);
            if (!v.isEmpty()) { Severity s = classifySeverity(w, t.prerequisiteBlocked, Set.of()); notes.add(new ConditionRow("", v, s, colorFor(s), t)); }
        }
        if (t.parallelPlan != null) {
            ParallelPlan pp = t.parallelPlan;
            List<String> parts = new ArrayList<>();
            if (pp.workerCount() > 1) parts.add(text("parallel_multi", pp.workerCount(), pp.shareSummary()).getString());
            else if (pp.totalOperations() > 1) parts.add(text("parallel_single", pp.totalOperations()).getString());
            if (pp.fuelItems() > 0) parts.add(text("parallel_fuel", pp.fuelItems()).getString());
            if (pp.catalystItems() > 0) parts.add(text("parallel_catalyst", pp.catalystItems()).getString());
            if (pp.durabilityItems() > 0) parts.add(text("parallel_tool", pp.durabilityItems()).getString());
            if (!parts.isEmpty()) notes.add(new ConditionRow("", String.join(" · ", parts), Severity.INFO, Color.ACCENT, t));
            if (pp.limitedBy() != null && !pp.limitedBy().isBlank()) {
                String lt = PlanMachineLabels.formatParallelLimit(pp.limitedBy());
                if (!lt.isEmpty()) {
                    boolean warn = !"rsi.plan.parallel.limit.single_machine".equals(pp.limitedBy());
                    notes.add(new ConditionRow("", lt, warn ? Severity.WARNING : Severity.INFO, warn ? Color.WARNING : Color.MUTED, t));
                }
            }
        }
        for (Component h : t.hints) { String v = cleanMessage(h); if (!v.isEmpty()) notes.add(new ConditionRow("", v, Severity.INFO, Color.ACCENT, t)); }
        notes.sort(Comparator.comparingInt(r -> r.severity().ordinal()));
        return notes;
    }

    // ── Detail Subpages: Variant Picker & Recipe Picker ─────────

    private void renderDetailSubpage(GuiGraphics g, int x, int y, int w, int h, int mx, int my) {
        int pad = compact ? 6 : 8, ix = x + pad, iw = Math.max(1, w - pad * 2), top = y + 6;
        Runnable backFn = () -> { variants = false; recipePage = false; recipes.clearSearch(); resetSearch(); };
        var backTip = PlanTooltips.action("rsi.plan.tooltip.back_step_title", "rsi.plan.tooltip.back_step_body", "rsi.plan.tooltip.shortcut_esc");
        if (!variants) {
            String fl = Component.translatable("rsi.plan.recipe_picker.forget").getString();
            int fw = Math.min(Math.max(32, font.width(fl) + 12), Math.max(48, iw * 2 / 5)), bw = Math.max(20, iw - fw - 4);
            boolean canForget = recipes.canForgetPreference() && !waiting.getAsBoolean();
            drawBtn(g, text("back_step").getString(), ix, top, bw, 18, false, true, mx, my, backFn, null, y, y + h);
            hitLayer.addClippedTip(ix, top, bw, 18, y, y + h, backTip);
            drawBtn(g, fl, ix + bw + 4, top, fw, 18, false, canForget, mx, my, recipes::forgetCurrentPreference, null, y, y + h);
            hitLayer.addClippedTip(ix + bw + 4, top, fw, 18, y, y + h, PlanTooltips.of(
                    PlanTooltips.title(canForget ? ChatFormatting.AQUA : ChatFormatting.GRAY, "rsi.plan.recipe_picker.forget"),
                    PlanTooltips.body(canForget ? "rsi.plan.tooltip.forget_preference" : "rsi.plan.tooltip.forget_preference_empty")));
        } else {
            drawBtn(g, text("back_step").getString(), ix, top, iw, 18, false, true, mx, my, backFn, null, y, y + h);
            hitLayer.addClippedTip(ix, top, iw, 18, y, y + h, backTip);
        }
        top += 22;
        // 回滚信息包含长依赖链时也要保留候选项入口。
        if (!previewFailure.isEmpty() && y + h - top >= 72) {
            drawBtn(g, "! " + cleanMessage(previewFailure.get(0)), ix, top, iw, 16, false, true, mx, my,
                    this::showOrderConfigAndExpandTips, null, y, y + h);
            hitLayer.addClippedTip(ix, top, iw, 16, y, y + h, previewFailure);
            top += 19;
        }

        if (variants) {
            int clear = search.getValue().isEmpty() ? 0 : 17;
            variantSearchBounds = new Rect(ix, top, iw - clear, 18);
            PlanUiDraw.well(g, ix, top, iw, 18);
            search.setPosition(ix + 6, PlanUiDraw.textCenterY(font, top, 18));
            if (clear > 0) {
                int cx = ix + iw - clear;
                drawBtn(g, "×", cx, top, clear, 18, false, true, mx, my,
                        () -> { search.setValue(""); search.setFocused(true); }, null, y, y + h);
                hitLayer.addClippedTip(cx, top, clear, 18, y, y + h, List.of(Component.translatable("rsi.plan.inspector.clear_filter")));
            }
            search.setWidth(Math.max(10, iw - 12 - clear)); search.setTextColor(Color.TEXT.value());
            search.visible = search.active = true; search.render(g, mx, my, 0);
            int lt = top + 22, lb = y + h - 4, rh = VARIANT_HEIGHT;
            variantViewport = Math.max(1, lb - lt);
            variantScroll.setExtent(matchingVariants.size() * VARIANT_STRIDE, variantViewport);
            g.enableScissor(x + 1, lt, x + w - 1, lb);
            try {
                if (matchingVariants.isEmpty()) {
                    chrome.label(g, inspector("no_match"), ix + 3, lt + 5, iw - 6, Color.MUTED);
                }
                int first = variantScroll.firstVisibleRow(VARIANT_STRIDE);
                int end = variantScroll.lastVisibleRow(VARIANT_STRIDE, variantViewport, matchingVariants.size());
                for (int i = first; i < end; i++) {
                    VariantRow row = matchingVariants.get(i);
                    int ry = lt + i * VARIANT_STRIDE - variantScroll.offset();
                    boolean hov = mx >= ix && mx < ix + iw - 4 && my >= Math.max(ry, lt) && my < Math.min(ry + rh, lb);
                    if (hov) hoveredStack = row.stack();
                    boolean cursor = search.isFocused() && variantIndex == i;
                    PlanUiDraw.card(g, ix, ry, iw - 4, rh, (hov || cursor ? Color.HOVER : Color.SURFACE).value(),
                            (cursor ? Color.ACCENT : Color.BORDER).value(), row.color() == Color.ACCENT ? Color.ACCENT.value() : 0);
                    int tx = ix + 5;
                    if (!row.stack().isEmpty()) {
                        PlanUiDraw.slot(g, ix + 4, ry + 4, 20, 20);
                        FluidTokenRenderer.render(g, row.stack(), ix + 6, ry + 6);
                        tx = ix + 28;
                    }
                    chrome.label(g, row.title(), tx, ry + 4, iw - 8 - (tx - ix), row.color());
                    var stock = row.stack().isEmpty() ? null : plan.materials().get(IngredientKey.of(row.stack()));
                    String detail = stock == null || stock.available() < 0 ? row.detail() :
                            Component.translatable("rsi.plan.workspace.label_stock").getString() + " " + PlanMachineLabels.formatQuantity(row.stack(), stock.available());
                    chrome.label(g, detail, tx, ry + 16, iw - 8 - (tx - ix), Color.MUTED);
                    hitLayer.addClippedAction(ix, ry, iw - 4, rh, lt, lb, () -> { if (!waiting.getAsBoolean()) onMaterial.accept(node, row.stack()); }, null);
                    if (!row.stack().isEmpty()) hitLayer.addClippedItemTip(ix, ry, iw - 4, rh, lt, lb, row.stack(), List.of());
                    else hitLayer.addClippedTip(ix, ry, iw - 4, rh, lt, lb, PlanTooltips.action("rsi.plan.tooltip.auto_material_title", "rsi.plan.details.material_scope"));
                }
            } finally { g.disableScissor(); }
            drawRail(g, variantScroll, x + w - 4, lt, Math.max(1, lb - lt));
        } else if (node.containsCycle()) {
            int ly = top + 4;
            for (String l : UiDraw.wrap(font, text("cycle").getString(), iw)) {
                if (ly + font.lineHeight > y + h) break;
                g.drawString(font, l, ix, ly, Color.ERROR.value(), false);
                ly += font.lineHeight + 2;
            }
        } else {
            recipeVisible = true;
            recipes.layoutEmbedded(x + 2, top, Math.max(1, w - 4), Math.max(1, y + h - top - 3));
            recipes.render(g, mx, my);
        }
    }

    // ── Input Routing ───────────────────────────────────────────

    public boolean mouseClicked(double x, double y, int button) {
        if (!contains(x, y)) { releaseFocus(); return false; }
        keyboardFocus = true;
        if (button == 0 && grabScrollbar(x, y)) return true;
        if (search.visible && button == 0 && ((variantSearchBounds != null && variantSearchBounds.contains(x, y)) || search.mouseClicked(x, y, button))) {
            search.setFocused(true); search.mouseClicked(x, y, button); recipes.searchBox().setFocused(false); return true;
        }
        search.setFocused(false);
        if (recipeVisible && recipes.contains(x, y)) { if (!waiting.getAsBoolean()) recipes.mouseClicked(x, y, button); return true; }
        hitLayer.mouseClicked(x, y, button);
        return true;
    }

    public boolean mouseScrolled(double x, double y, double delta) {
        if (!contains(x, y)) return false;
        if (conditions) { conditionScroll.wheel(delta, 24); return true; }
        if (mode == Mode.SUMMARY) { summary.wheel(delta); return true; }
        if (recipeVisible && recipes.contains(x, y)) return recipes.mouseScrolled(x, y, delta);
        if (variants) {
            variantScroll.wheel(delta, VARIANT_STRIDE);
            keepVariantCursorVisible();
        } else mainScroll.wheel(delta, 28);
        return true;
    }

    private void keepVariantCursorVisible() {
        int first = variantScroll.firstVisibleRow(VARIANT_STRIDE);
        int last = variantScroll.lastVisibleRow(VARIANT_STRIDE, variantViewport, matchingVariants.size()) - 1;
        variantIndex = Math.max(first, Math.min(variantIndex, last));
    }

    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (conditions) { toggleConditions(); return true; }
            if (mode != Mode.DETAIL) return false;
            if (variants || recipePage) { variants = false; recipePage = false; recipes.clearSearch(); resetSearch(); }
            else backAction.run();
            return true;
        }
        boolean enter = key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER;
        // 草稿状态按回车只会触发重算不会下单；其他计划查看条件页时继续拦截回车。
        if (conditions) return enter && (plan == null || !plan.outcome().incomplete());
        if (!keyboardFocus) return enter && (variants || recipePage);
        if (variants && search.isFocused()) {
            if (enter) {
                if (!waiting.getAsBoolean() && variantIndex < matchingVariants.size()) {
                    onMaterial.accept(node, matchingVariants.get(variantIndex).stack());
                }
                return true;
            }
            int page = Math.max(1, variantViewport / VARIANT_STRIDE);
            int delta = switch (key) {
                case GLFW.GLFW_KEY_UP -> -1;
                case GLFW.GLFW_KEY_DOWN -> 1;
                case GLFW.GLFW_KEY_PAGE_DOWN -> page;
                case GLFW.GLFW_KEY_PAGE_UP -> -page;
                default -> 0;
            };
            if (delta != 0) {
                variantIndex = Math.max(0, Math.min(matchingVariants.size() - 1, variantIndex + delta));
                variantScroll.ensureVisible(variantIndex * VARIANT_STRIDE, VARIANT_HEIGHT, variantViewport);
            } else search.keyPressed(key, scan, mods);
            return true;
        }
        if (recipePage) {
            if (!waiting.getAsBoolean()) recipes.keyPressed(key, scan, mods);
            return true;
        }
        return variants && enter;
    }

    public boolean charTyped(char ch, int mods) {
        if (!keyboardFocus || conditions) return false;
        if (search.visible && search.isFocused()) return search.charTyped(ch, mods);
        return recipeVisible && recipes.charTyped(ch, mods);
    }

    // ── Drawing Helpers ─────────────────────────────────────────

    private void navigateStep(int delta) {
        if (stepNodes.isEmpty()) return;
        int index = currentStepIndex;
        if (index < 0 && delta < 0) index = 0;
        inspect(stepNodes.get(Math.floorMod(index + delta, stepNodes.size())));
    }

    private void drawBtn(GuiGraphics g, String label, int x, int y, int w, int h, boolean sel, boolean en,
                         int mx, int my, @Nullable Runnable click, @Nullable Runnable rClick, int ct, int cb) {
        if (y + h <= ct || y >= cb) return;
        boolean hov = en && mx >= x && mx < x + w && my >= Math.max(y, ct) && my < Math.min(y + h, cb);
        PlanUiDraw.bevelButton(g, x, y, w, h, (sel ? Color.SELECTED : hov ? Color.HOVER : Color.BUTTON).value(),
                (sel || hov ? Color.ACTIVE_BORDER : Color.BORDER).value(), sel);
        if (en) hitLayer.addClippedAction(x, y, w, h, ct, cb, click, rClick);
        int color = (!en ? Color.DISABLED : sel ? Color.ACCENT : Color.TEXT).value();
        if (PlanUiConfig.renderingMoonlight() || "★".equals(label)) {
            PlanControlIcon icon = switch (label) {
                case "‹" -> PlanControlIcon.BACK;
                case "›" -> PlanControlIcon.NEXT;
                case "★" -> PlanControlIcon.STAR;
                default -> null;
            };
            if (icon != null) {
                icon.paint(g, x + w / 2, y + h / 2, 10, color);
                return;
            }
        }
        String t = chrome.fit(label, w - 4);
        g.drawString(font, t, x + (w - font.width(t)) / 2, PlanUiDraw.textCenterY(font, y, h), color, false);
    }

    private void drawConditionsLink(GuiGraphics g, int x, int y, int w, int h, int count, Color col,
                                    int mx, int my, Runnable click, int ct, int cb) {
        boolean vis = y + h > ct && y < cb, hov = vis && mx >= x && mx < x + w && my >= Math.max(y, ct) && my < Math.min(y + h, cb);
        if (hov) g.fill(x - 1, y, x + w, y + h, PlanUiDraw.withAlpha(Color.HOVER.value(), 0xB0));
        int ty = PlanUiDraw.textCenterY(font, y, h);
        String prefix = (tipsExpanded ? "− " : "+ ") + inspector("alerts"), sep = " · ";
        Component num = Component.literal(String.valueOf(count)).withStyle(ChatFormatting.BOLD);
        String fp = chrome.fit(prefix, Math.max(10, w - font.width(sep) - font.width(num)));
        g.drawString(font, fp, x, ty, (hov ? Color.ACCENT : Color.TEXT).value(), false);
        int cx = x + font.width(fp);
        if (cx + font.width(sep) + font.width(num) <= x + w) {
            g.drawString(font, sep, cx, ty, Color.MUTED.value(), false);
            g.drawString(font, num, cx + font.width(sep), ty, col.value(), false);
        }
        if (vis) hitLayer.addClippedAction(x, y, w, h, ct, cb, click, null);
    }

    private int drawErrorBanner(GuiGraphics g, String message, int ix, int cy, int iw) {
        List<String> lines = UiDraw.wrap(font, message, Math.max(20, iw - 12));
        int bh = Math.max(18, 6 + lines.size() * (font.lineHeight + 1));
        PlanUiDraw.card(g, ix, cy, iw, bh, Color.ERROR_SURFACE.value(), Color.ERROR.value(), Color.ERROR.value());
        int ly = cy + 3;
        for (String l : lines) { g.drawString(font, l, ix + 6, ly, Color.ERROR.value(), false); ly += font.lineHeight + 1; }
        return cy + bh;
    }

    private int drawWrappedCard(GuiGraphics g, int ix, int cy, int iw, String title, String body, int fill, int border, Color titleColor, int bodyColor) {
        List<String> lines = UiDraw.wrap(font, body, Math.max(20, iw - 14));
        int rh = 14 + lines.size() * (font.lineHeight + 1);
        if (PlanUiConfig.renderingMoonlight()) PlanSurface.button(g, ix, cy, iw, rh, fill,
                PlanUiDraw.blend(Color.BORDER.value(), border, .4f));
        else PlanUiDraw.card(g, ix, cy, iw, rh, fill, border, titleColor.value());
        chrome.label(g, title, ix + 6, cy + 3, iw - 10, titleColor);
        int ly = cy + 13;
        for (String l : lines) { g.drawString(font, l, ix + 6, ly, bodyColor, false); ly += font.lineHeight + 1; }
        return cy + rh;
    }

    @Nullable
    private static PlanTreeNode matchingChild(PlanTreeNode parent, ItemStack stack, DemandRole role) {
        if (stack.isEmpty()) return null;
        for (PlanTreeNode child : parent.children) {
            if (child.demandRole == role && ItemStack.isSameItemSameTags(PlanRecipeLookup.displayedStack(child), stack)) return child;
        }
        return null;
    }

    private void drawSlotOverlay(GuiGraphics g, long quantity, int rightX, int y) {
        String text = PlanMachineLabels.formatCompact(quantity);
        int width = Math.max(1, font.width(text));
        float scale = Math.min(1f, 18f / width);
        g.pose().pushPose();
        g.pose().translate(rightX, y, 200);
        g.pose().scale(scale, scale, 1);
        g.drawString(font, text, -width, 0, 0xFFFFFFFF, true);
        g.pose().popPose();
    }

    private void resetSearch() { variantScroll.reset(); search.setValue(""); search.setFocused(false); recipes.searchBox().setFocused(false); }

    private static String inspector(String key, Object... args) { return Component.translatable("rsi.plan.inspector." + key, args).getString(); }
    private static Component text(String key, Object... args) { return Component.translatable("rsi.plan.details." + key, args); }
}

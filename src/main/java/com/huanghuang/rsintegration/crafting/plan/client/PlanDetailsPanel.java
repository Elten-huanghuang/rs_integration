package com.huanghuang.rsintegration.crafting.plan.client;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.ParallelPlan;
import com.huanghuang.rsintegration.crafting.plan.PlanMaterialBill;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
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
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * 右侧固定宽操作/详情栏（严格双态，对齐 mc_ui.html）：
 * <ul>
 *   <li>状态 A（默认下单配置）：制作数量（−/输入/+/▾ + 快捷步进 + 可做估算）、紧凑配置项（制作模式/输出去向/材料来源/目标机器+打开）、预计余产物深凹托盘、条件与提示折叠区 + 重检。</li>
 *   <li>状态 B（节点详情）：返回下单配置、缺料原料直跳上游可换路步骤、统一深凹槽位原生配方预览器、候选配方切换与选材锁定。</li>
 * </ul>
 */
public final class PlanDetailsPanel {
    private enum Mode { SUMMARY, DETAIL }

    public interface MachineControl {
        MachineSelectionMode mode();
        int selectedIndex();
        void selectMode(MachineSelectionMode mode);
        void selectCandidate(int index);
        void openTarget();
    }

    public record OrderControls(
            boolean showQuantity,
            int currentRepeat,
            long maxCraftable,
            @Nullable EditBox repeatCountBox,
            Runnable decQty,
            Runnable incQty,
            IntConsumer applyOffset,
            Runnable applyMax,
            Runnable focusRepeatBox,
            Runnable openQtyPopover,
            boolean qtyPopoverOpen,
            boolean showModeAndDest,
            String modeLabel,
            boolean prepareMode,
            Runnable toggleMode,
            String destLabel,
            boolean destToPlayer,
            Runnable toggleDest,
            Runnable cycleStorage,
            boolean canCycleStorage,
            boolean showSourcesAndMachines,
            String sourcesSummary,
            boolean sourcesOpen,
            Runnable toggleSources,
            String machineSummary,
            int readyMachines,
            int totalMachines,
            boolean machinesOpen,
            boolean canOpenMachineGui,
            Runnable toggleMachines,
            Runnable openMachineGui
    ) {}

    public record Bounds(int x, int y, int width, int height) {
        public boolean contains(double mx, double my) {
            return mx >= x && mx < x + width && my >= y && my < y + height;
        }
    }

    private enum Severity { ERROR, WARNING, INFO }
    private record ConditionRow(String title, String detail, Severity severity, Color color, @Nullable PlanTreeNode target) {}
    private record ConsumerEntry(PlanTreeNode stepNode, long amountUsed, String machineLabel, boolean hasAlt) {}
    private record VariantRow(ItemStack stack, String title, String detail, Color color) {}
    private record Action(Rect bounds, @Nullable Runnable leftClick, @Nullable Runnable rightClick) {}
    private record HoverTip(Rect bounds, List<Component> lines, @Nullable ItemStack item) {}

    private final Font font;
    private final PlanWorkspaceChrome chrome;
    private final RecipeCandidatePanel recipes;
    @Nullable
    private final RecipePreviewRenderer recipePreview;
    private final Function<PlanTreeNode, PlanTreeNode> candidateContext;
    private final BiConsumer<PlanTreeNode, ItemStack> onMaterial;
    private final Consumer<PlanTreeNode> onLocateInTree;
    private final BiConsumer<ItemStack, Long> onBookmark;
    private final Runnable bookmarkAll;
    private final BooleanSupplier waiting;
    private final Runnable recheck;
    private final Consumer<ResourceLocation> openRecipe;
    private final EditBox search;
    private final List<Action> actions = new ArrayList<>();
    private final List<HoverTip> hoverTips = new ArrayList<>();

    private PlanResponse plan;
    private PlanTreeNode root;
    @Nullable
    private PlanTreeNode node;
    @Nullable
    private PlanNodeSelection selection;
    private boolean selectedWasStep;
    private Bounds bounds;
    private boolean compact;
    private Mode mode = Mode.SUMMARY;
    private boolean variants;
    private boolean recipePage;
    private boolean tipsExpanded = true;
    private boolean scrollToConditionsPending;
    private boolean keyboardFocus;
    private boolean recipeVisible;
    private int scroll, maxScroll;
    private int variantScroll, variantMaxScroll;

    @Nullable
    private Rect qtyControlArea;
    @Nullable
    private Rect repeatInputArea;
    @Nullable
    private Rect qtyPopoverAnchor;
    @Nullable
    private Rect sourcesPopoverAnchor;
    @Nullable
    private Rect machinesPopoverAnchor;
    @Nullable
    private Rect variantSearchBounds;

    private List<ConditionRow> conditionRows = List.of();
    private List<PlanTreeNode> stepNodes = List.of();
    private List<VariantRow> variantRows = List.of();
    private List<Component> previewFailure = List.of();
    private List<Component> unitemizedShortages = List.of();
    private boolean hasBookmarkableShortage;
    private int shortageItemCount;
    private final Map<IngredientKey, List<ConsumerEntry>> consumersByKey = new HashMap<>();
    @Nullable
    private Supplier<OrderControls> orderControlsSupplier;
    @Nullable
    private Consumer<PlanTreeNode> onFocusTreeNode;

    public PlanDetailsPanel(Font font, RecipeCandidatePanel recipes,
                            @Nullable RecipePreviewRenderer recipePreview,
                            Function<PlanTreeNode, PlanTreeNode> candidateContext,
                            BiConsumer<PlanTreeNode, ItemStack> onMaterial,
                            Consumer<PlanTreeNode> onLocateInTree,
                            BiConsumer<ItemStack, Long> onBookmark,
                            Runnable bookmarkAll, BooleanSupplier waiting,
                            Runnable recheck, Consumer<ResourceLocation> openRecipe,
                            MachineControl machines) {
        this.font = font;
        this.chrome = new PlanWorkspaceChrome(font);
        this.recipes = recipes;
        this.recipePreview = recipePreview;
        this.candidateContext = candidateContext;
        this.onMaterial = onMaterial;
        this.onLocateInTree = onLocateInTree;
        this.onBookmark = onBookmark;
        this.bookmarkAll = bookmarkAll;
        this.waiting = waiting;
        this.recheck = recheck;
        this.openRecipe = openRecipe;
        search = new PlanFlatEditBox(font, 0, 0, 100, 14, text("search"));
        search.setHint(text("search"));
        search.setMaxLength(100);
        search.setBordered(false);
        search.setResponder(value -> variantScroll = 0);
        search.visible = search.active = false;
    }

    public void setOrderControlsSupplier(@Nullable Supplier<OrderControls> supplier) {
        this.orderControlsSupplier = supplier;
    }

    public void setFocusTreeNode(@Nullable Consumer<PlanTreeNode> onFocusTreeNode) {
        this.onFocusTreeNode = onFocusTreeNode;
    }

    /** 保留静态签名供 PlanOutcomeAndDiagnosticTest 直接验证。 */
    static Component shortageTitle(PlanOutcome outcome, boolean unitemized, int count, boolean compact) {
        if (outcome.incomplete()) return count > 0 ? text("draft_gaps", count) : text("no_draft_gaps");
        if (unitemized) return text("shortage_detected");
        return compact ? text("shortages", count) : Component.translatable("rsi.plan.workspace.shortage_status", count);
    }

    Component shortageTitle(boolean compact) {
        return shortageTitle(plan.outcome(), !unitemizedShortages.isEmpty(), shortageCount(), compact);
    }

    public int shortageCount() { return shortageItemCount; }
    public int conditionCount() { return conditionRows.size() + unitemizedShortages.size(); }
    public int errorConditionCount() {
        int count = unitemizedShortages.size();
        for (ConditionRow row : conditionRows) if (row.severity() == Severity.ERROR) count++;
        return count;
    }
    public int warningConditionCount() {
        int count = 0;
        for (ConditionRow row : conditionRows) if (row.severity() == Severity.WARNING) count++;
        return count;
    }
    public int actionableConditionCount() { return errorConditionCount() + warningConditionCount(); }
    public boolean hasErrorCondition() { return errorConditionCount() > 0; }
    public boolean hasWarningCondition() { return warningConditionCount() > 0; }
    public void layout(Rect rect) { layout(rect, rect.width() < 215); }
    public void layout(Rect rect, boolean compact) {
        this.bounds = new Bounds(rect.x(), rect.y(), rect.width(), rect.height());
        this.compact = compact;
    }
    public EditBox searchBox() { return search; }
    public boolean isOpen() { return bounds != null; }
    public boolean isShowingDetail() { return mode == Mode.DETAIL && node != null; }
    @Nullable
    public PlanTreeNode selectedNode() { return mode == Mode.DETAIL ? node : null; }
    public boolean contains(double x, double y) { return bounds != null && bounds.contains(x, y); }
    @Nullable public Rect qtyControlArea() { return qtyControlArea; }
    @Nullable public Rect repeatInputArea() { return repeatInputArea; }
    @Nullable public Rect qtyPopoverAnchor() { return qtyPopoverAnchor; }
    @Nullable public Rect sourcesPopoverAnchor() { return sourcesPopoverAnchor; }
    @Nullable public Rect machinesPopoverAnchor() { return machinesPopoverAnchor; }

    public void showSummary() {
        mode = Mode.SUMMARY;
        variants = false;
        recipePage = false;
        scroll = 0;
        recipes.clearSearch();
        resetSearch();
    }

    public void showOrderConfigAndExpandTips() {
        mode = Mode.SUMMARY;
        variants = false;
        recipePage = false;
        tipsExpanded = true;
        scrollToConditionsPending = true;
        recipes.clearSearch();
        resetSearch();
    }

    public void open(@Nullable PlanTreeNode selected) {
        if (selected == null) {
            showSummary();
            return;
        }
        node = selected;
        selection = PlanNodeSelection.capture(root, selected);
        selectedWasStep = selected.step != null && !selected.referenceOnly;
        mode = Mode.DETAIL;
        variants = false;
        recipePage = false;
        scroll = 0;
        resetSearch();
        bindRecipes();
    }

    public void openRecipesFor(@Nullable PlanTreeNode selected) {
        open(selected);
        if (node != null && !node.containsCycle()) {
            recipePage = true;
            bindRecipes();
        }
    }

    public void locate(PlanTreeNode selected) {
        if (selected == null) return;
        if (node == selected && mode == Mode.DETAIL) return;
        node = selected;
        selection = PlanNodeSelection.capture(root, selected);
        selectedWasStep = selected.step != null && !selected.referenceOnly;
        mode = Mode.DETAIL;
        variants = false;
        recipePage = false;
        scroll = 0;
        bindRecipes();
    }

    public void update(PlanResponse plan, PlanResponse preview, PlanTreeNode root, List<Component> warnings) {
        this.plan = plan;
        this.root = root;
        previewFailure = List.of();
        unitemizedShortages = MissingMaterialBookmarkList.unitemizedShortages(preview);
        if (selection != null) {
            node = selection.resolve(root, selectedWasStep);
            selection = PlanNodeSelection.capture(root, node);
            selectedWasStep = node.step != null && !node.referenceOnly;
        } else {
            node = root;
            selectedWasStep = node != null && node.step != null && !node.referenceOnly;
        }
        rebuildIndexes(warnings);
        if (mode == Mode.DETAIL && node != null) {
            // bindRecipes() 内部已按同一产物键无损保留筛选词和滚动位置，
            // 不能再调用 searchBox().setValue(...) 触发 responder 把 cardScroll 清零。
            bindRecipes();
        }
    }

    public void updateInventory(PlanResponse plan) {
        this.plan = plan;
        rebuildBlockers();
    }

    public void showPreviewFailure(List<Component> messages) {
        List<Component> filtered = filterPreviewFailures(messages);
        previewFailure = filtered.isEmpty() ? List.of(text("switch_failed")) : filtered;
        List<ConditionRow> updated = new ArrayList<>(conditionRows);
        Set<String> existing = new HashSet<>();
        for (ConditionRow row : updated) existing.add(row.detail());
        for (Component msg : previewFailure) {
            String detail = cleanMessage(msg);
            if (detail.isEmpty() || !existing.add(detail)) continue;
            updated.add(0, new ConditionRow(text("switch_failed_title").getString(),
                    detail, Severity.ERROR, Color.ERROR, node));
        }
        conditionRows = List.copyOf(updated);
    }

    private static List<Component> filterPreviewFailures(List<Component> messages) {
        if (messages == null || messages.isEmpty()) return List.of();
        boolean hasSpecificCycle = messages.stream().anyMatch(PlanDetailsPanel::isSpecificCycleWarning);
        List<Component> out = new ArrayList<>(messages.size());
        Set<String> seen = new HashSet<>();
        for (Component msg : messages) {
            if (hasSpecificCycle && isGenericCycleWarning(msg)) continue;
            String cleaned = cleanMessage(msg);
            if (!cleaned.isEmpty() && seen.add(cleaned)) out.add(msg);
        }
        return List.copyOf(out);
    }

    public void expectMaterial(ItemStack material) {
        if (!material.isEmpty() && selection != null) {
            selection = selection.withMaterial(IngredientKey.of(material));
        }
        variants = false;
        resetSearch();
    }

    public void releaseFocus() {
        keyboardFocus = false;
        search.setFocused(false);
        recipes.searchBox().setFocused(false);
    }

    public void tick() {
        if (search.visible) search.tick();
        if (recipeVisible) recipes.tick();
    }

    private void bindRecipes() {
        if (node == null) return;
        rebuildVariantRows();
        PlanTreeNode context = candidateContext.apply(node);
        Set<String> machines = plan.boundMachineTypes() == null ? Set.of() : plan.boundMachineTypes();
        if (recipePage) recipes.open(context == null ? node : context, machines);
        else recipes.bind(context == null ? node : context, machines);
    }

    private void rebuildVariantRows() {
        if (node == null) { variantRows = List.of(); return; }
        List<VariantRow> list = new ArrayList<>();
        list.add(new VariantRow(ItemStack.EMPTY, text("auto_material").getString(),
                text("material_scope").getString(), Color.MUTED));
        for (ItemStack option : node.materialOptions) {
            boolean current = ItemStack.isSameItemSameTags(option, node.displayStack);
            list.add(new VariantRow(option, option.getHoverName().getString(),
                    BuiltInRegistries.ITEM.getKey(option.getItem()).toString(),
                    current ? Color.ACCENT : Color.TEXT));
        }
        variantRows = List.copyOf(list);
    }

    private void rebuildIndexes(List<Component> warnings) {
        rebuildBlockers();

        List<PlanTreeNode> allNodes = new ArrayList<>();
        consumersByKey.clear();
        collectTree(root, null, allNodes);

        List<PlanTreeNode> steps = new ArrayList<>();
        List<ConditionRow> conds = new ArrayList<>();
        Set<String> attachedWarnings = new HashSet<>();
        Set<String> seenIssues = new HashSet<>();
        boolean hasSpecificCycle = false;

        // 已在 unitemizedShortages 单独标红展示的条目不再重复进入 conditionRows（避免 cooler.fuel_shortage 红黄双卡）。
        for (Component shortage : unitemizedShortages) {
            String val = cleanMessage(shortage);
            if (!val.isEmpty()) attachedWarnings.add(val);
        }

        Set<String> diagnosticErrorTexts = new HashSet<>();
        if (plan != null && plan.diagnostics() != null) {
            for (IntegrationDiagnostic diagnostic : plan.diagnostics()) {
                if (diagnostic.severity() == IntegrationDiagnostic.Severity.ERROR) {
                    String val = cleanMessage(diagnostic.clientMessage());
                    if (!val.isEmpty()) diagnosticErrorTexts.add(val);
                }
            }
        }

        for (PlanTreeNode current : allNodes) {
            String name = current.displayStack.getHoverName().getString();
            if (current.step != null && !current.referenceOnly) {
                steps.add(current);
            }
            String nodeKey = current.step == null ? current.key.toString() : current.step.recipeId().toString();
            for (Component warning : current.warnings) {
                if (isSpecificCycleWarning(warning)) hasSpecificCycle = true;
                String val = cleanMessage(warning);
                if (val.isEmpty()) continue;
                attachedWarnings.add(val);
                if (seenIssues.add(nodeKey + "|" + val)) {
                    Severity sev = classifySeverity(warning, current.prerequisiteBlocked, diagnosticErrorTexts);
                    conds.add(new ConditionRow(name, val, sev, colorFor(sev), current));
                }
            }
            // 仅当受阻节点没有具体原因时，才补一条通用说明，避免套娃“不满足执行条件 · 查看原因”。
            if (current.prerequisiteBlocked && current.warnings.isEmpty()) {
                String val = text("blocked_reason_generic").getString();
                if (seenIssues.add(nodeKey + "|" + val)) {
                    conds.add(new ConditionRow(name, val, Severity.ERROR, Color.ERROR, current));
                }
            }
            // 静态使用须知（余烬机器说明、变体单槽限制）留在对应步骤详情中展示，不刷屏全局「条件与提示」。
            for (Component hint : current.hints) {
                String val = cleanMessage(hint);
                if (!val.isEmpty()) attachedWarnings.add(val);
            }
            // 并行估算移出全局列表；仅在缺少燃料或需要推断炼金配方时给出一条有效提醒。
            if (current.parallelPlan != null && isGlobalParallelWarning(current.parallelPlan.limitedBy())) {
                String val = PlanRenderEngine.formatParallelLimit(current.parallelPlan.limitedBy());
                if (!val.isEmpty() && seenIssues.add(nodeKey + "|" + val)) {
                    attachedWarnings.add(val);
                    conds.add(new ConditionRow(name, val, Severity.WARNING, Color.WARNING, current));
                }
            }
        }
        for (Component warning : warnings) {
            if (isSpecificCycleWarning(warning)) hasSpecificCycle = true;
        }
        for (Component warning : warnings) {
            if (isRedundantGlobalWarning(warning)) continue;
            if (hasSpecificCycle && isGenericCycleWarning(warning)) continue;
            String val = cleanMessage(warning);
            if (val.isEmpty() || !attachedWarnings.add(val)) continue;
            Severity sev = classifySeverity(warning, false, diagnosticErrorTexts);
            PlanTreeNode jumpTarget = isAnyCycleWarning(warning) ? findCycleTarget(allNodes) : null;
            String title = jumpTarget != null
                    ? jumpTarget.displayStack.getHoverName().getString() : severityTitle(sev);
            conds.add(new ConditionRow(title, val, sev, colorFor(sev), jumpTarget));
        }
        plan.stepIssues().forEach((recipe, issue) -> {
            if (allNodes.stream().anyMatch(n -> n.step != null && n.step.recipeId().equals(recipe))) return;
            String title = resolveStepIssueTitle(recipe);
            for (Component warning : issue.warnings()) {
                String val = cleanMessage(warning);
                if (val.isEmpty()) continue;
                Severity sev = classifySeverity(warning, issue.blocked(), diagnosticErrorTexts);
                PlanTreeNode jumpTarget = isAnyCycleWarning(warning) ? findCycleTarget(allNodes) : null;
                if (seenIssues.add(recipe + "|" + val)) {
                    conds.add(new ConditionRow(title, val, sev, colorFor(sev), jumpTarget));
                }
            }
            if (issue.blocked() && issue.warnings().isEmpty()) {
                String val = text("blocked_reason_generic").getString();
                if (seenIssues.add(recipe + "|" + val)) {
                    conds.add(new ConditionRow(title, val, Severity.ERROR, Color.ERROR, null));
                }
            }
        });

        conds.sort(Comparator.comparingInt(row -> row.severity().ordinal()));
        stepNodes = List.copyOf(steps);
        conditionRows = List.copyOf(conds);
    }

    private static boolean isSpecificCycleWarning(Component msg) {
        if (msg.getContents() instanceof TranslatableContents tc) {
            return "rsi.plan.failure.cyclic_dependency_chain".equals(tc.getKey())
                    || "rsi.plan.failure.cyclic_dependency_item".equals(tc.getKey());
        }
        return false;
    }

    private static boolean isGenericCycleWarning(Component msg) {
        return msg.getContents() instanceof TranslatableContents tc
                && "rsi.plan.failure.cyclic_dependency".equals(tc.getKey());
    }

    private static boolean isAnyCycleWarning(Component msg) {
        return isSpecificCycleWarning(msg) || isGenericCycleWarning(msg);
    }

    @Nullable
    private PlanTreeNode findCycleTarget(List<PlanTreeNode> allNodes) {
        // 1. 优先定位显式循环回边节点（node.cycle == true）
        for (PlanTreeNode n : allNodes) {
            if (n.cycle) return n;
        }
        // 2. 其次定位循环停滞处的最深未满足边界节点（便于查看其替代配方或上游换路）
        PlanTreeNode deepestUnresolved = null;
        for (PlanTreeNode n : allNodes) {
            if (n.depth > 0 && (n.unresolved > 0 || n.missingCount > 0)) {
                if (deepestUnresolved == null || n.depth > deepestUnresolved.depth) {
                    deepestUnresolved = n;
                }
            }
        }
        if (deepestUnresolved != null) return deepestUnresolved;
        // 3. 兜底定位根节点
        return root;
    }

    private boolean isRedundantGlobalWarning(Component warning) {
        if (warning.getContents() instanceof TranslatableContents tc) {
            String key = tc.getKey();
            // 缺料列表已在顶栏与物料总览清晰展示，不再在「条件与提示」重复堆一条“缺少合成所需材料”。
            if ("rsi.plan.failure.missing_materials".equals(key) && shortageItemCount > 0) return true;
            if ("rsi.plan.machine_single_variant".equals(key)) return true;
            if (key.startsWith("rsi.embers_machine.hint.")) return true;
        }
        return false;
    }

    private static boolean isGlobalParallelWarning(@Nullable String limitedBy) {
        return "rsi.plan.parallel.limit.fuel".equals(limitedBy)
                || "rsi.plan.parallel.limit.infer".equals(limitedBy);
    }

    private static Severity classifySeverity(Component msg, boolean blockedContext, Set<String> diagnosticErrorTexts) {
        String raw = msg.getString();
        TextColor styleColor = msg.getStyle().getColor();
        Integer red = ChatFormatting.RED.getColor();
        Integer gray = ChatFormatting.GRAY.getColor();
        Integer green = ChatFormatting.GREEN.getColor();
        Integer yellow = ChatFormatting.YELLOW.getColor();
        Integer gold = ChatFormatting.GOLD.getColor();
        if (raw.startsWith("§c") || (styleColor != null && red != null && styleColor.getValue() == red)) {
            return Severity.ERROR;
        }
        if (raw.startsWith("§7") || raw.startsWith("§a")
                || (styleColor != null && ((gray != null && styleColor.getValue() == gray)
                || (green != null && styleColor.getValue() == green)))) {
            return Severity.INFO;
        }
        if (raw.startsWith("§e") || raw.startsWith("§6")
                || (styleColor != null && ((yellow != null && styleColor.getValue() == yellow)
                || (gold != null && styleColor.getValue() == gold)))) {
            return Severity.WARNING;
        }
        if (msg.getContents() instanceof TranslatableContents tc) {
            String key = tc.getKey();
            if (key.startsWith("rsi.plan.failure.")
                    || key.startsWith("rsi.generic.error.")
                    || key.contains(".error.")
                    || key.equals("rsi.cooler.fuel_shortage")
                    || key.equals("rsi.fa.warn.tier_insufficient")
                    || key.startsWith("rsi.fa.warn.insufficient_")
                    || key.equals("rsi.fa.warn.essence_slot_empty")
                    || key.equals("rsi.goety.warn.no_ready_altar")
                    || key.equals("rsi.goety.warn.altar_candidate_unavailable")
                    || key.equals("rsi.goety.warn.totem_souls_insufficient")
                    || key.equals("rsi.goety.warn.bound_altar_invalid")
                    || key.equals("rsi.goety.warn.research_check_failed")
                    || key.equals("rsi.goety.warn.prerequisite_check_failed")) {
                return Severity.ERROR;
            }
            if (key.startsWith("rsi.embers_machine.hint.")
                    || key.equals("rsi.plan.machine_single_variant")
                    || key.equals("rsi.botania.warn.total_mana_required")
                    || key.equals("rsi.ars_nouveau.warn.total_source_required")
                    || key.equals("rsi.goety.warn.total_ritual_souls_required")
                    || key.equals("rsi.goety.warn.soul_plan")
                    || key.equals("rsi.goety.warn.total_totem_souls_required")
                    || key.equals("rsi.fa.warn.essence_required")
                    || key.equals("rsi.fa.warn.tier_required")
                    || key.startsWith("rsi.embers.info.")
                    || key.startsWith("rsi.plan.details.parallel")) {
                return Severity.INFO;
            }
        }
        String cleaned = cleanMessage(msg);
        if (diagnosticErrorTexts.contains(cleaned)) return Severity.ERROR;
        return blockedContext ? Severity.ERROR : Severity.WARNING;
    }

    private static Color colorFor(Severity severity) {
        return switch (severity) {
            case ERROR -> Color.ERROR;
            case WARNING -> Color.WARNING;
            case INFO -> Color.ACCENT;
        };
    }

    private static String severityTitle(Severity severity) {
        return switch (severity) {
            case ERROR -> text("condition_error_title").getString();
            case WARNING -> text("condition_warning_title").getString();
            case INFO -> text("condition_info_title").getString();
        };
    }

    private static String cleanMessage(Component msg) {
        String stripped = ChatFormatting.stripFormatting(msg.getString());
        if (stripped == null) return "";
        String trimmed = stripped.trim();
        while (trimmed.startsWith("⚠") || trimmed.startsWith("✔")) {
            trimmed = trimmed.substring(1).trim();
        }
        return trimmed;
    }

    private String resolveStepIssueTitle(ResourceLocation recipeId) {
        if (plan != null && plan.steps() != null) {
            for (PlanStep step : plan.steps()) {
                if (recipeId.equals(step.recipeId()) && !step.output().isEmpty()) {
                    return step.output().getHoverName().getString();
                }
            }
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

    private void collectTree(PlanTreeNode current, @Nullable PlanTreeNode parent, List<PlanTreeNode> out) {
        out.add(current);
        if (parent != null && parent.step != null && current.step == null) {
            List<ConsumerEntry> list = consumersByKey.computeIfAbsent(current.key, k -> new ArrayList<>());
            boolean merged = false;
            for (int i = 0; i < list.size(); i++) {
                ConsumerEntry existing = list.get(i);
                if (existing.stepNode() == parent) {
                    list.set(i, new ConsumerEntry(parent, existing.amountUsed() + current.amount,
                            existing.machineLabel(), existing.hasAlt()));
                    merged = true;
                    break;
                }
            }
            if (!merged) {
                String machine = resolveWorkstationName(parent.step);
                list.add(new ConsumerEntry(parent, current.amount, machine, parent.hasAlternatives()));
            }
        }
        for (PlanTreeNode child : current.children) {
            collectTree(child, current, out);
        }
    }

    private void rebuildBlockers() {
        if (plan.outcome().incomplete()) {
            hasBookmarkableShortage = false;
            shortageItemCount = PlanMaterialBill.draftGaps(plan).size();
        } else {
            List<MissingMaterialBookmarkList.TextEntry> entries = MissingMaterialBookmarkList.textEntries(plan);
            hasBookmarkableShortage = entries.stream().anyMatch(MissingMaterialBookmarkList.TextEntry::bookmarkable);
            shortageItemCount = entries.size() + unitemizedShortages.size();
        }
    }


    public void render(GuiGraphics g, int mouseX, int mouseY) {
        if (bounds == null) return;
        actions.clear();
        hoverTips.clear();
        recipeVisible = false;
        qtyControlArea = null;
        repeatInputArea = null;
        qtyPopoverAnchor = null;
        sourcesPopoverAnchor = null;
        machinesPopoverAnchor = null;
        variantSearchBounds = null;
        search.visible = search.active = false;
        recipes.searchBox().visible = recipes.searchBox().active = false;

        OrderControls ctrl = orderControlsSupplier == null ? null : orderControlsSupplier.get();
        if (ctrl != null && ctrl.repeatCountBox() != null) {
            ctrl.repeatCountBox().visible = false;
        }

        int x = bounds.x(), y = bounds.y(), w = bounds.width(), h = bounds.height();
        if (mode == Mode.DETAIL && node != null && (variants || recipePage)) {
            renderDetailSubpage(g, x, y, w, h, mouseX, mouseY);
        } else if (mode == Mode.DETAIL && node != null) {
            renderNodeDetail(g, x, y, w, h, mouseX, mouseY);
        } else {
            renderOrderConfig(g, x, y, w, h, mouseX, mouseY, ctrl);
        }
    }

    /** 在外层关闭所有裁剪后绘制检查器内的悬浮提示。 */
    public void renderTooltip(GuiGraphics g, int mouseX, int mouseY) {
        if (bounds == null || !bounds.contains(mouseX, mouseY)) return;
        if (recipeVisible && recipes.contains(mouseX, mouseY)) {
            recipes.renderEmbeddedTooltip(g, mouseX, mouseY);
            return;
        }
        for (int i = hoverTips.size() - 1; i >= 0; i--) {
            HoverTip tip = hoverTips.get(i);
            if (!tip.bounds().contains(mouseX, mouseY)) continue;
            if (tip.item() != null && !tip.item().isEmpty() && tip.lines().isEmpty()) {
                g.renderTooltip(font, tip.item(), mouseX, mouseY);
            } else if (!tip.lines().isEmpty()) {
                g.renderComponentTooltip(font, tip.lines(), mouseX, mouseY);
            }
            return;
        }
    }

    // ── 状态 A：默认下单配置（对齐 mc_ui.html 右栏） ───────────────

    private void renderOrderConfig(GuiGraphics g, int x, int y, int w, int h,
                                   int mouseX, int mouseY, @Nullable OrderControls ctrl) {
        int pad = compact ? 6 : 8;
        int innerX = x + pad;
        int innerW = Math.max(1, w - pad * 2);
        int clipTop = y + 2;
        int clipBottom = y + h - 2;
        int viewportH = Math.max(1, clipBottom - clipTop);

        g.enableScissor(x + 1, clipTop, x + w - 1, clipBottom);
        int curY = y + pad - scroll;
        int startY = curY;
        int condOffsetY = -1;
        try {
            // 1. 制作数量区（当前路线可做 N + −/输入框/+/▾ + ×1/+10/+64/MAX）
            if (ctrl != null && ctrl.showQuantity()) {
                int qtyTop = curY;
                String qtyTitle = Component.translatable("rsi.plan.workspace.quantity").getString();
                String maxStr = Component.translatable("rsi.plan.workspace.current_craftable",
                        PlanRenderEngine.formatCompact(ctrl.maxCraftable())).getString();
                int maxW = Math.min(innerW / 2 + 12, font.width(maxStr) + 2);
                chrome.label(g, qtyTitle, innerX, curY, Math.max(10, innerW - maxW - 4), Color.TEXT);
                chrome.label(g, maxStr, innerX + innerW - maxW, curY, maxW,
                        ctrl.maxCraftable() > 0 ? Color.READY : Color.MUTED);
                curY += 12;

                int rowH = 20;
                int stepBtnW = 20;
                int moreW = 16;
                int inputW = Math.max(32, innerW - stepBtnW * 2 - moreW - 6);
                qtyPopoverAnchor = new Rect(innerX, curY, innerW, rowH);
                int qx = innerX;
                drawBtn(g, "−", qx, curY, stepBtnW, rowH, false, ctrl.currentRepeat() > 1,
                        mouseX, mouseY, ctrl.decQty(), null, clipTop, clipBottom);
                registerTip(new Rect(qx, curY, stepBtnW, rowH), clipTop, clipBottom,
                        PlanTooltips.action("rsi.plan.tooltip.qty_dec_title",
                                ctrl.currentRepeat() > 1
                                        ? "rsi.plan.tooltip.qty_dec_body"
                                        : "rsi.plan.tooltip.qty_dec_min"));
                qx += stepBtnW + 2;

                PlanUiDraw.well(g, qx, curY, inputW, rowH);
                boolean inputVisible = curY + rowH > clipTop && curY < clipBottom;
                if (inputVisible) {
                    Rect inHit = new Rect(qx, Math.max(curY, clipTop), inputW,
                            Math.min(curY + rowH, clipBottom) - Math.max(curY, clipTop));
                    repeatInputArea = inHit;
                    actions.add(new Action(inHit, ctrl.focusRepeatBox(), null));
                }
                EditBox box = ctrl.repeatCountBox();
                if (box != null && inputVisible) {
                    box.visible = true;
                    String val = box.getValue();
                    int avail = Math.max(10, inputW - 8);
                    if (box.isFocused()) {
                        box.setX(qx + 4);
                        box.setWidth(avail);
                    } else {
                        int tw = Math.min(avail, Math.max(1, font.width(val)));
                        box.setX(qx + (inputW - tw) / 2);
                        box.setWidth(Math.min(avail, tw + 2));
                    }
                    box.setY(PlanUiDraw.textCenterY(font, curY, rowH));
                    box.setTextColor(box.isFocused() ? Color.TEXT.value() : Color.ACCENT.value());
                    box.render(g, mouseX, mouseY, 0f);
                }
                qx += inputW + 2;

                drawBtn(g, "+", qx, curY, stepBtnW, rowH, false, true,
                        mouseX, mouseY, ctrl.incQty(), null, clipTop, clipBottom);
                registerTip(new Rect(qx, curY, stepBtnW, rowH), clipTop, clipBottom,
                        PlanTooltips.action("rsi.plan.tooltip.qty_inc_title", "rsi.plan.tooltip.qty_inc_body"));
                qx += stepBtnW + 2;

                drawBtn(g, "▾", qx, curY, moreW, rowH, ctrl.qtyPopoverOpen(), true,
                        mouseX, mouseY, ctrl.openQtyPopover(), null, clipTop, clipBottom);
                registerTip(new Rect(qx, curY, moreW, rowH), clipTop, clipBottom,
                        PlanTooltips.action("rsi.plan.tooltip.qty_more_title", "rsi.plan.tooltip.qty_more"));
                curY += rowH + 4;

                // 快捷步进按钮行：×1 | +10 | +64 | MAX
                int qBtnH = 16;
                int gap = 3;
                int qBtnW = (innerW - gap * 3) / 4;
                int bx = innerX;
                drawBtn(g, "×1", bx, curY, qBtnW, qBtnH, ctrl.currentRepeat() == 1, true,
                        mouseX, mouseY, () -> ctrl.applyOffset().accept(0), null, clipTop, clipBottom);
                registerTip(new Rect(bx, curY, qBtnW, qBtnH), clipTop, clipBottom,
                        PlanTooltips.action("rsi.plan.tooltip.qty_one_title", "rsi.plan.tooltip.qty_one_body"));
                bx += qBtnW + gap;
                drawBtn(g, "+10", bx, curY, qBtnW, qBtnH, false, true,
                        mouseX, mouseY, () -> ctrl.applyOffset().accept(10), null, clipTop, clipBottom);
                registerTip(new Rect(bx, curY, qBtnW, qBtnH), clipTop, clipBottom,
                        PlanTooltips.action("rsi.plan.tooltip.qty_plus10_title", "rsi.plan.tooltip.qty_plus10_body"));
                bx += qBtnW + gap;
                drawBtn(g, "+64", bx, curY, qBtnW, qBtnH, false, true,
                        mouseX, mouseY, () -> ctrl.applyOffset().accept(64), null, clipTop, clipBottom);
                registerTip(new Rect(bx, curY, qBtnW, qBtnH), clipTop, clipBottom,
                        PlanTooltips.action("rsi.plan.tooltip.qty_plus64_title", "rsi.plan.tooltip.qty_plus64_body"));
                bx += qBtnW + gap;
                int lastW = innerX + innerW - bx;
                drawBtn(g, "MAX", bx, curY, lastW, qBtnH, false, ctrl.maxCraftable() > 0,
                        mouseX, mouseY, ctrl.applyMax(), null, clipTop, clipBottom);
                registerTip(new Rect(bx, curY, lastW, qBtnH), clipTop, clipBottom,
                        ctrl.maxCraftable() > 0
                                ? PlanTooltips.of(
                                        PlanTooltips.title("rsi.plan.tooltip.qty_max_title"),
                                        PlanTooltips.body("rsi.plan.tooltip.qty_max",
                                                PlanRenderEngine.formatCompact(ctrl.maxCraftable())))
                                : PlanTooltips.of(
                                        PlanTooltips.title(ChatFormatting.GOLD, "rsi.plan.tooltip.qty_max_empty_title"),
                                        PlanTooltips.body("rsi.plan.tooltip.qty_max_empty")));
                curY += qBtnH + 3;

                // 常驻滚轮步进提示（替代遮挡界面的悬浮 Tooltip）
                String qtyHint = Component.translatable("rsi.plan.workspace.qty_tooltip").getString();
                chrome.label(g, qtyHint, innerX, curY, innerW, Color.MUTED);
                curY += font.lineHeight + 5;

                if (curY > clipTop && qtyTop < clipBottom) {
                    qtyControlArea = new Rect(innerX, Math.max(qtyTop, clipTop), innerW,
                            Math.min(curY - 4, clipBottom) - Math.max(qtyTop, clipTop));
                }
                g.fill(innerX, curY - 2, innerX + innerW, curY - 1, Color.BORDER.value());
                curY += 5;
            }

            // 2. 紧凑配置项列表（标签左对齐 / 控件右对齐，左右严格共享水平基线）
            if (ctrl != null && (ctrl.showModeAndDest() || ctrl.showSourcesAndMachines())) {
                int rowH = 18;
                int labelW = Math.min(54, innerW * 38 / 100);
                int ctrlX = innerX + labelW + 4;
                int ctrlW = Math.max(60, innerX + innerW - ctrlX);

                if (ctrl.showModeAndDest()) {
                    // 制作模式
                    chrome.label(g, Component.translatable("rsi.plan.workspace.mode_label").getString(),
                            innerX, PlanUiDraw.textCenterY(font, curY, rowH), labelW, Color.MUTED);
                    drawConfigBtn(g, ctrl.modeLabel(), ctrlX, curY, ctrlW, rowH,
                            ctrl.prepareMode(), true, ctrl.prepareMode() ? Color.WARNING : Color.TEXT,
                            mouseX, mouseY, ctrl.toggleMode(), null, clipTop, clipBottom);
                    List<Component> modeTip = ctrl.prepareMode()
                            ? PlanTooltips.of(
                                    PlanTooltips.keyValueTitle(ChatFormatting.GOLD, "rsi.plan.workspace.mode_label", ctrl.modeLabel()),
                                    PlanTooltips.body("rsi.plan.mode.prepare.tooltip"),
                                    PlanTooltips.hint("rsi.plan.mode.switch_to_strict"))
                            : PlanTooltips.of(
                                    PlanTooltips.keyValueTitle(ChatFormatting.AQUA, "rsi.plan.workspace.mode_label", ctrl.modeLabel()),
                                    PlanTooltips.body("rsi.plan.mode.strict.tooltip"),
                                    PlanTooltips.hint("rsi.plan.mode.switch_to_prepare"));
                    registerTip(new Rect(innerX, curY, innerW, rowH), clipTop, clipBottom, modeTip);
                    curY += rowH + 4;

                    // 输出去向（左键切换网络/背包，多网络时右键切具体存储网络）
                    chrome.label(g, Component.translatable("rsi.plan.workspace.destination_label").getString(),
                            innerX, PlanUiDraw.textCenterY(font, curY, rowH), labelW, Color.MUTED);
                    drawConfigBtn(g, ctrl.destLabel(), ctrlX, curY, ctrlW, rowH,
                            false, !ctrl.prepareMode(), ctrl.prepareMode() ? Color.DISABLED : Color.ACCENT,
                            mouseX, mouseY, ctrl.toggleDest(), ctrl.cycleStorage(), clipTop, clipBottom);
                    List<Component> destTip;
                    if (ctrl.prepareMode()) {
                        destTip = PlanTooltips.of(
                                PlanTooltips.keyValueTitle(ChatFormatting.GOLD, "rsi.plan.workspace.destination_label", ctrl.destLabel()),
                                PlanTooltips.body("rsi.plan.output.prepare_locked"));
                    } else {
                        String descKey = ctrl.destToPlayer()
                                ? "rsi.plan.tooltip.output_player_desc"
                                : "rsi.plan.tooltip.output_storage_desc";
                        String hintKey = ctrl.canCycleStorage()
                                ? "rsi.plan.output.tooltip"
                                : "rsi.plan.output.tooltip_single";
                        destTip = PlanTooltips.of(
                                PlanTooltips.keyValueTitle(ChatFormatting.AQUA, "rsi.plan.workspace.destination_label", ctrl.destLabel()),
                                PlanTooltips.body(descKey),
                                PlanTooltips.hint(hintKey));
                    }
                    registerTip(new Rect(innerX, curY, innerW, rowH), clipTop, clipBottom, destTip);
                    curY += rowH + 4;
                }

                if (ctrl.showSourcesAndMachines()) {
                    // 材料来源（多选浮层）
                    chrome.label(g, Component.translatable("rsi.plan.sources.label").getString(),
                            innerX, PlanUiDraw.textCenterY(font, curY, rowH), labelW, Color.MUTED);
                    sourcesPopoverAnchor = new Rect(ctrlX, curY, ctrlW, rowH);
                    drawBtn(g, ctrl.sourcesSummary() + " ▾", ctrlX, curY, ctrlW, rowH,
                            ctrl.sourcesOpen(), true, mouseX, mouseY, ctrl.toggleSources(), null, clipTop, clipBottom);
                    registerTip(new Rect(innerX, curY, innerW, rowH), clipTop, clipBottom,
                            PlanTooltips.of(
                                    PlanTooltips.keyValueTitle(ChatFormatting.AQUA, "rsi.plan.sources.label", ctrl.sourcesSummary()),
                                    PlanTooltips.body("rsi.plan.sources.tooltip"),
                                    PlanTooltips.hint("rsi.plan.tooltip.sources_hint")));
                    curY += rowH + 4;

                    // 目标机器（机器池浮层 + 条件远程打开按钮）
                    chrome.label(g, Component.translatable("rsi.plan.workspace.machines").getString(),
                            innerX, PlanUiDraw.textCenterY(font, curY, rowH), labelW, Color.MUTED);
                    machinesPopoverAnchor = new Rect(ctrlX, curY, ctrlW, rowH);
                    List<Component> machineTip = ctrl.totalMachines() > 0
                            ? PlanTooltips.of(
                                    PlanTooltips.title("rsi.plan.tooltip.machines_pool",
                                            ctrl.readyMachines(), ctrl.totalMachines()),
                                    PlanTooltips.body("rsi.plan.tooltip.machines_pool_desc"),
                                    PlanTooltips.hint("rsi.plan.tooltip.machines_pool_hint"))
                            : PlanTooltips.action("rsi.plan.workspace.machines", "rsi.plan.tooltip.machines_none");
                    if (ctrl.canOpenMachineGui()) {
                        String openLbl = Component.translatable("rsi.plan.workspace.open_short").getString();
                        int openW = Math.max(26, font.width(openLbl) + 8);
                        int machW = Math.max(36, ctrlW - openW - 3);
                        drawBtn(g, ctrl.machineSummary() + " ▾", ctrlX, curY, machW, rowH,
                                ctrl.machinesOpen(), true, mouseX, mouseY, ctrl.toggleMachines(), null, clipTop, clipBottom);
                        registerTip(new Rect(innerX, curY, ctrlX + machW - innerX, rowH), clipTop, clipBottom, machineTip);
                        drawBtn(g, openLbl, ctrlX + machW + 3, curY, openW, rowH,
                                false, true, mouseX, mouseY, ctrl.openMachineGui(), null, clipTop, clipBottom);
                        registerTip(new Rect(ctrlX + machW + 3, curY, openW, rowH), clipTop, clipBottom,
                                PlanTooltips.action("rsi.plan.tooltip.open_machine_title", "rsi.plan.tooltip.open_machine_body"));
                    } else {
                        drawBtn(g, ctrl.machineSummary() + " ▾", ctrlX, curY, ctrlW, rowH,
                                ctrl.machinesOpen(), true, mouseX, mouseY, ctrl.toggleMachines(), null, clipTop, clipBottom);
                        registerTip(new Rect(innerX, curY, innerW, rowH), clipTop, clipBottom, machineTip);
                    }
                    curY += rowH + 6;
                }

                g.fill(innerX, curY - 2, innerX + innerW, curY - 1, Color.BORDER.value());
                curY += 5;
            }

            // 3. 预计余产物深凹托盘 (plan.leftovers())
            chrome.label(g, Component.translatable("rsi.plan.workspace.leftovers").getString(),
                    innerX, curY, innerW - 44, Color.TEXT);
            String autoReturn = Component.translatable("rsi.plan.workspace.auto_return").getString();
            chrome.label(g, autoReturn, innerX + innerW - font.width(autoReturn), curY, font.width(autoReturn) + 2, Color.MUTED);
            curY += 12;

            var leftovers = plan.leftovers().entrySet().stream().toList();
            if (leftovers.isEmpty()) {
                PlanUiDraw.well(g, innerX, curY, innerW, 20);
                chrome.label(g, Component.translatable("rsi.plan.workspace.no_leftovers").getString(),
                        innerX + 6, PlanUiDraw.textCenterY(font, curY, 20), innerW - 12, Color.MUTED);
                curY += 26;
            } else {
                int slotStep = 24;
                int cols = Math.max(1, (innerW - 8) / slotStep);
                int rows = (leftovers.size() + cols - 1) / cols;
                int trayH = rows * slotStep + 6;
                PlanUiDraw.well(g, innerX, curY, innerW, trayH);
                for (int i = 0; i < leftovers.size(); i++) {
                    var entry = leftovers.get(i);
                    int sx = innerX + 4 + (i % cols) * slotStep;
                    int sy = curY + 4 + (i / cols) * slotStep;
                    PlanUiDraw.slot(g, sx, sy, 22, 22);
                    ItemStack stack = entry.getKey().stack(1);
                    FluidTokenRenderer.render(g, stack, sx + 3, sy + 3);
                    String qty = "×" + PlanRenderEngine.formatCompact(entry.getValue());
                    g.pose().pushPose();
                    g.pose().translate(0, 0, 200);
                    g.drawString(font, qty, sx + 21 - font.width(qty), sy + 13, 0xFFFFFFFF, true);
                    g.pose().popPose();
                    if (sy + 22 > clipTop && sy < clipBottom) {
                        Rect hit = new Rect(sx, Math.max(sy, clipTop), 22,
                                Math.min(sy + 22, clipBottom) - Math.max(sy, clipTop));
                        hoverTips.add(new HoverTip(hit, List.of(
                                stack.getHoverName(),
                                Component.translatable("rsi.plan.details.leftover", plainQty(stack, entry.getValue()))
                                        .withStyle(ChatFormatting.AQUA),
                                Component.translatable("rsi.plan.tooltip.leftover_return").withStyle(ChatFormatting.GRAY)
                        ), null));
                    }
                }
                curY += trayH + 6;
            }

            // 4. 条件与提示折叠区 + 重检 (recheck) + 条件收藏按钮（统一 16px 高度基线）
            g.fill(innerX, curY, innerX + innerW, curY + 1, Color.BORDER.value());
            curY += 5;
            condOffsetY = curY - startY;
            int condBarH = 16;
            int totalConds = conditionCount();
            Color condColor = hasErrorCondition() ? Color.ERROR
                    : hasWarningCondition() ? Color.WARNING
                    : totalConds > 0 ? Color.ACCENT : Color.MUTED;
            int recheckW = Math.max(30, font.width(text("recheck_short").getString()) + 10);
            int bmW = hasBookmarkableShortage ? 24 : 0;
            int rightToolsW = recheckW + (bmW > 0 ? bmW + 3 : 0);
            int condLinkW = Math.max(20, innerW - rightToolsW - 4);
            drawConditionsLink(g, innerX, curY, condLinkW, condBarH, totalConds, condColor,
                    mouseX, mouseY, () -> tipsExpanded = !tipsExpanded, clipTop, clipBottom);
            registerTip(new Rect(innerX, curY, condLinkW, condBarH), clipTop, clipBottom,
                    PlanTooltips.action("rsi.plan.tooltip.pill_tips_title",
                            "rsi.plan.tooltip.conditions_desc",
                            tipsExpanded ? "rsi.plan.tooltip.conditions_collapse" : "rsi.plan.tooltip.conditions_toggle"));
            if (bmW > 0) {
                drawBtn(g, "★", innerX + innerW - rightToolsW, curY, bmW, condBarH,
                        false, true, mouseX, mouseY, bookmarkAll, null, clipTop, clipBottom);
                registerTip(new Rect(innerX + innerW - rightToolsW, curY, bmW, condBarH), clipTop, clipBottom,
                        PlanTooltips.of(
                                PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.bookmark_all"),
                                PlanTooltips.body("rsi.plan.bookmark_all.tooltip")));
            }
            drawBtn(g, text("recheck_short").getString(), innerX + innerW - recheckW, curY, recheckW, condBarH,
                    false, !waiting.getAsBoolean(), mouseX, mouseY, recheck, null, clipTop, clipBottom);
            registerTip(new Rect(innerX + innerW - recheckW, curY, recheckW, condBarH), clipTop, clipBottom,
                    PlanTooltips.action("rsi.plan.tooltip.recheck_title", "rsi.plan.tooltip.recheck"));
            curY += condBarH + 5;

            if (tipsExpanded) {
                if (conditionRows.isEmpty() && unitemizedShortages.isEmpty()) {
                    PlanUiDraw.well(g, innerX, curY, innerW, 20);
                    chrome.label(g, Component.translatable("rsi.plan.workspace.no_conditions").getString(),
                            innerX + 6, PlanUiDraw.textCenterY(font, curY, 20), innerW - 12, Color.MUTED);
                    curY += 24;
                } else {
                    for (Component shortage : unitemizedShortages) {
                        String detail = cleanMessage(shortage);
                        List<String> lines = wrap(detail, Math.max(20, innerW - 14));
                        int rowH = 14 + lines.size() * (font.lineHeight + 1);
                        PlanUiDraw.card(g, innerX, curY, innerW, rowH,
                                Color.ERROR_SURFACE.value(), Color.ERROR.value(), Color.ERROR.value());
                        chrome.label(g, text("unresolved").getString(), innerX + 6, curY + 3, innerW - 10, Color.ERROR);
                        int ly = curY + 13;
                        for (String line : lines) {
                            g.drawString(font, line, innerX + 6, ly, Color.TEXT.value(), false);
                            ly += font.lineHeight + 1;
                        }
                        curY += rowH + 3;
                    }
                    for (ConditionRow cond : conditionRows) {
                        List<String> lines = wrap(cond.detail(), Math.max(20, innerW - 14));
                        int rowH = 14 + lines.size() * (font.lineHeight + 1);
                        Rect rect = new Rect(innerX, curY, innerW, rowH);
                        boolean hover = rect.contains(mouseX, mouseY) && mouseY >= clipTop && mouseY < clipBottom;
                        int cardFill = hover ? Color.HOVER.value()
                                : (cond.severity() == Severity.ERROR ? Color.ERROR_SURFACE.value() : Color.SURFACE.value());
                        int cardBorder = hover ? Color.ACTIVE_BORDER.value()
                                : (cond.severity() == Severity.ERROR ? Color.ERROR.value() : Color.BORDER.value());
                        PlanUiDraw.card(g, innerX, curY, innerW, rowH, cardFill, cardBorder, cond.color().value());
                        int titleMaxW = innerW - 10;
                        if (cond.target() != null) {
                            String jumpLbl = Component.translatable("rsi.plan.workspace.inspect_step").getString();
                            int jumpW = font.width(jumpLbl);
                            titleMaxW = Math.max(20, innerW - 14 - jumpW);
                            g.drawString(font, jumpLbl, innerX + innerW - 5 - jumpW, curY + 3,
                                    (hover ? Color.ACCENT : Color.MUTED).value(), false);
                        }
                        chrome.label(g, cond.title(), innerX + 6, curY + 3, titleMaxW, cond.color());
                        int ly = curY + 13;
                        int detailColor = (cond.severity() == Severity.ERROR ? Color.TEXT : Color.MUTED).value();
                        for (String line : lines) {
                            g.drawString(font, line, innerX + 6, ly, detailColor, false);
                            ly += font.lineHeight + 1;
                        }
                        if (cond.target() != null && curY + rowH > clipTop && curY < clipBottom) {
                            Rect hit = new Rect(innerX, Math.max(curY, clipTop), innerW,
                                    Math.min(curY + rowH, clipBottom) - Math.max(curY, clipTop));
                            actions.add(new Action(hit, () -> {
                                open(cond.target());
                                if (onFocusTreeNode != null) onFocusTreeNode.accept(cond.target());
                            }, null));
                            ChatFormatting titleFmt = cond.severity() == Severity.ERROR ? ChatFormatting.RED
                                    : cond.severity() == Severity.WARNING ? ChatFormatting.GOLD : ChatFormatting.AQUA;
                            registerTip(rect, clipTop, clipBottom, PlanTooltips.of(
                                    PlanTooltips.titleText(titleFmt, cond.title()),
                                    PlanTooltips.bodyText(cond.detail()),
                                    PlanTooltips.hint("rsi.plan.tooltip.condition_jump")));
                        }
                        curY += rowH + 3;
                    }
                }
            }
        } finally {
            g.disableScissor();
        }

        int totalH = curY - startY + pad;
        maxScroll = Math.max(0, totalH - viewportH);
        if (scrollToConditionsPending) {
            scrollToConditionsPending = false;
            if (condOffsetY > 0) scroll = Math.max(0, Math.min(maxScroll, condOffsetY - 8));
        }
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        drawScrollbar(g, x + w - 4, clipTop + 2, viewportH - 4, scroll, maxScroll);
    }

    // ── 状态 B：节点 / 步骤详情 ────────────────────────────────────

    private void renderNodeDetail(GuiGraphics g, int x, int y, int w, int h, int mouseX, int mouseY) {
        int pad = compact ? 6 : 8;
        int innerX = x + pad;
        int innerW = Math.max(1, w - pad * 2);

        // 顶部固定导航行：← 返回下单配置 | ‹ › | 角色徽标（统一 18px 高度与基线）
        int headerY = y + 6;
        int navH = 18;
        String backLabel = Component.translatable(innerW >= 188
                ? "rsi.plan.workspace.back_order" : "rsi.plan.workspace.back_summary").getString();
        int backW = Math.min(Math.max(44, font.width(backLabel) + 10), Math.max(50, innerW - 76));
        drawBtn(g, backLabel, innerX, headerY, backW, navH, false, true, mouseX, mouseY, this::showSummary, y, y + h);
        registerTip(new Rect(innerX, headerY, backW, navH), y, y + h,
                PlanTooltips.action("rsi.plan.tooltip.back_order_title",
                        "rsi.plan.tooltip.back_order_body",
                        "rsi.plan.tooltip.shortcut_esc"));
        int navX = innerX + backW + 4;
        drawBtn(g, "‹", navX, headerY, 16, navH, false, !stepNodes.isEmpty(), mouseX, mouseY, () -> navigateStep(-1), y, y + h);
        registerTip(new Rect(navX, headerY, 16, navH), y, y + h,
                PlanTooltips.action("rsi.plan.details.previous_step", "rsi.plan.tooltip.step_nav_body"));
        drawBtn(g, "›", navX + 18, headerY, 16, navH, false, !stepNodes.isEmpty(), mouseX, mouseY, () -> navigateStep(1), y, y + h);
        registerTip(new Rect(navX + 18, headerY, 16, navH), y, y + h,
                PlanTooltips.action("rsi.plan.details.next_step", "rsi.plan.tooltip.step_nav_body"));

        boolean isCraft = node.step != null && !node.referenceOnly;
        String roleText = node.referenceOnly ? Component.translatable("rsi.plan.workspace.role_ref").getString()
                : isCraft ? (node.prerequisiteBlocked ? Component.translatable("rsi.plan.workspace.tag_unbound").getString()
                        : Component.translatable("rsi.plan.workspace.role_craft").getString())
                : (node.missingCount > 0 ? Component.translatable("rsi.plan.workspace.role_missing").getString()
                        : Component.translatable("rsi.plan.workspace.role_stock").getString());
        Color roleColor = node.referenceOnly ? Color.REFERENCE
                : (node.prerequisiteBlocked || node.missingCount > 0) ? Color.ERROR
                : isCraft ? Color.ACCENT : Color.MUTED;
        ChatFormatting roleTipColor = node.referenceOnly ? ChatFormatting.AQUA
                : (node.prerequisiteBlocked || node.missingCount > 0) ? ChatFormatting.RED
                : isCraft ? ChatFormatting.AQUA : ChatFormatting.GREEN;
        String roleDescKey = node.referenceOnly ? "rsi.plan.tooltip.role_ref_desc"
                : isCraft ? (node.prerequisiteBlocked ? "rsi.plan.tooltip.role_blocked_desc"
                        : "rsi.plan.tooltip.role_craft_desc")
                : (node.missingCount > 0 ? "rsi.plan.tooltip.role_missing_desc"
                        : "rsi.plan.tooltip.role_stock_desc");
        int pillW = Math.min(Math.max(32, font.width(roleText) + 10), Math.max(32, innerX + innerW - (navX + 38)));
        int pillX = innerX + innerW - pillW;
        PlanUiDraw.framed(g, pillX, headerY, pillW, navH, 2,
                PlanUiDraw.withAlpha(roleColor.value(), 0x24),
                PlanUiDraw.withAlpha(roleColor.value(), 0x80));
        String fittedRole = chrome.fit(roleText, pillW - 6);
        g.drawString(font, fittedRole, pillX + (pillW - font.width(fittedRole)) / 2,
                PlanUiDraw.textCenterY(font, headerY, navH), roleColor.value(), false);
        registerTip(new Rect(pillX, headerY, pillW, navH), y, y + h,
                PlanTooltips.of(PlanTooltips.titleText(roleTipColor, roleText), PlanTooltips.body(roleDescKey)));

        int divY = headerY + navH + 5;
        g.fill(innerX, divY, innerX + innerW, divY + 1, Color.BORDER.value());

        int clipTop = divY + 3;
        int clipBottom = y + h - 2;
        int viewportH = Math.max(1, clipBottom - clipTop);

        g.enableScissor(x + 1, clipTop, x + w - 1, clipBottom);
        int curY = clipTop + 3 - scroll;
        int startY = curY;
        try {
            // 1. 节点名片凹槽（物品槽 + 名称 + 复合统计 + 定位树/JEI/★ 按钮）
            int cardH = 52;
            PlanUiDraw.well(g, innerX, curY, innerW, cardH);
            PlanUiDraw.slot(g, innerX + 5, curY + 5, 22, 22);
            ItemStack showStack = node.lockedMaterial != null && !node.lockedMaterial.isEmpty()
                    ? node.lockedMaterial : node.displayStack;
            FluidTokenRenderer.render(g, showStack, innerX + 8, curY + 8);
            chrome.label(g, showStack.getHoverName().getString(), innerX + 31, curY + 7, innerW - 35, Color.TEXT);

            String statLine;
            Color statColor = Color.MUTED;
            if (isCraft) {
                statLine = text("quantity", node.amount, node.productionAmount).getString();
            } else if (node.missingCount > 0) {
                statLine = Component.translatable("rsi.plan.workspace.short_missing").getString()
                        + " " + plainQty(showStack, node.missingCount)
                        + " · " + Component.translatable("rsi.plan.workspace.label_stock").getString()
                        + " " + plainQty(showStack, node.available);
                statColor = Color.ERROR;
            } else {
                statLine = text("availability", node.needed > 0 ? node.needed : node.amount,
                        node.available, node.missingCount).getString();
            }
            chrome.label(g, statLine, innerX + 31, curY + 18, innerW - 35, statColor);

            // 快捷操作行：定位树 | JEI | (缺料时 ★ 收藏)
            boolean showBm = !isCraft && !node.referenceOnly && node.missingCount > 0 && !plan.outcome().incomplete();
            int btnY = curY + 31;
            int bmW = showBm ? 24 : 0;
            int jeiW = 30;
            int locW = Math.max(40, innerW - 10 - jeiW - (showBm ? bmW + 3 : 0) - 3);
            drawBtn(g, text("locate_short").getString(), innerX + 5, btnY, locW, 16, false, true,
                    mouseX, mouseY, () -> onLocateInTree.accept(node), clipTop, clipBottom);
            registerTip(new Rect(innerX + 5, btnY, locW, 16), clipTop, clipBottom,
                    PlanTooltips.action("rsi.plan.details.locate_short", "rsi.plan.tooltip.locate_step"));
            drawBtn(g, "JEI", innerX + 8 + locW, btnY, jeiW, 16, false, node.step != null,
                    mouseX, mouseY, () -> { if (node.step != null) openRecipe.accept(node.step.recipeId()); },
                    clipTop, clipBottom);
            registerTip(new Rect(innerX + 8 + locW, btnY, jeiW, 16), clipTop, clipBottom,
                    node.step != null
                            ? PlanTooltips.action("rsi.plan.tooltip.open_jei_title", "rsi.plan.tooltip.open_jei")
                            : PlanTooltips.of(
                                    PlanTooltips.title(ChatFormatting.GOLD, "rsi.plan.tooltip.open_jei_disabled_title"),
                                    PlanTooltips.body("rsi.plan.tooltip.open_jei_disabled")));
            if (showBm) {
                int bmX = innerX + 11 + locW + jeiW;
                drawBtn(g, "★", bmX, btnY, bmW, 16, false, true,
                        mouseX, mouseY, () -> onBookmark.accept(showStack, node.missingCount), clipTop, clipBottom);
                registerTip(new Rect(bmX, btnY, bmW, 16), clipTop, clipBottom,
                        PlanTooltips.of(
                                PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.tooltip.bookmark_item_title"),
                                PlanTooltips.body("rsi.plan.tooltip.bookmark_item_body",
                                        plainQty(showStack, node.missingCount))));
            }
            curY += cardH + 6;

            if (!previewFailure.isEmpty()) {
                List<String> errLines = wrap(cleanMessage(previewFailure.get(0)), Math.max(20, innerW - 12));
                int errH = Math.max(18, 6 + errLines.size() * (font.lineHeight + 1));
                PlanUiDraw.card(g, innerX, curY, innerW, errH, Color.ERROR_SURFACE.value(), Color.ERROR.value(), Color.ERROR.value());
                int ely = curY + 3;
                for (String line : errLines) {
                    g.drawString(font, line, innerX + 6, ely, Color.ERROR.value(), false);
                    ely += font.lineHeight + 1;
                }
                curY += errH + 4;
            }

            // 2. v2 核心：消耗此原料的上游步骤列表（点击缺料原料时一键直跳上游换路！）
            if (!isCraft && !node.referenceOnly) {
                List<ConsumerEntry> consumers = consumersByKey.getOrDefault(node.key, List.of());
                if (!consumers.isEmpty()) {
                    chrome.label(g, Component.translatable("rsi.plan.workspace.upstream_consumers").getString(),
                            innerX, curY, innerW, Color.WARNING);
                    curY += 12;
                    for (ConsumerEntry entry : consumers) {
                        int ch = 28;
                        Rect cr = new Rect(innerX, curY, innerW, ch);
                        boolean hover = cr.contains(mouseX, mouseY) && mouseY >= clipTop && mouseY < clipBottom;
                        int fill = hover ? Color.HOVER.value()
                                : (entry.hasAlt() ? Color.WARNING_SURFACE.value() : Color.SURFACE.value());
                        PlanUiDraw.card(g, innerX, curY, innerW, ch, fill,
                                hover ? Color.ACTIVE_BORDER.value()
                                        : (entry.hasAlt() ? Color.WARNING_BORDER.value() : Color.BORDER.value()),
                                entry.hasAlt() ? Color.WARNING.value() : Color.ACCENT.value());
                        PlanUiDraw.slot(g, innerX + 5, curY + 4, 20, 20);
                        FluidTokenRenderer.render(g, entry.stepNode().displayStack, innerX + 7, curY + 6);
                        String cta = Component.translatable(entry.hasAlt()
                                ? "rsi.plan.workspace.go_switch_route" : "rsi.plan.workspace.inspect_step").getString();
                        int ctaW = font.width(cta) + 6;
                        int ctaX = innerX + innerW - 4 - ctaW;
                        if (entry.hasAlt()) {
                            g.fill(ctaX, curY + 4, ctaX + ctaW, curY + 14, PlanUiDraw.withAlpha(Color.WARNING.value(), 0x2D));
                        }
                        g.drawString(font, cta, ctaX + 3, curY + 5,
                                (entry.hasAlt() ? Color.WARNING : Color.MUTED).value(), false);
                        chrome.label(g, entry.stepNode().displayStack.getHoverName().getString(),
                                innerX + 29, curY + 4, Math.max(10, ctaX - (innerX + 31)), Color.TEXT);
                        String sub = Component.translatable("rsi.plan.workspace.label_consume").getString()
                                + " " + plainQty(showStack, entry.amountUsed())
                                + " · " + entry.machineLabel();
                        chrome.label(g, sub, innerX + 29, curY + 16, innerW - 33, Color.MUTED);
                        if (curY + ch > clipTop && curY < clipBottom) {
                            Rect hit = new Rect(innerX, Math.max(curY, clipTop), innerW,
                                    Math.min(curY + ch, clipBottom) - Math.max(curY, clipTop));
                            actions.add(new Action(hit, () -> {
                                if (entry.hasAlt()) openRecipesFor(entry.stepNode());
                                else open(entry.stepNode());
                                if (onFocusTreeNode != null) onFocusTreeNode.accept(entry.stepNode());
                            }, null));
                            registerTip(cr, clipTop, clipBottom, PlanTooltips.of(
                                    PlanTooltips.title(entry.hasAlt() ? ChatFormatting.GOLD : ChatFormatting.AQUA,
                                            "rsi.plan.tooltip.upstream_title",
                                            entry.stepNode().displayStack.getHoverName()),
                                    PlanTooltips.body(entry.hasAlt()
                                            ? "rsi.plan.tooltip.upstream_switch_desc"
                                            : "rsi.plan.tooltip.upstream_inspect_desc"),
                                    PlanTooltips.hint(entry.hasAlt()
                                            ? "rsi.plan.tooltip.upstream_switch"
                                            : "rsi.plan.tooltip.upstream_inspect")));
                        }
                        curY += ch + 3;
                    }
                    curY += 3;
                }
            }

            // 3. 供应策略：递归制作 vs 仅使用库存 (仅当该节点本身可制造或已处于仅库存时显示，避免纯原材料叶误导)
            boolean hasCycle = node.containsCycle();
            int candCount = recipes.totalCandidates();
            boolean hasRecipeControl = isCraft || candCount > 0 || recipes.stockOnlySelected();
            if (node.depth > 0 && !hasCycle && !node.referenceOnly && hasRecipeControl) {
                boolean stockOnly = recipes.stockOnlySelected();
                int half = (innerW - 3) / 2;
                drawBtn(g, text("craft").getString(), innerX, curY, half, 17, !stockOnly,
                        !waiting.getAsBoolean(), mouseX, mouseY, recipes::resumeCrafting, clipTop, clipBottom);
                registerTip(new Rect(innerX, curY, half, 17), clipTop, clipBottom, PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.AQUA, "rsi.plan.details.craft"),
                        PlanTooltips.body("rsi.plan.tooltip.policy_craft"),
                        PlanTooltips.hint(!stockOnly
                                ? "rsi.plan.tooltip.policy_craft_active"
                                : "rsi.plan.tooltip.policy_craft_hint")));
                drawBtn(g, text("stock").getString(), innerX + half + 3, curY, innerW - half - 3, 17, stockOnly,
                        !waiting.getAsBoolean(), mouseX, mouseY, () -> { if (!stockOnly) recipes.selectNoRecipe(); },
                        clipTop, clipBottom);
                registerTip(new Rect(innerX + half + 3, curY, innerW - half - 3, 17), clipTop, clipBottom, PlanTooltips.of(
                        PlanTooltips.title(stockOnly ? ChatFormatting.GOLD : ChatFormatting.AQUA, "rsi.plan.details.stock"),
                        PlanTooltips.body("rsi.plan.tooltip.policy_stock"),
                        PlanTooltips.hint(stockOnly
                                ? "rsi.plan.tooltip.policy_stock_active"
                                : "rsi.plan.tooltip.policy_stock_hint")));
                curY += 21;
            }

            // 4. 标签变体选材器 & 候选配方切换器入口（当前节点无可用配方且无已保存偏好时不展示空切换按钮）
            boolean canChooseMaterial = node.materialLockKey != null && node.materialOptions.size() > 1;
            boolean canSwitchRecipe = !hasCycle && !node.referenceOnly && (candCount > 0 || recipes.canForgetPreference());
            if (canChooseMaterial || canSwitchRecipe) {
                String recLabel = text("recipes").getString() + (candCount > 0 ? " (" + candCount + ")" : "");
                List<Component> materialTip = PlanTooltips.action("rsi.plan.details.material_choices",
                        "rsi.plan.tooltip.material_choices", "rsi.plan.tooltip.material_choices_hint");
                List<Component> switchTip = PlanTooltips.action("rsi.plan.details.recipes",
                        "rsi.plan.tooltip.switch_recipe", "rsi.plan.tooltip.switch_recipe_hint");
                if (canChooseMaterial && canSwitchRecipe) {
                    int half = (innerW - 3) / 2;
                    drawBtn(g, text("material_choices").getString(), innerX, curY, half, 18, false, true,
                            mouseX, mouseY, () -> { variants = true; recipePage = false; resetSearch(); }, clipTop, clipBottom);
                    registerTip(new Rect(innerX, curY, half, 18), clipTop, clipBottom, materialTip);
                    drawBtn(g, recLabel, innerX + half + 3, curY, innerW - half - 3, 18, false, true,
                            mouseX, mouseY, () -> { recipePage = true; variants = false; resetSearch(); bindRecipes(); },
                            clipTop, clipBottom);
                    registerTip(new Rect(innerX + half + 3, curY, innerW - half - 3, 18), clipTop, clipBottom, switchTip);
                } else if (canChooseMaterial) {
                    drawBtn(g, text("material_choices").getString(), innerX, curY, innerW, 18, false, true,
                            mouseX, mouseY, () -> { variants = true; recipePage = false; resetSearch(); }, clipTop, clipBottom);
                    registerTip(new Rect(innerX, curY, innerW, 18), clipTop, clipBottom, materialTip);
                } else {
                    drawBtn(g, recLabel, innerX, curY, innerW, 18, false, true,
                            mouseX, mouseY, () -> { recipePage = true; variants = false; resetSearch(); bindRecipes(); },
                            clipTop, clipBottom);
                    registerTip(new Rect(innerX, curY, innerW, 18), clipTop, clipBottom, switchTip);
                }
                curY += 23;
            }

            // 5. 原生统一深凹槽位配方预览器（彻底替代第三方亮白配方贴图！）
            if (isCraft) {
                String machLabel = resolveWorkstationName(node.step);
                chrome.label(g, text("current_recipe").getString(), innerX, curY, innerW / 2, Color.MUTED);
                chrome.label(g, machLabel, innerX + innerW - Math.min(innerW / 2, font.width(machLabel)),
                        curY, innerW / 2, node.prerequisiteBlocked ? Color.ERROR : Color.ACCENT);
                curY += 12;
                curY = renderUnifiedSlotRecipe(g, node, innerX, curY, innerW, clipTop, clipBottom);
                curY += 6;
            }

            // 6. 并行分派 (ParallelPlan) 与步骤条件/提示
            List<ConditionRow> stepNotes = buildStepNotes(node);
            if (!stepNotes.isEmpty()) {
                g.fill(innerX, curY, innerX + innerW, curY + 1, Color.BORDER.value());
                curY += 5;
                chrome.label(g, Component.translatable("rsi.plan.workspace.step_notes_header").getString(),
                        innerX, curY, innerW, Color.MUTED);
                curY += 12;
                for (ConditionRow note : stepNotes) {
                    List<String> lines = wrap(note.detail(), Math.max(20, innerW - 12));
                    int nh = 6 + lines.size() * (font.lineHeight + 1);
                    PlanUiDraw.card(g, innerX, curY, innerW, nh, Color.SURFACE.value(), Color.BORDER.value(), note.color().value());
                    int ly = curY + 3;
                    for (String line : lines) {
                        g.drawString(font, line, innerX + 6, ly, Color.TEXT.value(), false);
                        ly += font.lineHeight + 1;
                    }
                    curY += nh + 3;
                }
            }
        } finally {
            g.disableScissor();
        }

        int totalH = curY - startY + 6;
        maxScroll = Math.max(0, totalH - viewportH);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        drawScrollbar(g, x + w - 4, clipTop + 2, viewportH - 4, scroll, maxScroll);
    }

    /** 统一深凹物品槽配方预览：用 MC 原生深凹槽位 + 机器图标 + 青色箭头 + 产出槽呈现所有模组单次用料。 */
    private int renderUnifiedSlotRecipe(GuiGraphics g, PlanTreeNode stepNode, int x, int y, int w,
                                        int clipTop, int clipBottom) {
        PlanStep step = stepNode.step;
        List<ItemStack> inputs = step.inputs();
        int slot = 20;
        int gap = 2;
        int arrowAreaW = 28;
        int outSlotSize = 24;
        int inputsAreaW = Math.max(slot, w - 12 - arrowAreaW - outSlotSize);
        int maxCols = Math.max(1, (inputsAreaW + gap) / (slot + gap));

        boolean shaped = step.recipeWidth() > 0 && step.recipeWidth() <= 3
                && step.recipeHeight() > 0 && step.recipeHeight() <= 3
                && inputs.size() <= step.recipeWidth() * step.recipeHeight()
                && maxCols >= step.recipeWidth();
        int cols = shaped ? step.recipeWidth() : Math.min(maxCols, Math.max(1, inputs.size()));
        int rows = shaped ? step.recipeHeight() : Math.max(1, (inputs.size() + cols - 1) / cols);
        int gridH = rows * slot + (rows - 1) * gap;
        int boxH = Math.max(outSlotSize + 10, gridH + 10);

        PlanUiDraw.well(g, x, y, w, boxH);
        int startX = x + 5;
        int startY = y + (boxH - gridH) / 2;

        int totalSlots = shaped ? step.recipeWidth() * step.recipeHeight() : inputs.size();
        for (int i = 0; i < totalSlots; i++) {
            int sx = startX + (i % cols) * (slot + gap);
            int sy = startY + (i / cols) * (slot + gap);
            ItemStack stack = i < inputs.size() ? inputs.get(i) : ItemStack.EMPTY;
            DemandRole role = i < inputs.size() ? step.inputRole(i) : DemandRole.CONSUMED;
            int rim = role == DemandRole.CATALYST ? Color.REFERENCE.value()
                    : role == DemandRole.FUEL ? Color.WARNING.value()
                    : role == DemandRole.DURABILITY ? Color.WARNING_BORDER.value() : 0;
            PlanUiDraw.slot(g, sx, sy, slot, slot, rim);
            if (!stack.isEmpty()) {
                FluidTokenRenderer.render(g, stack, sx + 2, sy + 2);
                if (stack.getCount() > 1 || FluidTokenItem.isToken(stack)) {
                    String qty = FluidTokenRenderer.compactQuantity(stack, stack.getCount());
                    g.pose().pushPose();
                    g.pose().translate(0, 0, 200);
                    g.drawString(font, qty, sx + slot - 1 - font.width(qty), sy + slot - 9, 0xFFFFFFFF, true);
                    g.pose().popPose();
                }
                if (sy + slot > clipTop && sy < clipBottom) {
                    Rect hit = new Rect(sx, Math.max(sy, clipTop), slot,
                            Math.min(sy + slot, clipBottom) - Math.max(sy, clipTop));
                    List<Component> tip = new ArrayList<>(Screen.getTooltipFromItem(Minecraft.getInstance(), stack));
                    String roleKey = switch (role) {
                        case CATALYST -> "rsi.plan.workspace.role_catalyst";
                        case FUEL -> "rsi.plan.workspace.role_fuel";
                        case DURABILITY -> "rsi.plan.workspace.role_durability";
                        default -> "rsi.plan.workspace.role_consumed";
                    };
                    tip.add(Component.translatable(roleKey, FluidTokenRenderer.compactQuantity(stack, stack.getCount()))
                            .withStyle(role == DemandRole.CONSUMED ? ChatFormatting.GRAY : ChatFormatting.AQUA));
                    hoverTips.add(new HoverTip(hit, tip, null));
                }
            }
        }

        // 中部：机器图标 + 青色流程箭头
        int outX = x + w - 5 - outSlotSize;
        int midX = startX + cols * (slot + gap) + Math.max(2, (outX - (startX + cols * (slot + gap)) - 18) / 2);
        int midY = y + boxH / 2;
        if (recipePreview != null) {
            recipePreview.drawCategoryIcon(g, step.recipeId(), midX + 2, midY - 12, 14);
        }
        int arrowY = midY + 4;
        int arrowColor = Color.ACCENT.value();
        g.fill(midX, arrowY, midX + 14, arrowY + 2, arrowColor);
        g.fill(midX + 11, arrowY - 2, midX + 13, arrowY + 4, arrowColor);
        g.fill(midX + 13, arrowY - 1, midX + 15, arrowY + 3, arrowColor);

        // 右侧：产出槽
        int outY = y + (boxH - outSlotSize) / 2;
        PlanUiDraw.slot(g, outX, outY, outSlotSize, outSlotSize, Color.ACCENT.value());
        ItemStack output = step.output().isEmpty() ? stepNode.displayStack : step.output();
        if (!output.isEmpty()) {
            FluidTokenRenderer.render(g, output, outX + 4, outY + 4);
            if (output.getCount() > 1) {
                String outQty = PlanRenderEngine.formatCompact(output.getCount());
                g.pose().pushPose();
                g.pose().translate(0, 0, 200);
                g.drawString(font, outQty, outX + outSlotSize - 2 - font.width(outQty), outY + outSlotSize - 9, 0xFFFFFFFF, true);
                g.pose().popPose();
            }
            if (outY + outSlotSize > clipTop && outY < clipBottom) {
                Rect hit = new Rect(outX, Math.max(outY, clipTop), outSlotSize,
                        Math.min(outY + outSlotSize, clipBottom) - Math.max(outY, clipTop));
                List<Component> outTip = new ArrayList<>(Screen.getTooltipFromItem(Minecraft.getInstance(), output));
                outTip.add(Component.translatable("rsi.plan.workspace.role_output",
                        FluidTokenRenderer.compactQuantity(output, Math.max(1, output.getCount())))
                        .withStyle(ChatFormatting.AQUA));
                hoverTips.add(new HoverTip(hit, outTip, null));
            }
        }
        return y + boxH;
    }

    private List<ConditionRow> buildStepNotes(PlanTreeNode target) {
        List<ConditionRow> notes = new ArrayList<>();
        if (target.prerequisiteBlocked && target.warnings.isEmpty()) {
            notes.add(new ConditionRow("", text("blocked_reason_generic").getString(),
                    Severity.ERROR, Color.ERROR, target));
        }
        for (Component w : target.warnings) {
            String val = cleanMessage(w);
            if (val.isEmpty()) continue;
            Severity sev = classifySeverity(w, target.prerequisiteBlocked, Set.of());
            notes.add(new ConditionRow("", val, sev, colorFor(sev), target));
        }
        if (target.parallelPlan != null) {
            ParallelPlan pp = target.parallelPlan;
            List<String> parts = new ArrayList<>();
            if (pp.workerCount() > 1) {
                parts.add(text("parallel_multi", pp.workerCount(), pp.shareSummary()).getString());
            } else if (pp.totalOperations() > 1) {
                parts.add(text("parallel_single", pp.totalOperations()).getString());
            }
            if (pp.fuelItems() > 0) parts.add(text("parallel_fuel", pp.fuelItems()).getString());
            if (pp.catalystItems() > 0) parts.add(text("parallel_catalyst", pp.catalystItems()).getString());
            if (pp.durabilityItems() > 0) parts.add(text("parallel_tool", pp.durabilityItems()).getString());
            if (!parts.isEmpty()) {
                notes.add(new ConditionRow("", String.join(" · ", parts), Severity.INFO, Color.ACCENT, target));
            }
            if (pp.limitedBy() != null && !pp.limitedBy().isBlank()) {
                String limitText = PlanRenderEngine.formatParallelLimit(pp.limitedBy());
                if (!limitText.isEmpty()) {
                    boolean warn = !"rsi.plan.parallel.limit.single_machine".equals(pp.limitedBy());
                    notes.add(new ConditionRow("", limitText,
                            warn ? Severity.WARNING : Severity.INFO,
                            warn ? Color.WARNING : Color.MUTED, target));
                }
            }
        }
        for (Component h : target.hints) {
            String val = cleanMessage(h);
            if (!val.isEmpty()) {
                notes.add(new ConditionRow("", val, Severity.INFO, Color.ACCENT, target));
            }
        }
        notes.sort(Comparator.comparingInt(row -> row.severity().ordinal()));
        return notes;
    }

    // ── 详情子页：标签选材 / 嵌入候选配方切换器 ────────────────────

    private void renderDetailSubpage(GuiGraphics g, int x, int y, int w, int h, int mouseX, int mouseY) {
        int pad = compact ? 6 : 8;
        int innerX = x + pad;
        int innerW = Math.max(1, w - pad * 2);
        int top = y + 6;
        List<Component> backStepTip = PlanTooltips.action("rsi.plan.tooltip.back_step_title",
                "rsi.plan.tooltip.back_step_body", "rsi.plan.tooltip.shortcut_esc");
        if (!variants) {
            String forgetLabel = Component.translatable("rsi.plan.recipe_picker.forget").getString();
            int forgetW = Math.min(Math.max(32, font.width(forgetLabel) + 12), Math.max(48, innerW * 2 / 5));
            int backW = Math.max(20, innerW - forgetW - 4);
            boolean canForget = recipes.canForgetPreference() && !waiting.getAsBoolean();
            drawBtn(g, text("back_step").getString(), innerX, top, backW, 18, false, true,
                    mouseX, mouseY, () -> { variants = false; recipePage = false; recipes.clearSearch(); resetSearch(); }, y, y + h);
            registerTip(new Rect(innerX, top, backW, 18), y, y + h, backStepTip);
            drawBtn(g, forgetLabel, innerX + backW + 4, top, forgetW, 18, false, canForget,
                    mouseX, mouseY, recipes::forgetCurrentPreference, y, y + h);
            registerTip(new Rect(innerX + backW + 4, top, forgetW, 18), y, y + h, PlanTooltips.of(
                    PlanTooltips.title(canForget ? ChatFormatting.AQUA : ChatFormatting.GRAY, "rsi.plan.recipe_picker.forget"),
                    PlanTooltips.body(canForget
                            ? "rsi.plan.tooltip.forget_preference" : "rsi.plan.tooltip.forget_preference_empty")));
        } else {
            drawBtn(g, text("back_step").getString(), innerX, top, innerW, 18, false, true,
                    mouseX, mouseY, () -> { variants = false; recipePage = false; recipes.clearSearch(); resetSearch(); }, y, y + h);
            registerTip(new Rect(innerX, top, innerW, 18), y, y + h, backStepTip);
        }
        top += 22;
        if (!previewFailure.isEmpty()) {
            List<String> lines = wrap(cleanMessage(previewFailure.get(0)), Math.max(20, innerW - 12));
            int bh = Math.max(18, 6 + lines.size() * (font.lineHeight + 1));
            PlanUiDraw.card(g, innerX, top, innerW, bh, Color.ERROR_SURFACE.value(), Color.ERROR.value(), Color.ERROR.value());
            int ly = top + 3;
            for (String line : lines) {
                g.drawString(font, line, innerX + 6, ly, Color.ERROR.value(), false);
                ly += font.lineHeight + 1;
            }
            top += bh + 4;
        }

        if (variants) {
            variantSearchBounds = new Rect(innerX, top, innerW, 18);
            PlanUiDraw.well(g, innerX, top, innerW, 18);
            search.setPosition(innerX + 6, PlanUiDraw.textCenterY(font, top, 18));
            search.setWidth(Math.max(10, innerW - 12));
            search.setTextColor(Color.TEXT.value());
            search.visible = search.active = true;
            search.render(g, mouseX, mouseY, 0);
            int listTop = top + 22;
            int listBottom = y + h - 4;
            List<VariantRow> matched = variantRows.stream()
                    .filter(r -> MaterialSearchMatcher.matches(r.title() + " " + r.detail(), r.detail(), search.getValue()))
                    .toList();
            int rowH = 28;
            variantMaxScroll = Math.max(0, matched.size() * (rowH + 3) - Math.max(1, listBottom - listTop));
            variantScroll = Math.max(0, Math.min(variantScroll, variantMaxScroll));
            g.enableScissor(x + 1, listTop, x + w - 1, listBottom);
            try {
                int ry = listTop - variantScroll;
                for (VariantRow row : matched) {
                    if (ry + rowH > listTop && ry < listBottom) {
                        Rect r = new Rect(innerX, ry, innerW - 4, rowH);
                        boolean hover = r.contains(mouseX, mouseY) && mouseY >= listTop && mouseY < listBottom;
                        PlanUiDraw.card(g, innerX, ry, innerW - 4, rowH,
                                hover ? Color.HOVER.value() : Color.SURFACE.value(),
                                row.color() == Color.ACCENT ? Color.ACCENT.value() : Color.BORDER.value(), 0);
                        int tx = innerX + 5;
                        if (!row.stack().isEmpty()) {
                            PlanUiDraw.slot(g, innerX + 4, ry + 4, 20, 20);
                            FluidTokenRenderer.render(g, row.stack(), innerX + 6, ry + 6);
                            tx = innerX + 28;
                        }
                        chrome.label(g, row.title(), tx, ry + 4, innerW - 8 - (tx - innerX), row.color());
                        chrome.label(g, row.detail(), tx, ry + 16, innerW - 8 - (tx - innerX), Color.MUTED);
                        Rect hit = new Rect(innerX, Math.max(ry, listTop), innerW - 4,
                                Math.min(ry + rowH, listBottom) - Math.max(ry, listTop));
                        actions.add(new Action(hit, () -> {
                            if (!waiting.getAsBoolean()) onMaterial.accept(node, row.stack());
                        }, null));
                        if (!row.stack().isEmpty()) {
                            hoverTips.add(new HoverTip(hit, List.of(), row.stack()));
                        } else {
                            registerTip(r, listTop, listBottom,
                                    PlanTooltips.action("rsi.plan.tooltip.auto_material_title",
                                            "rsi.plan.details.material_scope"));
                        }
                    }
                    ry += rowH + 3;
                }
            } finally {
                g.disableScissor();
            }
            drawScrollbar(g, x + w - 4, listTop, Math.max(1, listBottom - listTop), variantScroll, variantMaxScroll);
        } else if (node.containsCycle()) {
            List<String> lines = wrap(text("cycle").getString(), innerW);
            int ly = top + 4;
            for (String line : lines) {
                g.drawString(font, line, innerX, ly, Color.ERROR.value(), false);
                ly += font.lineHeight + 2;
            }
        } else {
            recipeVisible = true;
            recipes.layoutEmbedded(x + 2, top, Math.max(1, w - 4), Math.max(1, y + h - top - 3));
            recipes.render(g, mouseX, mouseY);
        }
    }


    public boolean mouseClicked(double x, double y, int button) {
        if (!contains(x, y)) { releaseFocus(); return false; }
        keyboardFocus = true;
        if (search.visible && button == 0
                && ((variantSearchBounds != null && variantSearchBounds.contains(x, y)) || search.mouseClicked(x, y, button))) {
            search.setFocused(true);
            search.mouseClicked(x, y, button);
            recipes.searchBox().setFocused(false);
            return true;
        }
        search.setFocused(false);
        if (recipeVisible && recipes.contains(x, y)) {
            if (!waiting.getAsBoolean()) recipes.mouseClicked(x, y, button);
            return true;
        }
        for (int i = actions.size() - 1; i >= 0; i--) {
            Action action = actions.get(i);
            if (!action.bounds().contains(x, y)) continue;
            if (button == 0 && action.leftClick() != null) {
                action.leftClick().run();
                return true;
            }
            if ((button == 1 || button == 2) && action.rightClick() != null) {
                action.rightClick().run();
                return true;
            }
        }
        return true;
    }

    public boolean mouseScrolled(double x, double y, double delta) {
        if (!contains(x, y)) return false;
        if (recipeVisible && recipes.contains(x, y)) return recipes.mouseScrolled(x, y, delta);
        if (mode == Mode.DETAIL && variants) {
            variantScroll = Math.max(0, Math.min(variantMaxScroll, variantScroll - (int) (delta * 28)));
            return true;
        }
        scroll = Math.max(0, Math.min(maxScroll, scroll - (int) (delta * 28)));
        return true;
    }

    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (mode == Mode.DETAIL) {
                if (variants || recipePage) {
                    variants = false;
                    recipePage = false;
                    recipes.clearSearch();
                    resetSearch();
                } else {
                    showSummary();
                }
                return true;
            }
            return false;
        }
        if (!keyboardFocus) return false;
        if (search.visible && search.isFocused()) {
            search.keyPressed(key, scan, modifiers);
            return true;
        }
        if (recipeVisible && !waiting.getAsBoolean()) {
            recipes.keyPressed(key, scan, modifiers);
            return true;
        }
        return false;
    }

    public boolean charTyped(char character, int modifiers) {
        if (!keyboardFocus) return false;
        if (search.visible && search.isFocused()) return search.charTyped(character, modifiers);
        return recipeVisible && recipes.charTyped(character, modifiers);
    }


    private void navigateStep(int delta) {
        if (stepNodes.isEmpty()) return;
        int idx = stepNodes.indexOf(node);
        if (idx < 0) idx = 0;
        PlanTreeNode target = stepNodes.get(Math.floorMod(idx + delta, stepNodes.size()));
        open(target);
        if (onFocusTreeNode != null) onFocusTreeNode.accept(target);
    }

    private void drawBtn(GuiGraphics g, String label, int x, int y, int w, int h,
                         boolean selected, boolean enabled, int mx, int my, Runnable click,
                         int clipTop, int clipBottom) {
        drawBtn(g, label, x, y, w, h, selected, enabled, mx, my, click, null, clipTop, clipBottom);
    }

    private void drawBtn(GuiGraphics g, String label, int x, int y, int w, int h,
                         boolean selected, boolean enabled, int mx, int my,
                         @Nullable Runnable click, @Nullable Runnable rightClick,
                         int clipTop, int clipBottom) {
        boolean visible = y + h > clipTop && y < clipBottom;
        boolean hover = visible && enabled && mx >= x && mx < x + w && my >= Math.max(y, clipTop) && my < Math.min(y + h, clipBottom);
        int fill = selected ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.BUTTON.value();
        int border = selected || hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
        PlanUiDraw.bevelButton(g, x, y, w, h, fill, border, selected);
        String text = chrome.fit(label, w - 4);
        g.drawString(font, text, x + (w - font.width(text)) / 2, PlanUiDraw.textCenterY(font, y, h),
                (!enabled ? Color.DISABLED : selected ? Color.ACCENT : Color.TEXT).value(), false);
        if (enabled && visible && (click != null || rightClick != null)) {
            Rect hit = new Rect(x, Math.max(y, clipTop), w, Math.min(y + h, clipBottom) - Math.max(y, clipTop));
            actions.add(new Action(hit, click, rightClick));
        }
    }

    private void drawConfigBtn(GuiGraphics g, String label, int x, int y, int w, int h,
                               boolean warningAccent, boolean enabled, Color textColor,
                               int mx, int my, @Nullable Runnable click, @Nullable Runnable rightClick,
                               int clipTop, int clipBottom) {
        boolean visible = y + h > clipTop && y < clipBottom;
        boolean hover = visible && enabled && mx >= x && mx < x + w && my >= Math.max(y, clipTop) && my < Math.min(y + h, clipBottom);
        int fill = warningAccent ? Color.WARNING_SURFACE.value()
                : hover ? Color.HOVER.value() : Color.BUTTON.value();
        int border = warningAccent ? Color.WARNING.value()
                : hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
        PlanUiDraw.bevelButton(g, x, y, w, h, fill, border, warningAccent);
        String visibleText = chrome.fit(label, w - 6);
        g.drawString(font, visibleText, x + (w - font.width(visibleText)) / 2,
                PlanUiDraw.textCenterY(font, y, h), textColor.value(), false);
        if (enabled && visible && (click != null || rightClick != null)) {
            Rect hit = new Rect(x, Math.max(y, clipTop), w, Math.min(y + h, clipBottom) - Math.max(y, clipTop));
            actions.add(new Action(hit, click, rightClick));
        }
    }

    private void registerTip(Rect raw, int clipTop, int clipBottom, List<Component> lines) {
        if (raw.bottom() <= clipTop || raw.y() >= clipBottom) return;
        Rect clipped = new Rect(raw.x(), Math.max(raw.y(), clipTop), raw.width(),
                Math.min(raw.bottom(), clipBottom) - Math.max(raw.y(), clipTop));
        hoverTips.add(new HoverTip(clipped, lines, null));
    }

    private void drawConditionsLink(GuiGraphics g, int x, int y, int w, int h, int count, Color countColor,
                                    int mx, int my, Runnable click, int clipTop, int clipBottom) {
        boolean visible = y + h > clipTop && y < clipBottom;
        boolean hover = visible && mx >= x && mx < x + w && my >= Math.max(y, clipTop) && my < Math.min(y + h, clipBottom);
        if (hover) g.fill(x - 1, y, x + w, y + h, PlanUiDraw.withAlpha(Color.HOVER.value(), 0xB0));
        int textY = PlanUiDraw.textCenterY(font, y, h);
        String prefix = (tipsExpanded ? "▾ " : "▸ ")
                + Component.translatable("rsi.plan.details.conditions", "").getString().strip();
        String sep = " · ";
        Component numComp = Component.literal(String.valueOf(count)).withStyle(ChatFormatting.BOLD);
        int cx = x;
        int maxRight = x + w;
        int titleCol = hover ? Color.ACCENT.value() : Color.TEXT.value();
        String fittedPrefix = chrome.fit(prefix, Math.max(10, maxRight - cx - font.width(sep) - font.width(numComp)));
        g.drawString(font, fittedPrefix, cx, textY, titleCol, false);
        cx += font.width(fittedPrefix);
        if (cx + font.width(sep) + font.width(numComp) <= maxRight) {
            g.drawString(font, sep, cx, textY, Color.MUTED.value(), false);
            cx += font.width(sep);
            g.drawString(font, numComp, cx, textY, countColor.value(), false);
        }
        if (visible && click != null) {
            Rect hit = new Rect(x, Math.max(y, clipTop), w, Math.min(y + h, clipBottom) - Math.max(y, clipTop));
            actions.add(new Action(hit, click, null));
        }
    }

    private void drawScrollbar(GuiGraphics g, int trackX, int top, int trackH, int cur, int max) {
        if (max <= 0 || trackH <= 10) return;
        int thumbH = Math.min(trackH, Math.max(10, trackH * trackH / (trackH + max)));
        int thumbY = top + (trackH - thumbH) * cur / max;
        g.fill(trackX, top, trackX + 2, top + trackH, Color.SURFACE.value());
        g.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, Color.ACCENT.value());
    }

    private void resetSearch() {
        variantScroll = 0;
        search.setValue("");
        search.setFocused(false);
        recipes.searchBox().setFocused(false);
    }

    private List<String> wrap(String value, int width) {
        List<String> lines = new ArrayList<>();
        for (String paragraph : value.split("\\R", -1)) {
            if (paragraph.isEmpty()) { lines.add(""); continue; }
            String remaining = paragraph;
            while (!remaining.isEmpty()) {
                String line = font.plainSubstrByWidth(remaining, Math.max(1, width));
                if (line.isEmpty()) line = remaining.substring(0, remaining.offsetByCodePoints(0, 1));
                lines.add(line);
                remaining = remaining.substring(line.length()).stripLeading();
            }
        }
        return lines;
    }

    private String resolveWorkstationName(PlanStep step) {
        if (step == null) return "";
        if (step.modType() != null) {
            String bound = PlanRenderEngine.findBoundMachineLabel(step.modType().id(), step.recipeId());
            if (bound != null && !bound.isBlank()) return bound;
        }
        if (recipePreview != null) {
            var station = recipePreview.workstationName(step.recipeId());
            if (station.isPresent() && !station.get().getString().isBlank()) {
                return station.get().getString();
            }
        }
        return step.modType() != null
                ? PlanRenderEngine.formatMachineLabel(step)
                : Component.translatable("rsi.plan.workspace.recursive_crafting").getString();
    }

    private static String plainQty(ItemStack stack, long amount) {
        String num = PlanRenderEngine.formatCompact(amount);
        return FluidTokenItem.isToken(stack) ? num + " mB" : num;
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("rsi.plan.details." + key, args);
    }
}

package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.util.SharedText;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionRequestPacket;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.recipe.viewer.LongTravailCrownRecipes;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.client.recipe.JeiCraftingPlanContext;
import com.huanghuang.rsintegration.mods.apotheosis.ApothSpawnerPlanTarget;
import com.huanghuang.rsintegration.mods.apotheosis.network.ApothSpawnerExecutePacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.crafting.CraftingResolver;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressOverlay;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressTracker;
import com.huanghuang.rsintegration.crafting.planning.PlanningRequestIds;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection.Source;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.TooltipFlag;
import net.minecraftforge.fml.ModList;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.client.gui.CraftingGlassBackground;
import com.huanghuang.rsintegration.client.gui.CraftingThemeDecoration;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.PlanResponseRequestState.Confirmation;
import com.huanghuang.rsintegration.crafting.plan.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.batch.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.batch.PrepareIntermediateMaterialsPacket;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.storage.StorageNetworkDescriptor;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.crafting.tree.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.JeiSubtreeBuilder;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeRenderer;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.crafting.tree.SelectedPath;
import com.huanghuang.rsintegration.client.input.GuiNavStack;
import com.huanghuang.rsintegration.machine.client.BindingBackendResolver;
import com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelJeiBridge;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import com.huanghuang.rsintegration.network.machine.bd.BeyondDimensionsOpenBoundMachineGuiPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import org.lwjgl.glfw.GLFW;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidSupport;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.*;

@OnlyIn(Dist.CLIENT)
public final class CraftingPlanScreen extends Screen {

    private final PlanExtensionState planExtensions = new PlanExtensionState();
    private boolean publishPlanExtensions = true;
    private List<String> extensionSummaries = List.of();

    private PlanInventoryClientState inventoryState;
    private final Map<IngredientKey, List<PlanTreeNode>> inventoryNodes = new HashMap<>();

    /** 材料包不进入 updatePlan：不重建树、控件或滚动位置。 */
    public void updateInventory(PlanInventoryUpdatePacket packet) {
        if (inventoryState == null || !inventoryState.accept(packet)) return;
        if (inventoryState.status() == PreviewInventoryModel.Status.QUOTE_CHANGED
                && externalRequest == null && !responseRequests.waitingForPreview()) {
            stopInventoryWatch();
            refreshPlan();
            return;
        }
        this.plan = inventoryState.view();
        for (IngredientKey key : inventoryState.changed()) {
            PlanResponse.Availability value = plan.materials().get(key);
            if (value == null) continue;
            for (PlanTreeNode node : inventoryNodes.getOrDefault(key, List.of())) {
                node.available = value.available();
                node.needed = value.needed();
                node.missingCount = value.missingCount();
            }
        }
        JeiCraftingPlanContext.INSTANCE.updateMaterials(plan, inventoryState.changed());
        if (detailsPanel != null) detailsPanel.updateInventory(plan);
        if (materialTable != null) materialTable.update(plan, treeModel == null ? null : treeModel.root);
        if (externalRequest == null && !publishPlanExtensions && !responseRequests.waitingForPreview()
                && !inventoryState.changed().isEmpty()) {
            planExtensions.update(plan, materialSources, true, minecraft);
        }
        updateConfirmButton();
    }

    private void watchInventory() {
        if (externalRequest != null || !plan.supportsLiveInventory() || responseRequests.waitingForPreview()) return;
        if (inventoryState != null && inventoryState.needsResync()) stopInventoryWatch();
        if (inventoryState != null) return;
        inventoryState = new PlanInventoryClientState(responseRequests.activeRequestId(), PlanningRequestIds.next(), plan);
        BatchCraftNetworkHandler.CHANNEL.sendToServer(new PlanInventoryWatchPacket(
                inventoryState.requestId, inventoryState.watchId, true));
    }

    private void stopInventoryWatch() {
        if (inventoryState == null) return;
        BatchCraftNetworkHandler.CHANNEL.sendToServer(new PlanInventoryWatchPacket(
                inventoryState.requestId, inventoryState.watchId, false));
        inventoryState = null;
    }

    private static final Path PLAN_PREFS_PATH =
            ClientPlanningPreferences.preferencesPath();

    private PlanResponse plan;
    // 实时库存只更新展示，不改变服务端已发布预览的执行资格。
    private PlanResponse executionPreview;
    private int currentRepeat = 1;
    private final PlanResponseRequestState responseRequests;
    private int selectedMachineIndex = -1;
    private MachineSelectionMode machineSelectionMode = MachineSelectionMode.AUTO;
    @Nullable
    private EditBox repeatCountBox;
    private boolean updatingRepeatCountBox;
    private int planRefreshTick = -1;
    private int lastRefreshCount = 1;
    private int ticksOpen;
    private long previewStartedAt;
    @Nullable private Component previewFeedback;
    private Color previewFeedbackColor = Color.MUTED;
    @Nullable private Component toastMessage;
    private Color toastColor = Color.ACCENT;
    private long toastExpiresAt;
    private int mouseX, mouseY;

    // ── Recipe-tree view (v3.4) ──────────────────────────────────
    private PlanTreeModel treeModel;
    private final SelectedPath selectedPath = new SelectedPath();
    private final PlanTreeLayout treeLayout = new PlanTreeLayout();
    private PlanTreeRenderer treeRenderer;
    private final RecipePreviewRenderer recipePreview = new RecipePreviewRenderer();
    // Camera — logical→screen transform is screenX = logicalX*zoom + panX.
    private double treeZoom = 1.0;
    private double treePanX, treePanY;
    private boolean treeCameraInit;
    private final PlanTreeMouseGesture<PlanTreeNode> treeMouseGesture = new PlanTreeMouseGesture<>();
    // Tree viewport rect (screen space), set each render for hit-testing / centering.
    private int treeViewLeft, treeViewTop, treeViewRight, treeViewBottom;
    private int treeContentTop;
    private boolean onlyMissingTree;
    private OutputDestination outputDestination;
    private MaterialSourceSelection materialSources = CraftingPlanPreferences.load(PLAN_PREFS_PATH).materialSources();
    private enum Popover { NONE, QUANTITY, SOURCES, MACHINES }
    private Popover openPopover = Popover.NONE;
    private int machinesPopoverScroll, machinesPopoverMaxScroll;
    @Nullable
    private StorageReference storageReference;
    private List<StorageNetworkDescriptor> storageNetworks = List.of();
    /** Per-operation opt-in; strict terminal crafting remains the default. */
    private boolean partialPreparation;
    private final Set<Integer> heldConfirmationKeys = new HashSet<>();
    @Nullable
    private PlanUiButton confirmButton;
    // 候选配方与主视图共用服务器分支选择，右侧面板只负责展示和导航。
    private RecipeCandidatePanel recipeCandidatePanel;
    private PlanDetailsPanel detailsPanel;
    private PlanWorkspaceLayout workspace;
    private PlanWorkspaceChrome chrome;
    private CraftingThemeButton themeButton;
    private PlanMaterialTable materialTable;
    private final PlanTreeMiniMap miniMap = new PlanTreeMiniMap();
    private EditBox workspaceSearch;
    private PlanTreeSearchPanel treeSearch;
    private Rect workspaceSearchBounds;
    private PlanUiButton cancelButton;
    // Storage-First: 默认进入高密度物料清单，合成树按需切换
    private boolean materialView = true, embersDetailsOpen;
    private int embersScroll;
    @Nullable
    private PendingCandidateSwitch pendingCandidateSwitch;
    @Nullable
    private PendingMaterialChoice pendingMaterialChoice;
    private final Map<String, ItemStack> materialLocks = new LinkedHashMap<>();
    /** 从偏好文件载入的软材料选择，只用于回显，不进入本次会话的硬锁。 */
    private final Map<String, ItemStack> preferredMaterials = new LinkedHashMap<>();
    /** NoRecipe 会把步骤变成叶子；保留最近步骤作为当场撤回的候选上下文。 */
    private final Map<IngredientKey, PlanStep> candidateStepHistory = new LinkedHashMap<>();
    private record PendingCandidateSwitch(IngredientKey key,
                                          SelectedPath.BranchSnapshot previous,
                                          CraftingPlanPreferences.Snapshot preferences) {}

    private int embersPedestalY;
    private int embersPedestalH;
    private int embersCardsH;          // pedestal cards height (mode toggle sits below)
    private boolean embersInferMode;   // current mode toggle state
    private boolean showEmbersModeToggle; // config-gated: only when Calculate is enabled
    private int embersModeY;           // mode toggle row Y
    private int embersModeCalcX, embersModeCalcY, embersModeCalcW, embersModeCalcH;
    private int embersModeInferX, embersModeInferY, embersModeInferW, embersModeInferH;

    // Deferred tooltip — set during draw, rendered after all scissors disabled
    private ItemStack hoveredItemForTooltip = ItemStack.EMPTY;
    private List<Component> hoveredStepWarnings = List.of();
    @Nullable
    private ResourceLocation hoveredRecipePreviewId;
    @Nullable
    private PlanTreeNode hoveredRecipePreviewNode;
    private int hoveredTooltipX, hoveredTooltipY;
    private long hoveredTooltipAvail, hoveredTooltipNeeded;
    /** 当前悬停的是否为引用节点（成本已在树中别处展开）。 */
    private boolean hoveredTooltipReference;
    /** 当前悬停的是否为顶栏目标产物槽位。 */
    private boolean hoveredTooltipIsRoot;

    /** 外部终端复用计划树，同时保留自己的执行入口与父界面。 */
    public interface RequestHandler {
        void request(boolean preview, long requestId, Map<String, String> forced,
                     Map<String, ItemStack> locks, PlanningPreferences preferences);
    }

    private final RequestHandler externalRequest;
    private final Runnable returnToParent;

    public CraftingPlanScreen(PlanResponse plan, long requestId,
                              RequestHandler externalRequest, Runnable returnToParent) {
        super(plan.isQuestSubmission()
                ? Component.translatable("rsi.ftb_quest.plan_title", plan.targetName())
                : Component.translatable("rsi.plan.title", plan.targetResult().getHoverName().getString()));
        this.plan = plan;
        this.executionPreview = plan;
        this.externalRequest = externalRequest;
        this.returnToParent = returnToParent;
        this.responseRequests = new PlanResponseRequestState(requestId, plan.recipeId());
        this.currentRepeat = clampRepeatCount(plan.repeatCount());
        this.lastRefreshCount = currentRepeat;
        this.outputDestination = hasStorageBackend()
                ? CraftingPlanPreferences.loadOutputDestination(PLAN_PREFS_PATH)
                : OutputDestination.PLAYER_INVENTORY;
        this.storageReference = plan.storageReference();
        this.storageNetworks = plan.storageNetworks();
        // 规划统一展示递归树，选材、配方预览与材料账单放入同一侧栏。
        this.treeRenderer = new PlanTreeRenderer(Minecraft.getInstance().font);
        this.treeRenderer.setIconRenderer(recipePreview::drawCategoryIcon);
        this.treeRenderer.setWorkstationNameResolver(this::resolveTreeWorkstationName);
        loadStoredMaterialChoices();
        rebuildTreeModel(true);
        JeiCraftingPlanContext.INSTANCE.activate(plan);
    }

    protected CraftingPlanScreen(PlanResponse plan, long requestId) {
        this(plan, requestId, null, null);
    }

    /** Exposed for {@link PlanResponsePacket} dedup check. */
    public String getRecipeId() {
        return plan.recipeId();
    }

    public long activeRequestId() {
        return responseRequests.activeRequestId();
    }

    @Override
    public void onClose() {
        preserveLatestPreview();
        stopInventoryWatch();
        if (responseRequests.pending()) {
            PlanBackgroundClient.detach(responseRequests.activeRequestId());
        }
        if (returnToParent != null) {
            returnToParent.run();
            return;
        }
        super.onClose();
    }

    @Override
    public void removed() {
        preserveLatestPreview();
        if (responseRequests.pending()) PlanBackgroundClient.detach(responseRequests.activeRequestId());
        stopInventoryWatch();
        planExtensions.newPlan();
        publishPlanExtensions = true;
        treeMouseGesture.cancel();
        super.removed();
    }

    private void preserveLatestPreview() {
        if (minecraft == null || minecraft.player == null) return;
        commitRepeatCountInput();
        // 退出时不能丢失尚在防抖中的最终数量；发出一次后转后台保存结果。
        if (responseRequests.refreshScheduled()) refreshPlan();
    }

    public boolean acceptResponse(long requestId, PlanResponse newPlan) {
        if (!responseRequests.accept(requestId, newPlan.recipeId())) {
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-PlanPkt] Dropping unrelated response: request={} recipe={} expectedRequest={} expectedRecipe={}",
                    requestId, newPlan.recipeId(), responseRequests.activeRequestId(),
                    responseRequests.expectedRecipeId());
            return false;
        }
        // 新数量尚未发出时，旧请求的响应不能覆盖当前输入。
        if (responseRequests.refreshScheduled()) return true;
        if (newPlan.recipeId() == null || newPlan.recipeId().isEmpty()) {
            if (minecraft != null && minecraft.player != null) {
                List<Component> warnings = displayWarnings(newPlan);
                if (!warnings.isEmpty()) {
                    minecraft.player.displayClientMessage(warnings.get(0), false);
                }
            }
            rollbackPendingCandidateSwitch();
            reopenPendingCandidates(displayWarnings(newPlan));
            updateConfirmButton();
            return true;
        }
        // 预览失败且没有目标步骤时不要清空当前可用计划。压缩/分解配方很容易
        // 形成 锭→块→锭 的闭环；若直接替换计划树，原节点会消失，玩家就无法
        // 从候选面板切回上一条配方。
        if (externalRequest == null && PlanPreviewDecision.keepCurrentPlan(
                plan, newPlan, pendingCandidateSwitch != null || pendingMaterialChoice != null)) {
            responseRequests.requireRetry();
            if (minecraft != null && minecraft.player != null) {
                List<Component> warnings = displayWarnings(newPlan);
                minecraft.player.displayClientMessage(warnings.isEmpty()
                        ? Component.translatable("rsi.plan.status_fail")
                        : warnings.get(0), false);
            }
            rollbackPendingCandidateSwitch();
            reopenPendingCandidates(displayWarnings(newPlan));
            updateConfirmButton();
            return true;
        }
        updatePlan(newPlan);
        if (newPlan.canConfirmExecution()) {
            previewFeedback = workspaceText("recalculated");
            previewFeedbackColor = Color.READY;
        }
        return true;
    }

    /** Update plan data in-place (OR-path switch, repeat-count change, etc.).
     *  Avoids creating a new screen which would lose UI state. */
    public void updatePlan(PlanResponse newPlan) {
        stopInventoryWatch();
        planExtensions.newPlan();
        publishPlanExtensions = true;
        MachineCandidateView previous = selectedMachineCandidate();
        this.plan = newPlan;
        this.executionPreview = newPlan;
        this.currentRepeat = clampRepeatCount(newPlan.repeatCount());
        this.lastRefreshCount = currentRepeat;
        JeiCraftingPlanContext.INSTANCE.activate(newPlan);
        // The server response is authoritative.  Accepting only non-null
        // references leaves a stale RS selection alive after a backend switch
        // or an unavailable network response.
        this.storageReference = newPlan.storageReference();
        this.storageNetworks = newPlan.storageNetworks();
        if (previous != null) {
            selectedMachineIndex = findMachineCandidate(previous.dimension(), previous.x(), previous.y(), previous.z());
            if (selectedMachineIndex < 0) {
                selectedMachineIndex = -1;
                machineSelectionMode = MachineSelectionMode.AUTO;
            }
        }
        commitPendingCandidateSwitch();
        pendingCandidateSwitch = null;
        pendingMaterialChoice = null;
        loadStoredMaterialChoices();
        rebuildTreeModel(false);
        this.clearWidgets();
        this.init();
    }

    private int findMachineCandidate(String dimension, int x, int y, int z) {
        List<MachineCandidateView> candidates = plan.machineCandidates();
        for (int i = 0; i < candidates.size(); i++) {
            MachineCandidateView candidate = candidates.get(i);
            if (candidate.dimension().equals(dimension) && candidate.x() == x
                    && candidate.y() == y && candidate.z() == z) return i;
        }
        return -1;
    }

    @Nullable
    private MachineCandidateView selectedMachineCandidate() {
        List<MachineCandidateView> candidates = plan == null ? List.of() : plan.machineCandidates();
        return selectedMachineIndex >= 0 && selectedMachineIndex < candidates.size()
                ? candidates.get(selectedMachineIndex) : null;
    }

    /**
     * Build (or rebuild) the client-side recipe tree from the current {@link #plan},
     * preserving collapse state and branch selections across rebuilds via IngredientKey
     * reconciliation (v3.4 §4.3). On the first build, alternatives auto-select to the
     * server-chosen recipe ({@link SelectedPath#initDefaults}).
     */
    private void rebuildTreeModel(boolean firstBuild) {
        Set<PlanTreeModel.CollapseKey> collapsed = new LinkedHashSet<>();
        if (treeModel != null) {
            PlanTreeModel.collectCollapsedNodes(treeModel.root, collapsed);
        }

        treeModel = PlanTreeModel.from(plan);
        inventoryNodes.clear();
        Deque<PlanTreeNode> inventoryQueue = new ArrayDeque<>();
        inventoryQueue.add(treeModel.root);
        while (!inventoryQueue.isEmpty()) {
            PlanTreeNode node = inventoryQueue.removeFirst();
            inventoryNodes.computeIfAbsent(node.key, ignored -> new ArrayList<>()).add(node);
            if (node.step != null && !node.referenceOnly) {
                candidateStepHistory.put(node.key, node.step);
            }
            inventoryQueue.addAll(node.children);
        }
        PlanTreeModel.applyCollapsedNodes(treeModel.root, collapsed);
        JeiSubtreeBuilder.enrichCarousels(treeModel.root, materialDisplayLocks());
        recipePreview.clear();

        selectedPath.bindTree(treeModel);
        if (firstBuild) {
            selectedPath.initDefaults();
        }
        treeLayout.markDirty();

        if (RSIntegrationConfig.DIAGNOSTIC_VERBOSE_LOGGING.get()) {
            StringBuilder sb = new StringBuilder("\n[PlanTree] rebuild firstBuild=").append(firstBuild)
                    .append(" pendingBranches=").append(selectedPath.pendingBranches());
            dumpTree(treeModel.root, sb);
            RSIntegrationMod.debug(sb.toString());
        }
    }

    private void dumpTree(PlanTreeNode node, StringBuilder sb) {
        sb.append('\n');
        for (int i = 0; i < node.depth; i++) sb.append("  ");
        sb.append("- ").append(node.displayStack.getHoverName().getString())
                .append(" x").append(node.amount)
                .append(node.step == null ? " [leaf]" : "")
                .append(node.hasAlternatives() ? " [alt]" : "")
                .append(node.cycle ? " [cycle]" : "")
                .append(" (").append(node.available).append('/').append(node.needed).append(')');
        for (PlanTreeNode child : node.children) dumpTree(child, sb);
    }

    @Override
    protected void init() {
        super.init();
        treeMouseGesture.cancel();
        Font font = minecraft.font;
        if (recipeCandidatePanel == null) {
            recipeCandidatePanel = new RecipeCandidatePanel(font, recipePreview,
                    this::selectTreeBranch, this::cancelStockOnly,
                    this::forgetRecipePreference, this::recipeExclusionChanged, PLAN_PREFS_PATH,
                    this::bookmarkAllMissingMaterials,
                    () -> !MissingMaterialBookmarkList.bookmarkableItems(plan).isEmpty());
        }
        if (detailsPanel == null) {
            detailsPanel = new PlanDetailsPanel(font, recipeCandidatePanel, recipePreview, this::candidateNodeFor,
                    this::selectMaterial, node -> navigateToNode(node, true),
                    (stack, count) -> bookmarkMissingMaterial(stack),
                    this::bookmarkAllMissingMaterials, responseRequests::calculating,
                    this::refreshPlan, this::openRecipeInJei, new PlanDetailsPanel.MachineControl() {
                        @Override public MachineSelectionMode mode() { return machineSelectionMode; }
                        @Override public int selectedIndex() { return selectedMachineIndex; }
                        @Override public void selectMode(MachineSelectionMode mode) {
                            machineSelectionMode = mode;
                            if (mode != MachineSelectionMode.AUTO && selectedMachineIndex < 0) {
                                selectedMachineIndex = plan.machineCandidates().stream()
                                        .filter(candidate -> candidate.state() == MachineCandidateView.State.READY)
                                        .findFirst().map(candidate -> plan.machineCandidates().indexOf(candidate)).orElse(-1);
                            }
                        }
                        @Override public void selectCandidate(int index) {
                            selectedMachineIndex = index;
                            if (machineSelectionMode == MachineSelectionMode.AUTO) machineSelectionMode = MachineSelectionMode.PREFERRED;
                        }
                        @Override public void openTarget() { onOpenMachine(); }
                    });
            detailsPanel.setOrderControlsSupplier(this::buildOrderControls);
            detailsPanel.setFocusTreeNode(this::focusNodeInTree);
        }
        detailsPanel.update(plan, executionPreview, treeModel.root, displayWarnings(plan));
        addWidget(recipeCandidatePanel.searchBox());
        addWidget(detailsPanel.searchBox());
        int contentW = width - 40;

        // Embers alchemy pedestal layout height
        boolean hasEmbers = plan.embersCode() != null
                && plan.embersAspectNames() != null
                && plan.embersInputNames() != null;
        boolean canInfer = plan.embersCanInfer();
        if (hasEmbers && plan.embersCode().length > 0) {
            int pedestalCount = plan.embersCode().length;
            int cardsPerRow = Math.max(1, Math.min(pedestalCount, (contentW - 16) / 68));
            embersCardsH = font.lineHeight + 18 + 48 * ((pedestalCount + cardsPerRow - 1) / cardsPerRow);
        } else {
            embersCardsH = 0;
        }
        // Show mode toggle only when both modes are available (calc enabled AND tablet bound)
        int embersModeH = (showEmbersModeToggle = canInfer && embersCalcEnabled()) ? 28 : 0;
        embersPedestalH = embersCardsH + embersModeH;
        // Default mode: Calculate if code is known (from cache or computed), Infer otherwise
        embersInferMode = !hasEmbers;

        createRepeatCountInput(font);

        chrome = new PlanWorkspaceChrome(font);
        PlanWorkspaceLayout initialLayout = PlanWorkspaceLayout.create(width, height, true, PlanUiConfig.panelWidth());
        themeButton = addRenderableWidget(new CraftingThemeButton(
                initialLayout.header().x() + 5,
                initialLayout.header().y() + (initialLayout.header().height() - CraftingThemeButton.SIZE) / 2, true));
        themeButton.setWheelViewport(width, height);
        materialTable = new PlanMaterialTable(font, this::centerOnKey,
                (stack, count) -> bookmarkMissingMaterial(stack),
                this::bookmarkAllMissingMaterials);
        materialTable.setRecipePreview(recipePreview);
        materialTable.setInspectNode(node -> {
            openPopover = Popover.NONE;
            detailsPanel.open(node);
        });
        materialTable.update(plan, treeModel.root);
        String oldSearch = workspaceSearch == null ? "" : workspaceSearch.getValue();
        workspaceSearch = new PlanFlatEditBox(font, 0, 0, 100, 14, workspaceText("search"));
        workspaceSearch.setBordered(false);
        workspaceSearch.setHint(workspaceText("search"));
        workspaceSearch.setMaxLength(100);
        treeSearch = new PlanTreeSearchPanel(font, node -> navigateToNode(node, true));
        treeSearch.update(treeModel.root);
        workspaceSearch.setResponder(value -> {
            materialTable.search(value);
            treeSearch.search(value);
            if (materialView || embersDetailsOpen || !workspaceSearch.isFocused()) treeSearch.close();
        });
        workspaceSearch.setValue(oldSearch);
        addWidget(workspaceSearch);
        confirmButton = addRenderableWidget(new PlanUiButton(0, 0, 150, 22,
                Component.empty(), button -> onConfirm()).primary());
        cancelButton = addRenderableWidget(new PlanUiButton(0, 0, 48, 22,
                Component.translatable("rsi.plan.cancel"), button -> onClose()));
        cancelButton.setTooltip(PlanTooltips.toWidgetTooltip(PlanTooltips.action(
                "rsi.plan.cancel", "rsi.plan.tooltip.cancel_body", "rsi.plan.tooltip.shortcut_esc")));
        updateConfirmButton();
        layoutWorkspace();
    }

    private Component executionActionLabel(Confirmation confirmation, PlanConfirmationAction inventoryAction) {
        if (confirmation == Confirmation.BLOCKED && plan.outcome().incomplete()) return workspaceText("draft_only");
        if (confirmation == Confirmation.WAIT) {
            return Component.translatable("rsi.plan.confirm_waiting");
        }
        if (confirmation == Confirmation.RECALCULATE && responseRequests.refreshRequired()) {
            return Component.translatable("rsi.plan.recalculate");
        }
        if (partialPreparation) return Component.translatable("rsi.plan.prepare.action");
        if (inventoryAction.labelKey != null) return Component.translatable(inventoryAction.labelKey);
        if (plan.isQuestSubmission()) return Component.translatable("rsi.ftb_quest.submit");
        return Component.translatable(selectedPath.isDirty()
                ? "rsi.plan.confirm_branches" : "rsi.plan.confirm");
    }

    private PlanConfirmationAction inventoryConfirmationAction() {
        return PlanConfirmationAction.forPlan(executionPreview,
                inventoryState == null ? null : inventoryState.status());
    }

    private void updateConfirmButton() {
        if (confirmButton == null) return;
        PlanConfirmationAction inventoryAction = inventoryConfirmationAction();
        Confirmation confirmation = confirmation(inventoryAction);
        confirmButton.setMessage(executionActionLabel(confirmation, inventoryAction));
        confirmButton.active = confirmation == Confirmation.EXECUTE || confirmation == Confirmation.RECALCULATE;
        confirmButton.tone(switch (confirmation) {
            case EXECUTE -> PlanUiButton.Tone.READY;
            case RECALCULATE -> PlanUiButton.Tone.AMBER;
            case WAIT, BLOCKED -> PlanUiButton.Tone.BLOCKED;
        });
        if (externalRequest == null) {
            confirmButton.setTooltip(buildConfirmButtonTooltip(confirmation));
        } else {
            confirmButton.setTooltip(null);
        }
    }

    @Nullable
    private Tooltip buildConfirmButtonTooltip(Confirmation confirmation) {
        ChatFormatting titleColor;
        String bodyKey;
        if (confirmation == Confirmation.BLOCKED) {
            boolean draft = plan.outcome().incomplete();
            titleColor = draft ? ChatFormatting.GOLD : ChatFormatting.RED;
            bodyKey = draft ? "rsi.plan.confirm.tip.draft" : "rsi.plan.confirm.tip.blocked";
        } else if (confirmation == Confirmation.WAIT) {
            titleColor = ChatFormatting.GOLD;
            bodyKey = "rsi.plan.confirm.tip.waiting";
        } else if (confirmation == Confirmation.RECALCULATE) {
            titleColor = ChatFormatting.GOLD;
            bodyKey = "rsi.plan.confirm.tip.recalculate";
        } else if (partialPreparation) {
            titleColor = ChatFormatting.AQUA;
            bodyKey = "rsi.plan.confirm.tip.prepare";
        } else if (selectedPath.isDirty()) {
            titleColor = ChatFormatting.AQUA;
            bodyKey = "rsi.plan.confirm.tip.custom";
        } else {
            titleColor = ChatFormatting.GREEN;
            bodyKey = "rsi.plan.confirm.tip.execute";
        }
        Component title = confirmButton.getMessage().copy().withStyle(titleColor);
        Component body = PlanTooltips.body(bodyKey);
        Component notice = (confirmation == Confirmation.EXECUTE && planUsesBoundMachine())
                ? PlanTooltips.hint("rsi.plan.machine_clear_notice")
                : null;
        return PlanTooltips.toWidgetTooltip(PlanTooltips.of(title, body, notice));
    }

    private boolean planUsesBoundMachine() {
        if (plan != null && !plan.machineCandidates().isEmpty()) return true;
        return treeModel != null && hasBoundMachineStep(treeModel.root);
    }

    private static boolean hasBoundMachineStep(@Nullable PlanTreeNode node) {
        if (node == null) return false;
        if (node.step != null && node.step.modType() != null && !node.step.modType().isVirtual()) return true;
        for (PlanTreeNode child : node.children) {
            if (hasBoundMachineStep(child)) return true;
        }
        return false;
    }

    private Confirmation confirmation(PlanConfirmationAction inventoryAction) {
        return responseRequests.confirmation(plan.outcome().incomplete(),
                !partialPreparation && inventoryAction.replan,
                partialPreparation || executionPreview.canConfirmExecution());
    }

    private void createRepeatCountInput(Font font) {
        if (externalRequest != null) return;
        repeatCountBox = new PlanFlatEditBox(font, 0, 0,
                40, 14, Component.translatable("rsi.plan.repeat_count"));
        repeatCountBox.setBordered(false);
        repeatCountBox.setTextColor(Color.MUTED.value());
        repeatCountBox.setTextColorUneditable(Color.MUTED.value());
        repeatCountBox.setMaxLength(Integer.toString(repeatCountLimit()).length());
        repeatCountBox.setFilter(value -> value.isEmpty()
                || value.chars().allMatch(Character::isDigit));
        updatingRepeatCountBox = true;
        repeatCountBox.setValue(Integer.toString(currentRepeat));
        updatingRepeatCountBox = false;
        repeatCountBox.setResponder(this::onRepeatCountEdited);
        addWidget(repeatCountBox);
    }

    private void onRepeatCountEdited(String value) {
        if (updatingRepeatCountBox || value.isEmpty()) return;
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1L) return;
            int normalized = clampRepeatCount(parsed);
            setRepeatCount(normalized, parsed != normalized);
        } catch (NumberFormatException ignored) {
            setRepeatCount(repeatCountLimit(), true);
        }
    }

    private void setRepeatCount(int count, boolean updateInput) {
        int normalized = externalRequest == null ? clampRepeatCount(count) : 1;
        boolean changed = normalized != currentRepeat;
        currentRepeat = normalized;
        if (updateInput && repeatCountBox != null
                && !Integer.toString(normalized).equals(repeatCountBox.getValue())) {
            updatingRepeatCountBox = true;
            repeatCountBox.setValue(Integer.toString(normalized));
            updatingRepeatCountBox = false;
        }
        if (changed) requestPlanRefresh();
    }

    private void applyRepeatCountOffset(int offset) {
        setRepeatCount(clampRepeatCount(PlanQuantityControls.applyOffset(currentRepeat, offset)), true);
    }

    private void commitRepeatCountInput() {
        if (repeatCountBox == null) return;
        long requested = currentRepeat;
        try {
            if (!repeatCountBox.getValue().isEmpty()) {
                requested = Long.parseLong(repeatCountBox.getValue());
            }
        } catch (NumberFormatException ignored) {
            requested = repeatCountLimit();
        }
        setRepeatCount(clampRepeatCount(requested), true);
    }

    private void focusRepeatCountInput() {
        if (repeatCountBox == null) return;
        setFocused(repeatCountBox);
        repeatCountBox.setFocused(true);
        repeatCountBox.setCursorPosition(repeatCountBox.getValue().length());
        repeatCountBox.setHighlightPos(0);
    }

    private void unfocusRepeatCountInput() {
        if (repeatCountBox == null || !repeatCountBox.isFocused()) return;
        commitRepeatCountInput();
        repeatCountBox.setFocused(false);
        setFocused(null);
    }

    private void selectOutputDestination(OutputDestination destination) {
        if (!hasStorageBackend()) {
            outputDestination = OutputDestination.PLAYER_INVENTORY;
            return;
        }
        OutputDestination selected = destination == null
                ? OutputDestination.RS_NETWORK : destination;
        if (selected == outputDestination) return;
        outputDestination = selected;
        if (!CraftingPlanPreferences.saveOutputDestination(PLAN_PREFS_PATH, selected)) {
            RSIntegrationMod.LOGGER.debug("[RSI-Plan] Failed to save output destination preference");
        }
    }

    private void toggleMaterialSource(Source source) {
        materialSources = materialSources.toggle(source);
        stopInventoryWatch();
        if (!CraftingPlanPreferences.saveMaterialSources(PLAN_PREFS_PATH, materialSources)) {
            RSIntegrationMod.LOGGER.warn("[RSI-Plan] 无法保存原材料来源偏好");
        }
        schedulePlanRefresh();
    }

    private void cycleStorageTarget() {
        if (storageNetworks.isEmpty()) return;
        int current = -1;
        if (storageReference != null) {
            for (int i = 0; i < storageNetworks.size(); i++) {
                if (storageReference.equals(storageNetworks.get(i).reference())) {
                    current = i;
                    break;
                }
            }
        }
        StorageNetworkDescriptor next = storageNetworks.get((current + 1) % storageNetworks.size());
        storageReference = next.reference();
        RSIntegrationMod.debug("[RSI-Plan] selected storage target {}", storageReference);
        lastRefreshCount = -1;
        requestPlanRefresh();
    }

    private void onConfirm() {
        if (plan.outcome().incomplete()) return;
        commitRepeatCountInput();
        Confirmation confirmation = confirmation(inventoryConfirmationAction());
        if (confirmation == Confirmation.RECALCULATE) {
            refreshPlan();
            return;
        }
        if (confirmation != Confirmation.EXECUTE) return;
        String recipeId = plan.recipeId();
        ResourceLocation targetId = ResourceLocation.tryParse(recipeId);
        if (QuestSubmissionTargetIds
                .isQuestSubmission(targetId)) {
            BatchCraftNetworkHandler.CHANNEL.sendToServer(
                    new QuestSubmissionRequestPacket(
                            QuestSubmissionTargetIds.questId(targetId), false, currentRepeat));
            onClose();
            return;
        }
        if (ApothSpawnerPlanTarget.ID.equals(targetId) && plan.executionDim() != null) {
            ResourceLocation dimension = ResourceLocation.tryParse(plan.executionDim());
            if (dimension != null) {
                NetworkHandler.CHANNEL.sendToServer(new ApothSpawnerExecutePacket(dimension,
                        new BlockPos(plan.executionPosX(), plan.executionPosY(),
                                plan.executionPosZ()), Map.of(), false));
            }
            onClose();
            return;
        }
        if (recipeId != null && !recipeId.isEmpty()) {
            Map<String, String> forced = exportForcedSelections();
            sendCraftPacket(ResourceLocation.tryParse(recipeId), false, forced,
                    clampRepeatCount(currentRepeat),
                    plan.embersCode() != null && embersInferMode);
        }
        onClose();
    }

    private Map<String, String> exportForcedSelections() {
        Map<String, String> forced = new LinkedHashMap<>();
        for (Map.Entry<IngredientKey, ResourceLocation> entry : selectedPath.exportSelections().entrySet()) {
            ResourceLocation preferenceKey = CraftingResolver
                    .preferenceKey(entry.getKey().stack(1));
            if (preferenceKey == null) continue;
            forced.put(preferenceKey.toString(),
                    entry.getValue().toString());
        }
        return forced;
    }

    static ItemStack executionTarget(ItemStack clickedOutput, ItemStack targetResult) {
        if (clickedOutput != null && !clickedOutput.isEmpty()) return clickedOutput.copy();
        return targetResult == null ? ItemStack.EMPTY : targetResult.copy();
    }

    /** Build the execution target from the current plan and send a craft/preview packet. */
    private void sendCraftPacket(ResourceLocation rid, boolean preview,
                                 Map<String, String> forced, int repeatCount, boolean inferMode) {
        if (rid == null) return;
        long requestId = preview && (QuestSubmissionTargetIds.isQuestSubmission(rid)
                || ApothSpawnerPlanTarget.ID.equals(rid))
                ? 0L : PlanningRequestIds.next();
        if (preview) {
            previewStartedAt = System.currentTimeMillis();
            previewFeedback = null;
            planRefreshTick = -1;
            lastRefreshCount = repeatCount;
            long previousRequest = responseRequests.activeRequestId();
            long supersededRequestId = responseRequests.beginPreview(requestId, rid.toString());
            planExtensions.invalidate();
            if (supersededRequestId > 0L) PlanningProgressOverlay.cancel(supersededRequestId);
            PlanBackgroundClient.replaceRevision(previousRequest, requestId);
            updateConfirmButton();
        }
        if (externalRequest != null) {
            externalRequest.request(preview, requestId, forced, Map.copyOf(materialLocks),
                    requestPreferences());
            return;
        }
        if (preview && QuestSubmissionTargetIds.isQuestSubmission(rid)) {
            // FTB 预览不会返回普通规划 HUD 所等待的关联响应，因此这里不能启动它。
            PlanningProgressTracker.responseReceived(requestId);
            BatchCraftNetworkHandler.CHANNEL.sendToServer(
                    new QuestSubmissionRequestPacket(
                            QuestSubmissionTargetIds.questId(rid), true, repeatCount));
            return;
        }
        ResourceLocation execDim = null;
        BlockPos execPos = null;
        if (plan.executionDim() != null && !plan.executionDim().isEmpty()) {
            execDim = ResourceLocation.tryParse(plan.executionDim());
            execPos = new BlockPos(
                    plan.executionPosX(), plan.executionPosY(), plan.executionPosZ());
        }
        if (preview && ApothSpawnerPlanTarget.ID.equals(rid)) {
            // 刷怪笼升级是虚拟目标，刷新时由专用服务复用服务端保存的升级选择。
            PlanningProgressTracker.responseReceived(requestId);
            if (execDim == null || execPos == null) {
                responseRequests.failPreview(requestId);
                updateConfirmButton();
                return;
            }
            ApothSpawnerExecutePacket.refreshPreview(execDim, execPos);
            return;
        }
        MachineCandidateView selected = selectedMachineCandidate();
        if (machineSelectionMode != MachineSelectionMode.AUTO) {
            execDim = selected == null ? null : ResourceLocation.tryParse(selected.dimension());
            execPos = selected == null ? null
                    : new BlockPos(selected.x(), selected.y(), selected.z());
        }
        ItemStack requestTarget = executionTarget(plan.clickedOutput(), plan.targetResult());
        if (LongTravailCrownRecipes.isRecipeId(rid)
                && !rid.toString().equals(plan.recipeId())
                && minecraft.level != null) {
            Recipe<?> selectedRecipe = minecraft.level.getRecipeManager()
                    .byKey(rid).orElse(null);
            ItemStack selectedOutput = selectedRecipe == null ? ItemStack.EMPTY
                    : selectedRecipe.getResultItem(minecraft.level.registryAccess());
            requestTarget = LongTravailCrownRecipes.targetForSelectedRecipe(
                    rid, selectedOutput, requestTarget);
        }
        GenericCraftPacket packet = new GenericCraftPacket(rid, preview, forced, execDim, execPos,
                        repeatCount, inferMode, plan.baseItem(),
                        requestTarget, requestId,
                        outputDestination).withMachineSelectionMode(machineSelectionMode)
                .withMaterialLocks(materialLocks)
                .withPlanningPreferences(requestPreferences())
                .withStorageReference(storageReference);
        if (!preview && !partialPreparation && !selectedPath.isDirty()) {
            long previewId = responseRequests.activeRequestId();
            packet.withConfirmedPreview(previewId);
            PlanBackgroundClient.expectRequote(requestId, previewId);
            if (minecraft.screen instanceof PlanScreenHost host) {
                host.rsi$planSubmitted(previewId);
            }
        }
        if (preview) {
            PlanningProgressTracker.start(
                    requestId, rid);
        }
        if (!preview && partialPreparation) {
            RSIntegrationMod.LOGGER.info(
                    "[RSI-Preparation] sending dedicated request recipe={} repeat={} storage={}",
                    rid, repeatCount, storageReference == null ? "default" : storageReference);
            BatchCraftNetworkHandler.CHANNEL.sendToServer(
                    new PrepareIntermediateMaterialsPacket(packet));
        } else {
            BatchCraftNetworkHandler.CHANNEL.sendToServer(packet);
        }
    }

    private PlanningPreferences requestPreferences() {
        CraftingPlanPreferences.Snapshot stored = pendingCandidateSwitch == null
                ? CraftingPlanPreferences.load(PLAN_PREFS_PATH) : pendingCandidateSwitch.preferences();
        PlanningPreferences preferences = (pendingMaterialChoice == null ? stored : pendingMaterialChoice.preview(stored))
                .toPlanningPreferences();
        return new PlanningPreferences(preferences.recipeChoices(), preferences.ingredientChoices(),
                preferences.excludedRecipes(), materialSources);
    }

    /** Open the active recipe browser for a specific recipe id. */
    private void openRecipeInJei(ResourceLocation recipeId) {
        if (minecraft.level == null) return;
        var vanillaRecipe = minecraft.level.getRecipeManager().byKey(recipeId).orElse(null);
        if (vanillaRecipe == null) return;
        SidePanelJeiBridge.showJeiForItem(false,
                vanillaRecipe.getResultItem(minecraft.level.registryAccess()));
    }

    private void bookmarkMissingMaterial(ItemStack stack) {
        RecipeBrowserBridge.FavoriteResult result = RecipeBrowserBridge.addFavorite(stack);
        showBookmarkMessage(switch (result) {
            case ADDED -> "rsi.plan.bookmark_added";
            case EXISTS -> "rsi.plan.bookmark_exists";
            case UNAVAILABLE -> "rsi.plan.bookmark_unavailable";
        }, stack);
    }

    private void bookmarkAllMissingMaterials() {
        List<ItemStack> missing = MissingMaterialBookmarkList.bookmarkableItems(plan);
        int added = 0;
        int existing = 0;
        int unavailable = 0;
        for (ItemStack stack : missing) {
            switch (RecipeBrowserBridge.addFavorite(stack)) {
                case ADDED -> added++;
                case EXISTS -> existing++;
                case UNAVAILABLE -> unavailable++;
            }
        }
        showBookmarkBatchMessage("rsi.plan.bookmark_all.result", added, existing, unavailable);
    }

    private void showBookmarkMessage(String key, ItemStack stack) {
        Component msg = Component.translatable(key, stack.getHoverName());
        Color col = "rsi.plan.bookmark_added".equals(key) ? Color.READY
                : "rsi.plan.bookmark_unavailable".equals(key) ? Color.ERROR : Color.WARNING;
        showToast(msg, col);
    }

    private void showBookmarkBatchMessage(String key, Object... args) {
        Component msg = Component.translatable(key, args);
        boolean addedAny = args.length > 0 && args[0] instanceof Number n && n.intValue() > 0;
        showToast(msg, addedAny ? Color.READY : Color.WARNING);
    }

    private void showToast(Component message, Color color) {
        this.toastMessage = message;
        this.toastColor = color;
        this.toastExpiresAt = System.currentTimeMillis() + 3000L;
    }

    private void renderToast(GuiGraphics g) {
        if (toastMessage == null) return;
        long remain = toastExpiresAt - System.currentTimeMillis();
        if (remain <= 0L) {
            toastMessage = null;
            return;
        }
        String prefix = toastColor == Color.ERROR ? "! " : "★ ";
        String text = prefix + toastMessage.getString();
        int maxW = Math.max(120, workspace.frame().width() - 32);
        String visible = chrome.fit(text, maxW - 18);
        int w = Math.min(maxW, font.width(visible) + 20);
        int h = 22;
        int x = workspace.frame().x() + (workspace.frame().width() - w) / 2;
        int y = workspace.header().bottom() + 8;
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, 1600);
        try {
            PlanUiDraw.dropShadow(g, x, y, w, h, 2);
            PlanUiDraw.card(g, x, y, w, h, Color.PANEL.value(), toastColor.value(), toastColor.value());
            g.drawString(font, visible, x + (w - font.width(visible)) / 2,
                    PlanUiDraw.textCenterY(font, y, h), Color.TEXT.value(), false);
        } finally {
            g.flush();
            g.pose().popPose();
        }
    }

    private void onOpenMachine() {
        MachineCandidateView selected = machineSelectionMode == MachineSelectionMode.AUTO ? null : selectedMachineCandidate();
        String dimension = selected == null ? plan.executionDim() : selected.dimension();
        ResourceLocation dim = dimension == null ? null : ResourceLocation.tryParse(dimension);
        if (dim == null) return;
        BlockPos pos = selected == null ? new BlockPos(
                plan.executionPosX(), plan.executionPosY(), plan.executionPosZ())
                : new BlockPos(selected.x(), selected.y(), selected.z());
        ResourceLocation recipeId = ResourceLocation.tryParse(plan.recipeId());
        GuiNavStack.pushCurrent();
        if (BindingBackendResolver.isBeyondDimensionsBinding(dim, pos)) {
            NetworkHandler.CHANNEL.sendToServer(
                    new BeyondDimensionsOpenBoundMachineGuiPacket(dim, pos));
        } else {
            NetworkHandler.CHANNEL.sendToServer(
                    new OpenBoundMachineGuiPacket(dim, pos, plan.recipeId(), recipeId, plan.baseItem()));
        }
    }

    private void requestPlanRefresh() {
        if (currentRepeat == lastRefreshCount) return;
        lastRefreshCount = currentRepeat;
        schedulePlanRefresh();
    }

    private void schedulePlanRefresh() {
        planRefreshTick = ticksOpen + 4;
        long supersededRequestId = responseRequests.scheduleRefresh();
        if (supersededRequestId > 0L) PlanningProgressOverlay.cancel(supersededRequestId);
        planExtensions.invalidate();
        updateConfirmButton();
    }

    private void refreshPlan() {
        if (responseRequests.pending() && !responseRequests.refreshScheduled()) return;
        String recipeId = pendingCandidateSwitch == null
                ? plan.recipeId() : responseRequests.expectedRecipeId();
        ResourceLocation id = ResourceLocation.tryParse(recipeId);
        sendCraftPacket(id, true, exportForcedSelections(), currentRepeat, false);
    }

    @Override
    public void tick() {
        super.tick();
        watchInventory();
        if (repeatCountBox != null) repeatCountBox.tick();
        if (workspaceSearch != null) workspaceSearch.tick();
        if (detailsPanel != null) detailsPanel.tick();
        ticksOpen++;
        if (planRefreshTick >= 0 && ticksOpen >= planRefreshTick
                && (repeatCountBox == null || !repeatCountBox.isFocused())) {
            refreshPlan();
        }
        long requestId = responseRequests.activeRequestId();
        PlanningProgressSnapshot progress = PlanningProgressTracker.get(requestId);
        boolean endedWithoutResult = progress == null
                ? !PlanningProgressTracker.acceptsResponse(requestId)
                : progress.terminal() && progress.state() != PlanningProgressSnapshot.State.SUCCEEDED;
        if (!responseRequests.refreshScheduled() && endedWithoutResult
                && responseRequests.failPreview(requestId)) {
            // 部分准入失败只回传进度终态，解除等待并让下次确认重新规划。
            rollbackPendingCandidateSwitch();
            reopenPendingCandidates(progress == null ? List.of() : List.of(progress.detail()));
            updateConfirmButton();
        }
    }

    @Override
    public void render(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
        if (publishPlanExtensions && !responseRequests.waitingForPreview()) {
            publishPlanExtensions = false;
            if (externalRequest == null) planExtensions.update(plan, materialSources, false, minecraft);
        }
        extensionSummaries = planExtensions.summaries();
        // 全主题启用 2-pass 背景模糊（柔化主窗体背后 3D 场景，与玻璃/实色主题统一）
        CraftingGlassBackground.renderBlur(gfx, partialTick);
        int wheelMouseX = mouseX, wheelMouseY = mouseY;
        if (themeButton != null && themeButton.isWheelOpen()) mouseX = mouseY = -10000;
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        hoveredItemForTooltip = ItemStack.EMPTY;
        hoveredStepWarnings = List.of();
        hoveredRecipePreviewId = null;
        hoveredRecipePreviewNode = null;
        hoveredTooltipIsRoot = false;

        layoutWorkspace();
        chrome.begin(gfx, workspace);
        renderWorkspaceHeader(gfx);
        renderExtensionSummary(gfx);

        int bgMouseX = openPopover != Popover.NONE ? Integer.MIN_VALUE : mouseX;
        int bgMouseY = openPopover != Popover.NONE ? Integer.MIN_VALUE : mouseY;
        if (embersDetailsOpen) {
            renderEmbersSheet(gfx);
        } else if (materialView) {
            materialTable.setSelectedNode(detailsPanel.selectedNode());
            workspaceSearchBounds = materialTable.render(gfx, workspace.content(), workspaceSearch,
                    bgMouseX, bgMouseY, partialTick, planExtensions);
        } else {
            Rect tree = workspace.tree();
            renderTreeArea(gfx, tree.x(), tree.y(), tree.width(), tree.bottom(), bgMouseX, bgMouseY, partialTick);
        }

        // 右侧固定宽操作/详情栏始终常驻（严格双态：下单配置 / 节点详情）
        detailsPanel.render(gfx, bgMouseX, bgMouseY);
        renderWorkspaceFooter(gfx);

        super.render(gfx, bgMouseX, bgMouseY, partialTick);

        if (openPopover != Popover.NONE) {
            hoveredItemForTooltip = ItemStack.EMPTY;
            hoveredStepWarnings = List.of();
            hoveredRecipePreviewId = null;
            hoveredRecipePreviewNode = null;
            hoveredTooltipIsRoot = false;
            renderPopoverBackdrop(gfx);
            if (openPopover == Popover.QUANTITY) renderQuantityPopover(gfx);
            else if (openPopover == Popover.SOURCES) renderSourcesPopover(gfx);
            else if (openPopover == Popover.MACHINES) renderMachinesPopover(gfx);
        }

        if (!materialView && !embersDetailsOpen && workspaceSearch != null && workspaceSearch.isFocused()) {
            treeSearch.render(gfx, workspaceSearchBounds, workspace.tree(), mouseX, mouseY);
            if (treeSearch.contains(mouseX, mouseY)) {
                hoveredItemForTooltip = ItemStack.EMPTY;
                hoveredStepWarnings = List.of();
                hoveredRecipePreviewId = null;
                hoveredRecipePreviewNode = null;
            }
        } else if (treeSearch != null) {
            treeSearch.close();
        }

        if (openPopover == Popover.NONE) {
            if (materialView && !embersDetailsOpen) materialTable.renderTooltip(gfx, mouseX, mouseY);
            detailsPanel.renderTooltip(gfx, mouseX, mouseY);
        }
        renderDeferredTooltip(gfx, font);
        renderToast(gfx);
        if (themeButton != null) themeButton.renderWheel(gfx, font, width, height, wheelMouseX, wheelMouseY);
    }

    private void layoutWorkspace() {
        workspace = PlanWorkspaceLayout.create(width, height, true,
                PlanUiConfig.panelWidth(), extensionSummaryRows() * (font.lineHeight + 2));
        if (detailsPanel != null) detailsPanel.layout(workspace.inspectorBody(), workspace.compact());
        if (themeButton != null) {
            Rect hdr = workspace.header();
            Rect segWell = computeHeaderTabsWell(hdr, workspace.compact(), computeHeaderRightBoundary(hdr, workspace.compact()));
            themeButton.setPosition(segWell.right() + 6, hdr.y() + (hdr.height() - CraftingThemeButton.SIZE) / 2);
        }
        if (confirmButton != null) {
            Rect r = workspace.confirm();
            confirmButton.setPosition(r.x(), r.y());
            confirmButton.setWidth(r.width());
            confirmButton.setHeight(r.height());
            r = workspace.cancel();
            cancelButton.setPosition(r.x(), r.y());
            cancelButton.setWidth(r.width());
            cancelButton.setHeight(r.height());
        }
    }

    private int extensionSummaryRows() {
        return Math.min(height < 280 ? 1 : 2, extensionSummaries.size());
    }

    private void renderExtensionSummary(GuiGraphics g) {
        Rect ext = workspace.extensionBar();
        if (ext.height() <= 0 || extensionSummaries.isEmpty()) return;
        PlanUiDraw.card(g, ext.x(), ext.y(), ext.width(), ext.height(),
                PlanUiDraw.blend(Color.SURFACE.value(), Color.REFERENCE.value(), 0.14f),
                PlanUiDraw.withAlpha(Color.REFERENCE.value(), 0x80), Color.REFERENCE.value());
        int rowHeight = font.lineHeight + 2;
        for (int i = 0; i < extensionSummaryRows(); i++) {
            chrome.label(g, extensionSummaries.get(i), ext.x() + 7, ext.y() + 2 + i * rowHeight,
                    ext.width() - 14, Color.TEXT);
        }
        if (ext.contains(mouseX, mouseY)) {
            hoveredStepWarnings = extensionSummaries.stream().<Component>map(Component::literal).toList();
            hoveredTooltipX = mouseX;
            hoveredTooltipY = mouseY;
        }
    }

    private int computeHeaderRightBoundary(Rect r, boolean compact) {
        int pillH = compact ? 18 : 20;
        int rightBoundary = r.right() - 5 - pillH - 5;
        int condCount = detailsPanel == null ? 0 : detailsPanel.conditionCount();
        int shortages = detailsPanel == null ? 0 : detailsPanel.shortageCount();
        if (!compact || r.width() >= 500) {
            int tipW = Math.max(50, font.width(workspaceText("pill_tips", condCount).getString()) + 20);
            rightBoundary -= tipW + 4;
        }
        int missW = Math.max(52, font.width(workspaceText("pill_missing", shortages).getString()) + 20);
        return rightBoundary - missW - 8;
    }

    private Rect computeHeaderTabsWell(Rect r, boolean compact, int rightBoundary) {
        boolean hasEmbers = embersPedestalH > 0;
        String tMat = workspaceText("overview_tab").getString();
        String tTree = workspaceText("tree").getString();
        String tEmb = workspaceText("embers").getString();
        int tabH = compact ? 18 : 20;
        int wellH = tabH + 4;
        int wellY = r.y() + (r.height() - wellH) / 2;
        int wMat = Math.max(compact ? 46 : 58, font.width(tMat) + 14);
        int wTree = Math.max(compact ? 40 : 50, font.width(tTree) + 14);
        int wEmb = hasEmbers ? Math.max(36, font.width(tEmb) + 12) : 0;
        int segW = 2 + wMat + 2 + wTree + (hasEmbers ? 2 + wEmb : 0) + 2;
        int themeReserve = CraftingThemeButton.SIZE + 10;
        int minLeftReserve = r.x() + (compact ? 112 : 168);
        int maxSegX = rightBoundary - segW - themeReserve;
        int segX = Math.max(minLeftReserve, Math.min(maxSegX, r.x() + (r.width() - segW) / 2));
        return new Rect(segX, wellY, segW, wellH);
    }

    /** 单行顶栏：左（目标槽 + 产物名称 / 纯文本语义状态）| 中（物料总览/合成树分段器 + 右侧配色按钮）| 右（● 缺料 N + ● 提示 N + ×）。 */
    private void renderWorkspaceHeader(GuiGraphics g) {
        Rect r = workspace.header();
        boolean compact = workspace.compact();
        int midY = r.y() + r.height() / 2;
        int pillH = compact ? 18 : 20;
        int pillY = midY - pillH / 2;

        // 1. 右侧：关闭按钮 + 提示胶囊 + 缺料胶囊
        int closeSize = pillH;
        Rect closeRect = new Rect(r.right() - 5 - closeSize, pillY, closeSize, closeSize);
        chrome.button(g, closeRect, "×", false, true, mouseX, mouseY, this::onClose);
        if (closeRect.contains(mouseX, mouseY)) {
            hoveredStepWarnings = PlanTooltips.action("rsi.plan.tooltip.close_title",
                    "rsi.plan.tooltip.close", "rsi.plan.tooltip.shortcut_esc");
            hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
        }

        int rightBoundary = closeRect.x() - 5;
        int condCount = detailsPanel.conditionCount();
        int shortages = detailsPanel.shortageCount();

        if (!compact || r.width() >= 500) {
            String tipLbl = workspaceText("pill_tips", condCount).getString();
            int tipW = Math.max(50, font.width(tipLbl) + 20);
            Rect tipRect = new Rect(rightBoundary - tipW, pillY, tipW, pillH);
            Color tipDot = detailsPanel.hasErrorCondition() ? Color.ERROR
                    : detailsPanel.hasWarningCondition() ? Color.WARNING
                    : condCount > 0 ? Color.ACCENT : Color.MUTED;
            chrome.pillButton(g, tipRect, tipLbl, tipDot, detailsPanel.actionableConditionCount() > 0, mouseX, mouseY, () -> {
                openPopover = Popover.NONE;
                detailsPanel.showOrderConfigAndExpandTips();
            });
            if (tipRect.contains(mouseX, mouseY)) {
                int errs = detailsPanel.errorConditionCount();
                int warns = detailsPanel.warningConditionCount();
                ChatFormatting titleCol = errs > 0 ? ChatFormatting.RED
                        : warns > 0 ? ChatFormatting.GOLD : ChatFormatting.AQUA;
                Component bodyLine;
                if (errs > 0) {
                    bodyLine = PlanTooltips.body(ChatFormatting.RED, "rsi.plan.tooltip.pill_tips_errors", errs);
                } else if (warns > 0) {
                    bodyLine = PlanTooltips.body(ChatFormatting.GOLD, "rsi.plan.tooltip.pill_tips_warnings", warns);
                } else if (condCount > 0) {
                    bodyLine = PlanTooltips.body("rsi.plan.tooltip.pill_tips_info", condCount);
                } else {
                    bodyLine = PlanTooltips.body("rsi.plan.workspace.no_conditions");
                }
                hoveredStepWarnings = PlanTooltips.of(
                        PlanTooltips.title(titleCol, "rsi.plan.tooltip.pill_tips_title"),
                        bodyLine,
                        PlanTooltips.hint("rsi.plan.tooltip.pill_tips"));
                hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
            }
            rightBoundary = tipRect.x() - 4;
        }

        String missLbl = workspaceText("pill_missing", shortages).getString();
        int missW = Math.max(52, font.width(missLbl) + 20);
        Rect missRect = new Rect(rightBoundary - missW, pillY, missW, pillH);
        Color missDot = shortages > 0 ? Color.ERROR : Color.READY;
        boolean missEmph = shortages > 0 || (!materialView && !embersDetailsOpen && onlyMissingTree);
        chrome.pillButton(g, missRect, missLbl, missDot, missEmph, mouseX, mouseY, () -> {
            openPopover = Popover.NONE;
            if (embersDetailsOpen) {
                switchView(true, false);
                if (shortages > 0) materialTable.setFilter(PlanMaterialTable.Filter.MISSING);
            } else if (materialView) {
                materialTable.toggleMissingFilter();
            } else {
                toggleOnlyMissingTree();
            }
        });
        if (missRect.contains(mouseX, mouseY)) {
            if (shortages == 0) {
                hoveredStepWarnings = PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.GREEN, "rsi.plan.tooltip.pill_missing_ok_title"),
                        PlanTooltips.body("rsi.plan.tooltip.pill_missing_none"));
            } else {
                String descKey = (!materialView && !embersDetailsOpen)
                        ? "rsi.plan.tooltip.pill_missing_desc_tree"
                        : "rsi.plan.tooltip.pill_missing_desc_overview";
                String hintKey = embersDetailsOpen
                        ? "rsi.plan.tooltip.pill_missing_from_embers"
                        : materialView
                                ? "rsi.plan.tooltip.pill_missing_overview"
                                : (onlyMissingTree
                                        ? "rsi.plan.tooltip.pill_missing_tree_off"
                                        : "rsi.plan.tooltip.pill_missing_tree_on");
                hoveredStepWarnings = PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.RED, "rsi.plan.workspace.shortage_status", shortages),
                        PlanTooltips.body(descKey),
                        PlanTooltips.hint(hintKey));
            }
            hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
        }
        rightBoundary = missRect.x() - 8;

        // 2. 居中：对称 2px 内边距凹槽分段切换器（物料总览 | 合成树 | 条件炼金台）+ 右侧配色按钮
        boolean hasEmbers = embersPedestalH > 0;
        String tMat = workspaceText("overview_tab").getString();
        String tTree = workspaceText("tree").getString();
        String tEmb = workspaceText("embers").getString();
        int wMat = Math.max(compact ? 46 : 58, font.width(tMat) + 14);
        int wTree = Math.max(compact ? 40 : 50, font.width(tTree) + 14);
        int wEmb = hasEmbers ? Math.max(36, font.width(tEmb) + 12) : 0;
        Rect segWell = computeHeaderTabsWell(r, compact, rightBoundary);
        int tabH = segWell.height() - 4;
        int tabY = segWell.y() + 2;
        PlanUiDraw.well(g, segWell.x(), segWell.y(), segWell.width(), segWell.height());
        int tx = segWell.x() + 2;
        Rect matTabRect = new Rect(tx, tabY, wMat, tabH);
        chrome.segmentedTab(g, matTabRect, tMat, materialView && !embersDetailsOpen,
                mouseX, mouseY, () -> switchView(true, false));
        if (matTabRect.contains(mouseX, mouseY)) {
            hoveredStepWarnings = PlanTooltips.action("rsi.plan.workspace.overview_tab", "rsi.plan.tooltip.tab_overview");
            hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
        }
        tx += wMat + 2;
        Rect treeTabRect = new Rect(tx, tabY, wTree, tabH);
        chrome.segmentedTab(g, treeTabRect, tTree, !materialView && !embersDetailsOpen,
                mouseX, mouseY, () -> switchView(false, false));
        if (treeTabRect.contains(mouseX, mouseY)) {
            hoveredStepWarnings = PlanTooltips.action("rsi.plan.workspace.tree", "rsi.plan.tooltip.tab_tree");
            hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
        }
        if (hasEmbers) {
            tx += wTree + 2;
            Rect embTabRect = new Rect(tx, tabY, wEmb, tabH);
            chrome.segmentedTab(g, embTabRect, tEmb, embersDetailsOpen,
                    mouseX, mouseY, () -> switchView(false, true));
            if (embTabRect.contains(mouseX, mouseY)) {
                hoveredStepWarnings = PlanTooltips.action("rsi.plan.workspace.embers", "rsi.plan.tooltip.tab_embers");
                hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
            }
        }
        if (themeButton != null) {
            themeButton.setPosition(segWell.right() + 6, r.y() + (r.height() - CraftingThemeButton.SIZE) / 2);
        }

        // 3. 左侧：深凹目标槽位 + 粗体产物名称 / 纯文字状态（无方块图标与背景底框）
        int slotSize = compact ? 20 : 24;
        int slotX = r.x() + 6;
        int slotY = midY - slotSize / 2;
        Rect targetSlotRect = new Rect(slotX, slotY, slotSize, slotSize);
        PlanUiDraw.slot(g, slotX, slotY, slotSize, slotSize,
                detailsPanel.selectedNode() == treeModel.root ? Color.ACCENT.value() : 0);
        int iconPad = (slotSize - 16) / 2;
        InkFluidRenderer.render(g, plan.targetResult(), slotX + iconPad, slotY + iconPad);
        chrome.registerHit(targetSlotRect, () -> {
            openPopover = Popover.NONE;
            detailsPanel.open(treeModel.root);
        }, null);
        if (targetSlotRect.contains(mouseX, mouseY)) {
            hoveredItemForTooltip = plan.targetResult();
            hoveredTooltipAvail = treeModel.root.available;
            hoveredTooltipNeeded = treeModel.root.amount;
            hoveredTooltipIsRoot = true;
            hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
        }

        String statusText;
        Color statusColor;
        String statusDetail;
        if (responseRequests.pending() || responseRequests.refreshScheduled()) {
            statusText = workspaceText("status_recalc").getString();
            statusColor = Color.WARNING;
            PlanningProgressSnapshot progress = PlanningProgressTracker.get(responseRequests.activeRequestId());
            if (responseRequests.refreshScheduled()) {
                statusDetail = workspaceText("recalculate_scheduled").getString();
            } else {
                String phase = progress == null ? I18n.get("rsi.planning.phase.accepting")
                        : I18n.get(PlanningProgressOverlay.phaseKey(progress.phase()));
                long elapsed = Math.max(progress == null ? 0L : progress.elapsedMillis(),
                        System.currentTimeMillis() - previewStartedAt);
                statusDetail = workspaceText("recalculating", phase, String.format(Locale.ROOT, "%.1f", elapsed / 1000.0)).getString();
            }
            int span = Math.max(1, r.width() / 5);
            int offset = (int) ((System.currentTimeMillis() / 12L) % Math.max(1, r.width() - span));
            g.fill(r.x() + offset, r.bottom() - 1, r.x() + offset + span, r.bottom(), Color.ACCENT.value());
        } else if (plan.outcome().incomplete()) {
            statusText = workspaceText("status_draft").getString();
            statusColor = Color.WARNING;
            statusDetail = workspaceText("calculation_incomplete").getString();
        } else if (inventoryState != null && (inventoryState.status() == PreviewInventoryModel.Status.REPLAN
                || inventoryState.status() == PreviewInventoryModel.Status.EXPIRED)) {
            statusText = workspaceText("status_replan").getString();
            statusColor = Color.WARNING;
            statusDetail = I18n.get("rsi.plan.inventory." + inventoryState.status().name().toLowerCase(Locale.ROOT));
        } else if (plan.executionBlocked()) {
            statusText = workspaceText("status_blocked").getString();
            statusColor = Color.ERROR;
            statusDetail = I18n.get("rsi.plan.status_fail");
        } else if (shortages > 0) {
            statusText = workspaceText("status_missing_items", shortages).getString();
            statusColor = Color.ERROR;
            statusDetail = workspaceText("shortage_status", shortages).getString();
        } else if (selectedPath.isDirty()) {
            statusText = workspaceText("status_custom").getString();
            statusColor = Color.ACCENT;
            statusDetail = I18n.get("rsi.plan.status_custom");
        } else {
            statusText = workspaceText("status_ready").getString();
            statusColor = Color.READY;
            statusDetail = previewFeedback != null ? previewFeedback.getString() : I18n.get("rsi.plan.status_ok");
        }

        int leftTextX = targetSlotRect.right() + 7;
        int availLeftW = Math.max(20, segWell.x() - 8 - leftTextX);
        String sep = " / ";
        int sepW = font.width(sep);
        int statusW = Math.min(font.width(statusText), Math.max(32, availLeftW / 2));
        int titleMaxW = Math.max(24, availLeftW - sepW - statusW);
        String targetName = plan.isQuestSubmission()
                ? plan.targetName()
                : plan.targetResult().getHoverName().getString();
        String fittedTitle = chrome.fit(targetName, titleMaxW);
        int titleY = PlanUiDraw.textCenterY(font, r.y(), r.height());
        Component titleComp = Component.literal(fittedTitle).withStyle(ChatFormatting.BOLD);
        g.drawString(font, titleComp, leftTextX, titleY, Color.TEXT.value(), false);

        int sepX = leftTextX + font.width(titleComp);
        int statusX = sepX + sepW;
        int remainStatusW = segWell.x() - 8 - statusX;
        if (remainStatusW >= 18) {
            g.drawString(font, sep, sepX, titleY, Color.MUTED.value(), false);
            String fittedStatus = chrome.fit(statusText, remainStatusW);
            g.drawString(font, fittedStatus, statusX, titleY, statusColor.value(), false);
            Rect statusHit = new Rect(statusX, r.y() + 4, font.width(fittedStatus), r.height() - 8);
            if (statusHit.contains(mouseX, mouseY)) {
                ChatFormatting titleCol = statusColor == Color.READY ? ChatFormatting.GREEN
                        : statusColor == Color.ERROR ? ChatFormatting.RED
                        : statusColor == Color.WARNING ? ChatFormatting.GOLD : ChatFormatting.AQUA;
                Component subHint = plan.outcome().incomplete()
                        ? PlanTooltips.body("rsi.plan.tooltip.draft_snapshot")
                        : PlanTooltips.body("rsi.plan.workspace.live_inventory");
                hoveredStepWarnings = PlanTooltips.of(
                        PlanTooltips.titleText(titleCol, statusDetail),
                        subHint);
                hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
            }
        }
    }

    private PlanDetailsPanel.OrderControls buildOrderControls() {
        boolean quest = plan.isQuestSubmission();
        long maxCraft = estimateMaxCraftable();
        String modeLbl = I18n.get(partialPreparation ? "rsi.plan.mode.prepare" : "rsi.plan.mode.strict");
        String destLbl = currentDestinationLabel();
        String srcSummary = summarizeSources();
        String machMode = Component.translatable("rsi.machine_candidate."
                + machineSelectionMode.name().toLowerCase(Locale.ROOT)).getString();
        int readyMach = countReadyMachines();
        int totalMach = plan.machineCandidates().size();
        String machSummary = machMode + " " + readyMach + "/" + totalMach;
        boolean canOpenGui = plan.executionMachineSupportsGui() && plan.executionDim() != null && !responseRequests.calculating();
        return new PlanDetailsPanel.OrderControls(
                externalRequest == null,
                currentRepeat,
                maxCraft,
                repeatCountBox,
                () -> setRepeatCount(currentRepeat - 1, true),
                () -> setRepeatCount(clampRepeatCount(currentRepeat + 1L), true),
                this::applyRepeatCountOffset,
                () -> {
                    long m = estimateMaxCraftable();
                    if (m > 0) setRepeatCount(clampRepeatCount(m), true);
                },
                this::focusRepeatCountInput,
                () -> togglePopover(Popover.QUANTITY),
                openPopover == Popover.QUANTITY,
                externalRequest == null && !quest,
                modeLbl,
                partialPreparation,
                this::togglePreparationMode,
                destLbl,
                !partialPreparation && outputDestination == OutputDestination.PLAYER_INVENTORY,
                this::toggleOutputDestination,
                this::cycleStorageNetworkFromStrip,
                storageNetworks.size() > 1,
                externalRequest == null,
                srcSummary,
                openPopover == Popover.SOURCES,
                () -> togglePopover(Popover.SOURCES),
                machSummary,
                readyMach,
                totalMach,
                openPopover == Popover.MACHINES,
                canOpenGui,
                () -> togglePopover(Popover.MACHINES),
                this::onOpenMachine
        );
    }

    private String summarizeSources() {
        int enabled = countEnabledSources();
        if (enabled == 0) return "0/3";
        if (enabled == Source.values().length) {
            return workspaceText("filter_all").getString() + " (" + enabled + "/3)";
        }
        StringBuilder sb = new StringBuilder();
        for (Source s : Source.values()) {
            if (!materialSources.includes(s)) continue;
            if (!sb.isEmpty()) sb.append("+");
            sb.append(I18n.get("rsi.plan.sources." + s.name().toLowerCase(Locale.ROOT)));
        }
        return sb.toString();
    }

    private long estimateMaxCraftable() {
        if (plan == null || plan.outcome().incomplete() || plan.executionBlocked() || currentRepeat <= 0) return 0L;
        Map<IngredientKey, PlanResponse.Availability> mats = plan.materials();
        if (mats == null || mats.isEmpty()) return repeatCountLimit();
        long max = repeatCountLimit();
        boolean sawDemand = false;
        for (PlanResponse.Availability av : mats.values()) {
            if (av.needed() <= 0L) continue;
            sawDemand = true;
            double perOne = (double) av.needed() / (double) currentRepeat;
            if (perOne <= 0.0) continue;
            long canMake = (long) Math.floor(av.available() / perOne);
            if (canMake < max) max = canMake;
            if (max <= 0L) return 0L;
        }
        return sawDemand ? Math.max(0L, Math.min(max, repeatCountLimit())) : repeatCountLimit();
    }

    private void togglePreparationMode() {
        partialPreparation = !partialPreparation;
        if (partialPreparation) selectOutputDestination(OutputDestination.RS_NETWORK);
        updateConfirmButton();
    }

    private void toggleOutputDestination() {
        if (partialPreparation) return;
        selectOutputDestination(outputDestination == OutputDestination.RS_NETWORK
                ? OutputDestination.PLAYER_INVENTORY : OutputDestination.RS_NETWORK);
    }

    private void cycleStorageNetworkFromStrip() {
        if (partialPreparation || storageNetworks.isEmpty()) return;
        if (outputDestination != OutputDestination.RS_NETWORK) {
            selectOutputDestination(OutputDestination.RS_NETWORK);
        } else {
            cycleStorageTarget();
        }
    }

    private String currentDestinationLabel() {
        if (!partialPreparation && outputDestination == OutputDestination.PLAYER_INVENTORY) {
            return Component.translatable("rsi.plan.output.player").getString();
        }
        if (storageReference != null) {
            for (StorageNetworkDescriptor network : storageNetworks) {
                if (storageReference.equals(network.reference())) {
                    return storageTargetLabel(network).getString();
                }
            }
        }
        return SharedText.STORAGE_NETWORK.text().getString();
    }

    private int countEnabledSources() {
        int count = 0;
        for (Source s : Source.values()) if (materialSources.includes(s)) count++;
        return count;
    }

    private int countReadyMachines() {
        int ready = 0;
        for (MachineCandidateView m : plan.machineCandidates()) {
            if (m.state() == MachineCandidateView.State.READY) ready++;
        }
        return ready;
    }

    private void switchView(boolean materials, boolean embers) {
        materialView = materials;
        embersDetailsOpen = embers;
        openPopover = Popover.NONE;
        if (workspaceSearch != null) workspaceSearch.setFocused(false);
        if (treeSearch != null) treeSearch.close();
    }

    private void togglePopover(Popover target) {
        openPopover = openPopover == target ? Popover.NONE : target;
        if (openPopover != Popover.NONE) {
            if (workspaceSearch != null) workspaceSearch.setFocused(false);
            if (treeSearch != null) treeSearch.close();
            unfocusRepeatCountInput();
        }
    }

    /** 右下固定执行区精简摘要行（左右边距与确认/取消按钮及右栏完全对齐）。 */
    private void renderWorkspaceFooter(GuiGraphics g) {
        Rect f = workspace.footer();
        int padX = workspace.inspectorPadX();
        int stripTop = f.y() + 1;
        int stripH = Math.max(10, workspace.confirm().y() - stripTop);
        int summaryY = PlanUiDraw.textCenterY(font, stripTop, stripH);
        int stepCount = countCraftSteps(treeModel.root);
        int totalMach = plan.machineCandidates().size();
        String leftText = plan.outcome().incomplete()
                ? workspaceText("settled_materials").getString()
                : (totalMach > 0
                        ? workspaceText("footer_steps_machines", stepCount, countReadyMachines(), totalMach).getString()
                        : workspaceText("footer_steps", stepCount).getString());
        int shortages = detailsPanel.shortageCount();
        String rightText = responseRequests.pending() ? workspaceText("status_recalc").getString()
                : plan.outcome().incomplete() ? workspaceText("status_draft").getString()
                : partialPreparation ? I18n.get("rsi.plan.mode.prepare")
                : plan.executionBlocked() ? workspaceText("status_blocked").getString()
                : shortages > 0 ? workspaceText("status_missing", shortages).getString()
                : workspaceText("status_ready").getString();
        Color rightCol = responseRequests.pending() || plan.outcome().incomplete() ? Color.WARNING
                : partialPreparation ? Color.ACCENT
                : (plan.executionBlocked() || shortages > 0) ? Color.ERROR : Color.READY;
        int rw = Math.min(f.width() / 2, font.width(rightText) + 2);
        chrome.label(g, leftText, f.x() + padX, summaryY, Math.max(10, f.width() - padX * 2 - rw - 4), Color.MUTED);
        chrome.label(g, rightText, f.right() - padX - rw, summaryY, rw, rightCol);
    }

    private static int countCraftSteps(PlanTreeNode node) {
        int count = (node.step != null && !node.referenceOnly) ? 1 : 0;
        for (PlanTreeNode child : node.children) count += countCraftSteps(child);
        return count;
    }

    // ── 浮动配置弹出层（柔暗遮罩 + 多层投影 + 就近锚定 + 指示三角） ────

    private void renderPopoverBackdrop(GuiGraphics g) {
        Rect f = workspace.frame();
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, 590);
        try {
            g.fill(f.x(), f.y(), f.right(), f.bottom(), 0x36060A10);
        } finally {
            g.flush();
            g.pose().popPose();
        }
    }

    private Rect quantityPopoverBounds() {
        Rect anchor = detailsPanel == null ? null : detailsPanel.qtyPopoverAnchor();
        int w = anchor != null ? Math.max(168, anchor.width()) : 168;
        int h = 52;
        int rawX = anchor != null ? anchor.right() - w : workspace.inspector().right() - workspace.inspectorPadX() - w;
        int x = Math.max(workspace.frame().x() + 4, Math.min(workspace.frame().right() - w - 4, rawX));
        int belowY = anchor != null ? anchor.bottom() + 4 : workspace.inspector().y() + 44;
        int y = (belowY + h <= workspace.frame().bottom() - 4 || anchor == null)
                ? belowY : Math.max(workspace.header().bottom() + 4, anchor.y() - h - 4);
        return new Rect(x, y, w, h);
    }

    private static Rect quantityCellRect(Rect pop, int index) {
        int padX = 5, padY = 6, gapX = 3, gapY = 4;
        int col = index % 4;
        int row = index / 4;
        int availW = pop.width() - padX * 2 - gapX * 3;
        int baseW = availW / 4;
        int extra = availW - baseW * 4;
        int bx = pop.x() + padX + col * (baseW + gapX) + Math.min(col, extra);
        int bw = baseW + (col < extra ? 1 : 0);
        int by = pop.y() + padY + row * (18 + gapY);
        return new Rect(bx, by, bw, 18);
    }

    private void renderQuantityPopover(GuiGraphics g) {
        Rect r = quantityPopoverBounds();
        Rect anchor = detailsPanel == null ? null : detailsPanel.qtyPopoverAnchor();
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, 600);
        try {
            PlanUiDraw.dropShadow(g, r.x(), r.y(), r.width(), r.height(), 3);
            PlanWorkspaceChrome.panel(g, r, Color.PANEL, Color.ACTIVE_BORDER);
            if (anchor != null) {
                int caretX = Math.max(r.x() + 8, Math.min(r.right() - 8, anchor.right() - 8));
                boolean below = r.y() >= anchor.bottom();
                PlanUiDraw.popoverCaretVertical(g, caretX, below ? r.y() : r.bottom() - 1, below,
                        Color.PANEL.value(), Color.ACTIVE_BORDER.value());
            }
            String[] labels = {"×1", "−10", "−5", "−1", "+1", "+5", "+10", "+64"};
            for (int i = 0; i < labels.length; i++) {
                Rect br = quantityCellRect(r, i);
                boolean hover = br.contains(mouseX, mouseY);
                PlanUiDraw.bevelButton(g, br.x(), br.y(), br.width(), br.height(),
                        hover ? Color.HOVER.value() : Color.BUTTON.value(),
                        hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
                g.drawString(font, labels[i], br.x() + (br.width() - font.width(labels[i])) / 2,
                        PlanUiDraw.textCenterY(font, br.y(), br.height()), Color.TEXT.value(), false);
            }
        } finally {
            g.flush();
            g.pose().popPose();
        }
    }

    private Rect sourcesPopoverBounds() {
        Rect anchor = detailsPanel == null ? null : detailsPanel.sourcesPopoverAnchor();
        int desiredW = anchor != null ? Math.max(176, anchor.width() + 28) : 184;
        int w = Math.min(desiredW, Math.max(140, workspace.frame().width() - 16));
        int h = storageNetworks.size() > 1 ? 116 : 88;
        if (anchor != null) {
            int x = Math.max(workspace.frame().x() + 4, Math.min(workspace.frame().right() - w - 4, anchor.right() - w));
            if (anchor.bottom() + 4 + h <= workspace.frame().bottom() - 4) {
                return new Rect(x, anchor.bottom() + 4, w, h);
            }
            if (anchor.y() - 4 - h >= workspace.header().bottom() + 4) {
                return new Rect(x, anchor.y() - 4 - h, w, h);
            }
        }
        int x = Math.max(workspace.frame().x() + 4, workspace.inspector().x() - w - 6);
        int rawY = anchor != null ? anchor.y() - 4 : workspace.inspector().y() + 92;
        int y = Math.max(workspace.header().bottom() + 4, Math.min(workspace.frame().bottom() - h - 4, rawY));
        return new Rect(x, y, w, h);
    }

    private void renderSourcesPopover(GuiGraphics g) {
        Rect menu = sourcesPopoverBounds();
        Rect anchor = detailsPanel == null ? null : detailsPanel.sourcesPopoverAnchor();
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, 600);
        try {
            PlanUiDraw.dropShadow(g, menu.x(), menu.y(), menu.width(), menu.height(), 3);
            PlanWorkspaceChrome.panel(g, menu, Color.PANEL, Color.ACTIVE_BORDER);
            if (anchor != null) {
                if (menu.right() <= workspace.inspector().x()) {
                    int cy = Math.max(menu.y() + 10, Math.min(menu.bottom() - 10, anchor.y() + anchor.height() / 2));
                    PlanUiDraw.popoverCaretRight(g, menu.right() - 1, cy, Color.PANEL.value(), Color.ACTIVE_BORDER.value());
                } else {
                    int cx = Math.max(menu.x() + 10, Math.min(menu.right() - 10, anchor.x() + anchor.width() / 2));
                    boolean below = menu.y() >= anchor.bottom();
                    PlanUiDraw.popoverCaretVertical(g, cx, below ? menu.y() : menu.bottom() - 1, below,
                            Color.PANEL.value(), Color.ACTIVE_BORDER.value());
                }
            }
            chrome.label(g, I18n.get("rsi.plan.sources.label") + " (" + countEnabledSources() + "/3)",
                    menu.x() + 7, PlanUiDraw.textCenterY(font, menu.y() + 2, 16), menu.width() - 14, Color.ACCENT);
            g.fill(menu.x() + 6, menu.y() + 19, menu.right() - 6, menu.y() + 20, Color.BORDER.value());
            for (Source source : Source.values()) {
                boolean selected = materialSources.includes(source);
                Rect row = new Rect(menu.x() + 6, menu.y() + 23 + source.ordinal() * 21, menu.width() - 12, 18);
                boolean hover = row.contains(mouseX, mouseY);
                PlanUiDraw.bevelButton(g, row.x(), row.y(), row.width(), row.height(),
                        selected ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.BUTTON.value(),
                        selected || hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), selected);
                int checkY = row.y() + (row.height() - 8) / 2;
                g.fill(row.x() + 5, checkY, row.x() + 13, checkY + 8, Color.BORDER.value());
                g.fill(row.x() + 6, checkY + 1, row.x() + 12, checkY + 7, Color.BACKGROUND.value());
                if (selected) {
                    g.fill(row.x() + 7, checkY + 3, row.x() + 8, checkY + 6, Color.ACCENT.value());
                    g.fill(row.x() + 8, checkY + 2, row.x() + 11, checkY + 4, Color.ACCENT.value());
                }
                String key = "rsi.plan.sources." + source.name().toLowerCase(Locale.ROOT);
                chrome.label(g, I18n.get(key), row.x() + 18, PlanUiDraw.textCenterY(font, row.y(), row.height()),
                        row.width() - 22, Color.TEXT);
                if (hover) {
                    String descKey = switch (source) {
                        case INVENTORY -> "rsi.plan.tooltip.source_inventory_desc";
                        case STORAGE_NETWORK -> "rsi.plan.tooltip.source_storage_desc";
                        case BACKPACKS -> "rsi.plan.tooltip.source_backpacks_desc";
                    };
                    hoveredStepWarnings = PlanTooltips.action(key, descKey, "rsi.plan.tooltip.source_toggle_hint");
                    hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
                }
            }
            if (storageNetworks.size() > 1) {
                int divY = menu.y() + 87;
                g.fill(menu.x() + 6, divY, menu.right() - 6, divY + 1, Color.BORDER.value());
                Rect netBtn = new Rect(menu.x() + 6, divY + 4, menu.width() - 12, 20);
                boolean hover = netBtn.contains(mouseX, mouseY);
                PlanUiDraw.bevelButton(g, netBtn.x(), netBtn.y(), netBtn.width(), netBtn.height(),
                        hover ? Color.HOVER.value() : Color.SURFACE.value(),
                        hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
                chrome.label(g, currentDestinationLabel() + " ↔", netBtn.x() + 6,
                        PlanUiDraw.textCenterY(font, netBtn.y(), netBtn.height()), netBtn.width() - 12, Color.ACCENT);
                if (hover) {
                    hoveredStepWarnings = PlanTooltips.of(
                            PlanTooltips.title("rsi.plan.tooltip.cycle_network_title"),
                            PlanTooltips.body("rsi.plan.tooltip.cycle_network_body", currentDestinationLabel()),
                            PlanTooltips.hint("rsi.plan.tooltip.cycle_network"));
                    hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
                }
            }
        } finally {
            g.flush();
            g.pose().popPose();
        }
    }

    private Rect machinesPopoverBounds() {
        Rect anchor = detailsPanel == null ? null : detailsPanel.machinesPopoverAnchor();
        int count = plan == null ? 0 : plan.machineCandidates().size();
        int listContentH = count == 0 ? 28 : count * 37 + 4;
        int h = Math.min(220, Math.max(88, 56 + listContentH));
        int desiredW = anchor != null ? Math.max(216, anchor.width() + 40) : 224;
        int w = Math.min(desiredW, Math.max(168, workspace.frame().width() - 16));
        if (anchor != null) {
            int x = Math.max(workspace.frame().x() + 4, Math.min(workspace.frame().right() - w - 4, anchor.right() - w));
            if (anchor.bottom() + 4 + h <= workspace.frame().bottom() - 4) {
                return new Rect(x, anchor.bottom() + 4, w, h);
            }
            if (anchor.y() - 4 - h >= workspace.header().bottom() + 4) {
                return new Rect(x, anchor.y() - 4 - h, w, h);
            }
        }
        int x = Math.max(workspace.frame().x() + 4, workspace.inspector().x() - w - 6);
        int rawY = anchor != null ? anchor.y() - 6 : workspace.inspector().y() + 96;
        int y = Math.max(workspace.header().bottom() + 4, Math.min(workspace.frame().bottom() - h - 4, rawY));
        return new Rect(x, y, w, h);
    }

    private void renderMachinesPopover(GuiGraphics g) {
        Rect pop = machinesPopoverBounds();
        Rect anchor = detailsPanel == null ? null : detailsPanel.machinesPopoverAnchor();
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, 600);
        try {
            PlanUiDraw.dropShadow(g, pop.x(), pop.y(), pop.width(), pop.height(), 3);
            PlanWorkspaceChrome.panel(g, pop, Color.PANEL, Color.ACTIVE_BORDER);
            if (anchor != null) {
                if (pop.right() <= workspace.inspector().x()) {
                    int caretY = Math.max(pop.y() + 12, Math.min(pop.bottom() - 12, anchor.y() + anchor.height() / 2));
                    PlanUiDraw.popoverCaretRight(g, pop.right() - 1, caretY, Color.PANEL.value(), Color.ACTIVE_BORDER.value());
                } else {
                    int cx = Math.max(pop.x() + 10, Math.min(pop.right() - 10, anchor.x() + anchor.width() / 2));
                    boolean below = pop.y() >= anchor.bottom();
                    PlanUiDraw.popoverCaretVertical(g, cx, below ? pop.y() : pop.bottom() - 1, below,
                            Color.PANEL.value(), Color.ACTIVE_BORDER.value());
                }
            }

            // 标题行与远程打开按钮共享 18px 基线
            int hdrY = pop.y() + 5;
            int hdrH = 18;
            boolean canOpenGui = plan.executionMachineSupportsGui() && plan.executionDim() != null && !responseRequests.calculating();
            String openText = Component.translatable("rsi.plan.open_machine").getString();
            int openW = Math.min(72, Math.max(46, font.width(openText) + 10));
            Rect openRect = new Rect(pop.right() - 6 - openW, hdrY, openW, hdrH);
            chrome.label(g, workspaceText("machines").getString() + " (" + countReadyMachines() + "/" + plan.machineCandidates().size() + ")",
                    pop.x() + 7, PlanUiDraw.textCenterY(font, hdrY, hdrH), openRect.x() - pop.x() - 11, Color.TEXT);
            boolean openHover = canOpenGui && openRect.contains(mouseX, mouseY);
            PlanUiDraw.bevelButton(g, openRect.x(), openRect.y(), openRect.width(), openRect.height(),
                    openHover ? Color.HOVER.value() : Color.BUTTON.value(),
                    canOpenGui ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
            String openLbl = chrome.fit(openText, openRect.width() - 6);
            g.drawString(font, openLbl, openRect.x() + (openRect.width() - font.width(openLbl)) / 2,
                    PlanUiDraw.textCenterY(font, openRect.y(), openRect.height()),
                    (canOpenGui ? Color.ACCENT : Color.DISABLED).value(), false);
            if (openRect.contains(mouseX, mouseY)) {
                hoveredStepWarnings = canOpenGui
                        ? PlanTooltips.action("rsi.plan.tooltip.open_machine_title", "rsi.plan.tooltip.open_machine_body")
                        : PlanTooltips.of(
                                PlanTooltips.title(ChatFormatting.GOLD, "rsi.plan.tooltip.machine_no_gui_title"),
                                PlanTooltips.body("rsi.plan.tooltip.machine_no_gui"));
                hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
            }

            // 路由策略 3 分段：内凹槽 + AUTO / PREFERRED / EXCLUSIVE
            int segY = pop.y() + 27;
            Rect segWell = new Rect(pop.x() + 6, segY, pop.width() - 12, 20);
            PlanUiDraw.well(g, segWell.x(), segWell.y(), segWell.width(), segWell.height());
            int innerSegW = segWell.width() - 4;
            int modeW = (innerSegW - 4) / 3;
            for (MachineSelectionMode mode : MachineSelectionMode.values()) {
                int i = mode.ordinal();
                int mx = segWell.x() + 2 + i * (modeW + 2);
                int mw = i == 2 ? segWell.right() - 2 - mx : modeW;
                Rect mr = new Rect(mx, segY + 1, mw, 18);
                boolean active = machineSelectionMode == mode;
                boolean hover = mr.contains(mouseX, mouseY);
                if (active || hover) {
                    PlanUiDraw.bevelButton(g, mr.x(), mr.y(), mr.width(), mr.height(),
                            active ? Color.SELECTED.value() : Color.HOVER.value(),
                            active ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), active);
                }
                String modeKey = "rsi.machine_candidate." + mode.name().toLowerCase(Locale.ROOT);
                String lbl = chrome.fit(Component.translatable(modeKey).getString(), mw - 4);
                g.drawString(font, lbl, mr.x() + (mr.width() - font.width(lbl)) / 2,
                        PlanUiDraw.textCenterY(font, mr.y(), mr.height()),
                        (active ? Color.ACCENT : Color.TEXT).value(), false);
                if (hover) {
                    hoveredStepWarnings = PlanTooltips.action(modeKey, modeKey + ".tip");
                    hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
                }
            }

            // 候选机器列表（内凹容器 + 滚动条）
            Rect listWell = new Rect(pop.x() + 6, segWell.bottom() + 4, pop.width() - 12,
                    Math.max(20, pop.bottom() - 6 - (segWell.bottom() + 4)));
            PlanUiDraw.well(g, listWell.x(), listWell.y(), listWell.width(), listWell.height());
            int listTop = listWell.y() + 3;
            int listBottom = listWell.bottom() - 3;
            int listH = Math.max(1, listBottom - listTop);
            List<MachineCandidateView> candidates = plan.machineCandidates();
            int rowH = 34;
            int totalH = candidates.isEmpty() ? 0 : candidates.size() * (rowH + 3) - 3;
            machinesPopoverMaxScroll = Math.max(0, totalH - listH);
            machinesPopoverScroll = Math.max(0, Math.min(machinesPopoverScroll, machinesPopoverMaxScroll));
            g.enableScissor(listWell.x() + 2, listTop, listWell.right() - 2, listBottom);
            try {
                if (candidates.isEmpty()) {
                    chrome.label(g, workspaceText("no_machines").getString(), listWell.x() + 7,
                            PlanUiDraw.textCenterY(font, listTop, Math.min(24, listH)), listWell.width() - 14, Color.MUTED);
                } else {
                    int ry = listTop - machinesPopoverScroll;
                    int cardW = listWell.width() - (machinesPopoverMaxScroll > 0 ? 11 : 8);
                    for (int i = 0; i < candidates.size(); i++) {
                        MachineCandidateView m = candidates.get(i);
                        if (ry + rowH > listTop && ry < listBottom) {
                            Rect cr = new Rect(listWell.x() + 4, ry, cardW, rowH);
                            boolean sel = machineSelectionMode != MachineSelectionMode.AUTO && selectedMachineIndex == i;
                            boolean hover = cr.contains(mouseX, mouseY) && mouseY >= listTop && mouseY < listBottom;
                            Color stCol = switch (m.state()) {
                                case READY -> Color.READY;
                                case TEMPORARY -> Color.WARNING;
                                case INCOMPATIBLE -> Color.ERROR;
                            };
                            PlanUiDraw.card(g, cr.x(), cr.y(), cr.width(), cr.height(),
                                    sel ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.SURFACE.value(),
                                    sel ? Color.ACCENT.value() : Color.BORDER.value(), stCol.value());
                            int tx = cr.x() + 6;
                            if (!m.icon().isEmpty()) {
                                int slotY = cr.y() + (rowH - 20) / 2;
                                PlanUiDraw.slot(g, cr.x() + 5, slotY, 20, 20);
                                InkFluidRenderer.render(g, m.icon(), cr.x() + 7, slotY + 2);
                                tx = cr.x() + 29;
                            }
                            String name = m.icon().isEmpty()
                                    ? Component.translatable("rsi.plan.details.machine", i + 1).getString()
                                    : m.icon().getHoverName().getString();
                            chrome.label(g, name, tx, cr.y() + 4, cr.width() - (tx - cr.x()) - 5, Color.TEXT);
                            chrome.label(g, m.x() + "," + m.y() + "," + m.z() + " · " + m.status().getString(),
                                    tx, cr.y() + 14, cr.width() - (tx - cr.x()) - 5, stCol);
                            chrome.label(g, m.dimension(), tx, cr.y() + 24, cr.width() - (tx - cr.x()) - 5, Color.MUTED);
                            if (hover) {
                                ChatFormatting stateFmt = switch (m.state()) {
                                    case READY -> ChatFormatting.GREEN;
                                    case TEMPORARY -> ChatFormatting.GOLD;
                                    case INCOMPATIBLE -> ChatFormatting.RED;
                                };
                                hoveredStepWarnings = PlanTooltips.of(
                                        PlanTooltips.titleText(stateFmt, name),
                                        PlanTooltips.body("rsi.plan.tooltip.machine_card_body",
                                                m.x() + "," + m.y() + "," + m.z() + " (" + m.dimension() + ")",
                                                m.status()),
                                        PlanTooltips.hint("rsi.plan.tooltip.machine_card_hint"));
                                hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
                            }
                        }
                        ry += rowH + 3;
                    }
                }
            } finally {
                g.disableScissor();
            }
            if (machinesPopoverMaxScroll > 0 && listH > 12) {
                int trackX = listWell.right() - 4;
                int thumbH = Math.min(listH, Math.max(12, listH * listH / (listH + machinesPopoverMaxScroll)));
                int thumbY = listTop + (listH - thumbH) * machinesPopoverScroll / machinesPopoverMaxScroll;
                g.fill(trackX, listTop, trackX + 2, listBottom, Color.SURFACE.value());
                g.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, Color.ACCENT.value());
            }
        } finally {
            g.flush();
            g.pose().popPose();
        }
    }

    private boolean clickPopover(double mx, double my, int button) {
        if (openPopover == Popover.NONE) return false;
        if (openPopover == Popover.QUANTITY) {
            Rect r = quantityPopoverBounds();
            if (!r.contains(mx, my)) return false;
            if (button == 0) {
                int[] offsets = {0, -10, -5, -1, 1, 5, 10, 64};
                for (int i = 0; i < offsets.length; i++) {
                    if (quantityCellRect(r, i).contains(mx, my)) {
                        applyRepeatCountOffset(offsets[i]);
                        openPopover = Popover.NONE;
                        return true;
                    }
                }
            }
            return true;
        }
        if (openPopover == Popover.SOURCES) {
            Rect menu = sourcesPopoverBounds();
            if (!menu.contains(mx, my)) return false;
            if (button == 0) {
                for (Source source : Source.values()) {
                    Rect row = new Rect(menu.x() + 6, menu.y() + 23 + source.ordinal() * 21, menu.width() - 12, 18);
                    if (row.contains(mx, my)) { toggleMaterialSource(source); return true; }
                }
                if (storageNetworks.size() > 1) {
                    Rect netBtn = new Rect(menu.x() + 6, menu.y() + 91, menu.width() - 12, 20);
                    if (netBtn.contains(mx, my)) { cycleStorageNetworkFromStrip(); return true; }
                }
            }
            return true;
        }
        if (openPopover == Popover.MACHINES) {
            Rect pop = machinesPopoverBounds();
            if (!pop.contains(mx, my)) return false;
            if (button == 0) {
                String openText = Component.translatable("rsi.plan.open_machine").getString();
                int openW = Math.min(72, Math.max(46, font.width(openText) + 10));
                Rect openRect = new Rect(pop.right() - 6 - openW, pop.y() + 5, openW, 18);
                if (openRect.contains(mx, my) && plan.executionMachineSupportsGui()
                        && plan.executionDim() != null && !responseRequests.calculating()) {
                    openPopover = Popover.NONE;
                    onOpenMachine();
                    return true;
                }
                int segY = pop.y() + 27;
                int segX = pop.x() + 6;
                int segW = pop.width() - 12;
                int modeW = (segW - 8) / 3;
                for (MachineSelectionMode mode : MachineSelectionMode.values()) {
                    int i = mode.ordinal();
                    int x0 = segX + 2 + i * (modeW + 2);
                    int mw = i == 2 ? segX + segW - 2 - x0 : modeW;
                    Rect mr = new Rect(x0, segY + 1, mw, 18);
                    if (mr.contains(mx, my) && !responseRequests.calculating()) {
                        machineSelectionMode = mode;
                        if (mode != MachineSelectionMode.AUTO && selectedMachineIndex < 0) {
                            selectedMachineIndex = plan.machineCandidates().stream()
                                    .filter(c -> c.state() == MachineCandidateView.State.READY)
                                    .findFirst().map(c -> plan.machineCandidates().indexOf(c)).orElse(-1);
                        }
                        return true;
                    }
                }
                int listTop = segY + 27;
                int listBottom = pop.bottom() - 9;
                if (my >= listTop && my < listBottom && !responseRequests.calculating()) {
                    int idx = ((int) my - listTop + machinesPopoverScroll) / 37;
                    if (idx >= 0 && idx < plan.machineCandidates().size()) {
                        selectedMachineIndex = idx;
                        if (machineSelectionMode == MachineSelectionMode.AUTO) {
                            machineSelectionMode = MachineSelectionMode.PREFERRED;
                        }
                        return true;
                    }
                }
            }
            return true;
        }
        return false;
    }

    private void updateTreeViewport() {
        Rect r = workspace.tree();
        treeViewLeft = r.x(); treeViewRight = r.right(); treeViewTop = r.y();
        treeContentTop = r.y() + 2; treeViewBottom = r.bottom();
    }

    private void zoomTree(double factor) {
        double x = (treeViewLeft + treeViewRight) / 2.0, y = (treeContentTop + treeViewBottom) / 2.0;
        applyTreeZoom(treeZoom * factor, x, y);
    }

    private void applyTreeZoom(double targetZoom, double anchorX, double anchorY) {
        double clamped = Math.max(0.25, Math.min(2.2, targetZoom));
        boolean oldLod = treeLayout.isIconLod();
        boolean newLod = clamped < PlanTreeRenderer.ICON_LOD_THRESHOLD;
        if (oldLod == newLod || treeModel == null) {
            double lx = (anchorX - treePanX) / treeZoom;
            double ly = (anchorY - treePanY) / treeZoom;
            treeZoom = clamped;
            treePanX = anchorX - lx * treeZoom;
            treePanY = anchorY - ly * treeZoom;
            return;
        }
        treeLayout.ensureLayout(treeModel.root);
        double ratioX = ((anchorX - treePanX) / treeZoom) / Math.max(1.0, treeLayout.totalWidth());
        double ratioY = ((anchorY - treePanY) / treeZoom) / Math.max(1.0, treeLayout.totalHeight());
        treeLayout.setIconLod(newLod);
        treeLayout.ensureLayout(treeModel.root);
        treeZoom = clamped;
        treePanX = anchorX - ratioX * treeLayout.totalWidth() * treeZoom;
        treePanY = anchorY - ratioY * treeLayout.totalHeight() * treeZoom;
    }

    private void centerMiniMap(double x, double y) {
        treePanX = (treeViewLeft + treeViewRight) / 2.0 - x * treeZoom;
        treePanY = (treeContentTop + treeViewBottom) / 2.0 - y * treeZoom;
    }

    private void renderEmbersSheet(GuiGraphics g) {
        Rect r = workspace.content();
        PlanUiDraw.well(g, r.x(), r.y(), r.width(), r.height());
        if (plan.embersCode() != null && plan.embersCode().length > 0) {
            int cardsPerRow = Math.max(1, Math.min(plan.embersCode().length, (r.width() - 28) / 68));
            embersCardsH = font.lineHeight + 18 + 48 * ((plan.embersCode().length + cardsPerRow - 1) / cardsPerRow);
            embersPedestalH = embersCardsH + (showEmbersModeToggle ? 28 : 0);
        }
        int maxScroll = Math.max(0, embersPedestalH + 12 - r.height());
        embersScroll = Math.max(0, Math.min(embersScroll, maxScroll));
        embersPedestalY = r.y() + 6 - embersScroll;
        embersModeY = embersPedestalY + embersCardsH;
        g.enableScissor(r.x() + 1, r.y() + 1, r.right() - 1, r.bottom() - 1);
        try { renderEmbersPedestalArea(g, font, r.x() + 6, r.width() - 12); }
        finally { g.disableScissor(); }
    }

    private static Component workspaceText(String key, Object... args) {
        return Component.translatable("rsi.plan.workspace." + key, args);
    }

    private static Component storageTargetLabel(StorageNetworkDescriptor descriptor) {
        String displayName = descriptor.displayName();
        String backend = descriptor.reference().backendId().value();
        String networkId = descriptor.reference().networkId();
        if ("refinedstorage".equals(backend)
                && (displayName.startsWith("v1|") || displayName.equals(networkId))) {
            return Component.translatable("rsi.plan.output.rs_target");
        }
        if ("beyonddimensions".equals(backend) && displayName.equals(networkId)) {
            return Component.translatable("rsi.plan.output.bd_target", networkId);
        }
        return Component.literal(displayName);
    }

    private static boolean hasStorageBackend() {
        return ModList.get().isLoaded("refinedstorage")
                || ModList.get().isLoaded("beyonddimensions");
    }

    // ── 余烬基座 ─────────────────────────────────────────────────

    private void renderEmbersPedestalArea(GuiGraphics gfx, Font font, int left, int contentW) {
        int top = embersPedestalY;

        PlanUiDraw.roundedGradient(gfx, left, top, contentW, embersPedestalH, 6f,
                Color.SURFACE.value(), Color.SURFACE.value());
        gfx.fill(left + 1, top + 2, left + 4, top + embersPedestalH - 2, Color.ACCENT.value());

        int[] code = plan.embersCode();
        Component[] aspects = plan.embersAspectNames();
        Component[] inputs = plan.embersInputNames();
        boolean hasCards = code != null && aspects != null && inputs != null;

        int y = top + 4;
        if (hasCards) {
            String hdr = Component.translatable("rsi.embers.pedestal_layout").getString();
            PlanUiDraw.textBackdrop(gfx, font, left + 10, y, hdr, Color.TEXT_BACKDROP.value());
            gfx.drawString(font, hdr, left + 10, y, Color.ACCENT.value());
            if (plan.embersCodeFromCache()) {
                String cachedNote = Component.translatable("rsi.embers.code_from_cache").getString();
                int noteW = font.width(cachedNote);
                gfx.drawString(font, cachedNote, left + contentW - noteW - 12, y, Color.ACCENT.value());
            }
            y += font.lineHeight + 6;
        }

        if (hasCards) {
            int cardW = 64;
            int cardH = 44;
            int cardGap = 4;
            int cardsPerRow = Math.max(1, Math.min(code.length, (contentW - 16) / (cardW + cardGap)));
            int cx = left + 8 + (contentW - 16 - cardsPerRow * (cardW + cardGap) + cardGap) / 2;

            for (int i = 0; i < code.length; i++) {
                int col = i % cardsPerRow;
                int row = i / cardsPerRow;
                int px = cx + col * (cardW + cardGap);
                int py = y + row * (cardH + cardGap);

                PlanUiDraw.rounded(gfx, px, py, cardW, cardH, 4f, Color.SURFACE.value());

                String inputName = i < inputs.length ? inputs[i].getString() : "?";
                int maxNameW = cardW - 8;
                if (font.width(inputName) > maxNameW) {
                    inputName = font.plainSubstrByWidth(inputName, maxNameW - font.width("...")) + "...";
                }
                int nameX = px + cardW / 2 - font.width(inputName) / 2;
                gfx.drawString(font, inputName, nameX, py + 2, Color.TEXT.value());

                String aspectName = i < aspects.length ? aspects[i].getString() : "?";
                if (font.width(aspectName) > maxNameW) {
                    aspectName = font.plainSubstrByWidth(aspectName, maxNameW - font.width("...")) + "...";
                }
                int aspX = px + cardW / 2 - font.width(aspectName) / 2;
                gfx.drawString(font, aspectName, aspX, py + cardH - font.lineHeight - 2, Color.ACCENT.value());

                int sepY = py + cardH / 2;
                gfx.fill(px + 6, sepY - 1, px + cardW - 6, sepY, Color.HOVER_OVERLAY.value());

                String num = String.valueOf(i + 1);
                gfx.drawString(font, num, px + cardW - font.width(num) - 3, py + cardH - font.lineHeight - 1, Color.READY.value());
            }
        }

        // 没有基座卡片时不显示种子，避免和模式切换按钮重叠。
        if (hasCards && plan.embersSeed() != 0) {
            String seedStr = Component.translatable("rsi.embers.seed_label", plan.embersSeed()).getString();
            int seedW = font.width(seedStr);
            int seedX = left + contentW - seedW - 12;
            int seedY = top + embersCardsH - font.lineHeight - 4;
            gfx.drawString(font, seedStr, seedX, seedY, Color.DISABLED.value());
        }

        if (showEmbersModeToggle) {
            String modeLabel = Component.translatable("rsi.embers.mode_label").getString();
            int labelW = font.width(modeLabel);
            int rowCenterX = left + contentW / 2;
            int btnW = 52;
            int btnH = 16;
            int gap = 6;
            int totalW = labelW + 6 + btnW * 2 + gap;
            int rowStartX = rowCenterX - totalW / 2;
            int btnTop = embersModeY + 6;

            gfx.drawString(font, modeLabel, rowStartX, btnTop + (btnH - font.lineHeight) / 2, Color.ACCENT.value());

            int calcX = rowStartX + labelW + 6;
            embersModeCalcX = calcX; embersModeCalcY = btnTop;
            embersModeCalcW = btnW; embersModeCalcH = btnH;
            boolean hoverCalc = mouseX >= calcX && mouseX <= calcX + btnW
                    && mouseY >= btnTop && mouseY <= btnTop + btnH;
            boolean isCalc = !embersInferMode;
            int calcBg = isCalc ? Color.HOVER.value() : (hoverCalc ? Color.SURFACE.value() : Color.SURFACE.value());
            int calcFg = isCalc ? Color.TEXT.value() : (hoverCalc ? Color.READY.value() : Color.READY.value());
            PlanUiDraw.rounded(gfx, calcX, btnTop, btnW, btnH, 4f, calcBg);
            PlanUiDraw.rounded(gfx, calcX + 1, btnTop + 1, btnW - 2, btnH - 2, 3f, Color.SURFACE.value());
            String calcLabel = Component.translatable("rsi.embers.mode_calc").getString();
            gfx.drawString(font, calcLabel,
                    calcX + btnW / 2 - font.width(calcLabel) / 2,
                    btnTop + (btnH - font.lineHeight) / 2, calcFg);
            if (hoverCalc) {
                hoveredStepWarnings = PlanTooltips.action("rsi.plan.tooltip.embers_calc_title",
                        "rsi.plan.tooltip.embers_calc_body");
                hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
            }

            int inferX = calcX + btnW + gap;
            embersModeInferX = inferX; embersModeInferY = btnTop;
            embersModeInferW = btnW; embersModeInferH = btnH;
            boolean hoverInfer = mouseX >= inferX && mouseX <= inferX + btnW
                    && mouseY >= btnTop && mouseY <= btnTop + btnH;
            boolean isInfer = embersInferMode;
            int inferBg = isInfer ? Color.HOVER.value() : (hoverInfer ? Color.SURFACE.value() : Color.SURFACE.value());
            int inferFg = isInfer ? Color.TEXT.value() : (hoverInfer ? Color.READY.value() : Color.READY.value());
            PlanUiDraw.rounded(gfx, inferX, btnTop, btnW, btnH, 4f, inferBg);
            PlanUiDraw.rounded(gfx, inferX + 1, btnTop + 1, btnW - 2, btnH - 2, 3f, Color.SURFACE.value());
            String inferLabel = Component.translatable("rsi.embers.mode_infer").getString();
            gfx.drawString(font, inferLabel,
                    inferX + btnW / 2 - font.width(inferLabel) / 2,
                    btnTop + (btnH - font.lineHeight) / 2, inferFg);
            if (hoverInfer) {
                hoveredStepWarnings = PlanTooltips.action("rsi.plan.tooltip.embers_infer_title",
                        "rsi.plan.tooltip.embers_infer_body");
                hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
            }
        }
    }

    // ── Missing area ──────────────────────────────────────────────

    private static List<Component> displayWarnings(PlanResponse plan) {
        LinkedHashSet<Component> warnings = new LinkedHashSet<>();
        if (plan.modWarnings() != null) warnings.addAll(plan.modWarnings());
        for (IntegrationDiagnostic diagnostic : plan.diagnostics()) {
            if (diagnostic.severity() == IntegrationDiagnostic.Severity.INFO) continue;
            warnings.add(diagnostic.clientMessage());
        }
        return List.copyOf(warnings);
    }

    // ── 递归树与相机（全铺画布 + 悬浮搜索/LOD 徽标 + 底部居中悬浮控制条） ────────

    private void renderTreeArea(GuiGraphics gfx, int left, int areaTop, int contentW,
                                int areaBottom, int mouseX, int mouseY, float partialTick) {
        if (areaBottom <= areaTop) return;
        if (openPopover != Popover.NONE || (detailsPanel != null && detailsPanel.contains(mouseX, mouseY))) {
            mouseX = mouseY = Integer.MIN_VALUE;
        }
        // 内凹蓝图底板 + 点阵
        PlanUiDraw.well(gfx, left, areaTop, contentW, areaBottom - areaTop);
        gfx.drawManaged(() -> CraftingThemeDecoration.sigil(gfx, left, areaTop, contentW, areaBottom - areaTop,
                CraftingUiTheme.current(CraftingUiTheme.Scope.TREE)));
        int gridColor = Color.GRID.value();
        gfx.drawManaged(() -> {
            for (int gx = left + 11; gx < left + contentW - 5; gx += 14) {
                for (int gy = areaTop + 12; gy < areaBottom - 5; gy += 14) gfx.fill(gx, gy, gx + 1, gy + 1, gridColor);
            }
        });

        treeViewLeft = left;
        treeViewTop = areaTop;
        treeViewRight = left + contentW;
        treeViewBottom = areaBottom;
        treeContentTop = areaTop + 2;
        if (!treeCameraInit) centerCamera();
        treeLayout.setIconLod(treeZoom < PlanTreeRenderer.ICON_LOD_THRESHOLD);
        treeLayout.ensureLayout(treeModel.root);

        PlanTreeNode inspected = detailsPanel.selectedNode();
        Set<PlanTreeNode> missingChain = collectMissingChain(treeModel.root);
        if (onlyMissingTree && missingChain.isEmpty()) onlyMissingTree = false;
        treeRenderer.setInspectedNode(inspected);
        treeRenderer.setZoom(treeZoom);
        treeRenderer.setOnlyMissing(onlyMissingTree, missingChain);

        // 悬浮在顶部搜索区或底部控制条上方时不触发底层树节点悬停
        Rect searchRect = new Rect(left + 6, areaTop + 6, Math.min(176, Math.max(80, contentW / 3)), 20);
        boolean expandedTree = treeAllExpanded(treeModel.root);
        String fitLabel = workspaceText("fit").getString();
        String foldLabel = I18n.get(expandedTree ? "rsi.plan.collapse_all" : "rsi.plan.expand_all");
        String missLabel = workspaceText("only_missing_tree").getString();
        int fitW = Math.max(36, font.width(fitLabel) + 10);
        int foldW = Math.max(44, font.width(foldLabel) + 10);
        int missW = Math.max(44, font.width(missLabel) + 10);
        int zoomW = 30;
        int sqBtn = 18;
        int neededBarW = 4 + fitW + 3 + foldW + 3 + missW + 5 + sqBtn + 2 + zoomW + 2 + sqBtn + 4 + sqBtn + 4;
        Rect controlsBar = treeFloatingControlsBounds(left, contentW, areaBottom, neededBarW);
        boolean overOverlay = searchRect.contains(mouseX, mouseY)
                || controlsBar.contains(mouseX, mouseY)
                || miniMap.contains(mouseX, mouseY);
        PlanTreeNode hovered = overOverlay ? null : nodeAt(mouseX, mouseY);
        // 「仅看缺料」模式下未悬停节点时，不被旧选中态覆盖，完整突出缺料主链；选中根节点时也不把整树连线洗成青色
        PlanTreeNode focusNode = hovered != null ? hovered : (onlyMissingTree ? null : inspected);
        boolean highlightBranch = focusNode != null && focusNode != treeModel.root;
        treeRenderer.setActivePathNodes(highlightBranch ? collectPathHighlight(treeModel.root, focusNode) : null);

        if (hovered != null && hovered.prerequisiteBlocked) {
            List<Component> tooltip = new ArrayList<>();
            if (!hovered.displayStack.isEmpty()) {
                tooltip.add(hovered.displayStack.getHoverName().copy().withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
            }
            if (hovered.warnings.isEmpty()) {
                tooltip.add(Component.translatable("rsi.plan.details.blocked_reason_generic")
                        .withStyle(ChatFormatting.RED));
            } else {
                for (Component w : hovered.warnings) {
                    String plain = ChatFormatting.stripFormatting(w.getString());
                    if (plain != null && !plain.isBlank()) {
                        tooltip.add(Component.literal(plain.replaceFirst("^[⚠✔]\\s*", ""))
                                .withStyle(ChatFormatting.RED));
                    }
                }
            }
            tooltip.add(PlanTooltips.hint("rsi.plan.tooltip.tree_click_details"));
            hoveredStepWarnings = tooltip;
            hoveredTooltipX = mouseX;
            hoveredTooltipY = mouseY;
        } else if (hovered != null && hovered.step != null) {
            // 合成步骤节点始终展示配方预览（非阻断提示在右侧步骤详情查看，不遮挡合成表预览）
            hoveredRecipePreviewId = hovered.step.recipeId();
            hoveredRecipePreviewNode = hovered;
            hoveredTooltipX = mouseX;
            hoveredTooltipY = mouseY;
        } else if (hovered != null && !hovered.displayStack.isEmpty()) {
            hoveredItemForTooltip = hovered.lockedMaterial != null
                    ? hovered.lockedMaterial : hovered.displayStack;
            hoveredTooltipX = mouseX;
            hoveredTooltipY = mouseY;
            hoveredTooltipAvail = hovered.available;
            hoveredTooltipNeeded = hovered.needed > 0 ? hovered.needed : hovered.amount;
            hoveredTooltipReference = hovered.referenceOnly;
            hoveredTooltipIsRoot = (hovered == treeModel.root);
        }

        gfx.enableScissor(left + 1, treeContentTop, left + contentW - 1, areaBottom - 1);
        try {
            int logicalLeft = (int) Math.floor((treeViewLeft - treePanX) / treeZoom);
            int logicalTop = (int) Math.floor((treeContentTop - treePanY) / treeZoom);
            int logicalRight = (int) Math.ceil((treeViewRight - treePanX) / treeZoom);
            int logicalBottom = (int) Math.ceil((treeViewBottom - treePanY) / treeZoom);
            gfx.pose().pushPose();
            gfx.pose().translate(treePanX, treePanY, 0);
            gfx.pose().scale((float) treeZoom, (float) treeZoom, 1f);
            treeRenderer.render(gfx, treeLayout, selectedPath, hovered,
                    logicalLeft, logicalTop, logicalRight, logicalBottom);
            gfx.pose().popPose();
        } finally {
            gfx.disableScissor();
        }

        // 悬浮层：左上搜索框 + LOD / 缺料模式微标 + 底部居中悬浮控制条 + 右下小地图
        gfx.flush();
        gfx.pose().pushPose();
        gfx.pose().translate(0, 0, 320);
        try {
            workspaceSearchBounds = searchRect;
            // 左上悬浮搜索栏采用与「物料总览」一致的清爽内凹输入槽，避免阴影重叠和纯白刺眼
            PlanUiDraw.well(gfx, searchRect.x(), searchRect.y(), searchRect.width(), searchRect.height());
            if (workspaceSearch != null) {
                workspaceSearch.setPosition(searchRect.x() + 6, PlanUiDraw.textCenterY(font, searchRect.y(), searchRect.height()));
                workspaceSearch.setWidth(Math.max(10, searchRect.width() - 12));
                workspaceSearch.setTextColor(Color.TEXT.value());
                workspaceSearch.setHint(workspaceText("search_tree"));
                workspaceSearch.render(gfx, this.mouseX, this.mouseY, partialTick);
            }

            // 右侧简洁直边状态标签（无重叠阴影，与搜索栏严格齐平）
            int pct = (int) Math.round(treeZoom * 100);
            String lodText = workspaceText(treeZoom < PlanTreeRenderer.ICON_LOD_THRESHOLD
                    ? "lod_icon" : "lod_standard", pct).getString();
            int lodW = font.width(lodText) + 12;
            int tagX = searchRect.right() + 6;
            if (tagX + lodW < left + contentW - 6) {
                Rect lodRect = new Rect(tagX, searchRect.y(), lodW, searchRect.height());
                PlanUiDraw.framed(gfx, lodRect.x(), lodRect.y(), lodRect.width(), lodRect.height(), 0,
                        Color.SURFACE.value(), Color.BORDER.value());
                chrome.label(gfx, lodText, lodRect.x() + 6,
                        PlanUiDraw.textCenterY(font, lodRect.y(), lodRect.height()), lodW - 10, Color.MUTED);
                if (lodRect.contains(this.mouseX, this.mouseY)) {
                    hoveredStepWarnings = PlanTooltips.of(
                            PlanTooltips.titleText(ChatFormatting.AQUA, lodText),
                            PlanTooltips.body("rsi.plan.tooltip.tree_lod"),
                            PlanTooltips.hint("rsi.plan.tooltip.tree_lod_hint"));
                    hoveredTooltipX = this.mouseX; hoveredTooltipY = this.mouseY;
                }
                tagX += lodW + 5;
            }
            if (onlyMissingTree && tagX + 54 < left + contentW - 6) {
                String mTag = workspaceText("only_missing_tree").getString();
                int mw = font.width(mTag) + 12;
                Rect mr = new Rect(tagX, searchRect.y(), mw, searchRect.height());
                PlanUiDraw.framed(gfx, mr.x(), mr.y(), mr.width(), mr.height(), 0,
                        Color.ERROR_SURFACE.value(), Color.ERROR.value());
                chrome.label(gfx, mTag, mr.x() + 6,
                        PlanUiDraw.textCenterY(font, mr.y(), mr.height()), mw - 10, Color.ERROR);
                if (mr.contains(this.mouseX, this.mouseY)) {
                    hoveredStepWarnings = PlanTooltips.of(
                            PlanTooltips.title(ChatFormatting.RED, "rsi.plan.tooltip.tree_only_missing_title"),
                            PlanTooltips.body("rsi.plan.tooltip.pill_missing_desc_tree"),
                            PlanTooltips.hint("rsi.plan.tooltip.tree_only_missing_hint"));
                    hoveredTooltipX = this.mouseX; hoveredTooltipY = this.mouseY;
                }
            }

            // 底部居中悬浮控制条（宽度动态匹配按钮总宽，永不溢出底板）
            PlanUiDraw.dropShadow(gfx, controlsBar.x(), controlsBar.y(), controlsBar.width(), controlsBar.height(), 2);
            PlanWorkspaceChrome.panel(gfx, controlsBar, Color.PANEL, Color.BORDER);
            int cx = controlsBar.x() + 4;
            int cy = controlsBar.y() + 3;
            int barBtnH = controlsBar.height() - 6;
            int maxRight = controlsBar.right() - 4;
            if (cx + fitW <= maxRight) {
                Rect fitRect = new Rect(cx, cy, fitW, barBtnH);
                chrome.button(gfx, fitRect, fitLabel, false, true,
                        this.mouseX, this.mouseY, this::fitTree);
                if (fitRect.contains(this.mouseX, this.mouseY)) {
                    hoveredStepWarnings = PlanTooltips.action("rsi.plan.workspace.fit",
                            "rsi.plan.tooltip.tree_fit", "rsi.plan.tooltip.shortcut_fit");
                    hoveredTooltipX = this.mouseX; hoveredTooltipY = this.mouseY;
                }
                cx += fitW + 3;
            }
            if (cx + foldW <= maxRight) {
                Rect foldRect = new Rect(cx, cy, foldW, barBtnH);
                chrome.button(gfx, foldRect, foldLabel, false, true,
                        this.mouseX, this.mouseY, () -> { setAllExpanded(treeModel.root, !expandedTree); treeLayout.markDirty(); });
                if (foldRect.contains(this.mouseX, this.mouseY)) {
                    hoveredStepWarnings = PlanTooltips.action(
                            expandedTree ? "rsi.plan.collapse_all" : "rsi.plan.expand_all",
                            expandedTree ? "rsi.plan.tooltip.tree_collapse" : "rsi.plan.tooltip.tree_expand");
                    hoveredTooltipX = this.mouseX; hoveredTooltipY = this.mouseY;
                }
                cx += foldW + 3;
            }
            if (cx + missW <= maxRight) {
                Rect missBtnRect = new Rect(cx, cy, missW, barBtnH);
                chrome.button(gfx, missBtnRect, missLabel,
                        onlyMissingTree, true, this.mouseX, this.mouseY, this::toggleOnlyMissingTree);
                if (missBtnRect.contains(this.mouseX, this.mouseY)) {
                    hoveredStepWarnings = PlanTooltips.of(
                            PlanTooltips.title(onlyMissingTree ? ChatFormatting.RED : ChatFormatting.AQUA,
                                    "rsi.plan.workspace.only_missing_tree"),
                            PlanTooltips.body("rsi.plan.tooltip.pill_missing_desc_tree"),
                            PlanTooltips.hint(onlyMissingTree
                                    ? "rsi.plan.tooltip.pill_missing_tree_off"
                                    : "rsi.plan.tooltip.pill_missing_tree_on"));
                    hoveredTooltipX = this.mouseX; hoveredTooltipY = this.mouseY;
                }
                cx += missW + 5;
            }
            if (cx + sqBtn * 2 + zoomW + 4 <= maxRight) {
                Rect zoomOutRect = new Rect(cx, cy, sqBtn, barBtnH);
                chrome.button(gfx, zoomOutRect, "−", false, true, this.mouseX, this.mouseY, () -> zoomTree(1 / 1.15));
                if (zoomOutRect.contains(this.mouseX, this.mouseY)) {
                    hoveredStepWarnings = PlanTooltips.of(
                            PlanTooltips.title("rsi.plan.tooltip.tree_zoom_out"),
                            PlanTooltips.body("rsi.plan.tooltip.tree_zoom_current", pct),
                            PlanTooltips.hint("rsi.plan.tooltip.tree_zoom_hint"));
                    hoveredTooltipX = this.mouseX; hoveredTooltipY = this.mouseY;
                }
                cx += sqBtn + 2;
                String zoomLbl = pct + "%";
                chrome.label(gfx, zoomLbl, cx + (zoomW - font.width(zoomLbl)) / 2,
                        PlanUiDraw.textCenterY(font, cy, barBtnH), zoomW, Color.TEXT);
                cx += zoomW + 2;
                Rect zoomInRect = new Rect(cx, cy, sqBtn, barBtnH);
                chrome.button(gfx, zoomInRect, "+", false, true, this.mouseX, this.mouseY, () -> zoomTree(1.15));
                if (zoomInRect.contains(this.mouseX, this.mouseY)) {
                    hoveredStepWarnings = PlanTooltips.of(
                            PlanTooltips.title("rsi.plan.tooltip.tree_zoom_in"),
                            PlanTooltips.body("rsi.plan.tooltip.tree_zoom_current", pct),
                            PlanTooltips.hint("rsi.plan.tooltip.tree_zoom_hint"));
                    hoveredTooltipX = this.mouseX; hoveredTooltipY = this.mouseY;
                }
                cx += sqBtn + 4;
            }
            if (cx + sqBtn <= maxRight) {
                Rect helpRect = new Rect(cx, cy, sqBtn, barBtnH);
                chrome.button(gfx, helpRect, "?", false, true, this.mouseX, this.mouseY, () -> {});
                if (helpRect.contains(this.mouseX, this.mouseY)) {
                    List<Component> helpLines = new ArrayList<>();
                    helpLines.add(PlanTooltips.title("rsi.plan.tree_help_title"));
                    for (String line : Component.translatable("rsi.plan.tree_help").getString().split("\n")) {
                        helpLines.add(PlanTooltips.bodyText(line));
                    }
                    hoveredStepWarnings = helpLines;
                    hoveredTooltipX = this.mouseX; hoveredTooltipY = this.mouseY;
                }
            }
        } finally {
            gfx.flush();
            gfx.pose().popPose();
        }

        // 右下角缩略导航（避开底部居中控制条）
        miniMap.render(gfx, font, treeLayout,
                new Rect(treeViewLeft, treeContentTop, treeViewRight - treeViewLeft,
                        Math.max(1, controlsBar.y() - treeContentTop - 2)),
                treePanX, treePanY, treeZoom, inspected);
    }

    private Rect treeFloatingControlsBounds(int left, int contentW, int areaBottom, int preferredW) {
        int barW = Math.min(Math.max(60, contentW - 12), preferredW);
        int barH = 24;
        return new Rect(left + (contentW - barW) / 2, areaBottom - barH - 6, barW, barH);
    }

    private void toggleOnlyMissingTree() {
        if (onlyMissingTree) {
            onlyMissingTree = false;
            return;
        }
        Set<PlanTreeNode> missingChain = treeModel == null ? Set.of() : collectMissingChain(treeModel.root);
        if (missingChain.isEmpty()) {
            showToast(workspaceText("only_missing_none"), Color.READY);
            return;
        }
        onlyMissingTree = true;
    }

    private String resolveTreeWorkstationName(PlanStep step) {
        if (step == null) return "";
        if (step.modType() != null) {
            String bound = PlanRenderEngine.findBoundMachineLabel(step.modType().id(), step.recipeId());
            if (bound != null && !bound.isBlank()) return bound;
        }
        var station = recipePreview.workstationName(step.recipeId());
        if (station.isPresent() && !station.get().getString().isBlank()) {
            return station.get().getString();
        }
        return step.modType() != null
                ? PlanRenderEngine.formatMachineLabel(step)
                : workspaceText("recursive_crafting").getString();
    }

    private static Set<PlanTreeNode> collectMissingChain(PlanTreeNode root) {
        Set<PlanTreeNode> result = Collections.newSetFromMap(new IdentityHashMap<>());
        markMissingChain(root, result);
        return result;
    }

    private static boolean markMissingChain(PlanTreeNode node, Set<PlanTreeNode> out) {
        boolean bad = node.missingCount > 0 || node.prerequisiteBlocked;
        for (PlanTreeNode child : node.children) {
            if (markMissingChain(child, out)) bad = true;
        }
        if (bad) out.add(node);
        return bad;
    }

    private Set<PlanTreeNode> collectPathHighlight(PlanTreeNode root, PlanTreeNode focus) {
        Set<PlanTreeNode> set = Collections.newSetFromMap(new IdentityHashMap<>());
        List<PlanTreeNode> ancestors = new ArrayList<>();
        if (findNodePath(root, focus, ancestors)) {
            set.addAll(ancestors);
        }
        collectDescendants(focus, set);
        return set;
    }

    private static void collectDescendants(PlanTreeNode node, Set<PlanTreeNode> out) {
        out.add(node);
        for (PlanTreeNode child : node.children) collectDescendants(child, out);
    }

    /** 在不破坏当前视图或右侧子页状态的前提下，将合成树相机展开并定位到指定节点。 */
    private void focusNodeInTree(@Nullable PlanTreeNode target) {
        if (target == null || treeModel == null) return;
        updateTreeViewport();
        if (revealNode(treeModel.root, target)) treeLayout.markDirty();
        treeLayout.setIconLod(treeZoom < PlanTreeRenderer.ICON_LOD_THRESHOLD);
        treeLayout.ensureLayout(treeModel.root);
        PlanTreeLayout.Box b = treeLayout.boxFor(target);
        if (b == null) return;
        double viewCx = (treeViewLeft + treeViewRight) / 2.0;
        double viewCy = (treeContentTop + treeViewBottom - 20) / 2.0;
        treePanX = viewCx - b.connectorX() * treeZoom;
        treePanY = viewCy - (b.y() + b.h() / 2.0) * treeZoom;
        treeCameraInit = true;
    }

    /** Pan the camera so the node with this key sits at the viewport center. */
    private void centerOnKey(IngredientKey key) {
        PlanTreeNode node = treeModel.findByKey(key);
        if (node != null) navigateToNode(node);
    }

    /** 定位时展开祖先；不改变玩家选择的配方和材料。 */
    private void navigateToNode(PlanTreeNode node) {
        navigateToNode(node, false);
    }

    private void navigateToNode(PlanTreeNode node, boolean magnify) {
        if (node == null) return;
        switchView(false, false);
        detailsPanel.locate(node);
        layoutWorkspace();
        updateTreeViewport();
        if (revealNode(treeModel.root, node)) treeLayout.markDirty();
        if (magnify && treeZoom < PlanTreeRenderer.ICON_LOD_THRESHOLD) {
            treeZoom = 0.85;
        }
        treeLayout.setIconLod(treeZoom < PlanTreeRenderer.ICON_LOD_THRESHOLD);
        treeLayout.ensureLayout(treeModel.root);
        PlanTreeLayout.Box b = treeLayout.boxFor(node);
        if (b == null) return;
        int visualHeight = b.h() + (treeLayout.isIconLod() || PlanTreeLayout.showsLabel(node) ? 0 : font.lineHeight + 3
                + (node.step != null && node.step.modType() != null ? font.lineHeight + 6 : 0));
        if (magnify) {
            double fit = Math.min(Math.max(1, treeViewRight - treeViewLeft - 16) / (double) b.w(),
                    Math.max(1, treeViewBottom - treeContentTop - 36) / (double) visualHeight);
            treeZoom = Math.max(treeZoom, Math.min(1.35, fit));
        }
        double viewCx = (treeViewLeft + treeViewRight) / 2.0;
        double viewCy = (treeContentTop + treeViewBottom - 20) / 2.0;
        treePanX = viewCx - (magnify ? b.centerX() : b.connectorX()) * treeZoom;
        treePanY = viewCy - (b.y() + (magnify ? visualHeight : b.h()) / 2.0) * treeZoom;
        treeCameraInit = true;
    }

    private boolean revealNode(PlanTreeNode parent, PlanTreeNode target) {
        List<PlanTreeNode> path = new ArrayList<>();
        if (!findNodePath(parent, target, path)) return false;
        boolean changed = false;
        for (PlanTreeNode ancestor : path) {
            if (ancestor != target && !ancestor.expanded) { ancestor.expanded = true; changed = true; }
        }
        return changed;
    }

    private boolean findNodePath(PlanTreeNode current, PlanTreeNode target, List<PlanTreeNode> path) {
        path.add(current);
        if (current == target) return true;
        for (PlanTreeNode child : current.children) if (findNodePath(child, target, path)) return true;
        path.remove(path.size() - 1);
        return false;
    }

    private void fitTree() {
        double availableWidth = Math.max(1, treeViewRight - treeViewLeft - 28);
        double availableHeight = Math.max(1, treeViewBottom - treeContentTop - 52);
        treeLayout.setIconLod(false);
        treeLayout.ensureLayout(treeModel.root);
        double stdZoom = Math.min(1.0, Math.min(
                availableWidth / Math.max(1, treeLayout.totalWidth()),
                availableHeight / Math.max(1, treeLayout.totalHeight() + 16)));
        if (stdZoom >= PlanTreeRenderer.ICON_LOD_THRESHOLD) {
            treeZoom = stdZoom;
        } else {
            treeLayout.setIconLod(true);
            treeLayout.ensureLayout(treeModel.root);
            double lodZoom = Math.min(PlanTreeRenderer.ICON_LOD_THRESHOLD - 0.01, Math.min(
                    availableWidth / Math.max(1, treeLayout.totalWidth()),
                    availableHeight / Math.max(1, treeLayout.totalHeight() + 16)));
            treeZoom = Math.max(0.25, lodZoom);
        }
        treePanX = (treeViewLeft + treeViewRight - treeLayout.totalWidth() * treeZoom) / 2.0;
        treePanY = treeContentTop + Math.max(12.0, (availableHeight - treeLayout.totalHeight() * treeZoom) / 2.0);
        treeCameraInit = true;
    }

    /**
     * Switch a node to an alternative recipe. Reuses the card-mode server round-trip: update the
     * current forced overrides and send a preview
     * {@link GenericCraftPacket}; the server re-resolves and the returned {@link PlanResponse}
     * flows through {@link #updatePlan}, which rebuilds the tree. Target-node switches replace the
     * root recipe; intermediate switches go into the forced map keyed by item id.
     */
    private void selectTreeBranch(PlanTreeNode node, @Nullable ResourceLocation recipeId) {
        if (node == null || !RecipeCandidateRules.canSelect(node, recipeId)) return;

        ResourceLocation preferenceKey = CraftingResolver
                .preferenceKey(node.key.stack(1));
        boolean isTarget = node.depth == 0;
        pendingCandidateSwitch = new PendingCandidateSwitch(
                node.key, selectedPath.snapshotBranch(node.key), recipeCandidatePanel.draftPreferences());
        if (recipeId == null || isTarget) {
            // 根配方由请求 recipeId 表达，不能再作为中间材料约束带到确认包。
            selectedPath.clearBranch(node.key);
        } else {
            int idx = node.step == null ? 0
                    : Math.max(0, node.step.alternatives().indexOf(recipeId));
            selectedPath.selectBranch(node.key, idx, recipeId);
        }

        Map<String, String> forced = exportForcedSelections();
        ResourceLocation rootRid = ResourceLocation.tryParse(plan.recipeId());
        if (isTarget && recipeId != null) {
            rootRid = recipeId;
            if (preferenceKey != null) forced.remove(preferenceKey.toString());
        } else if (recipeId == null && preferenceKey != null) {
            forced.remove(preferenceKey.toString());
        }

        sendCraftPacket(rootRid, true, forced, currentRepeat, false);
    }

    private void cancelStockOnly(PlanTreeNode node, ResourceLocation fallbackRecipe) {
        selectTreeBranch(node, fallbackRecipe);
    }

    private void recipeExclusionChanged(PlanTreeNode node) {
        if (node == null) return;
        ResourceLocation preferenceKey = CraftingResolver
                .preferenceKey(node.key.stack(1));
        ResourceLocation currentRecipe = node.step == null ? null : node.step.recipeId();
        pendingCandidateSwitch = new PendingCandidateSwitch(
                node.key, selectedPath.snapshotBranch(node.key),
                recipeCandidatePanel.draftPreferences());
        Set<String> excluded = pendingCandidateSwitch.preferences().excludedRecipes();
        if (currentRecipe != null && excluded.contains(currentRecipe.toString())) {
            selectedPath.clearBranch(node.key);
        }
        Map<String, String> forced = exportForcedSelections();
        if (preferenceKey != null && currentRecipe != null && excluded.contains(currentRecipe.toString())) {
            forced.remove(preferenceKey.toString());
        }
        sendCraftPacket(ResourceLocation.tryParse(plan.recipeId()), true, forced,
                currentRepeat, false);
    }

    /** 配方切换响应重建树后，重新打开原节点的候选卡片，便于继续切换。 */
    private void reopenPendingCandidates(List<Component> failure) {
        previewFeedback = failure.stream().filter(message -> !message.getString().isBlank()).findFirst()
                .orElse(workspaceText("recalculate_failed"));
        previewFeedbackColor = Color.ERROR;
        showToast(previewFeedback, Color.ERROR);
        pendingCandidateSwitch = null;
        pendingMaterialChoice = null;
        if (detailsPanel != null) {
            detailsPanel.update(plan, executionPreview, treeModel.root, displayWarnings(plan));
            detailsPanel.showPreviewFailure(failure);
        }
    }

    private void commitPendingCandidateSwitch() {
        if (pendingMaterialChoice != null) pendingMaterialChoice.commit(PLAN_PREFS_PATH);
        PendingCandidateSwitch pending = pendingCandidateSwitch;
        if (pending == null) return;
        CraftingPlanPreferences.Snapshot stored = CraftingPlanPreferences.load(PLAN_PREFS_PATH);
        CraftingPlanPreferences.Snapshot draft = pending.preferences();
        if (CraftingPlanPreferences.save(PLAN_PREFS_PATH, new CraftingPlanPreferences.Snapshot(
                stored.outputDestination(), draft.recipeChoices(), stored.ingredientChoices(), draft.excludedRecipes(), stored.materialSources()))
                && !stored.excludedRecipes().equals(draft.excludedRecipes())) {
            ClientRecipeExclusions.invalidate();
        }
    }

    private void rollbackPendingCandidateSwitch() {
        if (pendingMaterialChoice != null) pendingMaterialChoice.rollback(materialLocks);
        PendingCandidateSwitch pending = pendingCandidateSwitch;
        if (pending == null) return;
        selectedPath.restoreBranch(pending.key(), pending.previous());
    }

    private void forgetRecipePreference(PlanTreeNode node) {
        if (node == null) return;
        ResourceLocation preferenceKey = CraftingResolver.preferenceKey(node.key.stack(1));
        pendingCandidateSwitch = new PendingCandidateSwitch(
                node.key, selectedPath.snapshotBranch(node.key),
                recipeCandidatePanel.draftPreferences());
        selectedPath.clearBranch(node.key);
        Map<String, String> forced = exportForcedSelections();
        if (preferenceKey != null) forced.remove(preferenceKey.toString());
        sendCraftPacket(ResourceLocation.tryParse(plan.recipeId()), true, forced,
                currentRepeat, false);
    }

    /** Embers Calculate mode is a COMMON config; the server's value governs. */
    private static boolean embersCalcEnabled() {
        return ClientSyncedConfig.isSynced()
                ? ClientSyncedConfig.ENABLE_EMBERS_ALCHEMY_CALC
                : RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_CALC.get();
    }

    private void openRecipeCandidates(PlanTreeNode node) {
        if (workspaceSearch != null) workspaceSearch.setFocused(false);
        if (node == null) return;
        openPopover = Popover.NONE;
        unfocusRepeatCountInput();
        setFocused(null);
        detailsPanel.open(node);
    }

    @Nullable
    private PlanTreeNode candidateNodeFor(PlanTreeNode node) {
        if (node == null) return null;
        if (node.step != null) {
            candidateStepHistory.put(node.key, node.step);
            return node;
        }
        PlanStep retained = candidateStepHistory.get(node.key);
        if (retained == null) {
            return canConfigureRecipeBranch(node) ? node : null;
        }
        PlanTreeNode candidateNode = new PlanTreeNode(
                node.key, node.displayStack, node.amount, node.depth,
                retained, node.graphNodeId, node.demandRole);
        candidateNode.productionAmount = node.productionAmount;
        candidateNode.available = node.available;
        candidateNode.needed = node.needed;
        candidateNode.missingCount = node.missingCount;
        candidateNode.cycle = node.cycle;
        candidateNode.limited = node.limited;
        candidateNode.lockedMaterial = node.lockedMaterial;
        candidateNode.materialLockKey = node.materialLockKey;
        candidateNode.materialOptions = node.materialOptions;
        candidateNode.recipeOptions = node.recipeOptions;
        candidateNode.ingredient = node.ingredient;
        return candidateNode;
    }

    private boolean canConfigureRecipeBranch(PlanTreeNode node) {
        if (node == null || node.containsCycle()) return false;
        if (node.step != null) return true;
        return node.depth > 0
                && CraftingResolver.preferenceKey(node.key.stack(1)) != null;
    }

    private void selectMaterial(PlanTreeNode node, ItemStack option) {
        if (node.materialLockKey == null || responseRequests.calculating()) return;
        ResourceLocation rootRecipe = ResourceLocation.tryParse(plan.recipeId());
        if (rootRecipe == null) return;
        pendingMaterialChoice = new PendingMaterialChoice(materialLocks, node.materialLockKey, option);
        detailsPanel.expectMaterial(option);
        sendCraftPacket(rootRecipe, true, exportForcedSelections(), currentRepeat, false);
    }

    private void loadStoredMaterialChoices() {
        preferredMaterials.clear();
        preferredMaterials.putAll(
                CraftingPlanPreferences.load(PLAN_PREFS_PATH).ingredientChoices());
    }

    private Map<String, ItemStack> materialDisplayLocks() {
        if (preferredMaterials.isEmpty()) return materialLocks;
        Map<String, ItemStack> merged = new LinkedHashMap<>(preferredMaterials);
        merged.putAll(materialLocks);
        return merged;
    }

    /** 侧栏开关或视图变化时，按主内容实际宽度重新排材料和缺料提示。 */

    /** Center the root near the top-center of the viewport (leaving room for the strip) and reset zoom. */
    private void centerCamera() {
        double viewW = Math.max(1, treeViewRight - treeViewLeft);
        double viewH = Math.max(1, treeViewBottom - treeContentTop - 44);
        treeLayout.setIconLod(false);
        treeLayout.ensureLayout(treeModel.root);
        double stdFit = Math.min(1.0, Math.min(
                (viewW - 24) / Math.max(1, treeLayout.totalWidth()),
                (viewH - 16) / Math.max(1, treeLayout.totalHeight() + 14)));
        if (stdFit >= PlanTreeRenderer.ICON_LOD_THRESHOLD) {
            treeZoom = stdFit;
        } else {
            treeLayout.setIconLod(true);
            treeLayout.ensureLayout(treeModel.root);
            double lodFit = Math.min(PlanTreeRenderer.ICON_LOD_THRESHOLD - 0.01, Math.min(
                    (viewW - 24) / Math.max(1, treeLayout.totalWidth()),
                    (viewH - 16) / Math.max(1, treeLayout.totalHeight() + 14)));
            treeZoom = Math.max(0.45, lodFit);
        }
        PlanTreeLayout.Box rootBox = treeLayout.boxFor(treeModel.root);
        int rootCenter = rootBox != null ? rootBox.connectorX() : treeLayout.totalWidth() / 2;
        treePanX = treeViewLeft + viewW / 2 - rootCenter * treeZoom;
        treePanY = treeContentTop + 14;
        treeCameraInit = true;
    }

    private boolean inTreeViewport(double sx, double sy) {
        return !materialView && !embersDetailsOpen && sx >= treeViewLeft && sx < treeViewRight
                && sy >= treeViewTop && sy < treeViewBottom;
    }

    /** Node under a screen point via the single screenToTree inverse transform, or null. */
    private PlanTreeNode nodeAt(double sx, double sy) {
        if (!inTreeViewport(sx, sy) || sy < treeContentTop) return null;
        int lx = (int) Math.round((sx - treePanX) / treeZoom);
        int ly = (int) Math.round((sy - treePanY) / treeZoom);
        PlanTreeLayout.Box box = treeLayout.hitTest(lx, ly);
        if (box == null) return null;
        if (treeZoom < PlanTreeRenderer.ICON_LOD_THRESHOLD) {
            int size = 34;
            int iconLeft = box.connectorX() - size / 2;
            int iconTop = box.y() + (box.h() - size) / 2;
            if (lx < iconLeft || lx >= iconLeft + size || ly < iconTop || ly >= iconTop + size) return null;
        }
        return box.node();
    }

    /** Collapse/expand every node sharing the target's key (same-key sync, §3.6). */
    private void toggleCollapseSameKey(PlanTreeNode target) {
        if (target == treeModel.root || target.isLeaf()) return;
        boolean expand = !target.expanded;
        setExpandedForKey(treeModel.root, target.key, expand);
        treeLayout.markDirty();
    }

    private void setExpandedForKey(PlanTreeNode node, IngredientKey key, boolean expand) {
        if (node.key.equals(key) && !node.isLeaf()) node.expanded = expand;
        for (PlanTreeNode child : node.children) setExpandedForKey(child, key, expand);
    }

    /** True when every foldable (non-leaf, non-root) node in the tree is expanded. */
    private boolean treeAllExpanded(PlanTreeNode node) {
        if (!node.isLeaf() && node.depth != 0 && !node.expanded) return false;
        for (PlanTreeNode child : node.children) {
            if (!treeAllExpanded(child)) return false;
        }
        return true;
    }

    /** Expand or collapse every foldable node. Collapse keeps the root open so the tree never vanishes. */
    private void setAllExpanded(PlanTreeNode node, boolean expand) {
        boolean keepOpen = !expand && node.depth == 0;
        if (!node.isLeaf() && !keepOpen) node.expanded = expand;
        for (PlanTreeNode child : node.children) setAllExpanded(child, expand);
    }

    /** Node whose bottom-center [+]/[−] fold indicator is under a screen point, or null. */
    private PlanTreeNode foldIndicatorAt(double sx, double sy) {
        if (!inTreeViewport(sx, sy) || sy < treeContentTop) return null;
        int lx = (int) Math.round((sx - treePanX) / treeZoom);
        int ly = (int) Math.round((sy - treePanY) / treeZoom);
        boolean iconLod = treeZoom < PlanTreeRenderer.ICON_LOD_THRESHOLD;
        for (PlanTreeLayout.Box b : treeLayout.boxes()) {
            PlanTreeNode n = b.node();
            if (n.isLeaf() || n.depth == 0 || n.children.isEmpty()) continue;
            int cx = b.connectorX();
            int cy = iconLod ? b.y() + (b.h() + 34) / 2 + 1 : b.bottom() + 1;
            if (lx >= cx - 6 && lx <= cx + 6 && ly >= cy - 6 && ly <= cy + 6) return n;
        }
        return null;
    }

    @Nullable
    private PlanTreeNode gestureNodeAt(double mouseX, double mouseY) {
        if (detailsPanel != null && detailsPanel.contains(mouseX, mouseY)
) return null;
        return nodeAt(mouseX, mouseY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (themeButton != null && themeButton.wheelScrolled(delta)) return true;
        if (openPopover == Popover.MACHINES && machinesPopoverBounds().contains(mouseX, mouseY)) {
            machinesPopoverScroll = Math.max(0, Math.min(machinesPopoverMaxScroll,
                    machinesPopoverScroll - (int) (delta * 37)));
            return true;
        }
        Rect qtyArea = detailsPanel == null ? null : detailsPanel.qtyControlArea();
        if (externalRequest == null && qtyArea != null && qtyArea.contains(mouseX, mouseY)) {
            int step = hasControlDown() ? 64 : (hasShiftDown() ? 10 : 1);
            setRepeatCount(clampRepeatCount(currentRepeat + (delta > 0 ? step : -step)), true);
            return true;
        }
        if (!materialView && !embersDetailsOpen && workspaceSearch != null && workspaceSearch.isFocused()
                && treeSearch.scroll(mouseX, mouseY, delta)) return true;
        if (detailsPanel != null && detailsPanel.mouseScrolled(mouseX, mouseY, delta)) return true;
        if (workspace != null && workspace.content().contains(mouseX, mouseY)) {
            if (materialView) { materialTable.scroll(delta); return true; }
            if (embersDetailsOpen) { embersScroll -= (int) (delta * 24); return true; }
        }

        if (inTreeViewport(mouseX, mouseY)) {
            double factor = delta > 0 ? 1.12 : 1 / 1.12;
            applyTreeZoom(treeZoom * factor, mouseX, mouseY);
            return true;
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (themeButton != null && themeButton.isWheelOpen()) return true;
        if (!materialView && !embersDetailsOpen && miniMap.drag(mx, my, this::centerMiniMap)) return true;
        if (treeMouseGesture.captures(button)) {
            PlanTreeMouseGesture.PanDelta movement = treeMouseGesture.drag(mx, my, button);
            treePanX += movement.deltaX();
            treePanY += movement.deltaY();
            return true;
        }
        if (detailsPanel != null && (detailsPanel.contains(mx, my)
                || detailsPanel.contains(mx - dx, my - dy))) return true;
        return true;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (themeButton != null && themeButton.mouseClicked(mx, my, button)) return true;
        if (openPopover != Popover.NONE) {
            if (clickPopover(mx, my, button)) return true;
            Rect qtyRow = detailsPanel == null ? null : detailsPanel.qtyPopoverAnchor();
            Rect trigger = detailsPanel == null ? null
                    : openPopover == Popover.QUANTITY
                            ? (qtyRow == null ? null : new Rect(qtyRow.right() - 16, qtyRow.y(), 16, qtyRow.height()))
                    : openPopover == Popover.SOURCES ? detailsPanel.sourcesPopoverAnchor()
                    : detailsPanel.machinesPopoverAnchor();
            openPopover = Popover.NONE;
            if (trigger != null && trigger.contains(mx, my)) return true;
        }
        treeMouseGesture.cancel();
        if (treeSearch != null) {
            if (!materialView && !embersDetailsOpen && workspaceSearch != null && workspaceSearch.isFocused()
                    && treeSearch.click(mx, my, button)) return true;
            treeSearch.close();
        }
        if (button == 0 && workspaceSearchBounds != null && workspaceSearchBounds.contains(mx, my)) {
            workspaceSearch.mouseClicked(mx, my, button);
            workspaceSearch.setFocused(true);
            openPopover = Popover.NONE;
            unfocusRepeatCountInput();
            detailsPanel.releaseFocus();
            if (!materialView && !embersDetailsOpen) treeSearch.show();
            return true;
        }
        if (workspaceSearch != null) workspaceSearch.setFocused(false);

        Rect repeatInput = detailsPanel == null ? null : detailsPanel.repeatInputArea();
        boolean overRepeatInput = button == 0 && repeatInput != null && repeatInput.contains(mx, my);
        if (!overRepeatInput) unfocusRepeatCountInput();
        if (overRepeatInput) {
            if (repeatCountBox != null && repeatCountBox.isFocused()) {
                repeatCountBox.mouseClicked(mx, my, button);
            } else {
                focusRepeatCountInput();
            }
            return true;
        }

        if (detailsPanel != null && !detailsPanel.contains(mx, my)) {
            detailsPanel.releaseFocus();
        }
        if (chrome != null && chrome.click(mx, my, button)) return true;

        if (detailsPanel != null && detailsPanel.contains(mx, my)) {
            detailsPanel.mouseClicked(mx, my, button);
            return true;
        }

        if (materialView && materialTable.click(mx, my, button)) return true;
        if (!materialView && !embersDetailsOpen && miniMap.click(mx, my, button, this::centerMiniMap)) return true;

        if (!materialView && !embersDetailsOpen && treeModel != null) {
            PlanTreeNode fold = foldIndicatorAt(mx, my);
            if (fold != null) {
                if (button == 0) toggleCollapseSameKey(fold);
                return true;
            }
            if (inTreeViewport(mx, my)) {
                if (treeMouseGesture.begin(mx, my, button, nodeAt(mx, my))) return true;
                if (button == 0) {
                    PlanTreeNode node = nodeAt(mx, my);
                    if (node != null) openRecipeCandidates(node);
                }
                return true;
            }
        }

        if (button == 0 && embersDetailsOpen && showEmbersModeToggle) {
            if (mx >= embersModeCalcX && mx <= embersModeCalcX + embersModeCalcW
                    && my >= embersModeCalcY && my <= embersModeCalcY + embersModeCalcH) {
                embersInferMode = false;
                return true;
            }
            if (mx >= embersModeInferX && mx <= embersModeInferX + embersModeInferW
                    && my >= embersModeInferY && my <= embersModeInferY + embersModeInferH) {
                embersInferMode = true;
                return true;
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (themeButton != null && themeButton.isWheelOpen()) return true;
        miniMap.release();
        if (treeMouseGesture.captures(button)) {
            PlanTreeNode selected = treeMouseGesture.release(mx, my, button, gestureNodeAt(mx, my));
            if (selected != null && selected.step != null) {
                openRecipeInJei(selected.step.recipeId());
            }
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        boolean enter = keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER;
        boolean confirmWithSpace = keyCode == GLFW.GLFW_KEY_SPACE && confirmButton != null && confirmButton.isFocused();
        if (heldConfirmationKeys.contains(keyCode)) return true;
        if (enter || confirmWithSpace) heldConfirmationKeys.add(keyCode);
        if (themeButton != null && themeButton.wheelKeyPressed(keyCode)) return true;
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && openPopover != Popover.NONE) {
            openPopover = Popover.NONE;
            return true;
        }
        if (workspaceSearch != null && workspaceSearch.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                treeSearch.close(); workspaceSearch.setFocused(false); return true;
            }
            if (!materialView && !embersDetailsOpen && treeSearch.keyPressed(keyCode)) return true;
            if (enter) return true;
            workspaceSearch.keyPressed(keyCode, scanCode, modifiers);
            return true;
        }
        if (repeatCountBox != null && repeatCountBox.isFocused()) {
            if (enter || keyCode == GLFW.GLFW_KEY_ESCAPE) {
                unfocusRepeatCountInput();
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        boolean ctrl = (modifiers & GLFW.GLFW_MOD_CONTROL) != 0;
        if (ctrl && keyCode == GLFW.GLFW_KEY_0 && !materialView && !embersDetailsOpen) {
            if (treeModel != null) fitTree();
            return true;
        }
        if (detailsPanel != null && detailsPanel.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
        }
        if (enter || confirmWithSpace) {
            onConfirm();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        heldConfirmationKeys.remove(keyCode);
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        if (themeButton != null && themeButton.isWheelOpen()) return true;
        if (workspaceSearch != null && workspaceSearch.isFocused()) return workspaceSearch.charTyped(character, modifiers);
        if (detailsPanel != null && detailsPanel.charTyped(character, modifiers)) return true;
        return super.charTyped(character, modifiers);
    }

    private static int repeatCountLimit() {
        int limit = ClientSyncedConfig.isSynced()
                ? ClientSyncedConfig.REPEAT_COUNT_MAX
                : RSIntegrationConfig.REPEAT_COUNT_MAX.get();
        return Math.max(1, Math.min(limit, RSIntegrationConfig.REPEAT_COUNT_ABSOLUTE_MAX));
    }

    private static int clampRepeatCount(long requested) {
        return (int) Math.max(1L, Math.min(requested, repeatCountLimit()));
    }

    // ── Status helpers ────────────────────────────────────────────

    /** Accent color driven by material availability, not mod type. */

    /** Single-row collapsed card: mod dot + item icon + step number + batch count. */
    // ── Deferred tooltip render ─────────────────────────────────

    /** Renders the hovered-item tooltip AFTER all scissors are disabled.
     *  Builds the component list via {@code getTooltipLines()} so Forge's
     *  {@code RenderTooltipEvent} fires and Legendary Tooltips can intercept. */
    private void renderDeferredTooltip(GuiGraphics gfx, Font font) {
        if (!hoveredStepWarnings.isEmpty()) {
            gfx.renderComponentTooltip(font, hoveredStepWarnings, hoveredTooltipX, hoveredTooltipY);
            hoveredStepWarnings = List.of();
            return;
        }
        if (hoveredRecipePreviewId != null) {
            ResourceLocation rid = hoveredRecipePreviewId;
            PlanTreeNode previewNode = hoveredRecipePreviewNode;
            hoveredRecipePreviewId = null;
            hoveredRecipePreviewNode = null;
            if (recipePreview.renderRecipeTooltip(gfx, font, rid,
                    hoveredTooltipX, hoveredTooltipY, width, height, mouseX, mouseY)) {
                return;
            }
            if (previewNode != null && !previewNode.displayStack.isEmpty()) {
                hoveredItemForTooltip = previewNode.lockedMaterial != null
                        ? previewNode.lockedMaterial : previewNode.displayStack;
                hoveredTooltipAvail = previewNode.available;
                hoveredTooltipNeeded = previewNode.needed > 0 ? previewNode.needed : previewNode.amount;
                hoveredTooltipReference = previewNode.referenceOnly;
            }
        }
        if (hoveredItemForTooltip.isEmpty()) return;

        List<Component> lines = new ArrayList<>(
                hoveredItemForTooltip.getTooltipLines(
                        minecraft.player,
                        minecraft.options.advancedItemTooltips
                                ? TooltipFlag.Default.ADVANCED
                                : TooltipFlag.Default.NORMAL));

        // Append availability / target info
        String unit = InkFluidSupport.isToken(hoveredItemForTooltip) ? " mB" : "";
        PlanResponse.Availability availability = plan.availability(hoveredItemForTooltip);
        if (hoveredTooltipIsRoot) {
            lines.add(Component.translatable("rsi.plan.tooltip.target_summary",
                    PlanRenderEngine.formatCompact(hoveredTooltipNeeded) + unit,
                    PlanRenderEngine.formatCompact(hoveredTooltipAvail) + unit)
                    .withStyle(ChatFormatting.AQUA));
            lines.add(PlanTooltips.hint("rsi.plan.tooltip.target_click"));
            hoveredTooltipIsRoot = false;
        } else if (availability != null && availability.missingCount() > 0) {
            lines.add(Component.translatable("rsi.plan.workspace.tt_missing",
                    PlanRenderEngine.formatCompact(availability.missingCount()) + unit,
                    PlanRenderEngine.formatCompact(hoveredTooltipAvail) + unit)
                    .withStyle(ChatFormatting.RED));
        } else {
            int statusColor = hoveredTooltipAvail >= hoveredTooltipNeeded
                    ? Color.READY.value()
                    : (hoveredTooltipAvail > 0 ? Color.WARNING.value() : Color.ERROR.value());
            lines.add(Component.translatable("rsi.plan.tooltip.stock_vs_need",
                    PlanRenderEngine.formatCompact(hoveredTooltipAvail) + unit,
                    PlanRenderEngine.formatCompact(hoveredTooltipNeeded) + unit)
                    .withStyle(style -> style.withColor(statusColor)));
        }

        // 引用节点：这里不是另一批生产，只是同一批产出在另一个消耗分支上的引用。
        if (hoveredTooltipReference) {
            lines.add(Component.translatable("rsi.plan.tooltip.reference_only")
                    .withStyle(ChatFormatting.GRAY));
            hoveredTooltipReference = false;
        }

        if (availability != null && !availability.isEnough() && availability.missingCount() == 0) {
            lines.add(Component.translatable("rsi.plan.workspace.unconfirmed_source")
                    .withStyle(ChatFormatting.GOLD));
        }
        if (availability != null) {
            planExtensions.notes(hoveredItemForTooltip).forEach(note -> {
                if (!note.note().isBlank()) lines.add(Component.literal(note.note()));
                note.tooltipLines().forEach(line -> lines.add(Component.literal(line)));
            });
        }

        // This single call triggers Forge's RenderTooltipEvent — Legendary
        // Tooltips intercepts it to draw its polished gradient-bordered cards
        // with automatic screen-boundary avoidance.
        gfx.renderComponentTooltip(font, lines, hoveredTooltipX, hoveredTooltipY);

        hoveredItemForTooltip = ItemStack.EMPTY;
    }

    @Override
    public boolean isPauseScreen() { return false; }
}

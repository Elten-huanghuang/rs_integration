package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.CloseToGame;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;

import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.client.gui.style.CraftingGlassBackground;
import com.huanghuang.rsintegration.client.gui.style.CraftingThemeDecoration;
import com.huanghuang.rsintegration.client.input.GuiNavStack;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.client.recipe.screen.JeiCraftingPlanContext;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundRenderer;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection.Source;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryUpdatePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.PreviewInventoryModel;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.crafting.plan.client.PlanPopovers.Kind;
import com.huanghuang.rsintegration.crafting.plan.client.PlanResponseRequestState.Confirmation;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningRequestIds;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.service.PrepareIntermediateMaterialsPacket;
import com.huanghuang.rsintegration.crafting.tree.JeiSubtreeBuilder;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeRenderer;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.crafting.tree.SelectedPath;
import com.huanghuang.rsintegration.crafting.ui.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.ui.CraftClientChat;
import com.huanghuang.rsintegration.crafting.ui.CraftWorkspaceNavigation;
import com.huanghuang.rsintegration.crafting.ui.CraftingPlanPreferences;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiButton;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressOverlay;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressTracker;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionRequestPacket;
import com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelJeiBridge;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.recipe.viewer.LongTravailCrownRecipes;
import com.huanghuang.rsintegration.storage.StorageNetworkDescriptor;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.ModList;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.*;

@OnlyIn(Dist.CLIENT)
public final class CraftingPlanScreen extends Screen {
    public interface RequestHandler {
        void request(boolean preview, long requestId, Map<String, String> forced,
                     Map<String, ItemStack> locks, PlanningPreferences preferences);
    }

    private record PendingCandidateSwitch(IngredientKey key, SelectedPath.BranchSnapshot previous,
                                          CraftingPlanPreferences.Snapshot preferences) {}

    static { registerNavigation(); }

    public static void registerNavigation() {
        CraftWorkspaceNavigation.registerCraftingPlan((plan, reqId, ret) -> new CraftingPlanScreen(plan, reqId, null, ret));
    }

    @Nullable public static CraftingPlanScreen current() {
        Screen s = Minecraft.getInstance().screen;
        if (s instanceof CraftingPlanScreen p) return p;
        return s instanceof PlanScreenHost h && h.rsi$planPage() instanceof CraftingPlanScreen p ? p : null;
    }

    private PlanOrderBar orderBar;
    @Nullable private Rect machineAnchor;
    private String treeQuery = "", materialQuery = "";
    private int stepCount;
    private final PlanExtensionViewState planExtensions = new PlanExtensionViewState();
    private final PlanInventoryWatch inventoryWatch = new PlanInventoryWatch(PlanningRequestIds::next, p -> NetworkHandler.CHANNEL.sendToServer(p));
    private final Map<IngredientKey, List<PlanTreeNode>> inventoryNodes = new HashMap<>();
    private final PlanResponseRequestState responseRequests;
    private final PlanPreviewRefresh previewRefresh;
    private final SelectedPath selectedPath = new SelectedPath();
    private final PlanEditHistory edits = new PlanEditHistory();
    private final PlanTreeLayout treeLayout = new PlanTreeLayout();
    private final RecipePreviewRenderer recipePreview = new RecipePreviewRenderer();
    private final PlanTreeRenderer treeRenderer;
    private final PlanTreeMouseGesture<PlanTreeNode> treeMouseGesture = new PlanTreeMouseGesture<>();
    private final PlanTreeMiniMap miniMap = new PlanTreeMiniMap();
    private final Set<Integer> heldConfirmationKeys = new HashSet<>();
    private final Map<String, ItemStack> materialLocks = new LinkedHashMap<>(), preferredMaterials = new LinkedHashMap<>();
    private final Map<IngredientKey, PlanStep> candidateStepHistory = new LinkedHashMap<>();
    private final UiScroll embersScroll = new UiScroll();
    private final RequestHandler externalRequest;
    private final Runnable returnToParent;

    private final PlanPopovers popovers = new PlanPopovers(new PlanPopovers.Actions(
            this::applyRepeatCountOffset, this::toggleMaterialSource, this::cycleStorageNetworkFromStrip,
            this::onOpenMachine, this::setMachine));

    private PlanResponse plan, executionPreview;
    private PlanTreeModel treeModel;
    private int currentRepeat = 1, selectedMachineIndex = -1, mouseX, mouseY;
    private MachineSelectionMode machineSelectionMode = MachineSelectionMode.AUTO;
    private final Path preferencesPath = ClientPlanningPreferences.preferencesPath();
    private final boolean storageAvailable = hasStorageBackend();
    private OutputDestination preferredOutputDestination;
    private MaterialSourceSelection materialSources;
    @Nullable private StorageReference storageReference;
    private List<StorageNetworkDescriptor> storageNetworks = List.of();
    private List<String> extensionSummaries = List.of();
    private boolean publishPlanExtensions = true, updatingRepeatCountBox, treeCameraInit, onlyMissingTree, partialPreparation;
    private boolean materialView = PlanUiConfig.lastViewMaterials(), embersDetailsOpen, embersInferMode, showEmbersModeToggle;
    private long previewStartedAt, toastExpiresAt;
    @Nullable private Component previewFeedback, toastMessage;
    private Color toastColor = Color.ACCENT;

    private double treeZoom = 1.0, treePanX, treePanY;
    private int treeViewLeft, treeViewTop, treeViewRight, treeViewBottom, treeContentTop;
    private int embersPedestalY, embersPedestalH, embersCardsH, embersModeY;
    private UiRect embersCalcBtn = UiRect.EMPTY, embersInferBtn = UiRect.EMPTY;

    @Nullable private EditBox repeatCountBox, workspaceSearch;
    @Nullable private PlanUiButton confirmButton, cancelButton;
    private RecipeCandidatePanel recipeCandidatePanel;
    private PlanDetailsPanel detailsPanel;
    private PlanWorkspaceLayout workspace;
    private PlanWorkspaceChrome chrome;
    private CraftingThemeButton themeButton;
    private PlanMaterialTable materialTable;
    private PlanTreeSearchPanel treeSearch;
    private Rect workspaceSearchBounds;
    @Nullable private PendingCandidateSwitch pendingCandidateSwitch;
    @Nullable private PendingMaterialChoice pendingMaterialChoice;

    private ItemStack hoveredItemForTooltip = ItemStack.EMPTY;
    private List<Component> hoveredStepWarnings = List.of();
    @Nullable private ResourceLocation hoveredRecipePreviewId;
    @Nullable private PlanTreeNode hoveredRecipePreviewNode;
    private int hoveredTooltipX, hoveredTooltipY;
    private long hoveredTooltipAvail, hoveredTooltipNeeded;
    private boolean hoveredTooltipReference, hoveredTooltipIsRoot;

    public CraftingPlanScreen(PlanResponse plan, long requestId, RequestHandler externalRequest, Runnable returnToParent) {
        super(plan.isQuestSubmission()
                ? Component.translatable("rsi.ftb_quest.plan_title", plan.targetName())
                : Component.translatable("rsi.plan.title", plan.targetResult().getHoverName().getString()));
        this.plan = this.executionPreview = plan;
        this.embersInferMode = plan.embersInferenceSelected();
        this.externalRequest = externalRequest;
        this.returnToParent = returnToParent;
        this.responseRequests = new PlanResponseRequestState(requestId, plan.recipeId());
        this.currentRepeat = clampRepeatCount(plan.repeatCount());
        this.previewRefresh = new PlanPreviewRefresh(responseRequests, currentRepeat);
        var stored = CraftingPlanPreferences.load(preferencesPath);
        this.preferredOutputDestination = stored.outputDestination();
        this.materialSources = stored.materialSources();
        this.preferredMaterials.putAll(stored.ingredientChoices());
        this.storageReference = plan.storageReference();
        this.storageNetworks = plan.storageNetworks();
        this.treeRenderer = new PlanTreeRenderer(Minecraft.getInstance().font);
        this.treeRenderer.setIconRenderer(recipePreview::drawCategoryIcon);
        this.treeRenderer.setWorkstationNameResolver(this::resolveTreeWorkstationName);
        rebuildTreeModel(true);
        JeiCraftingPlanContext.INSTANCE.activate(plan);
    }

    protected CraftingPlanScreen(PlanResponse plan, long requestId) { this(plan, requestId, null, null); }

    public String getRecipeId() { return plan.recipeId(); }
    public long activeRequestId() { return responseRequests.activeRequestId(); }

    private boolean usesLiveInventory() {
        return !VirtualPlanTargetHooks.isRegistered(ResourceLocation.tryParse(plan.recipeId()));
    }

    public void updateInventory(PlanInventoryUpdatePacket packet) {
        var state = inventoryWatch.accept(packet);
        if (state == null) return;
        if (state.status() == PreviewInventoryModel.Status.QUOTE_CHANGED && externalRequest == null && !responseRequests.waitingForPreview()) {
            ResourceLocation recipeId = ResourceLocation.tryParse(plan.recipeId());
            if (!VirtualPlanTargetHooks.isRegistered(recipeId)) {
                inventoryWatch.close(); refreshPlan(); return;
            }
        }
        this.plan = state.view();
        if (!state.changed().isEmpty()) miniMap.invalidateStatus();
        for (IngredientKey k : state.changed()) {
            PlanResponse.Availability v = plan.materials().get(k);
            if (v == null) continue;
            for (PlanTreeNode n : inventoryNodes.getOrDefault(k, List.of())) {
                n.available = v.available(); n.needed = v.needed(); n.missingCount = v.missingCount();
            }
        }
        if (!state.changed().isEmpty()) refreshShortages();
        JeiCraftingPlanContext.INSTANCE.updateMaterials(plan, state.changed());
        if (detailsPanel != null) detailsPanel.updateInventory(plan, state.changed());
        if (materialTable != null) {
            materialTable.updateInventory(plan, treeModel == null ? null : treeModel.root, state.changed());
        }
        if (externalRequest == null && !publishPlanExtensions && !responseRequests.waitingForPreview() && !state.changed().isEmpty()) {
            planExtensions.update(plan, materialSources, true, minecraft);
        }
        updateConfirmButton();
    }

    @Override public void onClose() {
        preserveLatestPreview(); inventoryWatch.close();
        if (responseRequests.pending()) PlanBackgroundClient.detach(responseRequests.activeRequestId());
        closeScreen();
    }

    private void cancelPlan() {
        responseRequests.cancel(PlanBackgroundClient::cancelPlan);
        previewRefresh.clear(); inventoryWatch.close(); JeiCraftingPlanContext.INSTANCE.clear(); closeScreen();
    }

    private void closeScreen() { if (returnToParent != null) returnToParent.run(); else super.onClose(); }

    @Override public void removed() {
        preserveLatestPreview();
        if (responseRequests.pending()) PlanBackgroundClient.detach(responseRequests.activeRequestId());
        inventoryWatch.close(); planExtensions.newPlan(); publishPlanExtensions = true; treeMouseGesture.cancel();
        super.removed();
    }

    private void preserveLatestPreview() {
        if (responseRequests.cancelled() || minecraft == null || minecraft.player == null) return;
        commitRepeatCountInput();
        if (responseRequests.refreshScheduled()) refreshPlan();
    }

    public boolean acceptResponse(long requestId, PlanResponse newPlan) {
        if (!responseRequests.accept(requestId, newPlan.recipeId())) {
            RsiCore.LOGGER.debug("[RSI-PlanPkt] Dropping unrelated response: request={} recipe={} expectedRequest={} expectedRecipe={}",
                    requestId, newPlan.recipeId(), responseRequests.activeRequestId(), responseRequests.expectedRecipeId());
            return false;
        }
        if (responseRequests.refreshScheduled()) return true;
        if (newPlan.recipeId() == null || newPlan.recipeId().isEmpty()) {
            List<Component> w = displayWarnings(newPlan);
            if (!w.isEmpty()) CraftClientChat.sendError(w.get(0));
            rollbackPendingCandidateSwitch(); reopenPendingCandidates(w); updateConfirmButton(); return true;
        }
        if (externalRequest == null && PlanPreviewDecision.keepCurrentPlan(plan, newPlan, pendingCandidateSwitch != null || pendingMaterialChoice != null)) {
            responseRequests.requireRetry();
            List<Component> w = displayWarnings(newPlan);
            CraftClientChat.sendError(w.isEmpty() ? Component.translatable("rsi.plan.status_fail") : w.get(0));
            rollbackPendingCandidateSwitch(); reopenPendingCandidates(w); updateConfirmButton(); return true;
        }
        responseRequests.displayed();
        updatePlan(newPlan);
        if (newPlan.canConfirmExecution()) previewFeedback = workspaceText("recalculated");
        return true;
    }

    public void updatePlan(PlanResponse newPlan) {
        inventoryWatch.close(); planExtensions.newPlan(); publishPlanExtensions = true;
        MachineCandidateView prev = selectedMachineCandidate();
        this.embersInferMode = newPlan.embersInferenceSelected();
        this.plan = this.executionPreview = newPlan;
        this.currentRepeat = clampRepeatCount(newPlan.repeatCount());
        previewRefresh.rememberCount(currentRepeat);
        JeiCraftingPlanContext.INSTANCE.activate(newPlan);
        this.storageReference = newPlan.storageReference();
        this.storageNetworks = newPlan.storageNetworks();
        if (prev != null) {
            selectedMachineIndex = findMachineCandidate(prev.dimension(), prev.x(), prev.y(), prev.z());
            if (selectedMachineIndex < 0) machineSelectionMode = MachineSelectionMode.AUTO;
        }
        commitPendingCandidateSwitch();
        edits.accepted();
        pendingCandidateSwitch = null; pendingMaterialChoice = null;
        loadStoredMaterialChoices(); rebuildTreeModel(false);
        this.clearWidgets(); this.init();
    }

    private int findMachineCandidate(String dim, int x, int y, int z) {
        var cands = plan.machineCandidates();
        for (int i = 0; i < cands.size(); i++) {
            var c = cands.get(i);
            if (c.dimension().equals(dim) && c.x() == x && c.y() == y && c.z() == z) return i;
        }
        return -1;
    }

    @Nullable private MachineCandidateView selectedMachineCandidate() {
        var cands = plan == null ? List.<MachineCandidateView>of() : plan.machineCandidates();
        return selectedMachineIndex >= 0 && selectedMachineIndex < cands.size() ? cands.get(selectedMachineIndex) : null;
    }

    private void rebuildTreeModel(boolean firstBuild) {
        Set<PlanTreeModel.CollapseKey> collapsed = new LinkedHashSet<>();
        if (treeModel != null) PlanTreeModel.collectCollapsedNodes(treeModel.root, collapsed);
        treeModel = PlanTreeModel.from(plan);
        stepCount = countCraftSteps(treeModel.root);
        if (autoFit) treeCameraInit = false;
        inventoryNodes.clear();
        Deque<PlanTreeNode> q = new ArrayDeque<>(); q.add(treeModel.root);
        while (!q.isEmpty()) {
            PlanTreeNode n = q.removeFirst();
            inventoryNodes.computeIfAbsent(n.key, k -> new ArrayList<>()).add(n);
            if (n.step != null && !n.referenceOnly) candidateStepHistory.put(n.key, n.step);
            q.addAll(n.children);
        }
        PlanTreeModel.applyCollapsedNodes(treeModel.root, collapsed);
        lastFocus = null;
        lastPath = Set.of();
        refreshShortages();
        JeiSubtreeBuilder.enrichCarousels(treeModel.root, materialDisplayLocks());
        recipePreview.clear();
        selectedPath.bindTree(treeModel);
        if (firstBuild) selectedPath.initDefaults();
        treeLayout.markDirty();
        if (RSIntegrationConfig.DIAGNOSTIC_VERBOSE_LOGGING.get()) {
            StringBuilder sb = new StringBuilder("[PlanTree] recipe=").append(plan.recipeId())
                    .append(" previewRequest=").append(responseRequests.activeRequestId())
                    .append(" rebuild firstBuild=").append(firstBuild).append(" pendingBranches=").append(selectedPath.pendingBranches());
            dumpTree(treeModel.root, sb);
            RsiCore.debug(sb.toString());
        }
    }

    private static void dumpTree(PlanTreeNode n, StringBuilder sb) {
        sb.append('\n').append("  ".repeat(n.depth)).append("- ").append(n.displayStack.getHoverName().getString())
                .append(" x").append(n.amount).append(n.step == null ? " [leaf]" : "").append(n.hasAlternatives() ? " [alt]" : "")
                .append(n.cycle ? " [cycle]" : "").append(" (").append(n.available).append('/').append(n.needed).append(')');
        for (PlanTreeNode c : n.children) dumpTree(c, sb);
    }

    @Override protected void init() {
        super.init();
        treeMouseGesture.cancel();
        miniMap.cancel();
        draggingCanvas = false;
        updateScale();
        Rect previous = workspace == null ? null : workspace.frame();
        if (previous != null && (previous.right() + previous.x() != canvasWidth || previous.bottom() + previous.y() != canvasHeight)) resizeTree();
        boolean searching = workspaceSearch != null && workspaceSearch.isFocused();
        boolean typingCount = repeatCountBox != null && repeatCountBox.isFocused();
        Font font = minecraft.font;
        if (recipeCandidatePanel == null) {
            recipeCandidatePanel = new RecipeCandidatePanel(font, recipePreview, this::selectTreeBranch, this::cancelStockOnly,
                    this::forgetRecipePreference, this::recipeExclusionChanged, preferencesPath,
                    this::bookmarkAllMissingMaterials, () -> !MissingMaterialBookmarkList.bookmarkableItems(plan).isEmpty());
        }
        if (detailsPanel == null) {
            detailsPanel = new PlanDetailsPanel(font, recipeCandidatePanel, recipePreview, this::candidateNodeFor,
                    this::selectMaterial, n -> navigateToNode(n, true), (s, c) -> bookmarkMissingMaterial(s),
                    this::bookmarkAllMissingMaterials, responseRequests::calculating, this::refreshPlan, this::openRecipeInJei,
                    new PlanDetailsPanel.MachineControl() {
                        @Override public MachineSelectionMode mode() { return machineSelectionMode; }
                        @Override public int selectedIndex() { return selectedMachineIndex; }
                        @Override public void selectMode(MachineSelectionMode m) {
                            int index = selectedMachineIndex;
                            if (m != MachineSelectionMode.AUTO && index < 0) {
                                var cs = plan.machineCandidates();
                                for (int i = 0; i < cs.size(); i++) if (cs.get(i).state() == MachineCandidateView.State.READY) { index = i; break; }
                            }
                            setMachine(m, index);
                        }
                        @Override public void selectCandidate(int i) {
                            setMachine(machineSelectionMode == MachineSelectionMode.AUTO
                                    ? MachineSelectionMode.PREFERRED : machineSelectionMode, i);
                        }
                        @Override public void openTarget() { onOpenMachine(); }
                    });
            detailsPanel.setOrderControlsSupplier(this::buildOrderControls);
            detailsPanel.setFocusTreeNode(this::focusNodeInTree);
            detailsPanel.setBackAction(this::backToSelection);
            detailsPanel.setBeforeNavigate(this::rememberSelection);
            detailsPanel.setMachineShortcut(() -> togglePopover(Kind.MACHINES));
            popovers.setOpenCandidate(this::openCandidate);
            popovers.setRecheck(this::refreshPlan);
        }
        addWidget(recipeCandidatePanel.searchBox());
        addWidget(detailsPanel.searchBox());

        boolean hasEmb = plan.embersCode() != null && plan.embersAspectNames() != null && plan.embersInputNames() != null && plan.embersCode().length > 0;
        embersCardsH = hasEmb ? font.lineHeight + 18 + 48 * ((plan.embersCode().length + Math.max(1, Math.min(plan.embersCode().length, (canvasWidth - 56) / 68)) - 1) / Math.max(1, Math.min(plan.embersCode().length, (canvasWidth - 56) / 68))) : 0;
        showEmbersModeToggle = plan.embersCanInfer() && embersCalcEnabled();
        embersPedestalH = embersCardsH + (showEmbersModeToggle ? 28 : 0);

        if (!hasEmb) embersDetailsOpen = false;
        createRepeatCountInput(font);
        chrome = new PlanWorkspaceChrome(font);
        orderBar = new PlanOrderBar(font, chrome);
        PlanWorkspaceLayout initL = PlanWorkspaceLayout.create(canvasWidth, canvasHeight, true, PlanUiConfig.panelWidth());
        themeButton = addRenderableWidget(new CraftingThemeButton(initL.header().x() + 5, initL.header().y() + (initL.header().height() - CraftingThemeButton.SIZE) / 2, true));
        themeButton.setWheelViewport(canvasWidth, canvasHeight);
        detailsPanel.setBannerEditor(themeButton::openBanner);

        if (materialTable == null) {
            materialTable = new PlanMaterialTable(font, this::centerOnKey, (s, c) -> bookmarkMissingMaterial(s), this::bookmarkAllMissingMaterials);
            materialTable.setRecipePreview(recipePreview);
            materialTable.setInspectNode(this::inspectNode);
            materialTable.setShortcuts(n -> navigateToNode(n, true), this::inspectRecipe, this::inspectMaterial,
                    () -> togglePopover(Kind.MACHINES), () -> switchView(false, true));
            materialTable.setBookmarkMatches(this::bookmarkMaterials);
        }
        materialTable.update(plan, treeModel.root);
        detailsPanel.setMaterialModel(materialTable.model());
        detailsPanel.update(plan, executionPreview, treeModel.root, displayWarnings(plan));

        String oldSearch = workspaceSearch == null ? "" : workspaceSearch.getValue();
        workspaceSearch = new PlanFlatEditBox(font, 0, 0, 100, 14, workspaceText("search"));
        workspaceSearch.setBordered(false); workspaceSearch.setHint(workspaceText("search")); workspaceSearch.setMaxLength(100);
        treeSearch = new PlanTreeSearchPanel(font, n -> navigateToNode(n, true), this::resolveTreeWorkstationName);
        treeSearch.update(treeModel.root);
        workspaceSearch.setResponder(v -> {
            if (materialView) materialTable.search(v); else treeSearch.search(v);
            if (materialView || embersDetailsOpen || !workspaceSearch.isFocused()) treeSearch.close();
        });
        workspaceSearch.setValue(oldSearch);
        addWidget(workspaceSearch);

        confirmButton = addRenderableWidget(new PlanUiButton(0, 0, 150, 22, Component.empty(), b -> onConfirm()).primary());
        cancelButton = addRenderableWidget(new PlanUiButton(0, 0, 48, 22, Component.translatable("rsi.plan.cancel"), b -> cancelPlan()));
        cancelButton.setTooltip(PlanTooltips.toWidgetTooltip(PlanTooltips.action("rsi.plan.cancel", "rsi.plan.tooltip.cancel_body")));
        layoutWorkspace();
        updateConfirmButton();
        if (searching && !embersDetailsOpen) {
            setFocused(workspaceSearch);
            workspaceSearch.setFocused(true);
            if (!materialView) treeSearch.show();
        } else if (typingCount && repeatCountBox != null) {
            setFocused(repeatCountBox);
            repeatCountBox.setFocused(true);
            repeatCountBox.setCursorPosition(repeatCountBox.getValue().length());
            repeatCountBox.setHighlightPos(repeatCountBox.getCursorPosition());
        }
    }

    // ── Confirmation & Repeat Input ─────────────────────────────

    private Component executionActionLabel(Confirmation conf, PlanConfirmationAction invAct) {
        if (conf == Confirmation.BLOCKED && plan.outcome().incomplete()) return workspaceText("draft_only");
        if (conf == Confirmation.BLOCKED && externalRequest == null) return workspaceText("resolve_issues");
        if (conf == Confirmation.WAIT) return Component.translatable("rsi.plan.confirm_waiting");
        if (conf == Confirmation.RECALCULATE && responseRequests.refreshRequired()) return Component.translatable("rsi.plan.recalculate");
        if (partialPreparation) return Component.translatable("rsi.plan.prepare.action");
        if (invAct.labelKey != null) {
            Component label = Component.translatable(invAct.labelKey);
            if (font.width(label) <= confirmButton.getWidth() - 6) return label;
            return workspaceText(invAct.replan ? "replan_short" : "check_short");
        }
        if (plan.isQuestSubmission()) return Component.translatable("rsi.ftb_quest.submit");
        if (selectedPath.isDirty()) return Component.translatable("rsi.plan.confirm_branches");
        if (externalRequest == null && conf == Confirmation.EXECUTE && treeModel.root.amount > 0) {
            String output = PlanRenderEngine.formatCompact(treeModel.root.amount);
            Component full = workspaceText("craft_product", plan.targetResult().getHoverName().getString(), output);
            if (font.width(full) <= confirmButton.getWidth() - 6) return full;
            return workspaceText("craft_count", output);
        }
        return Component.translatable("rsi.plan.confirm");
    }

    private PlanConfirmationAction inventoryConfirmationAction() { return PlanConfirmationAction.forPlan(executionPreview, inventoryWatch.status()); }

    private void updateConfirmButton() {
        if (confirmButton == null) return;
        PlanConfirmationAction inv = inventoryConfirmationAction();
        Confirmation conf = confirmation(inv);
        confirmButton.setMessage(executionActionLabel(conf, inv));
        boolean troubleshoot = conf == Confirmation.BLOCKED && !plan.outcome().incomplete() && externalRequest == null;
        confirmButton.active = troubleshoot || conf == Confirmation.EXECUTE || conf == Confirmation.RECALCULATE;
        confirmButton.tone(switch (conf) {
            case EXECUTE -> PlanUiButton.Tone.READY;
            case RECALCULATE -> PlanUiButton.Tone.AMBER;
            case BLOCKED -> troubleshoot ? PlanUiButton.Tone.AMBER : PlanUiButton.Tone.BLOCKED;
            case WAIT -> PlanUiButton.Tone.BLOCKED;
        });
        confirmButton.setTooltip(externalRequest == null ? buildConfirmButtonTooltip(conf) : null);
    }

    private Tooltip buildConfirmButtonTooltip(Confirmation c) {
        ChatFormatting col = c == Confirmation.BLOCKED ? (plan.outcome().incomplete() ? ChatFormatting.GOLD : ChatFormatting.RED)
                : (c == Confirmation.WAIT || c == Confirmation.RECALCULATE) ? ChatFormatting.GOLD
                : (partialPreparation || selectedPath.isDirty()) ? ChatFormatting.AQUA : ChatFormatting.GREEN;
        String body = c == Confirmation.BLOCKED ? (plan.outcome().incomplete() ? "rsi.plan.confirm.tip.draft" : "rsi.plan.confirm.tip.blocked")
                : c == Confirmation.WAIT ? "rsi.plan.confirm.tip.waiting"
                : c == Confirmation.RECALCULATE ? "rsi.plan.confirm.tip.recalculate"
                : partialPreparation ? "rsi.plan.confirm.tip.prepare"
                : selectedPath.isDirty() ? "rsi.plan.confirm.tip.custom" : "rsi.plan.confirm.tip.execute";
        Component notice = c == Confirmation.EXECUTE && planUsesBoundMachine() ? PlanTooltips.hint("rsi.plan.machine_clear_notice") : null;
        return PlanTooltips.toWidgetTooltip(PlanTooltips.of(confirmButton.getMessage().copy().withStyle(col), PlanTooltips.body(body), notice));
    }

    private boolean planUsesBoundMachine() {
        return (plan != null && !plan.machineCandidates().isEmpty()) || (treeModel != null && hasBoundMachineStep(treeModel.root));
    }

    private static boolean hasBoundMachineStep(@Nullable PlanTreeNode n) {
        if (n == null) return false;
        if (n.step != null && n.step.modType() != null && !n.step.modType().isVirtual()) return true;
        for (PlanTreeNode c : n.children) if (hasBoundMachineStep(c)) return true;
        return false;
    }

    private Confirmation confirmation(PlanConfirmationAction inv) {
        return responseRequests.confirmation(plan.outcome().incomplete(), !partialPreparation && inv.replan,
                partialPreparation || executionPreview.canConfirmExecution());
    }

    private void createRepeatCountInput(Font font) {
        if (externalRequest != null) return;
        repeatCountBox = new PlanFlatEditBox(font, 0, 0, 40, 14, Component.translatable("rsi.plan.repeat_count"));
        repeatCountBox.setBordered(false); repeatCountBox.setTextColor(Color.MUTED.value()); repeatCountBox.setTextColorUneditable(Color.MUTED.value());
        repeatCountBox.setMaxLength(Integer.toString(repeatCountLimit()).length());
        repeatCountBox.setFilter(v -> v.isEmpty() || v.chars().allMatch(Character::isDigit));
        updatingRepeatCountBox = true; repeatCountBox.setValue(Integer.toString(currentRepeat)); updatingRepeatCountBox = false;
        repeatCountBox.setResponder(this::onRepeatCountEdited);
        addWidget(repeatCountBox);
    }

    private void onRepeatCountEdited(String value) {
        if (updatingRepeatCountBox || value.isEmpty()) return;
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1L) return;
            int norm = clampRepeatCount(parsed);
            boolean same = norm == currentRepeat;
            setRepeatCount(norm, parsed != norm);
            if (same) previewRefresh.postponeInput();
        } catch (NumberFormatException ignored) { setRepeatCount(repeatCountLimit(), true); }
    }

    private void setMachine(MachineSelectionMode mode, int idx) {
        var candidates = plan.machineCandidates();
        edits.machine(machineSelectionMode, selectedMachineCandidate(), mode,
                idx >= 0 && idx < candidates.size() ? candidates.get(idx) : null);
        machineSelectionMode = mode;
        selectedMachineIndex = idx;
    }

    private boolean historyReady(boolean redo) {
        return !responseRequests.calculating() && (redo ? edits.canRedo() : edits.canUndo());
    }

    private void replayEdit(boolean redo) {
        if (!historyReady(redo)) return;
        popovers.close();
        detailsPanel.releaseFocus();
        workspaceSearch.setFocused(false);
        edits.replay(redo, edit -> {
            if (edit instanceof PlanEditHistory.Quantity q) {
                setRepeatCount(clampRepeatCount(q.count()), true);
            } else if (edit instanceof PlanEditHistory.SourceToggle source) {
                toggleMaterialSource(source.source());
            } else if (edit instanceof PlanEditHistory.Destination destination) {
                selectOutputDestination(destination.output());
            } else if (edit == PlanEditHistory.Toggle.PREPARATION) {
                togglePreparationMode();
            } else if (edit == PlanEditHistory.Toggle.EMBERS) {
                embersInferMode = !embersInferMode;
                schedulePlanRefresh();
            } else if (edit instanceof PlanEditHistory.Network network) {
                storageReference = network.availableIn(storageNetworks) ? network.reference() : null;
                inventoryWatch.close();
                schedulePlanRefresh();
            } else if (edit instanceof PlanEditHistory.Machine machine) {
                int index = machine.indexIn(plan.machineCandidates());
                setMachine(index < 0 ? MachineSelectionMode.AUTO : machine.mode(), index);
            } else if (edit instanceof PlanEditHistory.Branch branch) {
                pendingCandidateSwitch = new PendingCandidateSwitch(branch.key(), selectedPath.snapshotBranch(branch.key()),
                        branch.preferences(CraftingPlanPreferences.load(preferencesPath)));
                selectedPath.restoreBranch(branch.key(), branch.selection());
                sendCraftPacket(branch.root(), true, exportForcedSelections(), currentRepeat);
            } else if (edit instanceof PlanEditHistory.Material material) {
                pendingMaterialChoice = material.apply(materialLocks);
                detailsPanel.expectMaterial(material.preferred());
                sendCraftPacket(material.root(), true, exportForcedSelections(), currentRepeat);
            }
        });
        updateConfirmButton();
    }

    private void setRepeatCount(int count, boolean updateInput) {
        int norm = externalRequest == null ? clampRepeatCount(count) : 1;
        boolean changed = norm != currentRepeat;
        if (changed) edits.quantity(currentRepeat, norm, !updateInput);
        currentRepeat = norm;
        if (updateInput && repeatCountBox != null && !Integer.toString(norm).equals(repeatCountBox.getValue())) {
            updatingRepeatCountBox = true; repeatCountBox.setValue(Integer.toString(norm)); updatingRepeatCountBox = false;
        }
        if (changed && previewRefresh.countChanged(norm)) schedulePlanRefresh();
    }

    private void applyRepeatCountOffset(int offset) { setRepeatCount(clampRepeatCount(PlanQuantityControls.applyOffset(currentRepeat, offset)), true); }

    private void commitRepeatCountInput() {
        if (repeatCountBox == null) return;
        long req = currentRepeat;
        try { if (!repeatCountBox.getValue().isEmpty()) req = Long.parseLong(repeatCountBox.getValue()); }
        catch (NumberFormatException ignored) { req = repeatCountLimit(); }
        setRepeatCount(clampRepeatCount(req), true);
    }

    private void focusRepeatCountInput() {
        if (repeatCountBox == null) return;
        setFocused(repeatCountBox); repeatCountBox.setFocused(true);
        repeatCountBox.setCursorPosition(repeatCountBox.getValue().length()); repeatCountBox.setHighlightPos(0);
    }

    private void unfocusRepeatCountInput() { unfocusRepeatCountInput(false); }
    private void unfocusRepeatCountInput(boolean flush) {
        if (repeatCountBox == null || !repeatCountBox.isFocused()) return;
        commitRepeatCountInput(); repeatCountBox.setFocused(false); setFocused(null);
        if (previewRefresh.inputCommitted(flush)) refreshPlan();
    }

    private boolean isRepeatCountInputIncomplete() {
        if (repeatCountBox == null || !repeatCountBox.isFocused()) return false;
        String v = repeatCountBox.getValue();
        if (v.isEmpty()) return true;
        try { return Long.parseLong(v) < 1L; } catch (NumberFormatException ignored) { return false; }
    }

    // ── Execution & Network Dispatch ────────────────────────────

    private OutputDestination outputDestination() {
        if (!storageAvailable) return OutputDestination.PLAYER_INVENTORY;
        // 只准备材料时临时锁定网络，不覆盖玩家在严格模式下的选择。
        return partialPreparation ? OutputDestination.RS_NETWORK : preferredOutputDestination;
    }

    private void selectOutputDestination(OutputDestination dest) {
        if (!storageAvailable || partialPreparation || dest == preferredOutputDestination) return;
        edits.output(preferredOutputDestination, dest);
        preferredOutputDestination = dest;
        if (!CraftingPlanPreferences.saveOutputDestination(preferencesPath, dest)) {
            RsiCore.LOGGER.warn("[RSI-Plan] 无法保存产物去向偏好：{}", preferencesPath);
            showToast(Component.translatable("config.rs_integration.save_failed"), Color.ERROR);
        }
    }

    private void toggleMaterialSource(Source source) {
        edits.source(source);
        materialSources = materialSources.toggle(source);
        inventoryWatch.close();
        if (!CraftingPlanPreferences.saveMaterialSources(preferencesPath, materialSources)) RsiCore.LOGGER.warn("[RSI-Plan] 无法保存原材料来源偏好");
        schedulePlanRefresh();
    }

    private void cycleStorageTarget() {
        if (storageNetworks.isEmpty()) return;
        int cur = -1;
        if (storageReference != null) {
            for (int i = 0; i < storageNetworks.size(); i++) if (storageReference.equals(storageNetworks.get(i).reference())) { cur = i; break; }
        }
        StorageReference next = storageNetworks.get((cur + 1) % storageNetworks.size()).reference();
        edits.storage(storageReference, next);
        storageReference = next;
        RsiCore.debug("[RSI-Plan] selected storage target {}", storageReference);
        previewRefresh.rememberCount(currentRepeat);
        schedulePlanRefresh();
    }

    private void onConfirm() {
        if (plan.outcome().incomplete()) return;
        commitRepeatCountInput();
        Confirmation conf = confirmation(inventoryConfirmationAction());
        if (conf == Confirmation.RECALCULATE) { refreshPlan(); return; }
        if (conf == Confirmation.BLOCKED && externalRequest == null) {
            detailsPanel.showOrderConfigAndExpandTips();
            return;
        }
        if (conf != Confirmation.EXECUTE) return;
        String recipeId = plan.recipeId();
        ResourceLocation tid = ResourceLocation.tryParse(recipeId);
        if (QuestSubmissionTargetIds.isQuestSubmission(tid)) {
            NetworkHandler.CHANNEL.sendToServer(new QuestSubmissionRequestPacket(
                    QuestSubmissionTargetIds.questId(tid), false, currentRepeat, materialSources));
            onClose(); return;
        }
        var vt = VirtualPlanTargetHooks.get(tid);
        if (vt != null && plan.executionDim() != null) {
            ResourceLocation dim = ResourceLocation.tryParse(plan.executionDim());
            if (dim != null) vt.execute().accept(dim, new BlockPos(plan.executionPosX(), plan.executionPosY(), plan.executionPosZ()));
            onClose(); return;
        }
        if (recipeId != null && !recipeId.isEmpty()) sendCraftPacket(tid, false, exportForcedSelections(), clampRepeatCount(currentRepeat));
        onClose();
    }

    private Map<String, String> exportForcedSelections() {
        Map<String, String> forced = new LinkedHashMap<>();
        selectedPath.exportSelections().forEach((k, v) -> {
            ResourceLocation pk = PlanningPreferences.preferenceKey(k.stack(1));
            if (pk != null) forced.put(pk.toString(), v.toString());
        });
        return forced;
    }

    static ItemStack executionTarget(ItemStack clicked, ItemStack target) {
        return clicked != null && !clicked.isEmpty() ? clicked.copy() : target == null ? ItemStack.EMPTY : target.copy();
    }

    private void sendCraftPacket(ResourceLocation rid, boolean preview, Map<String, String> forced, int repeatCount) {
        if (rid == null) return;
        boolean inferMode = rid.toString().equals(plan.recipeId()) && showEmbersModeToggle && embersInferMode;
        long reqId = preview && (QuestSubmissionTargetIds.isQuestSubmission(rid) || VirtualPlanTargetHooks.isRegistered(rid))
                ? 0L : PlanningRequestIds.next();
        if (preview) {
            if (pendingCandidateSwitch != null) {
                var p = pendingCandidateSwitch;
                edits.stageBranch(ResourceLocation.tryParse(plan.recipeId()), rid, p.key(), p.previous(),
                        selectedPath.snapshotBranch(p.key()), CraftingPlanPreferences.load(preferencesPath), p.preferences());
            }
            previewStartedAt = System.currentTimeMillis(); previewFeedback = null;
            long prev = responseRequests.activeRequestId(), sup = previewRefresh.beginPreview(reqId, rid.toString(), repeatCount);
            planExtensions.invalidate();
            if (sup > 0L) PlanningProgressOverlay.cancel(sup);
            PlanBackgroundClient.replaceRevision(prev, reqId);
            updateConfirmButton();
        }
        if (externalRequest != null) { externalRequest.request(preview, reqId, forced, Map.copyOf(materialLocks), requestPreferences()); return; }
        if (preview && QuestSubmissionTargetIds.isQuestSubmission(rid)) {
            PlanningProgressTracker.responseReceived(reqId);
            NetworkHandler.CHANNEL.sendToServer(new QuestSubmissionRequestPacket(
                    QuestSubmissionTargetIds.questId(rid), true, repeatCount, materialSources));
            return;
        }
        ResourceLocation execDim = plan.executionDim() != null && !plan.executionDim().isEmpty() ? ResourceLocation.tryParse(plan.executionDim()) : null;
        BlockPos execPos = execDim != null ? new BlockPos(plan.executionPosX(), plan.executionPosY(), plan.executionPosZ()) : null;
        var vpt = preview ? VirtualPlanTargetHooks.get(rid) : null;
        if (vpt != null) {
            PlanningProgressTracker.responseReceived(reqId);
            if (execDim == null || execPos == null) {
                responseRequests.failPreview(reqId);
                rollbackPendingCandidateSwitch();
                reopenPendingCandidates(List.of());
                updateConfirmButton();
                return;
            }
            vpt.refreshPreview().accept(execDim, execPos); return;
        }
        MachineCandidateView sel = selectedMachineCandidate();
        if (machineSelectionMode != MachineSelectionMode.AUTO) {
            execDim = sel == null ? null : ResourceLocation.tryParse(sel.dimension());
            execPos = sel == null ? null : new BlockPos(sel.x(), sel.y(), sel.z());
        }
        ItemStack target = executionTarget(plan.clickedOutput(), plan.targetResult());
        if (LongTravailCrownRecipes.isRecipeId(rid) && !rid.toString().equals(plan.recipeId()) && minecraft.level != null) {
            Recipe<?> sr = minecraft.level.getRecipeManager().byKey(rid).orElse(null);
            target = LongTravailCrownRecipes.targetForSelectedRecipe(rid, sr == null ? ItemStack.EMPTY : sr.getResultItem(minecraft.level.registryAccess()), target);
        }
        GenericCraftPacket pkt = new GenericCraftPacket(rid, preview, forced, execDim, execPos, repeatCount, inferMode,
                plan.baseItem(), target, reqId, outputDestination())
                .withMachineSelectionMode(machineSelectionMode).withMaterialLocks(materialLocks)
                .withPlanningPreferences(requestPreferences()).withStorageReference(storageReference);
        if (!preview && !partialPreparation && !selectedPath.isDirty()) {
            long pid = responseRequests.activeRequestId();
            pkt.withConfirmedPreview(pid);
            PlanBackgroundClient.expectRequote(reqId, pid);
            if (minecraft.screen instanceof PlanScreenHost h) h.rsi$planSubmitted(pid);
        }
        if (preview) PlanningProgressTracker.start(reqId, rid);
        if (!preview && partialPreparation) {
            RsiCore.LOGGER.info("[RSI-Preparation] sending dedicated request recipe={} repeat={} storage={}",
                    rid, repeatCount, storageReference == null ? "default" : storageReference);
            NetworkHandler.CHANNEL.sendToServer(new PrepareIntermediateMaterialsPacket(pkt));
        } else NetworkHandler.CHANNEL.sendToServer(pkt);
    }

    private PlanningPreferences requestPreferences() {
        var stored = pendingCandidateSwitch == null ? CraftingPlanPreferences.load(preferencesPath) : pendingCandidateSwitch.preferences();
        var prefs = (pendingMaterialChoice == null ? stored : pendingMaterialChoice.preview(stored)).toPlanningPreferences();
        return new PlanningPreferences(prefs.recipeChoices(), prefs.ingredientChoices(), prefs.excludedRecipes(), materialSources);
    }

    private void openRecipeInJei(ResourceLocation id) {
        PlanTreeNode selected = detailsPanel == null ? null : detailsPanel.selectedNode();
        if (selected != null && selected.step != null && id.equals(selected.step.recipeId())
                && PlanRecipeLookup.open(selected, false)) return;
        if (minecraft.level == null) return;
        minecraft.level.getRecipeManager().byKey(id).ifPresent(r -> SidePanelJeiBridge.showJeiForItem(false, r.getResultItem(minecraft.level.registryAccess())));
    }

    private void bookmarkMissingMaterial(ItemStack stack) {
        if (plan.outcome().incomplete()) return;
        var res = RecipeBrowserBridge.addFavorite(stack);
        if (res != RecipeBrowserBridge.FavoriteResult.UNAVAILABLE && materialTable != null) materialTable.rememberBookmark(stack);
        String key = switch (res) { case ADDED -> "rsi.plan.bookmark_added"; case EXISTS -> "rsi.plan.bookmark_exists"; case UNAVAILABLE -> "rsi.plan.bookmark_unavailable"; };
        showToast(Component.translatable(key, stack.getHoverName()), res == RecipeBrowserBridge.FavoriteResult.ADDED ? Color.READY : res == RecipeBrowserBridge.FavoriteResult.UNAVAILABLE ? Color.ERROR : Color.WARNING);
    }

    private void bookmarkAllMissingMaterials() {
        bookmarkMaterials(MissingMaterialBookmarkList.bookmarkableItems(plan));
    }

    private void bookmarkMaterials(List<ItemStack> stacks) {
        if (plan.outcome().incomplete()) return;
        int added = 0, existing = 0, unavail = 0;
        for (ItemStack s : stacks) {
            switch (RecipeBrowserBridge.addFavorite(s)) {
                case ADDED -> added++;
                case EXISTS -> existing++;
                case UNAVAILABLE -> { unavail++; continue; }
            }
            if (materialTable != null) materialTable.rememberBookmark(s);
        }
        showToast(Component.translatable("rsi.plan.bookmark_all.result", added, existing, unavail), added > 0 ? Color.READY : Color.WARNING);
    }

    private void showToast(Component msg, Color col) { toastMessage = msg; toastColor = col; toastExpiresAt = System.currentTimeMillis() + 3000L; }

    private void renderToast(GuiGraphics g) {
        if (toastMessage == null) return;
        if (toastExpiresAt <= System.currentTimeMillis()) { toastMessage = null; return; }
        int maxW = Math.max(120, workspace.frame().width() - 32);
        String vis = chrome.fit(toastMessage.getString(), maxW - 32);
        int w = Math.min(maxW, font.width(vis) + 32), h = 22, x = workspace.frame().x() + (workspace.frame().width() - w) / 2, y = workspace.header().bottom() + 8;
        g.flush(); g.pose().pushPose(); g.pose().translate(0, 0, 1600);
        try {
            PlanUiDraw.dropShadow(g, x, y, w, h, 2);
            PlanUiDraw.card(g, x, y, w, h, Color.PANEL.value(), toastColor.value(), toastColor.value());
            PlanControlIcon icon = toastColor == Color.ERROR ? PlanControlIcon.ALERT
                    : toastColor == Color.WARNING ? PlanControlIcon.INFO : PlanControlIcon.CIRCLE_CHECK;
            icon.paint(g, x + 13, y + h / 2, 10, toastColor.value());
            g.drawString(font, vis, x + 23, PlanUiDraw.textCenterY(font, y, h), Color.TEXT.value(), false);
        } finally { g.flush(); g.pose().popPose(); }
    }

    private void onOpenMachine() {
        openCandidate(machineSelectionMode == MachineSelectionMode.AUTO ? null : selectedMachineCandidate());
    }

    private void openCandidate(@Nullable MachineCandidateView sel) {
        if (responseRequests.calculating()) return;
        String dimStr = sel == null ? plan.executionDim() : sel.dimension();
        ResourceLocation dim = dimStr == null ? null : ResourceLocation.tryParse(dimStr);
        if (dim == null) return;
        BlockPos pos = sel == null ? new BlockPos(plan.executionPosX(), plan.executionPosY(), plan.executionPosZ()) : new BlockPos(sel.x(), sel.y(), sel.z());
        GuiNavStack.pushCurrent();
        NetworkHandler.CHANNEL.sendToServer(new OpenBoundMachineGuiPacket(dim, pos, plan.recipeId(), ResourceLocation.tryParse(plan.recipeId()), plan.baseItem()));
    }

    private void schedulePlanRefresh() {
        long sup = previewRefresh.schedule(repeatCountBox != null && repeatCountBox.isFocused());
        if (sup > 0L) PlanningProgressOverlay.cancel(sup);
        planExtensions.invalidate(); updateConfirmButton();
    }

    private void refreshPlan() {
        if (responseRequests.pending() && !responseRequests.refreshScheduled()) return;
        String rid = pendingCandidateSwitch == null ? plan.recipeId() : responseRequests.expectedRecipeId();
        sendCraftPacket(ResourceLocation.tryParse(rid), true, exportForcedSelections(), currentRepeat);
    }

    @Override public void tick() {
        super.tick();
        inventoryWatch.tick(plan, responseRequests.activeRequestId(),
                usesLiveInventory() && externalRequest == null && !responseRequests.waitingForPreview());
        if (repeatCountBox != null) repeatCountBox.tick();
        if (workspaceSearch != null) workspaceSearch.tick();
        if (detailsPanel != null) detailsPanel.tick();
        if (previewRefresh.tick(repeatCountBox != null && repeatCountBox.isFocused(), isRepeatCountInputIncomplete())) refreshPlan();
        long reqId = responseRequests.activeRequestId();
        PlanningProgressSnapshot prog = PlanningProgressTracker.get(reqId);
        boolean ended = prog == null ? !PlanningProgressTracker.acceptsResponse(reqId)
                : prog.terminal() && prog.state() != PlanningProgressSnapshot.State.SUCCEEDED;
        if (!responseRequests.refreshScheduled() && ended && responseRequests.failPreview(reqId)) {
            rollbackPendingCandidateSwitch();
            reopenPendingCandidates(prog == null ? List.of() : List.of(prog.detail()));
            updateConfirmButton();
        }
    }

    // ── Render Pipeline ─────────────────────────────────────────

    private void clearHover() {
        hoveredItemForTooltip = ItemStack.EMPTY; hoveredStepWarnings = List.of();
        hoveredRecipePreviewId = null; hoveredRecipePreviewNode = null; hoveredTooltipIsRoot = false;
    }

    private void setTip(List<Component> lines) { hoveredStepWarnings = lines; hoveredTooltipX = mouseX; hoveredTooltipY = mouseY; }

    @Nullable private PlanGraphics graphics;
    private int canvasWidth, canvasHeight;
    private float uiScale = 1;

    private void updateScale() {
        graphics = null;
        uiScale = PlanGraphics.screenScale(width, height);
        canvasWidth = Math.round(width / uiScale);
        canvasHeight = Math.round(height / uiScale);
    }

    @Override public void render(GuiGraphics g, int mx, int my, float pt) {
        float scale = PlanGraphics.screenScale(width, height);
        if (uiScale != scale) {
            updateScale();
            resizeTree();
            themeButton.setWheelViewport(canvasWidth, canvasHeight);
        }
        PlanUiConfig.withPreviewColors(() -> {
            if (g.bufferSource() == null) {
                graphics = null;
                renderPlan(g, mx, my, pt);
                return;
            }
            if (graphics == null || !graphics.matches(g, uiScale, canvasWidth, canvasHeight)) {
                graphics = new PlanGraphics(g, uiScale, canvasWidth, canvasHeight);
            }
            int x = graphics.hover(mx, true), y = graphics.hover(my, false);
            graphics.draw(g, scaled -> renderPlan(scaled, x, y, pt));
        });
    }

    private void renderPlan(GuiGraphics g, int mx, int my, float pt) {
        if (publishPlanExtensions && !responseRequests.waitingForPreview()) {
            publishPlanExtensions = false;
            if (externalRequest == null) planExtensions.update(plan, materialSources, false, minecraft);
        }
        extensionSummaries = planExtensions.summaries();
        if (CraftingUiTheme.current().usesFrostBlur()) CraftingGlassBackground.renderBlur(g, pt);
        int wheelMx = mx, wheelMy = my;
        boolean wheelOpen = themeButton != null && themeButton.isWheelOpen();
        if (wheelOpen) mx = my = -10000;
        this.mouseX = popovers.isOpen() ? -10000 : mx; this.mouseY = popovers.isOpen() ? -10000 : my;
        clearHover();

        layoutWorkspace();
        chrome.begin(g, workspace);
        var order = buildOrderControls();
        renderWorkspaceHeader(g, order);
        renderToolbar(g, pt);
        renderExtensionSummary(g);

        int bgMx = popovers.isOpen() ? Integer.MIN_VALUE : mx, bgMy = popovers.isOpen() ? Integer.MIN_VALUE : my;
        if (embersDetailsOpen) renderEmbersSheet(g);
        else if (materialView) {
            materialTable.setSelectedNode(detailsPanel.selectedNode());
            materialTable.render(g, workspace.content(), workspaceSearch, bgMx, bgMy, pt, planExtensions);
        } else {
            Rect t = workspace.tree();
            renderTreeArea(g, t.x(), t.y(), t.width(), t.bottom(), bgMx, bgMy, pt);
        }

        detailsPanel.setOnlyMissing(!embersDetailsOpen && (materialView ? materialTable.isOnlyMissing() : onlyMissingTree));
        detailsPanel.render(g, bgMx, bgMy);
        List<Component> orderTip = orderBar.render(g, workspace, order, materialSources, this::toggleMaterialSource, repeatCountLimit(), bgMx, bgMy, pt);
        if (!orderTip.isEmpty()) setTip(orderTip);
        super.render(g, bgMx, bgMy, pt);

        if (popovers.isOpen()) {
            clearHover();
            popovers.render(g, popoverView(), chrome, font, mx, my, popovers.isOpen(Kind.SOURCES) ? currentDestinationLabel() : "");
        }
        if (!wheelOpen && !popovers.isOpen() && !materialView && !embersDetailsOpen
                && workspaceSearch != null && workspaceSearch.isFocused()) {
            treeSearch.render(g, workspaceSearchBounds, workspace.tree(), mx, my);
            if (treeSearch.contains(mx, my)) clearHover();
        } else if (treeSearch != null) treeSearch.close();

        // A tooltip anchored just outside the search results may extend across their item slots.
        boolean aboveSearch = treeSearch != null && treeSearch.isOpen();
        if (aboveSearch) {
            g.pose().pushPose();
            g.pose().translate(0, 0, PlanTreeSearchPanel.DEPTH);
        }
        try {
            if (!popovers.isOpen()) {
                if (materialView && !embersDetailsOpen) materialTable.renderTooltip(g, mx, my);
                detailsPanel.renderTooltip(g, mx, my);
            }
            renderDeferredTooltip(g, font);
        } finally {
            if (aboveSearch) g.pose().popPose();
        }
        renderToast(g);
        if (themeButton != null) themeButton.renderWheel(g, font, canvasWidth, canvasHeight, wheelMx, wheelMy);
    }

    private void layoutWorkspace() {
        workspace = PlanWorkspaceLayout.arrange(canvasWidth, canvasHeight, PlanUiConfig.panelWidth(),
                extensionSummaryRows() * (font.lineHeight + 2), maximized, externalRequest != null, graphics != null || uiScale != 1);
        if (detailsPanel != null) detailsPanel.layout(workspace.inspectorBody(), workspace.compact());
        if (themeButton != null) {
            Rect hdr = workspace.header();
            int gap = workspace.compact() ? 3 : 5, ph = workspace.compact() ? 18 : 21;
            themeButton.setPosition(hdr.right() - 3 * gap - 2 * ph - CraftingThemeButton.SIZE,
                    hdr.y() + (hdr.height() - CraftingThemeButton.SIZE) / 2);
        }
        if (confirmButton != null) {
            boolean resized = confirmButton.getWidth() != workspace.confirm().width();
            setBounds(confirmButton, workspace.confirm());
            setBounds(cancelButton, workspace.cancel());
            if (resized) updateConfirmButton();
        }
    }

    private static void setBounds(PlanUiButton btn, Rect r) { btn.setPosition(r.x(), r.y()); btn.setWidth(r.width()); btn.setHeight(r.height()); }
    private int extensionSummaryRows() { return Math.min(canvasHeight < 280 ? 1 : 2, extensionSummaries.size()); }

    private void renderExtensionSummary(GuiGraphics g) {
        Rect ext = workspace.extensionBar();
        if (ext.height() <= 0 || extensionSummaries.isEmpty()) return;
        PlanUiDraw.card(g, ext.x(), ext.y(), ext.width(), ext.height(),
                PlanUiDraw.blend(Color.SURFACE.value(), Color.REFERENCE.value(), 0.14f), PlanUiDraw.withAlpha(Color.REFERENCE.value(), 0x80), Color.REFERENCE.value());
        for (int i = 0; i < extensionSummaryRows(); i++) chrome.label(g, extensionSummaries.get(i), ext.x() + 7, ext.y() + 2 + i * (font.lineHeight + 2), ext.width() - 14, Color.TEXT);
        if (ext.contains(mouseX, mouseY)) setTip(extensionSummaries.stream().<Component>map(Component::literal).toList());
    }

    private void renderWorkspaceHeader(GuiGraphics g, PlanDetailsPanel.OrderControls order) {
        Rect r = workspace.header();
        boolean compact = workspace.compact();
        int ph = compact ? 18 : 21, midY = r.y() + r.height() / 2, py = midY - ph / 2;
        int gap = compact ? 3 : 5;
        int shorts = detailsPanel.shortageCount();
        Rect close = new Rect(r.right() - gap - ph, py, ph, ph);
        if (g instanceof PlanGraphics) iconButton(g, close, PlanControlIcon.CLOSE, true, () -> CloseToGame.close(minecraft), "window");
        else chrome.button(g, close, "×", false, true, mouseX, mouseY, () -> CloseToGame.close(minecraft));
        Rect wide = new Rect(close.x() - gap - ph, py, ph, ph);
        iconButton(g, wide, maximized ? PlanControlIcon.MINIMIZE : PlanControlIcon.EXPAND, true, this::toggleMaximized, maximized ? "window" : "maximize");
        int themeX = wide.x() - gap - CraftingThemeButton.SIZE;
        themeButton.setPosition(themeX, midY - CraftingThemeButton.SIZE / 2);
        int cursor = themeX - gap;
        if (storageAvailable && externalRequest == null && !plan.isQuestSubmission()) {
            String network = selectedNetworkName();
            int nw = Math.min(r.width() < 425 ? 40 : 90, Math.max(34, font.width(network) + 15));
            Rect net = new Rect(cursor - nw, py, nw, ph);
            chrome.button(g, net, network, false, storageNetworks.size() > 1 && !partialPreparation,
                    mouseX, mouseY, this::cycleStorageTarget);
            if (net.contains(mouseX, mouseY)) setTip(PlanTooltips.of(
                    PlanTooltips.titleText(ChatFormatting.AQUA, network),
                    PlanTooltips.body(partialPreparation ? "rsi.plan.output.prepare_locked" : "rsi.plan.workspace.network_hint")));
            cursor = net.x() - gap;
        }
        Rect refresh = new Rect(cursor - ph, py, ph, ph);
        iconButton(g, refresh, PlanControlIcon.RECHECK, !responseRequests.pending(), this::refreshPlan, "recheck");
        cursor = refresh.x() - gap;
        machineAnchor = null;
        if (order.showSourcesAndMachines() && (order.totalMachines() > 0 || plan.executionDim() != null)) {
            String counts = order.readyMachines() + "/" + order.totalMachines();
            String label = workspaceText("machines").getString();
            if (order.totalMachines() > 0) label = (r.width() >= 435 ? label + " " : "") + counts;
            int mw = Math.min(compact ? 72 : 102, Math.max(36, font.width(label) + 14));
            machineAnchor = new Rect(cursor - mw, py, mw, ph);
            chrome.pillButton(g, machineAnchor, label, order.readyMachines() > 0 ? Color.READY : Color.WARNING,
                    order.machinesOpen(), mouseX, mouseY, order.toggleMachines());
            if (order.canOpenMachineGui()) chrome.registerHit(machineAnchor, null, order.openMachineGui());
            if (machineAnchor.contains(mouseX, mouseY)) setTip(PlanTooltips.of(
                    PlanTooltips.title("rsi.plan.tooltip.machines_pool", order.readyMachines(), order.totalMachines()),
                    PlanTooltips.bodyText(order.machineSummary()), PlanTooltips.hint(order.canOpenMachineGui()
                            ? "rsi.plan.tooltip.machines_pool_open_hint" : "rsi.plan.tooltip.machines_pool_hint")));
            cursor = machineAnchor.x() - gap;
        }

        int slotSize = compact ? 20 : 24, slotX = r.x() + gap, slotY = midY - slotSize / 2;
        Rect slotR = new Rect(slotX, slotY, slotSize, slotSize);
        ItemStack target = treeModel.root.displayStack;
        boolean selected = detailsPanel.selectedNode() == treeModel.root;
        int iconSize = g instanceof PlanGraphics ? slotSize - 4 : 16;
        if (!(g instanceof PlanGraphics)) {
            PlanUiDraw.slot(g, slotX, slotY, slotSize, slotSize, selected ? Color.ACCENT.value() : 0);
        } else if (selected || slotR.contains(mouseX, mouseY)) {
            PlanSurface.button(g, slotX, slotY, slotSize, slotSize, Color.HOVER.value(),
                    selected ? Color.ACCENT.value() : Color.BORDER.value());
        }
        FluidTokenRenderer.render(g, target, slotX + (slotSize - iconSize) / 2, midY - iconSize / 2, iconSize);
        chrome.registerHit(slotR, () -> inspectNode(treeModel.root), null);
        if (slotR.contains(mouseX, mouseY)) {
            hoveredItemForTooltip = target; hoveredTooltipAvail = treeModel.root.available;
            hoveredTooltipNeeded = treeModel.root.amount; hoveredTooltipIsRoot = true; hoveredTooltipX = mouseX; hoveredTooltipY = mouseY;
        }


        String stText, stDetail; Color stCol;
        var invSt = inventoryWatch.status();
        if (responseRequests.pending() || responseRequests.refreshScheduled()) {
            boolean deb = responseRequests.refreshScheduled();
            stText = workspaceText(deb ? "status_replan" : "status_recalc").getString(); stCol = Color.WARNING;
            if (deb) stDetail = workspaceText("recalculate_scheduled").getString();
            else {
                var prog = PlanningProgressTracker.get(responseRequests.activeRequestId());
                String phase = prog == null ? I18n.get("rsi.planning.phase.accepting") : I18n.get(PlanningProgressOverlay.phaseKey(prog.phase()));
                long el = Math.max(prog == null ? 0L : prog.elapsedMillis(), System.currentTimeMillis() - previewStartedAt);
                stDetail = workspaceText("recalculating", phase, String.format(Locale.ROOT, "%.1f", el / 1000.0)).getString();
                int span = Math.max(1, r.width() / 5), off = (int) ((System.currentTimeMillis() / 12L) % Math.max(1, r.width() - span));
                g.fill(r.x() + off, r.bottom() - 1, r.x() + off + span, r.bottom(), Color.ACCENT.value());
            }
        } else if (plan.outcome().incomplete()) { stText = workspaceText("status_draft").getString(); stCol = Color.WARNING; stDetail = workspaceText("calculation_incomplete").getString(); }
        else if (invSt == PreviewInventoryModel.Status.REPLAN || invSt == PreviewInventoryModel.Status.EXPIRED) {
            stText = workspaceText("status_replan").getString(); stCol = Color.WARNING; stDetail = I18n.get("rsi.plan.inventory." + invSt.name().toLowerCase(Locale.ROOT));
        } else if (plan.executionBlocked()) { stText = workspaceText("status_blocked").getString(); stCol = Color.ERROR; stDetail = I18n.get("rsi.plan.status_fail"); }
        else if (shorts > 0) { stText = workspaceText("status_missing_items", shorts).getString(); stCol = Color.ERROR; stDetail = workspaceText("shortage_status", shorts).getString(); }
        else if (selectedPath.isDirty()) { stText = workspaceText("status_custom").getString(); stCol = Color.ACCENT; stDetail = I18n.get("rsi.plan.status_custom"); }
        else { stText = workspaceText("status_ready").getString(); stCol = Color.READY; stDetail = previewFeedback != null ? previewFeedback.getString() : I18n.get("rsi.plan.status_ok"); }

        // Keep stable counts in the inspector. Only transient changes need a second status here.
        int lx = slotR.right() + 5, availW = Math.max(0, cursor - lx - 2);
        String title = plan.isQuestSubmission() ? I18n.get("rsi.ftb_quest.submit") : workspaceText("heading").getString();
        float scale = g instanceof PlanGraphics && font.width(title) * 1.22f <= availW ? 1.22f : 1;
        String fitted = chrome.fit(title, (int) (availW / scale));
        g.pose().pushPose();
        g.pose().translate(lx, midY - font.lineHeight * scale / 2, 0);
        g.pose().scale(scale, scale, 1f);
        PlanSurface.strong(g, font, fitted, 0, 0, Color.TEXT.value());
        g.pose().popPose();
        int pos = lx + Math.round(font.width(fitted) * scale) + 7;
        if ((stCol == Color.WARNING || stCol == Color.ACCENT) && cursor - pos > 28) {
            chrome.label(g, stText, pos, midY - 4, cursor - pos, stCol);
        }
        if (new Rect(lx, r.y(), availW, r.height()).contains(mouseX, mouseY)) {
            String name = plan.isQuestSubmission() ? plan.targetName() : plan.targetResult().getHoverName().getString();
            String steps = workspaceText("footer_steps", stepCount).getString();
            setTip(List.of(Component.literal(name + " · " + steps), Component.literal(stText + " · " + stDetail),
                    PlanTooltips.body(plan.outcome().incomplete() ? "rsi.plan.tooltip.draft_snapshot" : "rsi.plan.workspace.live_inventory")));
        }
    }

    private String selectedNetworkName() {
        for (var net : storageNetworks) if (net.reference().equals(storageReference)) return storageTargetLabel(net).getString();
        return storageNetworks.isEmpty() ? SharedText.STORAGE_NETWORK.text().getString() : storageTargetLabel(storageNetworks.get(0)).getString();
    }

    private void iconButton(GuiGraphics g, Rect b, PlanControlIcon icon, boolean enabled, Runnable action, String hint) {
        boolean hover = b.contains(mouseX, mouseY);
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC && g instanceof PlanGraphics) {
            PlanSurface.nativeButton(g, b.x(), b.y(), b.width(), b.height(), enabled && hover, enabled);
            icon.paint(g, b.x() + b.width() / 2, b.y() + b.height() / 2, 10,
                    enabled ? 0xFFFFFFFF : 0xFFA0A0A0);
        } else icon.draw(g, b, enabled, hover);
        if (enabled) chrome.registerHit(b, action, null);
        if (hover) setTip(List.of(workspaceText(hint)));
    }

    private void renderToolbar(GuiGraphics g, float pt) {
        Rect r = workspace.toolbar();
        boolean wrap = workspace.wrappedTools();
        int h = wrap ? 17 : r.height(), gap = workspace.compact() ? 2 : 4;
        int x = r.x(), y = wrap ? r.bottom() - h : r.y();
        boolean hasEmbers = embersPedestalH > 0;
        int tabs = hasEmbers ? 3 : 2;
        int preferred = r.width() >= 425 ? 63 : 50;
        int undoW = h * 2 + gap;
        int tabW = Math.min(preferred, (r.width() - undoW - gap * (tabs + 1) - (wrap ? 0 : 161)) / tabs);
        boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        if (g instanceof PlanGraphics && !classic) PlanSurface.button(g, x, r.y(), tabW * tabs + (tabs - 1) * gap, h, Color.PANEL.value(), Color.BORDER.value());
        String[] labels = {"tree", "materials_tab", "embers"};
        for (int i = 0; i < tabs; i++) {
            int index = i;
            Rect b = new Rect(x, r.y(), tabW, h);
            boolean selected = i == 2 ? embersDetailsOpen : !embersDetailsOpen && (i == 1) == materialView;
            String label = workspaceText(labels[i]).getString();
            if (font.width(label) > b.width() - 6) label = workspaceText(labels[i] + "_short").getString();
            Runnable switchTab = () -> {
                if (index == 2) switchView(false, true); else selectMainView(index == 1);
            };
            if (classic) chrome.button(g, b, label, selected, true, mouseX, mouseY, switchTab);
            else chrome.segmentedTab(g, b, label, selected, mouseX, mouseY, switchTab);
            x += tabW + gap;
        }
        if (wrap) x = r.right() - undoW;
        iconButton(g, new Rect(x, r.y(), h, h), PlanControlIcon.UNDO, historyReady(false), () -> replayEdit(false), "undo");
        iconButton(g, new Rect(x + h + gap, r.y(), h, h), PlanControlIcon.REDO, historyReady(true), () -> replayEdit(true), "redo");
        x = wrap ? r.x() : x + undoW + gap;
        int remaining = r.right() - x;
        int size = Math.min(87, Math.max(42, (remaining - (remaining < 200 ? 56 : 92)) / 2));
        int searchW = Math.min(152, remaining - 2 * size - 2 * gap);
        x = r.right() - searchW - 2 * size - 2 * gap;
        int missing = detailsPanel.shortageCount(), warnings = detailsPanel.actionableConditionCount();
        boolean filtering = !embersDetailsOpen && (materialView ? materialTable.isOnlyMissing() : onlyMissingTree);
        Rect lack = new Rect(x, y, size, h);
        Rect issues = new Rect(lack.right() + gap, y, size, h);
        statusButton(g, lack, "only_missing", "short_missing", missing, filtering, missing > 0 ? Color.ERROR : Color.MUTED, this::toggleShortage);
        Color color = detailsPanel.hasErrorCondition() ? Color.ERROR : detailsPanel.hasWarningCondition() ? Color.WARNING : Color.MUTED;
        statusButton(g, issues, "issues", "short_issues", warnings, detailsPanel.showingConditions(), color, detailsPanel::toggleConditions);
        if (lack.contains(mouseX, mouseY)) {
            setTip(PlanTooltips.of(PlanTooltips.title(missing > 0 ? ChatFormatting.RED : ChatFormatting.GREEN, "rsi.plan.workspace.shortage_status", missing),
                    PlanTooltips.body(!materialView && !embersDetailsOpen ? "rsi.plan.tooltip.pill_missing_desc_tree" : "rsi.plan.tooltip.pill_missing_desc_overview"),
                    PlanTooltips.hint(embersDetailsOpen ? "rsi.plan.tooltip.pill_missing_from_embers" : materialView ? "rsi.plan.tooltip.pill_missing_overview"
                            : onlyMissingTree ? "rsi.plan.tooltip.pill_missing_tree_off" : "rsi.plan.tooltip.pill_missing_tree_on")));
        }
        if (issues.contains(mouseX, mouseY)) {
            int e = detailsPanel.errorConditionCount(), w = detailsPanel.warningConditionCount();
            Component body = e > 0 ? PlanTooltips.body(ChatFormatting.RED, "rsi.plan.tooltip.pill_tips_errors", e)
                    : w > 0 ? PlanTooltips.body(ChatFormatting.GOLD, "rsi.plan.tooltip.pill_tips_warnings", w)
                    : detailsPanel.conditionCount() > 0 ? PlanTooltips.body("rsi.plan.tooltip.pill_tips_info", detailsPanel.conditionCount())
                    : PlanTooltips.body("rsi.plan.workspace.no_conditions");
            setTip(PlanTooltips.of(PlanTooltips.title(e > 0 ? ChatFormatting.RED : w > 0 ? ChatFormatting.GOLD : ChatFormatting.AQUA,
                    "rsi.plan.tooltip.pill_tips_title"), body, PlanTooltips.hint("rsi.plan.tooltip.pill_tips")));
        }
        Rect box = new Rect(r.right() - searchW, y, searchW, h);
        workspaceSearchBounds = null;
        workspaceSearch.visible = !embersDetailsOpen;
        if (embersDetailsOpen) return;
        boolean filled = !workspaceSearch.getValue().isEmpty();
        int clearW = filled ? 14 : 0;
        workspaceSearchBounds = new Rect(box.x(), y, box.width() - clearW, h);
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
            chrome.registerHit(clear, () -> { workspaceSearch.setValue(""); focusSearch(); }, null);
        }
        if (workspaceSearchBounds.contains(mouseX, mouseY) && !workspaceSearch.isFocused())
            setTip(PlanTooltips.action(materialView ? "rsi.plan.workspace.search_materials" : "rsi.plan.workspace.search_tree",
                    materialView ? "rsi.plan.workspace.search_materials_help" : "rsi.plan.workspace.search_tree_help",
                    "rsi.plan.workspace.find_hint"));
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
            int ink = n == 0 ? 0xFFFFFFFF : full.equals("issues") ? 0xFFFFFF55 : 0xFFFF9999;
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

    private void focusSearch() {
        if (embersDetailsOpen) return;
        popovers.close();
        unfocusRepeatCountInput();
        detailsPanel.releaseFocus();
        setFocused(workspaceSearch);
        workspaceSearch.setFocused(true);
        workspaceSearch.setCursorPosition(workspaceSearch.getValue().length());
        workspaceSearch.setHighlightPos(0);
        if (!materialView) treeSearch.show();
    }


    PlanDetailsPanel.OrderControls buildOrderControls() {
        int ready = PlanPopovers.countReadyMachines(plan.machineCandidates()), total = plan.machineCandidates().size();
        String machMode = Component.translatable("rsi.machine_candidate." + machineSelectionMode.name().toLowerCase(Locale.ROOT)).getString();
        return new PlanDetailsPanel.OrderControls(
                externalRequest == null, currentRepeat, estimateMaxCraftable(), repeatCountBox,
                () -> setRepeatCount(currentRepeat - 1, true), () -> setRepeatCount(clampRepeatCount(currentRepeat + 1L), true),
                this::applyRepeatCountOffset, () -> { long m = estimateMaxCraftable(); if (m > 0) setRepeatCount(clampRepeatCount(m), true); },
                this::focusRepeatCountInput, () -> togglePopover(Kind.QUANTITY), popovers.isOpen(Kind.QUANTITY),
                externalRequest == null && !plan.isQuestSubmission(),
                I18n.get(partialPreparation ? "rsi.plan.mode.prepare" : "rsi.plan.mode.strict"), partialPreparation, this::togglePreparationMode,
                currentDestinationLabel(), outputDestination() == OutputDestination.PLAYER_INVENTORY,
                this::toggleOutputDestination, this::cycleStorageNetworkFromStrip, storageNetworks.size() > 1,
                externalRequest == null, summarizeSources(), popovers.isOpen(Kind.SOURCES), () -> togglePopover(Kind.SOURCES),
                machMode + " " + ready + "/" + total, ready, total, popovers.isOpen(Kind.MACHINES),
                canOpenExecutionMachine(), () -> togglePopover(Kind.MACHINES), this::onOpenMachine);
    }

    private String summarizeSources() {
        int en = PlanPopovers.countEnabledSources(materialSources);
        if (en == 0) return "0/3";
        if (en == Source.values().length) return workspaceText("filter_all").getString() + " (" + en + "/3)";
        StringBuilder sb = new StringBuilder();
        for (Source s : Source.values()) if (materialSources.includes(s)) {
            if (!sb.isEmpty()) sb.append('+');
            sb.append(I18n.get("rsi.plan.sources." + s.name().toLowerCase(Locale.ROOT)));
        }
        return sb.toString();
    }

    private long estimateMaxCraftable() {
        if (plan == null || plan.outcome().incomplete() || plan.executionBlocked() || currentRepeat <= 0) return 0L;
        var mats = plan.materials();
        if (mats == null || mats.isEmpty()) return repeatCountLimit();
        long max = repeatCountLimit(); boolean saw = false;
        for (var av : mats.values()) {
            if (av.needed() <= 0L) continue;
            saw = true;
            // Quantities belong to the last server quote, even while a new input is being debounced.
            double perOne = (double) av.needed() / Math.max(1, plan.repeatCount());
            if (perOne <= 0.0) continue;
            max = Math.min(max, (long) Math.floor(av.available() / perOne));
            if (max <= 0L) return 0L;
        }
        return saw ? Math.max(0L, Math.min(max, repeatCountLimit())) : repeatCountLimit();
    }

    private void togglePreparationMode() {
        edits.prepare();
        partialPreparation = !partialPreparation;
        updateConfirmButton();
    }
    private void toggleOutputDestination() {
        selectOutputDestination(outputDestination() == OutputDestination.RS_NETWORK ? OutputDestination.PLAYER_INVENTORY : OutputDestination.RS_NETWORK);
    }
    private void cycleStorageNetworkFromStrip() {
        if (partialPreparation || storageNetworks.isEmpty()) return;
        if (outputDestination() != OutputDestination.RS_NETWORK) selectOutputDestination(OutputDestination.RS_NETWORK);
        else cycleStorageTarget();
    }

    private String currentDestinationLabel() {
        if (outputDestination() == OutputDestination.PLAYER_INVENTORY) return Component.translatable("rsi.plan.output.player").getString();
        if (storageReference != null) for (var net : storageNetworks) if (storageReference.equals(net.reference())) return storageTargetLabel(net).getString();
        return SharedText.STORAGE_NETWORK.text().getString();
    }

    private record Camera(double zoom, double offsetX, double offsetY, boolean fit,
                          Set<PlanTreeModel.CollapseKey> collapsed) {}
    private record Location(boolean materials, boolean embers, boolean materialFilter,
                            @Nullable PlanNodeSelection node, Camera camera, @Nullable Camera beforeFilter) {}

    private Set<PlanTreeNode> missingChain = Set.of();
    @Nullable private Camera beforeFilter;
    @Nullable private PlanTreeNode lastFocus;
    private Set<PlanTreeNode> lastPath = Set.of();

    private Camera captureCamera() {
        Set<PlanTreeModel.CollapseKey> folds = new LinkedHashSet<>();
        PlanTreeModel.collectCollapsedNodes(treeModel.root, folds);
        updateTreeViewport();
        return new Camera(treeZoom, treePanX - (treeViewLeft + treeViewRight) / 2.0,
                treePanY - (treeContentTop + treeViewBottom) / 2.0, autoFit || !treeCameraInit, folds);
    }

    private void restoreCamera(Camera camera) {
        updateTreeViewport();
        treeZoom = camera.zoom();
        treePanX = camera.offsetX() + (treeViewLeft + treeViewRight) / 2.0;
        treePanY = camera.offsetY() + (treeContentTop + treeViewBottom) / 2.0;
        autoFit = camera.fit();
        treeCameraInit = !autoFit;
        setAllExpanded(treeModel.root, true);
        PlanTreeModel.applyCollapsedNodes(treeModel.root, camera.collapsed());
        treeLayout.markDirty();
    }

    private final Deque<Location> locations = new ArrayDeque<>();
    private boolean autoFit = true, maximized, suppressSlash;
    @Nullable private Rect treeHelpButton;
    private boolean treeHelpPinned;
    private boolean draggingCanvas;
    private double canvasX, canvasY;

    private void rememberSelection() {
        PlanTreeNode selected = detailsPanel.selectedNode();
        Location entry = new Location(materialView, embersDetailsOpen, materialTable.isOnlyMissing(),
                selected == null ? null : PlanNodeSelection.capture(treeModel.root, selected),
                captureCamera(), beforeFilter);
        if (!entry.equals(locations.peek())) locations.push(entry);
        if (locations.size() > 24) locations.removeLast();
    }

    private void inspectNode(PlanTreeNode n) {
        popovers.close();
        if (detailsPanel.selectedNode() == n) { backToSelection(); return; }
        rememberSelection();
        detailsPanel.open(n);
    }

    private void backToSelection() {
        Location previous = locations.poll();
        if (previous == null) { detailsPanel.showSummary(); return; }
        switchView(previous.materials(), previous.embers());
        if (materialTable.isOnlyMissing() != previous.materialFilter()) {
            materialTable.setOnlyMissing(previous.materialFilter() && detailsPanel.shortageCount() > 0);
        }
        beforeFilter = previous.beforeFilter();
        onlyMissingTree = beforeFilter != null;
        restoreCamera(previous.camera());
        if (onlyMissingTree && missingChain.isEmpty()) filterTree(false);
        if (previous.node() == null) detailsPanel.showSummary();
        else detailsPanel.open(previous.node().resolve(treeModel.root));
    }

    private void toggleMaximized() {
        maximized = !maximized;
        miniMap.cancel();
        resizeTree();
        layoutWorkspace();
    }

    private void resizeTree() {
        treeCameraInit = false;
        autoFit = true;
    }

    private void selectMainView(boolean mats) {
        if (!embersDetailsOpen && materialView == mats) return;
        boolean only = materialView ? materialTable.isOnlyMissing() : onlyMissingTree;
        switchView(mats, false);
        if (mats) materialTable.setOnlyMissing(only && detailsPanel.shortageCount() > 0);
        else filterTree(only && !missingChain.isEmpty());
        PlanUiConfig.rememberView(mats);
    }

    private void switchView(boolean mats, boolean emb) {
        if (workspaceSearch != null) {
            if (materialView) materialQuery = workspaceSearch.getValue();
            else if (!embersDetailsOpen) treeQuery = workspaceSearch.getValue();
        }
        treeHelpPinned = false;
        treeHelpButton = null;
        materialView = mats;
        embersDetailsOpen = emb && embersPedestalH > 0;
        popovers.close();
        miniMap.cancel();
        treeMouseGesture.cancel();
        draggingCanvas = false;
        if (workspaceSearch != null) {
            workspaceSearch.setFocused(false);
            workspaceSearch.setValue(mats ? materialQuery : treeQuery);
        }
        if (treeSearch != null) treeSearch.close();
    }

    private void togglePopover(Kind k) {
        detailsPanel.releaseFocus();
        popovers.toggle(k, workspaceSearch, treeSearch, this::unfocusRepeatCountInput);
    }

    private PlanPopovers.View popoverView() {
        Rect anchor = switch (popovers.currentKind()) {
            case QUANTITY -> orderBar.quantityAnchor();
            case SOURCES -> orderBar.sourcesAnchor();
            case MACHINES -> machineAnchor;
            case NONE -> null;
        };
        return new PlanPopovers.View(workspace, anchor, materialSources, storageNetworks.size() > 1,
                plan.machineCandidates(), machineSelectionMode, selectedMachineIndex, responseRequests.calculating(), canOpenExecutionMachine());
    }

    private boolean canOpenExecutionMachine() {
        return plan.executionMachineSupportsGui() && plan.executionDim() != null && !responseRequests.calculating();
    }

    private void inspectRecipe(PlanTreeNode n) {
        if (n != detailsPanel.selectedNode()) rememberSelection();
        detailsPanel.openRecipesFor(n);
    }

    private void inspectMaterial(PlanTreeNode n) {
        if (n != detailsPanel.selectedNode()) rememberSelection();
        detailsPanel.openMaterialsFor(n);
    }

    private PlanTreeRenderer.Shortcut shortcut(PlanTreeNode n, double x, double y) {
        return treeRenderer.shortcutAt(treeLayout, n, (int) Math.round((x - treePanX) / treeZoom),
                (int) Math.round((y - treePanY) / treeZoom));
    }

    private void clickTreeNode(PlanTreeNode n, double x, double y) {
        switch (shortcut(n, x, y)) {
            case ROUTE -> inspectRecipe(n);
            case LOCATE -> detailsPanel.locateBatch(n);
            case MACHINE -> togglePopover(Kind.MACHINES);
            case MATERIAL -> inspectMaterial(n);
            case NONE -> inspectNode(n);
        }
    }

    private boolean lookupItem(boolean uses) {
        ItemStack stack = detailsPanel.contains(mouseX, mouseY) ? detailsPanel.hoveredStack() : ItemStack.EMPTY;
        if (materialView && !embersDetailsOpen && workspace.content().contains(mouseX, mouseY)) stack = materialTable.hoveredStack();
        PlanTreeNode n = miniMap.contains(mouseX, mouseY) ? null : nodeAt(mouseX, mouseY);
        if (n == null) n = detailsPanel.selectedNode();
        if (stack.isEmpty() && n == null) return false;
        if (!(stack.isEmpty() ? PlanRecipeLookup.open(n, uses) : PlanRecipeLookup.open(stack, uses)))
            showToast(workspaceText("browser_unavailable"), Color.WARNING);
        return true;
    }


    private static int countCraftSteps(PlanTreeNode n) {
        int c = n.step != null && !n.referenceOnly ? 1 : 0;
        for (PlanTreeNode ch : n.children) c += countCraftSteps(ch);
        return c;
    }

    // ── Embers Pedestal Sheet ───────────────────────────────────

    private void renderEmbersSheet(GuiGraphics g) {
        Rect r = workspace.content();
        PlanUiDraw.well(g, r.x(), r.y(), r.width(), r.height());
        if (plan.embersCode() != null && plan.embersCode().length > 0) {
            int perRow = Math.max(1, Math.min(plan.embersCode().length, (r.width() - 28) / 68));
            embersCardsH = font.lineHeight + 18 + 48 * ((plan.embersCode().length + perRow - 1) / perRow);
            embersPedestalH = embersCardsH + (showEmbersModeToggle ? 28 : 0);
        }
        embersScroll.setExtent(embersPedestalH + 12, r.height());
        embersPedestalY = r.y() + 6 - embersScroll.offset();
        embersModeY = embersPedestalY + embersCardsH;
        g.enableScissor(r.x() + 1, r.y() + 1, r.right() - 1, r.bottom() - 1);
        try { renderEmbersPedestalArea(g, r.x() + 6, r.width() - 12); } finally { g.disableScissor(); }
    }

    private void renderEmbersPedestalArea(GuiGraphics g, int left, int cw) {
        int top = embersPedestalY;
        PlanUiDraw.roundedGradient(g, left, top, cw, embersPedestalH, 6f, Color.SURFACE.value(), Color.SURFACE.value());
        g.fill(left + 1, top + 2, left + 4, top + embersPedestalH - 2, Color.ACCENT.value());
        int[] code = plan.embersCode(); Component[] aspects = plan.embersAspectNames(), inputs = plan.embersInputNames();
        boolean hasCards = code != null && aspects != null && inputs != null;
        int y = top + 4;
        if (hasCards) {
            String hdr = Component.translatable("rsi.embers.pedestal_layout").getString();
            if (!CraftingUiTheme.current().isGlass()) PlanUiDraw.textBackdrop(g, font, left + 10, y, hdr, Color.TEXT_BACKDROP.value());
            g.drawString(font, hdr, left + 10, y, Color.ACCENT.value());
            if (plan.embersCodeFromCache()) {
                String cn = Component.translatable("rsi.embers.code_from_cache").getString();
                g.drawString(font, cn, left + cw - font.width(cn) - 12, y, Color.ACCENT.value());
            }
            y += font.lineHeight + 6;
            int cardW = 64, cardH = 44, gap = 4, perRow = Math.max(1, Math.min(code.length, (cw - 16) / (cardW + gap)));
            int cx = left + 8 + (cw - 16 - perRow * (cardW + gap) + gap) / 2;
            for (int i = 0; i < code.length; i++) {
                int px = cx + (i % perRow) * (cardW + gap), py = y + (i / perRow) * (cardH + gap);
                PlanUiDraw.rounded(g, px, py, cardW, cardH, 4f, Color.SURFACE.value());
                String inName = chrome.fit(i < inputs.length ? inputs[i].getString() : "?", cardW - 8);
                g.drawString(font, inName, px + (cardW - font.width(inName)) / 2, py + 2, Color.TEXT.value());
                String aspName = chrome.fit(i < aspects.length ? aspects[i].getString() : "?", cardW - 8);
                g.drawString(font, aspName, px + (cardW - font.width(aspName)) / 2, py + cardH - font.lineHeight - 2, Color.ACCENT.value());
                g.fill(px + 6, py + cardH / 2 - 1, px + cardW - 6, py + cardH / 2, Color.HOVER_OVERLAY.value());
                String num = String.valueOf(i + 1);
                g.drawString(font, num, px + cardW - font.width(num) - 3, py + cardH - font.lineHeight - 1, Color.READY.value());
            }
            if (plan.embersSeed() != 0) {
                String ss = Component.translatable("rsi.embers.seed_label", plan.embersSeed()).getString();
                g.drawString(font, ss, left + cw - font.width(ss) - 12, top + embersCardsH - font.lineHeight - 4, Color.DISABLED.value());
            }
        }
        if (showEmbersModeToggle) {
            String mLbl = Component.translatable("rsi.embers.mode_label").getString();
            String cLbl = Component.translatable("rsi.embers.mode_calc").getString();
            String iLbl = Component.translatable("rsi.embers.mode_infer").getString();
            int lw = font.width(mLbl), bw = Math.max(52, Math.max(font.width(cLbl), font.width(iLbl)) + 12), bh = 16, gap = 6;
            int sx = left + (cw - (lw + 6 + bw * 2 + gap)) / 2, by = embersModeY + 6;
            g.drawString(font, mLbl, sx, by + (bh - font.lineHeight) / 2, Color.ACCENT.value());
            embersCalcBtn = new UiRect(sx + lw + 6, by, bw, bh);
            embersInferBtn = new UiRect(embersCalcBtn.right() + gap, by, bw, bh);
            drawEmbersModeBtn(g, embersCalcBtn, cLbl, !embersInferMode, "rsi.plan.tooltip.embers_calc_title", "rsi.plan.tooltip.embers_calc_body");
            drawEmbersModeBtn(g, embersInferBtn, iLbl, embersInferMode, "rsi.plan.tooltip.embers_infer_title", "rsi.plan.tooltip.embers_infer_body");
        }
    }

    private void drawEmbersModeBtn(GuiGraphics g, UiRect r, String lbl, boolean active, String tipT, String tipB) {
        boolean hov = r.contains(mouseX, mouseY);
        PlanUiDraw.rounded(g, r.x(), r.y(), r.w(), r.h(), 4f, (active || hov ? Color.HOVER : Color.SURFACE).value());
        PlanUiDraw.rounded(g, r.x() + 1, r.y() + 1, r.w() - 2, r.h() - 2, 3f, Color.SURFACE.value());
        g.drawString(font, lbl, r.x() + (r.w() - font.width(lbl)) / 2, r.y() + (r.h() - font.lineHeight) / 2, (active ? Color.TEXT : Color.READY).value());
        if (hov) setTip(PlanTooltips.action(tipT, tipB));
    }

    // ── Recursive Tree Canvas & Camera ──────────────────────────

    private void updateTreeViewport() {
        Rect r = workspace.tree();
        treeViewLeft = r.x(); treeViewRight = r.right(); treeViewTop = r.y(); treeContentTop = r.y() + 2; treeViewBottom = r.bottom() - cameraHeight();
    }

    private double iconThreshold() {
        // High GUI scales can keep a full label legible past the original zoom cutoff.
        // The threshold is shared by layout, zoom anchoring, the renderer and pointer tests.
        return graphics == null ? PlanTreeRenderer.ICON_LOD_THRESHOLD
                : Math.min(PlanTreeRenderer.ICON_LOD_THRESHOLD, Math.max(.50, 1.22 / graphics.pixelScale()));
    }

    private int cameraHeight() { return workspace.compact() ? 20 : 25; }

    private void zoomTree(double factor) { applyTreeZoom(treeZoom * factor, (treeViewLeft + treeViewRight) / 2.0, (treeContentTop + treeViewBottom) / 2.0); }

    private void applyTreeZoom(double target, double ax, double ay) {
        autoFit = false;
        double clamped = Math.max(0.25, Math.min(2.2, target));
        boolean newLod = clamped < iconThreshold();
        if (treeLayout.isIconLod() == newLod || treeModel == null) {
            double lx = (ax - treePanX) / treeZoom, ly = (ay - treePanY) / treeZoom;
            treeZoom = clamped; treePanX = ax - lx * treeZoom; treePanY = ay - ly * treeZoom; return;
        }
        treeLayout.ensureLayout(treeModel.root);
        double rx = ((ax - treePanX) / treeZoom) / Math.max(1.0, treeLayout.totalWidth());
        double ry = ((ay - treePanY) / treeZoom) / Math.max(1.0, treeLayout.totalHeight());
        treeLayout.setIconLod(newLod); treeLayout.ensureLayout(treeModel.root);
        treeZoom = clamped; treePanX = ax - rx * treeLayout.totalWidth() * treeZoom; treePanY = ay - ry * treeLayout.totalHeight() * treeZoom;
    }

    private void centerMiniMap(double x, double y) {
        autoFit = false;
        treePanX = (treeViewLeft + treeViewRight) / 2.0 - x * treeZoom;
        treePanY = (treeContentTop + treeViewBottom) / 2.0 - y * treeZoom;
    }

    private void renderTreeArea(GuiGraphics g, int left, int top, int cw, int bottom, int mx, int my, float pt) {
        if (bottom <= top) return;
        if (popovers.isOpen() || (detailsPanel != null && detailsPanel.contains(mx, my))) mx = my = Integer.MIN_VALUE;
        Rect bar = new Rect(left, bottom - cameraHeight(), cw, cameraHeight());
        bottom = bar.y();
        int gridBottom = bottom;
        if (g instanceof PlanGraphics && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC
                && !UiBackgroundRenderer.hasWindowBackground(UiBackgroundTarget.PLAN)) {
            PlanUiDraw.slot(g, left - 1, top - 1, cw + 2, bottom - top + 2);
        }
        if (!(g instanceof PlanGraphics)) {
            PlanUiDraw.framed(g, left, top, cw, bottom - top, 2, Color.BACKGROUND.value(), Color.BORDER.value());
            g.drawManaged(() -> CraftingThemeDecoration.sigil(g, left, top, cw, gridBottom - top, CraftingUiTheme.current(CraftingUiTheme.Scope.TREE)));
            int gc = Color.GRID.value();
            g.drawManaged(() -> {
                for (int gx = left + 11; gx < left + cw - 5; gx += 14)
                    for (int gy = top + 12; gy < gridBottom - 5; gy += 14) g.fill(gx, gy, gx + 1, gy + 1, gc);
            });
        }

        treeViewLeft = left; treeViewTop = top; treeViewRight = left + cw; treeViewBottom = bottom; treeContentTop = top + 2;
        if (!treeCameraInit) centerCamera();
        treeLayout.setIconLod(treeZoom < iconThreshold());
        treeLayout.ensureLayout(treeModel.root);

        PlanTreeNode inspected = detailsPanel.selectedNode();
        treeRenderer.setMachineShortcut(externalRequest == null && !plan.machineCandidates().isEmpty());
        treeRenderer.setFavorites(materialTable.favoriteKeys());
        treeRenderer.setInspectedNode(inspected); treeRenderer.setZoom(treeZoom); treeRenderer.setOnlyMissing(onlyMissingTree, missingChain);

        boolean expanded = treeAllExpanded(treeModel.root);
        boolean overOv = bar.contains(mx, my) || miniMap.contains(mx, my) || treeSearch.contains(mx, my)
                || draggingCanvas || foldIndicatorAt(mx, my) != null;
        PlanTreeNode hovered = overOv ? null : nodeAt(mx, my);
        PlanTreeNode focus = hovered != null ? hovered : (onlyMissingTree ? null : inspected);
        if (focus != lastFocus) {
            lastFocus = focus;
            lastPath = focus != null && focus != treeModel.root ? collectPathHighlight(treeModel.root, focus) : Set.of();
        }
        treeRenderer.setActivePathNodes(lastPath);

        switch (shortcut(hovered, mx, my)) {
            case NONE -> captureHoveredNodeTip(hovered, mx, my);
            case ROUTE -> setTip(PlanTooltips.action("rsi.plan.details.recipes", "rsi.plan.tooltip.switch_recipe"));
            case MATERIAL -> setTip(PlanTooltips.action("rsi.plan.details.material_choices", "rsi.plan.tooltip.material_choices"));
            case MACHINE -> setTip(PlanTooltips.action("rsi.plan.workspace.machines", "rsi.plan.tooltip.machines_pool_desc"));
            case LOCATE -> setTip(PlanTooltips.action("rsi.plan.workspace.locate_short", "rsi.plan.tooltip.role_ref_desc"));
        }

        g.enableScissor(left + 1, treeContentTop, left + cw - 1, bottom - 1);
        try {
            g.pose().pushPose(); g.pose().translate(treePanX, treePanY, 0); g.pose().scale((float) treeZoom, (float) treeZoom, 1f);
            treeRenderer.render(g, treeLayout, selectedPath, hovered,
                    (int) Math.floor((treeViewLeft - treePanX) / treeZoom), (int) Math.floor((treeContentTop - treePanY) / treeZoom),
                    (int) Math.ceil((treeViewRight - treePanX) / treeZoom), (int) Math.ceil((treeViewBottom - treePanY) / treeZoom));
            g.pose().popPose();
        } finally { g.disableScissor(); }

        drawCamera(g, bar, expanded);
        miniMap.render(g, font, treeLayout, new Rect(treeViewLeft, treeContentTop, cw, Math.max(1, bottom - treeContentTop)),
                treePanX, treePanY, treeZoom, inspected);
        Component hint = miniMap.hint(mx, my);
        if (hint != null) setTip(List.of(hint));
    }

    private void captureHoveredNodeTip(@Nullable PlanTreeNode h, int mx, int my) {
        if (h == null) return;
        if (h.prerequisiteBlocked) {
            List<Component> tip = new ArrayList<>();
            if (!h.displayStack.isEmpty()) tip.add(h.displayStack.getHoverName().copy().withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
            if (h.warnings.isEmpty()) tip.add(Component.translatable("rsi.plan.details.blocked_reason_generic").withStyle(ChatFormatting.RED));
            else for (Component w : h.warnings) {
                String p = ChatFormatting.stripFormatting(w.getString());
                if (p != null && !p.isBlank()) tip.add(Component.literal(p.replaceFirst("^[⚠✔]\\s*", "")).withStyle(ChatFormatting.RED));
            }
            tip.add(PlanTooltips.hint("rsi.plan.tooltip.tree_click_details"));
            hoveredStepWarnings = tip; hoveredTooltipX = mx; hoveredTooltipY = my;
        } else if (h.step != null && treeRenderer.overHammer(treeLayout, h,
                (int) Math.round((mx - treePanX) / treeZoom), (int) Math.round((my - treePanY) / treeZoom))) {
            setTip(PlanTooltips.of(PlanTooltips.keyValueTitle(ChatFormatting.LIGHT_PURPLE,
                            "rsi.plan.workspace.legend_make", resolveTreeWorkstationName(h.step)),
                    missingChain.contains(h) ? PlanTooltips.body(ChatFormatting.RED, "rsi.plan.tooltip.craft_input_blocked")
                            : PlanTooltips.body("rsi.plan.tooltip.role_craft_desc"),
                    PlanTooltips.hint("rsi.plan.tooltip.tree_click_details")));
        } else if (h.step != null) {
            hoveredRecipePreviewId = h.step.recipeId(); hoveredRecipePreviewNode = h; hoveredTooltipX = mx; hoveredTooltipY = my;
        } else if (!h.displayStack.isEmpty()) {
            hoveredItemForTooltip = h.lockedMaterial != null ? h.lockedMaterial : h.displayStack;
            hoveredTooltipX = mx; hoveredTooltipY = my; hoveredTooltipAvail = h.available;
            hoveredTooltipNeeded = h.needed > 0 ? h.needed : h.amount;
            hoveredTooltipReference = h.referenceOnly; hoveredTooltipIsRoot = h == treeModel.root;
        }
    }

    private void drawCamera(GuiGraphics g, Rect r, boolean expanded) {
        int h = Math.min(19, r.height() - 2), y = r.y() + (r.height() - h) / 2;
        int x = r.x() + 2;
        Rect minus = new Rect(x, y, h, h);
        boolean lunar = g instanceof PlanGraphics && CraftingUiTheme.current() != CraftingUiTheme.CLASSIC;
        if (lunar) {
            PlanSurface.button(g, r.x(), y - 1, 5 * h + 51, h + 2, Color.PANEL.value(), Color.BORDER.value());
            iconButton(g, minus, PlanControlIcon.MINUS, treeZoom > .25, () -> zoomTree(1 / 1.15), "fit");
        } else chrome.button(g, minus, "−", false, treeZoom > 0.25, mouseX, mouseY, () -> zoomTree(1 / 1.15));
        int pct = (int) Math.round(treeZoom * 100);
        if (minus.contains(mouseX, mouseY)) setTip(PlanTooltips.of(PlanTooltips.title("rsi.plan.tooltip.tree_zoom_out"),
                PlanTooltips.body("rsi.plan.tooltip.tree_zoom_current", pct), PlanTooltips.hint("rsi.plan.tooltip.tree_zoom_hint")));
        Rect one = new Rect(minus.right() + 1, y, 34, h);
        if (lunar) {
            PlanSurface.strong(g, font, pct + "%", one.x() + (one.width() - font.width(pct + "%")) / 2,
                    PlanUiDraw.textCenterY(font, y, h), (one.contains(mouseX, mouseY) ? Color.ACCENT : Color.TEXT).value());
            chrome.registerHit(one, () -> zoomTree(1.0 / treeZoom), null);
        } else chrome.button(g, one, pct + "%", false, true, mouseX, mouseY, () -> zoomTree(1.0 / treeZoom));
        if (one.contains(mouseX, mouseY)) setTip(PlanTooltips.of(PlanTooltips.title(
                treeLayout.isIconLod() ? "rsi.plan.workspace.lod_icon" : "rsi.plan.workspace.lod_standard", pct),
                PlanTooltips.body("rsi.plan.tooltip.tree_lod"), PlanTooltips.hint("rsi.plan.workspace.reset_zoom")));
        Rect plus = new Rect(one.right() + 1, y, h, h);
        if (lunar) iconButton(g, plus, PlanControlIcon.PLUS, treeZoom < 2.2, () -> zoomTree(1.15), "fit");
        else chrome.button(g, plus, "+", false, treeZoom < 2.2, mouseX, mouseY, () -> zoomTree(1.15));
        if (plus.contains(mouseX, mouseY)) setTip(PlanTooltips.of(PlanTooltips.title("rsi.plan.tooltip.tree_zoom_in"),
                PlanTooltips.body("rsi.plan.tooltip.tree_zoom_current", pct), PlanTooltips.hint("rsi.plan.tooltip.tree_zoom_hint")));
        Rect fit = new Rect(plus.right() + 3, y, h, h);
        iconButton(g, fit, PlanControlIcon.FIT, true, this::fitTree, "fit");
        if (fit.contains(mouseX, mouseY)) setTip(PlanTooltips.action("rsi.plan.workspace.fit", "rsi.plan.tooltip.tree_fit", "rsi.plan.tooltip.shortcut_fit"));
        Rect fold = new Rect(fit.right() + 2, y, h, h);
        iconButton(g, fold, expanded ? PlanControlIcon.FOLD : PlanControlIcon.UNFOLD, !onlyMissingTree, () -> {
            setAllExpanded(treeModel.root, !expanded);
            treeLayout.markDirty();
            fitTree();
        }, expanded ? "fold" : "unfold");
        if (fold.contains(mouseX, mouseY)) setTip(onlyMissingTree
                ? List.of(PlanTooltips.body("rsi.plan.tooltip.missing_keep_open"))
                : PlanTooltips.action(expanded ? "rsi.plan.collapse_all" : "rsi.plan.expand_all",
                expanded ? "rsi.plan.tooltip.tree_collapse" : "rsi.plan.tooltip.tree_expand"));
        Rect help = new Rect(fold.right() + 2, y, h, h);
        treeHelpButton = help;
        if (lunar) {
            PlanControlIcon.HELP.draw(g, help, true, treeHelpPinned || help.contains(mouseX, mouseY));
            chrome.registerHit(help, this::toggleTreeHelp, null);
        } else chrome.button(g, help, "?", treeHelpPinned, true, mouseX, mouseY, this::toggleTreeHelp);
        if (treeHelpPinned || help.contains(mouseX, mouseY)) {
            List<Component> lines = new ArrayList<>();
            lines.add(PlanTooltips.title("rsi.plan.tree_help_title"));
            for (String l : Component.translatable("rsi.plan.tree_help").getString().split("\n")) lines.add(PlanTooltips.bodyText(l));
            lines.add(PlanTooltips.hint("rsi.plan.workspace.keyboard_hint"));
            setTip(lines);
            if (treeHelpPinned) {
                hoveredTooltipX = help.x();
                hoveredTooltipY = help.y() - 4;
            }
        }
        if (r.width() - (help.right() - r.x()) > 155) {
            int left = r.right() - 5;
            for (var state : List.of(Color.ERROR, Color.ACCENT, Color.READY)) {
                String s = workspaceText(state == Color.ERROR ? "short_missing" : state == Color.ACCENT ? "legend_make" : "legend_ready").getString();
                int w = font.width(s);
                if (left - w - 10 < help.right()) break;
                chrome.label(g, s, left - w, PlanUiDraw.textCenterY(font, y, h), w, Color.MUTED);
                left -= w + 9;
                if (g instanceof PlanGraphics) {
                    PlanControlIcon icon = state == Color.ERROR ? PlanControlIcon.ALERT
                            : state == Color.ACCENT ? PlanControlIcon.CRAFT : PlanControlIcon.CHECK;
                    icon.paint(g, left + 2, y + h / 2, 9, state.value());
                    left -= 5;
                } else PlanUiDraw.rounded(g, left, y + h / 2 - 2, 5, 5, 2, state.value());
                left -= 8;
            }
        }
    }

    private void toggleTreeHelp() {
        treeHelpPinned = !treeHelpPinned;
    }

    private void toggleShortage() {
        if (embersDetailsOpen) switchView(true, false);
        boolean filtering = materialView ? materialTable.isOnlyMissing() : onlyMissingTree;
        if (!filtering && detailsPanel.shortageCount() > 0
                && (materialView ? materialTable.model().missing().isEmpty() : missingChain.isEmpty())) {
            detailsPanel.showOrderConfigAndExpandTips();
            return;
        }
        if (materialView) {
            if (!materialTable.isOnlyMissing() && detailsPanel.shortageCount() == 0) {
                showToast(workspaceText("only_missing_none"), Color.READY);
            } else materialTable.toggleMissingFilter();
        } else toggleOnlyMissingTree();
    }


    private void toggleOnlyMissingTree() {
        if (missingChain.isEmpty() && !onlyMissingTree) {
            showToast(workspaceText("only_missing_none"), Color.READY);
            return;
        }
        filterTree(!onlyMissingTree);
    }

    private void filterTree(boolean on) {
        if (on == onlyMissingTree) return;
        onlyMissingTree = on;
        if (on) {
            beforeFilter = captureCamera();
            revealShortages();
            fitTree();
        } else if (beforeFilter != null) {
            restoreCamera(beforeFilter);
            beforeFilter = null;
        }
    }

    private void revealShortages() {
        for (PlanTreeNode n : missingChain) {
            if (!n.expanded && !n.children.isEmpty()) {
                n.expanded = true;
                treeLayout.markDirty();
            }
        }
    }

    private void refreshShortages() {
        missingChain = PlanMaterialTableModel.collectMissingChain(treeModel.root);
        if (onlyMissingTree) {
            if (missingChain.isEmpty()) filterTree(false);
            else revealShortages();
        }
    }

    private String resolveTreeWorkstationName(PlanStep step) {
        if (step == null) return "";
        if (step.modType() != null) { String b = PlanRenderEngine.findBoundMachineLabel(step.modType().id(), step.recipeId()); if (b != null && !b.isBlank()) return b; }
        var st = recipePreview.workstationName(step.recipeId());
        if (st.isPresent() && !st.get().getString().isBlank()) return st.get().getString();
        return step.modType() != null ? PlanRenderEngine.formatMachineLabel(step) : workspaceText("recursive_crafting").getString();
    }

    private Set<PlanTreeNode> collectPathHighlight(PlanTreeNode root, PlanTreeNode focus) {
        Set<PlanTreeNode> set = Collections.newSetFromMap(new IdentityHashMap<>());
        List<PlanTreeNode> anc = new ArrayList<>();
        if (findNodePath(root, focus, anc)) set.addAll(anc);
        collectDescendants(focus, set);
        return set;
    }
    private static void collectDescendants(PlanTreeNode n, Set<PlanTreeNode> out) { out.add(n); for (PlanTreeNode c : n.children) collectDescendants(c, out); }

    private void focusNodeInTree(@Nullable PlanTreeNode target) {
        if (target == null || treeModel == null) return;
        updateTreeViewport();
        autoFit = false;
        if (revealNode(treeModel.root, target)) treeLayout.markDirty();
        treeLayout.setIconLod(treeZoom < iconThreshold());
        treeLayout.ensureLayout(treeModel.root);
        PlanTreeLayout.Box b = treeLayout.boxFor(target);
        if (b == null) return;
        treePanX = (treeViewLeft + treeViewRight) / 2.0 - b.connectorX() * treeZoom;
        treePanY = (treeContentTop + treeViewBottom) / 2.0 - (b.y() + b.h() / 2.0) * treeZoom;
        treeCameraInit = true;
    }

    private void centerOnKey(IngredientKey key) { PlanTreeNode n = treeModel.findByKey(key); if (n != null) navigateToNode(n, false); }

    /** The plans sidebar passes the exact variant, and the producing recipe for step rows. */
    void inspectFromControlCenter(ItemStack target, @Nullable ResourceLocation recipeId) {
        if (target.isEmpty() || treeModel == null) return;
        var key = IngredientKey.of(target);
        if (recipeId == null) {
            PlanTreeNode node = treeModel.findByKey(key);
            if (node != null) navigateToNode(node, true);
            return;
        }
        for (PlanTreeNode node : inventoryNodes.getOrDefault(key, List.of())) {
            if (node.step != null && !node.referenceOnly && recipeId.equals(node.step.recipeId())) {
                navigateToNode(node, true);
                return;
            }
        }
    }

    private void navigateToNode(PlanTreeNode node, boolean magnify) {
        if (node == null) return;
        rememberSelection();
        if (!missingChain.contains(node)) filterTree(false);
        autoFit = false;
        switchView(false, false); detailsPanel.locate(node); layoutWorkspace(); updateTreeViewport();
        if (revealNode(treeModel.root, node)) treeLayout.markDirty();
        if (magnify && treeZoom < iconThreshold()) treeZoom = 0.85;
        treeLayout.setIconLod(treeZoom < iconThreshold());
        treeLayout.ensureLayout(treeModel.root);
        PlanTreeLayout.Box b = treeLayout.boxFor(node);
        if (b == null) return;
        int vh = b.h() + (treeLayout.isIconLod() || PlanTreeLayout.showsLabel(node) || node.step != null ? 0 : font.lineHeight + 3);
        if (magnify) {
            double fit = Math.min(Math.max(1, treeViewRight - treeViewLeft - 16) / (double) b.w(), Math.max(1, treeViewBottom - treeContentTop - 12) / (double) vh);
            treeZoom = Math.max(treeZoom, Math.min(1.35, fit));
        }
        treePanX = (treeViewLeft + treeViewRight) / 2.0 - (magnify ? b.centerX() : b.connectorX()) * treeZoom;
        treePanY = (treeContentTop + treeViewBottom) / 2.0 - (b.y() + (magnify ? vh : b.h()) / 2.0) * treeZoom;
        treeCameraInit = true;
    }

    private boolean revealNode(PlanTreeNode parent, PlanTreeNode target) {
        List<PlanTreeNode> path = new ArrayList<>();
        if (!findNodePath(parent, target, path)) return false;
        boolean ch = false;
        for (PlanTreeNode a : path) if (a != target && !a.expanded) { a.expanded = true; ch = true; }
        return ch;
    }
    private boolean findNodePath(PlanTreeNode cur, PlanTreeNode target, List<PlanTreeNode> path) {
        path.add(cur);
        if (cur == target) return true;
        for (PlanTreeNode c : cur.children) if (findNodePath(c, target, path)) return true;
        path.remove(path.size() - 1);
        return false;
    }

    private double computeFitZoom(double availW, double availH, int padH, double minLodZoom) {
        treeLayout.setIconLod(false); treeLayout.ensureLayout(treeModel.root);
        double preferred = graphics == null ? 1.0 : Math.min(1.39, Math.max(1, 2.35 / graphics.pixelScale()));
        double std = Math.min(preferred, Math.min(availW / Math.max(1, treeLayout.totalWidth()), availH / Math.max(1, treeLayout.totalHeight() + padH)));
        if (std >= iconThreshold()) return std;
        treeLayout.setIconLod(true); treeLayout.ensureLayout(treeModel.root);
        double lod = Math.min(iconThreshold() - 0.01, Math.min(availW / Math.max(1, treeLayout.totalWidth()), availH / Math.max(1, treeLayout.totalHeight() + padH)));
        return Math.max(minLodZoom, lod);
    }

    private void fitTree() {
        fitTree(0.25);
    }

    private void centerCamera() { fitTree(0.45); }

    private void fitTree(double minimumZoom) {
        autoFit = true;
        updateTreeViewport();
        double aw = Math.max(1, treeViewRight - treeViewLeft - 12);
        double ah = Math.max(1, treeViewBottom - treeContentTop - 8);
        treeZoom = computeFitZoom(aw, ah, 4, minimumZoom);
        var rb = treeLayout.boxFor(treeModel.root);
        double center = treeLayout.totalWidth() * treeZoom <= aw || rb == null
                ? treeLayout.totalWidth() / 2.0 : rb.connectorX();
        treePanX = (treeViewLeft + treeViewRight) / 2.0 - center * treeZoom;
        treePanY = treeContentTop + 4 + Math.max(0, (ah - treeLayout.totalHeight() * treeZoom) / 2.0);
        treeCameraInit = true;
    }

    // ── Branch / Material / Preference Updates ──────────────────

    private void selectTreeBranch(PlanTreeNode node, @Nullable ResourceLocation rid) {
        if (node == null || !RecipeCandidateRules.canSelect(node, rid)) return;
        ResourceLocation pk = PlanningPreferences.preferenceKey(node.key.stack(1));
        boolean isRoot = node.depth == 0;
        pendingCandidateSwitch = new PendingCandidateSwitch(node.key, selectedPath.snapshotBranch(node.key), recipeCandidatePanel.draftPreferences());
        if (rid == null || isRoot) selectedPath.clearBranch(node.key);
        else selectedPath.selectBranch(node.key, node.step == null ? 0 : Math.max(0, node.step.alternatives().indexOf(rid)), rid);
        Map<String, String> forced = exportForcedSelections();
        ResourceLocation rootRid = ResourceLocation.tryParse(plan.recipeId());
        if (isRoot && rid != null) { rootRid = rid; if (pk != null) forced.remove(pk.toString()); }
        else if (rid == null && pk != null) forced.remove(pk.toString());
        sendCraftPacket(rootRid, true, forced, currentRepeat);
    }

    private void cancelStockOnly(PlanTreeNode n, ResourceLocation fb) { selectTreeBranch(n, fb); }

    private void recipeExclusionChanged(PlanTreeNode n) {
        if (n == null) return;
        ResourceLocation pk = PlanningPreferences.preferenceKey(n.key.stack(1)), cur = n.step == null ? null : n.step.recipeId();
        pendingCandidateSwitch = new PendingCandidateSwitch(n.key, selectedPath.snapshotBranch(n.key), recipeCandidatePanel.draftPreferences());
        boolean cleared = cur != null && pendingCandidateSwitch.preferences().excludedRecipes().contains(cur.toString());
        if (cleared) selectedPath.clearBranch(n.key);
        Map<String, String> forced = exportForcedSelections();
        if (cleared && pk != null) forced.remove(pk.toString());
        sendCraftPacket(ResourceLocation.tryParse(plan.recipeId()), true, forced, currentRepeat);
    }

    private void forgetRecipePreference(PlanTreeNode n) {
        if (n == null) return;
        ResourceLocation pk = PlanningPreferences.preferenceKey(n.key.stack(1));
        pendingCandidateSwitch = new PendingCandidateSwitch(n.key, selectedPath.snapshotBranch(n.key), recipeCandidatePanel.draftPreferences());
        selectedPath.clearBranch(n.key);
        Map<String, String> forced = exportForcedSelections();
        if (pk != null) forced.remove(pk.toString());
        sendCraftPacket(ResourceLocation.tryParse(plan.recipeId()), true, forced, currentRepeat);
    }

    private void reopenPendingCandidates(List<Component> fail) {
        embersInferMode = plan.embersInferenceSelected();
        previewFeedback = fail.stream().filter(m -> !m.getString().isBlank()).findFirst().orElse(workspaceText("recalculate_failed"));
        showToast(previewFeedback, Color.ERROR);
        pendingCandidateSwitch = null; pendingMaterialChoice = null;
        if (detailsPanel != null) { detailsPanel.update(plan, executionPreview, treeModel.root, displayWarnings(plan)); detailsPanel.showPreviewFailure(fail); }
    }

    private void commitPendingCandidateSwitch() {
        if (pendingMaterialChoice != null) pendingMaterialChoice.commit(preferencesPath);
        if (pendingCandidateSwitch == null) return;
        var st = CraftingPlanPreferences.load(preferencesPath);
        var dr = pendingCandidateSwitch.preferences();
        if (CraftingPlanPreferences.save(preferencesPath, new CraftingPlanPreferences.Snapshot(st.outputDestination(), dr.recipeChoices(), st.ingredientChoices(), dr.excludedRecipes(), st.materialSources()))
                && !st.excludedRecipes().equals(dr.excludedRecipes())) ClientRecipeExclusions.invalidate();
    }

    private void rollbackPendingCandidateSwitch() {
        edits.failed();
        if (pendingMaterialChoice != null) pendingMaterialChoice.rollback(materialLocks);
        if (pendingCandidateSwitch != null) selectedPath.restoreBranch(pendingCandidateSwitch.key(), pendingCandidateSwitch.previous());
    }

    @Nullable private PlanTreeNode candidateNodeFor(PlanTreeNode n) {
        if (n == null) return null;
        if (n.step != null) { candidateStepHistory.put(n.key, n.step); return n; }
        PlanStep ret = candidateStepHistory.get(n.key);
        if (ret == null) return !n.containsCycle() && n.depth > 0 && PlanningPreferences.preferenceKey(n.key.stack(1)) != null ? n : null;
        PlanTreeNode cn = new PlanTreeNode(n.key, n.displayStack, n.amount, n.depth, ret, n.graphNodeId, n.demandRole);
        cn.productionAmount = n.productionAmount; cn.available = n.available; cn.needed = n.needed; cn.missingCount = n.missingCount;
        cn.cycle = n.cycle; cn.limited = n.limited; cn.lockedMaterial = n.lockedMaterial; cn.materialLockKey = n.materialLockKey;
        cn.materialOptions = n.materialOptions; cn.recipeOptions = n.recipeOptions; cn.ingredient = n.ingredient;
        return cn;
    }

    private void selectMaterial(PlanTreeNode n, ItemStack opt) {
        if (n.materialLockKey == null || responseRequests.calculating()) return;
        ResourceLocation rootR = ResourceLocation.tryParse(plan.recipeId());
        if (rootR == null) return;
        edits.stageMaterial(rootR, n.materialLockKey, materialLocks, preferredMaterials, opt);
        pendingMaterialChoice = new PendingMaterialChoice(materialLocks, n.materialLockKey, opt);
        detailsPanel.expectMaterial(opt);
        sendCraftPacket(rootR, true, exportForcedSelections(), currentRepeat);
    }

    private void loadStoredMaterialChoices() { preferredMaterials.clear(); preferredMaterials.putAll(CraftingPlanPreferences.load(preferencesPath).ingredientChoices()); }

    private Map<String, ItemStack> materialDisplayLocks() {
        if (preferredMaterials.isEmpty()) return materialLocks;
        Map<String, ItemStack> m = new LinkedHashMap<>(preferredMaterials); m.putAll(materialLocks); return m;
    }

    // ── Tree Hit Testing & Input ────────────────────────────────

    private boolean inTreeViewport(double sx, double sy) {
        return !materialView && !embersDetailsOpen && sx >= treeViewLeft && sx < treeViewRight && sy >= treeViewTop && sy < treeViewBottom;
    }

    @Nullable private PlanTreeNode nodeAt(double sx, double sy) {
        if (!inTreeViewport(sx, sy) || sy < treeContentTop) return null;
        int lx = (int) Math.round((sx - treePanX) / treeZoom), ly = (int) Math.round((sy - treePanY) / treeZoom);
        PlanTreeLayout.Box b = treeLayout.hitTest(lx, ly);
        if (b == null) return null;
        if (treeZoom < iconThreshold()) {
            int il = b.connectorX() - 17, it = b.y() + (b.h() - 34) / 2;
            if (lx < il || lx >= il + 34 || ly < it || ly >= it + 34) return null;
        }
        return b.node();
    }

    private void toggleCollapseSameKey(PlanTreeNode t) {
        if (t == treeModel.root || t.isLeaf()) return;
        PlanTreeLayout.Box before = treeLayout.boxFor(t);
        setExpandedForKey(treeModel.root, t.key, !t.expanded);
        treeLayout.markDirty();
        treeLayout.ensureLayout(treeModel.root);
        PlanTreeLayout.Box after = treeLayout.boxFor(t);
        if (before != null && after != null) {
            treePanX += (before.connectorX() - after.connectorX()) * treeZoom;
            treePanY += (before.bottom() - after.bottom()) * treeZoom;
        }
    }
    private static void setExpandedForKey(PlanTreeNode n, IngredientKey k, boolean exp) {
        if (n.key.equals(k) && !n.isLeaf()) n.expanded = exp;
        for (PlanTreeNode c : n.children) setExpandedForKey(c, k, exp);
    }
    private static boolean treeAllExpanded(PlanTreeNode n) {
        if (!n.isLeaf() && n.depth != 0 && !n.expanded) return false;
        for (PlanTreeNode c : n.children) if (!treeAllExpanded(c)) return false;
        return true;
    }
    private static void setAllExpanded(PlanTreeNode n, boolean exp) {
        if (!n.isLeaf() && (exp || n.depth != 0)) n.expanded = exp;
        for (PlanTreeNode c : n.children) setAllExpanded(c, exp);
    }

    @Nullable private PlanTreeNode foldIndicatorAt(double sx, double sy) {
        if (onlyMissingTree || !inTreeViewport(sx, sy) || sy < treeContentTop) return null;
        int lx = (int) Math.round((sx - treePanX) / treeZoom), ly = (int) Math.round((sy - treePanY) / treeZoom);
        boolean lod = treeZoom < iconThreshold();
        // The entire toggle target projects into the bottom 13 units of its own box.
        PlanTreeLayout.Box b = treeLayout.hitTest(lx, ly - 8);
        if (b == null || b.node().isLeaf() || b.node().depth == 0 || b.node().children.isEmpty()) return null;
        int cy = lod ? b.y() + (b.h() + PlanTreeLayout.ICON_LOD_SIZE) / 2 + 1 : b.bottom() + 1;
        return Math.abs(lx - b.connectorX()) <= 6 && Math.abs(ly - cy) <= 6 ? b.node() : null;
    }

    private double pointer(double position, boolean horizontal) {
        return graphics == null ? position / uiScale : graphics.pointer(position, horizontal);
    }

    @Override public boolean mouseScrolled(double mx, double my, double delta) {
        mx = pointer(mx, true); my = pointer(my, false);
        if (themeButton != null && themeButton.wheelScrolled(delta)) return true;
        if (popovers.isOpen()) { popovers.scroll(popoverView(), mx, my, delta); return true; }
        if (!materialView && !embersDetailsOpen && miniMap.contains(mx, my)) return true;
        Rect qa = workspace == null ? null : workspace.quantity();
        if (externalRequest == null && qa != null && qa.contains(mx, my)) {
            unfocusRepeatCountInput();
            int step = hasControlDown() ? 64 : hasShiftDown() ? 10 : 1;
            applyRepeatCountOffset(delta > 0 ? step : -step); return true;
        }
        if (!materialView && !embersDetailsOpen && workspaceSearch != null && workspaceSearch.isFocused() && treeSearch.scroll(mx, my, delta)) return true;
        if (detailsPanel != null && detailsPanel.mouseScrolled(mx, my, delta)) return true;
        if (workspace != null && workspace.content().contains(mx, my)) {
            if (materialView && !embersDetailsOpen) { materialTable.scroll(delta); return true; }
            if (embersDetailsOpen) { embersScroll.wheel(delta, 24); return true; }
        }
        if (inTreeViewport(mx, my)) { applyTreeZoom(treeZoom * (delta > 0 ? 1.12 : 1 / 1.12), mx, my); return true; }
        return true;
    }

    @Override public boolean mouseDragged(double mx, double my, int btn, double dx, double dy) {
        mx = pointer(mx, true); my = pointer(my, false); dx = pointer(dx, true); dy = pointer(dy, false);
        if (themeButton != null && themeButton.isWheelOpen()) return themeButton.wheelMouseDragged(mx, my, btn);
        if (detailsPanel != null && detailsPanel.dragScrollbar(my, btn)) return true;
        if (materialView && !embersDetailsOpen && materialTable.dragScrollbar(mx, my, btn)) return true;
        if (!materialView && !embersDetailsOpen && miniMap.drag(mx, my, this::centerMiniMap)) return true;
        if (draggingCanvas && btn == 0) {
            treePanX += mx - canvasX; treePanY += my - canvasY;
            canvasX = mx; canvasY = my; autoFit = false;
            return true;
        }
        if (treeMouseGesture.captures(btn)) {
            autoFit = false;
            var mv = treeMouseGesture.drag(mx, my, btn); treePanX += mv.deltaX(); treePanY += mv.deltaY(); return true;
        }
        return true;
    }

    @Override public boolean mouseClicked(double mx, double my, int btn) {
        mx = pointer(mx, true); my = pointer(my, false);
        if (treeHelpButton == null || !treeHelpButton.contains(mx, my)) treeHelpPinned = false;
        if (popovers.isOpen()) { popovers.click(popoverView(), font, mx, my, btn); return true; }
        if (themeButton != null && themeButton.mouseClicked(mx, my, btn)) return true;
        treeMouseGesture.cancel();
        if (treeSearch != null) {
            if (!materialView && !embersDetailsOpen && workspaceSearch != null && workspaceSearch.isFocused() && treeSearch.click(mx, my, btn)) return true;
            treeSearch.close();
        }
        if (btn == 0 && workspaceSearchBounds != null && workspaceSearchBounds.contains(mx, my)) {
            workspaceSearch.mouseClicked(mx, my, btn); workspaceSearch.setFocused(true);
            popovers.close(); unfocusRepeatCountInput(); detailsPanel.releaseFocus();
            if (!materialView && !embersDetailsOpen) treeSearch.show();
            return true;
        }
        if (workspaceSearch != null) workspaceSearch.setFocused(false);

        Rect ri = orderBar == null ? null : orderBar.input();
        boolean overIn = btn == 0 && ri != null && ri.contains(mx, my);
        if (!overIn) unfocusRepeatCountInput();
        else {
            detailsPanel.releaseFocus();
            if (repeatCountBox != null && repeatCountBox.isFocused()) repeatCountBox.mouseClicked(mx, my, btn);
            else focusRepeatCountInput();
            return true;
        }

        if (detailsPanel != null && !detailsPanel.contains(mx, my)) detailsPanel.releaseFocus();
        if (chrome != null && chrome.click(mx, my, btn)) return true;
        if (detailsPanel != null && detailsPanel.contains(mx, my)) { detailsPanel.mouseClicked(mx, my, btn); return true; }
        if (materialView && !embersDetailsOpen && materialTable.click(mx, my, btn)) return true;
        if (!materialView && !embersDetailsOpen && miniMap.click(mx, my, btn, this::centerMiniMap)) return true;

        if (!materialView && !embersDetailsOpen && treeModel != null) {
            PlanTreeNode fold = foldIndicatorAt(mx, my);
            if (fold != null) { if (btn == 0) toggleCollapseSameKey(fold); return true; }
            if (inTreeViewport(mx, my)) {
                if (treeMouseGesture.begin(mx, my, btn, nodeAt(mx, my))) return true;
                if (btn == 0) {
                    PlanTreeNode n = nodeAt(mx, my);
                    setFocused(null);
                    if (n != null) clickTreeNode(n, mx, my);
                    else { draggingCanvas = true; canvasX = mx; canvasY = my; }
                }
                return true;
            }
        }
        if (btn == 0 && embersDetailsOpen && showEmbersModeToggle && workspace.content().contains(mx, my)) {
            if (embersCalcBtn.contains(mx, my)) { if (embersInferMode) { edits.embers(); embersInferMode = false; schedulePlanRefresh(); } return true; }
            if (embersInferBtn.contains(mx, my)) { if (!embersInferMode) { edits.embers(); embersInferMode = true; schedulePlanRefresh(); } return true; }
        }
        return super.mouseClicked(mx, my, btn);
    }

    @Override public boolean mouseReleased(double mx, double my, int btn) {
        mx = pointer(mx, true); my = pointer(my, false);
        if (detailsPanel != null && btn == 0) detailsPanel.releaseScrollbar();
        if (materialTable != null && btn == 0) materialTable.releaseScrollbar();
        if (themeButton != null && themeButton.isWheelOpen()) return themeButton.wheelMouseReleased(btn);
        draggingCanvas = false;
        miniMap.release();
        if (treeMouseGesture.captures(btn)) {
            PlanTreeNode sel = treeMouseGesture.release(mx, my, btn, detailsPanel != null && detailsPanel.contains(mx, my) ? null : nodeAt(mx, my));
            if (sel != null && sel.step != null && !PlanRecipeLookup.open(sel, false))
                openRecipeInJei(sel.step.recipeId());
            return true;
        }
        return super.mouseReleased(mx, my, btn);
    }

    @Override public boolean keyPressed(int key, int scan, int mods) {
        boolean enter = key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER;
        boolean spaceConfirm = key == GLFW.GLFW_KEY_SPACE && confirmButton != null && confirmButton.isFocused();
        if (heldConfirmationKeys.contains(key)) return true;
        if (enter || spaceConfirm) heldConfirmationKeys.add(key);
        if (themeButton != null && themeButton.wheelKeyPressed(key, scan, mods)) return true;
        if (popovers.isOpen() && popovers.keyPressed(key, popoverView())) return true;
        if (workspaceSearch != null && workspaceSearch.isFocused()) {
            if (key == GLFW.GLFW_KEY_ESCAPE) { treeSearch.close(); workspaceSearch.setFocused(false); return true; }
            if (!materialView && !embersDetailsOpen && treeSearch.keyPressed(key)) return true;
            if (materialView && (enter || key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN)
                    && materialTable.keyPressed(key, true)) { workspaceSearch.setFocused(false); return true; }
            if (!enter) workspaceSearch.keyPressed(key, scan, mods);
            return true;
        }
        if (repeatCountBox != null && repeatCountBox.isFocused()) {
            if (enter) { unfocusRepeatCountInput(true); return true; }
            if (key == GLFW.GLFW_KEY_ESCAPE) { unfocusRepeatCountInput(false); return true; }
            return super.keyPressed(key, scan, mods);
        }
        if (!materialView && !embersDetailsOpen && !detailsPanel.editingSearch()
                && key == GLFW.GLFW_KEY_SLASH && (mods & GLFW.GLFW_MOD_SHIFT) != 0) {
            toggleTreeHelp();
            return true;
        }
        if (treeHelpPinned) {
            treeHelpPinned = false;
            if (key == GLFW.GLFW_KEY_ESCAPE) return true;
        }
        if ((mods & GLFW.GLFW_MOD_CONTROL) != 0 && key == GLFW.GLFW_KEY_0 && !materialView && !embersDetailsOpen) {
            if (treeModel != null) fitTree(); return true;
        }
        boolean control = (mods & GLFW.GLFW_MOD_CONTROL) != 0;
        if (control && (detailsPanel == null || !detailsPanel.editingSearch()) && (key == GLFW.GLFW_KEY_Z || key == GLFW.GLFW_KEY_Y)) {
            replayEdit(key == GLFW.GLFW_KEY_Y || (mods & GLFW.GLFW_MOD_SHIFT) != 0);
            return true;
        }
        if (detailsPanel != null && detailsPanel.keyPressed(key, scan, mods)) return true;
        if (!embersDetailsOpen && ((key == GLFW.GLFW_KEY_F && control) || key == GLFW.GLFW_KEY_SLASH)) {
            suppressSlash = key == GLFW.GLFW_KEY_SLASH;
            focusSearch();
            return true;
        }
        if (key == GLFW.GLFW_KEY_F5) { refreshPlan(); return true; }
        if (!control && (key == GLFW.GLFW_KEY_R || key == GLFW.GLFW_KEY_U) && lookupItem(key == GLFW.GLFW_KEY_U)) return true;
        if (materialView && !embersDetailsOpen && materialTable.keyPressed(key)) return true;
        if (!materialView && !embersDetailsOpen && miniMap.keyPressed(key, mouseX, mouseY, this::centerMiniMap)) return true;
        if (key == GLFW.GLFW_KEY_ESCAPE && (materialView ? materialTable.isOnlyMissing() : onlyMissingTree)) {
            toggleShortage(); return true;
        }
        if (enter || spaceConfirm) { onConfirm(); return true; }
        return super.keyPressed(key, scan, mods);
    }

    @Override public boolean keyReleased(int key, int scan, int mods) { if (key == GLFW.GLFW_KEY_SLASH) suppressSlash = false; heldConfirmationKeys.remove(key); return super.keyReleased(key, scan, mods); }

    @Override public boolean charTyped(char ch, int mods) {
        if (suppressSlash && ch == '/') { suppressSlash = false; return true; }
        if (popovers.isOpen()) return true;
        if (themeButton != null && themeButton.wheelCharTyped(ch, mods)) return true;
        if (workspaceSearch != null && workspaceSearch.isFocused()) return workspaceSearch.charTyped(ch, mods);
        if (detailsPanel != null && detailsPanel.charTyped(ch, mods)) return true;
        return super.charTyped(ch, mods);
    }

    @Override public void onFilesDrop(List<Path> paths) { if (themeButton == null || !themeButton.wheelFilesDrop(paths)) super.onFilesDrop(paths); }

    // ── Deferred Tooltip & Utilities ────────────────────────────

    private void renderDeferredTooltip(GuiGraphics g, Font font) {
        if (!hoveredStepWarnings.isEmpty()) {
            g.renderComponentTooltip(font, hoveredStepWarnings, hoveredTooltipX, hoveredTooltipY);
            hoveredStepWarnings = List.of(); return;
        }
        if (hoveredRecipePreviewId != null) {
            ResourceLocation rid = hoveredRecipePreviewId; PlanTreeNode pn = hoveredRecipePreviewNode;
            hoveredRecipePreviewId = null; hoveredRecipePreviewNode = null;
            if (recipePreview.renderRecipeTooltip(g, font, rid, hoveredTooltipX, hoveredTooltipY, canvasWidth, canvasHeight, mouseX, mouseY)) return;
            if (pn != null && !pn.displayStack.isEmpty()) {
                hoveredItemForTooltip = pn.lockedMaterial != null ? pn.lockedMaterial : pn.displayStack;
                hoveredTooltipAvail = pn.available; hoveredTooltipNeeded = pn.needed > 0 ? pn.needed : pn.amount;
                hoveredTooltipReference = pn.referenceOnly;
            }
        }
        if (hoveredItemForTooltip.isEmpty()) return;
        List<Component> lines = new ArrayList<>(hoveredItemForTooltip.getTooltipLines(minecraft.player,
                minecraft.options.advancedItemTooltips ? TooltipFlag.Default.ADVANCED : TooltipFlag.Default.NORMAL));
        String unit = FluidTokenItem.isToken(hoveredItemForTooltip) ? " mB" : "";
        PlanResponse.Availability av = plan.availability(hoveredItemForTooltip);
        if (hoveredTooltipIsRoot) {
            lines.add(Component.translatable("rsi.plan.tooltip.target_summary", PlanRenderEngine.formatCompact(hoveredTooltipNeeded) + unit,
                    PlanRenderEngine.formatCompact(hoveredTooltipAvail) + unit).withStyle(ChatFormatting.AQUA));
            lines.add(PlanTooltips.hint("rsi.plan.tooltip.target_click"));
            hoveredTooltipIsRoot = false;
        } else if (av != null && av.missingCount() > 0) {
            lines.add(Component.translatable("rsi.plan.workspace.tt_missing", PlanRenderEngine.formatCompact(av.missingCount()) + unit,
                    PlanRenderEngine.formatCompact(hoveredTooltipAvail) + unit).withStyle(ChatFormatting.RED));
        } else {
            int col = (hoveredTooltipAvail >= hoveredTooltipNeeded ? Color.READY : hoveredTooltipAvail > 0 ? Color.WARNING : Color.ERROR).value();
            lines.add(Component.translatable("rsi.plan.tooltip.stock_vs_need", PlanRenderEngine.formatCompact(hoveredTooltipAvail) + unit,
                    PlanRenderEngine.formatCompact(hoveredTooltipNeeded) + unit).withStyle(s -> s.withColor(col)));
        }
        if (hoveredTooltipReference) { lines.add(Component.translatable("rsi.plan.tooltip.reference_only").withStyle(ChatFormatting.GRAY)); hoveredTooltipReference = false; }
        if (av != null && !av.isEnough() && av.missingCount() == 0) lines.add(Component.translatable("rsi.plan.workspace.unconfirmed_source").withStyle(ChatFormatting.GOLD));
        if (av != null) planExtensions.notes(hoveredItemForTooltip).forEach(n -> {
            if (!n.note().isBlank()) lines.add(Component.literal(n.note()));
            n.tooltipLines().forEach(l -> lines.add(Component.literal(l)));
        });
        g.renderComponentTooltip(font, lines, hoveredTooltipX, hoveredTooltipY);
        hoveredItemForTooltip = ItemStack.EMPTY;
    }

    private static List<Component> displayWarnings(PlanResponse p) {
        LinkedHashSet<Component> w = new LinkedHashSet<>();
        if (p.modWarnings() != null) w.addAll(p.modWarnings());
        for (var d : p.diagnostics()) if (d.severity() != IntegrationDiagnostic.Severity.INFO) w.add(d.clientMessage());
        return List.copyOf(w);
    }

    private static Component storageTargetLabel(StorageNetworkDescriptor d) {
        String name = d.displayName(), be = d.reference().backendId().value(), nid = d.reference().networkId();
        if ("refinedstorage".equals(be) && (name.startsWith("v1|") || name.equals(nid))) return Component.translatable("rsi.plan.output.rs_target");
        if ("beyonddimensions".equals(be) && name.equals(nid)) return Component.translatable("rsi.plan.output.bd_target", nid);
        return Component.literal(name);
    }

    private static boolean hasStorageBackend() { return ModList.get().isLoaded("refinedstorage") || ModList.get().isLoaded("beyonddimensions"); }
    private static boolean embersCalcEnabled() {
        return ClientSyncedConfig.isSynced() ? ClientSyncedConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE
                : RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE);
    }
    private static int repeatCountLimit() { return ClientSyncedConfig.repeatCountMax(); }
    private static int clampRepeatCount(long req) { return (int) Math.max(1L, Math.min(req, repeatCountLimit())); }
    private static Component workspaceText(String key, Object... args) { return Component.translatable("rsi.plan.workspace." + key, args); }
    @Override public boolean isPauseScreen() { return false; }
}

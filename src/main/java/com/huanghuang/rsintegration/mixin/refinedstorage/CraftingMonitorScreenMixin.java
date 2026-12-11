package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.client.MachineManagementScreen;
import com.huanghuang.rsintegration.crafting.monitor.MonitorDiagnostics;
import com.huanghuang.rsintegration.crafting.monitor.MonitorLayout;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialCell;
import com.huanghuang.rsintegration.crafting.monitor.MonitorPanel;
import com.huanghuang.rsintegration.crafting.monitor.MonitorTaskView;
import com.huanghuang.rsintegration.crafting.plan.client.CraftingPlanScreen;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.crafting.plan.client.PlanningTasksScreen;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.mods.rs.monitor.MonitorMenuAccess;
import com.huanghuang.rsintegration.mods.rs.monitor.MonitorNavigationAccess;
import com.huanghuang.rsintegration.mods.rs.monitor.MonitorScopeState;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorClient;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorNavigationClient;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorViewAdapter;
import com.huanghuang.rsintegration.mods.rs.monitor.RsiMonitorTask;
import com.refinedmods.refinedstorage.api.autocrafting.craftingmonitor.ICraftingMonitorElement;
import com.refinedmods.refinedstorage.api.network.grid.IGridTab;
import com.refinedmods.refinedstorage.api.render.IElementDrawers;
import com.refinedmods.refinedstorage.blockentity.craftingmonitor.ICraftingMonitor;
import com.refinedmods.refinedstorage.container.CraftingMonitorContainerMenu;
import com.refinedmods.refinedstorage.screen.BaseScreen;
import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import com.refinedmods.refinedstorage.screen.widget.ScrollbarWidget;
import com.refinedmods.refinedstorage.screen.widget.TabListWidget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.GlobalPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Mixin(value = CraftingMonitorScreen.class, remap = false)
public abstract class CraftingMonitorScreenMixin extends BaseScreen<CraftingMonitorContainerMenu>
        implements PlanScreenHost, MonitorNavigationAccess {
    @Shadow private List<IGridTab> tasks;
    @Shadow @Final private ICraftingMonitor craftingMonitor;
    @Shadow private Button cancelButton;
    @Shadow private Button cancelAllButton;
    @Shadow private IGridTab getCurrentTab() { throw new AssertionError(); }
    @Shadow private void updateScrollbar() { throw new AssertionError(); }
    @Shadow @Final @Mutable private ScrollbarWidget scrollbar;
    @Shadow @Final private IElementDrawers drawers;

    @Unique private List<IGridTab> rsi$nativeTasks = List.of();
    @Unique private final Map<UUID, RsiMonitorTask> rsi$tasks = new HashMap<>();
    @Unique private Screen rsi$page;
    @Unique private MonitorPanel rsi$panel;
    @Unique private MonitorLayout rsi$layout;
    @Unique private MonitorScopeState.Scope rsi$lastScope;
    @Unique private long rsi$submittedRequest;
    @Unique private UUID rsi$pendingSelection;
    @Unique private UUID rsi$autoSelected;
    @Unique private GlobalPos rsi$returnTerminal;
    @Unique private List<IGridTab> rsi$presentedTasks = List.of();
    @Unique private List<MonitorTaskView> rsi$taskViews = List.of();
    @Unique private List<ICraftingMonitorElement> rsi$lastElements = List.of();
    @Unique private List<MonitorMaterialCell> rsi$cells = List.of();
    @Unique private float rsi$partialTick;

    protected CraftingMonitorScreenMixin(CraftingMonitorContainerMenu menu, int width, int height,
                                         Inventory inventory, Component title) {
        super(menu, width, height, inventory, title);
    }

    /** BaseScreen 在计算居中位置前调用此钩子；统一单窗体尺寸，窄视口原地切换材料/步骤。 */
    @Override
    protected void onPreInit() {
        rsi$layout = MonitorLayout.forViewport(width, height);
        imageWidth = rsi$layout.width();
        imageHeight = rsi$layout.height();
    }

    @Unique
    private boolean rsi$detailsReplaceGrid() {
        return rsi$panel != null && rsi$panel.detailsReplaceGrid();
    }

    @Unique
    private CraftingMonitorScreen rsi$screen() { return (CraftingMonitorScreen) (Object) this; }

    @Unique
    private MonitorScopeState.Scope rsi$scope() {
        return rsi$screen().getMenu() instanceof MonitorMenuAccess access ? access.rsi$monitorScope().current() : null;
    }

    @ModifyVariable(method = "setTasks", at = @At("HEAD"), argsOnly = true, require = 1)
    private List<IGridTab> rsi$mergeNativeUpdate(List<IGridTab> incoming) {
        rsi$nativeTasks = List.copyOf(incoming);
        return rsi$mergedTasks();
    }

    @Unique
    private List<IGridTab> rsi$mergedTasks() {
        var scope = rsi$scope();
        List<UUID> ids = scope == null ? List.of() : scope.crafts();
        rsi$tasks.keySet().retainAll(ids);
        var merged = new ArrayList<>(rsi$nativeTasks);
        for (UUID id : ids) {
            var snapshot = CraftProgressTracker.get(id);
            if (snapshot == null) continue;
            RsiMonitorTask task = rsi$tasks.get(id);
            CraftMaterialView materials = getMenu() instanceof MonitorMenuAccess access
                    ? access.rsi$monitorScope().materials().view(id) : CraftMaterialView.EMPTY;
            if (task == null || !task.snapshot().equals(snapshot) || task.materials() != materials) {
                task = new RsiMonitorTask(CraftProgressTracker.target(id), snapshot, materials);
                rsi$tasks.put(id, task);
            }
            merged.add(task);
        }
        return merged;
    }

    @ModifyVariable(method = "onPostInit", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 1)
    private int rsi$centerMonitorWithTaskList(int x) {
        leftPos = rsi$layout.mainLeft(width);
        return leftPos;
    }

    @Inject(method = "onPostInit", at = @At("TAIL"), require = 1)
    private void rsi$addPlans(int x, int y, CallbackInfo ci) {
        // 调整窗口或 GUI 比例会再次初始化，不能清掉已经记录的原终端。
        if (rsi$returnTerminal == null) rsi$returnTerminal = RsMonitorNavigationClient.consumePendingTerminal();
        int gridOffset = rsi$panel == null ? 0 : scrollbar.getOffset();
        scrollbar = new ScrollbarWidget(rsi$screen(), rsi$layout.gridScrollbarX(),
                rsi$layout.gridY(), MonitorLayout.GRID_BAR_WIDTH, rsi$layout.gridScrollbarHeight());
        updateScrollbar();
        scrollbar.setOffset(Math.min(gridOffset, rsi$layout.maxGridOffset(rsi$screen().getElements().size())));

        // 保留原生取消按钮回调，位置由共享面板决定。
        Button nativeCancel = cancelButton;
        Button nativeCancelAll = cancelAllButton;
        removeWidget(nativeCancel);
        removeWidget(nativeCancelAll);

        MonitorPanel.Callbacks callbacks = new MonitorPanel.Callbacks(
                this::rsi$showPlans,
                this::rsi$canOpenPlans,
                PlanningTasksScreen::taskCount,
                PlanningTasksScreen::hasAttentionPlans,
                () -> rsi$setPlanPage(new MachineManagementScreen(null, MachineManagementScreen.View.ALL_BOUND, this)),
                MachineManagementScreen::boundMachineCount,
                MachineManagementScreen::hasBlockedMachine,
                () -> RsMonitorNavigationClient.returnToTerminal(getMenu(), this),
                this::onClose,
                this::rsi$openDiagnostics,
                nativeCancel::onPress,
                nativeCancelAll::onPress,
                () -> rsi$nativeTasks.size());

        rsi$panel = new MonitorPanel(rsi$layout, x, y, width, height, this::addRenderableWidget, id -> {
            rsi$autoSelected = null;
            if (RsMonitorClient.select(craftingMonitor, id)) {
                scrollbar.setOffset(0);
                updateScrollbar();
            }
            rsi$refreshPanel();
        }, row -> scrollbar.setOffset(Math.min(row, rsi$layout.maxGridOffset(rsi$cells.size()))),
                rsi$panel == null ? null : rsi$panel.viewState(), true, callbacks);
        cancelButton = rsi$panel.cancelSelectedButton();
        cancelAllButton = rsi$panel.cancelAllNativeButton();

        if (rsi$page != null) rsi$page.init(Minecraft.getInstance(), rsi$screen().width, rsi$screen().height);
        rsi$refreshPanel();
        // 原生红石等剩余侧栏按钮放在统一主窗体右侧外沿，不与内嵌导航冲突。
        for (var side : getSideButtons()) side.setX(rsi$layout.nativeSideButtonX(width));
    }

    @Inject(method = "updateScrollbar", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$updateMaterialScrollbar(CallbackInfo ci) {
        if (rsi$layout == null || scrollbar == null) return;
        int maximum = rsi$layout.maxGridOffset(rsi$screen().getElements().size());
        scrollbar.setEnabled(maximum > 0);
        scrollbar.setMaxOffset(maximum);
        ci.cancel();
    }

    @Inject(method = "tick", at = @At("TAIL"), require = 1)
    private void rsi$refreshTasks(int x, int y, CallbackInfo ci) {
        var scope = rsi$scope();
        if (rsi$lastScope != null && (scope == null || !Objects.equals(scope.network(), rsi$lastScope.network()))) {
            rsi$setPlanPage(null);
            rsi$pendingSelection = null;
        }
        rsi$lastScope = scope;
        List<IGridTab> merged = rsi$mergedTasks();
        if (!tasks.equals(merged)) tasks = merged;
        if (craftingMonitor.isActiveOnClient() && !tasks.isEmpty()) {
            // RS 原生 getCurrentTab() 在 tabSelected 为空或过期时会静默回退到 tasks.get(0)，
            // 必须把实际选中的任务同步回服务端，否则服务端不知道选中了哪个任务而不会下发材料清单。
            var current = getCurrentTab();
            UUID desired = current == null ? RsMonitorViewAdapter.id(tasks.get(0)) : RsMonitorViewAdapter.id(current);
            if (craftingMonitor.getTabSelected().filter(desired::equals).isPresent()) {
                rsi$autoSelected = null;
            } else if (!desired.equals(rsi$autoSelected)) {
                rsi$autoSelected = desired;
                if (RsMonitorClient.select(craftingMonitor, desired)) scrollbar.setOffset(0);
            }
        } else {
            rsi$autoSelected = null;
        }
        if (rsi$pendingSelection != null && rsi$tasks.containsKey(rsi$pendingSelection)) {
            rsi$autoSelected = null;
            if (RsMonitorClient.select(craftingMonitor, rsi$pendingSelection)) scrollbar.setOffset(0);
            rsi$pendingSelection = null;
        }
        if (rsi$page != null) {
            rsi$refreshTaskViews(craftingMonitor.isActiveOnClient());
            rsi$page.tick();
        } else {
            if (rsi$panel != null) rsi$panel.tick();
            rsi$refreshPanel();
        }
    }

    @Unique
    private void rsi$refreshTaskViews(boolean active) {
        var visibleTasks = active ? tasks : List.<IGridTab>of();
        if (visibleTasks != rsi$presentedTasks) {
            rsi$presentedTasks = visibleTasks;
            rsi$taskViews = visibleTasks.stream().map(entry -> RsMonitorViewAdapter.task(entry, drawers)).toList();
        }
    }

    @Unique
    private void rsi$refreshPanel() {
        if (rsi$panel == null) return;
        boolean active = craftingMonitor.isActiveOnClient();
        var task = active ? getCurrentTab() : null;
        boolean canCancelAll = active && !rsi$nativeTasks.isEmpty();
        boolean canCancelSelected = task != null && (!(task instanceof RsiMonitorTask rsi)
                || !rsi.snapshot().isTerminal() && rsi.snapshot().result() != CraftProgressSnapshot.Result.STOPPING);
        boolean hasFailure = task instanceof RsiMonitorTask rsi
                && rsi.snapshot().result() == CraftProgressSnapshot.Result.FAILED
                && CraftProgressTracker.hasFailure(rsi.craftId());

        rsi$refreshTaskViews(active);
        var selected = task == null ? null : RsMonitorViewAdapter.id(task);
        rsi$panel.updateTasks(rsi$taskViews, selected, active);
        var elements = rsi$screen().getElements();
        if (elements != rsi$lastElements) {
            rsi$lastElements = elements;
            rsi$cells = elements.stream().map(element -> RsMonitorViewAdapter.cell(element, drawers)).toList();
        }
        int offset = Math.min(scrollbar.getOffset(), rsi$layout.maxGridOffset(elements.size()));
        scrollbar.setOffset(offset);
        rsi$panel.updateSelection(task, selected, task instanceof RsiMonitorTask rsi ? rsi.execution() : null,
                () -> RsMonitorViewAdapter.steps(elements), rsi$cells,
                canCancelSelected, canCancelAll, hasFailure);
    }

    @Unique
    private void rsi$openDiagnostics() {
        if (!(getCurrentTab() instanceof RsiMonitorTask rsi)) return;
        Screen failure = com.huanghuang.rsintegration.crafting.progress.client.CraftFailureScreen.create(null, rsi.craftId(), () -> rsi$setPlanPage(null));
        if (failure != null) rsi$setPlanPage(failure);
    }

    @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$renderMonitorPanel(GuiGraphics graphics, int x, int y, int mouseX, int mouseY, CallbackInfo ci) {
        ci.cancel();
        if (rsi$panel != null) rsi$panel.renderBackground(graphics, mouseX, mouseY, scrollbar.getOffset(),
                rsi$partialTick, drawers.getFluidDrawer()::draw);
    }

    @Inject(method = {"mouseScrolled", "m_6050_"}, at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$scrollSteps(double mouseX, double mouseY, double delta, CallbackInfoReturnable<Boolean> cir) {
        if (rsi$panel != null && rsi$panel.mouseScrolled(mouseX, mouseY, delta)) cir.setReturnValue(true);
        else if (rsi$layout != null && (rsi$detailsReplaceGrid()
                || !rsi$layout.overGrid(mouseX - leftPos, mouseY - topPos))) {
            cir.setReturnValue(super.mouseScrolled(mouseX, mouseY, delta));
        } else if (rsi$layout != null && delta != 0 && scrollbar.isEnabled()) {
            int maximum = rsi$layout.maxGridOffset(rsi$cells.size());
            scrollbar.setOffset(Math.max(0, Math.min(maximum, scrollbar.getOffset() + (delta > 0 ? -1 : 1))));
            cir.setReturnValue(true);
        }
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if (rsi$panel != null && rsi$panel.mouseDragged(mouseX, mouseY, button, dx, dy)) return true;
        return super.mouseDragged(mouseX, mouseY, button, dx, dy);
    }

    @Inject(method = {"mouseReleased", "m_6348_"}, at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$releaseLists(double mouseX, double mouseY, int button, CallbackInfoReturnable<Boolean> cir) {
        if (rsi$panel != null && rsi$panel.mouseReleased(mouseX, mouseY, button)) {
            setDragging(false);
            cir.setReturnValue(true);
        }
    }

    // 纵向列表完全替代顶部标签，包括隐藏标签的点击、提示和翻页按钮。
    @Redirect(method = "onPostInit", at = @At(value = "INVOKE", target =
            "Lcom/refinedmods/refinedstorage/screen/widget/TabListWidget;init(I)V"), require = 1)
    private void rsi$skipTopTabsInit(TabListWidget<?> widget, int width) {}

    @Redirect(method = "tick", at = @At(value = "INVOKE", target =
            "Lcom/refinedmods/refinedstorage/screen/widget/TabListWidget;update()V"), require = 1)
    private void rsi$skipTopTabsUpdate(TabListWidget<?> widget) {}

    @Redirect(method = {"mouseClicked", "m_6375_"}, at = @At(value = "INVOKE", target =
            "Lcom/refinedmods/refinedstorage/screen/widget/TabListWidget;mouseClicked()Z"), require = 1)
    private boolean rsi$skipTopTabsClick(TabListWidget<?> widget) { return false; }

    @Inject(method = {"mouseClicked", "m_6375_"}, at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$selectStep(double mouseX, double mouseY, int button, CallbackInfoReturnable<Boolean> cir) {
        if (rsi$panel != null && rsi$panel.mouseClicked(mouseX, mouseY, button)) cir.setReturnValue(true);
        else if (rsi$detailsReplaceGrid()) {
            cir.setReturnValue(super.mouseClicked(mouseX, mouseY, button));
        }
    }

    @Inject(method = "renderForeground", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$renderMaterials(GuiGraphics graphics, int mouseX, int mouseY, CallbackInfo ci) {
        ci.cancel();
        if (rsi$panel == null) return;
        rsi$panel.renderContent(graphics, font, scrollbar.getOffset(), leftPos, topPos);
        rsi$panel.renderTooltip(graphics, font, mouseX + leftPos, mouseY + topPos, scrollbar.getOffset(), leftPos, topPos);
    }

    @Inject(method = "lambda$onPostInit$3", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$cancelSelected(Button button, CallbackInfo ci) {
        if (getCurrentTab() instanceof RsiMonitorTask task) {
            ci.cancel();
            RsMonitorClient.cancel(rsi$screen().getMenu(), task.craftId());
        }
    }

    @Unique
    private void rsi$showPlans() {
        var scope = rsi$scope();
        if (scope == null || scope.network() == null) return;
        rsi$setPlanPage(new PlanningTasksScreen(scope.network(), request -> {
            var plan = PlanBackgroundClient.completedPlans().get(request);
            if (plan != null) rsi$setPlanPage(new CraftingPlanScreen(plan, request, null, this::rsi$showPlans));
        }, this));
    }

    @Override public Screen rsi$planPage() { return rsi$page; }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        rsi$partialTick = partialTick;
        boolean wheel = rsi$panel != null && rsi$panel.wheelOpen();
        super.render(graphics, wheel ? -10000 : mouseX, wheel ? -10000 : mouseY, partialTick);
        if (rsi$panel != null) rsi$panel.renderWheel(graphics, font, width, height, mouseX, mouseY);
    }

    @Override
    public void renderBackground(GuiGraphics graphics) {
        if (rsi$panel == null && !CraftingUiTheme.current().isGlass()) super.renderBackground(graphics);
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        return rsi$panel != null && rsi$panel.keyPressed(key, scan, modifiers) || super.keyPressed(key, scan, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        return rsi$panel != null && rsi$panel.charTyped(character, modifiers) || super.charTyped(character, modifiers);
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (rsi$page != null) {
            rsi$page.onFilesDrop(paths);
            return;
        }
        if (rsi$panel != null && rsi$panel.onFilesDrop(paths)) return;
        super.onFilesDrop(paths);
    }

    @Override public GlobalPos rsi$returnTerminal() { return rsi$returnTerminal; }
    @Override public void rsi$returnTerminal(@Nullable GlobalPos terminal) { rsi$returnTerminal = terminal; }

    @Override
    public boolean rsi$canOpenPlans() {
        var scope = rsi$scope();
        return scope != null && scope.network() != null;
    }

    @Override public void rsi$openPlans() { rsi$showPlans(); }

    @Override public int rsi$monitorTaskCount() { return rsi$taskViews.size(); }

    @Override public boolean rsi$monitorNeedsAttention() {
        return rsi$taskViews.stream().anyMatch(task -> task.diagnosis() == MonitorDiagnostics.Kind.ATTENTION);
    }

    @Override
    public void rsi$setPlanPage(@Nullable Screen page) {
        if (rsi$page != null) rsi$page.removed();
        rsi$page = page;
        if (page != null) page.init(Minecraft.getInstance(), rsi$screen().width, rsi$screen().height);
    }

    @Override public void rsi$planSubmitted(long requestId) { rsi$submittedRequest = requestId; }

    @Override
    public void rsi$planAccepted(long requestId, UUID craftId) {
        if (requestId <= 0L || requestId != rsi$submittedRequest) return;
        rsi$submittedRequest = 0L;
        // 用户已经切到另一份计划时不抢页面。
        if (rsi$page instanceof CraftingPlanScreen plan && plan.activeRequestId() != requestId) return;
        if (rsi$page instanceof PlanningTasksScreen || rsi$page instanceof CraftingPlanScreen) rsi$setPlanPage(null);
        rsi$pendingSelection = craftId;
    }
}

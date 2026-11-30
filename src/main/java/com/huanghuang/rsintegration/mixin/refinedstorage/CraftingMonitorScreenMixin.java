package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.crafting.plan.CraftingPlanScreen;
import com.huanghuang.rsintegration.client.gui.CraftingGlassBackground;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.client.gui.ScrollBarStyle;
import com.huanghuang.rsintegration.crafting.plan.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.plan.PlanScreenHost;
import com.huanghuang.rsintegration.mods.rs.monitor.MonitorNavigationAccess;
import com.huanghuang.rsintegration.crafting.MachineManagementScreen;
import com.huanghuang.rsintegration.crafting.planning.PlanningTasksScreen;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.CraftMaterialView;
import com.huanghuang.rsintegration.mods.rs.monitor.MonitorMenuAccess;
import com.huanghuang.rsintegration.mods.rs.monitor.MonitorPlansButton;
import com.huanghuang.rsintegration.mods.rs.monitor.MonitorMachinesButton;
import com.huanghuang.rsintegration.mods.rs.monitor.MonitorDetailsButton;
import com.huanghuang.rsintegration.crafting.monitor.MonitorPanel;
import com.huanghuang.rsintegration.crafting.monitor.MonitorTaskView;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialCell;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorViewAdapter;
import com.huanghuang.rsintegration.mods.rs.monitor.MonitorScopeState;
import com.huanghuang.rsintegration.mods.rs.monitor.RsiMonitorTask;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorClient;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorNavigationClient;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorReturnButton;
import com.refinedmods.refinedstorage.api.network.grid.IGridTab;
import com.refinedmods.refinedstorage.api.autocrafting.craftingmonitor.ICraftingMonitorElement;
import com.refinedmods.refinedstorage.blockentity.craftingmonitor.ICraftingMonitor;
import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import com.refinedmods.refinedstorage.screen.BaseScreen;
import com.refinedmods.refinedstorage.api.render.IElementDrawers;
import com.refinedmods.refinedstorage.container.CraftingMonitorContainerMenu;
import com.refinedmods.refinedstorage.screen.widget.ScrollbarWidget;
import com.refinedmods.refinedstorage.screen.widget.TabListWidget;
import net.minecraft.client.Minecraft;
import net.minecraft.core.GlobalPos;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import com.huanghuang.rsintegration.crafting.monitor.MonitorLayout;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import javax.annotation.Nullable;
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
    @Unique private MonitorPlansButton rsi$plansButton;
    @Unique private Button rsi$plansAction;
    @Unique private MonitorPanel rsi$panel;
    @Unique private MonitorLayout rsi$layout;
    @Unique private MonitorScopeState.Scope rsi$lastScope;
    @Unique private long rsi$submittedRequest;
    @Unique private UUID rsi$pendingSelection;
    @Unique private GlobalPos rsi$returnTerminal;
    @Unique private List<IGridTab> rsi$presentedTasks = List.of();
    @Unique private List<MonitorTaskView> rsi$taskViews = List.of();
    @Unique private List<ICraftingMonitorElement> rsi$lastElements = List.of();
    @Unique private List<MonitorMaterialCell> rsi$cells = List.of();

    protected CraftingMonitorScreenMixin(CraftingMonitorContainerMenu menu, int width, int height,
                                         Inventory inventory, Component title) {
        super(menu, width, height, inventory, title);
    }

    /** BaseScreen 在计算居中位置前调用此钩子。窄窗口保留原宽度，用侧按钮切换详情。 */
    @Override protected void onPreInit() {
        rsi$layout = MonitorLayout.forViewport(width, height);
        imageWidth = rsi$layout.width();
        imageHeight = rsi$layout.height();
    }

    @Unique private boolean rsi$detailsReplaceGrid() {
        return rsi$panel != null && rsi$panel.detailsReplaceGrid();
    }

    @Unique private CraftingMonitorScreen rsi$screen() { return (CraftingMonitorScreen) (Object) this; }
    @Unique private MonitorScopeState.Scope rsi$scope() {
        return rsi$screen().getMenu() instanceof MonitorMenuAccess access ? access.rsi$monitorScope().current() : null;
    }

    @ModifyVariable(method = "setTasks", at = @At("HEAD"), argsOnly = true, require = 1)
    private List<IGridTab> rsi$mergeNativeUpdate(List<IGridTab> incoming) {
        rsi$nativeTasks = List.copyOf(incoming);
        return rsi$mergedTasks();
    }

    @Unique private List<IGridTab> rsi$mergedTasks() {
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
        addSideButton(new RsMonitorReturnButton(rsi$screen(), getMenu(), this));
        int gridOffset = rsi$panel == null ? 0 : scrollbar.getOffset();
        scrollbar = new ScrollbarWidget(rsi$screen(), rsi$layout.gridRight() + ScrollBarStyle.CONTENT_GAP,
                MonitorLayout.GRID_Y, ScrollBarStyle.WIDTH, rsi$layout.gridHeight());
        updateScrollbar();
        scrollbar.setOffset(Math.min(gridOffset, rsi$layout.maxGridOffset(rsi$screen().getElements().size())));
        rsi$plansButton = new MonitorPlansButton(rsi$screen(), this::rsi$showPlans);
        rsi$screen().addSideButton(rsi$plansButton);
        addSideButton(new MonitorMachinesButton(rsi$screen(), () -> rsi$setPlanPage(
                new MachineManagementScreen(null, MachineManagementScreen.View.ALL_BOUND, this))));
        // 保留原生按钮的回调，只替换外观及宽度；取消仍经过原来的来源分派。
        Button nativeCancel = cancelButton;
        Button nativeCancelAll = cancelAllButton;
        removeWidget(nativeCancel);
        removeWidget(nativeCancelAll);
        rsi$plansAction = addRenderableWidget(MonitorPanel.footerButton(rsi$layout, x, y, 0, "rsi.monitor.open_plans", true, this::rsi$showPlans));
        cancelButton = addRenderableWidget(MonitorPanel.footerButton(rsi$layout, x, y, 1, "rsi.monitor.cancel_selected", false, nativeCancel::onPress));
        cancelAllButton = addRenderableWidget(MonitorPanel.footerButton(rsi$layout, x, y, 2, "rsi.monitor.cancel_all_rs", false, nativeCancelAll::onPress));
        if (rsi$page != null) rsi$page.init(Minecraft.getInstance(), rsi$screen().width, rsi$screen().height);
        cancelAllButton.setTooltip(Tooltip.create(Component.translatable("rsi.monitor.cancel_all_rs_hint")));
        rsi$panel = new MonitorPanel(rsi$layout, x, y, width, height, widget -> addRenderableWidget(widget), id -> {
            if (RsMonitorClient.select(craftingMonitor, id)) {
                scrollbar.setOffset(0);
                updateScrollbar();
            }
            rsi$refreshPanel();
        }, row -> scrollbar.setOffset(Math.min(row, rsi$layout.maxGridOffset(rsi$cells.size()))),
                rsi$panel == null ? null : rsi$panel.viewState(), true, List.of(rsi$plansAction, cancelButton, cancelAllButton));
        if (rsi$layout.detailsWidth() == 0) addSideButton(new MonitorDetailsButton(rsi$screen(), () -> {
            rsi$panel.toggleDetails();
            rsi$refreshPanel();
        }));
        rsi$refreshPanel();
        // 左边留给任务选择，原生红石和 RSI 功能按钮统一移至右边，避免互相遮挡。
        for (var side : getSideButtons()) side.setX(x + imageWidth + 3);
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
        if (craftingMonitor.isActiveOnClient() && !tasks.isEmpty() && getCurrentTab() == null) {
            RsMonitorClient.select(craftingMonitor, RsMonitorViewAdapter.id(tasks.get(0)));
            scrollbar.setOffset(0);
        }
        if (rsi$pendingSelection != null && rsi$tasks.containsKey(rsi$pendingSelection)) {
            if (RsMonitorClient.select(craftingMonitor, rsi$pendingSelection)) scrollbar.setOffset(0);
            rsi$pendingSelection = null;
        }
        if (rsi$plansButton != null) rsi$plansButton.active = scope != null && scope.network() != null;
        if (rsi$plansAction != null) rsi$plansAction.active = scope != null && scope.network() != null;
        if (rsi$page != null) rsi$page.tick();
        else rsi$refreshPanel();
    }

    @Unique private void rsi$refreshPanel() {
        if (rsi$panel == null) return;
        boolean active = craftingMonitor.isActiveOnClient();
        var task = active ? getCurrentTab() : null;
        cancelAllButton.active = active && !rsi$nativeTasks.isEmpty();
        cancelButton.active = task != null && (!(task instanceof RsiMonitorTask rsi)
                || !rsi.snapshot().isTerminal() && rsi.snapshot().result() != CraftProgressSnapshot.Result.STOPPING);
        var visibleTasks = active ? tasks : List.<IGridTab>of();
        if (visibleTasks != rsi$presentedTasks) {
            rsi$presentedTasks = visibleTasks;
            rsi$taskViews = visibleTasks.stream().map(entry -> RsMonitorViewAdapter.task(entry, drawers)).toList();
        }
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
                () -> RsMonitorViewAdapter.steps(elements), rsi$cells);
    }

    @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$renderMonitorPanel(GuiGraphics graphics, int x, int y, int mouseX, int mouseY, CallbackInfo ci) {
        ci.cancel();
        if (rsi$panel != null) rsi$panel.renderBackground(graphics, mouseX, mouseY, scrollbar.getOffset(),
                drawers.getFluidDrawer()::draw);
    }

    @Inject(method = {"mouseScrolled", "m_6050_"}, at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$scrollSteps(double mouseX, double mouseY, double delta, CallbackInfoReturnable<Boolean> cir) {
        if (rsi$panel != null && rsi$panel.mouseScrolled(mouseX, mouseY, delta)) cir.setReturnValue(true);
        else if (rsi$detailsReplaceGrid()) cir.setReturnValue(false);
    }

    @Override public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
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
        rsi$panel.renderContent(graphics, font, MonitorPanel.title(), scrollbar.getOffset(), leftPos, topPos);
        rsi$panel.renderTooltip(graphics, font, mouseX + leftPos, mouseY + topPos, scrollbar.getOffset(), leftPos, topPos);
    }

    @Inject(method = "lambda$onPostInit$3", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$cancelSelected(Button button, CallbackInfo ci) {
        if (getCurrentTab() instanceof RsiMonitorTask task) {
            ci.cancel();
            RsMonitorClient.cancel(rsi$screen().getMenu(), task.craftId());
        }
    }

    @Unique private void rsi$showPlans() {
        var scope = rsi$scope();
        if (scope == null || scope.network() == null) return;
        rsi$setPlanPage(new PlanningTasksScreen(scope.network(), request -> {
            var plan = PlanBackgroundClient.completedPlans().get(request);
            if (plan != null) rsi$setPlanPage(new CraftingPlanScreen(plan, request, null, this::rsi$showPlans));
        }, this));
    }

    @Override public Screen rsi$planPage() { return rsi$page; }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        CraftingGlassBackground.render(graphics, CraftingUiTheme.current(), partialTick);
        boolean wheel = rsi$panel != null && rsi$panel.wheelOpen();
        super.render(graphics, wheel ? -10000 : mouseX, wheel ? -10000 : mouseY, partialTick);
        if (rsi$panel != null) rsi$panel.renderWheel(graphics, font, width, height, mouseX, mouseY);
    }

    @Override public void renderBackground(GuiGraphics graphics) {
        if (!CraftingUiTheme.current().isGlass()) super.renderBackground(graphics);
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        return rsi$panel != null && rsi$panel.keyPressed(key) || super.keyPressed(key, scan, modifiers);
    }

    @Override public boolean charTyped(char character, int modifiers) {
        return rsi$panel != null && rsi$panel.wheelOpen() || super.charTyped(character, modifiers);
    }
    @Override public GlobalPos rsi$returnTerminal() { return rsi$returnTerminal; }
    @Override public void rsi$returnTerminal(@Nullable GlobalPos terminal) { rsi$returnTerminal = terminal; }
    @Override public boolean rsi$canOpenPlans() {
        var scope = rsi$scope();
        return scope != null && scope.network() != null;
    }
    @Override public void rsi$openPlans() { rsi$showPlans(); }
    @Override public void rsi$setPlanPage(@Nullable Screen page) {
        if (rsi$page != null) rsi$page.removed();
        rsi$page = page;
        if (page != null) page.init(Minecraft.getInstance(), rsi$screen().width, rsi$screen().height);
    }

    @Override public void rsi$planSubmitted(long requestId) { rsi$submittedRequest = requestId; }
    @Override public void rsi$planAccepted(long requestId, UUID craftId) {
        if (requestId <= 0L || requestId != rsi$submittedRequest) return;
        rsi$submittedRequest = 0L;
        // 用户已经切到另一份计划时不抢页面。
        if (rsi$page instanceof CraftingPlanScreen plan && plan.activeRequestId() != requestId) return;
        if (rsi$page instanceof PlanningTasksScreen || rsi$page instanceof CraftingPlanScreen) rsi$setPlanPage(null);
        rsi$pendingSelection = craftId;
    }
}

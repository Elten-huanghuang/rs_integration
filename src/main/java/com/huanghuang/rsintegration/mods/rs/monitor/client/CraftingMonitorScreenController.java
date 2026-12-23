package com.huanghuang.rsintegration.mods.rs.monitor.client;

import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.client.gui.CenterConfirmation;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterScreen;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import net.minecraft.network.chat.Component;
import com.huanghuang.rsintegration.crafting.client.MachineManagementScreen;
import com.huanghuang.rsintegration.crafting.monitor.MonitorDiagnostics;
import com.huanghuang.rsintegration.crafting.monitor.MonitorLayout;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialCell;
import com.huanghuang.rsintegration.crafting.monitor.MonitorPanel;
import com.huanghuang.rsintegration.crafting.monitor.MonitorTaskView;
import com.huanghuang.rsintegration.crafting.plan.client.CraftingPlanScreen;
import com.huanghuang.rsintegration.crafting.plan.client.PlanningTasksScreen;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.client.CraftFailureScreen;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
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
import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import com.refinedmods.refinedstorage.screen.widget.ScrollbarWidget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.GlobalPos;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** RS 合成监控界面状态同步、面板布局、子页管理与交互协作者。 */
@OnlyIn(Dist.CLIENT)
public final class CraftingMonitorScreenController {
    /** 桥接 Mixin 宿主的受保护成员与 Shadow 访问。 */
    public record Host(
            CraftingMonitorScreen screen,
            PlanScreenHost planHost,
            MonitorNavigationAccess navigationAccess,
            Supplier<List<IGridTab>> tasks,
            Consumer<List<IGridTab>> setTasks,
            Supplier<ICraftingMonitor> craftingMonitor,
            Supplier<IGridTab> currentTab,
            Supplier<ScrollbarWidget> scrollbar,
            Consumer<ScrollbarWidget> setScrollbar,
            Supplier<IElementDrawers> drawers,
            Runnable updateScrollbar,
            Supplier<Button> cancelButton,
            Supplier<Button> cancelAllButton,
            BiConsumer<Button, Button> setCancelButtons,
            Consumer<AbstractWidget> addRenderableWidget,
            Consumer<GuiEventListener> removeWidget,
            IntConsumer alignSideButtons,
            Runnable onClose
    ) {}

    private List<IGridTab> nativeTasks = List.of();
    private final Map<UUID, RsiMonitorTask> rsiTasks = new HashMap<>();
    private Screen page;
    private MonitorPanel panel;
    private MonitorLayout layout;
    private MonitorScopeState.Scope lastScope;
    private long submittedRequest;
    private UUID pendingSelection;
    private UUID autoSelected;
    private GlobalPos returnTerminal;
    private List<IGridTab> presentedTasks = List.of();
    private List<MonitorTaskView> taskViews = List.of();
    private List<ICraftingMonitorElement> lastElements = List.of();
    private List<MonitorMaterialCell> cells = List.of();
    private float partialTick;
    private final CenterConfirmation confirmation = new CenterConfirmation();
    private PlanGraphics canvas;

    private boolean expanded;
    private boolean resizePending;
    private boolean shortcuts;

    public MonitorLayout prepareLayout(int width, int height) {
        shortcuts = false;
        layout = MonitorLayout.forNativeMonitor(width, height, expanded);
        return layout;
    }

    public int mainLeft(int width) {
        return layout.mainLeft(width);
    }

    public List<IGridTab> mergeNativeUpdate(CraftingMonitorScreen screen, List<IGridTab> incoming) {
        nativeTasks = List.copyOf(incoming);
        return mergedTasks(screen);
    }

    public void onPostInit(Host host, int x, int y, int width, int height) {
        // 调整窗口或 GUI 比例会再次初始化，不能清掉已经记录的原终端。
        if (returnTerminal == null) returnTerminal = RsMonitorNavigationClient.consumePendingTerminal();
        ScrollbarWidget currentBar = host.scrollbar().get();
        int gridOffset = panel == null || currentBar == null ? 0 : currentBar.getOffset();
        ScrollbarWidget newBar = new ScrollbarWidget(host.screen(), layout.gridScrollbarX(),
                layout.gridY(), MonitorLayout.GRID_BAR_WIDTH, layout.gridScrollbarHeight());
        host.setScrollbar().accept(newBar);
        host.updateScrollbar().run();
        newBar.setOffset(Math.min(gridOffset, layout.maxGridOffset(host.screen().getElements().size())));

        // 保留原生取消按钮回调，位置由共享面板决定。
        Button nativeCancel = host.cancelButton().get();
        Button nativeCancelAll = host.cancelAllButton().get();
        host.removeWidget().accept(nativeCancel);
        host.removeWidget().accept(nativeCancelAll);

        MonitorPanel.Callbacks callbacks = new MonitorPanel.Callbacks(
                () -> showPlans(host),
                () -> canOpenPlans(host.screen()),
                PlanningTasksScreen::taskCount,
                PlanningTasksScreen::hasAttentionPlans,
                () -> setPlanPage(host.screen(), new MachineManagementScreen(
                        null, MachineManagementScreen.View.ALL_BOUND, host.planHost())),
                MachineManagementScreen::boundMachineCount,
                MachineManagementScreen::hasBlockedMachine,
                () -> RsMonitorNavigationClient.returnToTerminal(host.screen().getMenu(), host.navigationAccess()),
                host.onClose(),
                () -> openDiagnostics(host),
                () -> confirmCancel(host, nativeCancel, false),
                () -> confirmCancel(host, nativeCancelAll, true),
                () -> nativeTasks.size());

        panel = new MonitorPanel(layout, x, y, width, height, host.addRenderableWidget(), id -> {
            autoSelected = null;
            if (RsMonitorClient.select(host.craftingMonitor().get(), id)) {
                host.scrollbar().get().setOffset(0);
                host.updateScrollbar().run();
            }
            refreshPanel(host);
        }, row -> host.scrollbar().get().setOffset(Math.min(row, layout.maxGridOffset(cells.size()))),
                panel == null ? null : panel.viewState(), true, callbacks);
        host.setCancelButtons().accept(panel.cancelSelectedButton(), panel.cancelAllNativeButton());
        // Native RS hosts do not inherit ControlCenterScreen's header widgets.
        if (layout.moon()) {
            var nav = ControlCenterChrome.centerHeader(x, y, layout.width());
            host.addRenderableWidget().accept(new ControlCenterChrome.FlatButton(nav.themeX() - 21, y + 9, 18, 18,
                    Component.translatable("rsi.center.shortcuts"), b -> shortcuts = true).tool(PlanControlIcon.HELP));
            host.addRenderableWidget().accept(new ControlCenterChrome.FlatButton(nav.themeX() + 21, y + 9, 18, 18,
                    Component.translatable(expanded ? "rsi.center.restore" : "rsi.center.expand"),
                    b -> resizePending = true).tool(expanded ? PlanControlIcon.MINIMIZE : PlanControlIcon.EXPAND));
        }

        if (page != null) page.init(Minecraft.getInstance(), host.screen().width, host.screen().height);
        refreshPanel(host);
        // 原生红石等剩余侧栏按钮放在统一主窗体右侧外沿，不与内嵌导航冲突。
        host.alignSideButtons().accept(layout.nativeSideButtonX(width));
    }

    public boolean updateMaterialScrollbar(CraftingMonitorScreen screen, ScrollbarWidget scrollbar) {
        if (layout == null || scrollbar == null) return false;
        int maximum = layout.maxGridOffset(screen.getElements().size());
        scrollbar.setEnabled(maximum > 0);
        scrollbar.setMaxOffset(maximum);
        return true;
    }

    public void tick(Host host) {
        if (resizePending) {
            resizePending = false;
            expanded = !expanded;
            var screen = host.screen();
            screen.resize(Minecraft.getInstance(), screen.width, screen.height);
        }
        var scope = scope(host.screen());
        if (lastScope != null && (scope == null || !Objects.equals(scope.network(), lastScope.network()))) {
            confirmation.dismiss();
            setPlanPage(host.screen(), null);
            pendingSelection = null;
        }
        lastScope = scope;
        List<IGridTab> merged = mergedTasks(host.screen());
        if (!host.tasks().get().equals(merged)) host.setTasks().accept(merged);
        List<IGridTab> currentTasks = host.tasks().get();
        ICraftingMonitor monitor = host.craftingMonitor().get();
        if (monitor.isActiveOnClient() && !currentTasks.isEmpty()) {
            // RS 原生 getCurrentTab() 在 tabSelected 为空或过期时会静默回退到 tasks.get(0)，
            // 必须把实际选中的任务同步回服务端，否则服务端不会下发材料清单。
            var current = host.currentTab().get();
            UUID desired = current == null
                    ? RsMonitorViewAdapter.id(currentTasks.get(0)) : RsMonitorViewAdapter.id(current);
            if (monitor.getTabSelected().filter(desired::equals).isPresent()) {
                autoSelected = null;
            } else if (!desired.equals(autoSelected)) {
                autoSelected = desired;
                if (RsMonitorClient.select(monitor, desired)) host.scrollbar().get().setOffset(0);
            }
        } else {
            autoSelected = null;
        }
        if (pendingSelection != null && rsiTasks.containsKey(pendingSelection)) {
            autoSelected = null;
            if (RsMonitorClient.select(monitor, pendingSelection)) host.scrollbar().get().setOffset(0);
            pendingSelection = null;
        }
        if (page != null) {
            refreshTaskViews(host, monitor.isActiveOnClient());
            page.tick();
        } else {
            if (panel != null) panel.tick();
            refreshPanel(host);
        }
    }

    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY,
                                 ScrollbarWidget scrollbar, IElementDrawers drawers) {
        if (panel != null) {
            panel.renderWindow(graphics, mouseX, mouseY, scrollbar.getOffset(), drawers.getFluidDrawer()::draw);
        }
    }

    public void renderForeground(GuiGraphics graphics, Font font, int mouseX, int mouseY,
                                 ScrollbarWidget scrollbar, int leftPos, int topPos) {
        if (panel == null) return;
        panel.renderContent(graphics, font, scrollbar.getOffset(), leftPos, topPos);
        panel.renderTooltip(graphics, font, mouseX + leftPos, mouseY + topPos,
                scrollbar.getOffset(), leftPos, topPos);
    }

    private void confirmCancel(Host host, Button original, boolean all) {
        IGridTab current = host.currentTab().get();
        if (all ? nativeTasks.isEmpty() : current == null) return;
        UUID id = all ? null : RsMonitorViewAdapter.id(current);
        Component label = Component.translatable(all ? "rsi.monitor.cancel_all_rs" : "rsi.monitor.cancel_selected");
        Component description = all ? Component.translatable("rsi.monitor.cancel_all_rs_hint")
                : Component.translatable("rsi.progress.cancel.confirm.detail",
                        RsMonitorViewAdapter.task(current, host.drawers().get()).title());
        var originalTasks = all ? nativeTasks.stream().map(RsMonitorViewAdapter::id)
                .collect(Collectors.toSet()) : Set.<UUID>of();
        confirmation.show(label, description, label, () -> {
            if (!host.craftingMonitor().get().isActiveOnClient()) return;
            if (all) {
                if (nativeTasks.isEmpty() || nativeTasks.stream().anyMatch(t -> !originalTasks.contains(RsMonitorViewAdapter.id(t)))) return;
            } else {
                var selected = host.currentTab().get();
                if (selected == null || !id.equals(RsMonitorViewAdapter.id(selected)) || !panel.cancelSelectedButton().active) return;
            }
            original.onPress();
        });
    }

    public void renderScreen(GuiGraphics graphics, int width, int height, Consumer<GuiGraphics> render) {
        // Native RS keeps its own pixel-grid renderer. The shared PlanGraphics
        // canvas is only for the standalone control-center monitor page.
        if (layout == null || !layout.moon() || graphics.bufferSource() == null) {
            PlanUiConfig.withCenterColors(() -> render.accept(graphics));
            return;
        }
        // RS 容器自行管理原版点击区，共用画布保持原始比例。
        if (canvas == null || !canvas.matches(graphics, 1, width, height)) {
            canvas = new PlanGraphics(graphics, 1, width, height);
        }
        PlanUiConfig.withCenterColors(() -> canvas.draw(graphics, render));
    }

    public boolean cancelSelected(CraftingMonitorScreen screen, IGridTab currentTab) {
        if (currentTab instanceof RsiMonitorTask task) {
            RsMonitorClient.cancel(screen.getMenu(), task.craftId());
            return true;
        }
        return false;
    }

    public Boolean mouseScrolled(double mouseX, double mouseY, double delta,
                                 int leftPos, int topPos, ScrollbarWidget scrollbar) {
        if (shortcuts || confirmation.open()) return Boolean.TRUE;
        if (panel != null && panel.mouseScrolled(mouseX, mouseY, delta)) return Boolean.TRUE;
        if (layout != null && (detailsReplaceGrid() || !layout.overGrid(mouseX - leftPos, mouseY - topPos))) {
            return null;
        }
        if (layout != null && delta != 0 && scrollbar.isEnabled()) {
            int maximum = layout.maxGridOffset(cells.size());
            scrollbar.setOffset(Math.max(0, Math.min(maximum, scrollbar.getOffset() + (delta > 0 ? -1 : 1))));
            return Boolean.TRUE;
        }
        return Boolean.FALSE;
    }

    public boolean detailsReplaceGrid() {
        return panel != null && panel.detailsReplaceGrid();
    }

    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        return shortcuts || confirmation.open() || panel != null && panel.mouseDragged(mouseX, mouseY, button, dx, dy);
    }

    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        return shortcuts || confirmation.open() || panel != null && panel.mouseReleased(mouseX, mouseY, button);
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (shortcuts) { shortcuts = false; return true; }
        return confirmation.click(mouseX, mouseY, button) || panel != null && panel.mouseClicked(mouseX, mouseY, button);
    }

    public boolean wheelOpen() {
        return shortcuts || confirmation.open() || panel != null && panel.showingMaterial() || panel != null && panel.wheelOpen();
    }

    public void beginRender(float partialTick) {
        this.partialTick = partialTick;
    }

    public void renderWheel(GuiGraphics graphics, Font font, int width, int height, int mouseX, int mouseY) {
        if (shortcuts) {
            ControlCenterScreen.drawShortcuts(graphics, font, width, height, true);
            return;
        }
        if (panel != null) panel.renderMaterialDetails(graphics, font, mouseX, mouseY);
        confirmation.render(graphics, font, width, height, mouseX, mouseY);
        if (panel != null) panel.renderWheel(graphics, font, width, height, mouseX, mouseY);
    }

    public boolean renderBackdrop(GuiGraphics graphics) {
        if (panel == null) return false;
        panel.renderBackdrop(graphics, partialTick);
        return true;
    }

    public boolean keyPressed(int key, int scan, int modifiers) {
        if (shortcuts) { shortcuts = false; return true; }
        return confirmation.key(key) || panel != null && panel.keyPressed(key, scan, modifiers);
    }

    public boolean charTyped(char character, int modifiers) {
        return shortcuts || confirmation.open() || panel != null && panel.charTyped(character, modifiers);
    }

    public boolean onFilesDrop(List<Path> paths) {
        if (page != null) {
            page.onFilesDrop(paths);
            return true;
        }
        return panel != null && panel.onFilesDrop(paths);
    }

    public Screen planPage() {
        return page;
    }

    public GlobalPos returnTerminal() {
        return returnTerminal;
    }

    public void returnTerminal(@Nullable GlobalPos terminal) {
        this.returnTerminal = terminal;
    }

    public boolean canOpenPlans(CraftingMonitorScreen screen) {
        var scope = scope(screen);
        return scope != null && scope.network() != null;
    }

    public void showPlans(Host host) {
        var scope = scope(host.screen());
        if (scope == null || scope.network() == null) return;
        setPlanPage(host.screen(), new PlanningTasksScreen(scope.network(), request -> {
            var plan = PlanBackgroundClient.completedPlans().get(request);
            if (plan != null) {
                setPlanPage(host.screen(), new CraftingPlanScreen(plan, request, null, () -> showPlans(host)));
            }
        }, host.planHost()));
    }

    public int monitorTaskCount() {
        return taskViews.size();
    }

    public boolean monitorNeedsAttention() {
        return taskViews.stream().anyMatch(task -> task.diagnosis() == MonitorDiagnostics.Kind.ATTENTION);
    }

    public void setPlanPage(CraftingMonitorScreen screen, @Nullable Screen nextPage) {
        if (page != null) page.removed();
        confirmation.dismiss();
        page = nextPage;
        if (nextPage != null) nextPage.init(Minecraft.getInstance(), screen.width, screen.height);
    }

    public void planSubmitted(long requestId) {
        submittedRequest = requestId;
    }

    public void planAccepted(CraftingMonitorScreen screen, long requestId, UUID craftId) {
        if (requestId <= 0L || requestId != submittedRequest) return;
        submittedRequest = 0L;
        // 用户已经切到另一份计划时不抢页面。
        if (page instanceof CraftingPlanScreen plan && plan.activeRequestId() != requestId) return;
        if (page instanceof PlanningTasksScreen || page instanceof CraftingPlanScreen) {
            setPlanPage(screen, null);
        }
        pendingSelection = craftId;
    }

    private static MonitorScopeState.Scope scope(CraftingMonitorScreen screen) {
        return screen.getMenu() instanceof MonitorMenuAccess access ? access.rsi$monitorScope().current() : null;
    }

    private List<IGridTab> mergedTasks(CraftingMonitorScreen screen) {
        var scope = scope(screen);
        List<UUID> ids = scope == null ? List.of() : scope.crafts();
        rsiTasks.keySet().retainAll(ids);
        var merged = new ArrayList<>(nativeTasks);
        for (UUID id : ids) {
            var snapshot = CraftProgressTracker.get(id);
            if (snapshot == null) continue;
            RsiMonitorTask task = rsiTasks.get(id);
            CraftMaterialView materials = screen.getMenu() instanceof MonitorMenuAccess access
                    ? access.rsi$monitorScope().materials().view(id) : CraftMaterialView.EMPTY;
            if (task == null || !task.snapshot().equals(snapshot) || task.materials() != materials) {
                task = new RsiMonitorTask(CraftProgressTracker.target(id), snapshot, materials);
                rsiTasks.put(id, task);
            }
            merged.add(task);
        }
        return merged;
    }

    private void refreshTaskViews(Host host, boolean active) {
        var visibleTasks = active ? host.tasks().get() : List.<IGridTab>of();
        if (visibleTasks != presentedTasks) {
            presentedTasks = visibleTasks;
            IElementDrawers drawers = host.drawers().get();
            taskViews = visibleTasks.stream().map(entry -> RsMonitorViewAdapter.task(entry, drawers)).toList();
        }
    }

    private void refreshPanel(Host host) {
        if (panel == null) return;
        boolean active = host.craftingMonitor().get().isActiveOnClient();
        var task = active ? host.currentTab().get() : null;
        boolean canCancelAll = active && !nativeTasks.isEmpty();
        boolean canCancelSelected = task != null && (!(task instanceof RsiMonitorTask rsi)
                || !rsi.snapshot().isTerminal() && rsi.snapshot().result() != CraftProgressSnapshot.Result.STOPPING);
        boolean hasFailure = task instanceof RsiMonitorTask rsi
                && rsi.snapshot().result() == CraftProgressSnapshot.Result.FAILED
                && CraftProgressTracker.hasFailure(rsi.craftId());

        refreshTaskViews(host, active);
        var selected = task == null ? null : RsMonitorViewAdapter.id(task);
        panel.updateTasks(taskViews, selected, active);
        var elements = host.screen().getElements();
        if (elements != lastElements) {
            lastElements = elements;
            IElementDrawers drawers = host.drawers().get();
            cells = elements.stream().map(element -> RsMonitorViewAdapter.cell(element, drawers)).toList();
        }
        ScrollbarWidget scrollbar = host.scrollbar().get();
        int offset = Math.min(scrollbar.getOffset(), layout.maxGridOffset(elements.size()));
        scrollbar.setOffset(offset);
        panel.updateSelection(task, selected, task instanceof RsiMonitorTask rsi ? rsi.execution() : null,
                () -> RsMonitorViewAdapter.steps(elements), cells,
                canCancelSelected, canCancelAll, hasFailure);
    }

    private void openDiagnostics(Host host) {
        if (!(host.currentTab().get() instanceof RsiMonitorTask rsi)) return;
        Screen failure = CraftFailureScreen.create(null, rsi.craftId(), () -> setPlanPage(host.screen(), null));
        if (failure != null) setPlanPage(host.screen(), failure);
    }
}

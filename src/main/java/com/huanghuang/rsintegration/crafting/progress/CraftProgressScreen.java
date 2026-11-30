package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.client.gui.CraftingPanelBounds;
import com.huanghuang.rsintegration.client.gui.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.ListScrollState;
import com.huanghuang.rsintegration.crafting.MachineManagementScreen;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.batch.CraftCancelPacket;
import com.huanghuang.rsintegration.crafting.monitor.MonitorExecution;
import com.huanghuang.rsintegration.crafting.monitor.MonitorLayout;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialCell;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialsResponse;
import com.huanghuang.rsintegration.crafting.monitor.MonitorPanel;
import com.huanghuang.rsintegration.crafting.monitor.MonitorTaskView;
import com.huanghuang.rsintegration.crafting.planning.PlanningTasksScreen;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** 超越维度/通用实时合成监控页：与计划列表、绑定机器共享同一套控制中心 5 层工业窗体与三栏监控面板。 */
public final class CraftProgressScreen extends Screen implements CraftingPanelBounds {
    private static final long CANCEL_RETRY_MS = 2_000;

    private final Screen previous;
    private final StorageReference scope;
    private final ListScrollState grid = new ListScrollState();
    private final MonitorMaterialSelection materialSelection = new MonitorMaterialSelection();
    private final LinkedHashMap<UUID, MonitorExecution> jobs = new LinkedHashMap<>();
    private List<CraftProgressSnapshot> snapshots = List.of();
    private List<MonitorTaskView> taskViews = List.of();
    private List<MonitorMaterialCell> cells = List.of();
    private UUID selected;
    private MonitorExecution displayed;
    private CraftMaterialView materials = CraftMaterialView.EMPTY;
    private UUID cancelPending;
    private long cancelPendingUntil;

    private MonitorLayout layout;
    private MonitorPanel panel;
    private int left, top;
    private ListScrollBar gridBar;

    public CraftProgressScreen(@Nullable Screen previous, @Nullable StorageReference scope, @Nullable UUID selected) {
        super(MonitorPanel.title());
        this.previous = previous;
        this.scope = scope;
        this.selected = selected;
        materialSelection.select(selected);
    }

    @Override
    protected void init() {
        clearWidgets();
        layout = MonitorLayout.forViewport(width, height);
        left = layout.mainLeft(width);
        top = layout.mainTop(height);

        MonitorPanel.Callbacks callbacks = new MonitorPanel.Callbacks(
                this::openPlans,
                () -> true,
                PlanningTasksScreen::taskCount,
                PlanningTasksScreen::hasAttentionPlans,
                this::openMachines,
                MachineManagementScreen::boundMachineCount,
                MachineManagementScreen::hasBlockedMachine,
                previous instanceof MenuAccess<?> ? this::onClose : null,
                this::onClose,
                this::openDiagnostics,
                this::confirmCancel,
                null,
                () -> 0);

        panel = new MonitorPanel(layout, left, top, width, height,
                this::addRenderableWidget, this::select, grid::offset,
                panel == null ? null : panel.viewState(), false, callbacks);
        gridBar = addRenderableWidget(new ListScrollBar(
                left + layout.gridScrollbarX(), top + layout.gridY(),
                MonitorLayout.GRID_BAR_WIDTH, layout.gridHeight(), grid, () -> {}));

        CraftProgressTracker.requestStatusSync();
        refresh();
    }

    private void openPlans() {
        if (minecraft == null) return;
        if (previous instanceof PlanningTasksScreen) minecraft.setScreen(previous);
        else minecraft.setScreen(new PlanningTasksScreen(this, scope));
    }

    private void openMachines() {
        if (minecraft == null) return;
        if (previous instanceof MachineManagementScreen) minecraft.setScreen(previous);
        else minecraft.setScreen(new MachineManagementScreen(this, MachineManagementScreen.View.ALL_BOUND, null));
    }

    @Override
    public void tick() {
        if (panel != null) panel.tick();
        refresh();
        var task = displayed == null ? null : displayed.snapshot();
        if (task == null || minecraft == null || minecraft.getConnection() == null) return;
        var request = materialSelection.poll(task, Util.getMillis());
        if (request != null) BatchCraftNetworkHandler.CHANNEL.sendToServer(request);
    }

    private void refresh() {
        var visible = CraftProgressTracker.taskSnapshots().stream()
                .filter(task -> ExecutionMonitorClient.matchesNetwork(scope, CraftProgressTracker.network(task.craftId())))
                .toList();
        if (!snapshots.equals(visible)) {
            snapshots = visible;
            var next = new LinkedHashMap<UUID, MonitorExecution>();
            for (var snapshot : snapshots) {
                var old = jobs.get(snapshot.craftId());
                next.put(snapshot.craftId(), old != null && old.snapshot() == snapshot ? old
                        : new MonitorExecution(CraftProgressTracker.target(snapshot.craftId()), snapshot, CraftMaterialView.EMPTY));
            }
            jobs.clear();
            jobs.putAll(next);
            taskViews = jobs.values().stream().map(MonitorExecution::taskView).toList();
        }
        if (!jobs.containsKey(selected)) {
            UUID first = jobs.values().stream().filter(job -> !job.snapshot().isTerminal())
                    .map(job -> job.snapshot().craftId()).findFirst().orElse(jobs.isEmpty() ? null : jobs.keySet().iterator().next());
            resetSelection(first);
        }
        var job = jobs.get(selected);
        if (job == null) displayed = null;
        else if (displayed == null || displayed.snapshot() != job.snapshot() || displayed.materials() != materials) {
            displayed = new MonitorExecution(job.target(), job.snapshot(), materials, job.diagnostics());
        }
        publishView();
    }

    private void publishView() {
        if (panel == null) return;
        boolean canCancel = displayed != null && CraftProgressOverlay.cancellable(displayed.snapshot().result())
                && (!Objects.equals(cancelPending, selected) || Util.getMillis() >= cancelPendingUntil);
        boolean hasFailure = displayed != null
                && displayed.snapshot().result() == CraftProgressSnapshot.Result.FAILED
                && CraftProgressTracker.hasFailure(selected);
        panel.updateTasks(taskViews, selected, true);
        panel.updateSelection(displayed, selected, displayed, List::of, cells, canCancel, false, hasFailure);
        if (gridBar != null) gridBar.visible = !panel.detailsReplaceGrid();
    }

    private void select(UUID id) {
        if (!jobs.containsKey(id) || Objects.equals(id, selected)) return;
        resetSelection(id);
        refresh();
    }

    private void resetSelection(@Nullable UUID id) {
        if (Objects.equals(id, selected)) return;
        selected = id;
        materials = CraftMaterialView.EMPTY;
        cells = List.of();
        materialSelection.select(id);
        grid.range(0, MonitorLayout.ROWS);
    }

    public void acceptMaterials(MonitorMaterialsResponse packet) {
        if (!materialSelection.accept(packet) || materials.equals(packet.materials())) return;
        materials = packet.materials();
        cells = materials.rows().stream().map(row -> MonitorMaterialCell.from(row, materials.complete())).toList();
        grid.range((cells.size() + MonitorLayout.COLUMNS - 1) / MonitorLayout.COLUMNS, MonitorLayout.ROWS);
        refresh();
    }

    private void confirmCancel() {
        if (panel == null || !panel.cancelSelectedButton().active || displayed == null || minecraft == null) return;
        UUID craft = displayed.snapshot().craftId();
        minecraft.setScreen(new ConfirmScreen(confirmed -> {
            minecraft.setScreen(this);
            var current = CraftProgressTracker.get(craft);
            if (confirmed && current != null && CraftProgressOverlay.cancellable(current.result())
                    && ExecutionMonitorClient.matchesNetwork(scope, CraftProgressTracker.network(craft))) {
                BatchCraftNetworkHandler.CHANNEL.sendToServer(new CraftCancelPacket(craft));
                cancelPending = craft;
                cancelPendingUntil = Util.getMillis() + CANCEL_RETRY_MS;
                publishView();
            }
        }, Component.translatable("rsi.progress.cancel.confirm.title"),
                Component.translatable("rsi.progress.cancel.confirm.detail", displayed.title())));
    }

    private void openDiagnostics() {
        if (minecraft == null) return;
        Screen failure = CraftProgressTracker.createFailureScreen(this, selected, null);
        if (failure != null) minecraft.setScreen(failure);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (gridBar != null && panel != null) gridBar.visible = !panel.detailsReplaceGrid();
        boolean wheel = panel != null && panel.wheelOpen();
        int mx = wheel ? -10000 : mouseX, my = wheel ? -10000 : mouseY;
        if (panel != null) {
            panel.renderBackground(graphics, mx, my, grid.offset(), partialTick, (g, x, y, fluid) -> {});
        }
        super.render(graphics, mx, my, partialTick);
        if (panel != null) {
            panel.renderContent(graphics, font, title, grid.offset(), 0, 0);
            panel.renderTooltip(graphics, font, mx, my, grid.offset(), 0, 0);
            panel.renderWheel(graphics, font, width, height, mouseX, mouseY);
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        return panel != null && panel.mouseClicked(x, y, button) || super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if (panel != null && panel.mouseScrolled(x, y, delta)) return true;
        if (panel != null && layout != null && !panel.detailsReplaceGrid()
                && x >= left + layout.gridWellX() && x < left + layout.gridWellX() + layout.gridWellWidth()
                && y >= top + layout.gridWellY() && y < top + layout.gridWellY() + layout.gridWellHeight()) {
            grid.scroll(delta > 0 ? -1 : delta < 0 ? 1 : 0);
            return true;
        }
        return super.mouseScrolled(x, y, delta);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return panel != null && panel.mouseDragged(x, y, button, dx, dy) || super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (panel == null || !panel.mouseReleased(x, y, button)) return super.mouseReleased(x, y, button);
        setDragging(false);
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        return panel != null && panel.keyPressed(key, scan, modifiers) || super.keyPressed(key, scan, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        return panel != null && panel.charTyped(character, modifiers) || super.charTyped(character, modifiers);
    }

    @Override
    public Rect2i panelBounds() {
        if (layout == null) return new Rect2i(0, 0, 0, 0);
        return new Rect2i(left, top, layout.width(), layout.height());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        if (minecraft == null) return;
        minecraft.setScreen(ExecutionMonitorClient.returnScreen(previous,
                minecraft.player == null ? null : minecraft.player.containerMenu));
    }
}

package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.client.gui.CraftingGlassBackground;
import com.huanghuang.rsintegration.client.gui.CraftingPanelBounds;
import com.huanghuang.rsintegration.client.gui.CraftingUiStyle;
import com.huanghuang.rsintegration.client.gui.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.ListScrollState;
import com.huanghuang.rsintegration.client.gui.ScrollBarStyle;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.MachineManagementScreen;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.batch.CraftCancelPacket;
import com.huanghuang.rsintegration.crafting.monitor.MonitorExecution;
import com.huanghuang.rsintegration.crafting.monitor.MonitorLayout;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialCell;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialsRequest;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialsResponse;
import com.huanghuang.rsintegration.crafting.monitor.MonitorPanel;
import com.huanghuang.rsintegration.crafting.monitor.MonitorTaskView;
import com.huanghuang.rsintegration.crafting.planning.PlanningTasksScreen;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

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
    private Button cancel;
    private Button report;

    public CraftProgressScreen(@Nullable Screen previous, @Nullable StorageReference scope, @Nullable UUID selected) {
        super(MonitorPanel.title());
        this.previous = previous;
        this.scope = scope;
        this.selected = selected;
        materialSelection.select(selected);
    }

    @Override protected void init() {
        layout = MonitorLayout.forViewport(width, height);
        left = layout.mainLeft(width);
        top = (height - layout.height()) / 2;
        var plans = addRenderableWidget(MonitorPanel.footerButton(layout, left, top, 0, "rsi.monitor.open_plans",
                true, () -> minecraft.setScreen(new PlanningTasksScreen(this, scope))));
        cancel = addRenderableWidget(MonitorPanel.footerButton(layout, left, top, 1, "rsi.monitor.cancel_selected",
                false, this::confirmCancel));
        report = addRenderableWidget(MonitorPanel.footerButton(layout, left, top, 2, "rsi.diagnostic.open_short",
                false, this::openDiagnostics));
        report.setTooltip(Tooltip.create(Component.translatable("rsi.diagnostic.open")));
        gridBar = addRenderableWidget(new ListScrollBar(left + layout.gridRight() + ScrollBarStyle.CONTENT_GAP,
                top + MonitorLayout.GRID_Y, ScrollBarStyle.WIDTH, layout.gridHeight(), grid, () -> {}));
        panel = new MonitorPanel(layout, left, top, width, height, widget -> addRenderableWidget(widget),
                this::select, grid::offset, panel == null ? null : panel.viewState(), false, List.of(plans, cancel, report));
        if (layout.detailsWidth() == 0) sideButton(0, "...", "rsi.monitor.toggle_steps", () -> {
            panel.toggleDetails();
            refresh();
        });
        sideButton(1, "\u2699", "rsi.control_center.machines",
                () -> minecraft.setScreen(new MachineManagementScreen(this, MachineManagementScreen.View.ALL_BOUND, null)));
        sideButton(2, "\u2190", "gui.back", this::onClose);
        CraftProgressTracker.requestStatusSync();
        refresh();
    }

    private void sideButton(int row, String symbol, String key, Runnable action) {
        var button = addRenderableWidget(new CraftingUiStyle.ActionButton(left + layout.width() + 3,
                top + row * 20, 18, 18, Component.literal(symbol), false, b -> action.run()));
        button.setTooltip(Tooltip.create(Component.translatable(key)));
    }

    @Override public void tick() {
        refresh();
        var task = displayed == null ? null : displayed.snapshot();
        if (task == null || minecraft.getConnection() == null) return;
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
        panel.updateTasks(taskViews, selected, true);
        panel.updateSelection(displayed, selected, displayed, List::of, cells);
        gridBar.visible = !panel.detailsReplaceGrid();
        cancel.active = displayed != null && CraftProgressOverlay.cancellable(displayed.snapshot().result())
                && (!Objects.equals(cancelPending, selected) || Util.getMillis() >= cancelPendingUntil);
        report.visible = gridBar.visible && displayed != null && displayed.snapshot().result() == CraftProgressSnapshot.Result.FAILED;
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
        if (!cancel.active || displayed == null) return;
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
        var entry = CraftProgressTracker.failure(selected);
        if (entry != null) minecraft.setScreen(new CraftFailureScreen(this, entry));
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        var theme = CraftingUiTheme.current();
        CraftingGlassBackground.render(graphics, theme, partialTick);
        if (!theme.isGlass()) renderBackground(graphics);
        boolean wheel = panel.wheelOpen();
        int mx = wheel ? -10000 : mouseX, my = wheel ? -10000 : mouseY;
        panel.renderBackground(graphics, mx, my, grid.offset(), (g, x, y, fluid) -> {});
        panel.renderContent(graphics, font, title, grid.offset(), 0, 0);
        super.render(graphics, mx, my, partialTick);
        panel.renderTooltip(graphics, font, mx, my, grid.offset(), 0, 0);
        panel.renderWheel(graphics, font, width, height, mouseX, mouseY);
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        return panel.mouseClicked(x, y, button) || super.mouseClicked(x, y, button);
    }
    @Override public boolean mouseScrolled(double x, double y, double delta) {
        if (panel.mouseScrolled(x, y, delta)) return true;
        if (!panel.detailsReplaceGrid() && x >= left + MonitorLayout.GRID_X
                && x < left + layout.gridRight() + ScrollBarStyle.CONTENT_GAP + ScrollBarStyle.WIDTH
                && y >= top + MonitorLayout.GRID_Y && y < top + MonitorLayout.GRID_Y + layout.gridHeight()) {
            grid.scroll(delta > 0 ? -1 : delta < 0 ? 1 : 0);
            return true;
        }
        return super.mouseScrolled(x, y, delta);
    }
    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return panel.mouseDragged(x, y, button, dx, dy) || super.mouseDragged(x, y, button, dx, dy);
    }
    @Override public boolean mouseReleased(double x, double y, int button) {
        if (!panel.mouseReleased(x, y, button)) return super.mouseReleased(x, y, button);
        setDragging(false);
        return true;
    }
    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        return panel.keyPressed(key) || super.keyPressed(key, scan, modifiers);
    }
    @Override public boolean charTyped(char character, int modifiers) {
        return panel.wheelOpen() || super.charTyped(character, modifiers);
    }
    @Override public Rect2i panelBounds() {
        if (layout == null) return new Rect2i(0, 0, 0, 0);
        int rail = layout.railLeft(left);
        return new Rect2i(rail, top, left + layout.width() + 21 - rail, layout.height());
    }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() {
        minecraft.setScreen(ExecutionMonitorClient.returnScreen(previous,
                minecraft.player == null ? null : minecraft.player.containerMenu));
    }
}

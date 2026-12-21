package com.huanghuang.rsintegration.crafting.progress.client;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;

import com.huanghuang.rsintegration.client.gui.ControlCenterScreen;
import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.crafting.service.CraftCancelPacket;
import com.huanghuang.rsintegration.crafting.monitor.MonitorExecution;
import com.huanghuang.rsintegration.crafting.monitor.MonitorLayout;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialCell;
import com.huanghuang.rsintegration.crafting.monitor.protocol.MonitorMaterialsResponse;
import com.huanghuang.rsintegration.crafting.monitor.MonitorPanel;
import com.huanghuang.rsintegration.crafting.monitor.MonitorTaskView;
import com.huanghuang.rsintegration.crafting.ui.CraftWorkspaceNavigation;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** 超越维度/通用实时合成监控页：与计划列表、绑定机器共享同一套控制中心 窗体与三栏监控面板。 */
public final class CraftProgressScreen extends ControlCenterScreen {
    static {
        registerNavigation();
    }

    public static void registerNavigation() {
        CraftWorkspaceNavigation.registerHudPreferences(ProgressHudSettings::open);
        CraftWorkspaceNavigation.registerMonitorScreen(
                CraftProgressScreen::new, CraftProgressScreen.class::isInstance);
    }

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
    protected void initCenter() {
        clearWidgets();
        // Rebuild localized material names when the screen is reinitialized.
        if (!cells.isEmpty()) cells = new MonitorMaterialCell.Rows(materials, List.of());
        layout = centerMoon() ? MonitorLayout.forCenter(centerWidth(), centerHeight())
                : MonitorLayout.forViewport(canvasWidth(), canvasHeight());
        left = layout.mainLeft(canvasWidth());
        top = layout.mainTop(canvasHeight());

        MonitorPanel.Callbacks callbacks = new MonitorPanel.Callbacks(
                this::openPlans,
                () -> true,
                PlanBackgroundClient::taskCount,
                PlanBackgroundClient::hasAttentionPlans,
                this::openMachines,
                () -> BindingCache.getInstance().getAll().size(),
                CraftProgressScreen::hasBlockedMachine,
                previous instanceof MenuAccess<?> ? this::onClose : null,
                this::onClose,
                this::openDiagnostics,
                this::confirmCancel,
                null,
                () -> 0);

        panel = new MonitorPanel(layout, left, top, canvasWidth(), canvasHeight(),
                this::addRenderableWidget, this::select, centerMoon() ? grid::reveal : grid::offset,
                panel == null ? null : panel.viewState(), false, callbacks);
        gridBar = addRenderableWidget(new ListScrollBar(
                left + layout.gridScrollbarX(), top + layout.gridY(),
                layout.scrollbarWidth(), layout.gridScrollbarHeight(), grid, () -> {}));

        CraftProgressTracker.requestStatusSync();
        refresh();
    }

    private static boolean hasBlockedMachine() {
        for (var info : BindingCache.getInstance().getAll()) {
            if (MachinePreferenceClient.isBlocked(info)) return true;
        }
        return false;
    }

    private static boolean isCancellable(CraftProgressSnapshot.Result result) {
        return result == CraftProgressSnapshot.Result.RUNNING
                || result == CraftProgressSnapshot.Result.WAITING;
    }

    private void openPlans() {
        if (minecraft == null) return;
        if (CraftWorkspaceNavigation.isPlansScreen(previous)) minecraft.setScreen(previous);
        else CraftWorkspaceNavigation.openPlans(this, scope);
    }

    private void openMachines() {
        if (minecraft == null) return;
        CraftWorkspaceNavigation.openMachinesOrReturn(previous, this);
    }

    @Override
    public void tick() {
        if (panel != null) panel.tick();
        refresh();
        var task = displayed == null ? null : displayed.snapshot();
        if (task == null || minecraft == null || minecraft.getConnection() == null) return;
        var request = materialSelection.poll(task, Util.getMillis());
        if (request != null) NetworkHandler.CHANNEL.sendToServer(request);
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
        grid.range(MonitorLayout.materialRows(cells.size()), layout.rows());
        boolean canCancel = displayed != null && isCancellable(displayed.snapshot().result())
                && (!Objects.equals(cancelPending, selected) || Util.getMillis() >= cancelPendingUntil);
        boolean hasFailure = displayed != null
                && displayed.snapshot().result() == CraftProgressSnapshot.Result.FAILED
                && CraftProgressTracker.hasFailure(selected);
        panel.updateTasks(taskViews, selected, true);
        panel.updateSelection(displayed, selected, displayed, List::of, cells, canCancel, false, hasFailure);
        if (gridBar != null) gridBar.visible = !panel.detailsReplaceGrid() && (!layout.moon() || grid.maximum() > 0);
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
        grid.offset(0);
    }

    public void acceptMaterials(MonitorMaterialsResponse packet) {
        if (!materialSelection.accept(packet) || materials.equals(packet.materials())) return;
        materials = packet.materials();
        cells = new MonitorMaterialCell.Rows(materials, cells);
        refresh();
    }

    private void confirmCancel() {
        if (panel == null || !panel.cancelSelectedButton().active || displayed == null || minecraft == null) return;
        UUID craft = displayed.snapshot().craftId();
        confirmation.show(Component.translatable("rsi.progress.cancel.confirm.title"),
                Component.translatable("rsi.progress.cancel.confirm.detail", displayed.title()),
                Component.translatable("rsi.monitor.center.cancel"), () -> {
            var current = CraftProgressTracker.get(craft);
            if (current != null && isCancellable(current.result())
                    && ExecutionMonitorClient.matchesNetwork(scope, CraftProgressTracker.network(craft))) {
                NetworkHandler.CHANNEL.sendToServer(new CraftCancelPacket(craft));
                cancelPending = craft;
                cancelPendingUntil = Util.getMillis() + CANCEL_RETRY_MS;
                publishView();
            }
        });
    }

    private void openDiagnostics() {
        if (minecraft == null) return;
        Screen failure = CraftFailureScreen.create(this, selected, null);
        if (failure != null) minecraft.setScreen(failure);
    }

    @Override
    public void renderCenter(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (gridBar != null && panel != null) gridBar.visible = !panel.detailsReplaceGrid() && (!layout.moon() || grid.maximum() > 0);
        boolean wheel = panel != null && (panel.wheelOpen() || panel.showingMaterial());
        int mx = wheel ? -10000 : mouseX, my = wheel ? -10000 : mouseY;
        if (panel != null) {
            panel.renderBackdrop(graphics, partialTick);
            panel.renderWindow(graphics, mx, my, grid.offset(), (g, x, y, fluid) -> {});
        }
        super.renderWidgets(graphics, mx, my, partialTick);
        if (panel != null) {
            panel.renderContent(graphics, font, grid.offset(), 0, 0);
            panel.renderTooltip(graphics, font, mx, my, grid.offset(), 0, 0);
            panel.renderMaterialDetails(graphics, font, mouseX, mouseY);
            panel.renderWheel(graphics, font, canvasWidth(), canvasHeight(), mouseX, mouseY);
        }
    }

    @Override
    public boolean centerMouseClicked(double x, double y, int button) {
        return panel != null && panel.mouseClicked(x, y, button) || super.centerMouseClicked(x, y, button);
    }

    @Override
    public boolean centerMouseScrolled(double x, double y, double delta) {
        if (panel != null && panel.mouseScrolled(x, y, delta)) return true;
        if (panel != null && layout != null && !panel.detailsReplaceGrid()
                && layout.overGrid(x - left, y - top)) {
            grid.scroll(delta > 0 ? -1 : delta < 0 ? 1 : 0);
            return true;
        }
        return super.centerMouseScrolled(x, y, delta);
    }

    @Override
    public boolean centerMouseDragged(double x, double y, int button, double dx, double dy) {
        return panel != null && panel.mouseDragged(x, y, button, dx, dy) || super.centerMouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean centerMouseReleased(double x, double y, int button) {
        if (panel == null || !panel.mouseReleased(x, y, button)) return super.centerMouseReleased(x, y, button);
        setDragging(false);
        return true;
    }

    @Override
    protected boolean centerKeyPressed(int key, int scan, int modifiers) {
        return panel != null && panel.keyPressed(key, scan, modifiers) || super.centerKeyPressed(key, scan, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        if (confirmation.open()) return true;
        return panel != null && panel.charTyped(character, modifiers) || super.charTyped(character, modifiers);
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (panel != null && panel.onFilesDrop(paths)) return;
        super.onFilesDrop(paths);
    }

    @Override
    public Rect2i centerBounds() {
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

package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.NavTabButton;
import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.client.gui.style.CraftingThemeDecoration;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import static com.huanghuang.rsintegration.crafting.monitor.MonitorLayout.*;

/**
 * 与计划列表、绑定机器共享同一套 ControlCenterChrome 5 层工业终端风格的三栏监控器面板。
 * 同时供 RS 增强监控（CraftingMonitorScreenMixin）与超越维度/独立监控（CraftProgressScreen）复用，
 * 且不引入任何可选存储模组依赖。
 */
public final class MonitorPanel {
    public static Component title() {
        return Component.translatable("rsi.progress.screen.title");
    }

    public record ViewState(boolean compactDetails, MonitorTaskList.ViewState rail, String query,
                            boolean onlyActive, MonitorDetailsPanel.ViewState details) {}

    public record Callbacks(
            Runnable openPlans,
            BooleanSupplier canOpenPlans,
            IntSupplier planCount,
            BooleanSupplier plansNeedAttention,
            Runnable openMachines,
            IntSupplier machineCount,
            BooleanSupplier machinesHaveBlocked,
            @Nullable Runnable returnToTerminal,
            Runnable close,
            Runnable openDiagnostics,
            Runnable cancelSelected,
            @Nullable Runnable cancelAllNative,
            IntSupplier nativeTaskCount
    ) {}

    private final MonitorLayout layout;
    private final int x, y, viewportWidth, viewportHeight;
    private final Callbacks callbacks;
    private final boolean drawGridScrollbar;
    private final List<AbstractWidget> ownedWidgets = new ArrayList<>();

    private final ControlCenterChrome.NavLayout nav;
    private final NavTabButton plansTab;
    private final CraftingThemeButton theme;
    private final FlatButton hudToggleButton;
    private final FlatButton cancelSelectedButton;
    @Nullable private final FlatButton cancelAllNativeButton;
    private final FlatButton diagnosticsButton;
    @Nullable private final FlatButton compactToggleButton;
    private final FlatButton backButton;

    private final MonitorTaskList tasks;
    private final MonitorDetailsPanel details;
    private MonitorTaskList.ViewState pendingRail;
    private boolean compactDetails;
    private boolean online;
    private int taskCount;
    private int attentionCount;
    @Nullable private MonitorTaskView selectedTask;
    @Nullable private MonitorExecution selectedExecution;
    private List<MonitorMaterialCell> cells = List.of();
    @Nullable private Object lastSelectionTask;
    @Nullable private UUID lastSelectionId;
    @Nullable private Supplier<List<MonitorStepEntry>> lastNativeSteps;
    private boolean detailsDirty;

    public MonitorPanel(MonitorLayout layout, int x, int y, int viewportWidth, int viewportHeight,
                        Consumer<AbstractWidget> register, Consumer<UUID> select, IntConsumer revealRow,
                        @Nullable ViewState previous, boolean drawGridScrollbar, Callbacks callbacks) {
        this.layout = layout;
        this.x = x;
        this.y = y;
        this.viewportWidth = viewportWidth;
        this.viewportHeight = viewportHeight;
        this.drawGridScrollbar = drawGridScrollbar;
        this.callbacks = callbacks;
        if (previous != null) {
            compactDetails = previous.compactDetails();
            pendingRail = previous.rail();
        }

        Consumer<AbstractWidget> trackAndRegister = widget -> {
            ownedWidgets.add(widget);
            register.accept(widget);
        };

        nav = ControlCenterChrome.layoutHeaderNav(x, y, layout.width());
        int tabW = nav.tabW();

        plansTab = new NavTabButton(nav.tabX(0), nav.tabY(), tabW, 20,
                Component.translatable("rsi.planning.tasks.open"), false,
                callbacks.planCount(), callbacks.plansNeedAttention(), b -> callbacks.openPlans().run());
        plansTab.active = callbacks.canOpenPlans().getAsBoolean();
        updatePlansTabTooltip();
        trackAndRegister.accept(plansTab);

        trackAndRegister.accept(new NavTabButton(nav.tabX(1), nav.tabY(), tabW, 20,
                Component.translatable("rsi.planning.tasks.executions"), true,
                () -> taskCount, () -> attentionCount > 0, b -> {})
                .tip(PlanTooltips.action(
                        "rsi.planning.tasks.executions",
                        "rsi.control_center.nav.monitor.body",
                        "rsi.control_center.nav.current_hint")));

        trackAndRegister.accept(new NavTabButton(nav.tabX(2), nav.tabY(), tabW, 20,
                Component.translatable("rsi.control_center.machines"), false,
                callbacks.machineCount(), callbacks.machinesHaveBlocked(), b -> callbacks.openMachines().run())
                .tip(PlanTooltips.action(
                        "rsi.control_center.machines",
                        "rsi.control_center.nav.machines.body",
                        "rsi.control_center.nav.switch_hint")));

        if (callbacks.returnToTerminal() != null) {
            trackAndRegister.accept(new FlatButton(nav.returnX(), y + 9, nav.returnWidth(), 18,
                    Component.translatable("rsi.monitor.return_to_terminal"),
                    b -> callbacks.returnToTerminal().run())
                    .tool(PlanControlIcon.BACK)
                    .tip(PlanTooltips.action(
                            "rsi.monitor.return_to_terminal",
                            "rsi.monitor.return_to_terminal.body",
                            "rsi.monitor.return_to_terminal.hint")));
        }

        theme = new CraftingThemeButton(nav.themeX(), y + 9, UiBackgroundTarget.CONTROL_CENTER);
        theme.setWheelViewport(viewportWidth, viewportHeight);
        trackAndRegister.accept(theme);

        trackAndRegister.accept(new FlatButton(nav.closeX(), y + 9, 18, 18, Component.literal("×"),
                b -> callbacks.close().run())
                .tool(PlanControlIcon.CLOSE)
                .tip(PlanTooltips.action(
                        "rsi.control_center.close.title",
                        "rsi.control_center.close.body",
                        "rsi.control_center.close.hint")));

        // ── 左栏：运行任务列表（内嵌于统一主窗体） ────────────────────────────
        tasks = new MonitorTaskList(x + layout.railX(), y + layout.railY(),
                layout.railWidth(), layout.railHeight(), select, trackAndRegister);

        // ── 右栏：步骤详情与诊断（宽视口三栏；窄视口在中栏内原地切换） ────────
        details = new MonitorDetailsPanel(x + layout.detailsX(), y + layout.detailsY(),
                layout.detailsPanelWidth(), layout.detailsHeight(), trackAndRegister, index -> {
            revealRow.accept(index / COLUMNS);
            if (detailsReplaceGrid() && selectedExecution == null) toggleDetails();
        }, previous == null ? "" : previous.query(), previous == null || previous.onlyActive());
        if (previous != null) details.restoreViewState(previous.details());

        if (layout.detailsWidth() == 0) {
            int toggleW = 54;
            compactToggleButton = new FlatButton(
                    x + layout.centerX() + layout.materialWidth() - toggleW,
                    y + layout.gridHeaderY() - 2, toggleW, 14, Component.empty(), b -> toggleDetails());
            trackAndRegister.accept(compactToggleButton);
            details.setHeaderRightReserve(toggleW + 4);
        } else {
            compactToggleButton = null;
        }

        // Keep both cancellation actions together, including in the compact details view.
        int fy = y + layout.footerY();
        boolean compact = layout.detailsWidth() == 0;
        int gap = compact ? 3 : 5;
        int backW = compact ? 42 : 64;
        int backX = x + layout.width() - PAD_X - backW;
        int leftAvail = backX - gap - (x + PAD_X);

        boolean hasAll = callbacks.cancelAllNative() != null;
        int hudW = compact ? 72 : 92;
        int cancelW = compact ? 52 : 68;
        int allW = hasAll ? (compact ? 68 : 84) : 0;
        int diagW = compact ? 52 : 66;
        int buttonBudget = leftAvail - gap * (hasAll ? 3 : 2);
        float scale = Math.min(1f, (float) buttonBudget / (hudW + cancelW + allW + diagW));
        hudW = (int) (hudW * scale);
        cancelW = (int) (cancelW * scale);
        allW = (int) (allW * scale);
        diagW = (int) (diagW * scale);
        int cursorX = x + PAD_X;

        cancelSelectedButton = new FlatButton(cursorX, fy, cancelW, 20,
                Component.translatable("rsi.monitor.cancel_selected_short"),
                b -> callbacks.cancelSelected().run())
                .style(FlatButton.Style.DANGER);
        cancelSelectedButton.active = false;
        trackAndRegister.accept(cancelSelectedButton);
        cursorX += cancelW + gap;

        if (hasAll) {
            cancelAllNativeButton = new FlatButton(cursorX, fy, allW, 20,
                    Component.translatable("rsi.monitor.cancel_all_rs_short"),
                    b -> callbacks.cancelAllNative().run());
            trackAndRegister.accept(cancelAllNativeButton);
            cursorX += allW + gap;
        } else {
            cancelAllNativeButton = null;
        }

        hudToggleButton = new FlatButton(cursorX, fy, hudW, 20, Component.empty(), b -> {
            CraftProgressTracker.toggleVisible();
            updateHudButton();
        });
        trackAndRegister.accept(hudToggleButton);
        cursorX += hudW + gap;

        diagnosticsButton = new FlatButton(cursorX, fy, diagW, 20,
                Component.translatable("rsi.diagnostic.open_short"),
                b -> callbacks.openDiagnostics().run())
                .style(FlatButton.Style.DANGER)
                .tip(PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.RED, "rsi.diagnostic.open_short"),
                        PlanTooltips.body("rsi.progress.diagnostic.body"),
                        PlanTooltips.hint("rsi.progress.diagnostic.hint")));
        diagnosticsButton.visible = false;
        trackAndRegister.accept(diagnosticsButton);

        backButton = new FlatButton(backX, fy, backW, 20,
                Component.translatable("gui.back"), b -> callbacks.close().run())
                .tip(PlanTooltips.action(
                        "gui.back",
                        "rsi.control_center.back.body",
                        "rsi.control_center.close.hint"));
        trackAndRegister.accept(backButton);

        updateHudButton();
        updateCancelTooltips();
        updateVisibility();
    }

    public void tick() { details.tick(); }

    public Button cancelSelectedButton() { return cancelSelectedButton; }
    @Nullable public Button cancelAllNativeButton() { return cancelAllNativeButton; }

    public ViewState viewState() {
        return new ViewState(compactDetails, pendingRail != null ? pendingRail : tasks.viewState(),
                details.query(), details.onlyActive(), details.viewState());
    }

    public void updateTasks(List<MonitorTaskView> views, @Nullable UUID selected, boolean online) {
        this.online = online;
        List<MonitorTaskView> activeViews = online ? views : List.of();
        taskCount = activeViews.size();
        int alerts = 0;
        MonitorTaskView current = null;
        for (var view : activeViews) {
            if (view.diagnosis() == MonitorDiagnostics.Kind.ATTENTION) alerts++;
            if (selected != null && selected.equals(view.id())) current = view;
        }
        attentionCount = alerts;
        selectedTask = current;
        plansTab.active = callbacks.canOpenPlans().getAsBoolean();
        updatePlansTabTooltip();
        tasks.update(activeViews, selected, pendingRail);
        if (selected != null) pendingRail = null;
        updateHudButton();
    }

    public void updateSelection(Object task, @Nullable UUID selected, @Nullable MonitorExecution execution,
                                Supplier<List<MonitorStepEntry>> nativeSteps, List<MonitorMaterialCell> cells,
                                boolean canCancelSelected, boolean canCancelAllNative, boolean hasFailureReport) {
        this.selectedExecution = execution;
        this.cells = cells;
        this.lastSelectionTask = task;
        this.lastSelectionId = selected;
        this.lastNativeSteps = nativeSteps;
        if (details.visible()) {
            details.update(task, selected, execution, nativeSteps);
            detailsDirty = false;
        } else {
            detailsDirty = true;
        }
        cancelSelectedButton.active = canCancelSelected;
        if (cancelAllNativeButton != null) {
            cancelAllNativeButton.active = canCancelAllNative;
            int nativeCount = callbacks.nativeTaskCount().getAsInt();
            String base = Component.translatable("rsi.monitor.cancel_all_rs_short").getString();
            cancelAllNativeButton.setMessage(Component.literal(nativeCount > 0 ? base + " (" + nativeCount + ")" : base));
        }
        updateCancelTooltips();
        diagnosticsButton.visible = hasFailureReport;
        diagnosticsButton.active = hasFailureReport;
    }

    private void updatePlansTabTooltip() {
        if (plansTab.active) {
            plansTab.tip(PlanTooltips.action(
                    "rsi.planning.tasks.open",
                    "rsi.control_center.nav.plans.body",
                    "rsi.control_center.nav.switch_hint"));
        } else {
            plansTab.tip(PlanTooltips.of(
                    PlanTooltips.title(ChatFormatting.GRAY, "rsi.planning.tasks.open"),
                    PlanTooltips.body("rsi.monitor.nav.plans_offline_body")));
        }
    }

    private void updateCancelTooltips() {
        if (cancelSelectedButton.active) {
            cancelSelectedButton.tip(PlanTooltips.of(
                    PlanTooltips.title(ChatFormatting.RED, "rsi.monitor.cancel_selected"),
                    PlanTooltips.body("rsi.monitor.cancel_selected.body"),
                    PlanTooltips.hint("rsi.monitor.cancel_selected.hint")));
        } else {
            cancelSelectedButton.tip(PlanTooltips.of(
                    PlanTooltips.title(ChatFormatting.GRAY, "rsi.monitor.cancel_selected"),
                    PlanTooltips.body(selectedTask == null
                            ? "rsi.monitor.cancel_selected.empty_body"
                            : "rsi.progress.cancel.disabled_body")));
        }
        if (cancelAllNativeButton != null) {
            if (cancelAllNativeButton.active) {
                cancelAllNativeButton.tip(PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.GOLD, "rsi.monitor.cancel_all_rs"),
                        PlanTooltips.body("rsi.monitor.cancel_all_rs_hint"),
                        PlanTooltips.hint("rsi.monitor.cancel_all_rs.tip_hint")));
            } else {
                cancelAllNativeButton.tip(PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.GRAY, "rsi.monitor.cancel_all_rs"),
                        PlanTooltips.body("rsi.monitor.cancel_all_rs.disabled_body")));
            }
        }
    }

    public boolean detailsReplaceGrid() { return layout.detailsWidth() == 0 && compactDetails; }

    public void toggleDetails() {
        compactDetails = !compactDetails;
        updateVisibility();
        if (details.visible() && detailsDirty && lastNativeSteps != null) {
            details.update(lastSelectionTask, lastSelectionId, selectedExecution, lastNativeSteps);
            detailsDirty = false;
        }
    }

    private void updateVisibility() {
        details.setVisible(layout.detailsWidth() > 0 || compactDetails);
        if (compactToggleButton != null) {
            boolean showingSteps = detailsReplaceGrid();
            compactToggleButton.setY(showingSteps ? y + layout.detailsY() - 1 : y + layout.gridHeaderY() - 2);
            compactToggleButton.setMessage(Component.translatable(showingSteps
                    ? "rsi.monitor.toggle_to_materials" : "rsi.monitor.toggle_to_steps"));
            compactToggleButton.style(showingSteps ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
            compactToggleButton.tip(PlanTooltips.action(
                    "rsi.monitor.toggle_steps",
                    "rsi.monitor.toggle_steps.body",
                    showingSteps ? "rsi.monitor.toggle_to_materials.hint" : "rsi.monitor.toggle_to_steps.hint"));
        }
    }

    private void updateHudButton() {
        boolean visible = CraftProgressTracker.isVisible();
        hudToggleButton.setMessage(Component.translatable(visible
                ? "rsi.monitor.hud_on" : "rsi.monitor.hud_off"));
        hudToggleButton.dot(visible ? Color.READY.value() : Color.MUTED.value());
        hudToggleButton.tip(PlanTooltips.of(
                PlanTooltips.keyValueTitle(visible ? ChatFormatting.GREEN : ChatFormatting.AQUA,
                        "rsi.monitor.hud_label",
                        Component.translatable(visible ? "rsi.planning.tasks.state_on" : "rsi.planning.tasks.state_off")),
                PlanTooltips.body("rsi.monitor.hud_body"),
                PlanTooltips.hint("rsi.planning.tasks.hud_toggle_hint")));
    }

    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, int offset,
                                 float partialTick, MonitorIcon.FluidDrawer fluids) {
        ControlCenterChrome.renderFrame(graphics, viewportWidth, viewportHeight,
                x, y, layout.width(), layout.height(), layout.headerHeight(), FOOTER_HEIGHT,
                partialTick, UiBackgroundTarget.CONTROL_CENTER);

        ControlCenterChrome.drawHubIcon(graphics, x + 10, y + 9, 18, 2);
        ControlCenterChrome.drawHeaderNav(graphics, nav, y, callbacks.returnToTerminal() != null);

        if (!detailsReplaceGrid()) {
            int ovX = x + layout.overviewX();
            int ovY = y + layout.overviewY();
            int ovW = layout.overviewWidth();
            int ovH = layout.overviewHeight();
            var diagnosis = selectedTask == null ? null : selectedTask.diagnosis();
            int stripe = selectedTask == null ? 0 : MonitorTaskList.statusStripe(diagnosis);
            MonitorVisualStyle.overviewPlate(graphics, ovX, ovY, ovW, ovH, stripe,
                    diagnosis == MonitorDiagnostics.Kind.ATTENTION);

            int wellX = x + layout.gridWellX();
            int wellY = y + layout.gridWellY();
            int wellW = layout.gridWellWidth();
            int wellH = layout.gridWellHeight();
            PlanUiDraw.well(graphics, wellX, wellY, wellW, wellH);
            graphics.drawManaged(() -> CraftingThemeDecoration.sigil(graphics,
                    x + layout.gridX(), y + layout.gridY(), layout.gridWidth(), layout.gridHeight(),
                    CraftingUiTheme.current()));
            renderMaterialGrid(graphics, mouseX, mouseY, offset);
            if (drawGridScrollbar) {
                int barX = x + layout.gridScrollbarX();
                int barY = y + layout.gridY();
                int barH = layout.gridScrollbarHeight();
                boolean hoverBar = mouseX >= barX && mouseX < barX + GRID_BAR_WIDTH
                        && mouseY >= barY && mouseY < barY + barH;
                ScrollBarStyle.render(graphics, barX, barY, GRID_BAR_WIDTH, barH,
                        offset, layout.maxGridOffset(cells.size()), hoverBar);
            }
        }
        details.render(graphics, mouseX, mouseY, fluids);
    }

    void renderMaterialGrid(GuiGraphics graphics, int mouseX, int mouseY, int offset) {
        for (int index = 0, slot = offset * COLUMNS; index < COLUMNS * layout.rows() && slot < cells.size();
             index++, slot++) {
            MonitorVisualStyle.materialCell(graphics, x + layout.cellX(index), y + layout.cellY(index),
                    layout.cellWidth(), layout.cellHeight(index), cells.get(slot).style(),
                    overCell(index, mouseX - x, mouseY - y));
        }
        MonitorVisualStyle.drawMaterialGridLines(graphics, x, y, layout);
    }

    public void renderContent(GuiGraphics graphics, Font font, int offset, int originX, int originY) {
        int mainX = x - originX;
        int mainY = y - originY;

        // 顶栏左侧标题与副标题（与计划列表、绑定机器严格对齐）
        Component pageTitle = Component.translatable(drawGridScrollbar
                ? "rsi.monitor.header.rs" : "rsi.planning.tasks.executions");
        int subColor = !online || attentionCount > 0 ? Color.ERROR.value() : Color.MUTED.value();
        ControlCenterChrome.drawHeaderTitle(graphics, font, mainX + 34, mainY, nav.titleRight() - originX,
                pageTitle, buildSubtitle(), subColor);

        // 底栏右侧上下文提示（空间足够时显示）
        renderFooterHint(graphics, font, mainX, mainY);

        if (detailsReplaceGrid()) return;

        // 选中任务概览内容
        renderOverviewContent(graphics, font, mainX + layout.overviewX(), mainY + layout.overviewY(),
                layout.overviewWidth(), layout.overviewHeight());

        int ghY = PlanUiDraw.textCenterY(font, mainY + layout.gridHeaderY(), layout.colHeaderHeight());
        int headingX = mainX + layout.gridWellX();
        int headingRight = compactToggleButton == null ? mainX + layout.gridWellX() + layout.gridWellWidth() - WELL_PAD
                : compactToggleButton.getX() - originX - 5;
        String matHeading = Component.translatable("rsi.monitor.materials_heading").getString();
        String gridSize = Component.translatable("rsi.monitor.material_grid_size", COLUMNS, layout.rows()).getString();
        if (compactToggleButton == null && font.width(matHeading) + font.width(gridSize) + 16 <= headingRight - headingX) {
            graphics.drawString(font, gridSize, headingRight - font.width(gridSize), ghY, Color.MUTED.value(), false);
            headingRight -= font.width(gridSize) + 8;
        }
        matHeading = PlanWorkspaceChrome.fitText(font, matHeading, headingRight - headingX);
        graphics.drawString(font, matHeading, headingX, ghY, Color.TEXT.value(), false);
        int lineX = headingX + font.width(matHeading) + 7;
        int ruleY = ghY + 4;
        if (headingRight - lineX >= 12) {
            int line = PlanUiDraw.blend(Color.BORDER.value(), Color.BACKGROUND.value(), 0.4f);
            graphics.fill(lineX, ruleY, headingRight - 4, ruleY + 1, line);
            graphics.fill(headingRight - 2, ruleY - 1, headingRight, ruleY + 2, line);
        }

        // 材料网格内容或空态
        if (cells.isEmpty()) {
            String heading = !online ? "rsi.monitor.offline"
                    : selectedTask != null ? "rsi.monitor.material.empty"
                    : taskCount == 0 ? "rsi.monitor.empty" : "rsi.monitor.select_task";
            String hint = !online ? "rsi.monitor.offline_hint"
                    : selectedTask != null ? "rsi.monitor.material.empty_hint" : "rsi.monitor.empty_hint";
            int centerX = mainX + layout.gridWellX() + layout.gridWellWidth() / 2;
            int lineY = mainY + layout.gridWellY() + Math.max(18, layout.gridWellHeight() / 2 - 20);
            for (int idx = 0; idx < 2; idx++) {
                String key = idx == 0 ? heading : hint;
                int col = idx == 0 ? Color.TEXT.value() : Color.MUTED.value();
                for (var line : font.split(Component.translatable(key), Math.max(40, layout.gridWellWidth() - 28))) {
                    graphics.drawString(font, line, centerX - font.width(line) / 2, lineY, col, false);
                    lineY += font.lineHeight + 3;
                }
                lineY += 4;
            }
            return;
        }
        for (int index = 0, slot = offset * COLUMNS; index < COLUMNS * layout.rows() && slot < cells.size();
             index++, slot++) {
            cells.get(slot).draw(graphics, mainX + layout.cellX(index), mainY + layout.cellY(index),
                    layout.cellWidth(), layout.cellHeight(index));
        }
    }

    void renderOverviewContent(GuiGraphics g, Font font, int ox, int oy, int ow, int oh) {
        if (selectedTask == null) {
            String empty = Component.translatable(!online ? "rsi.monitor.offline"
                    : taskCount == 0 ? "rsi.monitor.empty" : "rsi.monitor.select_task").getString();
            String fitted = PlanWorkspaceChrome.fitText(font, empty, ow - 16);
            g.drawString(font, fitted, ox + (ow - font.width(fitted)) / 2,
                    PlanUiDraw.textCenterY(font, oy, oh), Color.MUTED.value(), false);
            return;
        }
        int left = ox + 7;
        int right = ox + ow - 7;
        int textX = left + 23;
        int iconY = oy + (oh - 18) / 2;
        int badgeY = oy + 3;
        MonitorVisualStyle.iconSeat(g, left, iconY, 18);
        selectedTask.icon().draw(g, left + 1, iconY + 1);

        String source = Component.translatable(selectedExecution == null
                ? "rsi.monitor.tag.rs" : "rsi.monitor.tag.rsi").getString();
        int sourceWidth = font.width(source) + 8;
        int sourceX = right - sourceWidth;
        MonitorVisualStyle.overviewBadge(g, font, source, sourceX, badgeY, sourceWidth, Color.MUTED.value());

        String title = selectedTask.title().getString();
        Component boldTitle = Component.literal(title).withStyle(ChatFormatting.BOLD);
        int titleWidth = font.width(boldTitle);
        int titleRight = sourceX - 4;
        var kind = selectedTask.diagnosis();
        int statusSpace = titleRight - textX - Math.min(titleWidth, 48) - 12;
        if (kind != null && statusSpace >= font.width("\u2026")) {
            String status = PlanWorkspaceChrome.fitText(font, MonitorDiagnostics.category(kind).getString(), statusSpace);
            int statusWidth = font.width(status) + 8;
            int statusX = titleRight - statusWidth;
            MonitorVisualStyle.overviewBadge(g, font, status, statusX, badgeY, statusWidth,
                    MonitorTaskList.statusTextColor(kind));
            titleRight = statusX - 4;
        }
        int titleSpace = titleRight - textX;
        Component visibleTitle = titleWidth <= titleSpace ? boldTitle
                : Component.literal(PlanWorkspaceChrome.fitText(font, title, titleSpace));
        g.drawString(font, visibleTitle, textX, PlanUiDraw.textCenterY(font, badgeY, 12), Color.TEXT.value(), false);
        g.drawString(font, overviewDetails(font, right - textX), textX, oy + 18, Color.MUTED.value(), false);
    }

    private String overviewDetails(Font font, int width) {
        String progress = selectedTask.progress().getString();
        String separator = " \u00b7 ";
        int combinedWidth = width - font.width(separator);
        int timingWidth = progress.isEmpty() ? width
                : Math.max(combinedWidth - font.width(progress), combinedWidth / 2);
        String timing = "";
        if (selectedExecution != null) {
            timing = MonitorDiagnostics.fitTimingLabel(font, selectedExecution.snapshot(), timingWidth);
        } else if (selectedTask.elapsedLabel() != null) {
            timing = MonitorDiagnostics.fitElapsedLabel(font, selectedTask.elapsedLabel().get(), timingWidth);
        }
        if (timing.isEmpty()) return PlanWorkspaceChrome.fitText(font, progress, width);
        if (progress.isEmpty()) return timing;
        return PlanWorkspaceChrome.fitText(font, progress, combinedWidth - font.width(timing)) + separator + timing;
    }

    private void renderFooterHint(GuiGraphics g, Font font, int mainX, int mainY) {
        if (layout.detailsWidth() == 0) return;
        AbstractWidget lastLeft = diagnosticsButton.visible ? diagnosticsButton : hudToggleButton;
        int leftEdge = (lastLeft.getX() - x) + mainX + lastLeft.getWidth() + 10;
        int rightEdge = (backButton.getX() - x) + mainX - 10;
        int avail = rightEdge - leftEdge;
        if (avail < 72) return;
        String hint = Component.translatable("rsi.monitor.footer_hint").getString();
        String fitted = PlanWorkspaceChrome.fitText(font, hint, avail);
        g.drawString(font, fitted, rightEdge - font.width(fitted),
                PlanUiDraw.textCenterY(font, mainY + layout.footerTop(), FOOTER_HEIGHT),
                Color.MUTED.value(), false);
    }

    private Component buildSubtitle() {
        if (!online) return Component.translatable("rsi.monitor.offline");
        if (taskCount == 0) return Component.translatable("rsi.monitor.subtitle.empty");
        if (attentionCount > 0) return Component.translatable("rsi.monitor.subtitle.attention", taskCount, attentionCount);
        return Component.translatable("rsi.monitor.subtitle.running", taskCount);
    }

    public void renderTooltip(GuiGraphics graphics, Font font, int mouseX, int mouseY,
                              int offset, int originX, int originY) {
        if (wheelOpen()) return;
        if (ControlCenterChrome.renderWidgetTooltips(graphics, font, ownedWidgets,
                mouseX, mouseY, originX, originY, false)) {
            return;
        }
        if (tasks.renderTooltip(graphics, font, mouseX, mouseY, originX, originY)) return;
        if (details.tooltip(graphics, mouseX, mouseY, originX, originY, viewportWidth)) return;
        if (!detailsReplaceGrid()) {
            // 选中任务概览条悬停提示
            int ox = x + layout.overviewX(), oy = y + layout.overviewY();
            if (selectedTask != null && mouseX >= ox && mouseX < ox + layout.overviewWidth()
                    && mouseY >= oy && mouseY < oy + layout.overviewHeight()) {
                selectedTask.tooltip().draw(font, graphics, mouseX - originX, mouseY - originY);
                return;
            }
            for (int index = 0, slot = offset * COLUMNS; index < COLUMNS * layout.rows() && slot < cells.size();
                 index++, slot++) {
                if (overCell(index, mouseX - x, mouseY - y)) {
                    var tooltip = cells.get(slot).tooltip();
                    if (!tooltip.isEmpty()) {
                        graphics.renderComponentTooltip(font, tooltip, mouseX - originX, mouseY - originY);
                    }
                    break;
                }
            }
        }
    }

    private boolean overCell(int index, int localX, int localY) {
        int cellX = layout.cellX(index), cellY = layout.cellY(index);
        return localX >= cellX && localX < cellX + layout.cellWidth()
                && localY >= cellY && localY < cellY + layout.cellHeight(index);
    }

    public boolean mouseClicked(double mx, double my, int button) {
        return theme.mouseClicked(mx, my, button) || details.mouseClicked(mx, my, button);
    }

    public boolean mouseScrolled(double mx, double my, double delta) {
        return theme.wheelScrolled(delta) || tasks.mouseScrolled(mx, my, delta) || details.mouseScrolled(mx, my, delta);
    }

    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (wheelOpen()) return theme.wheelMouseDragged(mx, my, button);
        return tasks.mouseDragged(mx, my, button, dx, dy) || details.mouseDragged(mx, my, button, dx, dy);
    }

    public boolean mouseReleased(double mx, double my, int button) {
        if (wheelOpen()) return theme.wheelMouseReleased(button);
        boolean rail = tasks.mouseReleased(mx, my, button);
        return details.mouseReleased(mx, my, button) || rail;
    }

    public boolean keyPressed(int key) {
        return keyPressed(key, 0, 0);
    }

    public boolean keyPressed(int key, int scan, int modifiers) {
        return theme.wheelKeyPressed(key, scan, modifiers) || details.keyPressed(key, scan, modifiers);
    }

    public boolean charTyped(char character, int modifiers) {
        return theme.wheelCharTyped(character, modifiers) || details.charTyped(character, modifiers);
    }

    public boolean onFilesDrop(List<Path> paths) {
        return theme.wheelFilesDrop(paths);
    }

    public boolean wheelOpen() { return theme.isWheelOpen(); }

    public void renderWheel(GuiGraphics g, Font font, int width, int height, int mouseX, int mouseY) {
        theme.renderWheel(g, font, width, height, mouseX, mouseY);
    }
}

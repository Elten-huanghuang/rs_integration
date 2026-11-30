package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.NavTabButton;
import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.client.gui.CraftingThemeDecoration;
import com.huanghuang.rsintegration.client.gui.ScrollBarStyle;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.PlanTooltips;
import com.huanghuang.rsintegration.crafting.plan.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.plan.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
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

    private final int navWellX, navWellY, navWellW;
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

        // ── 统一顶栏：居中三段式导航 + 右侧可选「← 终端」+ 配色轮盘 + 关闭 ──
        int returnBtnW = callbacks.returnToTerminal() == null ? 0
                : (layout.width() >= 470 ? 44 : 20);
        ControlCenterChrome.NavLayout nav = ControlCenterChrome.layoutHeaderNav(x, y, layout.width(), returnBtnW);
        navWellX = nav.wellX();
        navWellY = nav.wellY();
        navWellW = nav.wellW();
        int tabW = nav.tabW();

        plansTab = new NavTabButton(navWellX + 2, navWellY + 2, tabW, 20,
                Component.translatable("rsi.planning.tasks.open"), false,
                callbacks.planCount(), callbacks.plansNeedAttention(), b -> callbacks.openPlans().run());
        plansTab.active = callbacks.canOpenPlans().getAsBoolean();
        updatePlansTabTooltip();
        trackAndRegister.accept(plansTab);

        trackAndRegister.accept(new NavTabButton(navWellX + 4 + tabW, navWellY + 2, tabW, 20,
                Component.translatable("rsi.planning.tasks.executions"), true,
                () -> taskCount, () -> attentionCount > 0, b -> {})
                .tip(PlanTooltips.action(
                        "rsi.planning.tasks.executions",
                        "rsi.control_center.nav.monitor.body",
                        "rsi.control_center.nav.current_hint")));

        trackAndRegister.accept(new NavTabButton(navWellX + 6 + tabW * 2, navWellY + 2, tabW, 20,
                Component.translatable("rsi.control_center.machines"), false,
                callbacks.machineCount(), callbacks.machinesHaveBlocked(), b -> callbacks.openMachines().run())
                .tip(PlanTooltips.action(
                        "rsi.control_center.machines",
                        "rsi.control_center.nav.machines.body",
                        "rsi.control_center.nav.switch_hint")));

        if (callbacks.returnToTerminal() != null) {
            int returnX = nav.themeX() - returnBtnW - 4;
            Component returnLabel = returnBtnW >= 36
                    ? Component.translatable("rsi.monitor.return_to_terminal.short")
                    : Component.literal("←");
            trackAndRegister.accept(new FlatButton(returnX, y + 9, returnBtnW, 18, returnLabel,
                    b -> callbacks.returnToTerminal().run())
                    .tip(PlanTooltips.action(
                            "rsi.monitor.return_to_terminal",
                            "rsi.monitor.return_to_terminal.body",
                            "rsi.monitor.return_to_terminal.hint")));
        }

        theme = new CraftingThemeButton(nav.themeX(), y + 9, false);
        theme.setWheelViewport(viewportWidth, viewportHeight);
        trackAndRegister.accept(theme);

        trackAndRegister.accept(new FlatButton(nav.closeX(), y + 9, 18, 18, Component.literal("×"),
                b -> callbacks.close().run())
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

        // ── 统一底栏：执行浮窗开关 + 取消选中 + 取消全部 RS / 失败诊断 + 返回 ──
        int fy = y + layout.footerY();
        boolean compact = layout.width() < 460;
        int gap = compact ? 3 : 5;
        int backW = compact ? 42 : 64;
        int backX = x + layout.width() - PAD_X - backW;
        int leftAvail = Math.max(120, backX - gap - (x + PAD_X));

        boolean hasAll = callbacks.cancelAllNative() != null;
        int hudW = compact ? 72 : 92;
        int cancelW = compact ? 52 : 68;
        int allW = hasAll ? (compact ? 60 : 84) : 0;
        int diagW = compact ? 52 : 66;
        int count = hasAll ? 4 : 3;
        int needed = hudW + cancelW + allW + diagW + gap * (count - 1);
        if (needed > leftAvail) {
            float scale = (float) Math.max(40, leftAvail - gap * (count - 1)) / (hudW + cancelW + allW + diagW);
            hudW = Math.max(44, Math.floorDiv((int) (hudW * scale * 100), 100));
            cancelW = Math.max(36, Math.floorDiv((int) (cancelW * scale * 100), 100));
            if (hasAll) allW = Math.max(40, Math.floorDiv((int) (allW * scale * 100), 100));
            diagW = Math.max(36, leftAvail - gap * (count - 1) - hudW - cancelW - allW);
        }
        int cursorX = x + PAD_X;

        hudToggleButton = new FlatButton(cursorX, fy, hudW, 20, Component.empty(), b -> {
            CraftProgressTracker.toggleVisible();
            updateHudButton();
        });
        trackAndRegister.accept(hudToggleButton);
        cursorX += hudW + gap;

        cancelSelectedButton = new FlatButton(cursorX, fy, cancelW, 20,
                Component.translatable("rsi.monitor.cancel_selected_short"),
                b -> callbacks.cancelSelected().run())
                .style(FlatButton.Style.DANGER);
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
                x, y, layout.width(), layout.height(), HEADER_HEIGHT, FOOTER_HEIGHT, partialTick);

        // 顶栏左侧图标 + 居中三段导航凹槽
        ControlCenterChrome.drawHubIcon(graphics, x + 10, y + 9, 18, 2);
        PlanUiDraw.well(graphics, navWellX, navWellY, navWellW, 24);

        if (!detailsReplaceGrid()) {
            // 中栏：选中任务概览卡片 + 3×5 材料网格凹槽
            int ovX = x + layout.overviewX();
            int ovY = y + layout.overviewY();
            int ovW = layout.overviewWidth();
            int ovH = layout.overviewHeight();
            renderOverviewCardBackground(graphics, ovX, ovY, ovW, ovH);

            int wellX = x + layout.gridWellX();
            int wellY = y + layout.gridWellY();
            int wellW = layout.gridWellWidth();
            int wellH = layout.gridWellHeight();
            PlanUiDraw.well(graphics, wellX, wellY, wellW, wellH);

            for (int index = 0; index < COLUMNS * ROWS; index++) {
                int cellX = x + layout.cellX(index);
                int cellY = y + layout.cellY(index);
                int slot = offset * COLUMNS + index;
                var style = slot < cells.size() ? cells.get(slot).style() : null;
                MonitorVisualStyle.materialCell(graphics, cellX, cellY, layout.cellWidth(), layout.cellHeight(),
                        style, slot < cells.size() && overCell(index, mouseX - x, mouseY - y));
            }
            graphics.drawManaged(() -> CraftingThemeDecoration.sigil(graphics,
                    x + layout.gridX(), y + layout.gridY(), layout.gridWidth(), layout.gridHeight(),
                    CraftingUiTheme.current()));
            if (drawGridScrollbar) {
                int barX = x + layout.gridScrollbarX();
                int barY = y + layout.gridY();
                boolean hoverBar = mouseX >= barX && mouseX < barX + GRID_BAR_WIDTH
                        && mouseY >= barY && mouseY < barY + layout.gridHeight();
                ScrollBarStyle.render(graphics, barX, barY, GRID_BAR_WIDTH, layout.gridHeight(),
                        offset, layout.maxGridOffset(cells.size()), hoverBar);
            }
        }
        details.render(graphics, mouseX, mouseY, fluids);
    }

    private void renderOverviewCardBackground(GuiGraphics g, int ox, int oy, int ow, int oh) {
        if (selectedTask == null) {
            PlanUiDraw.framed(g, ox, oy, ow, oh, 0, Color.SURFACE.value(), Color.BORDER.value());
            return;
        }
        boolean alert = selectedTask.diagnosis() == MonitorDiagnostics.Kind.ATTENTION;
        int stripe = MonitorTaskList.statusColor(selectedTask.diagnosis());
        PlanUiDraw.card(g, ox, oy, ow, oh,
                ControlCenterChrome.cardFill(false, false, alert),
                ControlCenterChrome.cardBorder(false, false, alert),
                stripe);
        if (selectedTask.fraction() >= 0) {
            ControlCenterChrome.drawProgressBar(g, ox + 4, oy + oh - 4, Math.max(4, ow - 8), 2,
                    selectedTask.fraction(), stripe);
        }
    }

    public void renderContent(GuiGraphics graphics, Font font, Component title, int offset,
                              int originX, int originY) {
        int mainX = x - originX;
        int mainY = y - originY;

        // 顶栏左侧标题与副标题（与计划列表、绑定机器严格对齐）
        int titleX = mainX + 34;
        int titleMaxW = Math.max(24, (navWellX - originX) - titleX - 8);
        graphics.drawString(font, PlanWorkspaceChrome.fitText(font, title.getString(), titleMaxW),
                titleX, mainY + 8, Color.TEXT.value(), false);
        Component subtitle = buildSubtitle();
        int subColor = !online || attentionCount > 0 ? Color.ERROR.value() : Color.MUTED.value();
        graphics.drawString(font, PlanWorkspaceChrome.fitText(font, subtitle.getString(), titleMaxW),
                titleX, mainY + 20, subColor, false);

        // 底栏右侧上下文提示（空间足够时显示）
        renderFooterHint(graphics, font, mainX, mainY);

        if (detailsReplaceGrid()) return;

        // 选中任务概览内容
        renderOverviewCardContent(graphics, font, mainX + layout.overviewX(), mainY + layout.overviewY(),
                layout.overviewWidth(), layout.overviewHeight());

        // 中栏小标题
        int ghY = mainY + layout.gridHeaderY() + 2;
        int gx = mainX + layout.gridWellX();
        int gw = layout.gridWellWidth();
        int rightReserve = compactToggleButton != null ? compactToggleButton.getWidth() + 6 : 0;
        String matHeading = Component.translatable("rsi.monitor.materials_heading").getString();
        String matHint = compactToggleButton == null && gw >= 220
                ? Component.translatable("rsi.monitor.materials_hint").getString() : "";
        int hintW = matHint.isEmpty() ? 0 : font.width(matHint) + 8;
        graphics.drawString(font, PlanWorkspaceChrome.fitText(font, matHeading, Math.max(20, gw - rightReserve - hintW)),
                gx + 1, ghY, Color.MUTED.value(), false);
        if (!matHint.isEmpty()) {
            graphics.drawString(font, matHint, gx + gw - font.width(matHint) - 1, ghY, Color.DISABLED.value(), false);
        }

        // 3×5 材料网格内容或空态
        if (cells.isEmpty()) {
            String heading = !online ? "rsi.monitor.offline"
                    : selectedExecution != null ? "rsi.monitor.material.empty"
                    : taskCount == 0 ? "rsi.monitor.empty" : "rsi.monitor.select_task";
            String hint = !online ? "rsi.monitor.offline_hint"
                    : selectedExecution != null ? "rsi.monitor.material.empty_hint" : "rsi.monitor.empty_hint";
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
        for (int index = 0, slot = offset * COLUMNS; index < COLUMNS * ROWS && slot < cells.size(); index++, slot++) {
            cells.get(slot).draw(graphics, mainX + layout.cellX(index), mainY + layout.cellY(index),
                    layout.cellWidth(), layout.cellHeight());
        }
    }

    private void renderOverviewCardContent(GuiGraphics g, Font font, int ox, int oy, int ow, int oh) {
        if (selectedTask == null) {
            String empty = Component.translatable(!online ? "rsi.monitor.offline"
                    : taskCount == 0 ? "rsi.monitor.empty" : "rsi.monitor.select_task").getString();
            String fitted = PlanWorkspaceChrome.fitText(font, empty, ow - 16);
            g.drawString(font, fitted, ox + (ow - font.width(fitted)) / 2,
                    PlanUiDraw.textCenterY(font, oy, oh), Color.MUTED.value(), false);
            return;
        }
        int slotSize = oh >= 34 ? 24 : oh >= 28 ? 20 : 18;
        int slotX = ox + 7;
        int slotY = oy + (oh - slotSize - (selectedTask.fraction() >= 0 ? 2 : 0)) / 2;
        PlanUiDraw.slot(g, slotX, slotY, slotSize, slotSize);
        selectedTask.icon().draw(g, slotX + (slotSize - 16) / 2, slotY + (slotSize - 16) / 2);

        int textX = slotX + slotSize + 6;
        int rightEdge = ox + ow - 6;

        // 右侧状态与来源微标胶囊（RSI / RS + 诊断状态）
        String sourceTag = Component.translatable(selectedExecution != null
                ? "rsi.monitor.tag.rsi" : "rsi.monitor.tag.rs").getString();
        int topLineY = oh >= 34 ? oy + 6 : oy + 5;
        int tagY = oh >= 34 ? oy + 5 : oy + 4;
        rightEdge = ControlCenterChrome.drawTagRight(g, font, sourceTag, rightEdge, tagY, Color.MUTED.value()) - 4;
        if (selectedExecution != null) {
            int diagColor = MonitorTaskList.statusColor(selectedExecution.diagnostics().kind());
            String statusText = selectedExecution.diagnostics().category().getString();
            if (rightEdge - textX > font.width(statusText) + 46) {
                rightEdge = ControlCenterChrome.drawTagRight(g, font, statusText, rightEdge, tagY, diagColor) - 4;
            }
        }

        int titleW = Math.max(20, rightEdge - textX);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, selectedTask.title().getString(), titleW),
                textX, topLineY, Color.TEXT.value(), false);

        if (oh >= 25) {
            String detail = selectedTask.progress().getString();
            if (selectedExecution != null) {
                String timing = MonitorDiagnostics.timingLabel(selectedExecution.snapshot()).getString();
                if (!timing.isBlank()) detail = detail + " · " + timing;
            }
            int subLineY = oh >= 34 ? oy + 19 : oy + 16;
            g.drawString(font, PlanWorkspaceChrome.fitText(font, detail, ox + ow - textX - 6),
                    textX, subLineY, Color.MUTED.value(), false);
        }
    }

    private void renderFooterHint(GuiGraphics g, Font font, int mainX, int mainY) {
        if (layout.detailsWidth() == 0) return;
        AbstractWidget lastLeft = diagnosticsButton.visible ? diagnosticsButton
                : cancelAllNativeButton != null ? cancelAllNativeButton : cancelSelectedButton;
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
            for (int index = 0, slot = offset * COLUMNS; index < COLUMNS * ROWS && slot < cells.size(); index++, slot++) {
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
                && localY >= cellY && localY < cellY + layout.cellHeight();
    }

    public boolean mouseClicked(double mx, double my, int button) {
        return theme.mouseClicked(mx, my, button) || details.mouseClicked(mx, my, button);
    }

    public boolean mouseScrolled(double mx, double my, double delta) {
        return theme.wheelScrolled(delta) || tasks.mouseScrolled(mx, my, delta) || details.mouseScrolled(mx, my, delta);
    }

    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        return wheelOpen() || tasks.mouseDragged(mx, my, button, dx, dy) || details.mouseDragged(mx, my, button, dx, dy);
    }

    public boolean mouseReleased(double mx, double my, int button) {
        if (wheelOpen()) return true;
        boolean rail = tasks.mouseReleased(mx, my, button);
        return details.mouseReleased(mx, my, button) || rail;
    }

    public boolean keyPressed(int key) {
        return keyPressed(key, 0, 0);
    }

    public boolean keyPressed(int key, int scan, int modifiers) {
        return theme.wheelKeyPressed(key) || details.keyPressed(key, scan, modifiers);
    }

    public boolean charTyped(char character, int modifiers) {
        return theme.isWheelOpen() || details.charTyped(character, modifiers);
    }

    public boolean wheelOpen() { return theme.isWheelOpen(); }

    public void renderWheel(GuiGraphics g, Font font, int width, int height, int mouseX, int mouseY) {
        theme.renderWheel(g, font, width, height, mouseX, mouseY);
    }
}

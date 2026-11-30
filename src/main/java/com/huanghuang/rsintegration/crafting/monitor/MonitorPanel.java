package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.client.gui.CraftingThemeDecoration;
import com.huanghuang.rsintegration.client.gui.CraftingUiStyle;
import com.huanghuang.rsintegration.client.gui.ScrollBarStyle;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

import static com.huanghuang.rsintegration.crafting.monitor.MonitorLayout.*;

/** 主分支的三栏监控器。菜单、任务权限及滚动条输入由宿主提供。 */
public final class MonitorPanel {
    public static Component title() {
        return Component.translatable("rsi.progress.screen.title");
    }

    public record ViewState(boolean compactDetails, MonitorTaskList.ViewState rail, String query,
                            boolean onlyActive, MonitorDetailsPanel.ViewState details) {}

    private final MonitorLayout layout;
    private final int x, y, viewportWidth;
    private final MonitorTaskList tasks;
    private final MonitorDetailsPanel details;
    private final CraftingThemeButton theme;
    private final boolean drawGridScrollbar;
    private final List<Button> footer;
    private MonitorTaskList.ViewState pendingRail;
    private boolean compactDetails;
    private boolean online;
    private boolean execution;
    private int taskCount;
    private List<MonitorMaterialCell> cells = List.of();

    public MonitorPanel(MonitorLayout layout, int x, int y, int viewportWidth, int viewportHeight,
                        Consumer<AbstractWidget> register, Consumer<UUID> select, IntConsumer revealRow,
                        ViewState previous, boolean drawGridScrollbar, List<Button> footer) {
        this.layout = layout;
        this.x = x;
        this.y = y;
        this.viewportWidth = viewportWidth;
        this.drawGridScrollbar = drawGridScrollbar;
        this.footer = List.copyOf(footer);
        if (previous != null) {
            compactDetails = previous.compactDetails();
            pendingRail = previous.rail();
        }
        int railX = layout.railLeft(x);
        tasks = new MonitorTaskList(railX, y, layout.railWidth(), layout.height(), select, register);
        theme = new CraftingThemeButton(Math.max(1, x - layout.railWidth() - 1), y + 1, false);
        theme.setWheelViewport(viewportWidth, viewportHeight);
        register.accept(theme);
        int detailsX = x + (layout.detailsWidth() > 0 ? layout.materialWidth() : 0) + 7;
        int detailsWidth = (layout.detailsWidth() > 0 ? layout.detailsWidth() : layout.width()) - 14;
        details = new MonitorDetailsPanel(detailsX, y, detailsWidth, layout.height(), register, index -> {
            revealRow.accept(index / COLUMNS);
            if (detailsReplaceGrid() && !execution) toggleDetails();
        }, previous == null ? "" : previous.query(), previous == null || previous.onlyActive());
        if (previous != null) details.restoreViewState(previous.details());
        updateVisibility();
    }

    public static Button footerButton(MonitorLayout layout, int x, int y, int column, String key,
                                      boolean primary, Runnable action) {
        int w = layout.footerButtonWidth();
        var label = Component.translatable(key);
        var button = new CraftingUiStyle.ActionButton(x + 7 + column * (w + 4), y + layout.footerY(),
                w, 20, label, primary, b -> action.run());
        button.setTooltip(Tooltip.create(label));
        return button;
    }

    public ViewState viewState() {
        return new ViewState(compactDetails, pendingRail != null ? pendingRail : tasks.viewState(),
                details.query(), details.onlyActive(), details.viewState());
    }

    public void updateTasks(List<MonitorTaskView> views, UUID selected, boolean online) {
        this.online = online;
        taskCount = online ? views.size() : 0;
        tasks.update(online ? views : List.of(), selected, pendingRail);
        if (selected != null) pendingRail = null;
    }

    public void updateSelection(Object task, UUID selected, MonitorExecution execution,
                                Supplier<List<MonitorStepEntry>> nativeSteps, List<MonitorMaterialCell> cells) {
        this.execution = execution != null;
        this.cells = cells;
        if (details.visible()) details.update(task, selected, execution, nativeSteps);
    }

    public boolean detailsReplaceGrid() { return layout.detailsWidth() == 0 && compactDetails; }
    public void toggleDetails() { compactDetails = !compactDetails; updateVisibility(); }

    private void updateVisibility() {
        details.setVisible(layout.detailsWidth() > 0 || compactDetails);
        for (var button : footer) button.visible = !detailsReplaceGrid();
    }

    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, int offset, MonitorIcon.FluidDrawer fluids) {
        CraftingUiStyle.raised(graphics, x, y, layout.width(), layout.height(), CraftingUiStyle.panel(), CraftingUiStyle.border());
        graphics.drawManaged(() -> CraftingThemeDecoration.frame(graphics, x, y, layout.width(), layout.height(),
                CraftingUiTheme.current()));
        graphics.fill(x + 5, y + 5, x + layout.materialWidth() - 5, y + 17,
                MonitorVisualStyle.blend(CraftingUiStyle.panel(), CraftingUiStyle.highlight(), 16));
        if (!detailsReplaceGrid()) {
            int gridWidth = layout.gridRight() - GRID_X;
            CraftingUiStyle.inset(graphics, x + GRID_X, y + GRID_Y, gridWidth, layout.gridHeight());
            graphics.fill(x + GRID_X, y + GRID_Y, x + layout.gridRight(), y + GRID_Y + layout.gridHeight(), CraftingUiStyle.gridLine());
            for (int index = 0; index < COLUMNS * ROWS; index++) {
                int cellX = x + layout.cellX(index);
                int cellY = y + layout.cellY(index);
                int slot = offset * COLUMNS + index;
                int color = slot < cells.size() ? cells.get(slot).color() : CraftingUiStyle.canvas();
                MonitorVisualStyle.cell(graphics, cellX, cellY, layout.cellWidth(), layout.cellHeight(), color,
                        overCell(index, mouseX - x, mouseY - y));
            }
            graphics.drawManaged(() -> CraftingThemeDecoration.sigil(graphics, x + GRID_X, y + GRID_Y,
                    gridWidth, layout.gridHeight(), CraftingUiTheme.current()));
            if (drawGridScrollbar) {
                int barX = x + layout.gridRight() + ScrollBarStyle.CONTENT_GAP;
                ScrollBarStyle.render(graphics, barX, y + GRID_Y, ScrollBarStyle.WIDTH, layout.gridHeight(),
                        offset, layout.maxGridOffset(cells.size()), mouseX >= barX && mouseX < barX + ScrollBarStyle.WIDTH
                                && mouseY >= y + GRID_Y && mouseY < y + GRID_Y + layout.gridHeight());
            }
            if (layout.detailsWidth() > 0) graphics.fill(x + layout.materialWidth(), y + 7,
                    x + layout.materialWidth() + 1, y + layout.height() - 7, CraftingUiStyle.border());
        }
        details.render(graphics, mouseX, mouseY, fluids);
    }

    public void renderContent(GuiGraphics graphics, Font font, Component title, int offset,
                              int originX, int originY) {
        if (detailsReplaceGrid()) return;
        int mainX = x - originX, mainY = y - originY;
        Component count = Component.translatable("rsi.monitor.task_count", taskCount);
        int right = layout.materialWidth() - 7 - font.width(count);
        graphics.drawString(font, CraftingUiStyle.fit(font, title.getString(), right - 12),
                mainX + 7, mainY + 7, CraftingUiStyle.text(), false);
        graphics.drawString(font, count, mainX + right, mainY + 7, CraftingUiStyle.muted(), false);
        if (cells.isEmpty()) {
            String heading = !online ? "rsi.monitor.offline" : execution ? "rsi.monitor.material.empty"
                    : taskCount == 0 ? "rsi.monitor.empty" : "rsi.monitor.select_task";
            String hint = !online ? "rsi.monitor.offline_hint" : execution ? "rsi.monitor.material.empty_hint" : "rsi.monitor.empty_hint";
            int center = mainX + layout.gridRight() / 2;
            int lineY = mainY + 76;
            for (String key : List.of(heading, hint)) {
                for (var line : font.split(Component.translatable(key), layout.materialWidth() - 40)) {
                    graphics.drawString(font, line, center - font.width(line) / 2, lineY, CraftingUiStyle.text(), false);
                    lineY += font.lineHeight + 3;
                }
                lineY += 7;
            }
        }
        for (int index = 0, slot = offset * COLUMNS; index < COLUMNS * ROWS && slot < cells.size(); index++, slot++) {
            cells.get(slot).draw(graphics, mainX + layout.cellX(index), mainY + layout.cellY(index),
                    layout.cellWidth(), layout.cellHeight());
        }
    }

    public void renderTooltip(GuiGraphics graphics, Font font, int mouseX, int mouseY, int offset, int originX, int originY) {
        if (!detailsReplaceGrid()) {
            for (int index = 0, slot = offset * COLUMNS; index < COLUMNS * ROWS && slot < cells.size(); index++, slot++) {
                if (overCell(index, mouseX - x, mouseY - y)) {
                    var tooltip = cells.get(slot).tooltip();
                    if (!tooltip.isEmpty()) graphics.renderComponentTooltip(font, tooltip, mouseX - originX, mouseY - originY);
                    break;
                }
            }
        }
        details.tooltip(graphics, mouseX, mouseY, originX, originY, viewportWidth);
    }

    private boolean overCell(int index, int localX, int localY) {
        int cellX = layout.cellX(index), cellY = layout.cellY(index);
        return localX >= cellX && localX < cellX + layout.cellWidth() && localY >= cellY && localY < cellY + layout.cellHeight();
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
    public boolean keyPressed(int key) { return theme.wheelKeyPressed(key); }
    public boolean wheelOpen() { return theme.isWheelOpen(); }
    public void renderWheel(GuiGraphics g, Font font, int width, int height, int mouseX, int mouseY) {
        theme.renderWheel(g, font, width, height, mouseX, mouseY);
    }
}

package com.huanghuang.rsintegration.mods.rs.monitor;

import com.huanghuang.rsintegration.util.SharedText;
import com.huanghuang.rsintegration.client.gui.CraftingUiStyle;
import com.huanghuang.rsintegration.config.CraftingUiColors;
import com.huanghuang.rsintegration.client.gui.ListScrollState;
import com.huanghuang.rsintegration.client.gui.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.ScrollBarStyle;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.mixin.refinedstorage.MonitorTaskAccessor;
import com.refinedmods.refinedstorage.api.network.grid.IGridTab;
import com.refinedmods.refinedstorage.api.render.IElementDrawers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/** 左侧纵向任务选择，不按物品身份合并订单；选择仍调用原生菜单接口。 */
public final class MonitorTaskList extends AbstractWidget {
    private static final int ROW_HEIGHT = 26;
    private final int visibleRows;
    private final int contentWidth;
    private final ListScrollState scroll = new ListScrollState();
    private final ListScrollBar bar;
    private final Consumer<UUID> select;
    private final IElementDrawers drawers;
    private List<IGridTab> tasks = List.of();
    private UUID selected;

    public MonitorTaskList(int x, int y, int width, int height, IElementDrawers drawers, Consumer<UUID> select, Consumer<AbstractWidget> register) {
        super(x, y, width, height, Component.translatable("rsi.monitor.tasks"));
        visibleRows = Math.max(1, (height - 42) / ROW_HEIGHT);
        // 左栏在最后一行结束，底部操作区只属于中间材料和右侧步骤。
        setHeight(20 + ROW_HEIGHT * visibleRows + 2);
        this.drawers = drawers;
        this.select = select;
        int barWidth = width >= 40 ? ScrollBarStyle.WIDTH : ScrollBarStyle.COMPACT_WIDTH;
        int barX = x + width - 2 - barWidth;
        contentWidth = barX - ScrollBarStyle.CONTENT_GAP - (x + 2);
        bar = new ListScrollBar(barX, y + 20, barWidth, ROW_HEIGHT * visibleRows, scroll, () -> {});
        register.accept(this);
        register.accept(bar);
    }

    public void update(List<IGridTab> tasks, UUID selected) {
        boolean changedSelection = !Objects.equals(this.selected, selected);
        this.tasks = List.copyOf(tasks);
        this.selected = selected;
        scroll.range(tasks.size(), visibleRows);
        if (changedSelection) for (int i = 0; i < tasks.size(); i++) if (Objects.equals(id(tasks.get(i)), selected)) scroll.reveal(i);
    }

    public static UUID id(IGridTab task) {
        return task instanceof RsiMonitorTask rsi ? rsi.craftId() : ((MonitorTaskAccessor) task).rsi$id();
    }

    static Component title(IGridTab task) {
        if (task instanceof RsiMonitorTask rsi) return rsi.title();
        var requested = ((MonitorTaskAccessor) task).rsi$requested();
        ItemStack item = requested.getItem();
        if (item != null && !item.isEmpty()) return item.getHoverName();
        FluidStack fluid = requested.getFluid();
        return fluid != null && !fluid.isEmpty() ? fluid.getDisplayName() : Component.empty();
    }

    static Component progress(IGridTab task) {
        if (task instanceof RsiMonitorTask rsi) {
            var snapshot = rsi.snapshot();
            var output = snapshot.outputProgress();
            if (output.known()) {
                return Component.translatable("rsi.monitor.task_output",
                        CompactQuantityFormat.format(output.completed()), CompactQuantityFormat.format(output.total()));
            }
            return SharedText.CRAFT_STEPS.text(
                    CompactQuantityFormat.format(snapshot.completedNodes()), CompactQuantityFormat.format(snapshot.totalNodes()));
        }
        var nativeTask = (MonitorTaskAccessor) task;
        FluidStack fluid = nativeTask.rsi$requested().getFluid();
        String unit = fluid != null && !fluid.isEmpty() ? " mB" : "";
        return Component.literal("×" + CompactQuantityFormat.format(nativeTask.rsi$quantity()) + unit
                + " · " + Math.max(0, Math.min(100, nativeTask.rsi$completionPercentage())) + "%");
    }
    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return bar.mouseDragged(x, y, button, dx, dy);
    }
    @Override public boolean mouseReleased(double x, double y, int button) { return bar.mouseReleased(x, y, button); }

    @Override public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        var font = Minecraft.getInstance().font;
        CraftingUiStyle.raised(graphics, getX(), getY(), width, height, CraftingUiStyle.panel(), CraftingUiStyle.border());
        if (width > 34) {
            String heading = tasks.isEmpty() ? getMessage().getString()
                    : getMessage().getString() + " (" + tasks.size() + ")";
            graphics.drawString(font, CraftingUiStyle.fit(font, heading, width - 26),
                    getX() + 23, getY() + 7, CraftingUiStyle.text(), false);
        }
        CraftingUiStyle.inset(graphics, getX() + 2, getY() + 20, contentWidth, ROW_HEIGHT * visibleRows);
        if (tasks.isEmpty() && contentWidth >= 48) {
            String empty = CraftingUiStyle.fit(font, Component.translatable("rsi.monitor.tasks.empty_short").getString(), contentWidth - 6);
            graphics.drawString(font, empty, getX() + 2 + (contentWidth - font.width(empty)) / 2,
                    getY() + 20 + (ROW_HEIGHT * visibleRows - font.lineHeight) / 2, CraftingUiStyle.muted(), false);
            return;
        }
        for (int row = 0; row < visibleRows; row++) {
            int index = scroll.offset() + row;
            int top = getY() + 20 + row * ROW_HEIGHT;
            boolean current = index < tasks.size() && Objects.equals(id(tasks.get(index)), selected);
            boolean hoveredRow = mouseX >= getX() + 2 && mouseX < getX() + 2 + contentWidth
                    && mouseY >= top && mouseY < top + ROW_HEIGHT;
            MonitorVisualStyle.cell(graphics, getX() + 2, top, contentWidth, ROW_HEIGHT,
                    current ? CraftingUiColors.SELECTED_ROW.argb() : CraftingUiStyle.canvas(), hoveredRow);
            if (current) {
                graphics.fill(getX() + 2, top, getX() + 4, top + ROW_HEIGHT - 1, CraftingUiStyle.accent());
                graphics.fill(getX() + 2, top, getX() + 2 + contentWidth, top + 1, CraftingUiStyle.highlight());
            }
            if (index < tasks.size()) {
                IGridTab task = tasks.get(index);
                int statusColor = CraftingUiStyle.accent();
                float fraction = -1f;
                if (task instanceof RsiMonitorTask rsi) {
                    statusColor = switch (rsi.diagnostics().kind()) {
                        case ATTENTION -> CraftingUiStyle.danger();
                        case RUNNING -> CraftingUiStyle.accent();
                        case SUCCEEDED -> CraftingUiStyle.success();
                        case CANCELLED -> CraftingUiStyle.muted();
                        default -> CraftingUiStyle.warning();
                    };
                    graphics.fill(getX() + 2 + contentWidth - 2, top + 2, getX() + 2 + contentWidth, top + ROW_HEIGHT - 3, statusColor);
                    var snap = rsi.snapshot();
                    if (snap.totalNodes() > 0) fraction = Math.max(0f, Math.min(1f, (float) snap.completedNodes() / snap.totalNodes()));
                } else {
                    int pct = Math.max(0, Math.min(100, ((MonitorTaskAccessor) task).rsi$completionPercentage()));
                    fraction = pct / 100f;
                }
                boolean showText = contentWidth >= 67;
                int iconX = showText ? getX() + 5 : getX() + (contentWidth - 16) / 2 + 2;
                task.drawIcon(graphics, iconX, top + 5, drawers.getItemDrawer(), drawers.getFluidDrawer());
                if (showText) {
                    int textX = getX() + 24;
                    int textWidth = contentWidth - 26;
                    graphics.drawString(font, CraftingUiStyle.fit(font, title(task).getString(), textWidth),
                            textX, top + 3, CraftingUiStyle.text(), false);
                    graphics.drawString(font, CraftingUiStyle.fit(font, progress(task).getString(), textWidth),
                            textX, top + 13, CraftingUiStyle.muted(), false);
                }
                if (fraction >= 0f && contentWidth > 8) {
                    int barW = contentWidth - 6;
                    int fill = Math.round(barW * fraction);
                    graphics.fill(getX() + 4, top + ROW_HEIGHT - 3, getX() + 4 + barW, top + ROW_HEIGHT - 1, CraftingUiStyle.canvas());
                    if (fill > 0) graphics.fill(getX() + 4, top + ROW_HEIGHT - 3, getX() + 4 + fill, top + ROW_HEIGHT - 1, statusColor);
                }
            }
        }
        int hovered = indexAt(mouseX, mouseY);
        if (hovered >= 0) tasks.get(hovered).drawTooltip(font, graphics, mouseX, mouseY);
    }

    private int indexAt(double mouseX, double mouseY) {
        if (mouseX < getX() + 2 || mouseX >= getX() + 2 + contentWidth || mouseY < getY() + 20
                || mouseY >= getY() + 20 + ROW_HEIGHT * visibleRows) return -1;
        int index = scroll.offset() + (int) (mouseY - getY() - 20) / ROW_HEIGHT;
        return index < tasks.size() ? index : -1;
    }
    @Override public void onClick(double mouseX, double mouseY) {
        int index = indexAt(mouseX, mouseY);
        if (index >= 0) select.accept(id(tasks.get(index)));
    }
    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // 标题区留给调色盘，滚动条独立接收焦点和拖拽。
        return mouseY >= getY() + 20 && mouseX < getX() + 2 + contentWidth
                && super.mouseClicked(mouseX, mouseY, button);
    }
    @Override public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!isMouseOver(mouseX, mouseY)) return false;
        scroll.scroll(delta > 0 ? -1 : delta < 0 ? 1 : 0);
        return true;
    }
    @Override protected void updateWidgetNarration(NarrationElementOutput output) { defaultButtonNarrationText(output); }
}

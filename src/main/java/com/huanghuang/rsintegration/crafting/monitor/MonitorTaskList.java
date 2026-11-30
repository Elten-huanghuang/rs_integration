package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.CraftingUiStyle;
import com.huanghuang.rsintegration.config.CraftingUiColors;
import com.huanghuang.rsintegration.client.gui.ListScrollState;
import com.huanghuang.rsintegration.client.gui.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.ScrollBarStyle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/** 左侧纵向任务选择，不按物品身份合并订单。 */
public final class MonitorTaskList extends AbstractWidget {
    private static final int ROW_HEIGHT = 26;
    private final int visibleRows;
    private final int contentWidth;
    private final ListScrollState scroll = new ListScrollState();
    private final ListScrollBar bar;
    private final Consumer<UUID> select;
    private List<MonitorTaskView> tasks = List.of();
    private UUID selected;

    public MonitorTaskList(int x, int y, int width, int height, Consumer<UUID> select, Consumer<AbstractWidget> register) {
        super(x, y, width, height, Component.translatable("rsi.monitor.tasks"));
        visibleRows = Math.max(1, (height - 42) / ROW_HEIGHT);
        // 左栏在最后一行结束，底部操作区只属于中间材料和右侧步骤。
        setHeight(20 + ROW_HEIGHT * visibleRows + 2);
        this.select = select;
        int barWidth = width >= 40 ? ScrollBarStyle.WIDTH : ScrollBarStyle.COMPACT_WIDTH;
        int barX = x + width - 2 - barWidth;
        contentWidth = barX - ScrollBarStyle.CONTENT_GAP - (x + 2);
        bar = new ListScrollBar(barX, y + 20, barWidth, ROW_HEIGHT * visibleRows, scroll, () -> {});
        register.accept(this);
        register.accept(bar);
    }

    public record ViewState(UUID selected, int offset) {}

    public ViewState viewState() { return new ViewState(selected, scroll.offset()); }

    public void update(List<MonitorTaskView> tasks, UUID selected, ViewState previous) {
        boolean changedSelection = !Objects.equals(this.selected, selected);
        this.tasks = List.copyOf(tasks);
        this.selected = selected;
        scroll.range(tasks.size(), visibleRows);
        if (previous != null && Objects.equals(previous.selected(), selected)) {
            scroll.offset(previous.offset());
        } else if (changedSelection) {
            for (int i = 0; i < tasks.size(); i++) if (tasks.get(i).id().equals(selected)) {
                scroll.reveal(i);
                break;
            }
        }
    }
    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return bar.mouseDragged(x, y, button, dx, dy);
    }
    @Override public boolean mouseReleased(double x, double y, int button) { return bar.mouseReleased(x, y, button); }

    @Override public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        var font = Minecraft.getInstance().font;
        CraftingUiStyle.raised(graphics, getX(), getY(), width, height, CraftingUiStyle.panel(), CraftingUiStyle.border());
        String heading = tasks.isEmpty() ? getMessage().getString() : getMessage().getString() + " (" + tasks.size() + ")";
        if (width > 34) graphics.drawString(font, CraftingUiStyle.fit(font, heading, width - 26),
                getX() + 23, getY() + 7, CraftingUiStyle.text(), false);
        CraftingUiStyle.inset(graphics, getX() + 2, getY() + 20, contentWidth, ROW_HEIGHT * visibleRows);
        for (int row = 0; row < visibleRows; row++) {
            int index = scroll.offset() + row;
            int top = getY() + 20 + row * ROW_HEIGHT;
            boolean current = index < tasks.size() && tasks.get(index).id().equals(selected);
            boolean hoveredRow = mouseX >= getX() + 2 && mouseX < getX() + 2 + contentWidth
                    && mouseY >= top && mouseY < top + ROW_HEIGHT;
            MonitorVisualStyle.cell(graphics, getX() + 2, top, contentWidth, ROW_HEIGHT,
                    current ? CraftingUiColors.SELECTED_ROW.argb() : CraftingUiStyle.canvas(), hoveredRow);
            if (current) {
                graphics.fill(getX() + 2, top, getX() + 4, top + ROW_HEIGHT - 1, CraftingUiStyle.accent());
                graphics.fill(getX() + 2, top, getX() + 2 + contentWidth, top + 1, CraftingUiStyle.highlight());
            }
            if (index < tasks.size()) {
                var task = tasks.get(index);
                int statusColor = CraftingUiStyle.accent();
                if (task.diagnosis() != null) {
                    statusColor = switch (task.diagnosis()) {
                        case ATTENTION -> CraftingUiStyle.danger();
                        case RUNNING -> CraftingUiStyle.accent();
                        case SUCCEEDED -> CraftingUiStyle.success();
                        case CANCELLED -> CraftingUiStyle.muted();
                        default -> CraftingUiStyle.warning();
                    };
                    graphics.fill(getX() + 2 + contentWidth - 2, top + 2, getX() + 2 + contentWidth, top + ROW_HEIGHT - 3, statusColor);
                }
                boolean showText = contentWidth >= 67;
                int iconX = showText ? getX() + 5 : getX() + (contentWidth - 16) / 2 + 2;
                task.icon().draw(graphics, iconX, top + 5);
                if (showText) {
                    int textX = getX() + 24;
                    int textWidth = contentWidth - 26;
                    graphics.drawString(font, CraftingUiStyle.fit(font, task.title().getString(), textWidth),
                            textX, top + 3, CraftingUiStyle.text(), false);
                    graphics.drawString(font, CraftingUiStyle.fit(font, task.progress().getString(), textWidth),
                            textX, top + 13, CraftingUiStyle.muted(), false);
                }
                if (task.fraction() >= 0) {
                    int barWidth = contentWidth - 6;
                    int fill = Math.round(barWidth * Math.min(1f, task.fraction()));
                    int barX = getX() + 5, barY = top + ROW_HEIGHT - 3;
                    graphics.fill(barX, barY, barX + barWidth, barY + 2, CraftingUiStyle.canvas());
                    if (fill > 0) graphics.fill(barX, barY, barX + fill, barY + 2, statusColor);
                }
            }
        }
        int hovered = indexAt(mouseX, mouseY);
        if (hovered >= 0) tasks.get(hovered).tooltip().draw(font, graphics, mouseX, mouseY);
    }

    private int indexAt(double mouseX, double mouseY) {
        if (mouseX < getX() + 2 || mouseX >= getX() + 2 + contentWidth || mouseY < getY() + 20
                || mouseY >= getY() + 20 + ROW_HEIGHT * visibleRows) return -1;
        int index = scroll.offset() + (int) (mouseY - getY() - 20) / ROW_HEIGHT;
        return index < tasks.size() ? index : -1;
    }
    @Override public void onClick(double mouseX, double mouseY) {
        int index = indexAt(mouseX, mouseY);
        if (index >= 0) select.accept(tasks.get(index).id());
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

package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/** 左侧纵向运行任务列表（内嵌于统一主窗体内），不按物品身份合并订单。 */
public final class MonitorTaskList extends AbstractWidget {
    private static final int HEADER_H = 13;
    private static final int WELL_PAD = 3;
    private static final int ROW_GAP = 3;
    private static final int ROW_HEIGHT = 30;
    private static final int ROW_STRIDE = ROW_HEIGHT + ROW_GAP;

    private final int visibleRows;
    private final int wellTop;
    private final int wellHeight;
    private final int contentWidth;
    private final ListScrollState scroll = new ListScrollState();
    private final ListScrollBar bar;
    private final Consumer<UUID> select;
    private List<MonitorTaskView> tasks = List.of();
    private UUID selected;

    public MonitorTaskList(int x, int y, int width, int height, Consumer<UUID> select, Consumer<AbstractWidget> register) {
        super(x, y, width, height, Component.translatable("rsi.monitor.tasks"));
        this.select = select;
        this.wellTop = y + HEADER_H;
        this.wellHeight = Math.max(ROW_HEIGHT + WELL_PAD * 2, height - HEADER_H);
        this.visibleRows = Math.max(1, (wellHeight - WELL_PAD * 2 + ROW_GAP) / ROW_STRIDE);
        int barWidth = width >= 40 ? ScrollBarStyle.WIDTH : ScrollBarStyle.COMPACT_WIDTH;
        int barX = x + width - WELL_PAD - barWidth;
        this.contentWidth = Math.max(20, barX - ScrollBarStyle.CONTENT_GAP - (x + WELL_PAD));
        this.bar = new ListScrollBar(barX, wellTop + WELL_PAD, barWidth,
                Math.max(16, wellHeight - WELL_PAD * 2), scroll, () -> {});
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
            for (int i = 0; i < tasks.size(); i++) {
                if (tasks.get(i).id().equals(selected)) {
                    scroll.reveal(i);
                    break;
                }
            }
        }
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return bar.mouseDragged(x, y, button, dx, dy);
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        return bar.mouseReleased(x, y, button);
    }

    @Override public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        var font = Minecraft.getInstance().font;
        // 栏标题 + 计数
        String heading = getMessage().getString();
        String countText = tasks.isEmpty() ? "" : String.valueOf(tasks.size());
        int countW = countText.isEmpty() ? 0 : font.width(countText) + 4;
        graphics.drawString(font, PlanWorkspaceChrome.fitText(font, heading, Math.max(12, width - countW)),
                getX() + 1, getY() + 2, Color.MUTED.value(), false);
        if (!countText.isEmpty() && width >= 48) {
            graphics.drawString(font, countText, getX() + width - font.width(countText) - 1,
                    getY() + 2, Color.MUTED.value(), false);
        }

        // 内凹列表槽
        PlanUiDraw.well(graphics, getX(), wellTop, width, wellHeight);
        if (tasks.isEmpty()) {
            String empty = PlanWorkspaceChrome.fitText(font,
                    Component.translatable("rsi.monitor.subtitle.empty").getString(), contentWidth - 4);
            graphics.drawString(font, empty,
                    getX() + WELL_PAD + Math.max(0, (contentWidth - font.width(empty)) / 2),
                    wellTop + wellHeight / 2 - font.lineHeight / 2, Color.MUTED.value(), false);
            return;
        }

        int listX = getX() + WELL_PAD;
        int listY = wellTop + WELL_PAD;
        for (int row = 0; row < visibleRows; row++) {
            int index = scroll.offset() + row;
            if (index >= tasks.size()) break;
            int top = listY + row * ROW_STRIDE;
            if (top + ROW_HEIGHT > wellTop + wellHeight - WELL_PAD + 1) break;
            var task = tasks.get(index);
            boolean current = task.id().equals(selected);
            boolean hoveredRow = mouseX >= listX && mouseX < listX + contentWidth
                    && mouseY >= top && mouseY < top + ROW_HEIGHT;
            boolean alert = task.diagnosis() == MonitorDiagnostics.Kind.ATTENTION;
            int stripe = statusStripe(task.diagnosis());

            MonitorVisualStyle.row(graphics, listX, top, contentWidth, ROW_HEIGHT,
                    MonitorVisualStyle.statusFill(materialStyle(task.diagnosis()), stripe, current, hoveredRow),
                    ControlCenterChrome.cardBorder(current, hoveredRow, alert),
                    stripe);

            boolean showText = contentWidth >= 56;
            int slotSize = 20;
            int slotX = showText ? listX + 5 : listX + (contentWidth - slotSize) / 2;
            int slotY = top + (ROW_HEIGHT - slotSize - (task.fraction() >= 0
                    ? MonitorVisualStyle.ROW_PROGRESS_HEIGHT + MonitorVisualStyle.PROGRESS_BOTTOM_PAD : 0)) / 2;
            MonitorVisualStyle.iconSeat(graphics, slotX, slotY, slotSize);
            task.icon().draw(graphics, slotX + 2, slotY + 2);

            if (showText) {
                int textX = slotX + slotSize + 4;
                int textW = Math.max(12, listX + contentWidth - textX - 4);
                graphics.drawString(font, PlanWorkspaceChrome.fitText(font, task.title().getString(), textW),
                        textX, top + 4, Color.TEXT.value(), false);
                graphics.drawString(font, PlanWorkspaceChrome.fitText(font, task.progress().getString(), textW),
                        textX, top + 14, alert ? Color.ERROR.value() : Color.MUTED.value(), false);
            }
            if (task.fraction() >= 0) {
                ControlCenterChrome.drawProgressBar(graphics, listX + 4, top + ROW_HEIGHT
                                - MonitorVisualStyle.PROGRESS_BOTTOM_PAD - MonitorVisualStyle.ROW_PROGRESS_HEIGHT,
                        Math.max(4, contentWidth - 8), MonitorVisualStyle.ROW_PROGRESS_HEIGHT, task.fraction(), stripe);
            }
        }
    }

    public boolean renderTooltip(GuiGraphics graphics, Font font, int mouseX, int mouseY, int originX, int originY) {
        if (!visible) return false;
        int hovered = indexAt(mouseX, mouseY);
        if (hovered < 0) return false;
        tasks.get(hovered).tooltip().draw(font, graphics, mouseX - originX, mouseY - originY);
        return true;
    }

    static int statusStripe(MonitorDiagnostics.Kind kind) {
        return MonitorVisualStyle.materialStatusColor(materialStyle(kind));
    }

    private static MonitorCellStyle materialStyle(MonitorDiagnostics.Kind kind) {
        if (kind == null) return MonitorCellStyle.STORED;
        return switch (kind) {
            case ATTENTION -> MonitorCellStyle.BLOCKED;
            case RUNNING -> MonitorCellStyle.RUNNING;
            case SUCCEEDED -> MonitorCellStyle.COMPLETED;
            case CANCELLED -> MonitorCellStyle.STORED;
            case STOPPING -> MonitorCellStyle.STOPPING;
            case QUEUED, DEPENDENCIES, PREPARING -> MonitorCellStyle.SCHEDULED;
        };
    }

    static int statusTextColor(MonitorDiagnostics.Kind kind) {
        if (kind == null) return Color.ACCENT.value();
        return switch (kind) {
            case ATTENTION -> Color.ERROR.value();
            case RUNNING -> (CraftingUiTheme.current() == CraftingUiTheme.QUARTZ ? Color.READY : Color.ACCENT).value();
            case SUCCEEDED -> Color.READY.value();
            case CANCELLED -> Color.MUTED.value();
            case STOPPING -> Color.REFERENCE.value();
            default -> Color.WARNING.value();
        };
    }

    private int indexAt(double mouseX, double mouseY) {
        int listX = getX() + WELL_PAD;
        int listY = wellTop + WELL_PAD;
        if (mouseX < listX || mouseX >= listX + contentWidth
                || mouseY < listY || mouseY >= wellTop + wellHeight - WELL_PAD) return -1;
        int localY = (int) (mouseY - listY);
        int row = localY / ROW_STRIDE;
        if (row >= visibleRows || localY % ROW_STRIDE >= ROW_HEIGHT) return -1;
        int index = scroll.offset() + row;
        return index < tasks.size() ? index : -1;
    }

    @Override public void onClick(double mouseX, double mouseY) {
        int index = indexAt(mouseX, mouseY);
        if (index >= 0) select.accept(tasks.get(index).id());
    }

    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        return indexAt(mouseX, mouseY) >= 0 && super.mouseClicked(mouseX, mouseY, button);
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!isMouseOver(mouseX, mouseY)) return false;
        scroll.scroll(delta > 0 ? -1 : delta < 0 ? 1 : 0);
        return true;
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) { defaultButtonNarrationText(output); }
}

package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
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

    private final boolean moon;
    private final int rowHeight;
    private final int rowStride;
    private final int padding;
    private final int visibleRows;
    private final int wellTop;
    private final int wellHeight;
    private final int contentWidth;
    private final ListScrollState scroll = new ListScrollState();
    private final ListScrollBar bar;
    private final Consumer<UUID> select;
    private List<MonitorTaskView> tasks = List.of();
    private UUID selected;
    private int alerts;

    public MonitorTaskList(int x, int y, int width, int height, Consumer<UUID> select, Consumer<AbstractWidget> register) {
        this(x, y, width, height, select, register, false);
    }

    MonitorTaskList(int x, int y, int width, int height, Consumer<UUID> select,
                    Consumer<AbstractWidget> register, boolean moon) {
        super(x, y, width, height, Component.translatable(moon ? "rsi.monitor.center.tasks" : "rsi.monitor.tasks"));
        this.moon = moon;
        this.rowHeight = moon ? Math.max(34, Math.min(45, (height - 24) / 5 - 5)) : ROW_HEIGHT;
        this.rowStride = moon ? rowHeight + 5 : ROW_STRIDE;
        this.padding = moon ? 0 : WELL_PAD;
        this.select = select;
        this.wellTop = y + (moon ? 23 : HEADER_H);
        this.wellHeight = Math.max(rowHeight + padding * 2, height - (wellTop - y));
        this.visibleRows = Math.max(1, (wellHeight - padding * 2 + rowStride - rowHeight) / rowStride);
        int barWidth = moon ? 5 : width >= 40 ? ScrollBarStyle.WIDTH : ScrollBarStyle.COMPACT_WIDTH;
        int barX = x + width - padding - barWidth;
        this.contentWidth = Math.max(20, barX - ScrollBarStyle.CONTENT_GAP - (x + padding));
        this.bar = new ListScrollBar(barX, wellTop + padding, barWidth,
                Math.max(16, wellHeight - padding * 2), scroll, () -> {});
        register.accept(this);
        register.accept(bar);
    }

    public record ViewState(UUID selected, int offset) {}

    public ViewState viewState() { return new ViewState(selected, scroll.offset()); }

    public void update(List<MonitorTaskView> tasks, UUID selected, ViewState previous) {
        update(tasks, selected, previous, 0);
    }

    void update(List<MonitorTaskView> tasks, UUID selected, ViewState previous, int alerts) {
        this.alerts = alerts;
        boolean changedSelection = !Objects.equals(this.selected, selected);
        this.tasks = List.copyOf(tasks);
        this.selected = selected;
        scroll.range(tasks.size(), visibleRows);
        if (moon) bar.visible = scroll.maximum() > 0;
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
        if (moon) {
            renderCards(graphics, font, mouseX, mouseY);
            return;
        }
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
        MonitorVisualStyle.well(graphics, getX(), wellTop, width, wellHeight);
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

    private int rowWidth() { return moon && scroll.maximum() == 0 ? width : contentWidth; }

    private void renderCards(GuiGraphics g, Font font, int mx, int my) {
        int x = getX(), w = rowWidth();
        int right = x + width;
        MonitorMoonlight.badge(g, font, right, getY() + 2, tasks.size());
        right -= font.width(Integer.toString(tasks.size())) + 11;
        if (alerts > 0) {
            String n = Integer.toString(alerts);
            int numberX = right - font.width(n);
            PlanControlIcon.ALERT.paint(g, numberX - 8, getY() + 8, 10, Color.ERROR.value());
            g.drawString(font, n, numberX, getY() + 4, Color.ERROR.value(), false);
            right = numberX - 18;
        }
        PlanSurface.strong(g, font, PlanWorkspaceChrome.fitText(font, getMessage().getString(), right - x - 1),
                x + 1, getY() + 4, Color.TEXT.value());
        if (tasks.isEmpty()) {
            String text = PlanWorkspaceChrome.fitText(font, Component.translatable("rsi.monitor.subtitle.empty").getString(), w);
            g.drawString(font, text, x + (w - font.width(text)) / 2, wellTop + 10, Color.MUTED.value(), false);
            return;
        }
        int over = indexAt(mx, my);
        for (int row = 0; row < visibleRows && scroll.offset() + row < tasks.size(); row++) {
            int index = scroll.offset() + row;
            var task = tasks.get(index);
            int top = wellTop + row * rowStride;
            boolean picked = task.id().equals(selected);
            MonitorMoonlight.card(g, x, top, w, rowHeight, picked, over == index);
            boolean hasBar = task.fraction() >= 0 && !MonitorMoonlight.finished(task);
            int cy = top + (rowHeight - (hasBar ? 6 : 0)) / 2;
            int inset = w > 110 ? 7 : 4;
            task.icon().draw(g, x + inset, cy - 8);
            int textX = x + inset + 20, rowRight = x + w - inset, space = rowRight - textX;
            PlanSurface.strong(g, font, PlanWorkspaceChrome.fitText(font, task.title().getString(), space),
                    textX, cy - 10, Color.TEXT.value());
            String status = MonitorMoonlight.status(task);
            String progress = MonitorMoonlight.counter(task);
            int counterWidth = font.width(progress);
            if (counterWidth + 22 < space) {
                g.drawString(font, progress, rowRight - counterWidth, cy + 2, Color.MUTED.value(), false);
                space -= counterWidth + 3;
            }
            g.drawString(font, PlanWorkspaceChrome.fitText(font, status, space), textX, cy + 2,
                    MonitorMoonlight.tone(task).value(), false);
            if (hasBar) MonitorMoonlight.track(g, x + inset, top + rowHeight - 6, w - inset * 2, 2, task.fraction());
        }
    }

    boolean overHeading(double x, double y) {
        return x >= getX() && x < getX() + width && y >= getY() && y < wellTop;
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
        int listX = getX() + padding;
        int listY = wellTop + padding;
        if (mouseX < listX || mouseX >= listX + rowWidth()
                || mouseY < listY || mouseY >= wellTop + wellHeight - padding) return -1;
        int localY = (int) (mouseY - listY);
        int row = localY / rowStride;
        if (row >= visibleRows || localY % rowStride >= rowHeight) return -1;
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

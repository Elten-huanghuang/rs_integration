package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.ListScrollState;
import com.huanghuang.rsintegration.client.gui.ScrollBarStyle;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.plan.PlanTooltips;
import com.huanghuang.rsintegration.crafting.plan.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.plan.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** 右栏步骤详情、执行诊断与上游依赖追踪（统一 5 层工业卡片 + PlanFlatEditBox 拼音搜索）。 */
public final class MonitorDetailsPanel {
    public record ViewState(UUID taskId, int nodeId, List<Integer> history, int listOffset, int offset) {}

    private static final int HEADER_H = 13;
    private static final int WELL_PAD = 3;
    private static final int ROW_GAP = 3;
    private static final int NATIVE_ROW_HEIGHT = 32;
    private static final int RSI_ROW_HEIGHT = 42;
    private static final int DETAIL_ROW_HEIGHT = 32;
    private static final int FILTER_MIN_WIDTH = 40;
    private static final int CONTROL_GAP = 4;

    private final int x, y, width, height;
    private final int barWidth;
    private final int contentWidth;
    private final IntConsumer revealElement;
    private final PlanFlatEditBox search;
    private final int searchWidth;
    private final FlatButton filter;
    private final FlatButton diagnosis;
    private final FlatButton back;
    private final FlatButton stepList;
    private final ListScrollState scrollState = new ListScrollState();
    private final ListScrollBar scrollBar;
    private final Deque<Integer> detailHistory = new ArrayDeque<>();

    private ViewState pendingView;
    private MonitorDependencyDetails dependencies;
    private int selectedNodeId = -1;
    private int listOffset;
    private List<MonitorDependencyDetails.Row> detailRows = List.of();
    private MonitorDiagnostics.Group focusedGroup;
    private List<MonitorStepEntry> entries = List.of();
    private List<MonitorStepEntry> filtered = List.of();
    private Object lastTask;
    private MonitorExecution execution;
    private CraftProgressSnapshot lastSnapshot;
    private UUID lastTaskId;
    private int offset;
    private boolean onlyActive = true;
    private boolean visible;
    private int detailedNodes;
    private int totalNodes;
    private int headerRightReserve;

    public MonitorDetailsPanel(int x, int y, int width, int height,
                               Consumer<AbstractWidget> register, IntConsumer revealElement,
                               String query, boolean onlyActive) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.barWidth = ScrollBarStyle.COMPACT_WIDTH;
        this.contentWidth = Math.max(40, width - WELL_PAD * 2 - barWidth - 2);
        this.revealElement = revealElement;
        this.onlyActive = onlyActive;

        var font = Minecraft.getInstance().font;
        int filterW = Math.max(FILTER_MIN_WIDTH, Math.min(50, width / 3));
        this.searchWidth = Math.max(48, width - filterW - CONTROL_GAP);

        search = new PlanFlatEditBox(font, x + 5, y + 20, Math.max(12, searchWidth - 18), 10,
                Component.translatable("rsi.monitor.search"));
        search.setMaxLength(128);
        search.setHint(Component.translatable("rsi.monitor.search_hint"));
        search.setValue(query);
        search.setResponder(value -> refilter(false));
        register.accept(search);

        filter = new FlatButton(x + searchWidth + CONTROL_GAP, y + 15, filterW, 18, filterLabel(), button -> {
            this.onlyActive = !this.onlyActive;
            button.setMessage(filterLabel());
            updateFilterButton();
            refilter(false);
        });
        updateFilterButton();
        register.accept(filter);

        diagnosis = new FlatButton(x, y + HEADER_H + 1, width, 18, Component.empty(), button -> {
            if (execution == null) return;
            showList();
            var diagnostics = execution.diagnostics();
            focusedGroup = focusedGroup != null ? null : diagnostics.groups().stream()
                    .filter(group -> group.kind() == diagnostics.kind() && group.reason() == diagnostics.reason())
                    .findFirst().orElse(null);
            updateDiagnosisButton();
            refilter(false);
        });
        diagnosis.visible = false;
        register.accept(diagnosis);

        int backW = (width - 4) / 2;
        back = new FlatButton(x, y + 46, backW, 18, Component.translatable("rsi.monitor.wait.back"), button -> {
            if (detailHistory.isEmpty()) showList();
            else selectNode(detailHistory.removeLast(), false);
        }).tip(PlanTooltips.action(
                "rsi.monitor.wait.back",
                "rsi.monitor.wait.back.tooltip_body",
                "rsi.monitor.wait.back.tooltip_hint"));

        stepList = new FlatButton(x + backW + 4, y + 46, width - backW - 4, 18,
                Component.translatable("rsi.monitor.steps"), button -> showList())
                .tip(PlanTooltips.action(
                        "rsi.monitor.steps",
                        "rsi.monitor.steps.tooltip_body",
                        "rsi.monitor.steps.tooltip_hint"));

        register.accept(back);
        register.accept(stepList);

        scrollBar = new ListScrollBar(x + width - WELL_PAD - barWidth, y + 42, barWidth,
                Math.max(16, height - 48), scrollState, () -> {
            offset = scrollState.offset();
            scroll(0);
        });
        register.accept(scrollBar);
        layoutControls();
    }

    public void setHeaderRightReserve(int reservePx) {
        this.headerRightReserve = Math.max(0, reservePx);
    }

    public void tick() {
        if (visible && search.visible) search.tick();
    }

    private void focusSearch(boolean focused) {
        search.setFocused(focused);
        var screen = Minecraft.getInstance().screen;
        if (screen == null) return;
        if (focused) screen.setFocused(search);
        else if (screen.getFocused() == search) screen.setFocused(null);
    }

    public String query() { return search.getValue(); }
    public boolean onlyActive() { return onlyActive; }
    public boolean visible() { return visible; }
    public boolean searchFocused() { return visible && search.visible && search.isFocused(); }

    public ViewState viewState() {
        return pendingView != null ? pendingView
                : new ViewState(lastTaskId, selectedNodeId, List.copyOf(detailHistory), listOffset, offset);
    }

    public void restoreViewState(ViewState state) { pendingView = state; }

    private Component filterLabel() {
        return onlyActive ? Component.translatable("rsi.monitor.active_steps") : SharedText.ALL.text();
    }

    private void updateFilterButton() {
        filter.style(onlyActive ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        filter.tip(PlanTooltips.of(
                PlanTooltips.keyValueTitle(onlyActive ? ChatFormatting.AQUA : ChatFormatting.WHITE,
                        "rsi.monitor.filter.title", filterLabel()),
                PlanTooltips.body(onlyActive ? "rsi.monitor.filter.active_body" : "rsi.monitor.filter.all_body"),
                PlanTooltips.hint("rsi.monitor.filter.toggle_hint")));
    }

    private int rowHeight() {
        return selectedNodeId >= 0 ? DETAIL_ROW_HEIGHT
                : execution != null ? RSI_ROW_HEIGHT : NATIVE_ROW_HEIGHT;
    }

    private int rowStride() { return rowHeight() + ROW_GAP; }
    private int diagnosisY() { return y + HEADER_H + 1; }
    private int timingY() { return diagnosisY() + 20; }
    private int controlsY() { return execution != null ? timingY() + 11 : y + HEADER_H + 1; }
    private int listWellY() { return controlsY() + 21; }
    private int listWellHeight() { return Math.max(rowHeight() + WELL_PAD * 2, y + height - listWellY()); }
    private int visibleRows() {
        return Math.max(1, (listWellHeight() - WELL_PAD * 2 + ROW_GAP) / rowStride());
    }

    private void layoutControls() {
        search.visible = filter.visible = visible && selectedNodeId < 0;
        back.visible = stepList.visible = visible && selectedNodeId >= 0;
        int cy = controlsY();
        search.setY(cy + 5);
        filter.setY(cy);
        back.setY(cy);
        stepList.setY(cy);
        diagnosis.setY(diagnosisY());
        scrollBar.setY(listWellY() + WELL_PAD);
        scrollBar.setHeight(Math.max(16, listWellHeight() - WELL_PAD * 2));
    }

    private void updateDiagnosisButton() {
        diagnosis.visible = visible && execution != null;
        if (execution != null) {
            var diag = execution.diagnostics();
            diagnosis.active = focusedGroup != null || !diag.focusKeys().isEmpty();
            diagnosis.setMessage(focusedGroup == null ? diag.label()
                    : Component.translatable("rsi.monitor.diagnosis.focused", focusedGroup.keys().size()));
            diagnosis.style(focusedGroup != null
                    ? FlatButton.Style.SELECTED
                    : diag.kind() == MonitorDiagnostics.Kind.ATTENTION
                    ? FlatButton.Style.DANGER : FlatButton.Style.NORMAL);
            // 诊断按钮提示采用实时快照内容（在 tooltip() 内动态渲染完整多行详情）
            diagnosis.tip(List.of());
        }
    }

    public void setVisible(boolean visible) {
        this.visible = visible;
        scrollBar.visible = visible;
        if (!visible) focusSearch(false);
        updateDiagnosisButton();
        layoutControls();
    }

    public void update(Object task, UUID taskId, MonitorExecution execution,
                       Supplier<List<MonitorStepEntry>> nativeSteps) {
        this.execution = execution;
        var snapshot = execution == null ? null : execution.snapshot();
        if (Objects.equals(lastTaskId, taskId)
                && (snapshot != null ? snapshot == lastSnapshot : task == lastTask && lastSnapshot == null)) return;
        boolean sameTask = Objects.equals(lastTaskId, taskId);
        lastTask = task;
        lastTaskId = taskId;
        lastSnapshot = snapshot;
        if (!sameTask) {
            focusedGroup = null;
            selectedNodeId = -1;
            detailHistory.clear();
            entries = List.of();
            listOffset = 0;
        }
        if (execution != null) {
            entries = MonitorStepEntry.stabilize(entries, MonitorStepEntry.filter(MonitorStepEntry.forRsi(snapshot), "", false));
            dependencies = new MonitorDependencyDetails(snapshot);
            if (selectedNodeId >= 0) detailRows = dependencies.rows(selectedNodeId);
            detailedNodes = snapshot.nodes().size();
            totalNodes = snapshot.totalNodes();
            if (focusedGroup != null) {
                var previous = focusedGroup;
                focusedGroup = execution.diagnostics().groups().stream()
                        .filter(group -> group.kind() == previous.kind() && group.reason() == previous.reason())
                        .findFirst().orElse(null);
            }
        } else {
            focusedGroup = null;
            entries = task == null ? List.of() : nativeSteps.get();
            dependencies = null;
            detailRows = List.of();
            detailedNodes = totalNodes = entries.size();
        }
        layoutControls();
        updateDiagnosisButton();
        refilter(sameTask);
        if (pendingView != null) {
            var state = pendingView;
            pendingView = null;
            if (Objects.equals(state.taskId(), taskId)) {
                listOffset = state.listOffset();
                if (state.nodeId() >= 0 && execution != null) {
                    selectNode(state.nodeId(), false);
                    detailHistory.addAll(state.history());
                }
                offset = state.offset();
                scroll(0);
            }
        }
    }

    private void refilter(boolean keepAnchor) {
        String anchor = keepAnchor && offset < filtered.size() ? filtered.get(offset).key() : null;
        filtered = MonitorStepEntry.filterInOrder(entries, search.getValue(), onlyActive);
        if (focusedGroup != null) {
            filtered = filtered.stream().filter(entry -> focusedGroup.keys().contains(entry.key())).toList();
        }
        if (!keepAnchor && selectedNodeId < 0) offset = 0;
        if (anchor != null && selectedNodeId < 0) {
            for (int i = 0; i < filtered.size(); i++) {
                if (filtered.get(i).key().equals(anchor)) { offset = i; break; }
            }
        }
        scroll(0);
    }

    private void scroll(int delta) {
        scrollState.range(selectedNodeId >= 0 ? detailRows.size() : filtered.size(), visibleRows());
        scrollState.offset(offset + delta);
        offset = scrollState.offset();
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int wellY = listWellY();
        if (!visible || mouseX < x || mouseX >= x + width
                || mouseY < wellY || mouseY >= wellY + listWellHeight()) return false;
        if (delta != 0) scroll(delta > 0 ? -1 : 1);
        return true;
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!visible || button != 0) return false;
        // 搜索框清空按钮 & 点击聚焦
        int cy = controlsY();
        if (selectedNodeId < 0 && mouseX >= x && mouseX < x + searchWidth && mouseY >= cy && mouseY < cy + 18) {
            if (!search.getValue().isEmpty() && mouseX >= x + searchWidth - 14) {
                search.setValue("");
                return true;
            }
            focusSearch(true);
            search.mouseClicked(mouseX, mouseY, button);
            return true;
        }
        int listX = x + WELL_PAD;
        int listY = listWellY() + WELL_PAD;
        int wellBottom = listWellY() + listWellHeight() - WELL_PAD;
        if (mouseX < listX || mouseX >= listX + contentWidth || mouseY < listY || mouseY >= wellBottom) {
            if (search.isFocused()) focusSearch(false);
            return false;
        }
        focusSearch(false);
        int localY = (int) (mouseY - listY);
        int row = localY / rowStride();
        if (row >= visibleRows() || localY % rowStride() >= rowHeight()) return true;
        int index = offset + row;
        if (selectedNodeId >= 0) {
            if (index < detailRows.size() && detailRows.get(index).targetNodeId() >= 0) {
                selectNode(detailRows.get(index).targetNodeId(), true);
            }
            return true;
        }
        if (index < filtered.size()) {
            var entry = filtered.get(index);
            if (execution != null) {
                listOffset = offset;
                detailHistory.clear();
                selectNode(execution.snapshot().nodes().get(entry.elementIndex()).nodeId(), false);
            }
            int element = execution != null ? execution.materialIndex(entry.item()) : entry.elementIndex();
            if (element >= 0) revealElement.accept(element);
        }
        return true;
    }

    public boolean keyPressed(int key, int scan, int modifiers) {
        if (!searchFocused()) return false;
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (!search.getValue().isEmpty()) {
                search.setValue("");
                return true;
            }
            focusSearch(false);
            return true;
        }
        if (search.keyPressed(key, scan, modifiers)) return true;
        // 拦截物品栏快捷键（如 E）防止输入搜索时意外关闭容器
        return key != GLFW.GLFW_KEY_TAB;
    }

    public boolean charTyped(char character, int modifiers) {
        if (!searchFocused()) return false;
        return search.charTyped(character, modifiers);
    }

    private void selectNode(int nodeId, boolean remember) {
        if (remember && selectedNodeId >= 0) detailHistory.addLast(selectedNodeId);
        selectedNodeId = nodeId;
        focusSearch(false);
        detailRows = dependencies.rows(nodeId);
        offset = 0;
        layoutControls();
        scroll(0);
    }

    private void showList() {
        if (selectedNodeId < 0) return;
        selectedNodeId = -1;
        detailHistory.clear();
        offset = listOffset;
        layoutControls();
        scroll(0);
    }

    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return visible && scrollBar.mouseDragged(x, y, button, dx, dy);
    }

    public boolean mouseReleased(double x, double y, int button) {
        return scrollBar.mouseReleased(x, y, button);
    }

    public void render(GuiGraphics graphics, int mouseX, int mouseY, MonitorIcon.FluidDrawer fluids) {
        if (!visible) return;
        search.setTextColor(Color.TEXT.value());
        search.setTextColorUneditable(Color.MUTED.value());
        var font = Minecraft.getInstance().font;

        // 栏标题 + 状态/步数
        int headerRight = x + width - headerRightReserve;
        if (execution != null) {
            int statusColor = MonitorTaskList.statusColor(execution.diagnostics().kind());
            String category = PlanWorkspaceChrome.fitText(font,
                    execution.diagnostics().category().getString(), Math.max(24, (headerRight - x) / 2));
            String heading = Component.translatable(selectedNodeId >= 0
                    ? "rsi.monitor.steps" : "rsi.monitor.diagnosis.heading").getString();
            int rightX = headerRight - (detailedNodes < totalNodes ? 9 : 0);
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, heading,
                    Math.max(16, rightX - x - font.width(category) - 6)), x + 1, y + 2, Color.MUTED.value(), false);
            graphics.drawString(font, category, rightX - font.width(category), y + 2, statusColor, false);
            if (detailedNodes < totalNodes) {
                graphics.drawString(font, "+", headerRight - font.width("+"), y + 2, Color.WARNING.value(), false);
            }
            // 耗时行
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font,
                    MonitorDiagnostics.timingLabel(execution.snapshot()).getString(), width - 2),
                    x + 1, timingY(), Color.MUTED.value(), false);
        } else {
            String heading = Component.translatable("rsi.monitor.steps").getString();
            String countStr = entries.isEmpty() ? "" : filtered.size() + "/" + entries.size();
            int countW = countStr.isEmpty() ? 0 : font.width(countStr) + 4;
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, heading, Math.max(16, headerRight - x - countW)),
                    x + 1, y + 2, Color.MUTED.value(), false);
            if (!countStr.isEmpty()) {
                graphics.drawString(font, countStr, headerRight - font.width(countStr), y + 2, Color.MUTED.value(), false);
            }
        }

        // 搜索框凹槽 + 聚焦边框 + 清空叉号
        if (selectedNodeId < 0) {
            int cy = controlsY();
            PlanUiDraw.well(graphics, x, cy, searchWidth, 18);
            if (search.isFocused()) {
                graphics.renderOutline(x, cy, searchWidth, 18, Color.ACTIVE_BORDER.value());
            }
            if (!search.getValue().isEmpty()) {
                boolean clearHover = mouseX >= x + searchWidth - 14 && mouseX < x + searchWidth
                        && mouseY >= cy && mouseY < cy + 18;
                graphics.drawString(font, "×", x + searchWidth - 10, PlanUiDraw.textCenterY(font, cy, 18),
                        clearHover ? Color.ERROR.value() : Color.MUTED.value(), false);
            }
        }

        // 步骤/依赖列表凹槽
        int wellY = listWellY();
        int wellH = listWellHeight();
        PlanUiDraw.well(graphics, x, wellY, width, wellH);

        if (selectedNodeId >= 0) {
            renderDetailRows(graphics, mouseX, mouseY, wellY, wellH);
            return;
        }
        if (filtered.isEmpty()) {
            var text = Component.translatable(entries.isEmpty() ? "rsi.monitor.no_steps"
                    : search.getValue().isBlank() ? "rsi.monitor.no_active_steps" : "rsi.monitor.no_matches");
            int lineY = wellY + Math.max(10, wellH / 2 - 10);
            for (var line : font.split(text, Math.max(24, contentWidth - 8))) {
                graphics.drawString(font, line, x + WELL_PAD + (contentWidth - font.width(line)) / 2,
                        lineY, Color.MUTED.value(), false);
                lineY += font.lineHeight + 2;
            }
            return;
        }

        int listX = x + WELL_PAD;
        int listY = wellY + WELL_PAD;
        int rh = rowHeight();
        int stride = rowStride();
        for (int row = 0; row < visibleRows() && offset + row < filtered.size(); row++) {
            var entry = filtered.get(offset + row);
            int rowY = listY + row * stride;
            if (rowY + rh > wellY + wellH - WELL_PAD + 1) break;
            boolean alert = entry.priority() == 0;
            int accent = alert ? Color.ERROR.value()
                    : entry.priority() == 1 ? Color.ACCENT.value()
                    : entry.active() ? Color.WARNING.value() : Color.READY.value();
            boolean hovered = mouseX >= listX && mouseX < listX + contentWidth
                    && mouseY >= rowY && mouseY < rowY + rh;
            PlanUiDraw.card(graphics, listX, rowY, contentWidth, rh,
                    ControlCenterChrome.cardFill(false, hovered, alert),
                    ControlCenterChrome.cardBorder(false, hovered, alert),
                    accent);

            int slotSize = 20;
            boolean hasIcon = !entry.item().isEmpty() || !entry.fluid().isEmpty();
            int textW = contentWidth - (hasIcon ? slotSize + 12 : 10);
            if (hasIcon) {
                int sx = listX + contentWidth - slotSize - 4;
                int sy = rowY + 3;
                PlanUiDraw.slot(graphics, sx, sy, slotSize, slotSize);
                if (!entry.item().isEmpty()) InkFluidRenderer.render(graphics, entry.item(), sx + 2, sy + 2);
                else fluids.draw(graphics, sx + 2, sy + 2, entry.fluid());
            }

            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, entry.title().getString(), textW),
                    listX + 6, rowY + 3, Color.TEXT.value(), false);
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, entry.state().getString(), textW),
                    listX + 6, rowY + 13, alert ? Color.ERROR.value() : accent, false);
            if (execution != null) {
                String meta = entry.machine().getString() + " · " + entry.counts().getString();
                graphics.drawString(font, PlanWorkspaceChrome.fitText(font, meta, contentWidth - 10),
                        listX + 6, rowY + 25, Color.MUTED.value(), false);
            } else {
                graphics.drawString(font, PlanWorkspaceChrome.fitText(font, entry.counts().getString(), contentWidth - 10),
                        listX + 6, rowY + rh - 11, Color.MUTED.value(), false);
            }
            if (entry.completedFraction() >= 0) {
                ControlCenterChrome.drawProgressBar(graphics, listX + 4, rowY + rh - 4,
                        Math.max(4, contentWidth - 8), 2, (float) entry.completedFraction(), accent);
            }
        }
    }

    private void renderDetailRows(GuiGraphics graphics, int mouseX, int mouseY, int wellY, int wellH) {
        var font = Minecraft.getInstance().font;
        int listX = x + WELL_PAD;
        int listY = wellY + WELL_PAD;
        int rh = rowHeight();
        int stride = rowStride();
        for (int row = 0; row < visibleRows() && offset + row < detailRows.size(); row++) {
            var detail = detailRows.get(offset + row);
            int top = listY + row * stride;
            if (top + rh > wellY + wellH - WELL_PAD + 1) break;
            boolean clickable = detail.targetNodeId() >= 0;
            boolean hovered = mouseX >= listX && mouseX < listX + contentWidth
                    && mouseY >= top && mouseY < top + rh;
            int stripe = clickable ? Color.ACCENT.value() : Color.BORDER.value();
            PlanUiDraw.card(graphics, listX, top, contentWidth, rh,
                    ControlCenterChrome.cardFill(false, clickable && hovered, false),
                    ControlCenterChrome.cardBorder(false, clickable && hovered, false),
                    stripe);
            int slotSize = 20;
            boolean hasIcon = !detail.icon().isEmpty();
            int rightReserve = hasIcon ? slotSize + 10 : (clickable ? 14 : 8);
            int textW = Math.max(16, contentWidth - rightReserve - 6);
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, detail.title().getString(), textW),
                    listX + 6, top + 5, clickable ? Color.ACCENT.value() : Color.TEXT.value(), false);
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, detail.detail().getString(), textW),
                    listX + 6, top + 17, Color.MUTED.value(), false);
            if (hasIcon) {
                int sx = listX + contentWidth - slotSize - 4;
                int sy = top + (rh - slotSize) / 2;
                PlanUiDraw.slot(graphics, sx, sy, slotSize, slotSize);
                InkFluidRenderer.render(graphics, detail.icon(), sx + 2, sy + 2);
            } else if (clickable) {
                graphics.drawString(font, "›", listX + contentWidth - 10, PlanUiDraw.textCenterY(font, top, rh),
                        Color.ACCENT.value(), false);
            }
        }
    }

    public boolean tooltip(GuiGraphics graphics, int mouseX, int mouseY, int originX, int originY, int viewportWidth) {
        if (!visible) return false;
        int localMouseX = mouseX - originX;
        int localMouseY = mouseY - originY;
        if (mouseX < x || mouseX >= x + width) return false;

        int cy = controlsY();
        if (selectedNodeId < 0 && mouseX >= x && mouseX < x + searchWidth && mouseY >= cy && mouseY < cy + 18) {
            if (!search.getValue().isEmpty() && mouseX >= x + searchWidth - 14) {
                renderTooltip(graphics, PlanTooltips.action(
                        "rsi.control_center.search.clear.title",
                        "rsi.control_center.search.clear.body"),
                        localMouseX, localMouseY, viewportWidth);
            } else {
                renderTooltip(graphics, PlanTooltips.action(
                        "rsi.monitor.search.title",
                        "rsi.monitor.search.tooltip_body",
                        "rsi.monitor.search.tooltip_hint"),
                        localMouseX, localMouseY, viewportWidth);
            }
            return true;
        }
        if (execution != null && mouseY >= diagnosisY() && mouseY < diagnosisY() + 18) {
            var diag = execution.diagnostics();
            var raw = diag.tooltip(execution.snapshot());
            var lines = new ArrayList<Component>();
            if (!raw.isEmpty()) {
                ChatFormatting col = switch (diag.kind()) {
                    case ATTENTION -> ChatFormatting.RED;
                    case QUEUED, DEPENDENCIES -> ChatFormatting.GOLD;
                    case SUCCEEDED -> ChatFormatting.GREEN;
                    case CANCELLED -> ChatFormatting.GRAY;
                    default -> ChatFormatting.AQUA;
                };
                lines.add(PlanTooltips.titleText(col, raw.get(0).getString()));
                if (focusedGroup != null) lines.add(focusedGroup.label().copy().withStyle(ChatFormatting.GOLD));
                for (int i = 1; i < raw.size(); i++) {
                    Component line = raw.get(i);
                    String key = line.getContents() instanceof TranslatableContents tr ? tr.getKey() : "";
                    ChatFormatting lineColor = "rsi.monitor.diagnosis.focus_hint".equals(key) ? ChatFormatting.YELLOW
                            : "rsi.monitor.diagnosis.partial".equals(key) ? ChatFormatting.GOLD
                            : i == 1 ? ChatFormatting.WHITE : ChatFormatting.GRAY;
                    lines.add(line.copy().withStyle(lineColor));
                }
            }
            renderTooltip(graphics, lines, localMouseX, localMouseY, viewportWidth);
            return true;
        }
        if (execution != null && mouseY >= timingY() && mouseY < timingY() + 10) {
            var lines = new ArrayList<Component>();
            lines.add(PlanTooltips.titleText(ChatFormatting.AQUA, MonitorDiagnostics.timingLabel(execution.snapshot()).getString()));
            lines.add(PlanTooltips.body(execution.snapshot().timing().known()
                    ? "rsi.monitor.timing_hint" : "rsi.monitor.timing_unknown_hint"));
            renderTooltip(graphics, lines, localMouseX, localMouseY, viewportWidth);
            return true;
        }
        if (mouseY >= y && mouseY < y + HEADER_H && detailedNodes < totalNodes) {
            renderTooltip(graphics, PlanTooltips.of(
                    PlanTooltips.title(ChatFormatting.GOLD, "rsi.monitor.details_limited.title"),
                    PlanTooltips.body("rsi.monitor.details_limited", detailedNodes, totalNodes)),
                    localMouseX, localMouseY, viewportWidth);
            return true;
        }

        int listX = x + WELL_PAD;
        int listY = listWellY() + WELL_PAD;
        int wellBottom = listWellY() + listWellHeight() - WELL_PAD;
        if (mouseX >= listX && mouseX < listX + contentWidth && mouseY >= listY && mouseY < wellBottom) {
            int localY = mouseY - listY;
            int row = localY / rowStride();
            if (row >= visibleRows() || localY % rowStride() >= rowHeight()) return false;
            int index = offset + row;
            if (selectedNodeId >= 0) {
                if (index < detailRows.size()) {
                    var detail = detailRows.get(index);
                    var lines = new ArrayList<Component>();
                    lines.add(PlanTooltips.titleText(detail.targetNodeId() >= 0 ? ChatFormatting.AQUA : ChatFormatting.WHITE,
                            detail.title().getString()));
                    lines.add(PlanTooltips.bodyText(detail.detail().getString()));
                    if (detail.targetNodeId() >= 0) lines.add(PlanTooltips.hint("rsi.monitor.wait.follow_hint"));
                    renderTooltip(graphics, lines, localMouseX, localMouseY, viewportWidth);
                    return true;
                }
                return false;
            }
            if (index < filtered.size()) {
                renderTooltip(graphics, filtered.get(index).tooltip(), localMouseX, localMouseY, viewportWidth);
                return true;
            }
        }
        return false;
    }

    private void renderTooltip(GuiGraphics graphics, List<Component> lines, int mouseX, int mouseY, int viewportWidth) {
        var font = Minecraft.getInstance().font;
        int maxWidth = Math.max(120, Math.min(300, viewportWidth - 24));
        graphics.renderTooltip(font, lines.stream().flatMap(line -> font.split(line, maxWidth).stream()).toList(), mouseX, mouseY);
    }
}

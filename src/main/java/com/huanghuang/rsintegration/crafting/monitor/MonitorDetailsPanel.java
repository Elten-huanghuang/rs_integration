package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.ItemStack;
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
    public record ViewState(UUID taskId, int nodeId, List<Integer> history, int listOffset, int offset,
                            MonitorDiagnostics.Kind kind, CraftProgressSnapshot.Reason reason) {
        public ViewState(UUID taskId, int nodeId, List<Integer> history, int listOffset, int offset) {
            this(taskId, nodeId, history, listOffset, offset, null, null);
        }
    }

    private static final int HEADER_H = 13;
    private static final int WELL_PAD = 3;
    private static final int ROW_GAP = 3;
    private static final int NATIVE_ROW_HEIGHT = 32;
    private static final int RSI_ROW_HEIGHT = 42;
    private static final int DETAIL_ROW_HEIGHT = 34;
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
    private final boolean moon;
    private final FlatButton allSteps;
    private final FlatButton resetSteps;
    private final FlatButton moreGroups;
    private final MonitorStepCards.ReasonButton[] reasons;
    private int groupStart;
    private int selectedMaterial = -1;
    private boolean skipSlash;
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
    private Language lastLanguage;
    private List<?> lastBindings;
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
        this(x, y, width, height, register, revealElement, query, onlyActive, false);
    }

    public MonitorDetailsPanel(int x, int y, int width, int height,
                               Consumer<AbstractWidget> register, IntConsumer revealElement,
                               String query, boolean onlyActive, boolean moon) {
        this.moon = moon;
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.barWidth = moon ? ScrollBarStyle.COMPACT_WIDTH : ScrollBarStyle.WIDTH;
        this.contentWidth = Math.max(40, width - WELL_PAD * 2 - barWidth - ScrollBarStyle.CONTENT_GAP);
        this.revealElement = revealElement;
        this.onlyActive = onlyActive;

        var font = Minecraft.getInstance().font;
        int filterW = moon ? Math.max(36, Math.min(55, (width - 45) / 2))
                : Math.max(FILTER_MIN_WIDTH, Math.min(50, width / 3));
        this.searchWidth = moon ? width : Math.max(48, width - filterW - CONTROL_GAP);

        search = new PlanFlatEditBox(font, x + (moon ? 17 : 5), y + 20, Math.max(12, searchWidth - (moon ? 33 : 18)), 10,
                Component.translatable("rsi.monitor.search"));
        search.setMaxLength(128);
        search.setHint(moon ? MonitorStepCards.text("search") : Component.translatable("rsi.monitor.search_hint"));
        search.setValue(query);
        search.setResponder(value -> refilter(false));
        register.accept(search);

        filter = new FlatButton(moon ? x + width - 2 * filterW - 2 : x + searchWidth + CONTROL_GAP,
                y + 15, filterW, 18, filterLabel(), button -> {
            if (moon) { setStepsFilter(true); return; }
            this.onlyActive = !this.onlyActive;
            button.setMessage(filterLabel());
            updateFilterButton();
            refilter(false);
        });
        register.accept(filter);
        allSteps = moon ? new FlatButton(x + width - filterW, y, filterW, 18,
                SharedText.ALL.text(), b -> setStepsFilter(false)) : null;
        resetSteps = moon ? new FlatButton(x + (width - 104) / 2, y, 104, 18,
                MonitorStepCards.text("all_steps"), b -> {
                    search.setValue("");
                    setStepsFilter(false);
                }) : null;
        reasons = new MonitorStepCards.ReasonButton[moon ? height >= 180 ? 2 : 1 : 0];
        moreGroups = moon ? new FlatButton(x + width - 18, y, 18, 18, Component.empty(),
                b -> cycleGroups(1)).icon(PlanControlIcon.CHEVRON_RIGHT).tip(PlanTooltips.action("rsi.monitor.center.reason_next",
                "rsi.monitor.center.reason_next_hint")) : null;
        if (moon) {
            register.accept(allSteps);
            register.accept(resetSteps);
            register.accept(moreGroups);
            for (int i = 0; i < reasons.length; i++) {
                int slot = i;
                reasons[i] = new MonitorStepCards.ReasonButton(x, y, width, b -> chooseGroup(slot));
                register.accept(reasons[i]);
            }
        }
        updateFilterButton();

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

        int backW = moon ? Math.min(52, width / 3) : (width - 4) / 2;
        back = new FlatButton(x, y + 46, backW, 18, Component.translatable("rsi.monitor.wait.back"), button -> {
            if (detailHistory.isEmpty()) showList();
            else selectNode(detailHistory.removeLast(), false);
        }).tip(PlanTooltips.action(
                "rsi.monitor.wait.back",
                "rsi.monitor.wait.back.tooltip_body",
                "rsi.monitor.wait.back.tooltip_hint"));

        stepList = new FlatButton(moon ? x + width - backW : x + backW + 4, y + 46, moon ? backW : width - backW - 4, 18,
                moon ? MonitorStepCards.text("list") : Component.translatable("rsi.monitor.steps"), button -> showList())
                .tip(PlanTooltips.action(
                        "rsi.monitor.steps",
                        "rsi.monitor.steps.tooltip_body",
                        "rsi.monitor.steps.tooltip_hint"));

        if (moon) {
            back.icon(PlanControlIcon.BACK);
            stepList.icon(PlanControlIcon.LIST);
        }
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
                : new ViewState(lastTaskId, selectedNodeId, List.copyOf(detailHistory), listOffset, offset,
                focusedGroup == null ? null : focusedGroup.kind(), focusedGroup == null ? null : focusedGroup.reason());
    }

    public void restoreViewState(ViewState state) { pendingView = state; }

    private Component filterLabel() {
        return onlyActive ? Component.translatable("rsi.monitor.active_steps") : SharedText.ALL.text();
    }

    private void updateFilterButton() {
        filter.style(onlyActive ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        if (moon) {
            int active = 0;
            for (var entry : entries) if (entry.active()) active++;
            filter.setMessage(MonitorStepCards.text("active"));
            filter.chip(active, 0);
            allSteps.style(!onlyActive ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
            allSteps.chip(totalNodes, 0);
        }
    }

    private int rowHeight() {
        if (moon) return height < 185 ? 34 : 39;
        return selectedNodeId >= 0 ? DETAIL_ROW_HEIGHT
                : execution != null ? RSI_ROW_HEIGHT : NATIVE_ROW_HEIGHT;
    }

    private int rowStride() { return rowHeight() + (moon ? 5 : ROW_GAP); }
    private int diagnosisY() { return moon ? y + 46 : y + HEADER_H + 1; }
    private int timingY() { return diagnosisY() + 20; }
    private int controlsY() { return moon ? y + 23 : execution != null ? timingY() + 11 : y + HEADER_H + 1; }
    private int listWellY() {
        if (!moon) return controlsY() + 21;
        return selectedNodeId >= 0 ? y + 21 : diagnosisY() + groupCount() * 22 - WELL_PAD;
    }
    private int listWellHeight() { return Math.max(rowHeight() + WELL_PAD * 2, y + height - listWellY()); }
    private int visibleRows() {
        return Math.max(1, (listWellHeight() - WELL_PAD * 2 + rowStride() - rowHeight()) / rowStride());
    }

    private int listLeft() { return moon ? x : x + WELL_PAD; }
    private int listWidth() {
        return moon ? width - (scrollState.maximum() > 0 ? barWidth + ScrollBarStyle.CONTENT_GAP : 0) : contentWidth;
    }

    private List<MonitorDiagnostics.Group> groups() {
        return execution == null ? List.of() : execution.diagnostics().groups();
    }

    private int groupCount() { return Math.min(reasons.length, groups().size()); }

    private void cycleGroups(int delta) {
        if (groups().size() <= reasons.length) return;
        groupStart = Math.floorMod(groupStart + delta, groups().size());
        layoutControls();
    }

    private void chooseGroup(int slot) {
        if (slot >= groupCount()) return;
        var group = groups().get((groupStart + slot) % groups().size());
        focusedGroup = group.equals(focusedGroup) ? null : group;
        if (focusedGroup != null) {
            onlyActive = true;
            if (!query().isEmpty()) search.setValue("");
        }
        updateFilterButton();
        refilter(false);
        layoutControls();
    }

    private void setStepsFilter(boolean active) {
        onlyActive = active;
        focusedGroup = null;
        updateFilterButton();
        refilter(false);
        layoutControls();
    }

    private void layoutControls() {
        search.visible = filter.visible = visible && selectedNodeId < 0;
        back.visible = stepList.visible = visible && selectedNodeId >= 0;
        int cy = controlsY();
        search.setY(cy + 5);
        filter.setY(moon ? y : cy);
        back.setY(moon ? y : cy);
        stepList.setY(moon ? y : cy);
        diagnosis.setY(diagnosisY());
        if (moon) {
            allSteps.visible = filter.visible;
            moreGroups.visible = filter.visible && groups().size() > reasons.length;
            moreGroups.setY(diagnosisY());
            if (groupStart >= groups().size()) groupStart = 0;
            for (int i = 0; i < reasons.length; i++) {
                var button = reasons[i];
                button.visible = filter.visible && i < groupCount();
                if (button.visible) {
                    button.setWidth(width - (i == 0 && moreGroups.visible ? 21 : 0));
                    button.setY(diagnosisY() + i * 22);
                    var group = groups().get((groupStart + i) % groups().size());
                    button.setGroup(group, group.equals(focusedGroup));
                }
            }
            scrollBar.setX(x + width - barWidth);
            updateOverflow();
        }
        scrollBar.setY(listWellY() + WELL_PAD);
        scrollBar.setHeight(Math.max(16, listWellHeight() - WELL_PAD * 2));
    }

    private void updateDiagnosisButton() {
        if (moon) return;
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
        var before = this.execution;
        this.execution = execution;
        var snapshot = execution == null ? null : execution.snapshot();
        var language = moon ? Language.getInstance() : null;
        var bindings = moon ? BindingCache.getInstance().getAll() : null;
        boolean sameNames = language == lastLanguage && bindings == lastBindings;
        if (sameNames && Objects.equals(lastTaskId, taskId)
                && (snapshot != null ? snapshot == lastSnapshot : task == lastTask && lastSnapshot == null)) {
            if (moon && selectedNodeId >= 0 && before != null && execution != null
                    && before.materials() != execution.materials()) updateSelectedMaterial();
            return;
        }
        boolean sameTask = Objects.equals(lastTaskId, taskId);
        var reuse = moon && sameTask && sameNames ? lastSnapshot : null;
        lastLanguage = language;
        lastBindings = bindings;
        lastTask = task;
        lastTaskId = taskId;
        lastSnapshot = snapshot;
        if (!sameTask) {
            groupStart = 0;
            selectedMaterial = -1;
            focusedGroup = null;
            selectedNodeId = -1;
            detailHistory.clear();
            entries = List.of();
            listOffset = 0;
        }
        if (execution != null) {
            var current = MonitorStepEntry.forRsi(snapshot, reuse, entries);
            entries = MonitorStepEntry.stabilize(entries, MonitorStepEntry.filter(current, "", false));
            dependencies = new MonitorDependencyDetails(snapshot);
            if (selectedNodeId >= 0) {
                detailRows = dependencies.rows(selectedNodeId);
                if (moon) updateSelectedMaterial();
            }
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
        if (moon) {
            if (pendingView != null && Objects.equals(pendingView.taskId(), taskId) && pendingView.kind() != null) {
                focusedGroup = groups().stream().filter(g -> g.kind() == pendingView.kind()
                        && g.reason() == pendingView.reason()).findFirst().orElse(null);
            }
            if (focusedGroup != null && groups().size() > reasons.length) {
                int index = groups().indexOf(focusedGroup);
                if (Math.floorMod(index - groupStart, groups().size()) >= reasons.length) groupStart = index;
            }
            updateFilterButton();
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
        if (moon) updateOverflow();
    }

    private void updateOverflow() {
        scrollBar.visible = visible && scrollState.maximum() > 0;
        resetSteps.visible = filter.visible && filtered.isEmpty() && !entries.isEmpty();
        resetSteps.setY(listWellY() + listWellHeight() / 2 + 2);
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (moon && moreGroups.visible && mouseX >= x && mouseX < x + width
                && mouseY >= diagnosisY() && mouseY < listWellY()) {
            if (delta != 0) cycleGroups(delta > 0 ? -1 : 1);
            return true;
        }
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
        int listX = listLeft();
        int listY = listWellY() + WELL_PAD;
        int wellBottom = listWellY() + listWellHeight() - WELL_PAD;
        if (moon && resetSteps.visible && resetSteps.isMouseOver(mouseX, mouseY)) return false;
        if (mouseX < listX || mouseX >= listX + listWidth() || mouseY < listY || mouseY >= wellBottom) {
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
            if (!moon || execution == null) {
                int element = execution != null ? execution.materialIndex(entry.item()) : entry.elementIndex();
                if (element >= 0) revealElement.accept(element);
            }
        }
        return true;
    }

    public boolean keyPressed(int key, int scan, int modifiers) {
        skipSlash = false;
        if (moon && visible && !searchFocused()) {
            if (key == GLFW.GLFW_KEY_SLASH && modifiers == 0) {
                showList();
                focusSearch(true);
                skipSlash = true;
                return true;
            }
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                if (selectedNodeId >= 0) {
                    if (detailHistory.isEmpty()) showList();
                    else selectNode(detailHistory.removeLast(), false);
                    return true;
                }
                if (focusedGroup != null || !query().isEmpty()) {
                    search.setValue("");
                    setStepsFilter(onlyActive);
                    return true;
                }
            }
        }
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
        if (skipSlash) {
            skipSlash = false;
            if (character == '/') return true;
        }
        return search.charTyped(character, modifiers);
    }

    public int selectedMaterial() { return selectedMaterial; }

    private void updateSelectedMaterial() {
        var node = dependencies == null ? null : dependencies.node(selectedNodeId);
        selectedMaterial = node != null && execution != null ? execution.materialIndex(node.displayOutput()) : -1;
    }

    public boolean hasMaterialStep(ItemStack item) {
        return dependencies != null && dependencies.stepForMaterial(item) >= 0;
    }

    public boolean inspectMaterial(ItemStack item) {
        if (dependencies == null) return false;
        int node = dependencies.stepForMaterial(item);
        if (node < 0) return false;
        if (node != selectedNodeId) {
            if (selectedNodeId < 0) listOffset = offset;
            selectNode(node, selectedNodeId >= 0);
        }
        return true;
    }

    private void selectNode(int nodeId, boolean remember) {
        if (remember && selectedNodeId >= 0) detailHistory.addLast(selectedNodeId);
        selectedNodeId = nodeId;
        focusSearch(false);
        detailRows = dependencies.rows(nodeId);
        if (moon) {
            updateSelectedMaterial();
            if (selectedMaterial >= 0) revealElement.accept(selectedMaterial);
        }
        offset = 0;
        layoutControls();
        scroll(0);
    }

    private void showList() {
        if (selectedNodeId < 0) return;
        selectedNodeId = -1;
        selectedMaterial = -1;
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
        if (moon) {
            renderMoon(graphics, mouseX, mouseY, fluids);
            return;
        }

        // Keep the count in the heading; the diagnostic banner already names the status.
        int headerRight = x + width - headerRightReserve;
        String heading = Component.translatable(selectedNodeId >= 0 || execution == null
                ? "rsi.monitor.steps" : "rsi.monitor.steps_diagnostics").getString();
        String count = totalNodes == 0 ? "" : filtered.size() + "/" + totalNodes;
        int countWidth = count.isEmpty() ? 0 : font.width(count) + 6;
        graphics.drawString(font, PlanWorkspaceChrome.fitText(font, heading, headerRight - x - countWidth - 2),
                x + 1, y + 2, Color.TEXT.value(), false);
        if (!count.isEmpty()) {
            graphics.drawString(font, count, headerRight - font.width(count), y + 2,
                    detailedNodes < totalNodes ? Color.WARNING.value() : Color.MUTED.value(), false);
        }
        if (execution != null) {
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font,
                    MonitorDiagnostics.timingLabel(execution.snapshot()).getString(), width - 2),
                    x + 1, timingY(), Color.MUTED.value(), false);
        }

        // 搜索框凹槽 + 聚焦边框 + 清空叉号
        if (selectedNodeId < 0) {
            int cy = controlsY();
            MonitorVisualStyle.well(graphics, x, cy, searchWidth, 18);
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
        MonitorVisualStyle.well(graphics, x, wellY, width, wellH);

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
            MonitorVisualStyle.row(graphics, listX, rowY, contentWidth, rh,
                    ControlCenterChrome.cardFill(false, hovered, alert),
                    ControlCenterChrome.cardBorder(false, hovered, alert),
                    accent);

            int slotSize = 20;
            boolean hasIcon = !entry.item().isEmpty() || !entry.fluid().isEmpty();
            int textW = contentWidth - (hasIcon ? slotSize + 12 : 10);
            if (hasIcon) {
                int sx = listX + contentWidth - slotSize - 4;
                int sy = rowY + 3;
                if (!entry.item().isEmpty()) FluidTokenRenderer.render(graphics, entry.item(), sx + 2, sy + 2);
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
                ControlCenterChrome.drawProgressBar(graphics, listX + 4, rowY + rh
                                - MonitorVisualStyle.PROGRESS_BOTTOM_PAD - MonitorVisualStyle.ROW_PROGRESS_HEIGHT,
                        Math.max(4, contentWidth - 8), MonitorVisualStyle.ROW_PROGRESS_HEIGHT,
                        (float) entry.completedFraction(), accent);
            }
        }
    }

    private void renderMoon(GuiGraphics g, int mx, int my, MonitorIcon.FluidDrawer fluids) {
        var font = Minecraft.getInstance().font;
        int muted = Color.MUTED.value();
        int top = listWellY() + WELL_PAD;
        if (selectedNodeId < 0) {
            int headingRoom = filter.getX() - x - 4;
            String heading = !query().isBlank() || focusedGroup != null
                    ? filtered.size() + " / " + totalNodes : MonitorStepCards.text("steps").getString();
            if (CraftingUiTheme.current() != CraftingUiTheme.CLASSIC)
                PlanSurface.button(g, filter.getX() - 2, y - 2, x + width - filter.getX() + 4, 22,
                    Color.BACKGROUND.value(), Color.BORDER.value());
            if (detailedNodes < totalNodes) {
                PlanControlIcon.ALERT.paint(g, filter.getX() - 8, y + 9, 9, Color.WARNING.value());
                headingRoom -= 10;
            }
            PlanSurface.strong(g, font, PlanWorkspaceChrome.fitText(font, heading, headingRoom), x, y + 5, Color.TEXT.value());
            int cy = controlsY();
            PlanSurface.button(g, x, cy, width, 18, Color.BACKGROUND.value(),
                    searchFocused() ? Color.ACCENT.value() : Color.BORDER.value());
            PlanControlIcon.SEARCH.paint(g, x + 9, cy + 9, 9, muted);
            if (!query().isEmpty()) {
                boolean hover = mx >= x + width - 14 && mx < x + width && my >= cy && my < cy + 18;
                PlanControlIcon.CLOSE.paint(g, x + width - 8, cy + 9, 9, hover ? Color.ERROR.value() : muted);
            } else if (!searchFocused()) {
                g.drawString(font, "/", x + width - 11, cy + 5, muted, false);
            }
            if (filtered.isEmpty()) {
                String key = entries.isEmpty() ? "rsi.monitor.no_steps"
                        : query().isBlank() && focusedGroup == null ? "rsi.monitor.no_active_steps" : "rsi.monitor.no_matches";
                String label = PlanWorkspaceChrome.fitText(font, Component.translatable(key).getString(), width - 4);
                g.drawString(font, label, x + (width - font.width(label)) / 2,
                        Math.max(top, resetSteps.getY() - 15), muted, false);
                return;
            }
        } else {
            int room = stepList.getX() - x - back.getWidth() - 6;
            String heading = PlanWorkspaceChrome.fitText(font, MonitorStepCards.text("detail").getString(), room);
            PlanSurface.strong(g, font, heading, x + (width - font.width(heading)) / 2, y + 5, Color.TEXT.value());
        }
        int count = selectedNodeId < 0 ? filtered.size() : detailRows.size();
        int end = Math.min(count, offset + visibleRows());
        int w = listWidth(), h = rowHeight();
        var node = selectedNodeId < 0 ? null : dependencies.node(selectedNodeId);
        for (int i = offset; i < end; i++) {
            int ry = top + (i - offset) * rowStride();
            boolean hover = mx >= x && mx < x + w && my >= ry && my < ry + h;
            if (selectedNodeId >= 0) {
                MonitorStepCards.detail(g, font, detailRows.get(i), node, i, x, ry, w, h, hover);
            } else if (execution != null) {
                var entry = filtered.get(i);
                MonitorStepCards.step(g, font, entry, execution.snapshot().nodes().get(entry.elementIndex()),
                        x, ry, w, h, hover);
            } else {
                var entry = filtered.get(i);
                MonitorMoonlight.card(g, x, ry, w, h, false, hover);
                int iy = ry + (h - 16) / 2;
                if (!entry.item().isEmpty()) g.renderItem(entry.item(), x + 5, iy);
                else if (!entry.fluid().isEmpty()) fluids.draw(g, x + 5, iy, entry.fluid());
                int tx = x + 26;
                g.drawString(font, PlanWorkspaceChrome.fitText(font, entry.title().getString(), w - 32),
                        tx, iy - 2, Color.TEXT.value(), false);
                String state = entry.state().getString() + " " + entry.counts().getString();
                g.drawString(font, PlanWorkspaceChrome.fitText(font, state, w - 32), tx, iy + 9, muted, false);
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
            MonitorVisualStyle.row(graphics, listX, top, contentWidth, rh,
                    ControlCenterChrome.cardFill(false, clickable && hovered, false),
                    ControlCenterChrome.cardBorder(false, clickable && hovered, false),
                    stripe);
            int slotSize = 20;
            boolean hasIcon = !detail.icon().isEmpty();
            int rightReserve = hasIcon ? slotSize + 10 : (clickable ? 14 : 8);
            int textW = Math.max(16, contentWidth - rightReserve - 6);
            graphics.drawString(font, PlanWorkspaceChrome.fitText(font, detail.title().getString(), textW),
                    listX + 6, top + 4, clickable ? Color.ACCENT.value() : Color.TEXT.value(), false);
            var lines = font.split(detail.detail(), textW);
            if (lines.size() == 2) {
                for (int i = 0; i < lines.size(); i++) {
                    graphics.drawString(font, lines.get(i), listX + 6, top + 14 + i * font.lineHeight,
                            Color.MUTED.value(), false);
                }
            } else {
                graphics.drawString(font, PlanWorkspaceChrome.fitText(font, detail.detail().getString(), textW),
                        listX + 6, top + 17, Color.MUTED.value(), false);
            }
            if (hasIcon) {
                int sx = listX + contentWidth - slotSize - 4;
                int sy = top + (rh - slotSize) / 2;
                FluidTokenRenderer.render(graphics, detail.icon(), sx + 2, sy + 2);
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
        boolean heading = moon && selectedNodeId < 0 && mouseY >= y && mouseY < y + 18 && mouseX < filter.getX();
        int groupIndex = -1;
        for (int i = 0; i < reasons.length; i++) {
            if (reasons[i].visible && reasons[i].isMouseOver(mouseX, mouseY)) groupIndex = i;
        }
        if (execution != null && (heading || groupIndex >= 0
                || !moon && mouseY >= diagnosisY() && mouseY < diagnosisY() + 18)) {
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
                if (moon) {
                    lines.add(MonitorDiagnostics.timingLabel(execution.snapshot()).copy().withStyle(ChatFormatting.GRAY));
                    lines.add(PlanTooltips.body(execution.snapshot().timing().known()
                            ? "rsi.monitor.timing_hint" : "rsi.monitor.timing_unknown_hint"));
                    if (groupIndex >= 0) {
                        var group = groups().get((groupStart + groupIndex) % groups().size());
                        lines.add(group.label().copy().withStyle(ChatFormatting.AQUA));
                        lines.add(PlanTooltips.hint("rsi.monitor.center.focus_hint"));
                    }
                }
                for (int i = 1; i < raw.size(); i++) {
                    Component line = raw.get(i);
                    String key = line.getContents() instanceof TranslatableContents tr ? tr.getKey() : "";
                    if (moon && key.equals("rsi.monitor.diagnosis.focus_hint")) continue;
                    ChatFormatting lineColor = "rsi.monitor.diagnosis.focus_hint".equals(key) ? ChatFormatting.YELLOW
                            : "rsi.monitor.diagnosis.partial".equals(key) ? ChatFormatting.GOLD
                            : i == 1 ? ChatFormatting.WHITE : ChatFormatting.GRAY;
                    lines.add(line.copy().withStyle(lineColor));
                }
            }
            renderTooltip(graphics, lines, localMouseX, localMouseY, viewportWidth);
            return true;
        }
        if (!moon && execution != null && mouseY >= timingY() && mouseY < timingY() + 10) {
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

        int listX = listLeft();
        int listY = listWellY() + WELL_PAD;
        int wellBottom = listWellY() + listWellHeight() - WELL_PAD;
        if (mouseX >= listX && mouseX < listX + listWidth() && mouseY >= listY && mouseY < wellBottom) {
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
                    if (moon && index == 0) {
                        var node = dependencies.node(selectedNodeId);
                        if (node != null) lines.add(PlanTooltips.bodyText(node.recipeId()));
                    }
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

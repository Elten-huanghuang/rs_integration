package com.huanghuang.rsintegration.crafting.client;

import com.huanghuang.rsintegration.util.SharedText;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.NavTabButton;
import com.huanghuang.rsintegration.client.gui.style.CraftingPanelBounds;
import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.CraftWorkspaceNavigation;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.machine.client.MachineDisplayNameResolver;
import com.huanghuang.rsintegration.machine.client.MachineEntryPolicy;
import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;
import com.huanghuang.rsintegration.machine.client.MachineTabHandler;
import com.huanghuang.rsintegration.machine.client.MachineTabRenderer;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 平铺的绑定机器中心：工业卡片、拼音搜索、状态筛选、改名、收藏/解绑，以及右键框选自动化黑名单。 */
public final class MachineManagementScreen extends Screen implements CraftingPanelBounds {
    static {
        registerNavigation();
    }

    public static void registerNavigation() {
        CraftWorkspaceNavigation.registerMachines(
                (parent, host) -> new MachineManagementScreen(parent, View.ALL_BOUND, host),
                () -> new MachineManagementScreen(null, View.GUI_ONLY),
                MachineManagementScreen.class::isInstance);
    }
    public enum View {
        GUI_ONLY,
        ALL_BOUND
    }

    public enum Filter {
        ALL,
        AUTO_ENABLED,
        AUTO_BLOCKED,
        OPENABLE,
        FAVORITED
    }

    private static final int TOOLBAR_H = 30;
    private static final int FOOTER_H = ControlCenterChrome.FOOTER_HEIGHT;
    private static final int GRID_GAP = 8;
    private static final int MIN_TILE_WIDTH = 152;
    private static final int TILE_HEIGHT = 68;
    private static final double DRAG_THRESHOLD = 3.0;

    private final List<BindingInfo> machines = new ArrayList<>();
    private final List<BindingInfo> filtered = new ArrayList<>();
    private final View view;
    @Nullable
    private final Screen parent;
    @Nullable
    private final PlanScreenHost host;

    private Filter activeFilter = Filter.ALL;
    private String searchText = "";
    private int scrollRow;

    private PlanFlatEditBox searchBox;
    private Button plansButton;
    private CraftingThemeButton themeButton;
    private FlatButton filterBtn0;
    private FlatButton filterBtn1;
    private FlatButton filterBtn2;
    private FlatButton filterBtn3;
    private FlatButton enableAllButton;

    private int panelX;
    private int panelY;
    private int panelWidth;
    private int panelHeight;
    private ControlCenterChrome.NavLayout nav;
    private int searchX;
    private int searchY;
    private int searchW;
    private int wellX;
    private int wellY;
    private int wellW;
    private int wellH;
    // 以下 3 个坐标与尺寸字段被单元测试通过反射校验点击与框选热区，须保持精确含义。
    private int gridX;
    private int gridY;
    private int gridWidth;
    private int gridHeight;
    private int tileWidth;
    private int footerHeight;

    private boolean selectingBlacklist;
    private double selectionStartX;
    private double selectionStartY;
    private double selectionCurrentX;
    private double selectionCurrentY;
    @Nullable
    private BindingInfo rightClickStartMachine;

    public MachineManagementScreen(@Nullable Screen parent, View view) {
        this(parent, view, null);
    }

    public MachineManagementScreen(@Nullable Screen parent, View view, @Nullable PlanScreenHost host) {
        super(Component.translatable(view == View.GUI_ONLY
                ? "rsi.control_center.gui_machines"
                : "rsi.control_center.all_machines"));
        this.view = view == null ? View.ALL_BOUND : view;
        this.parent = parent;
        this.host = host;
    }

    public static int boundMachineCount() {
        return BindingCache.getInstance().getAll().size();
    }

    public static boolean hasBlockedMachine() {
        for (var info : BindingCache.getInstance().getAll()) {
            if (MachinePreferenceClient.isBlocked(info)) return true;
        }
        return false;
    }

    private static int runningExecutionCount() {
        int count = 0;
        for (CraftProgressSnapshot s : CraftProgressTracker.taskSnapshots()) {
            if (!s.isTerminal() || s.result() == CraftProgressSnapshot.Result.FAILED) count++;
        }
        return count;
    }

    private static boolean hasFailedExecution() {
        for (CraftProgressSnapshot s : CraftProgressTracker.taskSnapshots()) {
            if (s.result() == CraftProgressSnapshot.Result.FAILED) return true;
        }
        return false;
    }

    @Override
    protected void init() {
        clearWidgets();
        clearSelection();
        updateLayout();

        // 顶栏居中三段导航 + 右侧主题轮盘与关闭按钮
        int tabW = nav.tabW();

        themeButton = addRenderableWidget(new CraftingThemeButton(nav.themeX(), panelY + 9, UiBackgroundTarget.CONTROL_CENTER));
        themeButton.setWheelViewport(width, height);
        addRenderableWidget(new FlatButton(nav.closeX(), panelY + 9, 18, 18, Component.literal("×"), b -> onClose())
                .tip(PlanTooltips.action(
                        "rsi.control_center.close.title",
                        "rsi.control_center.close.body",
                        "rsi.control_center.close.hint")));

        plansButton = addRenderableWidget(new NavTabButton(nav.tabX(0), nav.tabY(), tabW, 20,
                Component.translatable("rsi.planning.tasks.open"), false,
                PlanBackgroundClient::taskCount, PlanBackgroundClient::hasAttentionPlans, b -> openPlans())
                .tip(PlanTooltips.action(
                        "rsi.planning.tasks.open",
                        "rsi.control_center.nav.plans.body",
                        "rsi.control_center.nav.switch_hint")));
        plansButton.active = host == null || host.rsi$canOpenPlans();

        addRenderableWidget(new NavTabButton(nav.tabX(1), nav.tabY(), tabW, 20,
                Component.translatable("rsi.planning.tasks.executions"), false,
                host == null ? MachineManagementScreen::runningExecutionCount : host::rsi$monitorTaskCount,
                host == null ? MachineManagementScreen::hasFailedExecution : host::rsi$monitorNeedsAttention,
                b -> {
                    if (host != null) host.rsi$setPlanPage(null);
                    else if (minecraft != null) CraftWorkspaceNavigation.openMonitorOrReturn(parent);
                })
                .tip(PlanTooltips.action(
                        "rsi.planning.tasks.executions",
                        "rsi.control_center.nav.monitor.body",
                        "rsi.control_center.nav.switch_hint")));

        addRenderableWidget(new NavTabButton(nav.tabX(2), nav.tabY(), tabW, 20,
                Component.translatable("rsi.control_center.machines"), true,
                () -> machines.size(), () -> blockedCount() > 0, b -> {})
                .tip(PlanTooltips.action(
                        "rsi.control_center.machines",
                        "rsi.control_center.nav.machines.body",
                        "rsi.control_center.nav.current_hint")));

        // 工具条：左侧拼音搜索 + 右侧状态筛选胶囊
        int toolY = panelY + ControlCenterChrome.headerHeight(panelWidth) + 5;
        int chipGap = 3;
        int chipCount = view == View.ALL_BOUND ? 4 : 2;
        int preferredChip = view == View.ALL_BOUND
                ? (panelWidth >= 510 ? 64 : 52)
                : 72;
        var filters = ControlCenterChrome.layoutFilters(panelWidth - 20, chipCount, preferredChip, 96);
        int chipW = filters.chipWidth();
        searchX = panelX + 10;
        searchY = toolY;
        searchW = filters.searchWidth();

        searchBox = new PlanFlatEditBox(font, searchX + 6, searchY + 6,
                Math.max(1, searchW - 22), 10, Component.translatable("rsi.control_center.search"));
        searchBox.setHint(Component.translatable("rsi.control_center.search_hint"));
        searchBox.setMaxLength(96);
        searchBox.setValue(searchText);
        searchBox.setResponder(value -> {
            searchText = value == null ? "" : value;
            scrollRow = 0;
            refilter();
        });
        addRenderableWidget(searchBox);

        int chipX = searchX + filters.chipOffset();
        if (view == View.ALL_BOUND) {
            filterBtn0 = addRenderableWidget(new FlatButton(chipX, toolY, chipW, 20,
                    Component.translatable("rsi.control_center.filter.all"), b -> selectFilter(Filter.ALL))
                    .tip(PlanTooltips.action("rsi.control_center.filter.all", "rsi.control_center.filter.all.body")));
            filterBtn1 = addRenderableWidget(new FlatButton(chipX + (chipW + chipGap), toolY, chipW, 20,
                    Component.translatable("rsi.control_center.filter.auto_enabled"), b -> selectFilter(Filter.AUTO_ENABLED))
                    .tip(PlanTooltips.action("rsi.control_center.filter.auto_enabled", "rsi.control_center.filter.auto_enabled.body")));
            filterBtn2 = addRenderableWidget(new FlatButton(chipX + (chipW + chipGap) * 2, toolY, chipW, 20,
                    Component.translatable("rsi.control_center.filter.auto_blocked"), b -> selectFilter(Filter.AUTO_BLOCKED))
                    .tip(PlanTooltips.action("rsi.control_center.filter.auto_blocked", "rsi.control_center.filter.auto_blocked.body")));
            filterBtn3 = addRenderableWidget(new FlatButton(chipX + (chipW + chipGap) * 3, toolY, chipW, 20,
                    Component.translatable("rsi.control_center.filter.openable"), b -> selectFilter(Filter.OPENABLE))
                    .tip(PlanTooltips.action("rsi.control_center.filter.openable", "rsi.control_center.filter.openable.body")));
        } else {
            if (activeFilter != Filter.ALL && activeFilter != Filter.FAVORITED) activeFilter = Filter.ALL;
            filterBtn0 = addRenderableWidget(new FlatButton(chipX, toolY, chipW, 20,
                    Component.translatable("rsi.control_center.filter.all"), b -> selectFilter(Filter.ALL))
                    .tip(PlanTooltips.action("rsi.control_center.filter.all", "rsi.control_center.filter.all.body")));
            filterBtn1 = addRenderableWidget(new FlatButton(chipX + (chipW + chipGap), toolY, chipW, 20,
                    Component.translatable("rsi.control_center.filter.favorited"), b -> selectFilter(Filter.FAVORITED))
                    .tip(PlanTooltips.action("rsi.control_center.filter.favorited", "rsi.control_center.filter.favorited.body")));
            filterBtn2 = null;
            filterBtn3 = null;
        }

        // 底栏
        int footerBtnY = panelY + panelHeight - footerHeight + (footerHeight - 20) / 2;
        if (view == View.ALL_BOUND) {
            enableAllButton = addRenderableWidget(new FlatButton(panelX + 10, footerBtnY, 92, 20,
                    Component.empty(), b -> enableAllBlockedMachines())
                    .style(FlatButton.Style.SUCCESS)
                    .tip(PlanTooltips.action(
                            "rsi.control_center.enable_all.title",
                            "rsi.control_center.enable_all.body",
                            "rsi.control_center.enable_all.hint")));
        } else {
            enableAllButton = null;
        }
        int backW = 78;
        addRenderableWidget(new FlatButton(panelX + panelWidth - 10 - backW, footerBtnY, backW, 20,
                Component.translatable("gui.back"), b -> onClose())
                .tip(PlanTooltips.action(
                        "gui.back",
                        "rsi.control_center.back.body",
                        "rsi.control_center.close.hint")));

        refreshMachines();
        MachineTabHandler.requestBindingSync();
    }

    private void selectFilter(Filter filter) {
        if (activeFilter == filter) return;
        activeFilter = filter;
        scrollRow = 0;
        refilter();
    }

    private void enableAllBlockedMachines() {
        List<BindingInfo> blockedList = new ArrayList<>();
        for (BindingInfo info : machines) {
            if (MachinePreferenceClient.isBlocked(info)) blockedList.add(info);
        }
        if (!blockedList.isEmpty()) {
            MachinePreferenceClient.requestAutomationBlocked(blockedList, false);
            refreshMachines();
        }
    }

    @Override
    public void tick() {
        if (searchBox != null) searchBox.tick();
        if (host != null && plansButton != null) plansButton.active = host.rsi$canOpenPlans();
        refreshMachines();
    }

    private void openPlans() {
        if (CraftWorkspaceNavigation.isPlansScreen(parent)) showPage(parent);
        else if (host != null) host.rsi$openPlans();
        else CraftWorkspaceNavigation.openPlansOrReturn(parent, this, this::showPage);
    }

    private void showPage(@Nullable Screen page) {
        if (host != null) host.rsi$setPlanPage(page);
        else if (minecraft != null) minecraft.setScreen(page);
    }

    private void updateLayout() {
        panelWidth = ControlCenterChrome.panelWidth(width);
        panelHeight = ControlCenterChrome.panelHeight(height);
        footerHeight = FOOTER_H;
        panelX = (width - panelWidth) / 2;
        panelY = (height - panelHeight) / 2;
        nav = ControlCenterChrome.layoutHeaderNav(panelX, panelY, panelWidth);
        int headerHeight = ControlCenterChrome.headerHeight(panelWidth);
        wellX = panelX + 10;
        wellY = panelY + headerHeight + TOOLBAR_H + 5;
        wellW = Math.max(40, panelWidth - 20);
        wellH = Math.max(TILE_HEIGHT + 12, panelHeight - headerHeight - TOOLBAR_H - footerHeight - 10);
        gridX = wellX + 6;
        gridY = wellY + 6;
        gridWidth = Math.max(1, wellW - 12 - 7);
        gridHeight = Math.max(TILE_HEIGHT, wellH - 12);
        tileWidth = Math.max(1, (gridWidth - (columns() - 1) * GRID_GAP) / columns());
    }

    @Override
    public Rect2i panelBounds() {
        return new Rect2i(panelX, panelY, panelWidth, panelHeight);
    }

    private void refreshMachines() {
        machines.clear();
        for (BindingInfo info : MachineTabHandler.getAllBoundMachinesForManagement()) {
            if (view == View.GUI_ONLY && !MachineEntryPolicy.isSelectable(info)) continue;
            machines.add(info);
        }
        machines.sort(Comparator
                .comparing(this::displayName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(info -> info.dim().toString())
                .thenComparing(info -> info.pos().asLong()));
        refilter();
    }

    static boolean matchesFilter(BindingInfo info, Filter filter) {
        return switch (filter) {
            case ALL -> true;
            case AUTO_ENABLED -> !MachinePreferenceClient.isBlocked(info);
            case AUTO_BLOCKED -> MachinePreferenceClient.isBlocked(info);
            case OPENABLE -> MachineEntryPolicy.isSelectable(info);
            case FAVORITED -> MachinePreferenceClient.isFavorite(info);
        };
    }

    private void refilter() {
        filtered.clear();
        for (BindingInfo info : machines) {
            if (!matchesFilter(info, activeFilter)) continue;
            String name = displayName(info);
            String defaultName = MachineDisplayNameResolver.defaultDisplayName(info).getString();
            if (ControlCenterChrome.matchesPinyinQuery(searchText,
                    name, info.displayName(), defaultName, info.blockKey(),
                    dimensionLabel(info.dim()), info.dim().toString(), info.pos().toShortString())) {
                filtered.add(info);
            }
        }
        clampScroll();
        updateFilterAndFooterState();
    }

    private int blockedCount() {
        if (view != View.ALL_BOUND) return 0;
        int count = 0;
        for (BindingInfo info : machines) {
            if (MachinePreferenceClient.isBlocked(info)) count++;
        }
        return count;
    }

    private int countForFilter(Filter filter) {
        int count = 0;
        for (BindingInfo info : machines) {
            if (matchesFilter(info, filter)) count++;
        }
        return count;
    }

    private void updateFilterAndFooterState() {
        if (filterBtn0 != null) {
            updateChip(filterBtn0, Filter.ALL, "rsi.control_center.filter.all", machines.size());
        }
        if (view == View.ALL_BOUND) {
            if (filterBtn1 != null) updateChip(filterBtn1, Filter.AUTO_ENABLED, "rsi.control_center.filter.auto_enabled", countForFilter(Filter.AUTO_ENABLED));
            if (filterBtn2 != null) updateChip(filterBtn2, Filter.AUTO_BLOCKED, "rsi.control_center.filter.auto_blocked", countForFilter(Filter.AUTO_BLOCKED));
            if (filterBtn3 != null) updateChip(filterBtn3, Filter.OPENABLE, "rsi.control_center.filter.openable", countForFilter(Filter.OPENABLE));
        } else if (filterBtn1 != null) {
            updateChip(filterBtn1, Filter.FAVORITED, "rsi.control_center.filter.favorited", countForFilter(Filter.FAVORITED));
        }
        if (enableAllButton != null) {
            int blocked = blockedCount();
            enableAllButton.visible = blocked > 0;
            enableAllButton.active = blocked > 0;
            enableAllButton.setMessage(Component.translatable("rsi.control_center.enable_all", blocked));
        }
    }

    private void updateChip(FlatButton button, Filter filter, String key, int count) {
        String label = Component.translatable(key).getString();
        button.setMessage(Component.literal(count > 0 ? label + " " + count : label));
        button.style(activeFilter == filter ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
    }

    private void clampScroll() {
        int rows = visibleRows();
        int totalRows = (filtered.size() + columns() - 1) / columns();
        scrollRow = Math.max(0, Math.min(scrollRow, Math.max(0, totalRows - rows)));
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        int wheelMouseX = mouseX, wheelMouseY = mouseY;
        boolean wheelOpen = themeButton != null && themeButton.isWheelOpen();
        if (wheelOpen) mouseX = mouseY = -10000;

        if (searchBox != null) {
            searchBox.setTextColor(Color.TEXT.value());
            searchBox.setTextColorUneditable(Color.MUTED.value());
        }

        int headerHeight = ControlCenterChrome.headerHeight(panelWidth);
        ControlCenterChrome.renderFrame(g, width, height, panelX, panelY, panelWidth, panelHeight,
                headerHeight, footerHeight, partialTick, UiBackgroundTarget.CONTROL_CENTER);

        // 顶栏左侧图标与标题
        ControlCenterChrome.drawHubIcon(g, panelX + 10, panelY + 9, 18, 1);
        int blocked = blockedCount();
        Component subtitle = blocked > 0
                ? Component.translatable("rsi.control_center.subtitle.with_blocked", machines.size(), blocked)
                : Component.translatable(view == View.GUI_ONLY
                        ? "rsi.control_center.hint.gui" : "rsi.control_center.hint.all");
        ControlCenterChrome.drawHeaderTitle(g, font, panelX + 34, panelY, nav.titleRight(), title, subtitle,
                blocked > 0 ? Color.WARNING.value() : Color.MUTED.value());

        // 顶栏居中三段导航凹槽
        ControlCenterChrome.drawHeaderNav(g, nav, panelY, false);

        // 工具条分割线 + 搜索框凹槽
        g.fill(panelX + 1, panelY + headerHeight + TOOLBAR_H, panelX + panelWidth - 1,
                panelY + headerHeight + TOOLBAR_H + 1, Color.BORDER.value());
        PlanUiDraw.well(g, searchX, searchY, searchW, 20);
        if (searchBox != null && searchBox.isFocused()) {
            g.renderOutline(searchX, searchY, searchW, 20, Color.ACTIVE_BORDER.value());
        }
        if (!searchText.isEmpty()) {
            boolean clearHover = inside(mouseX, mouseY, searchX + searchW - 16, searchY + 2, 14, 16);
            g.drawString(font, "×", searchX + searchW - 11, PlanUiDraw.textCenterY(font, searchY, 20),
                    clearHover ? Color.ERROR.value() : Color.MUTED.value(), false);
        }

        // 机器网格凹槽
        PlanUiDraw.well(g, wellX, wellY, wellW, wellH);
        renderGrid(g, mouseX, mouseY);

        // 底栏提示与计数
        renderFooterInfo(g);

        super.render(g, mouseX, mouseY, partialTick);

        if (!wheelOpen && !selectingBlacklist) {
            if (!ControlCenterChrome.renderWidgetTooltips(g, font, children(), mouseX, mouseY, host != null)) {
                if (!searchText.isEmpty() && inside(mouseX, mouseY, searchX + searchW - 16, searchY + 2, 14, 16)) {
                    g.renderComponentTooltip(font, PlanTooltips.action(
                            "rsi.control_center.search.clear.title",
                            "rsi.control_center.search.clear.body"), mouseX, mouseY);
                } else {
                    renderHoveredTooltip(g, mouseX, mouseY);
                }
            }
        }

        if (themeButton != null) {
            themeButton.renderWheel(g, font, width, height, wheelMouseX, wheelMouseY);
        }
    }

    private void renderFooterInfo(GuiGraphics g) {
        int footerTop = panelY + panelHeight - footerHeight;
        int leftX = enableAllButton != null && enableAllButton.visible
                ? enableAllButton.getX() + enableAllButton.getWidth() + 8
                : panelX + 12;
        int rightEdge = panelX + panelWidth - 10 - 78 - 8;
        int y = PlanUiDraw.textCenterY(font, footerTop, footerHeight);

        String count = Component.translatable("rsi.control_center.summary.count",
                filtered.size(), machines.size()).getString();
        int countW = font.width(count);
        if (rightEdge - leftX >= countW) {
            g.drawString(font, count, rightEdge - countW, y, Color.MUTED.value(), false);
            int hintMaxW = rightEdge - countW - leftX - 10;
            if (hintMaxW >= 60) {
                String hint = Component.translatable(view == View.GUI_ONLY
                        ? "rsi.control_center.hint.gui_footer"
                        : "rsi.control_center.hint.selection_short").getString();
                g.drawString(font, PlanWorkspaceChrome.fitText(font, hint, hintMaxW),
                        leftX, y, Color.MUTED.value(), false);
            }
        }
    }

    private void renderGrid(GuiGraphics g, int mouseX, int mouseY) {
        if (filtered.isEmpty()) {
            Component emptyTitle = Component.translatable(machines.isEmpty()
                    ? "rsi.control_center.empty" : "rsi.control_center.empty_filtered");
            Component emptyHint = Component.translatable(machines.isEmpty()
                    ? "rsi.control_center.empty_hint" : "rsi.control_center.empty_filtered_hint");
            int centerX = wellX + wellW / 2;
            int centerY = wellY + wellH / 2 - 11;
            String t = PlanWorkspaceChrome.fitText(font, emptyTitle.getString(), wellW - 24);
            String h = PlanWorkspaceChrome.fitText(font, emptyHint.getString(), wellW - 24);
            g.drawString(font, t, centerX - font.width(t) / 2, centerY, Color.TEXT.value(), false);
            g.drawString(font, h, centerX - font.width(h) / 2, centerY + 14, Color.MUTED.value(), false);
            return;
        }
        int columns = columns();
        int rows = visibleRows();
        int start = Math.min(scrollRow * columns, Math.max(0, filtered.size() - 1));
        int end = Math.min(filtered.size(), start + columns * rows);
        int selectedCount = 0;
        int selectedBlockedCount = 0;

        g.enableScissor(wellX + 1, wellY + 1, wellX + wellW - 1, wellY + wellH - 1);
        for (int index = start; index < end; index++) {
            int slot = index - start;
            int column = slot % columns;
            int row = slot / columns;
            int x = gridX + column * (tileWidth + GRID_GAP);
            int y = gridY + row * (TILE_HEIGHT + GRID_GAP);
            BindingInfo info = filtered.get(index);
            boolean selected = selectingBlacklist
                    && selectionDragged()
                    && tileIntersectsSelection(x, y);
            if (selected) {
                selectedCount++;
                if (MachinePreferenceClient.isBlocked(info)) selectedBlockedCount++;
            }
            renderTile(g, info, x, y, mouseX, mouseY, selected);
        }
        if (selectingBlacklist && selectionDragged()) {
            boolean willBlock = selectedCount > 0 && selectedBlockedCount < selectedCount;
            renderSelection(g, selectedCount, willBlock);
        }
        g.disableScissor();

        int totalRows = (filtered.size() + columns - 1) / columns;
        int maxScrollRow = Math.max(0, totalRows - rows);
        if (maxScrollRow > 0) {
            ControlCenterChrome.drawScrollbar(g, wellX + wellW - 5, wellY + 5, wellH - 10,
                    scrollRow, maxScrollRow);
        }
    }

    private void renderTile(GuiGraphics g, BindingInfo info,
                            int x, int y, int mouseX, int mouseY, boolean selected) {
        boolean blocked = MachinePreferenceClient.isBlocked(info);
        boolean favorite = MachinePreferenceClient.isFavorite(info);
        boolean openable = MachineEntryPolicy.isSelectable(info);
        boolean showBlocked = blocked && view == View.ALL_BOUND;
        boolean hovered = !selectingBlacklist && inside(mouseX, mouseY, x, y, tileWidth, TILE_HEIGHT);

        int stripe = showBlocked ? Color.ERROR.value()
                : (view == View.GUI_ONLY && favorite) ? Color.WARNING.value()
                : Color.ACCENT.value();
        PlanUiDraw.card(g, x, y, tileWidth, TILE_HEIGHT,
                ControlCenterChrome.cardFill(selected, hovered, showBlocked),
                ControlCenterChrome.cardBorder(selected, hovered, showBlocked),
                stripe);

        // 物品槽
        PlanUiDraw.slot(g, x + 8, y + 7, 24, 24);
        ItemStack icon = MachineTabRenderer.resolveIcon(info);
        if (!icon.isEmpty()) FluidTokenRenderer.render(g, icon, x + 12, y + 11);

        // 右上角解绑/收藏按钮（保留与测试热区兼容的 16×16 命中区）
        int actionX = x + tileWidth - 19;
        int actionY = y + 3;
        boolean actionHover = hovered && inside(mouseX, mouseY, actionX, actionY, 16, 16);
        if (view == View.GUI_ONLY) {
            int btnFill = actionHover ? Color.SELECTED.value() : Color.BUTTON.value();
            int btnBorder = favorite || actionHover ? Color.WARNING.value() : Color.BORDER.value();
            PlanUiDraw.bevelButton(g, actionX, actionY, 16, 16, btnFill, btnBorder, false);
            String star = favorite ? "★" : "☆";
            g.drawString(font, star, actionX + (16 - font.width(star)) / 2,
                    PlanUiDraw.textCenterY(font, actionY, 16),
                    favorite ? Color.WARNING.value() : Color.MUTED.value(), false);
        } else {
            int btnFill = actionHover ? Color.ERROR_SURFACE.value() : Color.BUTTON.value();
            int btnBorder = actionHover ? Color.ERROR.value() : Color.BORDER.value();
            PlanUiDraw.bevelButton(g, actionX, actionY, 16, 16, btnFill, btnBorder, false);
            g.drawString(font, "×", actionX + (16 - font.width("×")) / 2,
                    PlanUiDraw.textCenterY(font, actionY, 16),
                    actionHover ? Color.ERROR.value() : Color.MUTED.value(), false);
        }

        // 名称与状态微标
        int textX = x + 37;
        int nameMaxW = Math.max(16, actionX - textX - 4);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, displayName(info), nameMaxW),
                textX, y + 7, Color.TEXT.value(), false);

        int tagY = y + 20;
        if (view == View.ALL_BOUND) {
            String autoLabel = Component.translatable(showBlocked
                    ? "rsi.control_center.tag.blocked" : "rsi.control_center.tag.auto").getString();
            int autoColor = showBlocked ? Color.ERROR.value() : Color.READY.value();
            int usedW = ControlCenterChrome.drawTag(g, font, autoLabel, textX, tagY, autoColor);
            if (openable) {
                String guiLabel = Component.translatable("rsi.control_center.tag.gui").getString();
                int guiW = font.width(guiLabel) + 8;
                if (textX + usedW + 3 + guiW <= x + tileWidth - 5) {
                    ControlCenterChrome.drawTag(g, font, guiLabel, textX + usedW + 3, tagY, Color.ACCENT.value());
                }
            }
        } else if (favorite) {
            ControlCenterChrome.drawTag(g, font,
                    Component.translatable("rsi.control_center.flag.favorite").getString(),
                    textX, tagY, Color.WARNING.value());
        } else {
            g.drawString(font, PlanWorkspaceChrome.fitText(font, dimensionLabel(info.dim()), tileWidth - 44),
                    textX, tagY + 2, Color.MUTED.value(), false);
        }

        // 分割线 + 维度/坐标 + 右下角重命名铅笔按钮
        g.fill(x + 7, y + 39, x + tileWidth - 7, y + 40, Color.BORDER.value());
        int renameX = x + tileWidth - 21;
        int renameY = y + 46;
        int metaMaxW = Math.max(20, (canRename(info) ? renameX : x + tileWidth - 6) - (x + 8) - 4);
        String dimText = dimensionLabel(info.dim());
        String coords = info.pos().getX() + ", " + info.pos().getY() + ", " + info.pos().getZ();
        g.drawString(font, PlanWorkspaceChrome.fitText(font, dimText, metaMaxW),
                x + 8, y + 44, Color.MUTED.value(), false);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, coords, metaMaxW),
                x + 8, y + 55, Color.ACCENT.value(), false);

        if (canRename(info)) {
            boolean renameHover = hovered && inside(mouseX, mouseY, renameX, renameY, 16, 16);
            renderRenameIcon(g, renameX, renameY, renameHover);
        }
    }

    private void renderRenameIcon(GuiGraphics g, int x, int y, boolean hovered) {
        int fill = hovered ? Color.SELECTED.value() : Color.BUTTON.value();
        int border = hovered ? Color.ACCENT.value() : Color.BORDER.value();
        PlanUiDraw.bevelButton(g, x, y, 16, 16, fill, border, false);
        int fg = hovered ? Color.ACCENT.value() : Color.TEXT.value();
        for (int step = 0; step < 6; step++) {
            g.fill(x + 4 + step, y + 10 - step, x + 6 + step, y + 12 - step, fg);
        }
        g.fill(x + 3, y + 12, x + 5, y + 13, Color.MUTED.value());
    }

    private void renderHoveredTooltip(GuiGraphics g, int mouseX, int mouseY) {
        TileBounds bounds = hoveredTileBounds(mouseX, mouseY);
        if (bounds == null) return;
        BindingInfo info = bounds.info();
        int x = bounds.x();
        int y = bounds.y();

        // 子控件精准悬浮提示
        if (canRename(info) && inside(mouseX, mouseY, x + tileWidth - 21, y + 46, 16, 16)) {
            g.renderComponentTooltip(font, PlanTooltips.action(
                    "rsi.control_center.rename",
                    "rsi.control_center.tooltip.rename_body",
                    "rsi.control_center.tooltip.rename_hint"), mouseX, mouseY);
            return;
        }
        if (inside(mouseX, mouseY, x + tileWidth - 19, y + 3, 16, 16)) {
            if (view == View.ALL_BOUND) {
                g.renderComponentTooltip(font, PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.RED, "rsi.control_center.unbind"),
                        PlanTooltips.body("rsi.control_center.rule.unbind"),
                        PlanTooltips.hint("rsi.control_center.tooltip.unbind_hint")), mouseX, mouseY);
            } else {
                boolean fav = MachinePreferenceClient.isFavorite(info);
                g.renderComponentTooltip(font, PlanTooltips.of(
                        PlanTooltips.title(ChatFormatting.GOLD, fav
                                ? "rsi.control_center.favorite.remove" : "rsi.control_center.favorite.add"),
                        PlanTooltips.body("rsi.control_center.rule.favorite"),
                        PlanTooltips.hint("rsi.control_center.tooltip.favorite_hint")), mouseX, mouseY);
            }
            return;
        }

        // 卡片正文规范 2~3 行悬浮提示（不使用难辨认的深灰）
        boolean blocked = MachinePreferenceClient.isBlocked(info);
        ChatFormatting titleColor = (view == View.ALL_BOUND && blocked) ? ChatFormatting.RED : ChatFormatting.AQUA;
        List<Component> body = new ArrayList<>();
        if (!info.customName().isEmpty()) {
            body.add(PlanTooltips.body("rsi.control_center.tooltip.original_name",
                    MachineDisplayNameResolver.defaultDisplayName(info)));
        }
        String dimName = dimensionLabel(info.dim());
        String dimId = info.dim().toString();
        String location = dimName.equals(dimId)
                ? dimName + " · " + info.pos().toShortString()
                : dimName + " (" + dimId + ") · " + info.pos().toShortString();
        body.add(PlanTooltips.bodyText(location));
        if (view == View.ALL_BOUND) {
            body.add(PlanTooltips.body(blocked ? ChatFormatting.RED : ChatFormatting.GREEN,
                    blocked ? "rsi.control_center.flag.blocked" : "rsi.control_center.tooltip.auto_enabled"));
        }
        String hintKey = view == View.GUI_ONLY
                ? "rsi.control_center.tooltip.card_gui_hint"
                : (MachineEntryPolicy.isSelectable(info)
                        ? (blocked ? "rsi.control_center.tooltip.card_open_allow_hint"
                                : "rsi.control_center.tooltip.card_open_block_hint")
                        : (blocked ? "rsi.control_center.tooltip.card_allow_hint"
                                : "rsi.control_center.tooltip.card_block_hint"));
        g.renderComponentTooltip(font, PlanTooltips.of(
                PlanTooltips.titleText(titleColor, displayName(info)),
                body,
                PlanTooltips.hint(hintKey)), mouseX, mouseY);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (themeButton != null && themeButton.mouseClicked(mouseX, mouseY, button)) return true;
        if (button == 0 && !searchText.isEmpty() && inside(mouseX, mouseY, searchX + searchW - 16, searchY + 2, 14, 16)) {
            if (searchBox != null) searchBox.setValue("");
            searchText = "";
            scrollRow = 0;
            refilter();
            return true;
        }
        if (button == 0 && inside(mouseX, mouseY, searchX, searchY, searchW, 20) && searchBox != null) {
            setFocused(searchBox);
            searchBox.setFocused(true);
            return searchBox.mouseClicked(mouseX, mouseY, button);
        }
        if (view == View.ALL_BOUND && button == 1
                && inside(mouseX, mouseY, gridX, gridY, gridWidth, gridHeight)) {
            if (searchBox != null) searchBox.setFocused(false);
            selectingBlacklist = true;
            rightClickStartMachine = hoveredMachine(mouseX, mouseY);
            selectionStartX = clampX(mouseX);
            selectionStartY = clampY(mouseY);
            selectionCurrentX = selectionStartX;
            selectionCurrentY = selectionStartY;
            return true;
        }
        BindingInfo info = hoveredMachine(mouseX, mouseY);
        if (info != null) {
            if (searchBox != null) searchBox.setFocused(false);
            TileBounds bounds = hoveredTileBounds(mouseX, mouseY);
            if (canRename(info) && bounds != null && inside(mouseX, mouseY,
                    bounds.x() + tileWidth - 21, bounds.y() + 46, 16, 16) && button == 0) {
                showPage(new MachineRenameScreen(info, () -> showPage(this)));
                return true;
            }
            if (view == View.ALL_BOUND && bounds != null && inside(mouseX, mouseY,
                    bounds.x() + tileWidth - 19, bounds.y() + 3, 16, 16)) {
                if (button == 0) {
                    MachineTabHandler.onUnbind(info);
                    machines.remove(info);
                    refilter();
                }
                return true;
            }
            if (view == View.GUI_ONLY && bounds != null && inside(mouseX, mouseY,
                    bounds.x() + tileWidth - 19, bounds.y() + 3, 16, 16)) {
                if (button == 0) {
                    MachinePreferenceClient.requestFavoriteToggle(info);
                    refreshMachines();
                }
                return true;
            }
            if (button == 0 && MachineEntryPolicy.isSelectable(info)) {
                MachineTabHandler.onClick(info);
                return true;
            }
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (themeButton != null && themeButton.isWheelOpen()) {
            return themeButton.wheelMouseDragged(mouseX, mouseY, button);
        }
        if (selectingBlacklist && button == 1) {
            selectionCurrentX = clampX(mouseX);
            selectionCurrentY = clampY(mouseY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (themeButton != null && themeButton.isWheelOpen()) {
            return themeButton.wheelMouseReleased(button);
        }
        if (selectingBlacklist && button == 1) {
            selectionCurrentX = clampX(mouseX);
            selectionCurrentY = clampY(mouseY);
            if (!selectionDragged()) {
                BindingInfo info = rightClickStartMachine;
                if (info != null) {
                    MachinePreferenceClient.requestAutomationBlockToggle(info);
                    refreshMachines();
                }
            } else {
                List<BindingInfo> selected = machinesInSelection();
                if (!selected.isEmpty()) {
                    boolean allBlocked = selected.stream().allMatch(MachinePreferenceClient::isBlocked);
                    MachinePreferenceClient.requestAutomationBlocked(selected, !allBlocked);
                    refreshMachines();
                }
            }
            clearSelection();
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (themeButton != null && themeButton.wheelScrolled(delta)) return true;
        if (selectingBlacklist) clearSelection();
        if (inside(mouseX, mouseY, wellX, wellY, wellW, wellH)) {
            scrollRow = Math.max(0, scrollRow - (int) Math.signum(delta));
            clampScroll();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (themeButton != null && themeButton.wheelKeyPressed(key, scan, modifiers)) return true;
        if (searchBox != null && searchBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                if (!searchText.isEmpty()) {
                    searchBox.setValue("");
                    return true;
                }
                searchBox.setFocused(false);
                return true;
            }
            if (searchBox.keyPressed(key, scan, modifiers)) return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        if (themeButton != null && themeButton.wheelCharTyped(character, modifiers)) return true;
        if (searchBox != null && searchBox.isFocused()) return searchBox.charTyped(character, modifiers);
        return super.charTyped(character, modifiers);
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (themeButton != null && themeButton.wheelFilesDrop(paths)) return;
        super.onFilesDrop(paths);
    }

    private int columns() {
        return Math.max(1, (gridWidth + GRID_GAP) / (MIN_TILE_WIDTH + GRID_GAP));
    }

    private int visibleRows() {
        return Math.max(1, (gridHeight + GRID_GAP) / (TILE_HEIGHT + GRID_GAP));
    }

    @Nullable
    private BindingInfo hoveredMachine(double mouseX, double mouseY) {
        TileBounds bounds = hoveredTileBounds(mouseX, mouseY);
        return bounds == null ? null : bounds.info();
    }

    @Nullable
    private TileBounds hoveredTileBounds(double mouseX, double mouseY) {
        int columns = columns();
        int rows = visibleRows();
        int start = Math.min(scrollRow * columns, Math.max(0, filtered.size() - 1));
        int end = Math.min(filtered.size(), start + columns * rows);
        for (int index = start; index < end; index++) {
            int slot = index - start;
            int x = gridX + (slot % columns) * (tileWidth + GRID_GAP);
            int y = gridY + (slot / columns) * (TILE_HEIGHT + GRID_GAP);
            if (inside(mouseX, mouseY, x, y, tileWidth, TILE_HEIGHT)) {
                return new TileBounds(x, y, filtered.get(index));
            }
        }
        return null;
    }

    private boolean selectionDragged() {
        return Math.abs(selectionCurrentX - selectionStartX) >= DRAG_THRESHOLD
                || Math.abs(selectionCurrentY - selectionStartY) >= DRAG_THRESHOLD;
    }

    private boolean tileIntersectsSelection(int x, int y) {
        double left = Math.min(selectionStartX, selectionCurrentX);
        double top = Math.min(selectionStartY, selectionCurrentY);
        double right = Math.max(selectionStartX, selectionCurrentX);
        double bottom = Math.max(selectionStartY, selectionCurrentY);
        return left < x + tileWidth && right > x && top < y + TILE_HEIGHT && bottom > y;
    }

    private List<BindingInfo> machinesInSelection() {
        int columns = columns();
        int rows = visibleRows();
        int start = Math.min(scrollRow * columns, Math.max(0, filtered.size() - 1));
        int end = Math.min(filtered.size(), start + columns * rows);
        List<BindingInfo> selected = new ArrayList<>();
        for (int index = start; index < end; index++) {
            int slot = index - start;
            int x = gridX + (slot % columns) * (tileWidth + GRID_GAP);
            int y = gridY + (slot / columns) * (TILE_HEIGHT + GRID_GAP);
            if (tileIntersectsSelection(x, y)) selected.add(filtered.get(index));
        }
        return selected;
    }

    private void renderSelection(GuiGraphics g, int selectedCount, boolean willBlock) {
        int x = (int) Math.floor(Math.min(selectionStartX, selectionCurrentX));
        int y = (int) Math.floor(Math.min(selectionStartY, selectionCurrentY));
        int right = (int) Math.ceil(Math.max(selectionStartX, selectionCurrentX));
        int bottom = (int) Math.ceil(Math.max(selectionStartY, selectionCurrentY));
        int width = Math.max(1, right - x);
        int height = Math.max(1, bottom - y);
        int color = willBlock ? Color.ERROR.value() : Color.READY.value();
        g.fill(x, y, right, bottom, PlanUiDraw.withAlpha(color, 0x36));
        g.renderOutline(x, y, width, height, color);
        if (selectedCount > 0) {
            String count = Component.translatable(
                    willBlock ? "rsi.control_center.selection.block" : "rsi.control_center.selection.allow",
                    selectedCount).getString();
            int badgeWidth = font.width(count) + 10;
            int badgeX = Math.max(gridX, Math.min(right + 4, panelX + panelWidth - badgeWidth - 8));
            int badgeY = Math.max(gridY + 2, y - 16);
            PlanUiDraw.framed(g, badgeX, badgeY, badgeWidth, 14, 0, Color.SELECTED.value(), color);
            g.drawString(font, count, badgeX + 5, PlanUiDraw.textCenterY(font, badgeY, 14), color, false);
        }
    }

    private void clearSelection() {
        selectingBlacklist = false;
        selectionStartX = 0;
        selectionStartY = 0;
        selectionCurrentX = 0;
        selectionCurrentY = 0;
        rightClickStartMachine = null;
    }

    private double clampX(double x) {
        return Math.max(gridX, Math.min(gridX + gridWidth, x));
    }

    private double clampY(double y) {
        return Math.max(gridY, Math.min(gridY + gridHeight, y));
    }

    static String dimensionLabel(ResourceLocation dimension) {
        return SharedText.dimensionName(dimension).getString();
    }

    private Component displayComponent(BindingInfo info) {
        return MachineDisplayNameResolver.displayName(info);
    }

    private static boolean canRename(BindingInfo info) {
        return info.bindingBookId() != null && info.endpointId() != null;
    }

    private String displayName(BindingInfo info) {
        return displayComponent(info).getString();
    }

    private static boolean inside(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    @Override
    public void onClose() {
        clearSelection();
        showPage(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private record TileBounds(int x, int y, BindingInfo info) {}
}

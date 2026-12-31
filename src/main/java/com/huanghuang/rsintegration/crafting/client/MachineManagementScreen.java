package com.huanghuang.rsintegration.crafting.client;

import com.huanghuang.rsintegration.client.ui.CloseToGame;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.NavTabButton;

import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;

import com.huanghuang.rsintegration.client.gui.ControlCenterScreen;

import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;

import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;

import com.huanghuang.rsintegration.crafting.ui.PlanSurface;

import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;

import com.huanghuang.rsintegration.client.ui.UiRect;

import com.huanghuang.rsintegration.client.ui.UiScroll;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;

import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;

import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.client.ExecutionMonitorClient;

import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;

import com.huanghuang.rsintegration.crafting.ui.CraftWorkspaceNavigation;

import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;

import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;

import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;

import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;

import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;

import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;

import com.huanghuang.rsintegration.machine.client.MachineDisplayNameResolver;

import com.huanghuang.rsintegration.machine.client.MachineEntryPolicy;

import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;

import com.huanghuang.rsintegration.machine.client.MachineTabHandler;

import com.huanghuang.rsintegration.machine.client.MachineTabRenderer;

import com.huanghuang.rsintegration.machine.client.data.BindingCache;

import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;

import com.huanghuang.rsintegration.util.SharedText;

import net.minecraft.ChatFormatting;

import net.minecraft.client.Minecraft;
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

import java.util.EnumMap;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.client.MachineCenterPainter.canRename;

/** Bound machine hub screen: cards, Pinyin search, filter chips, rename, favorite/unbind, marquee blacklist. */

public final class MachineManagementScreen extends ControlCenterScreen {

    static { registerNavigation(); }

    public static void registerNavigation() {

        CraftWorkspaceNavigation.registerMachines(

                (parent, host) -> new MachineManagementScreen(parent, View.ALL_BOUND, host),

                () -> new MachineManagementScreen(null, View.GUI_ONLY),

                MachineManagementScreen.class::isInstance);

    }

    public enum View { GUI_ONLY, ALL_BOUND }

    public enum Filter {

        ALL("all"), AUTO_ENABLED("auto_enabled"), AUTO_BLOCKED("auto_blocked"), OPENABLE("openable"), FAVORITED("favorited");

        final String suffix;

        Filter(String suffix) { this.suffix = suffix; }

    }

    private static final int TOOLBAR_H = 30, FOOTER_H = ControlCenterChrome.FOOTER_HEIGHT;

    private static final int GRID_GAP = 8, MIN_TILE_WIDTH = 152, TILE_HEIGHT = 68;

    private static final double DRAG_THRESHOLD = 3.0;

    record ViewState(Filter filter, String search, int scroll) {}

    private static final EnumMap<View, ViewState> VIEW_STATES = new EnumMap<>(View.class);

    static Filter initialFilter(View view, ViewState saved) {

        return saved != null ? saved.filter() : view == View.GUI_ONLY ? Filter.FAVORITED : Filter.ALL;

    }

    private final List<BindingInfo> machines = new ArrayList<>();

    private final List<BindingInfo> filtered = new ArrayList<>();

    private final UiScroll rowScroll = new UiScroll();

    private final View entry;

    private View view;

    @Nullable private MachineCenterLayout layout;

    @Nullable private MachineCenterPainter painter;

    @Nullable private List<BindingInfo> snapshot;

    @Nullable private PendingRename pendingRename;

    private record PendingRename(BindingInfo machine, List<BindingInfo> before) {}

    private List<?> favorites = List.of();

    private List<?> blockedSnapshot = List.of();

    private int blockedTotal;

    private int scrollGrab = -1;

    private String summary = "";
    private String priorityHint = "";

    private boolean ignoreSlash;

    @Nullable private final Screen parent;

    @Nullable private final PlanScreenHost host;

    private Filter activeFilter = Filter.ALL;

    private String searchText = "";

    private PlanFlatEditBox searchBox;

    private Button plansButton;

    private CraftingThemeButton themeButton;

    private FlatButton[] filterBtns = new FlatButton[0];

    private Filter[] filterDefs = new Filter[0];

    private FlatButton enableAllButton;

    private UiRect panel = UiRect.EMPTY, searchRect = UiRect.EMPTY, wellRect = UiRect.EMPTY;

    private ControlCenterChrome.NavLayout nav;

    // Inspected via reflection by MachineManagementScreenTest — preserve exact names and semantics.

    private int gridX, gridY, gridWidth, gridHeight, tileWidth, footerHeight;

    private boolean selectingBlacklist;

    private double selStartX, selStartY, selCurX, selCurY;

    @Nullable private BindingInfo rightClickStartMachine;

    public MachineManagementScreen(@Nullable Screen parent, View view) { this(parent, view, null); }

    public MachineManagementScreen(@Nullable Screen parent, View view, @Nullable PlanScreenHost host) {

        super(Component.translatable(view == View.GUI_ONLY ? "rsi.control_center.gui_machines" : "rsi.control_center.all_machines"));

        this.view = view == null ? View.ALL_BOUND : view;

        this.entry = this.view;

        ViewState saved = VIEW_STATES.get(this.view);

        activeFilter = initialFilter(this.view, saved);

        if (saved != null) { searchText = saved.search(); rowScroll.setOffset(saved.scroll()); }

        this.parent = parent; this.host = host;

    }

    public static int boundMachineCount() { return BindingCache.getInstance().getAll().size(); }

    public static boolean hasBlockedMachine() {

        for (var info : BindingCache.getInstance().getAll()) if (MachinePreferenceClient.isBlocked(info)) return true;

        return false;

    }

    private int executionCount() {

        if (centerMoon()) return CraftProgressTracker.taskSnapshots().size();

        int c = 0;

        for (CraftProgressSnapshot s : CraftProgressTracker.taskSnapshots()) {

            if (!s.isTerminal() || s.result() == CraftProgressSnapshot.Result.FAILED) c++;

        }

        return c;

    }

    private static boolean hasFailedExecution() {

        for (CraftProgressSnapshot s : CraftProgressTracker.taskSnapshots()) if (s.result() == CraftProgressSnapshot.Result.FAILED) return true;

        return false;

    }

    @Override

    protected void initCenter() {

        clearWidgets(); clearSelection();

        snapshot = null;

        ignoreSlash = false;

        if (!centerMoon() && entry == View.ALL_BOUND && view != entry) {

            view = entry;

            activeFilter = Filter.ALL;

        }

        ViewState saved = VIEW_STATES.get(view);

        activeFilter = initialFilter(view, saved);

        if (saved != null) {

            searchText = saved.search();

            rowScroll.setOffset(saved.scroll());

        }

        updateLayout();

        int tabW = nav.tabW();

        themeButton = addRenderableWidget(new CraftingThemeButton(nav.themeX(), panel.y() + 9, UiBackgroundTarget.CONTROL_CENTER));

        themeButton.setWheelViewport(canvasWidth(), canvasHeight());

        addRenderableWidget(new FlatButton(nav.closeX(), panel.y() + 9, 18, 18, Component.literal("×"),
                b -> { clearSelection(); CloseToGame.close(minecraft); }).tool(PlanControlIcon.CLOSE));

        plansButton = addRenderableWidget(new NavTabButton(nav.tabX(0), nav.tabY(), tabW, 20, Component.translatable("rsi.planning.tasks.open"), false,

                PlanBackgroundClient::taskCount, PlanBackgroundClient::hasAttentionPlans, b -> openPlans()));

        plansButton.active = host == null || host.rsi$canOpenPlans();

        addRenderableWidget(new NavTabButton(nav.tabX(1), nav.tabY(), tabW, 20, Component.translatable("rsi.planning.tasks.executions"), false,

                host == null ? () -> ExecutionMonitorClient.taskCount(parent, executionCount()) : host::rsi$monitorTaskCount,

                host == null ? MachineManagementScreen::hasFailedExecution : host::rsi$monitorNeedsAttention,

                b -> { if (host != null) host.rsi$setPlanPage(null); else if (minecraft != null) CraftWorkspaceNavigation.openMonitorOrReturn(parent); }));

        addRenderableWidget(new NavTabButton(nav.tabX(2), nav.tabY(), tabW, 20, Component.translatable("rsi.control_center.machines"), true,

                () -> layout != null && view == View.GUI_ONLY && snapshot != null ? snapshot.size() : machines.size(),

                () -> blockedCount() > 0, b -> {}));

        int toolY = panel.y() + ControlCenterChrome.headerHeight(panel.w()) + 5;

        filterDefs = view == View.ALL_BOUND

                ? new Filter[]{ Filter.ALL, Filter.AUTO_ENABLED, Filter.AUTO_BLOCKED, Filter.OPENABLE }

                : new Filter[]{ Filter.ALL, Filter.FAVORITED };

        if (view != View.ALL_BOUND && activeFilter != Filter.ALL && activeFilter != Filter.FAVORITED) activeFilter = Filter.ALL;

        int prefChip = view == View.ALL_BOUND ? (panel.w() >= 510 ? 64 : 52) : 72;

        var fl = ControlCenterChrome.layoutFilters(panel.w() - 20, filterDefs.length, prefChip, 96);

        searchRect = layout != null ? layout.search() : new UiRect(panel.x() + 10, toolY, fl.searchWidth(), 20);

        int inset = layout == null ? 6 : 17;

        searchBox = new PlanFlatEditBox(font, searchRect.x() + inset, searchRect.y() + 6, Math.max(1, searchRect.w() - inset - 17), 10,

                Component.translatable("rsi.control_center.search"));

        searchBox.setHint(Component.translatable("rsi.control_center.search_hint"));

        searchBox.setMaxLength(96);

        searchBox.setValue(searchText);

        searchBox.setResponder(v -> { searchText = v == null ? "" : v; rowScroll.reset(); refilter(); });

        addRenderableWidget(searchBox);

        filterBtns = new FlatButton[filterDefs.length];

        for (int i = 0; i < filterDefs.length; i++) {

            Filter f = filterDefs[i];

            String base = "rsi.control_center.filter." + f.suffix;

            int x = layout != null ? layout.chipX(i) : searchRect.x() + fl.chipX(i);

            int y = layout != null ? layout.toolbar().y() + 2 : toolY + fl.chipRowOffset();

            int w = layout != null ? layout.chipWidth() : fl.chipWidth();

            filterBtns[i] = addRenderableWidget(new FlatButton(x, y, w, layout == null ? 20 : 16,

                    Component.translatable(base), b -> { if (activeFilter != f) { activeFilter = f; rowScroll.reset(); refilter(); } }));

        }

        int fy = panel.bottom() - footerHeight + (footerHeight - 20) / 2;

        enableAllButton = view == View.ALL_BOUND

                ? addRenderableWidget(new FlatButton(layout == null ? panel.x() + 10 : layout.enable().x(), fy,

                        layout == null ? 92 : layout.enable().w(), 20, Component.empty(), b -> enableAllBlockedMachines())

                        .style(FlatButton.Style.SUCCESS)

                        .tip(PlanTooltips.action("rsi.control_center.enable_all.title", "rsi.control_center.enable_all.body", "rsi.control_center.enable_all.hint")))

                : null;

        if (layout != null && enableAllButton != null) enableAllButton.icon(PlanControlIcon.POWER);

        if (layout != null && entry == View.ALL_BOUND) {

            boolean goToFavorites = view == View.ALL_BOUND;

            String key = goToFavorites ? "rsi.control_center.shortcut_favorites" : "rsi.control_center.machines";

            addRenderableWidget(new FlatButton(layout.mode().x(), fy, layout.mode().w(), 20,

                    Component.translatable(key), b -> switchView())

                    .icon(goToFavorites ? PlanControlIcon.STAR : PlanControlIcon.BACK)

                    .tip(PlanTooltips.action(key, goToFavorites ? "rsi.control_center.hint.gui" : "rsi.control_center.hint.all")));

        }

        int backX = layout == null ? panel.right() - 88 : layout.back().x();

        int backWidth = layout == null ? 78 : layout.back().w();

        addRenderableWidget(new FlatButton(backX, fy, backWidth, 20, Component.translatable("gui.back"), b -> onClose()));

        refreshMachines();

        MachineTabHandler.requestBindingSync();

    }

    private void switchView() {

        VIEW_STATES.put(view, new ViewState(activeFilter, searchText, rowScroll.offset()));

        view = view == View.ALL_BOUND ? View.GUI_ONLY : View.ALL_BOUND;

        ViewState restored = VIEW_STATES.get(view);

        activeFilter = initialFilter(view, restored);

        searchText = restored == null ? "" : restored.search();

        rowScroll.setOffset(restored == null ? 0 : restored.scroll());

        setFocused(null);

        rebuildWidgets();

    }

    private void enableAllBlockedMachines() {

        List<BindingInfo> list = new ArrayList<>();

        for (BindingInfo info : machines) if (MachinePreferenceClient.isBlocked(info)) list.add(info);

        if (!list.isEmpty()) { MachinePreferenceClient.requestAutomationBlocked(list, false); refreshMachines(); }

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

        int pw = centerWidth(), ph = centerHeight();

        footerHeight = FOOTER_H;

        panel = UiRect.centered(canvasWidth(), canvasHeight(), pw, ph);

        nav = centerMoon() ? ControlCenterChrome.centerHeader(panel.x(), panel.y(), pw)

                : ControlCenterChrome.layoutHeaderNav(panel.x(), panel.y(), pw);

        int hdrH = ControlCenterChrome.headerHeight(pw);

        layout = centerMoon() ? MachineCenterLayout.create(panel, hdrH, footerHeight, view == View.ALL_BOUND ? 4 : 2) : null;

        painter = layout == null ? null : new MachineCenterPainter(layout, font, view == View.GUI_ONLY);

        if (layout != null) {

            wellRect = layout.grid();

            gridX = wellRect.x(); gridY = wellRect.y();

            gridWidth = wellRect.w(); gridHeight = wellRect.h();

            tileWidth = layout.tileWidth();

            return;

        }

        wellRect = new UiRect(panel.x() + 10, panel.y() + hdrH + TOOLBAR_H + 5, Math.max(40, pw - 20),

                Math.max(TILE_HEIGHT + 12, ph - hdrH - TOOLBAR_H - footerHeight - 10));

        gridX = wellRect.x() + 6; gridY = wellRect.y() + 6;

        gridWidth = Math.max(1, wellRect.w() - 19); gridHeight = Math.max(TILE_HEIGHT, wellRect.h() - 12);

        tileWidth = Math.max(1, (gridWidth - (columns() - 1) * GRID_GAP) / columns());

    }

    @Override public Rect2i centerBounds() { return new Rect2i(panel.x(), panel.y(), panel.w(), panel.h()); }

    private void refreshMachines() {

        List<BindingInfo> current = MachineTabHandler.getAllBoundMachinesForManagement();

        // 三份不可变列表分别更新，即使绑定数量没变，筛选结果也可能变化。

        List<?> nextFavorites = MachinePreferenceClient.favorites();

        List<?> nextBlocked = MachinePreferenceClient.blockedSnapshot();

        if (current == snapshot && nextFavorites == favorites && nextBlocked == blockedSnapshot) return;

        snapshot = current;

        favorites = nextFavorites;

        blockedSnapshot = nextBlocked;

        if (painter != null) painter.invalidate();

        machines.clear();

        for (BindingInfo info : current) {

            if (view != View.GUI_ONLY || MachineEntryPolicy.isSelectable(info)) machines.add(info);

        }

        machines.sort(Comparator.comparing(this::displayName, String.CASE_INSENSITIVE_ORDER)

                .thenComparing(i -> i.dim().toString()).thenComparing(i -> i.pos().asLong()));

        refilter();

        // 重命名可能使卡片换页，等服务端刷新后再按稳定的端点标识定位。

        if (pendingRename != null && pendingRename.before() != current) {

            BindingInfo old = pendingRename.machine();

            pendingRename = null;

            if (layout == null || !canRename(old)) return;

            for (int i = 0; i < filtered.size(); i++) {

                BindingInfo info = filtered.get(i);

                if (old.bindingBookId().equals(info.bindingBookId()) && old.endpointId().equals(info.endpointId())) {

                    rowScroll.ensureVisible(layout.tileY(i, 0) - gridY, layout.tileHeight(), gridHeight);

                    break;

                }

            }

        }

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

        String query = searchText.replace('，', ' ').replace(',', ' ').trim();

        String enabled = query.isEmpty() ? "" : Component.translatable("rsi.control_center.tag.auto").getString();

        String disabled = query.isEmpty() ? "" : Component.translatable("rsi.control_center.tag.blocked").getString();

        String open = query.isEmpty() ? "" : Component.translatable("rsi.control_center.tag.gui").getString();

        String saved = query.isEmpty() ? "" : Component.translatable("rsi.control_center.filter.favorited").getString();

        for (BindingInfo info : machines) {

            if (!matchesFilter(info, activeFilter)) continue;

            if (query.isEmpty() || ControlCenterChrome.matchesPinyinQuery(query, displayName(info), info.displayName(),

                    MachineDisplayNameResolver.defaultDisplayName(info).getString(), info.blockKey(), info.blockRegKey(),

                    dimensionLabel(info.dim()), info.dim().toString(), info.pos().toShortString(),

                    MachinePreferenceClient.isBlocked(info) ? disabled : enabled, MachineEntryPolicy.isSelectable(info) ? open : "",

                    MachinePreferenceClient.isFavorite(info) ? saved : "")) filtered.add(info);

        }

        blockedTotal = view == View.ALL_BOUND ? countForFilter(Filter.AUTO_BLOCKED) : 0;

        if (layout != null && view == View.GUI_ONLY && snapshot != null) {

            for (BindingInfo info : snapshot) if (MachinePreferenceClient.isBlocked(info)) blockedTotal++;

        }

        if (layout == null) {

            int totalRows = (filtered.size() + columns() - 1) / columns();

            rowScroll.setMaxOffset(Math.max(0, totalRows - visibleRows()));

        } else {

            rowScroll.setMaxOffset(layout.maxOffset(filtered.size()));

            summary = Component.translatable("rsi.control_center.summary.count", filtered.size(), machines.size()).getString();
            priorityHint = view == View.ALL_BOUND ? Component.translatable("rsi.machine.priority.hint").getString() : "";

        }

        for (int i = 0; i < filterBtns.length; i++) {

            if (filterBtns[i] == null) continue;

            Filter f = filterDefs[i];

            int count = f == Filter.ALL ? machines.size() : countForFilter(f);

            if (layout == null) {

                String label = Component.translatable("rsi.control_center.filter." + f.suffix).getString();

                filterBtns[i].setMessage(Component.literal(count > 0 ? label + " " + count : label));

            } else {

                int tone = f == Filter.AUTO_ENABLED ? Color.READY.value() : f == Filter.AUTO_BLOCKED ? Color.ERROR.value() : 0;

                filterBtns[i].chip(count, tone);

            }

            filterBtns[i].style(activeFilter == f ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);

        }

        if (enableAllButton != null) {

            int blocked = blockedCount();

            enableAllButton.visible = enableAllButton.active = blocked > 0;

            enableAllButton.setMessage(Component.translatable("rsi.control_center.enable_all", blocked));

        }

    }

    private int blockedCount() { return blockedTotal; }

    private int countForFilter(Filter f) {

        int c = 0; for (BindingInfo i : machines) if (matchesFilter(i, f)) c++; return c;

    }

    @Override

    public void renderCenter(GuiGraphics g, int mx, int my, float pt) {

        int wheelMx = mx, wheelMy = my;

        boolean wheelOpen = themeButton != null && themeButton.isWheelOpen();

        if (wheelOpen) mx = my = -10000;

        if (searchBox != null) { searchBox.setTextColor(Color.TEXT.value()); searchBox.setTextColorUneditable(Color.MUTED.value()); }

        int hdrH = ControlCenterChrome.headerHeight(panel.w());

        ControlCenterChrome.renderFrame(g, canvasWidth(), canvasHeight(), panel.x(), panel.y(), panel.w(), panel.h(), hdrH, footerHeight, pt, UiBackgroundTarget.CONTROL_CENTER);

        ControlCenterChrome.drawHubIcon(g, panel.x() + 10, panel.y() + 9, 18, 1);

        ControlCenterChrome.drawCenterTitle(g, font, panel.x() + 34, panel.y(), nav.titleRight());

        ControlCenterChrome.drawHeaderNav(g, nav, panel.y(), false);

        UiRect clearBtn = new UiRect(searchRect.right() - 16, searchRect.y() + 2, 14, 16);

        if (painter != null) {

            painter.toolbar(g, searchBox != null && searchBox.isFocused(), !searchText.isEmpty(), clearBtn.contains(mx, my));

        } else {

            g.fill(panel.x() + 1, panel.y() + hdrH + TOOLBAR_H, panel.right() - 1, panel.y() + hdrH + TOOLBAR_H + 1, Color.BORDER.value());

            PlanUiDraw.well(g, searchRect.x(), searchRect.y(), searchRect.w(), searchRect.h());

            if (searchBox != null && searchBox.isFocused()) g.renderOutline(searchRect.x(), searchRect.y(), searchRect.w(), searchRect.h(), Color.ACTIVE_BORDER.value());

            if (!searchText.isEmpty()) {

                g.drawString(font, "×", searchRect.right() - 11, PlanUiDraw.textCenterY(font, searchRect.y(), 20),

                        clearBtn.contains(mx, my) ? Color.ERROR.value() : Color.MUTED.value(), false);

            }

            PlanUiDraw.well(g, wellRect.x(), wellRect.y(), wellRect.w(), wellRect.h());

        }

        renderGrid(g, mx, my);

        renderFooterInfo(g);

        super.renderWidgets(g, mx, my, pt);

        if (!wheelOpen && !selectingBlacklist && !ControlCenterChrome.renderWidgetTooltips(g, font, children(), mx, my, host != null)) {

            if (!searchText.isEmpty() && clearBtn.contains(mx, my)) {

                g.renderComponentTooltip(font, PlanTooltips.action("rsi.control_center.search.clear.title", "rsi.control_center.search.clear.body"), mx, my);

            } else renderHoveredTooltip(g, mx, my);

        }

        if (themeButton != null) themeButton.renderWheel(g, font, canvasWidth(), canvasHeight(), wheelMx, wheelMy);

    }

    private void renderFooterInfo(GuiGraphics g) {

        if (layout != null) {

            int cy = panel.bottom() - footerHeight / 2;

            int end = enableAllButton != null && enableAllButton.visible ? layout.enable().x() : layout.mode().x();

            g.drawString(font, PlanWorkspaceChrome.fitText(font, summary, Math.max(0, end - gridX - 8)),
                    gridX, cy - 4, Color.TEXT.value(), false);
            int hintX = gridX + font.width(summary) + 14;
            if (!priorityHint.isEmpty() && hintX + font.width(priorityHint) <= end - 8) {
                g.drawString(font, priorityHint, hintX, cy - 4, Color.MUTED.value(), false);
            }

            return;

        }

        int leftX = enableAllButton != null && enableAllButton.visible ? enableAllButton.getX() + enableAllButton.getWidth() + 8 : panel.x() + 12;

        int rightEdge = panel.right() - 96, y = PlanUiDraw.textCenterY(font, panel.bottom() - footerHeight, footerHeight);

        String count = Component.translatable("rsi.control_center.summary.count", filtered.size(), machines.size()).getString();

        int cw = font.width(count);

        if (rightEdge - leftX >= cw) {

            g.drawString(font, count, rightEdge - cw, y, Color.MUTED.value(), false);

            int hintMaxW = rightEdge - cw - leftX - 10;

            if (hintMaxW >= 60) {

                g.drawString(font, PlanWorkspaceChrome.fitText(font, Component.translatable(

                        view == View.GUI_ONLY ? "rsi.control_center.hint.gui_footer" : "rsi.control_center.hint.selection_short").getString(), hintMaxW),

                        leftX, y, Color.MUTED.value(), false);

            }

        }

    }

    private void renderGrid(GuiGraphics g, int mx, int my) {

        if (filtered.isEmpty()) {

            int cx = wellRect.x() + wellRect.w() / 2, cy = wellRect.y() + wellRect.h() / 2 - 11;

            if (layout != null) {

                UiRect action = emptyAction();

                boolean noFilter = machines.isEmpty();

                int mid = action.y() - 15;

                PlanControlIcon.MACHINE.paint(g, cx, mid - 18, 19, Color.MUTED.value());

                String title = Component.translatable(!noFilter ? "rsi.control_center.empty_filtered"

                        : view == View.GUI_ONLY ? "rsi.control_center.empty_gui" : "rsi.control_center.empty").getString();

                PlanSurface.strong(g, font, title, cx - font.width(title) / 2, mid - 4, Color.TEXT.value());

                if (noFilter && view != View.GUI_ONLY) {

                    String text = Component.translatable("rsi.control_center.empty_hint").getString();

                    g.drawString(font, text, cx - font.width(text) / 2, mid + 11, Color.MUTED.value(), false);

                } else if (!noFilter || entry == View.ALL_BOUND) {

                    String text = Component.translatable(noFilter ? "rsi.control_center.machines" : "rsi.control_center.reset_filters").getString();

                    PlanSurface.button(g, action.x(), action.y(), action.w(), action.h(),

                            (action.contains(mx, my) ? Color.HOVER : Color.SURFACE).value(), Color.BORDER.value());

                    g.drawString(font, text, cx - font.width(text) / 2, action.y() + 6, Color.ACCENT.value(), false);

                }

                return;

            }

            String t = PlanWorkspaceChrome.fitText(font, Component.translatable(machines.isEmpty() ? "rsi.control_center.empty" : "rsi.control_center.empty_filtered").getString(), wellRect.w() - 24);

            String h = PlanWorkspaceChrome.fitText(font, Component.translatable(machines.isEmpty() ? "rsi.control_center.empty_hint" : "rsi.control_center.empty_filtered_hint").getString(), wellRect.w() - 24);

            g.drawString(font, t, cx - font.width(t) / 2, cy, Color.TEXT.value(), false);

            g.drawString(font, h, cx - font.width(h) / 2, cy + 14, Color.MUTED.value(), false);

            return;

        }

        int start = visibleStart(), end = visibleEnd();

        boolean dragging = selectingBlacklist && selectionDragged();

        int selCount = 0, selBlocked = 0;

        if (dragging) {

            for (int i = start; i < end; i++) {

                if (tileIntersectsSelection(tileX(i), tileY(i))) {

                    selCount++;

                    if (MachinePreferenceClient.isBlocked(filtered.get(i))) selBlocked++;

                }

            }

        }

        int color = (selBlocked < selCount ? Color.ERROR : Color.READY).value();

        UiRect clip = layout == null ? wellRect.inset(1) : wellRect.inset(-2, 0);

        g.enableScissor(clip.x(), clip.y(), clip.right(), clip.bottom());

        try {

            for (int i = start; i < end; i++) {

                int x = tileX(i), y = tileY(i);

                boolean selected = dragging && tileIntersectsSelection(x, y);

                if (painter == null) renderTile(g, filtered.get(i), x, y, mx, my, selected);

                else painter.draw(g, filtered.get(i), x, y, mx, my, selectingBlacklist, selected ? color : 0);

            }

            if (dragging) {

                int count = selCount;

                boolean block = selBlocked < count;

                PlanGraphics.renderLayer(g, 300, () -> renderSelection(g, count, block));

            }

        } finally {

            g.disableScissor();

        }

        if (rowScroll.canScroll()) {

            if (layout != null) {

                int thumb = rowScroll.thumbHeight(gridHeight, 14);

                int y = rowScroll.thumbY(gridY, gridHeight, thumb);

                PlanSurface.button(g, layout.track().x() + 2, y, 3, thumb,

                        (scrollGrab >= 0 || layout.track().contains(mx, my) ? Color.ACCENT : Color.NODE_BORDER).value(), 0);

            } else {

                ControlCenterChrome.drawScrollbar(g, wellRect.right() - 5, wellRect.y() + 5, wellRect.h() - 10,

                        rowScroll.offset(), rowScroll.maxOffset());

            }

        }

    }

    private UiRect emptyAction() {

        return new UiRect(gridX + gridWidth / 2 - 45, gridY + gridHeight / 2 + 7, 90, 20);

    }

    private void renderTile(GuiGraphics g, BindingInfo info, int x, int y, int mx, int my, boolean selected) {

        boolean blocked = MachinePreferenceClient.isBlocked(info), fav = MachinePreferenceClient.isFavorite(info);

        boolean showBlocked = blocked && view == View.ALL_BOUND;

        boolean hov = !selectingBlacklist && new UiRect(x, y, tileWidth, TILE_HEIGHT).contains(mx, my);

        int stripe = showBlocked ? Color.ERROR.value() : (view == View.GUI_ONLY && fav) ? Color.WARNING.value() : Color.ACCENT.value();

        PlanUiDraw.card(g, x, y, tileWidth, TILE_HEIGHT, ControlCenterChrome.cardFill(selected, hov, showBlocked),

                ControlCenterChrome.cardBorder(selected, hov, showBlocked), stripe);

        ItemStack icon = MachineTabRenderer.resolveIcon(info);

        if (!icon.isEmpty()) FluidTokenRenderer.render(g, icon, x + 12, y + (view == View.ALL_BOUND ? 5 : 11));

        UiRect act = new UiRect(x + tileWidth - 19, y + 3, 16, 16);

        boolean actHov = hov && act.contains(mx, my);

        if (view == View.GUI_ONLY) {

            PlanUiDraw.bevelButton(g, act.x(), act.y(), 16, 16, actHov ? Color.SELECTED.value() : Color.BUTTON.value(),

                    fav || actHov ? Color.WARNING.value() : Color.BORDER.value(), false);

            String s = fav ? "★" : "☆";

            g.drawString(font, s, act.x() + (16 - font.width(s)) / 2, PlanUiDraw.textCenterY(font, act.y(), 16), (fav ? Color.WARNING : Color.MUTED).value(), false);

        } else {

            PlanUiDraw.bevelButton(g, act.x(), act.y(), 16, 16, actHov ? Color.ERROR_SURFACE.value() : Color.BUTTON.value(),

                    actHov ? Color.ERROR.value() : Color.BORDER.value(), false);

            g.drawString(font, "×", act.x() + (16 - font.width("×")) / 2, PlanUiDraw.textCenterY(font, act.y(), 16), (actHov ? Color.ERROR : Color.MUTED).value(), false);

        }

        int tx = x + 37, tagY = y + 20;

        g.drawString(font, PlanWorkspaceChrome.fitText(font, displayName(info), Math.max(16, act.x() - tx - 4)), tx, y + 7, Color.TEXT.value(), false);

        if (view == View.ALL_BOUND) {

            tx = x + 7;
            tagY = y + 24;
            int priority = MachinePreferenceClient.priority(info);
            int priorityX = ControlCenterChrome.drawTagRight(g, font, MachineCenterPainter.priorityLabel(priority),
                    x + tileWidth - 7, tagY, MachineCenterPainter.priorityColor(priority, blocked));
            int used = ControlCenterChrome.drawTag(g, font, Component.translatable(showBlocked ? "rsi.control_center.tag.blocked" : "rsi.control_center.tag.auto").getString(),

                    tx, tagY, (showBlocked ? Color.ERROR : Color.READY).value());

            if (MachineEntryPolicy.isSelectable(info)) {

                String gl = Component.translatable("rsi.control_center.tag.gui").getString();

                if (tx + used + 11 + font.width(gl) <= priorityX - 3) ControlCenterChrome.drawTag(g, font, gl, tx + used + 3, tagY, Color.ACCENT.value());

            }

        } else if (fav) ControlCenterChrome.drawTag(g, font, Component.translatable("rsi.control_center.flag.favorite").getString(), tx, tagY, Color.WARNING.value());

        else g.drawString(font, PlanWorkspaceChrome.fitText(font, dimensionLabel(info.dim()), tileWidth - 44), tx, tagY + 2, Color.MUTED.value(), false);

        g.fill(x + 7, y + 39, x + tileWidth - 7, y + 40, Color.BORDER.value());

        int rx = x + tileWidth - 21, ry = y + 46;

        int metaW = Math.max(20, (canRename(info) ? rx : x + tileWidth - 6) - x - 12);

        g.drawString(font, PlanWorkspaceChrome.fitText(font, dimensionLabel(info.dim()), metaW), x + 8, y + 44, Color.MUTED.value(), false);

        g.drawString(font, PlanWorkspaceChrome.fitText(font, info.pos().getX() + ", " + info.pos().getY() + ", " + info.pos().getZ(), metaW), x + 8, y + 55, Color.ACCENT.value(), false);

        if (canRename(info)) {

            boolean rh = hov && new UiRect(rx, ry, 16, 16).contains(mx, my);

            PlanUiDraw.bevelButton(g, rx, ry, 16, 16, rh ? Color.SELECTED.value() : Color.BUTTON.value(), rh ? Color.ACCENT.value() : Color.BORDER.value(), false);

            int fg = (rh ? Color.ACCENT : Color.TEXT).value();

            for (int step = 0; step < 6; step++) g.fill(rx + 4 + step, ry + 10 - step, rx + 6 + step, ry + 12 - step, fg);

            g.fill(rx + 3, ry + 12, rx + 5, ry + 13, Color.MUTED.value());

        }

    }

    private void renderHoveredTooltip(GuiGraphics g, int mx, int my) {

        TileBounds tb = hoveredTileBounds(mx, my);

        if (tb == null) return;

        BindingInfo info = tb.info();

        if (canRename(info) && renameRect(tb).contains(mx, my)) {

            g.renderComponentTooltip(font, PlanTooltips.action("rsi.control_center.rename", "rsi.control_center.tooltip.rename_body", "rsi.control_center.tooltip.rename_hint"), mx, my);

            return;

        }

        if (new UiRect(tb.x() + tileWidth - 19, tb.y() + 3, 16, 16).contains(mx, my)) {

            g.renderComponentTooltip(font, view == View.ALL_BOUND

                    ? PlanTooltips.of(PlanTooltips.title(ChatFormatting.RED, "rsi.control_center.unbind"), PlanTooltips.body("rsi.control_center.rule.unbind"), PlanTooltips.hint("rsi.control_center.tooltip.unbind_hint"))

                    : PlanTooltips.of(PlanTooltips.title(ChatFormatting.GOLD, MachinePreferenceClient.isFavorite(info) ? "rsi.control_center.favorite.remove" : "rsi.control_center.favorite.add"),

                            PlanTooltips.body("rsi.control_center.rule.favorite"), PlanTooltips.hint("rsi.control_center.tooltip.favorite_hint")), mx, my);

            return;

        }

        boolean blocked = MachinePreferenceClient.isBlocked(info);

        if (painter != null && painter.overToggle(info, tb.x(), tb.y(), mx, my)) {

            g.renderComponentTooltip(font, PlanTooltips.action(blocked ? "rsi.control_center.automation.allow"

                    : "rsi.control_center.automation.block", "rsi.control_center.toggle.hint"), mx, my);

            return;

        }

        List<Component> body = new ArrayList<>();

        if (!info.customName().isEmpty()) body.add(PlanTooltips.body("rsi.control_center.tooltip.original_name", MachineDisplayNameResolver.defaultDisplayName(info)));

        String dn = dimensionLabel(info.dim()), did = info.dim().toString();

        body.add(PlanTooltips.bodyText((dn.equals(did) ? dn : dn + " (" + did + ")") + " · " + info.pos().toShortString()));

        if (view == View.ALL_BOUND) {
            body.add(PlanTooltips.body(blocked ? ChatFormatting.RED : ChatFormatting.GREEN,
                    blocked ? "rsi.control_center.flag.blocked" : "rsi.control_center.tooltip.auto_enabled"));
            body.add(PlanTooltips.body("rsi.machine.priority", MachinePreferenceClient.priority(info),
                    MachineFavoritesSavedData.MAX_PRIORITY));
            body.add(PlanTooltips.body(blocked ? "rsi.machine.priority.disabled" : "rsi.machine.priority.rule"));
            body.add(PlanTooltips.hint("rsi.machine.priority.hint"));
        }
        String hintKey = view == View.GUI_ONLY ? "rsi.control_center.tooltip.card_gui_hint"

                : MachineEntryPolicy.isSelectable(info) ? (blocked ? "rsi.control_center.tooltip.card_open_allow_hint" : "rsi.control_center.tooltip.card_open_block_hint")

                : (blocked ? "rsi.control_center.tooltip.card_allow_hint" : "rsi.control_center.tooltip.card_block_hint");

        g.renderComponentTooltip(font, PlanTooltips.of(PlanTooltips.titleText(view == View.ALL_BOUND && blocked ? ChatFormatting.RED : ChatFormatting.AQUA,

                displayName(info)), body, PlanTooltips.hint(hintKey)), mx, my);

    }

    @Override

    public boolean centerMouseClicked(double mx, double my, int button) {

        if (themeButton != null && themeButton.mouseClicked(mx, my, button)) return true;

        if (button == 0 && !searchText.isEmpty() && new UiRect(searchRect.right() - 16, searchRect.y() + 2, 14, 16).contains(mx, my)) {

            if (searchBox != null) {

                searchBox.setValue("");

                setFocused(searchBox);

            }

            return true;

        }

        if (button == 0 && !searchRect.contains(mx, my) && searchBox != null && searchBox.isFocused()) {

            setFocused(null);

            searchBox.setFocused(false);

        }

        if (button == 0 && searchRect.contains(mx, my) && searchBox != null) {

            setFocused(searchBox); searchBox.setFocused(true);

            searchBox.mouseClicked(mx, my, button);

            return true;

        }

        if (layout != null && button == 0) {

            if (filtered.isEmpty() && emptyAction().contains(mx, my)) {

                if (!machines.isEmpty()) {

                    activeFilter = Filter.ALL;

                    rowScroll.reset();

                    if (!searchText.isEmpty()) searchBox.setValue("");

                    else refilter();

                    return true;

                }

                if (entry == View.ALL_BOUND && view == View.GUI_ONLY) {

                    switchView();

                    return true;

                }

            }

            if (rowScroll.canScroll() && layout.track().contains(mx, my)) {

                int thumb = rowScroll.thumbHeight(gridHeight, 14);

                int from = (int) my - rowScroll.thumbY(gridY, gridHeight, thumb);

                scrollGrab = from >= 0 && from < thumb ? from : thumb / 2;

                scrollThumb(my);

                return true;

            }

        }

        if (view == View.ALL_BOUND && button == 1 && new UiRect(gridX, gridY, gridWidth, gridHeight).contains(mx, my)) {

            if (searchBox != null && searchBox.isFocused()) { setFocused(null); searchBox.setFocused(false); }

            selectingBlacklist = true;

            TileBounds tb = hoveredTileBounds(mx, my);

            rightClickStartMachine = tb == null ? null : tb.info();

            selStartX = selCurX = clampX(mx); selStartY = selCurY = clampY(my);

            return true;

        }

        TileBounds tb = hoveredTileBounds(mx, my);

        if (tb != null) {

            if (searchBox != null) searchBox.setFocused(false);

            BindingInfo info = tb.info();

            if (button == 0 && canRename(info) && renameRect(tb).contains(mx, my)) {

                showPage(new MachineRenameScreen(info, this::renderBehindDialog, saved -> {

                    if (saved && layout != null) pendingRename = new PendingRename(info, snapshot);

                    showPage(this);

                }));

                return true;

            }

            if (new UiRect(tb.x() + tileWidth - 19, tb.y() + 3, 16, 16).contains(mx, my)) {

                if (button == 0) {

                    if (view == View.ALL_BOUND) {

                        if (MachineTabHandler.onUnbind(info)) { machines.remove(info); refilter(); }

                    }

                    else { MachinePreferenceClient.requestFavoriteToggle(info); refreshMachines(); }

                }

                return true;

            }

            if (button == 0 && painter != null && painter.overToggle(info, tb.x(), tb.y(), mx, my)) {

                MachinePreferenceClient.requestAutomationBlockToggle(info);

                refreshMachines();

                return true;

            }

            if (button == 0 && MachineEntryPolicy.isSelectable(info)) MachineTabHandler.onClick(info);

            return true;

        }

        return super.centerMouseClicked(mx, my, button);

    }

    private void scrollThumb(double my) {

        int range = gridHeight - rowScroll.thumbHeight(gridHeight, 14);

        if (range > 0) rowScroll.setOffset((int) Math.round((my - gridY - scrollGrab) * rowScroll.maxOffset() / range));

    }

    @Override

    public boolean centerMouseDragged(double mx, double my, int button, double dx, double dy) {

        if (themeButton != null && themeButton.isWheelOpen()) return themeButton.wheelMouseDragged(mx, my, button);

        if (scrollGrab >= 0 && button == 0) { scrollThumb(my); return true; }

        if (selectingBlacklist && button == 1) { selCurX = clampX(mx); selCurY = clampY(my); return true; }

        return super.centerMouseDragged(mx, my, button, dx, dy);

    }

    @Override

    public boolean centerMouseReleased(double mx, double my, int button) {

        if (themeButton != null && themeButton.isWheelOpen()) return themeButton.wheelMouseReleased(button);

        if (scrollGrab >= 0 && button == 0) { scrollGrab = -1; return true; }

        if (selectingBlacklist && button == 1) {

            selCurX = clampX(mx); selCurY = clampY(my);

            if (!selectionDragged()) {

                if (rightClickStartMachine != null) { MachinePreferenceClient.requestAutomationBlockToggle(rightClickStartMachine); refreshMachines(); }

            } else {

                List<BindingInfo> sel = machinesInSelection();

                if (!sel.isEmpty()) {

                    boolean allBlocked = sel.stream().allMatch(MachinePreferenceClient::isBlocked);

                    MachinePreferenceClient.requestAutomationBlocked(sel, !allBlocked);

                    refreshMachines();

                }

            }

            clearSelection(); return true;

        }

        return super.centerMouseReleased(mx, my, button);

    }

    @Override

    public boolean centerMouseScrolled(double mx, double my, double delta) {

        if (themeButton != null && themeButton.wheelScrolled(delta)) return true;
        if (view == View.ALL_BOUND && !selectingBlacklist && delta != 0
                && Minecraft.getInstance() != null && Screen.hasShiftDown()) {
            TileBounds tile = hoveredTileBounds(mx, my);
            if (tile != null) {
                MachinePreferenceClient.adjustPriority(tile.info(), delta > 0 ? 1 : -1);
                return true;
            }
        }

        if (selectingBlacklist) clearSelection();

        if (wellRect.contains(mx, my) || layout != null && layout.track().contains(mx, my)) {

            rowScroll.wheel(delta, layout == null ? 1 : layout.pitch());

            return true;

        }

        return super.centerMouseScrolled(mx, my, delta);

    }

    @Override

    protected boolean centerKeyPressed(int key, int scan, int mods) {

        if (themeButton != null && themeButton.wheelKeyPressed(key, scan, mods)) return true;

        ignoreSlash = false;

        if (searchBox != null && !searchBox.isFocused() && key == GLFW.GLFW_KEY_SLASH && mods == 0) {

            setFocused(searchBox); searchBox.setFocused(true); ignoreSlash = true;

            return true;

        }

        if (searchBox != null && searchBox.isFocused()) {

            if (key == GLFW.GLFW_KEY_ESCAPE) {

                if (!searchText.isEmpty()) searchBox.setValue("");

                else { setFocused(null); searchBox.setFocused(false); }

                return true;

            }

            if (searchBox.keyPressed(key, scan, mods)) return true;

        }

        return super.centerKeyPressed(key, scan, mods);

    }

    @Override public boolean charTyped(char ch, int mods) {

        if (themeButton != null && themeButton.wheelCharTyped(ch, mods)) return true;

        if (ignoreSlash) { ignoreSlash = false; if (ch == '/') return true; }

        return searchBox != null && searchBox.isFocused() ? searchBox.charTyped(ch, mods) : super.charTyped(ch, mods);

    }

    @Override public void onFilesDrop(List<Path> paths) { if (themeButton == null || !themeButton.wheelFilesDrop(paths)) super.onFilesDrop(paths); }

    private int columns() { return Math.max(1, (gridWidth + GRID_GAP) / (MIN_TILE_WIDTH + GRID_GAP)); }

    private int visibleRows() { return Math.max(1, (gridHeight + GRID_GAP) / (TILE_HEIGHT + GRID_GAP)); }

    private int visibleStart() {

        return layout == null ? columns() * rowScroll.offset() : layout.visibleStart(rowScroll.offset());

    }

    private int visibleEnd() {

        return layout == null ? Math.min(filtered.size(), visibleStart() + visibleRows() * columns())

                : layout.visibleEnd(rowScroll.offset(), filtered.size());

    }

    private int tileX(int i) {

        return layout == null ? gridX + i % columns() * (tileWidth + GRID_GAP) : layout.tileX(i);

    }

    private int tileY(int i) {

        return layout == null ? gridY + (i / columns() - rowScroll.offset()) * (TILE_HEIGHT + GRID_GAP)

                : layout.tileY(i, rowScroll.offset());

    }

    private UiRect renameRect(TileBounds tb) {

        return layout == null ? new UiRect(tb.x() + tileWidth - 21, tb.y() + 46, 16, 16) : layout.rename(tb.x(), tb.y());

    }

    @Nullable private TileBounds hoveredTileBounds(double mx, double my) {

        if (!wellRect.contains(mx, my)) return null;

        int h = layout == null ? TILE_HEIGHT : layout.tileHeight();

        for (int i = visibleStart(), end = visibleEnd(); i < end; i++) {

            int x = tileX(i), y = tileY(i);

            if (mx >= x && mx < x + tileWidth && my >= y && my < y + h) return new TileBounds(x, y, filtered.get(i));

        }

        return null;

    }

    private boolean selectionDragged() { return Math.abs(selCurX - selStartX) >= DRAG_THRESHOLD || Math.abs(selCurY - selStartY) >= DRAG_THRESHOLD; }

    private boolean tileIntersectsSelection(int x, int y) {

        return Math.min(selStartX, selCurX) < x + tileWidth && Math.max(selStartX, selCurX) > x

                && Math.min(selStartY, selCurY) < y + (layout == null ? TILE_HEIGHT : layout.tileHeight()) && Math.max(selStartY, selCurY) > y;

    }

    private List<BindingInfo> machinesInSelection() {

        List<BindingInfo> out = new ArrayList<>();

        for (int i = visibleStart(), end = visibleEnd(); i < end; i++) {

            if (tileIntersectsSelection(tileX(i), tileY(i))) out.add(filtered.get(i));

        }

        return out;

    }

    private void renderSelection(GuiGraphics g, int count, boolean willBlock) {

        int x = (int) Math.floor(Math.min(selStartX, selCurX)), y = (int) Math.floor(Math.min(selStartY, selCurY));

        int r = (int) Math.ceil(Math.max(selStartX, selCurX)), b = (int) Math.ceil(Math.max(selStartY, selCurY));

        int color = (willBlock ? Color.ERROR : Color.READY).value();

        g.fill(x, y, r, b, PlanUiDraw.withAlpha(color, 0x36));

        g.renderOutline(x, y, Math.max(1, r - x), Math.max(1, b - y), color);

        if (count > 0) {

            String key = layout != null

                    ? (willBlock ? "rsi.control_center.batch.disable" : "rsi.control_center.batch.enable")

                    : (willBlock ? "rsi.control_center.selection.block" : "rsi.control_center.selection.allow");

            String txt = Component.translatable(key, count).getString();

            int bw = font.width(txt) + 10, bx = Math.max(gridX, Math.min(r + 4, panel.right() - bw - 8)), by = Math.max(gridY + 2, y - 16);

            if (layout != null) PlanSurface.button(g, bx, by, bw, 14, Color.PANEL.value(), color);

            else PlanUiDraw.framed(g, bx, by, bw, 14, 0, Color.SELECTED.value(), color);

            g.drawString(font, txt, bx + 5, PlanUiDraw.textCenterY(font, by, 14), color, false);

        }

    }

    private void clearSelection() { scrollGrab = -1; selectingBlacklist = false; selStartX = selStartY = selCurX = selCurY = 0; rightClickStartMachine = null; }

    private double clampX(double x) { return Math.max(gridX, Math.min(gridX + gridWidth, x)); }

    private double clampY(double y) { return Math.max(gridY, Math.min(gridY + gridHeight, y)); }

    static String dimensionLabel(ResourceLocation dim) { return SharedText.dimensionName(dim).getString(); }

    private void renderBehindDialog(GuiGraphics g, int w, int h, float partialTick) {

        if (centerMoon() && canvasWidth() == w && canvasHeight() == h) {

            renderCenter(g, -10000, -10000, partialTick);

        }

    }

    private String displayName(BindingInfo info) { return MachineDisplayNameResolver.displayName(info).getString(); }

    @Override public void onClose() { clearSelection(); showPage(parent); }

    @Override public boolean isPauseScreen() { return false; }

    private record TileBounds(int x, int y, BindingInfo info) {}

}

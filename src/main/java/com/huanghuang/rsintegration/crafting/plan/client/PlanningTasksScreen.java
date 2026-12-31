package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.CloseToGame;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.NavTabButton;
import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.client.gui.ControlCenterScreen;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.client.gui.style.CraftingUiStyle;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.plan.PlanMaterialBill;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.client.ExecutionMonitorClient;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.crafting.ui.CraftWorkspaceNavigation;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressOverlay;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressTracker;
import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.function.LongConsumer;

/** Planning tasks control center screen (backed by UiRect & UiScroll). */
public final class PlanningTasksScreen extends ControlCenterScreen {
    public enum Filter {
        ALL("all"), READY("ready"), ATTENTION("attention"), CALCULATING("calculating");
        final String keySuffix;
        Filter(String keySuffix) { this.keySuffix = keySuffix; }
    }
    public enum Status { READY, MISSING, BLOCKED, DRAFT, CALCULATING }

    private static final int TOOLBAR_H = 30, FOOTER_H = ControlCenterChrome.FOOTER_HEIGHT;
    private static final int CARD_H = 44, CARD_GAP = 4, ROW_STRIDE = CARD_H + CARD_GAP;

    static { registerNavigation(); }

    public static void registerNavigation() {
        CraftWorkspaceNavigation.registerPlans(PlanningTasksScreen::new, PlanningTasksScreen.class::isInstance,
                (screen, msg) -> { if (screen instanceof PlanningTasksScreen t) t.showMonitorNotice(msg); });
    }

    public static void open() {
        Minecraft mc = Minecraft.getInstance();
        mc.setScreen(new PlanningTasksScreen(mc.screen));
    }

    public static int taskCount() { return PlanBackgroundClient.taskCount(); }
    public static boolean hasAttentionPlans() { return PlanBackgroundClient.hasAttentionPlans(); }

    private final Screen previous;
    private final StorageReference network;
    private final LongConsumer openPlan;
    private final PlanScreenHost host;
    private final UiScroll scroller = new UiScroll();
    private final FlatButton[] filterButtons = new FlatButton[Filter.values().length];

    // Embedded center pages can be replaced without a removed() callback. Keep only the
    // last inspected snapshot, and never retain a plan, world or screen after disconnect.
    static final class ShortageMemory {
        private WeakReference<PlanResponse> snapshot = new WeakReference<>(null);
        long id = Long.MIN_VALUE;
        int listOffset, detailOffset, tab;
        Filter filter = Filter.ALL;

        void save(PlanResponse plan, long request, Filter selected, int list, int section, int detail) {
            if (snapshot.get() != plan) snapshot = new WeakReference<>(plan);
            id = request;
            filter = selected;
            listOffset = list;
            tab = section;
            detailOffset = detail;
        }

        boolean matches(PlanResponse plan, long request) {
            return plan != null && request == id && snapshot.get() == plan;
        }
    }
    private static final ShortageMemory LAST_SHORTAGE = new ShortageMemory();

    private record CachedRow(PlanResponse plan, Row row) {}
    private final Map<Long, CachedRow> cachedRows = new HashMap<>();
    private PlanningTasksLayout layout;
    private PlanningTasksView view;
    private boolean suppressSlash;
    private int monitorCount;
    private boolean monitorFailed;
    private static final String LABEL = "rsi.planning.tasks.list.";
    private List<Row> rows = List.of();
    private List<Row> filteredRows = List.of();
    private Filter activeFilter = Filter.ALL;
    private String searchText = "";
    private boolean listScrollbarDragging;
    private int listScrollbarGrabY;
    private boolean detailAreaDragging;
    private boolean detailScrollbarDragging;
    private int detailScrollbarGrabY;
    private double detailPressY;
    private int detailStartOffset;
    private boolean detailPanMoved;

    private Component monitorNotice;
    private NavTabButton executionMonitorButton;
    private PlanFlatEditBox searchBox;
    private FlatButton visibilityButton, clearCompletedButton;
    private CraftingThemeButton themeButton;
    private ControlCenterChrome.NavLayout nav;
    private UiRect panel = UiRect.EMPTY, searchRect = UiRect.EMPTY, listRect = UiRect.EMPTY;

    public PlanningTasksScreen(Screen previous) { this(previous, null, null, null); }
    public PlanningTasksScreen(Screen previous, StorageReference network) { this(previous, network, null, null); }
    public PlanningTasksScreen(StorageReference network, LongConsumer openPlan, PlanScreenHost host) { this(null, network, openPlan, host); }

    private PlanningTasksScreen(Screen previous, StorageReference network, LongConsumer openPlan, PlanScreenHost host) {
        super(Component.translatable("rsi.planning.tasks"));
        this.previous = previous; this.network = network; this.openPlan = openPlan; this.host = host;
        var cur = PlanningProgressTracker.current();
        if (cur != null && network == null) PlanBackgroundClient.detach(cur.requestId());
    }

    private void refreshMonitorBadge() {
        if (host != null) return;
        monitorCount = 0;
        monitorFailed = false;
        for (CraftProgressSnapshot s : CraftProgressTracker.taskSnapshots()) {
            if (layout != null && network != null && !network.equals(CraftProgressTracker.network(s.craftId()))) continue;
            boolean failed = s.result() == CraftProgressSnapshot.Result.FAILED;
            // 月夜监控保留已完成的任务，直到任务过期。
            if (layout != null || !s.isTerminal() || failed) monitorCount++;
            monitorFailed |= failed;
        }
    }

    private static int boundMachineCount() { return BindingCache.getInstance().getAll().size(); }

    private static boolean hasBlockedMachine() {
        for (var info : BindingCache.getInstance().getAll()) if (MachinePreferenceClient.isBlocked(info)) return true;
        return false;
    }

    static Status classify(PlanResponse plan) {
        PlanOutcome outcome = plan.outcome();
        if (outcome != null && outcome.incomplete()) return Status.DRAFT;
        if (plan.success() && !plan.executionBlocked()) return Status.READY;
        return safeMissingCount(plan) > 0 ? Status.MISSING : Status.BLOCKED;
    }

    private static int safeMissingCount(PlanResponse plan) {
        if (plan.materials() == null && plan.missing() == null) return 0;
        try { return MissingMaterialBookmarkList.textEntries(plan).size(); }
        catch (RuntimeException e) { return plan.missing() == null ? 0 : plan.missing().size(); }
    }

    private static int safeIssueCount(PlanResponse plan, Status status) {
        return switch (status) {
            case READY, CALCULATING -> 0;
            case DRAFT -> { try { yield PlanMaterialBill.draftGaps(plan).size(); } catch (RuntimeException e) { yield 0; } }
            case MISSING -> safeMissingCount(plan);
            case BLOCKED -> Math.max(1, (plan.modWarnings() == null ? 0 : plan.modWarnings().size())
                    + (plan.diagnostics() == null ? 0 : plan.diagnostics().size()));
        };
    }

    private static String networkLabel(@Nullable StorageReference ref) {
        if (ref == null) return Component.translatable("rsi.planning.tasks.scope.personal").getString();
        String b = ref.backendId() == null ? "" : ref.backendId().value();
        if ("refinedstorage".equals(b)) return Component.translatable("rsi.planning.tasks.scope.rs").getString();
        if ("beyonddimensions".equals(b)) return Component.translatable("rsi.planning.tasks.scope.bd").getString();
        return Component.translatable("rsi.planning.tasks.scope.network").getString();
    }

    private List<Row> readRows() {
        var result = new LinkedHashMap<Long, Row>();
        if (network == null) {
            for (var t : PlanningProgressTracker.tasks()) {
                String recipe = t.recipeId() == null ? "" : t.recipeId().toString();
                var pending = PlanBackgroundClient.pendingDisplay(t.requestId());
                ItemStack icon = pending == null ? ItemStack.EMPTY : pending.output();
                String name = icon.isEmpty() ? recipe : icon.getHoverName().getString();
                result.put(t.requestId(), new Row(t.requestId(), name, recipe, Status.CALCULATING, false, !t.terminal(),
                        icon, 0, 0, 0, networkLabel(pending == null ? null : pending.network()),
                        Component.translatable(PlanningProgressOverlay.titleKey(t.state())).getString(),
                        Component.translatable(PlanningProgressOverlay.phaseKey(t.phase())).getString(), t.elapsedMillis()));
            }
        }
        var completed = PlanBackgroundClient.completedPlans();
        cachedRows.keySet().retainAll(completed.keySet());
        completed.forEach((id, plan) -> {
            if (plan == null || (network != null && !network.equals(plan.storageReference()))) return;
            // 完成快照可能包含大型合成树，仅在版本变化时重算异常。
            CachedRow old = cachedRows.get(id);
            if (old != null && old.plan() == plan) {
                result.put(id, old.row());
                return;
            }
            Status st = classify(plan);
            int issues = safeIssueCount(plan, st);
            String rid = plan.recipeId() == null ? "" : plan.recipeId();
            String name = plan.targetName();
            ItemStack displayTarget = plan.displayTargetResult();
            if (name == null || name.isBlank() || name.equals(rid)) {
                name = displayTarget.isEmpty() ? rid : displayTarget.getHoverName().getString();
            }
            result.put(id, new Row(id, name, rid, st, true, true,
                    displayTarget,
                    Math.max(1, plan.repeatCount()), plan.steps() == null ? 0 : plan.steps().size(), issues,
                    networkLabel(plan.storageReference()), statusTagText(st, issues, 0L), "", 0L));
            cachedRows.put(id, new CachedRow(plan, result.get(id)));
        });
        return result.values().stream().sorted(Comparator.comparingLong(Row::id).reversed()).toList();
    }

    static List<Row> filterRows(List<Row> source, Filter filter, String query) {
        List<Row> out = new ArrayList<>(source.size());
        for (Row r : source) {
            if (matchesFilter(r, filter) && ControlCenterChrome.matchesPinyinQuery(query,
                    r.name(), r.recipeId(), r.networkLabel(), r.statusLabel(), r.phaseLabel(),
                    r.status() == Status.CALCULATING ? Component.translatable("rsi.planning.tasks.filter.calculating").getString() : "")) out.add(r);
        }
        return out;
    }

    static boolean matchesFilter(Row row, Filter filter) {
        return switch (filter) {
            case ALL -> true;
            case READY -> row.status() == Status.READY;
            case ATTENTION -> row.status() == Status.MISSING || row.status() == Status.BLOCKED || row.status() == Status.DRAFT;
            case CALCULATING -> row.status() == Status.CALCULATING;
        };
    }

    private static String statusTagText(Status st, int issues, long elapsedMs) {
        return switch (st) {
            case READY -> Component.translatable("rsi.planning.tasks.status.ready").getString();
            case MISSING -> Component.translatable("rsi.planning.tasks.status.missing", Math.max(1, issues)).getString();
            case BLOCKED -> Component.translatable("rsi.planning.tasks.status.blocked").getString();
            case DRAFT -> Component.translatable(issues > 0 ? "rsi.planning.tasks.status.draft_gaps" : "rsi.planning.tasks.status.draft", issues).getString();
            case CALCULATING -> Component.translatable("rsi.planning.tasks.status.calculating", PlanningProgressOverlay.formatElapsed(elapsedMs)).getString();
        };
    }

    @Override
    protected void initCenter() {
        listScrollbarDragging = false;
        detailAreaDragging = false;
        detailScrollbarDragging = false;
        detailPanMoved = false;
        clearWidgets();
        cachedRows.clear();
        int pw = centerWidth(), ph = centerHeight();
        panel = UiRect.centered(canvasWidth(), canvasHeight(), pw, ph);
        boolean reopening = view == null;
        long previousSelection = reopening ? Long.MIN_VALUE : view.selectedId();
        int previousTab = reopening ? 0 : view.section();
        int previousOffset = reopening ? 0 : view.detailOffset();
        layout = centerMoon() ? PlanningTasksLayout.of(panel) : null;
        view = layout == null ? null : new PlanningTasksView(font, layout);
        if (view != null) view.restore(previousSelection, previousTab, previousOffset);
        nav = centerMoon() ? ControlCenterChrome.centerHeader(panel.x(), panel.y(), pw)
                : ControlCenterChrome.layoutHeaderNav(panel.x(), panel.y(), pw);
        int tabW = nav.tabW();

        themeButton = addRenderableWidget(new CraftingThemeButton(nav.themeX(), panel.y() + 9, UiBackgroundTarget.CONTROL_CENTER));
        themeButton.setWheelViewport(canvasWidth(), canvasHeight());
        addRenderableWidget(new FlatButton(nav.closeX(), panel.y() + 9, 18, 18, Component.literal("×"),
                b -> CloseToGame.close(minecraft)).tool(PlanControlIcon.CLOSE));

        addRenderableWidget(new NavTabButton(nav.tabX(0), nav.tabY(), tabW, 20, Component.translatable("rsi.planning.tasks.open"), true,
                () -> rows.size(), () -> countByFilter(Filter.ATTENTION) > 0, b -> {}));
        executionMonitorButton = addRenderableWidget(new NavTabButton(nav.tabX(1), nav.tabY(), tabW, 20,
                Component.translatable("rsi.planning.tasks.executions"), false,
                host == null ? () -> ExecutionMonitorClient.taskCount(previous, monitorCount) : host::rsi$monitorTaskCount,
                () -> monitorNotice != null || (host == null ? monitorFailed : host.rsi$monitorNeedsAttention()), b -> openExecutionMonitor()));
        updateExecutionMonitorTooltip();
        addRenderableWidget(new NavTabButton(nav.tabX(2), nav.tabY(), tabW, 20, Component.translatable("rsi.control_center.machines"), false,
                PlanningTasksScreen::boundMachineCount, PlanningTasksScreen::hasBlockedMachine, b -> openMachines()));

        int headerH = ControlCenterChrome.headerHeight(pw);
        int toolY = panel.y() + headerH + 5;
        var filters = ControlCenterChrome.layoutFilters(pw - 20, 4, pw >= 500 ? 64 : 52, 96);
        searchRect = layout == null ? new UiRect(panel.x() + 10, toolY, filters.searchWidth(), 20) : layout.search();
        int textInset = layout == null ? 6 : 16;
        searchBox = new PlanFlatEditBox(font, searchRect.x() + textInset, searchRect.y() + 6, Math.max(1, searchRect.w() - textInset - 16), 10,
                Component.translatable("rsi.planning.tasks.search"));
        searchBox.setMaxLength(96);
        searchBox.setHint(Component.translatable(layout != null && searchRect.w() >= 125 ? LABEL + "find" : "rsi.planning.tasks.search_hint"));
        searchBox.setValue(searchText);
        searchBox.setResponder(v -> { searchText = v == null ? "" : v; scroller.reset(); refilter(); });
        addRenderableWidget(searchBox);

        Filter[] allFilters = Filter.values();
        for (int i = 0; i < allFilters.length; i++) {
            Filter f = allFilters[i];
            String base = "rsi.planning.tasks.filter." + f.keySuffix;
            UiRect button = layout == null ? new UiRect(searchRect.x() + filters.chipX(i), toolY, filters.chipWidth(), 20) : layout.chip(i);
            filterButtons[i] = addRenderableWidget(new FlatButton(button.x(), button.y(), button.w(), button.h(),
                    Component.translatable(base), b -> {
                        if (activeFilter == f) return;
                        activeFilter = f;
                        LAST_SHORTAGE.snapshot.clear();
                        scroller.reset();
                        refilter();
                    }));
        }

        listRect = layout != null ? layout.list() : new UiRect(panel.x() + 10, panel.y() + headerH + TOOLBAR_H + 5, pw - 20,
                Math.max(48, ph - headerH - TOOLBAR_H - FOOTER_H - 10));

        int fy = panel.bottom() - FOOTER_H + 6;
        int visW = Math.min(108, Math.max(82, (pw - 40) / 4));
        int clearW = Math.min(112, Math.max(84, (pw - 40) / 4));
        int backW = Math.min(86, Math.max(66, (pw - 40) / 5));

        int visX = panel.x() + 10;
        if (layout != null) {
            visW = Math.max(71, font.width(Component.translatable("rsi.planning.tasks.hud_label")) + 31);
            clearW = Math.max(99, font.width(Component.translatable("rsi.planning.tasks.clear_completed", 88)) + 25);
            backW = 54;
            visX = panel.right() - 10 - backW - clearW - visW - 14;
        }
        if (layout != null) {
            addRenderableWidget(new FlatButton(visX - 22, fy, 20, 20, Component.translatable("rsi.hud.position"),
                    b -> CraftWorkspaceNavigation.openHudPreferences()).tool(PlanControlIcon.SLIDERS));
        }
        visibilityButton = addRenderableWidget(new FlatButton(visX, fy, visW, 20, Component.empty(),
                b -> { PlanningProgressOverlay.toggleVisible(); updateFooterButtons(); }));
        clearCompletedButton = addRenderableWidget(new FlatButton(visX + visW + 6, fy, clearW, 20, Component.empty(),
                b -> clearCompletedPlans()));
        addRenderableWidget(new FlatButton(panel.right() - 10 - backW, fy, backW, 20,
                Component.translatable(host == null ? "gui.back" : "rsi.monitor.back"), b -> onClose()));

        if (layout != null) clearCompletedButton.icon(PlanControlIcon.TRASH);
        refreshData();
        if (reopening && view != null) {
            CachedRow saved = cachedRows.get(LAST_SHORTAGE.id);
            if (saved != null && LAST_SHORTAGE.matches(saved.plan(), saved.row().id())) {
                activeFilter = LAST_SHORTAGE.filter;
                view.restore(saved.row().id(), LAST_SHORTAGE.tab, LAST_SHORTAGE.detailOffset);
                refilter();
                scroller.setOffset(LAST_SHORTAGE.listOffset);
                scroller.ensureVisible(selectedIndex() * layout.stride(), layout.rowHeight(), listRect.h());
            }
        }
    }

    private void refreshData() { refreshMonitorBadge(); rows = readRows(); refilter(); }

    private void refilter() {
        filteredRows = filterRows(rows, activeFilter, searchText);
        int contentH = layout != null ? layout.contentHeight(filteredRows.size())
                : filteredRows.isEmpty() ? 0 : filteredRows.size() * ROW_STRIDE - CARD_GAP + 12;
        if (view != null && selectedIndex() < 0) view.select(filteredRows.isEmpty() ? Long.MIN_VALUE : filteredRows.get(0).id());
        scroller.setExtent(contentH, listRect.h());
        for (int i = 0; i < filterButtons.length; i++) {
            if (filterButtons[i] == null) continue;
            Filter f = Filter.values()[i];
            int count = f == Filter.ALL ? rows.size() : countByFilter(f);
            String label = Component.translatable("rsi.planning.tasks.filter." + f.keySuffix).getString();
            filterButtons[i].setMessage(Component.literal(layout == null && count > 0 ? label + " " + count : label));
            if (layout != null) filterButtons[i].chip(count, switch (f) {
                case READY -> Color.READY.value();
                case ATTENTION -> Color.ERROR.value();
                default -> 0;
            });
            filterButtons[i].style(activeFilter == f ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        }
        updateFooterButtons();
    }

    private int countByFilter(Filter f) {
        int c = 0; for (Row r : rows) if (matchesFilter(r, f)) c++; return c;
    }

    private void updateFooterButtons() {
        if (visibilityButton != null) {
            boolean vis = PlanningProgressOverlay.isVisible();
            visibilityButton.active = RSIntegrationConfig.CLIENT_SPEC.isLoaded();
            visibilityButton.setMessage(Component.translatable(vis ? "rsi.planning.tasks.hud_on" : "rsi.planning.tasks.hud_off"));
            if (layout != null) {
                visibilityButton.setMessage(Component.translatable("rsi.planning.tasks.hud_label"));
                visibilityButton.toggle(vis);
            } else visibilityButton.dot(vis ? Color.READY.value() : Color.MUTED.value());
            visibilityButton.tip(PlanTooltips.of(
                    PlanTooltips.keyValueTitle(vis ? ChatFormatting.GREEN : ChatFormatting.AQUA, "rsi.planning.tasks.hud_label",
                            Component.translatable(vis ? "rsi.planning.tasks.state_on" : "rsi.planning.tasks.state_off")),
                    PlanTooltips.body("rsi.planning.tasks.visibility_hint"), PlanTooltips.hint("rsi.planning.tasks.hud_toggle_hint")));
        }
        if (clearCompletedButton != null) {
            int done = 0; for (Row r : rows) if (r.completed()) done++;
            clearCompletedButton.active = done > 0;
            clearCompletedButton.setMessage(Component.translatable("rsi.planning.tasks.clear_completed", done));
            clearCompletedButton.tip(PlanTooltips.of(
                    PlanTooltips.title(done > 0 ? ChatFormatting.GOLD : ChatFormatting.AQUA, "rsi.planning.tasks.clear_completed.title"),
                    PlanTooltips.body("rsi.planning.tasks.clear_completed.body"),
                    PlanTooltips.hint(done > 0 ? "rsi.planning.tasks.clear_completed.hint" : "rsi.planning.tasks.clear_completed.empty_hint")));
        }
    }

    private void updateExecutionMonitorTooltip() {
        if (executionMonitorButton == null) return;
        executionMonitorButton.tip(monitorNotice != null
                ? PlanTooltips.of(PlanTooltips.title(ChatFormatting.RED, "rsi.planning.tasks.executions"),
                        monitorNotice.copy().withStyle(ChatFormatting.GRAY))
                : List.of());
    }

    private void clearCompletedPlans() {
        List<Long> ids = new ArrayList<>();
        for (Row r : rows) if (r.completed()) ids.add(r.id());
        if (minecraft != null && !ids.isEmpty()) {
            confirmation.show(Component.translatable(LABEL + "clear"),
                    Component.translatable("rsi.planning.tasks.clear_completed.body"),
                    Component.translatable("rsi.planning.tasks.clear_completed", ids.size()), () -> {
                        ids.forEach(PlanBackgroundClient::dismiss);
                        refreshData();
                    });
            return;
        }
        for (long id : ids) PlanBackgroundClient.dismiss(id);
        refreshData();
    }

    @Override public Rect2i centerBounds() { return new Rect2i(panel.x(), panel.y(), panel.w(), panel.h()); }
    @Override public boolean isPauseScreen() { return false; }

    @Override
    public void tick() {
        if (searchBox != null) searchBox.tick();
        refreshMonitorBadge();
        List<Row> next = readRows();
        boolean changed = next.size() != rows.size();
        for (int i = 0; !changed && i < next.size(); i++) if (rows.get(i) != next.get(i) && (next.get(i).completed() || !rows.get(i).sameContent(next.get(i)))) changed = true;
        if (changed) { rows = next; refilter(); } else updateFooterButtons();
    }

    @Override
    public void onClose() {
        if (host != null) host.rsi$setPlanPage(null);
        else if (minecraft != null) minecraft.setScreen(previous);
    }

    @Override
    public void renderCenter(GuiGraphics g, int mx, int my, float pt) {
        int wheelMx = mx, wheelMy = my;
        boolean wheelOpen = themeButton != null && themeButton.isWheelOpen();
        if (wheelOpen) mx = my = -10000;
        if (searchBox != null) { searchBox.setTextColor(Color.TEXT.value()); searchBox.setTextColorUneditable(Color.MUTED.value()); }

        int headerH = ControlCenterChrome.headerHeight(panel.w());
        ControlCenterChrome.renderFrame(g, canvasWidth(), canvasHeight(), panel.x(), panel.y(), panel.w(), panel.h(), headerH, FOOTER_H, pt, UiBackgroundTarget.CONTROL_CENTER);
        ControlCenterChrome.drawHubIcon(g, panel.x() + 10, panel.y() + 9, 18, 0);
        ControlCenterChrome.drawCenterTitle(g, font, panel.x() + 34, panel.y(), nav.titleRight());
        ControlCenterChrome.drawHeaderNav(g, nav, panel.y(), false);

        if (layout != null) {
            renderPlanList(g, mx, my, pt, wheelOpen);
            themeButton.renderWheel(g, font, canvasWidth(), canvasHeight(), wheelMx, wheelMy);
            return;
        }
        g.fill(panel.x() + 1, panel.y() + headerH + TOOLBAR_H, panel.right() - 1, panel.y() + headerH + TOOLBAR_H + 1, Color.BORDER.value());
        PlanUiDraw.well(g, searchRect.x(), searchRect.y(), searchRect.w(), searchRect.h());
        if (searchBox != null && searchBox.isFocused()) g.renderOutline(searchRect.x(), searchRect.y(), searchRect.w(), searchRect.h(), Color.ACTIVE_BORDER.value());
        UiRect clearBtn = new UiRect(searchRect.right() - 16, searchRect.y() + 2, 14, 16);
        if (!searchText.isEmpty()) {
            g.drawString(font, "×", searchRect.right() - 11, PlanUiDraw.textCenterY(font, searchRect.y(), 20),
                    clearBtn.contains(mx, my) ? Color.ERROR.value() : Color.MUTED.value(), false);
        }

        PlanUiDraw.well(g, listRect.x(), listRect.y(), listRect.w(), listRect.h());
        Row hoveredRow = null; boolean hoveredCancel = false, hoveredOpen = false;
        if (filteredRows.isEmpty()) {
            int cy = listRect.y() + listRect.h() / 2 - 12;
            drawCentered(g, Component.translatable(rows.isEmpty() ? "rsi.planning.tasks.empty" : "rsi.planning.tasks.empty_filtered"), listRect.x() + listRect.w() / 2, cy, listRect.w() - 24, Color.TEXT.value());
            drawCentered(g, Component.translatable(rows.isEmpty() ? "rsi.planning.tasks.empty_hint" : "rsi.planning.tasks.empty_filtered_hint"), listRect.x() + listRect.w() / 2, cy + 14, listRect.w() - 24, Color.MUTED.value());
        } else {
            int cardX = listRect.x() + 6, cardW = Math.max(40, listRect.w() - 12 - (scroller.canScroll() ? 7 : 0));
            UiRect innerList = listRect.inset(1);
            g.enableScissor(innerList.x(), innerList.y(), innerList.right(), innerList.bottom());
            for (int i = 0; i < filteredRows.size(); i++) {
                int cy = listRect.y() + 6 + i * ROW_STRIDE - scroller.offset();
                if (cy + CARD_H < listRect.y() || cy > listRect.bottom()) continue;
                Row row = filteredRows.get(i);
                UiRect cardRect = new UiRect(cardX, cy, cardW, CARD_H);
                boolean cardHov = innerList.contains(mx, my) && cardRect.contains(mx, my);
                int cancelX = cardX + cardW - 24, openW = 46;
                int openX = row.cancellable() ? cancelX - openW - 4 : cardX + cardW - openW - 6;
                int btnY = cy + (CARD_H - 18) / 2;
                boolean overCancel = cardHov && row.cancellable() && new UiRect(cancelX, btnY, 18, 18).contains(mx, my);
                boolean overOpen = cardHov && !overCancel && new UiRect(openX, btnY, openW, 18).contains(mx, my);
                if (cardHov) { hoveredRow = row; hoveredCancel = overCancel; hoveredOpen = overOpen; }
                renderCard(g, row, cardX, cy, cardW, cardHov, openX, openW, cancelX, btnY, overOpen, overCancel);
            }
            g.disableScissor();
            if (scroller.canScroll()) ControlCenterChrome.drawScrollbar(g, listRect.right() - 5, listRect.y() + 5, listRect.h() - 10, scroller.offset(), scroller.maxOffset());
        }

        int sumL = clearCompletedButton.getX() + clearCompletedButton.getWidth() + 8;
        int sumR = panel.right() - 10 - Math.min(86, Math.max(66, (panel.w() - 40) / 5)) - 8;
        if (sumR - sumL >= 48) {
            String fitted = PlanWorkspaceChrome.fitText(font, Component.translatable("rsi.planning.tasks.filtered_count", filteredRows.size(), rows.size()).getString(), sumR - sumL);
            g.drawString(font, fitted, sumR - font.width(fitted), PlanUiDraw.textCenterY(font, panel.bottom() - FOOTER_H, FOOTER_H), Color.MUTED.value(), false);
        }

        super.renderWidgets(g, mx, my, pt);
        if (!wheelOpen && !ControlCenterChrome.renderWidgetTooltips(g, font, children(), mx, my, host != null)) {
            if (!searchText.isEmpty() && clearBtn.contains(mx, my)) {
                g.renderComponentTooltip(font, PlanTooltips.action("rsi.control_center.search.clear.title", "rsi.control_center.search.clear.body"), mx, my);
            } else if (hoveredRow != null) renderRowTooltip(g, hoveredRow, hoveredOpen, hoveredCancel, mx, my);
        }
        if (themeButton != null) themeButton.renderWheel(g, font, canvasWidth(), canvasHeight(), wheelMx, wheelMy);
    }

    private int selectedIndex() {
        for (int i = 0; i < filteredRows.size(); i++) if (filteredRows.get(i).id() == view.selectedId()) return i;
        return -1;
    }

    private UiRect clearFilterArea() {
        return new UiRect(listRect.x() + listRect.w() / 2 - 43, listRect.y() + listRect.h() / 2 + 12, 86, 18);
    }

    private void renderPlanList(GuiGraphics g, int mx, int my, float pt, boolean wheelOpen) {
        UiRect chips = layout.chips(), search = layout.search();
        if (CraftingUiTheme.current() != CraftingUiTheme.CLASSIC)
            PlanSurface.button(g, chips.x(), chips.y(), chips.w(), chips.h(), Color.BACKGROUND.value(), Color.BORDER.value());
        PlanSurface.button(g, search.x(), search.y(), search.w(), search.h(), Color.BACKGROUND.value(),
                searchBox.isFocused() ? Color.ACCENT.value() : Color.BORDER.value());
        PlanControlIcon.SEARCH.paint(g, search.x() + 8, search.y() + 10, 9, Color.MUTED.value());
        UiRect clear = search.right(16);
        if (!searchText.isEmpty()) PlanControlIcon.CLOSE.paint(g, clear.x() + 8, search.y() + 10, 9,
                clear.contains(mx, my) ? Color.ERROR.value() : Color.MUTED.value());
        else if (!searchBox.isFocused()) {
            PlanSurface.button(g, clear.x() + 1, search.y() + 4, 11, 12, Color.PANEL.value(), Color.BORDER.value());
            g.drawString(font, "/", clear.x() + 4, search.y() + 6, Color.MUTED.value(), false);
        }

        boolean bar = scroller.canScroll();
        int offset = scroller.offset();
        int hit = layout.rowAt(mx, my, offset, bar, filteredRows.size());
        Row hovered = hit < 0 ? null : filteredRows.get(hit);
        view.hover(hovered, mx, my);
        if (hovered != null && view.shouldSelect(hovered)) view.select(hovered.id());
        view.heading(g, layout.card(0, 0, bar));
        boolean open = false, cancel = false;
        if (filteredRows.isEmpty()) {
            int cy = listRect.y() + listRect.h() / 2 - 14, cx = listRect.x() + listRect.w() / 2;
            drawCentered(g, Component.translatable(rows.isEmpty() ? "rsi.planning.tasks.empty" : "rsi.planning.tasks.empty_filtered"),
                    cx, cy, listRect.w() - 10, Color.TEXT.value());
            drawCentered(g, Component.translatable(rows.isEmpty() ? "rsi.planning.tasks.empty_hint" : "rsi.planning.tasks.empty_filtered_hint"),
                    cx, cy + 13, listRect.w() - 10, Color.MUTED.value());
            if (!rows.isEmpty()) {
                UiRect b = clearFilterArea();
                PlanSurface.button(g, b.x(), b.y(), b.w(), b.h(), b.contains(mx, my) ? Color.HOVER.value() : Color.BUTTON.value(), Color.BORDER.value());
                drawCentered(g, Component.translatable(LABEL + "reset"), cx, b.y() + 5, b.w() - 6, Color.ACCENT.value());
            }
        } else {
            int end = scroller.lastVisibleRow(layout.stride(), listRect.h(), filteredRows.size());
            g.enableScissor(listRect.x(), listRect.y(), listRect.right(), listRect.bottom());
            for (int i = scroller.firstVisibleRow(layout.stride()); i < end; i++) {
                UiRect card = layout.card(i, offset, bar);
                Row row = filteredRows.get(i);
                if (i == hit) {
                    cancel = row.cancellable() && PlanningTasksLayout.cancel(card).contains(mx, my);
                    open = PlanningTasksLayout.open(card).contains(mx, my);
                }
                view.card(g, row, card, i == hit, i == hit && open, i == hit && cancel);
            }
            g.disableScissor();
            if (bar) ControlCenterChrome.drawScrollbar(g, listRect.right() - 3, listRect.y(), listRect.h(), offset, scroller.maxOffset());
        }

        int selected = selectedIndex();
        CachedRow cached = cachedRows.get(view.selectedId());
        view.sidebar(g, selected < 0 ? null : filteredRows.get(selected), cached != null ? cached.plan() : null, mx, my);
        rememberShortage(cached);
        int x = panel.x() + layout.pad(), y = panel.bottom() - FOOTER_H / 2 - 4;
        int space = visibilityButton.getX() - x - (layout == null ? 6 : 28);
        String count = Component.translatable(LABEL + "count", filteredRows.size(), rows.size()).getString();
        g.drawString(font, PlanWorkspaceChrome.fitText(font, count, space), x, y, Color.MUTED.value(), false);
        if (monitorNotice != null) {
            int start = font.width(count) + 8;
            if (space - start > 24) g.drawString(font, PlanWorkspaceChrome.fitText(font, monitorNotice.getString(), space - start),
                    x + start, y, Color.ERROR.value(), false);
        }
        super.renderWidgets(g, mx, my, pt);
        if (wheelOpen || ControlCenterChrome.renderWidgetTooltips(g, font, children(), mx, my, host != null)) return;
        if (!searchText.isEmpty() && clear.contains(mx, my)) {
            g.renderComponentTooltip(font, PlanTooltips.action("rsi.control_center.search.clear.title", "rsi.control_center.search.clear.body"), mx, my);
        } else if (hovered != null && view.tooltipReady()) renderRowTooltip(g, hovered, open, cancel, mx, my);
        else if (!view.tips().isEmpty()) g.renderComponentTooltip(font, view.tips(), mx, my);
    }

    private void renderCard(GuiGraphics g, Row row, int x, int y, int w, boolean hov,
                            int openX, int openW, int cancelX, int btnY, boolean overOpen, boolean overCancel) {
        int stripe = statusColor(row.status());
        boolean alert = row.status() == Status.BLOCKED;
        PlanUiDraw.card(g, x, y, w, CARD_H, ControlCenterChrome.cardFill(false, hov, alert), ControlCenterChrome.cardBorder(false, hov, alert), stripe);
        int slotX = x + 9, slotY = y + 9;
        if (!row.icon().isEmpty()) FluidTokenRenderer.render(g, row.icon(), slotX + 5, slotY + 5);
        else CraftingUiStyle.planIcon(g, slotX + 6, slotY + 5, stripe);
        if (row.repeatCount() > 1) {
            String qty = "×" + CompactQuantityFormat.format(row.repeatCount());
            int qw = font.width(qty) + 4;
            g.fill(slotX + 26 - qw, slotY + 17, slotX + 26, slotY + 26, PlanUiDraw.withAlpha(Color.PANEL.value(), 0xe0));
            g.drawString(font, qty, slotX + 28 - qw, slotY + 18, Color.TEXT.value(), false);
        }
        boolean canOpen = row.completed() || row.cancellable();
        if (canOpen) {
            String txt = PlanWorkspaceChrome.fitText(font, Component.translatable(row.completed() ? "rsi.planning.tasks.action.open" : "rsi.planning.tasks.action.track").getString(), openW - 6);
            PlanUiDraw.bevelButton(g, openX, btnY, openW, 18, overOpen ? Color.SELECTED.value() : Color.BUTTON.value(), overOpen ? Color.ACCENT.value() : Color.BORDER.value(), false);
            g.drawString(font, txt, openX + (openW - font.width(txt)) / 2, PlanUiDraw.textCenterY(font, btnY, 18), overOpen ? Color.ACCENT.value() : Color.TEXT.value(), false);
        }
        if (row.cancellable()) {
            PlanUiDraw.bevelButton(g, cancelX, btnY, 18, 18, overCancel ? Color.ERROR_SURFACE.value() : Color.BUTTON.value(), overCancel ? Color.ERROR.value() : Color.BORDER.value(), false);
            g.drawString(font, "×", cancelX + (18 - font.width("×")) / 2, PlanUiDraw.textCenterY(font, btnY, 18), overCancel ? Color.ERROR.value() : Color.MUTED.value(), false);
        }
        int textX = slotX + 34, textW = Math.max(24, (canOpen ? openX : row.cancellable() ? cancelX : x + w - 6) - 8 - textX);
        String tag = statusTagText(row.status(), row.issueCount(), row.elapsedMillis()), sep = " · ";
        int sepW = font.width(sep), tagW = font.width(tag);
        if (tagW + sepW + 24 <= textW) {
            String name = PlanWorkspaceChrome.fitText(font, row.name(), textW - sepW - tagW);
            int nw = font.width(name);
            g.drawString(font, name, textX, y + 8, Color.TEXT.value(), false);
            g.drawString(font, sep, textX + nw, y + 8, Color.MUTED.value(), false);
            g.drawString(font, tag, textX + nw + sepW, y + 8, stripe, false);
        } else {
            g.drawString(font, PlanWorkspaceChrome.fitText(font, row.name(), textW), textX, y + 8, Color.TEXT.value(), false);
        }
        if (row.status() == Status.CALCULATING) {
            String sub = row.phaseLabel().isEmpty() ? row.statusLabel() : row.statusLabel() + " · " + row.phaseLabel();
            g.drawString(font, PlanWorkspaceChrome.fitText(font, sub, textW), textX, y + 22, Color.MUTED.value(), false);
            ControlCenterChrome.drawIndeterminateBar(g, textX, y + 35, textW, 3, stripe);
        } else {
            g.drawString(font, PlanWorkspaceChrome.fitText(font, Component.translatable("rsi.planning.tasks.card_meta", row.stepCount(), row.repeatCount(), row.networkLabel()).getString(), textW),
                    textX, y + 24, Color.MUTED.value(), false);
        }
    }

    private void renderRowTooltip(GuiGraphics g, Row row, boolean overOpen, boolean overCancel, int mx, int my) {
        if (overCancel) {
            g.renderComponentTooltip(font, PlanTooltips.of(
                    PlanTooltips.title(ChatFormatting.RED, row.completed() ? "rsi.planning.tasks.cancel_plan" : "rsi.planning.tasks.cancel_calculation.title"),
                    PlanTooltips.body(row.completed() ? "rsi.planning.tasks.cancel_plan_hint" : "rsi.planning.tasks.cancel_calculation_hint"),
                    PlanTooltips.hint("rsi.planning.tasks.cancel_click_hint")), mx, my);
            return;
        }
        ChatFormatting tc = switch (row.status()) {
            case READY -> ChatFormatting.GREEN; case MISSING, DRAFT -> ChatFormatting.GOLD;
            case BLOCKED -> ChatFormatting.RED; case CALCULATING -> ChatFormatting.AQUA;
        };
        List<Component> body = new ArrayList<>(2);
        if (row.status() == Status.CALCULATING) body.add(PlanTooltips.body("rsi.planning.tasks.tooltip.calc_body", row.statusLabel(), row.phaseLabel()));
        else {
            body.add(PlanTooltips.body("rsi.planning.tasks.tooltip.meta", row.stepCount(), row.repeatCount(), row.networkLabel()));
            body.add(PlanTooltips.body("rsi.planning.tasks.tooltip." + row.status().name().toLowerCase()));
        }
        g.renderComponentTooltip(font, PlanTooltips.of(PlanTooltips.titleText(tc, row.name()), body,
                PlanTooltips.hint(row.completed() ? (overOpen ? "rsi.planning.tasks.tooltip.open_btn_hint" : "rsi.planning.tasks.tooltip.open_hint")
                        : "rsi.planning.tasks.tooltip.track_hint")), mx, my);
    }

    private static int statusColor(Status st) {
        return switch (st) {
            case READY -> Color.READY.value(); case MISSING, DRAFT -> Color.WARNING.value();
            case BLOCKED -> Color.ERROR.value(); case CALCULATING -> Color.ACCENT.value();
        };
    }

    private void drawCentered(GuiGraphics g, Component text, int cx, int y, int maxW, int color) {
        String fit = PlanWorkspaceChrome.fitText(font, text.getString(), maxW);
        g.drawString(font, fit, cx - font.width(fit) / 2, y, color, false);
    }

    @Override
    public boolean centerMouseClicked(double x, double y, int button) {
        if (themeButton != null && themeButton.mouseClicked(x, y, button)) return true;
        if (button == 0 && !searchText.isEmpty() && new UiRect(searchRect.right() - 16, searchRect.y() + 2, 14, 16).contains(x, y)) {
            if (searchBox != null) searchBox.setValue("");
            searchText = ""; scroller.reset(); refilter(); return true;
        }
        if (button == 0 && searchRect.contains(x, y) && searchBox != null) {
            setFocused(searchBox);
            searchBox.setFocused(true);
            searchBox.mouseClicked(x, y, button);
            return true;
        }
        if (button == 0 && scroller.canScroll()) {
            UiRect scrollTrack = layout == null ? listRect.inset(2, 5) : listRect;
            if (scrollTrack.contains(x, y) && x >= scrollTrack.right() - 7 && x < scrollTrack.right()) {
                int trackTop = scrollTrack.y(), trackHeight = scrollTrack.h();
                int thumbHeight = scroller.thumbHeight(trackHeight, 14);
                int thumbTop = scroller.thumbY(trackTop, trackHeight, thumbHeight);
                listScrollbarDragging = true;
                listScrollbarGrabY = y >= thumbTop && y < thumbTop + thumbHeight
                        ? (int) y - thumbTop : thumbHeight / 2;
                moveListScrollbar(y);
                return true;
            }
        }
        if (layout != null && button == 0) {
            if (searchBox != null && searchBox.isFocused()) setFocused(null);
            if (filteredRows.isEmpty() && !rows.isEmpty() && clearFilterArea().contains(x, y)) {
                activeFilter = Filter.ALL;
                LAST_SHORTAGE.snapshot.clear();
                searchBox.setValue("");
                scroller.reset();
                refilter();
                return true;
            }
            int hit = layout.rowAt(x, y, scroller.offset(), scroller.canScroll(), filteredRows.size());
            if (hit >= 0) {
                Row row = filteredRows.get(hit);
                UiRect card = layout.card(hit, scroller.offset(), scroller.canScroll());
                if (row.cancellable() && PlanningTasksLayout.cancelButton(card).contains(x, y)) return cancel(row);
                if (PlanningTasksLayout.openButton(card, row.cancellable()).contains(x, y)) return open(row, null);
                view.select(row.id());
                return open(row, null);
            }
            int i = selectedIndex();
            if (i >= 0) {
                if (view.chooseTab(x, y)) return true;
                if (view.overOpen(x, y)) return open(filteredRows.get(i), view.selectedEntry());
                if (view.detailsContain(x, y)) {
                    detailAreaDragging = true;
                    detailPressY = y;
                    detailStartOffset = view.detailOffsetValue();
                    detailPanMoved = false;
                    int railX = layout.side().right() - layout.pad() - 6;
                    detailScrollbarDragging = view.detailMaxOffset() > 0 && x >= railX;
                    detailScrollbarGrabY = detailScrollbarDragging
                            ? Math.max(0, Math.min(view.detailThumbHeight() - 1, (int) y - view.detailThumbY())) : 0;
                    return true;
                }
                if (layout.side().contains(x, y)) return true;
            }
            return super.centerMouseClicked(x, y, button);
        }
        if (button == 0 && listRect.inset(1).contains(x, y)) {
            if (searchBox != null) searchBox.setFocused(false);
            int cardX = listRect.x() + 6, cardW = Math.max(40, listRect.w() - 12 - (scroller.canScroll() ? 7 : 0));
            for (int i = 0; i < filteredRows.size(); i++) {
                int cy = listRect.y() + 6 + i * ROW_STRIDE - scroller.offset();
                if (cy + CARD_H < listRect.y() || cy > listRect.bottom()) continue;
                if (!new UiRect(cardX, cy, cardW, CARD_H).contains(x, y)) continue;
                Row row = filteredRows.get(i);
                UiRect legacyCard = new UiRect(cardX, cy, cardW, CARD_H);
                if (row.cancellable() && PlanningTasksLayout.cancelButton(legacyCard).contains(x, y)) {
                    return cancel(row);
                }
                if (PlanningTasksLayout.openButton(legacyCard, row.cancellable()).contains(x, y)) return open(row, null);
                return true;
            }
        }
        return super.centerMouseClicked(x, y, button);
    }

    private boolean cancel(Row row) {
        if (!row.completed() && minecraft != null) {
            confirmation.show(Component.translatable(LABEL + "abort"), Component.literal(row.name()),
                    Component.translatable("rsi.planning.tasks.cancel_calculation.title"), () -> {
                        var task = PlanningProgressTracker.get(row.id());
                        if (task != null && !task.terminal()) PlanningProgressOverlay.cancel(row.id());
                        refreshData();
                    });
            return true;
        }
        if (row.completed()) PlanBackgroundClient.dismiss(row.id());
        else PlanningProgressOverlay.cancel(row.id());
        refreshData();
        return true;
    }

    private void rememberShortage(@Nullable CachedRow cached) {
        if (cached != null && (cached.row().status() == Status.MISSING || activeFilter == Filter.ATTENTION)) {
            LAST_SHORTAGE.save(cached.plan(), view.selectedId(), activeFilter, scroller.offset(), view.section(), view.detailOffset());
        }
    }

    private boolean open(Row row, @Nullable PlanningTasksView.Entry entry) {
        if (view != null && row.id() == view.selectedId()) rememberShortage(cachedRows.get(row.id()));
        if (row.completed()) {
            if (openPlan != null) openPlan.accept(row.id());
            else PlanBackgroundClient.openRequest(row.id(), () -> { if (minecraft != null) minecraft.setScreen(this); });
            if (entry != null) {
                CraftingPlanScreen screen = CraftingPlanScreen.current();
                if (screen != null && screen.activeRequestId() == row.id()) screen.inspectFromControlCenter(entry.stack(), entry.recipe());
            }
            return true;
        }
        if (row.cancellable()) {
            PlanningProgressTracker.select(row.id());
            onClose();
            return true;
        }
        return false;
    }

    @Override
    public boolean centerMouseScrolled(double mx, double my, double delta) {
        if (themeButton != null && themeButton.wheelScrolled(delta)) return true;
        if (view != null && view.wheel(mx, my, delta)) return true;
        if (listRect.contains(mx, my) && scroller.wheel(delta, layout == null ? 24 : layout.stride())) return true;
        return super.centerMouseScrolled(mx, my, delta);
    }

    private void moveListScrollbar(double y) {
        UiRect track = layout == null ? listRect.inset(2, 5) : listRect;
        int trackTop = track.y();
        int trackHeight = track.h();
        int thumbHeight = scroller.thumbHeight(trackHeight, 14);
        int travel = Math.max(1, trackHeight - thumbHeight);
        int top = (int) Math.round(Math.max(0, Math.min(travel, y - trackTop - listScrollbarGrabY)));
        scroller.setOffset(top * scroller.maxOffset() / travel);
    }

    @Override public boolean centerMouseDragged(double x, double y, int b, double dx, double dy) {
        if (themeButton != null && themeButton.isWheelOpen()) return themeButton.wheelMouseDragged(x, y, b);
        if (listScrollbarDragging && b == 0) { moveListScrollbar(y); return true; }
        if (detailAreaDragging && b == 0) {
            if (view != null && Math.abs(y - detailPressY) >= 2) {
                detailPanMoved = true;
                if (detailScrollbarDragging) {
                    int travel = Math.max(1, view.detailsBottom() - view.detailsTop() - view.detailThumbHeight());
                    int top = (int) Math.max(0, Math.min(travel, y - view.detailsTop() - detailScrollbarGrabY));
                    view.detailScrollTo(top * view.detailMaxOffset() / travel);
                } else {
                    view.detailScrollTo(detailStartOffset - (int) (y - detailPressY));
                }
            }
            return true;
        }
        return super.centerMouseDragged(x, y, b, dx, dy);
    }
    @Override public boolean centerMouseReleased(double x, double y, int b) {
        if (themeButton != null && themeButton.isWheelOpen()) return themeButton.wheelMouseReleased(b);
        if (listScrollbarDragging && b == 0) {
            moveListScrollbar(y);
            listScrollbarDragging = false;
            return true;
        }
        if (detailAreaDragging && b == 0) {
            if (!detailPanMoved && !detailScrollbarDragging && view != null) view.selectEntry(x, y);
            detailAreaDragging = false;
            detailScrollbarDragging = false;
            return true;
        }
        return super.centerMouseReleased(x, y, b);
    }

    @Override
    protected boolean centerKeyPressed(int key, int scan, int mods) {
        if (themeButton != null && themeButton.wheelKeyPressed(key, scan, mods)) return true;
        if (searchBox != null && searchBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_ESCAPE) { if (!searchText.isEmpty()) searchBox.setValue(""); else setFocused(null); return true; }
            searchBox.keyPressed(key, scan, mods);
            return true;
        }
        if (layout != null && mods == 0 && !searchBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_SLASH) suppressSlash = true;
            if (!filteredRows.isEmpty()) {
                int current = selectedIndex();
                if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
                    int i = Math.max(0, Math.min(filteredRows.size() - 1, current + (key == GLFW.GLFW_KEY_UP ? -1 : 1)));
                    setFocused(null);
                    view.select(filteredRows.get(i).id());
                    scroller.ensureVisible(i * layout.stride(), layout.rowHeight(), listRect.h());
                    return true;
                }
                if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && current >= 0 && getFocused() == null) {
                    Row row = filteredRows.get(current);
                    if (!open(row, view.selectedEntry())) return false;
                    // 打开预览的同一次长按不能继续确认订单，独立窗口和监控内嵌页都适用。
                    CraftingPlanScreen preview = CraftingPlanScreen.current();
                    if (row.completed() && preview != null && preview.activeRequestId() == row.id()) {
                        preview.suppressConfirmationUntilRelease(key);
                    }
                    return true;
                }
            }
        }
        return super.centerKeyPressed(key, scan, mods);
    }

    @Override public boolean keyReleased(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_SLASH) suppressSlash = false;
        return super.keyReleased(key, scan, mods);
    }

    @Override public boolean charTyped(char ch, int mods) {
        if (confirmation.open()) return true;
        if (suppressSlash && ch == '/') { suppressSlash = false; return true; }
        if (themeButton != null && themeButton.wheelCharTyped(ch, mods)) return true;
        return (searchBox != null && searchBox.isFocused()) ? searchBox.charTyped(ch, mods) : super.charTyped(ch, mods);
    }
    @Override public void onFilesDrop(List<Path> paths) { if (themeButton == null || !themeButton.wheelFilesDrop(paths)) super.onFilesDrop(paths); }

    private void openExecutionMonitor() {
        if (host != null) { host.rsi$setPlanPage(null); return; }
        monitorNotice = null; updateExecutionMonitorTooltip();
        if (minecraft != null) CraftWorkspaceNavigation.openMonitorOrReturn(previous);
    }

    private void openMachines() {
        CraftWorkspaceNavigation.openMachines(this, host, page -> {
            if (host != null) host.rsi$setPlanPage(page);
            else if (minecraft != null) minecraft.setScreen(page);
        });
    }

    public void showMonitorNotice(Component message) { monitorNotice = message; updateExecutionMonitorTooltip(); }

    record Row(long id, String name, String recipeId, Status status, boolean completed, boolean cancellable,
               ItemStack icon, int repeatCount, int stepCount, int issueCount,
               String networkLabel, String statusLabel, String phaseLabel, long elapsedMillis) implements PlanningTasksView.Row {
        @Override public boolean draft() { return status == Status.DRAFT; }
        @Override public boolean blocked() { return status == Status.BLOCKED; }
        @Override public Color badgeColor() {
            return switch (status) {
                case READY -> Color.READY;
                case MISSING -> Color.ERROR;
                case BLOCKED, DRAFT -> Color.WARNING;
                case CALCULATING -> Color.ACCENT;
            };
        }
        @Override public PlanControlIcon badgeIcon() {
            return switch (status) {
                case READY -> PlanControlIcon.CIRCLE_CHECK;
                case MISSING -> PlanControlIcon.ALERT;
                case BLOCKED -> PlanControlIcon.LOCK;
                case DRAFT -> PlanControlIcon.EDIT;
                case CALCULATING -> PlanControlIcon.CLOCK;
            };
        }

        boolean sameContent(Row o) {
            return id == o.id && name.equals(o.name) && status == o.status && completed == o.completed
                    && cancellable == o.cancellable && repeatCount == o.repeatCount && stepCount == o.stepCount
                    && issueCount == o.issueCount && statusLabel.equals(o.statusLabel) && phaseLabel.equals(o.phaseLabel)
                    && (elapsedMillis / 500L) == (o.elapsedMillis / 500L) && ItemStack.isSameItemSameTags(icon, o.icon);
        }
    }
}

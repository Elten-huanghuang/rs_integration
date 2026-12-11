package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.NavTabButton;
import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.client.gui.style.CraftingPanelBounds;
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
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.crafting.ui.CraftWorkspaceNavigation;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.LongConsumer;

/** Planning tasks control center screen (backed by UiRect & UiScroll). */
public final class PlanningTasksScreen extends Screen implements CraftingPanelBounds {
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

    private List<Row> rows = List.of();
    private List<Row> filteredRows = List.of();
    private Filter activeFilter = Filter.ALL;
    private String searchText = "";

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

    private static int runningExecutionCount() {
        int c = 0;
        for (CraftProgressSnapshot s : CraftProgressTracker.taskSnapshots()) {
            if (!s.isTerminal() || s.result() == CraftProgressSnapshot.Result.FAILED) c++;
        }
        return c;
    }

    private static boolean hasFailedExecution() {
        for (CraftProgressSnapshot s : CraftProgressTracker.taskSnapshots()) {
            if (s.result() == CraftProgressSnapshot.Result.FAILED) return true;
        }
        return false;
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
                result.put(t.requestId(), new Row(t.requestId(), recipe, recipe, Status.CALCULATING, false, !t.terminal(),
                        ItemStack.EMPTY, 0, 0, 0, networkLabel(null),
                        Component.translatable(PlanningProgressOverlay.titleKey(t.state())).getString(),
                        Component.translatable(PlanningProgressOverlay.phaseKey(t.phase())).getString(), t.elapsedMillis()));
            }
        }
        PlanBackgroundClient.completedPlans().forEach((id, plan) -> {
            if (plan == null || (network != null && !network.equals(plan.storageReference()))) return;
            Status st = classify(plan);
            int issues = safeIssueCount(plan, st);
            String rid = plan.recipeId() == null ? "" : plan.recipeId();
            String name = (plan.targetName() == null || plan.targetName().isEmpty()) ? rid : plan.targetName();
            result.put(id, new Row(id, name, rid, st, true, true,
                    plan.targetResult() == null ? ItemStack.EMPTY : plan.targetResult(),
                    Math.max(1, plan.repeatCount()), plan.steps() == null ? 0 : plan.steps().size(), issues,
                    networkLabel(plan.storageReference()), statusTagText(st, issues, 0L), "", 0L));
        });
        return result.values().stream().sorted(Comparator.comparingLong(Row::id).reversed()).toList();
    }

    static List<Row> filterRows(List<Row> source, Filter filter, String query) {
        List<Row> out = new ArrayList<>(source.size());
        for (Row r : source) {
            if (matchesFilter(r, filter) && ControlCenterChrome.matchesPinyinQuery(query,
                    r.name(), r.recipeId(), r.networkLabel(), r.statusLabel(), r.phaseLabel())) out.add(r);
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
    protected void init() {
        clearWidgets();
        int pw = ControlCenterChrome.panelWidth(width), ph = ControlCenterChrome.panelHeight(height);
        panel = UiRect.centered(width, height, pw, ph);
        nav = ControlCenterChrome.layoutHeaderNav(panel.x(), panel.y(), pw);
        int tabW = nav.tabW();

        themeButton = addRenderableWidget(new CraftingThemeButton(nav.themeX(), panel.y() + 9, UiBackgroundTarget.CONTROL_CENTER));
        themeButton.setWheelViewport(width, height);
        addRenderableWidget(new FlatButton(nav.closeX(), panel.y() + 9, 18, 18, Component.literal("×"), b -> onClose())
                .tip(PlanTooltips.action(host == null ? "rsi.control_center.close.title" : "rsi.monitor.back",
                        "rsi.control_center.close.body", "rsi.control_center.close.hint")));

        addRenderableWidget(new NavTabButton(nav.tabX(0), nav.tabY(), tabW, 20, Component.translatable("rsi.planning.tasks.open"), true,
                () -> rows.size(), () -> countByFilter(Filter.ATTENTION) > 0, b -> {})
                .tip(PlanTooltips.action("rsi.planning.tasks.open", "rsi.control_center.nav.plans.body", "rsi.control_center.nav.current_hint")));
        executionMonitorButton = addRenderableWidget(new NavTabButton(nav.tabX(1), nav.tabY(), tabW, 20,
                Component.translatable("rsi.planning.tasks.executions"), false,
                host == null ? PlanningTasksScreen::runningExecutionCount : host::rsi$monitorTaskCount,
                host == null ? PlanningTasksScreen::hasFailedExecution : host::rsi$monitorNeedsAttention, b -> openExecutionMonitor()));
        updateExecutionMonitorTooltip();
        addRenderableWidget(new NavTabButton(nav.tabX(2), nav.tabY(), tabW, 20, Component.translatable("rsi.control_center.machines"), false,
                PlanningTasksScreen::boundMachineCount, PlanningTasksScreen::hasBlockedMachine, b -> openMachines())
                .tip(PlanTooltips.action("rsi.control_center.machines", "rsi.control_center.nav.machines.body", "rsi.control_center.nav.switch_hint")));

        int headerH = ControlCenterChrome.headerHeight(pw);
        int toolY = panel.y() + headerH + 5;
        var filters = ControlCenterChrome.layoutFilters(pw - 20, 4, pw >= 500 ? 64 : 52, 96);
        searchRect = new UiRect(panel.x() + 10, toolY, filters.searchWidth(), 20);

        searchBox = new PlanFlatEditBox(font, searchRect.x() + 6, searchRect.y() + 6, Math.max(1, searchRect.w() - 22), 10,
                Component.translatable("rsi.planning.tasks.search"));
        searchBox.setMaxLength(96);
        searchBox.setHint(Component.translatable("rsi.planning.tasks.search_hint"));
        searchBox.setValue(searchText);
        searchBox.setResponder(v -> { searchText = v == null ? "" : v; scroller.reset(); refilter(); });
        addRenderableWidget(searchBox);

        Filter[] allFilters = Filter.values();
        for (int i = 0; i < allFilters.length; i++) {
            Filter f = allFilters[i];
            String base = "rsi.planning.tasks.filter." + f.keySuffix;
            filterButtons[i] = addRenderableWidget(new FlatButton(searchRect.x() + filters.chipX(i), toolY, filters.chipWidth(), 20,
                    Component.translatable(base), b -> { if (activeFilter != f) { activeFilter = f; scroller.reset(); refilter(); } })
                    .tip(PlanTooltips.action(base, base + ".body")));
        }

        listRect = new UiRect(panel.x() + 10, panel.y() + headerH + TOOLBAR_H + 5, pw - 20,
                Math.max(48, ph - headerH - TOOLBAR_H - FOOTER_H - 10));

        int fy = panel.bottom() - FOOTER_H + 6;
        int visW = Math.min(108, Math.max(82, (pw - 40) / 4));
        int clearW = Math.min(112, Math.max(84, (pw - 40) / 4));
        int backW = Math.min(86, Math.max(66, (pw - 40) / 5));

        visibilityButton = addRenderableWidget(new FlatButton(panel.x() + 10, fy, visW, 20, Component.empty(),
                b -> { PlanningProgressOverlay.toggleVisible(); updateFooterButtons(); }));
        clearCompletedButton = addRenderableWidget(new FlatButton(panel.x() + 10 + visW + 6, fy, clearW, 20, Component.empty(),
                b -> clearCompletedPlans()));
        addRenderableWidget(new FlatButton(panel.right() - 10 - backW, fy, backW, 20,
                Component.translatable(host == null ? "gui.back" : "rsi.monitor.back"), b -> onClose())
                .tip(PlanTooltips.action(host == null ? "gui.back" : "rsi.monitor.back", "rsi.control_center.back.body", "rsi.control_center.close.hint")));

        refreshData();
    }

    private void refreshData() { rows = readRows(); refilter(); }

    private void refilter() {
        filteredRows = filterRows(rows, activeFilter, searchText);
        int contentH = filteredRows.isEmpty() ? 0 : filteredRows.size() * ROW_STRIDE - CARD_GAP + 12;
        scroller.setExtent(contentH, listRect.h());
        for (int i = 0; i < filterButtons.length; i++) {
            if (filterButtons[i] == null) continue;
            Filter f = Filter.values()[i];
            int count = f == Filter.ALL ? rows.size() : countByFilter(f);
            String label = Component.translatable("rsi.planning.tasks.filter." + f.keySuffix).getString();
            filterButtons[i].setMessage(Component.literal(count > 0 ? label + " " + count : label));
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
            visibilityButton.dot(vis ? Color.READY.value() : Color.MUTED.value());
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
                        monitorNotice.copy().withStyle(ChatFormatting.GRAY), PlanTooltips.hint("rsi.control_center.nav.switch_hint"))
                : PlanTooltips.action("rsi.planning.tasks.executions", "rsi.control_center.nav.monitor.body", "rsi.control_center.nav.switch_hint"));
    }

    private void clearCompletedPlans() {
        List<Long> ids = new ArrayList<>();
        for (Row r : rows) if (r.completed()) ids.add(r.id());
        for (long id : ids) PlanBackgroundClient.dismiss(id);
        refreshData();
    }

    @Override public Rect2i panelBounds() { return new Rect2i(panel.x(), panel.y(), panel.w(), panel.h()); }
    @Override public boolean isPauseScreen() { return false; }

    @Override
    public void tick() {
        if (searchBox != null) searchBox.tick();
        List<Row> next = readRows();
        boolean changed = next.size() != rows.size();
        for (int i = 0; !changed && i < next.size(); i++) if (!rows.get(i).sameContent(next.get(i))) changed = true;
        if (changed) { rows = next; refilter(); } else updateFooterButtons();
    }

    @Override
    public void onClose() {
        if (host != null) host.rsi$setPlanPage(null);
        else if (minecraft != null) minecraft.setScreen(previous);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        int wheelMx = mx, wheelMy = my;
        boolean wheelOpen = themeButton != null && themeButton.isWheelOpen();
        if (wheelOpen) mx = my = -10000;
        if (searchBox != null) { searchBox.setTextColor(Color.TEXT.value()); searchBox.setTextColorUneditable(Color.MUTED.value()); }

        int headerH = ControlCenterChrome.headerHeight(panel.w());
        ControlCenterChrome.renderFrame(g, width, height, panel.x(), panel.y(), panel.w(), panel.h(), headerH, FOOTER_H, pt, UiBackgroundTarget.CONTROL_CENTER);
        ControlCenterChrome.drawHubIcon(g, panel.x() + 10, panel.y() + 9, 18, 0);
        ControlCenterChrome.drawHeaderTitle(g, font, panel.x() + 34, panel.y(), nav.titleRight(), title,
                monitorNotice != null ? monitorNotice : buildSubtitle(), monitorNotice != null ? Color.ERROR.value() : Color.MUTED.value());
        ControlCenterChrome.drawHeaderNav(g, nav, panel.y(), false);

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

        super.render(g, mx, my, pt);
        if (!wheelOpen && !ControlCenterChrome.renderWidgetTooltips(g, font, children(), mx, my, host != null)) {
            if (!searchText.isEmpty() && clearBtn.contains(mx, my)) {
                g.renderComponentTooltip(font, PlanTooltips.action("rsi.control_center.search.clear.title", "rsi.control_center.search.clear.body"), mx, my);
            } else if (hoveredRow != null) renderRowTooltip(g, hoveredRow, hoveredOpen, hoveredCancel, mx, my);
        }
        if (themeButton != null) themeButton.renderWheel(g, font, width, height, wheelMx, wheelMy);
    }

    private Component buildSubtitle() {
        if (rows.isEmpty()) return Component.translatable(network == null ? "rsi.planning.tasks.personal_hint" : "rsi.planning.tasks.network_hint");
        int ready = countByFilter(Filter.READY), att = countByFilter(Filter.ATTENTION), calc = countByFilter(Filter.CALCULATING);
        return calc > 0 ? Component.translatable("rsi.planning.tasks.summary.with_calc", ready, att, calc)
                : Component.translatable("rsi.planning.tasks.summary.ready_attention", ready, att);
    }

    private void renderCard(GuiGraphics g, Row row, int x, int y, int w, boolean hov,
                            int openX, int openW, int cancelX, int btnY, boolean overOpen, boolean overCancel) {
        int stripe = statusColor(row.status());
        boolean alert = row.status() == Status.BLOCKED;
        PlanUiDraw.card(g, x, y, w, CARD_H, ControlCenterChrome.cardFill(false, hov, alert), ControlCenterChrome.cardBorder(false, hov, alert), stripe);
        int slotX = x + 9, slotY = y + 9;
        PlanUiDraw.slot(g, slotX, slotY, 26, 26);
        if (!row.icon().isEmpty()) FluidTokenRenderer.render(g, row.icon(), slotX + 5, slotY + 5);
        else CraftingUiStyle.planIcon(g, slotX + 6, slotY + 5, stripe);
        if (row.repeatCount() > 1) {
            String qty = "×" + CompactQuantityFormat.format(row.repeatCount());
            int qw = font.width(qty) + 4;
            g.fill(slotX + 26 - qw, slotY + 17, slotX + 26, slotY + 26, 0xCC11141B);
            g.drawString(font, qty, slotX + 28 - qw, slotY + 18, 0xFFF3F4F6, false);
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
    public boolean mouseClicked(double x, double y, int button) {
        if (themeButton != null && themeButton.mouseClicked(x, y, button)) return true;
        if (button == 0 && !searchText.isEmpty() && new UiRect(searchRect.right() - 16, searchRect.y() + 2, 14, 16).contains(x, y)) {
            if (searchBox != null) searchBox.setValue("");
            searchText = ""; scroller.reset(); refilter(); return true;
        }
        if (button == 0 && searchRect.contains(x, y) && searchBox != null) {
            setFocused(searchBox); searchBox.setFocused(true); return searchBox.mouseClicked(x, y, button);
        }
        if (button == 0 && listRect.inset(1).contains(x, y)) {
            if (searchBox != null) searchBox.setFocused(false);
            int cardX = listRect.x() + 6, cardW = Math.max(40, listRect.w() - 12 - (scroller.canScroll() ? 7 : 0));
            for (int i = 0; i < filteredRows.size(); i++) {
                int cy = listRect.y() + 6 + i * ROW_STRIDE - scroller.offset();
                if (cy + CARD_H < listRect.y() || cy > listRect.bottom()) continue;
                if (!new UiRect(cardX, cy, cardW, CARD_H).contains(x, y)) continue;
                Row row = filteredRows.get(i);
                if (row.cancellable() && new UiRect(cardX + cardW - 24, cy + (CARD_H - 18) / 2, 18, 18).contains(x, y)) {
                    if (row.completed()) PlanBackgroundClient.dismiss(row.id()); else PlanningProgressOverlay.cancel(row.id());
                    refreshData(); return true;
                }
                if (row.completed()) {
                    if (openPlan != null) openPlan.accept(row.id());
                    else PlanBackgroundClient.openRequest(row.id(), () -> { if (minecraft != null) minecraft.setScreen(this); });
                    return true;
                }
                if (row.cancellable()) { PlanningProgressTracker.select(row.id()); onClose(); return true; }
            }
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        if (themeButton != null && themeButton.wheelScrolled(delta)) return true;
        if (listRect.contains(mx, my) && scroller.wheel(delta, 24)) return true;
        return super.mouseScrolled(mx, my, delta);
    }

    @Override public boolean mouseDragged(double x, double y, int b, double dx, double dy) {
        return themeButton != null && themeButton.isWheelOpen() ? themeButton.wheelMouseDragged(x, y, b) : super.mouseDragged(x, y, b, dx, dy);
    }
    @Override public boolean mouseReleased(double x, double y, int b) {
        return themeButton != null && themeButton.isWheelOpen() ? themeButton.wheelMouseReleased(b) : super.mouseReleased(x, y, b);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (themeButton != null && themeButton.wheelKeyPressed(key, scan, mods)) return true;
        if (searchBox != null && searchBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_ESCAPE) { if (!searchText.isEmpty()) searchBox.setValue(""); else searchBox.setFocused(false); return true; }
            if (searchBox.keyPressed(key, scan, mods)) return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override public boolean charTyped(char ch, int mods) {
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
               String networkLabel, String statusLabel, String phaseLabel, long elapsedMillis) {
        boolean sameContent(Row o) {
            return id == o.id && name.equals(o.name) && status == o.status && completed == o.completed
                    && cancellable == o.cancellable && repeatCount == o.repeatCount && stepCount == o.stepCount
                    && issueCount == o.issueCount && statusLabel.equals(o.statusLabel) && phaseLabel.equals(o.phaseLabel)
                    && (elapsedMillis / 500L) == (o.elapsedMillis / 500L) && ItemStack.isSameItemSameTags(icon, o.icon);
        }
    }
}

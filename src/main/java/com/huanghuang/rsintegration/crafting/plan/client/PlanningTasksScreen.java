package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.NavTabButton;
import com.huanghuang.rsintegration.client.gui.CraftingPanelBounds;
import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.client.gui.CraftingUiStyle;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.client.MachineManagementScreen;
import com.huanghuang.rsintegration.crafting.plan.MissingMaterialBookmarkList;
import com.huanghuang.rsintegration.crafting.plan.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.plan.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.plan.PlanMaterialBill;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanScreenHost;
import com.huanghuang.rsintegration.crafting.plan.PlanTooltips;
import com.huanghuang.rsintegration.crafting.plan.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.plan.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.progress.ExecutionMonitorClient;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressScreen;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTarget;
import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.LongConsumer;

/** 只管理计算和预览；打开列表、切换目标、搜索与筛选均不修改机器订单。 */
public final class PlanningTasksScreen extends Screen implements CraftingPanelBounds {
    public enum Filter {
        ALL,
        READY,
        ATTENTION,
        CALCULATING
    }

    public enum Status {
        READY,
        MISSING,
        BLOCKED,
        DRAFT,
        CALCULATING
    }

    private static final int TOOLBAR_H = 30;
    private static final int FOOTER_H = ControlCenterChrome.FOOTER_HEIGHT;
    private static final int CARD_H = 44;
    private static final int CARD_GAP = 4;
    private static final int ROW_STRIDE = CARD_H + CARD_GAP;

    private final Screen previous;
    private final StorageReference network;
    private final LongConsumer openPlan;
    private final PlanScreenHost host;

    private List<Row> rows = List.of();
    private List<Row> filteredRows = List.of();
    private Filter activeFilter = Filter.ALL;
    private String searchText = "";
    private int scroll;
    private int maxScroll;

    private Component monitorNotice;
    private NavTabButton executionMonitorButton;
    private PlanFlatEditBox searchBox;
    private FlatButton filterAllBtn;
    private FlatButton filterReadyBtn;
    private FlatButton filterAttentionBtn;
    private FlatButton filterCalcBtn;
    private FlatButton visibilityButton;
    private FlatButton clearCompletedButton;
    private CraftingThemeButton themeButton;

    private int panelX, panelY, panelWidth, panelHeight;
    private ControlCenterChrome.NavLayout nav;
    private int searchX, searchY, searchW;
    private int listX, listY, listW, listH;

    public PlanningTasksScreen(Screen previous) {
        this(previous, null, null, null);
    }

    public PlanningTasksScreen(Screen previous, StorageReference network) {
        this(previous, network, null, null);
    }

    /** 原生监控器内的计划组件，切页不调用 Minecraft.setScreen。 */
    public PlanningTasksScreen(StorageReference network, LongConsumer openPlan, PlanScreenHost host) {
        this(null, network, openPlan, host);
    }

    private PlanningTasksScreen(Screen previous, StorageReference network,
                                LongConsumer openPlan, PlanScreenHost host) {
        super(Component.translatable("rsi.planning.tasks"));
        this.previous = previous;
        this.network = network;
        this.openPlan = openPlan;
        this.host = host;
        var current = PlanningProgressTracker.current();
        if (current != null && network == null) PlanBackgroundClient.detach(current.requestId());
    }

    public static void open() {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.setScreen(new PlanningTasksScreen(minecraft.screen));
    }

    public static int taskCount() {
        var ids = new LinkedHashSet<>(PlanBackgroundClient.completedPlans().keySet());
        for (var task : PlanningProgressTracker.tasks()) ids.add(task.requestId());
        return ids.size();
    }

    public static boolean hasAttentionPlans() {
        for (var plan : PlanBackgroundClient.completedPlans().values()) {
            if (plan == null) continue;
            Status status = classify(plan);
            if (status == Status.MISSING || status == Status.BLOCKED || status == Status.DRAFT) return true;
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

    private static int boundMachineCount() {
        return BindingCache.getInstance().getAll().size();
    }

    private static boolean hasBlockedMachine() {
        for (var info : BindingCache.getInstance().getAll()) {
            if (MachinePreferenceClient.isBlocked(info)) return true;
        }
        return false;
    }

    static Status classify(PlanResponse plan) {
        PlanOutcome outcome = plan.outcome();
        if (outcome != null && outcome.incomplete()) return Status.DRAFT;
        if (plan.success() && !plan.executionBlocked()) return Status.READY;
        int missing = safeMissingCount(plan);
        return missing > 0 ? Status.MISSING : Status.BLOCKED;
    }

    private static int safeMissingCount(PlanResponse plan) {
        if (plan.materials() == null && plan.missing() == null) return 0;
        try {
            return MissingMaterialBookmarkList.textEntries(plan).size();
        } catch (RuntimeException ignored) {
            return plan.missing() == null ? 0 : plan.missing().size();
        }
    }

    private static int safeIssueCount(PlanResponse plan, Status status) {
        return switch (status) {
            case READY, CALCULATING -> 0;
            case DRAFT -> {
                try {
                    yield PlanMaterialBill.draftGaps(plan).size();
                } catch (RuntimeException ignored) {
                    yield 0;
                }
            }
            case MISSING -> safeMissingCount(plan);
            case BLOCKED -> {
                int w = plan.modWarnings() == null ? 0 : plan.modWarnings().size();
                int d = plan.diagnostics() == null ? 0 : plan.diagnostics().size();
                yield Math.max(1, w + d);
            }
        };
    }

    private static String networkLabel(@Nullable StorageReference ref) {
        if (ref == null) return Component.translatable("rsi.planning.tasks.scope.personal").getString();
        String backend = ref.backendId() == null ? "" : ref.backendId().value();
        if ("refinedstorage".equals(backend)) return Component.translatable("rsi.planning.tasks.scope.rs").getString();
        if ("beyonddimensions".equals(backend)) return Component.translatable("rsi.planning.tasks.scope.bd").getString();
        return Component.translatable("rsi.planning.tasks.scope.network").getString();
    }

    private List<Row> readRows() {
        var result = new LinkedHashMap<Long, Row>();
        for (var task : PlanningProgressTracker.tasks()) {
            if (network != null) continue;
            String recipe = task.recipeId() == null ? "" : task.recipeId().toString();
            String phaseText = Component.translatable(PlanningProgressOverlay.phaseKey(task.phase())).getString();
            String stateText = Component.translatable(PlanningProgressOverlay.titleKey(task.state())).getString();
            result.put(task.requestId(), new Row(
                    task.requestId(),
                    recipe,
                    recipe,
                    Status.CALCULATING,
                    false,
                    !task.terminal(),
                    ItemStack.EMPTY,
                    0,
                    0,
                    0,
                    networkLabel(null),
                    stateText,
                    phaseText,
                    task.elapsedMillis()));
        }
        PlanBackgroundClient.completedPlans().forEach((id, plan) -> {
            if (plan == null) return;
            if (network != null && !network.equals(plan.storageReference())) return;
            Status status = classify(plan);
            int issues = safeIssueCount(plan, status);
            String name = plan.targetName() == null || plan.targetName().isEmpty()
                    ? (plan.recipeId() == null ? "" : plan.recipeId())
                    : plan.targetName();
            ItemStack icon = plan.targetResult() == null ? ItemStack.EMPTY : plan.targetResult();
            int steps = plan.steps() == null ? 0 : plan.steps().size();
            result.put(id, new Row(
                    id,
                    name,
                    plan.recipeId() == null ? "" : plan.recipeId(),
                    status,
                    true,
                    true,
                    icon,
                    Math.max(1, plan.repeatCount()),
                    steps,
                    issues,
                    networkLabel(plan.storageReference()),
                    statusTagText(status, issues, 0L),
                    "",
                    0L));
        });
        return result.values().stream().sorted(Comparator.comparingLong(Row::id).reversed()).toList();
    }

    static List<Row> filterRows(List<Row> source, Filter filter, String query) {
        List<Row> out = new ArrayList<>(source.size());
        for (Row row : source) {
            if (!matchesFilter(row, filter)) continue;
            if (!ControlCenterChrome.matchesPinyinQuery(query,
                    row.name(), row.recipeId(), row.networkLabel(), row.statusLabel(), row.phaseLabel())) {
                continue;
            }
            out.add(row);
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

    private static String statusTagText(Status status, int issues, long elapsedMs) {
        return switch (status) {
            case READY -> Component.translatable("rsi.planning.tasks.status.ready").getString();
            case MISSING -> Component.translatable("rsi.planning.tasks.status.missing", Math.max(1, issues)).getString();
            case BLOCKED -> Component.translatable("rsi.planning.tasks.status.blocked").getString();
            case DRAFT -> issues > 0
                    ? Component.translatable("rsi.planning.tasks.status.draft_gaps", issues).getString()
                    : Component.translatable("rsi.planning.tasks.status.draft").getString();
            case CALCULATING -> Component.translatable("rsi.planning.tasks.status.calculating",
                    PlanningProgressOverlay.formatElapsed(elapsedMs)).getString();
        };
    }

    @Override
    protected void init() {
        clearWidgets();
        panelWidth = ControlCenterChrome.panelWidth(width);
        panelHeight = ControlCenterChrome.panelHeight(height);
        panelX = (width - panelWidth) / 2;
        panelY = (height - panelHeight) / 2;

        // 顶栏居中三段导航 + 右侧主题轮盘与关闭按钮
        nav = ControlCenterChrome.layoutHeaderNav(panelX, panelY, panelWidth);
        int tabW = nav.tabW();

        themeButton = addRenderableWidget(new CraftingThemeButton(nav.themeX(), panelY + 9, UiBackgroundTarget.CONTROL_CENTER));
        themeButton.setWheelViewport(width, height);
        addRenderableWidget(new FlatButton(nav.closeX(), panelY + 9, 18, 18, Component.literal("×"), b -> onClose())
                .tip(PlanTooltips.action(
                        host == null ? "rsi.control_center.close.title" : "rsi.monitor.back",
                        "rsi.control_center.close.body",
                        "rsi.control_center.close.hint")));

        addRenderableWidget(new NavTabButton(nav.tabX(0), nav.tabY(), tabW, 20,
                Component.translatable("rsi.planning.tasks.open"), true,
                () -> rows.size(), () -> countByFilter(Filter.ATTENTION) > 0, b -> {})
                .tip(PlanTooltips.action(
                        "rsi.planning.tasks.open",
                        "rsi.control_center.nav.plans.body",
                        "rsi.control_center.nav.current_hint")));

        executionMonitorButton = addRenderableWidget(new NavTabButton(nav.tabX(1), nav.tabY(), tabW, 20,
                Component.translatable("rsi.planning.tasks.executions"), false,
                host == null ? PlanningTasksScreen::runningExecutionCount : host::rsi$monitorTaskCount,
                host == null ? PlanningTasksScreen::hasFailedExecution : host::rsi$monitorNeedsAttention,
                b -> openExecutionMonitor()));
        updateExecutionMonitorTooltip();

        addRenderableWidget(new NavTabButton(nav.tabX(2), nav.tabY(), tabW, 20,
                Component.translatable("rsi.control_center.machines"), false,
                PlanningTasksScreen::boundMachineCount, PlanningTasksScreen::hasBlockedMachine,
                b -> openMachines())
                .tip(PlanTooltips.action(
                        "rsi.control_center.machines",
                        "rsi.control_center.nav.machines.body",
                        "rsi.control_center.nav.switch_hint")));

        // 工具条：左侧拼音搜索 + 右侧 4 个状态筛选胶囊
        int headerHeight = ControlCenterChrome.headerHeight(panelWidth);
        int toolY = panelY + headerHeight + 5;
        int chipGap = 3;
        var filters = ControlCenterChrome.layoutFilters(panelWidth - 20, 4, panelWidth >= 500 ? 64 : 52, 96);
        int chipW = filters.chipWidth();
        searchX = panelX + 10;
        searchY = toolY;
        searchW = filters.searchWidth();

        searchBox = new PlanFlatEditBox(font, searchX + 6, searchY + 6,
                Math.max(1, searchW - 22), 10, Component.translatable("rsi.planning.tasks.search"));
        searchBox.setMaxLength(96);
        searchBox.setHint(Component.translatable("rsi.planning.tasks.search_hint"));
        searchBox.setValue(searchText);
        searchBox.setResponder(value -> {
            searchText = value == null ? "" : value;
            scroll = 0;
            refilter();
        });
        addRenderableWidget(searchBox);

        int chipX = searchX + filters.chipOffset();
        filterAllBtn = addRenderableWidget(new FlatButton(chipX, toolY, chipW, 20,
                Component.translatable("rsi.planning.tasks.filter.all"), b -> selectFilter(Filter.ALL))
                .tip(PlanTooltips.action("rsi.planning.tasks.filter.all", "rsi.planning.tasks.filter.all.body")));
        filterReadyBtn = addRenderableWidget(new FlatButton(chipX + (chipW + chipGap), toolY, chipW, 20,
                Component.translatable("rsi.planning.tasks.filter.ready"), b -> selectFilter(Filter.READY))
                .tip(PlanTooltips.action("rsi.planning.tasks.filter.ready", "rsi.planning.tasks.filter.ready.body")));
        filterAttentionBtn = addRenderableWidget(new FlatButton(chipX + (chipW + chipGap) * 2, toolY, chipW, 20,
                Component.translatable("rsi.planning.tasks.filter.attention"), b -> selectFilter(Filter.ATTENTION))
                .tip(PlanTooltips.action("rsi.planning.tasks.filter.attention", "rsi.planning.tasks.filter.attention.body")));
        filterCalcBtn = addRenderableWidget(new FlatButton(chipX + (chipW + chipGap) * 3, toolY, chipW, 20,
                Component.translatable("rsi.planning.tasks.filter.calculating"), b -> selectFilter(Filter.CALCULATING))
                .tip(PlanTooltips.action("rsi.planning.tasks.filter.calculating", "rsi.planning.tasks.filter.calculating.body")));

        // 列表凹槽区域
        listX = panelX + 10;
        listY = panelY + headerHeight + TOOLBAR_H + 5;
        listW = panelWidth - 20;
        listH = Math.max(48, panelHeight - headerHeight - TOOLBAR_H - FOOTER_H - 10);

        // 底栏
        int footerBtnY = panelY + panelHeight - FOOTER_H + 6;
        int visW = Math.min(108, Math.max(82, (panelWidth - 40) / 4));
        int clearW = Math.min(112, Math.max(84, (panelWidth - 40) / 4));
        int backW = Math.min(86, Math.max(66, (panelWidth - 40) / 5));

        visibilityButton = addRenderableWidget(new FlatButton(panelX + 10, footerBtnY, visW, 20,
                Component.empty(), b -> {
                    PlanningProgressOverlay.toggleVisible();
                    updateFooterButtons();
                }));

        clearCompletedButton = addRenderableWidget(new FlatButton(panelX + 10 + visW + 6, footerBtnY, clearW, 20,
                Component.empty(), b -> clearCompletedPlans()));

        addRenderableWidget(new FlatButton(panelX + panelWidth - 10 - backW, footerBtnY, backW, 20,
                Component.translatable(host == null ? "gui.back" : "rsi.monitor.back"), b -> onClose())
                .tip(PlanTooltips.action(
                        host == null ? "gui.back" : "rsi.monitor.back",
                        "rsi.control_center.back.body",
                        "rsi.control_center.close.hint")));

        refreshData();
    }

    private void selectFilter(Filter filter) {
        if (activeFilter == filter) return;
        activeFilter = filter;
        scroll = 0;
        refilter();
    }

    private void refreshData() {
        rows = readRows();
        refilter();
    }

    private void refilter() {
        filteredRows = filterRows(rows, activeFilter, searchText);
        int contentH = filteredRows.isEmpty() ? 0 : filteredRows.size() * ROW_STRIDE - CARD_GAP + 12;
        maxScroll = Math.max(0, contentH - listH);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        updateFilterChips();
        updateFooterButtons();
    }

    private int countByFilter(Filter filter) {
        int count = 0;
        for (Row row : rows) {
            if (matchesFilter(row, filter)) count++;
        }
        return count;
    }

    private int completedCount() {
        int count = 0;
        for (Row row : rows) {
            if (row.completed()) count++;
        }
        return count;
    }

    private void updateFilterChips() {
        if (filterAllBtn == null) return;
        updateChip(filterAllBtn, Filter.ALL, "rsi.planning.tasks.filter.all", rows.size());
        updateChip(filterReadyBtn, Filter.READY, "rsi.planning.tasks.filter.ready", countByFilter(Filter.READY));
        updateChip(filterAttentionBtn, Filter.ATTENTION, "rsi.planning.tasks.filter.attention", countByFilter(Filter.ATTENTION));
        updateChip(filterCalcBtn, Filter.CALCULATING, "rsi.planning.tasks.filter.calculating", countByFilter(Filter.CALCULATING));
    }

    private void updateChip(FlatButton button, Filter filter, String key, int count) {
        String label = Component.translatable(key).getString();
        button.setMessage(Component.literal(count > 0 ? label + " " + count : label));
        button.style(activeFilter == filter ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
    }

    private void updateFooterButtons() {
        if (visibilityButton != null) {
            boolean loaded = RSIntegrationConfig.CLIENT_SPEC.isLoaded();
            boolean visible = PlanningProgressOverlay.isVisible();
            visibilityButton.active = loaded;
            visibilityButton.setMessage(Component.translatable(visible
                    ? "rsi.planning.tasks.hud_on" : "rsi.planning.tasks.hud_off"));
            visibilityButton.dot(visible ? Color.READY.value() : Color.MUTED.value());
            visibilityButton.tip(PlanTooltips.of(
                    PlanTooltips.keyValueTitle(visible ? ChatFormatting.GREEN : ChatFormatting.AQUA,
                            "rsi.planning.tasks.hud_label",
                            Component.translatable(visible ? "rsi.planning.tasks.state_on" : "rsi.planning.tasks.state_off")),
                    PlanTooltips.body("rsi.planning.tasks.visibility_hint"),
                    PlanTooltips.hint("rsi.planning.tasks.hud_toggle_hint")));
        }
        if (clearCompletedButton != null) {
            int done = completedCount();
            clearCompletedButton.active = done > 0;
            clearCompletedButton.setMessage(Component.translatable("rsi.planning.tasks.clear_completed", done));
            clearCompletedButton.tip(PlanTooltips.of(
                    PlanTooltips.title(done > 0 ? ChatFormatting.GOLD : ChatFormatting.AQUA,
                            "rsi.planning.tasks.clear_completed.title"),
                    PlanTooltips.body("rsi.planning.tasks.clear_completed.body"),
                    PlanTooltips.hint(done > 0
                            ? "rsi.planning.tasks.clear_completed.hint"
                            : "rsi.planning.tasks.clear_completed.empty_hint")));
        }
    }

    private void updateExecutionMonitorTooltip() {
        if (executionMonitorButton == null) return;
        if (monitorNotice != null) {
            executionMonitorButton.tip(PlanTooltips.of(
                    PlanTooltips.title(ChatFormatting.RED, "rsi.planning.tasks.executions"),
                    monitorNotice.copy().withStyle(ChatFormatting.GRAY),
                    PlanTooltips.hint("rsi.control_center.nav.switch_hint")));
        } else {
            executionMonitorButton.tip(PlanTooltips.action(
                    "rsi.planning.tasks.executions",
                    "rsi.control_center.nav.monitor.body",
                    "rsi.control_center.nav.switch_hint"));
        }
    }

    private void clearCompletedPlans() {
        List<Long> toDismiss = new ArrayList<>();
        for (Row row : rows) {
            if (row.completed()) toDismiss.add(row.id());
        }
        for (long id : toDismiss) {
            PlanBackgroundClient.dismiss(id);
        }
        refreshData();
    }

    @Override
    public Rect2i panelBounds() {
        return new Rect2i(panelX, panelY, panelWidth, panelHeight);
    }

    @Override
    public void tick() {
        if (searchBox != null) searchBox.tick();
        List<Row> next = readRows();
        if (rowsChanged(rows, next)) {
            rows = next;
            refilter();
        } else {
            updateFooterButtons();
        }
    }

    private static boolean rowsChanged(List<Row> previous, List<Row> next) {
        if (previous.size() != next.size()) return true;
        for (int i = 0; i < previous.size(); i++) {
            if (!previous.get(i).sameContent(next.get(i))) return true;
        }
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        if (host != null) host.rsi$setPlanPage(null);
        else if (minecraft != null) minecraft.setScreen(previous);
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
                headerHeight, FOOTER_H, partialTick, UiBackgroundTarget.CONTROL_CENTER);

        // 顶栏左侧图标与标题
        ControlCenterChrome.drawHubIcon(g, panelX + 10, panelY + 9, 18, 0);
        Component subtitle = monitorNotice != null ? monitorNotice : buildSubtitle();
        ControlCenterChrome.drawHeaderTitle(g, font, panelX + 34, panelY, nav.titleRight(), title, subtitle,
                monitorNotice != null ? Color.ERROR.value() : Color.MUTED.value());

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

        // 列表凹槽与卡片
        PlanUiDraw.well(g, listX, listY, listW, listH);
        Row hoveredRow = null;
        boolean hoveredCancel = false;
        boolean hoveredOpen = false;

        if (filteredRows.isEmpty()) {
            Component emptyTitle = Component.translatable(rows.isEmpty()
                    ? "rsi.planning.tasks.empty" : "rsi.planning.tasks.empty_filtered");
            Component emptyHint = Component.translatable(rows.isEmpty()
                    ? "rsi.planning.tasks.empty_hint" : "rsi.planning.tasks.empty_filtered_hint");
            int centerY = listY + listH / 2 - 12;
            drawCentered(g, emptyTitle, listX + listW / 2, centerY, listW - 24, Color.TEXT.value());
            drawCentered(g, emptyHint, listX + listW / 2, centerY + 14, listW - 24, Color.MUTED.value());
        } else {
            int scrollbarSpace = maxScroll > 0 ? 7 : 0;
            int cardX = listX + 6;
            int cardW = Math.max(40, listW - 12 - scrollbarSpace);
            g.enableScissor(listX + 1, listY + 1, listX + listW - 1, listY + listH - 1);
            for (int i = 0; i < filteredRows.size(); i++) {
                int cy = listY + 6 + i * ROW_STRIDE - scroll;
                if (cy + CARD_H < listY || cy > listY + listH) continue;
                Row row = filteredRows.get(i);
                boolean inList = inside(mouseX, mouseY, listX + 1, listY + 1, listW - 2, listH - 2);
                boolean cardHover = inList && inside(mouseX, mouseY, cardX, cy, cardW, CARD_H);
                int cancelX = cardX + cardW - 24;
                int openW = 46;
                int openX = row.cancellable() ? cancelX - openW - 4 : cardX + cardW - openW - 6;
                int btnY = cy + (CARD_H - 18) / 2;
                boolean overCancel = cardHover && row.cancellable() && inside(mouseX, mouseY, cancelX, btnY, 18, 18);
                boolean overOpen = cardHover && !overCancel && inside(mouseX, mouseY, openX, btnY, openW, 18);
                if (cardHover) {
                    hoveredRow = row;
                    hoveredCancel = overCancel;
                    hoveredOpen = overOpen;
                }
                renderCard(g, row, cardX, cy, cardW, cardHover, openX, openW, cancelX, btnY, overOpen, overCancel);
            }
            g.disableScissor();
            if (maxScroll > 0) {
                ControlCenterChrome.drawScrollbar(g, listX + listW - 5, listY + 5, listH - 10, scroll, maxScroll);
            }
        }

        // 底栏中间摘要
        int summaryLeft = clearCompletedButton.getX() + clearCompletedButton.getWidth() + 8;
        int summaryRight = panelX + panelWidth - 10 - Math.min(86, Math.max(66, (panelWidth - 40) / 5)) - 8;
        if (summaryRight - summaryLeft >= 48) {
            String summary = Component.translatable("rsi.planning.tasks.filtered_count",
                    filteredRows.size(), rows.size()).getString();
            String fitted = PlanWorkspaceChrome.fitText(font, summary, summaryRight - summaryLeft);
            g.drawString(font, fitted,
                    summaryRight - font.width(fitted),
                    PlanUiDraw.textCenterY(font, panelY + panelHeight - FOOTER_H, FOOTER_H),
                    Color.MUTED.value(), false);
        }

        super.render(g, mouseX, mouseY, partialTick);

        // 悬浮提示（独立屏与 RS 监控托管屏均完整渲染）
        if (!wheelOpen) {
            if (!ControlCenterChrome.renderWidgetTooltips(g, font, children(), mouseX, mouseY, host != null)) {
                if (!searchText.isEmpty() && inside(mouseX, mouseY, searchX + searchW - 16, searchY + 2, 14, 16)) {
                    g.renderComponentTooltip(font, PlanTooltips.action(
                            "rsi.control_center.search.clear.title",
                            "rsi.control_center.search.clear.body"), mouseX, mouseY);
                } else if (hoveredRow != null) {
                    renderRowTooltip(g, hoveredRow, hoveredOpen, hoveredCancel, mouseX, mouseY);
                }
            }
        }

        if (themeButton != null) {
            themeButton.renderWheel(g, font, width, height, wheelMouseX, wheelMouseY);
        }
    }

    private Component buildSubtitle() {
        if (rows.isEmpty()) {
            return Component.translatable(network == null
                    ? "rsi.planning.tasks.personal_hint" : "rsi.planning.tasks.network_hint");
        }
        int ready = countByFilter(Filter.READY);
        int attention = countByFilter(Filter.ATTENTION);
        int calc = countByFilter(Filter.CALCULATING);
        if (calc > 0) {
            return Component.translatable("rsi.planning.tasks.summary.with_calc", ready, attention, calc);
        }
        return Component.translatable("rsi.planning.tasks.summary.ready_attention", ready, attention);
    }

    private void renderCard(GuiGraphics g, Row row, int x, int y, int w, boolean cardHover,
                            int openX, int openW, int cancelX, int btnY,
                            boolean overOpen, boolean overCancel) {
        int stripe = statusColor(row.status());
        boolean alert = row.status() == Status.BLOCKED;
        PlanUiDraw.card(g, x, y, w, CARD_H,
                ControlCenterChrome.cardFill(false, cardHover, alert),
                ControlCenterChrome.cardBorder(false, cardHover, alert),
                stripe);

        // 物品槽
        int slotX = x + 9;
        int slotY = y + 9;
        PlanUiDraw.slot(g, slotX, slotY, 26, 26);
        if (!row.icon().isEmpty()) {
            InkFluidRenderer.render(g, row.icon(), slotX + 5, slotY + 5);
        } else {
            CraftingUiStyle.planIcon(g, slotX + 6, slotY + 5, stripe);
        }
        if (row.repeatCount() > 1) {
            String qty = "×" + CompactQuantityFormat.format(row.repeatCount());
            int qw = font.width(qty) + 4;
            int qx = slotX + 26 - qw;
            int qy = slotY + 26 - 9;
            g.fill(qx, qy, slotX + 26, slotY + 26, 0xCC11141B);
            g.drawString(font, qty, qx + 2, qy + 1, 0xFFF3F4F6, false);
        }

        // 右侧操作区（打开/跟踪 + 删除/取消）
        boolean canOpen = row.completed() || row.cancellable();
        if (canOpen) {
            String openText = Component.translatable(row.completed()
                    ? "rsi.planning.tasks.action.open" : "rsi.planning.tasks.action.track").getString();
            int fill = overOpen ? Color.SELECTED.value() : Color.BUTTON.value();
            int border = overOpen ? Color.ACCENT.value() : Color.BORDER.value();
            PlanUiDraw.bevelButton(g, openX, btnY, openW, 18, fill, border, false);
            String fitted = PlanWorkspaceChrome.fitText(font, openText, openW - 6);
            g.drawString(font, fitted, openX + (openW - font.width(fitted)) / 2,
                    PlanUiDraw.textCenterY(font, btnY, 18),
                    overOpen ? Color.ACCENT.value() : Color.TEXT.value(), false);
        }
        if (row.cancellable()) {
            int fill = overCancel ? Color.ERROR_SURFACE.value() : Color.BUTTON.value();
            int border = overCancel ? Color.ERROR.value() : Color.BORDER.value();
            PlanUiDraw.bevelButton(g, cancelX, btnY, 18, 18, fill, border, false);
            g.drawString(font, "×", cancelX + (18 - font.width("×")) / 2,
                    PlanUiDraw.textCenterY(font, btnY, 18),
                    overCancel ? Color.ERROR.value() : Color.MUTED.value(), false);
        }

        // 中部文字信息：状态提示紧随物品名称之后，使用对应语义颜色（例如：灵魂图腾 · 缺料 2 项）
        int textX = slotX + 26 + 8;
        int textRight = (canOpen ? openX : (row.cancellable() ? cancelX : x + w - 6)) - 8;
        int textW = Math.max(24, textRight - textX);

        String tagText = statusTagText(row.status(), row.issueCount(), row.elapsedMillis());
        String sep = " · ";
        int sepW = font.width(sep);
        int tagW = font.width(tagText);
        if (tagW + sepW + 24 <= textW) {
            String fittedName = PlanWorkspaceChrome.fitText(font, row.name(), textW - sepW - tagW);
            int nameW = font.width(fittedName);
            g.drawString(font, fittedName, textX, y + 8, Color.TEXT.value(), false);
            g.drawString(font, sep, textX + nameW, y + 8, Color.MUTED.value(), false);
            g.drawString(font, tagText, textX + nameW + sepW, y + 8, stripe, false);
        } else {
            g.drawString(font, PlanWorkspaceChrome.fitText(font, row.name(), textW),
                    textX, y + 8, Color.TEXT.value(), false);
        }

        if (row.status() == Status.CALCULATING) {
            String sub = row.phaseLabel().isEmpty() ? row.statusLabel()
                    : row.statusLabel() + " · " + row.phaseLabel();
            g.drawString(font, PlanWorkspaceChrome.fitText(font, sub, textW),
                    textX, y + 22, Color.MUTED.value(), false);
            ControlCenterChrome.drawIndeterminateBar(g, textX, y + 35, textW, 3, stripe);
        } else {
            String sub = Component.translatable("rsi.planning.tasks.card_meta",
                    row.stepCount(), row.repeatCount(), row.networkLabel()).getString();
            g.drawString(font, PlanWorkspaceChrome.fitText(font, sub, textW),
                    textX, y + 24, Color.MUTED.value(), false);
        }
    }

    private void renderRowTooltip(GuiGraphics g, Row row, boolean overOpen, boolean overCancel, int mouseX, int mouseY) {
        if (overCancel) {
            g.renderComponentTooltip(font, PlanTooltips.of(
                    PlanTooltips.title(ChatFormatting.RED, row.completed()
                            ? "rsi.planning.tasks.cancel_plan" : "rsi.planning.tasks.cancel_calculation.title"),
                    PlanTooltips.body(row.completed()
                            ? "rsi.planning.tasks.cancel_plan_hint" : "rsi.planning.tasks.cancel_calculation_hint"),
                    PlanTooltips.hint("rsi.planning.tasks.cancel_click_hint")), mouseX, mouseY);
            return;
        }
        ChatFormatting titleColor = switch (row.status()) {
            case READY -> ChatFormatting.GREEN;
            case MISSING, DRAFT -> ChatFormatting.GOLD;
            case BLOCKED -> ChatFormatting.RED;
            case CALCULATING -> ChatFormatting.AQUA;
        };
        List<Component> body = new ArrayList<>();
        if (row.status() == Status.CALCULATING) {
            body.add(PlanTooltips.body("rsi.planning.tasks.tooltip.calc_body",
                    row.statusLabel(), row.phaseLabel()));
        } else {
            body.add(PlanTooltips.body("rsi.planning.tasks.tooltip.meta",
                    row.stepCount(), row.repeatCount(), row.networkLabel()));
            body.add(PlanTooltips.body(switch (row.status()) {
                case READY -> "rsi.planning.tasks.tooltip.ready";
                case MISSING -> "rsi.planning.tasks.tooltip.missing";
                case BLOCKED -> "rsi.planning.tasks.tooltip.blocked";
                case DRAFT -> "rsi.planning.tasks.tooltip.draft";
                case CALCULATING -> "rsi.planning.tasks.tooltip.calc_body";
            }));
        }
        Component hint = PlanTooltips.hint(row.completed()
                ? (overOpen ? "rsi.planning.tasks.tooltip.open_btn_hint" : "rsi.planning.tasks.tooltip.open_hint")
                : "rsi.planning.tasks.tooltip.track_hint");
        g.renderComponentTooltip(font, PlanTooltips.of(
                PlanTooltips.titleText(titleColor, row.name()), body, hint), mouseX, mouseY);
    }

    private static int statusColor(Status status) {
        return switch (status) {
            case READY -> Color.READY.value();
            case MISSING, DRAFT -> Color.WARNING.value();
            case BLOCKED -> Color.ERROR.value();
            case CALCULATING -> Color.ACCENT.value();
        };
    }

    private void drawCentered(GuiGraphics g, Component text, int centerX, int y, int maxWidth, int color) {
        String fitted = PlanWorkspaceChrome.fitText(font, text.getString(), maxWidth);
        g.drawString(font, fitted, centerX - font.width(fitted) / 2, y, color, false);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (themeButton != null && themeButton.mouseClicked(x, y, button)) return true;
        if (button == 0 && !searchText.isEmpty() && inside(x, y, searchX + searchW - 16, searchY + 2, 14, 16)) {
            if (searchBox != null) searchBox.setValue("");
            searchText = "";
            scroll = 0;
            refilter();
            return true;
        }
        if (button == 0 && inside(x, y, searchX, searchY, searchW, 20) && searchBox != null) {
            setFocused(searchBox);
            searchBox.setFocused(true);
            return searchBox.mouseClicked(x, y, button);
        }
        if (button == 0 && inside(x, y, listX + 1, listY + 1, listW - 2, listH - 2)) {
            if (searchBox != null) searchBox.setFocused(false);
            int scrollbarSpace = maxScroll > 0 ? 7 : 0;
            int cardX = listX + 6;
            int cardW = Math.max(40, listW - 12 - scrollbarSpace);
            for (int i = 0; i < filteredRows.size(); i++) {
                int cy = listY + 6 + i * ROW_STRIDE - scroll;
                if (cy + CARD_H < listY || cy > listY + listH) continue;
                if (!inside(x, y, cardX, cy, cardW, CARD_H)) continue;
                Row row = filteredRows.get(i);
                int cancelX = cardX + cardW - 24;
                int btnY = cy + (CARD_H - 18) / 2;
                if (row.cancellable() && inside(x, y, cancelX, btnY, 18, 18)) {
                    if (row.completed()) PlanBackgroundClient.dismiss(row.id());
                    else PlanningProgressOverlay.cancel(row.id());
                    refreshData();
                    return true;
                }
                if (row.completed()) {
                    if (openPlan != null) openPlan.accept(row.id());
                    else PlanBackgroundClient.openRequest(row.id(), () -> {
                        if (minecraft != null) minecraft.setScreen(this);
                    });
                    return true;
                }
                if (row.cancellable()) {
                    PlanningProgressTracker.select(row.id());
                    onClose();
                    return true;
                }
            }
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (themeButton != null && themeButton.wheelScrolled(delta)) return true;
        if (inside(mouseX, mouseY, listX, listY, listW, listH) && maxScroll > 0 && delta != 0) {
            scroll = Math.max(0, Math.min(maxScroll, scroll - (int) Math.signum(delta) * 24));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return themeButton != null && themeButton.isWheelOpen()
                ? themeButton.wheelMouseDragged(x, y, button)
                : super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return themeButton != null && themeButton.isWheelOpen()
                ? themeButton.wheelMouseReleased(button)
                : super.mouseReleased(x, y, button);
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

    private void openExecutionMonitor() {
        if (host != null) {
            host.rsi$setPlanPage(null);
            return;
        }
        monitorNotice = null;
        updateExecutionMonitorTooltip();
        if (minecraft != null) {
            if (previous instanceof CraftProgressScreen) minecraft.setScreen(previous);
            else ExecutionMonitorClient.open();
        }
    }

    private void openMachines() {
        var machines = new MachineManagementScreen(this, MachineManagementScreen.View.ALL_BOUND, host);
        if (host != null) host.rsi$setPlanPage(machines);
        else if (minecraft != null) minecraft.setScreen(machines);
    }

    public void showMonitorNotice(Component message) {
        monitorNotice = message;
        updateExecutionMonitorTooltip();
    }

    private static boolean inside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    record Row(long id, String name, String recipeId, Status status, boolean completed,
               boolean cancellable, ItemStack icon, int repeatCount, int stepCount, int issueCount,
               String networkLabel, String statusLabel, String phaseLabel, long elapsedMillis) {
        boolean sameContent(Row other) {
            return id == other.id
                    && name.equals(other.name)
                    && status == other.status
                    && completed == other.completed
                    && cancellable == other.cancellable
                    && repeatCount == other.repeatCount
                    && stepCount == other.stepCount
                    && issueCount == other.issueCount
                    && statusLabel.equals(other.statusLabel)
                    && phaseLabel.equals(other.phaseLabel)
                    && (elapsedMillis / 500L) == (other.elapsedMillis / 500L)
                    && ItemStack.isSameItemSameTags(icon, other.icon);
        }
    }
}

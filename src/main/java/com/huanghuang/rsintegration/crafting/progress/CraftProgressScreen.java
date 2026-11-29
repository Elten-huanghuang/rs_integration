package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.NavTabButton;
import com.huanghuang.rsintegration.client.gui.CraftingPanelBounds;
import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.MachineManagementScreen;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.batch.CraftCancelPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStatusRequestPacket;
import com.huanghuang.rsintegration.crafting.plan.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.plan.PlanTooltips;
import com.huanghuang.rsintegration.crafting.plan.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.plan.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.planning.PlanningTasksScreen;
import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** 独立合成运行监控中心：与计划列表、绑定机器共用同一套工业终端主题与顶栏导航。 */
public final class CraftProgressScreen extends Screen implements CraftingPanelBounds {
    public enum StepFilter {
        ALL,
        ACTIVE,
        ISSUE,
        DONE
    }

    private static final int HEADER_H = ControlCenterChrome.HEADER_HEIGHT;
    private static final int FOOTER_H = ControlCenterChrome.FOOTER_HEIGHT;
    private static final int RAIL_CARD_H = 42;
    private static final int RAIL_GAP = 4;
    private static final int RAIL_STRIDE = RAIL_CARD_H + RAIL_GAP;
    private static final int STEP_CARD_H = 38;
    private static final int STEP_GAP = 4;
    private static final int STEP_STRIDE = STEP_CARD_H + STEP_GAP;

    private final List<CraftProgressSnapshot> crafts = new ArrayList<>();
    private UUID selectedCraft;
    private StepFilter stepFilter = StepFilter.ALL;
    private String stepQuery = "";

    private int railScroll;
    private int railMaxScroll;
    private int stepScroll;
    private int stepMaxScroll;

    private CraftingThemeButton themeButton;
    private PlanFlatEditBox searchBox;
    private FlatButton filterAllBtn;
    private FlatButton filterActiveBtn;
    private FlatButton filterIssueBtn;
    private FlatButton filterDoneBtn;
    private FlatButton hudButton;
    private FlatButton diagnosticButton;
    private FlatButton cancelButton;

    private int panelX, panelY, panelWidth, panelHeight;
    private ControlCenterChrome.NavLayout navLayout;
    private int navWellX, navWellY, navWellW;
    private int railX, railY, railW, railH, railListTop;
    private int detailX, detailY, detailW, detailH;
    private int heroH;
    private int searchX, searchY, searchW;
    private int stepListX, stepListY, stepListW, stepListH;

    public CraftProgressScreen() {
        super(Component.translatable("rsi.progress.screen.title"));
        CraftProgressSnapshot first = CraftProgressTracker.first();
        selectedCraft = first == null ? null : first.craftId();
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

    private boolean hasFailedCraft() {
        for (CraftProgressSnapshot s : crafts) {
            if (s.result() == CraftProgressSnapshot.Result.FAILED) return true;
        }
        return false;
    }

    @Override
    protected void init() {
        clearWidgets();
        updateLayout();
        refreshCrafts();
        buildWidgets();
        updateButtonState();
        if (minecraft != null && minecraft.getConnection() != null) {
            BatchCraftNetworkHandler.CHANNEL.sendToServer(new CraftStatusRequestPacket());
        }
    }

    @Override
    public void tick() {
        if (searchBox != null) searchBox.tick();
        UUID previous = selectedCraft;
        refreshCrafts();
        if (!Objects.equals(previous, selectedCraft)) stepScroll = 0;
        updateButtonState();
    }

    private void updateLayout() {
        panelWidth = Math.max(360, Math.min(ControlCenterChrome.PANEL_MAX_WIDTH, width - 24));
        panelHeight = Math.max(240, Math.min(ControlCenterChrome.PANEL_MAX_HEIGHT, height - 24));
        panelX = (width - panelWidth) / 2;
        panelY = (height - panelHeight) / 2;

        navLayout = ControlCenterChrome.layoutHeaderNav(panelX, panelY, panelWidth);
        navWellX = navLayout.wellX();
        navWellY = navLayout.wellY();
        navWellW = navLayout.wellW();

        int bodyTop = panelY + HEADER_H + 8;
        int bodyH = Math.max(120, panelHeight - HEADER_H - FOOTER_H - 16);
        railX = panelX + 10;
        railY = bodyTop;
        railW = Math.max(118, Math.min(168, panelWidth / 3 - 22));
        railH = bodyH;
        railListTop = railY + 18;

        detailX = railX + railW + 8;
        detailY = bodyTop;
        detailW = Math.max(180, panelX + panelWidth - 10 - detailX);
        detailH = bodyH;
        heroH = detailH >= 230 ? 88 : 56;

        int chipGap = 3;
        int chipW = detailW >= 360 ? 48 : 38;
        int chipsTotal = chipW * 4 + chipGap * 3;
        searchX = detailX;
        searchY = detailY + heroH + 6;
        searchW = Math.max(72, detailW - chipsTotal - 6);

        stepListX = detailX;
        stepListY = searchY + 24;
        stepListW = detailW;
        stepListH = Math.max(46, detailY + detailH - stepListY);
    }

    private void buildWidgets() {
        themeButton = addRenderableWidget(new CraftingThemeButton(navLayout.themeX(), panelY + 9, false));
        themeButton.setWheelViewport(width, height);
        addRenderableWidget(new FlatButton(navLayout.closeX(), panelY + 9, 18, 18, Component.literal("×"), b -> onClose())
                .tip(PlanTooltips.action(
                        "rsi.control_center.close.title",
                        "rsi.control_center.close.body",
                        "rsi.control_center.close.hint")));

        int tabW = navLayout.tabW();
        addRenderableWidget(new NavTabButton(navWellX + 2, navWellY + 2, tabW, 20,
                Component.translatable("rsi.planning.tasks.open"), false,
                PlanningTasksScreen::taskCount, null,
                b -> minecraft.setScreen(new PlanningTasksScreen(this)))
                .tip(PlanTooltips.action(
                        "rsi.planning.tasks.open",
                        "rsi.control_center.nav.plans.body",
                        "rsi.control_center.nav.switch_hint")));

        addRenderableWidget(new NavTabButton(navWellX + 4 + tabW, navWellY + 2, tabW, 20,
                Component.translatable("rsi.planning.tasks.executions"), true,
                crafts::size, this::hasFailedCraft, b -> {})
                .tip(PlanTooltips.action(
                        "rsi.planning.tasks.executions",
                        "rsi.control_center.nav.monitor.body",
                        "rsi.control_center.nav.current_hint")));

        addRenderableWidget(new NavTabButton(navWellX + 6 + tabW * 2, navWellY + 2, tabW, 20,
                Component.translatable("rsi.control_center.machines"), false,
                CraftProgressScreen::boundMachineCount, CraftProgressScreen::hasBlockedMachine,
                b -> minecraft.setScreen(new MachineManagementScreen(this, MachineManagementScreen.View.ALL_BOUND)))
                .tip(PlanTooltips.action(
                        "rsi.control_center.machines",
                        "rsi.control_center.nav.machines.body",
                        "rsi.control_center.nav.switch_hint")));

        // 右侧步骤搜索与筛选
        searchBox = new PlanFlatEditBox(font, searchX + 6, searchY + 6,
                Math.max(1, searchW - 22), 10, Component.translatable("rsi.monitor.search"));
        searchBox.setHint(Component.translatable("rsi.progress.screen.search_hint"));
        searchBox.setMaxLength(96);
        searchBox.setValue(stepQuery);
        searchBox.setResponder(v -> {
            stepQuery = v == null ? "" : v;
            stepScroll = 0;
        });
        addRenderableWidget(searchBox);

        int chipGap = 3;
        int chipW = detailW >= 360 ? 48 : 38;
        int chipX = searchX + searchW + 6;
        filterAllBtn = addRenderableWidget(new FlatButton(chipX, searchY, chipW, 20,
                Component.translatable("rsi.progress.filter.all"), b -> selectStepFilter(StepFilter.ALL))
                .tip(PlanTooltips.action("rsi.progress.filter.all", "rsi.progress.filter.all.body")));
        filterActiveBtn = addRenderableWidget(new FlatButton(chipX + (chipW + chipGap), searchY, chipW, 20,
                Component.translatable("rsi.progress.filter.active"), b -> selectStepFilter(StepFilter.ACTIVE))
                .tip(PlanTooltips.action("rsi.progress.filter.active", "rsi.progress.filter.active.body")));
        filterIssueBtn = addRenderableWidget(new FlatButton(chipX + (chipW + chipGap) * 2, searchY, chipW, 20,
                Component.translatable("rsi.progress.filter.issue"), b -> selectStepFilter(StepFilter.ISSUE))
                .tip(PlanTooltips.action("rsi.progress.filter.issue", "rsi.progress.filter.issue.body")));
        filterDoneBtn = addRenderableWidget(new FlatButton(chipX + (chipW + chipGap) * 3, searchY, chipW, 20,
                Component.translatable("rsi.progress.filter.done"), b -> selectStepFilter(StepFilter.DONE))
                .tip(PlanTooltips.action("rsi.progress.filter.done", "rsi.progress.filter.done.body")));

        // 底栏操作
        int footerY = panelY + panelHeight - FOOTER_H + 6;
        int hudW = Math.min(104, Math.max(78, (panelWidth - 40) / 5));
        int diagW = Math.min(82, Math.max(64, (panelWidth - 40) / 6));
        int cancelW = Math.min(82, Math.max(64, (panelWidth - 40) / 6));
        int doneW = 72;

        hudButton = addRenderableWidget(new FlatButton(panelX + 10, footerY, hudW, 20,
                Component.empty(), b -> {
                    CraftProgressTracker.toggleVisible();
                    updateButtonState();
                }));

        diagnosticButton = addRenderableWidget(new FlatButton(panelX + 10 + hudW + 6, footerY, diagW, 20,
                Component.translatable("rsi.diagnostic.open"), b -> openDiagnostics()));

        cancelButton = addRenderableWidget(new FlatButton(panelX + 10 + hudW + diagW + 12, footerY, cancelW, 20,
                Component.translatable("rsi.progress.cancel"), b -> confirmCancel()));

        int rightCursor = panelX + panelWidth - 10 - doneW;
        addRenderableWidget(new FlatButton(rightCursor, footerY, doneW, 20,
                Component.translatable("gui.done"), b -> onClose())
                .tip(PlanTooltips.action(
                        "gui.done",
                        "rsi.control_center.close.body",
                        "rsi.control_center.close.hint")));
    }

    private void selectStepFilter(StepFilter filter) {
        if (stepFilter == filter) return;
        stepFilter = filter;
        stepScroll = 0;
        updateButtonState();
    }

    private void openDiagnostics() {
        CraftProgressSnapshot snapshot = selectedSnapshot();
        if (snapshot == null || snapshot.result() != CraftProgressSnapshot.Result.FAILED) return;
        var entry = CraftProgressTracker.failure(snapshot.craftId());
        if (entry != null) minecraft.setScreen(new CraftFailureScreen(this, entry));
        else minecraft.gui.getChat().addMessage(Component.translatable("rsi.diagnostic.link_expired"));
    }

    private void refreshCrafts() {
        crafts.clear();
        crafts.addAll(CraftProgressTracker.taskSnapshots());
        if (selectedCraft == null && !crafts.isEmpty()) selectedCraft = crafts.get(0).craftId();
        if (selectedCraft != null && crafts.stream().noneMatch(s -> s.craftId().equals(selectedCraft))) {
            selectedCraft = crafts.isEmpty() ? null : crafts.get(0).craftId();
        }
        int railContentH = crafts.isEmpty() ? 0 : crafts.size() * RAIL_STRIDE - RAIL_GAP + 10;
        railMaxScroll = Math.max(0, railContentH - Math.max(1, railY + railH - railListTop));
        railScroll = Math.max(0, Math.min(railScroll, railMaxScroll));
    }

    @Nullable
    private CraftProgressSnapshot selectedSnapshot() {
        if (selectedCraft == null) return null;
        for (CraftProgressSnapshot s : crafts) {
            if (s.craftId().equals(selectedCraft)) return s;
        }
        return null;
    }

    private void updateButtonState() {
        CraftProgressSnapshot snapshot = selectedSnapshot();
        boolean hasTask = snapshot != null;
        if (searchBox != null) {
            searchBox.visible = hasTask;
            if (!hasTask) searchBox.setFocused(false);
        }
        if (filterAllBtn != null) {
            filterAllBtn.visible = filterActiveBtn.visible = filterIssueBtn.visible = filterDoneBtn.visible = hasTask;
            filterAllBtn.style(stepFilter == StepFilter.ALL ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
            filterActiveBtn.style(stepFilter == StepFilter.ACTIVE ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
            filterIssueBtn.style(stepFilter == StepFilter.ISSUE ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
            filterDoneBtn.style(stepFilter == StepFilter.DONE ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        }
        if (hudButton != null) {
            boolean visible = CraftProgressTracker.isVisible();
            hudButton.setMessage(Component.translatable(visible
                    ? "rsi.progress.hud_on" : "rsi.progress.hud_off"));
            hudButton.dot(visible ? Color.READY.value() : Color.MUTED.value());
            hudButton.tip(PlanTooltips.of(
                    PlanTooltips.keyValueTitle(visible ? ChatFormatting.GREEN : ChatFormatting.AQUA,
                            "rsi.progress.hud_label",
                            Component.translatable(visible ? "rsi.planning.tasks.state_on" : "rsi.planning.tasks.state_off")),
                    PlanTooltips.body("rsi.progress.hud_toggle.body"),
                    PlanTooltips.hint("rsi.planning.tasks.hud_toggle_hint")));
        }
        if (diagnosticButton != null) {
            boolean failed = snapshot != null && snapshot.result() == CraftProgressSnapshot.Result.FAILED;
            diagnosticButton.active = failed;
            diagnosticButton.style(failed ? FlatButton.Style.DANGER : FlatButton.Style.NORMAL);
            diagnosticButton.tip(PlanTooltips.of(
                    PlanTooltips.title(failed ? ChatFormatting.RED : ChatFormatting.AQUA, "rsi.diagnostic.open"),
                    PlanTooltips.body(failed ? "rsi.progress.diagnostic.body" : "rsi.progress.diagnostic.disabled_body"),
                    failed ? PlanTooltips.hint("rsi.progress.diagnostic.hint") : null));
        }
        if (cancelButton != null) {
            boolean cancellable = snapshot != null && CraftProgressOverlay.cancellable(snapshot.result());
            cancelButton.active = cancellable;
            cancelButton.style(cancellable ? FlatButton.Style.DANGER : FlatButton.Style.NORMAL);
            cancelButton.tip(PlanTooltips.of(
                    PlanTooltips.title(cancellable ? ChatFormatting.RED : ChatFormatting.AQUA, "rsi.progress.cancel"),
                    PlanTooltips.body(cancellable ? "rsi.progress.cancel.body" : "rsi.progress.cancel.disabled_body"),
                    cancellable ? PlanTooltips.hint("rsi.progress.cancel.hint") : null));
        }
    }

    private void confirmCancel() {
        CraftProgressSnapshot snapshot = selectedSnapshot();
        if (snapshot == null || !CraftProgressOverlay.cancellable(snapshot.result())) return;
        ItemStack target = CraftProgressTracker.target(snapshot.craftId());
        Component message = Component.translatable("rsi.progress.cancel.confirm.detail",
                target.isEmpty() ? Component.translatable("rsi.progress.target_unknown") : target.getHoverName());
        minecraft.setScreen(new ConfirmScreen(confirmed -> {
            minecraft.setScreen(this);
            if (confirmed) {
                BatchCraftNetworkHandler.CHANNEL.sendToServer(new CraftCancelPacket(snapshot.craftId()));
                cancelButton.active = false;
            }
        }, Component.translatable("rsi.progress.cancel.confirm.title"), message));
    }

    @Override
    public Rect2i panelBounds() {
        return new Rect2i(panelX, panelY, panelWidth, panelHeight);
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

        ControlCenterChrome.renderFrame(g, width, height, panelX, panelY, panelWidth, panelHeight,
                HEADER_H, FOOTER_H, partialTick);

        // 顶栏左侧图标与标题
        ControlCenterChrome.drawHubIcon(g, panelX + 10, panelY + 9, 18, 2);
        int titleMaxW = Math.max(40, navWellX - (panelX + 34) - 8);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, title.getString(), titleMaxW),
                panelX + 34, panelY + 8, Color.TEXT.value(), false);
        Component subtitle = buildSubtitle();
        g.drawString(font, PlanWorkspaceChrome.fitText(font, subtitle.getString(), titleMaxW),
                panelX + 34, panelY + 20, hasFailedCraft() ? Color.ERROR.value() : Color.MUTED.value(), false);

        // 顶栏居中三段导航凹槽
        PlanUiDraw.well(g, navWellX, navWellY, navWellW, 24);

        CraftProgressSnapshot hoveredRail = renderRail(g, mouseX, mouseY);
        CraftProgressSnapshot.NodeProgress hoveredNode = renderDetail(g, mouseX, mouseY);

        super.render(g, mouseX, mouseY, partialTick);

        if (!wheelOpen) {
            if (!ControlCenterChrome.renderWidgetTooltips(g, font, children(), mouseX, mouseY, false)) {
                if (selectedSnapshot() != null && !stepQuery.isEmpty()
                        && inside(mouseX, mouseY, searchX + searchW - 16, searchY + 2, 14, 16)) {
                    g.renderComponentTooltip(font, PlanTooltips.action(
                            "rsi.control_center.search.clear.title",
                            "rsi.control_center.search.clear.body"), mouseX, mouseY);
                } else if (hoveredRail != null) {
                    renderRailTooltip(g, hoveredRail, mouseX, mouseY);
                } else if (hoveredNode != null) {
                    renderNodeTooltip(g, hoveredNode, mouseX, mouseY);
                }
            }
        }

        if (themeButton != null) {
            themeButton.renderWheel(g, font, width, height, wheelMouseX, wheelMouseY);
        }
    }

    private Component buildSubtitle() {
        if (crafts.isEmpty()) return Component.translatable("rsi.progress.screen.empty");
        int running = 0;
        int failed = 0;
        for (CraftProgressSnapshot s : crafts) {
            if (s.result() == CraftProgressSnapshot.Result.FAILED) failed++;
            else if (!s.isTerminal()) running++;
        }
        if (failed > 0) return Component.translatable("rsi.progress.subtitle.with_failed", running, failed);
        return Component.translatable("rsi.progress.screen.task_count", crafts.size());
    }

    @Nullable
    private CraftProgressSnapshot renderRail(GuiGraphics g, int mouseX, int mouseY) {
        PlanUiDraw.well(g, railX, railY, railW, railH);
        String header = Component.translatable("rsi.progress.rail_header", crafts.size()).getString();
        g.drawString(font, PlanWorkspaceChrome.fitText(font, header, railW - 12),
                railX + 6, railY + 5, Color.MUTED.value(), false);
        g.fill(railX + 1, railListTop - 1, railX + railW - 1, railListTop, Color.BORDER.value());

        if (crafts.isEmpty()) {
            String empty = PlanWorkspaceChrome.fitText(font,
                    Component.translatable("rsi.progress.rail_empty").getString(), railW - 12);
            g.drawString(font, empty, railX + (railW - font.width(empty)) / 2,
                    railListTop + (railY + railH - railListTop) / 2 - 4, Color.MUTED.value(), false);
            return null;
        }

        int scrollSpace = railMaxScroll > 0 ? 6 : 0;
        int cardX = railX + 5;
        int cardW = Math.max(40, railW - 10 - scrollSpace);
        boolean inRail = inside(mouseX, mouseY, railX + 1, railListTop, railW - 2, railY + railH - railListTop - 1);
        CraftProgressSnapshot hovered = null;

        g.enableScissor(railX + 1, railListTop, railX + railW - 1, railY + railH - 1);
        for (int i = 0; i < crafts.size(); i++) {
            int cy = railListTop + 5 + i * RAIL_STRIDE - railScroll;
            if (cy + RAIL_CARD_H < railListTop || cy > railY + railH) continue;
            CraftProgressSnapshot s = crafts.get(i);
            boolean selected = s.craftId().equals(selectedCraft);
            boolean cardHover = inRail && inside(mouseX, mouseY, cardX, cy, cardW, RAIL_CARD_H);
            if (cardHover) hovered = s;
            int color = resultColor(s.result());
            boolean alert = s.result() == CraftProgressSnapshot.Result.FAILED;
            PlanUiDraw.card(g, cardX, cy, cardW, RAIL_CARD_H,
                    ControlCenterChrome.cardFill(selected, cardHover, alert),
                    ControlCenterChrome.cardBorder(selected, cardHover, alert),
                    color);

            ItemStack target = CraftProgressTracker.target(s.craftId());
            PlanUiDraw.slot(g, cardX + 6, cy + 6, 22, 22);
            if (!target.isEmpty()) InkFluidRenderer.render(g, target, cardX + 9, cy + 9);

            int tx = cardX + 32;
            int tw = Math.max(16, cardX + cardW - 6 - tx);
            String name = target.isEmpty()
                    ? Component.translatable("rsi.progress.target_unknown").getString()
                    : target.getHoverName().getString();
            g.drawString(font, PlanWorkspaceChrome.fitText(font, name, tw), tx, cy + 6, Color.TEXT.value(), false);

            int pct = CraftProgressOverlay.detailedProgressPercent(s);
            String pctText = pct + "%";
            String statusText = CraftProgressOverlay.title(s.result()).getString();
            g.drawString(font, pctText, cardX + cardW - 6 - font.width(pctText), cy + 19, color, false);
            g.drawString(font, PlanWorkspaceChrome.fitText(font, statusText,
                    Math.max(10, tw - font.width(pctText) - 4)), tx, cy + 19, color, false);

            ControlCenterChrome.drawProgressBar(g, cardX + 6, cy + RAIL_CARD_H - 6, cardW - 12, 3, pct / 100f, color);
        }
        g.disableScissor();

        if (railMaxScroll > 0) {
            ControlCenterChrome.drawScrollbar(g, railX + railW - 5, railListTop + 4,
                    railY + railH - railListTop - 8, railScroll, railMaxScroll);
        }
        return hovered;
    }

    @Nullable
    private CraftProgressSnapshot.NodeProgress renderDetail(GuiGraphics g, int mouseX, int mouseY) {
        CraftProgressSnapshot snapshot = selectedSnapshot();
        if (snapshot == null) {
            PlanUiDraw.well(g, detailX, detailY, detailW, detailH);
            String t = PlanWorkspaceChrome.fitText(font,
                    Component.translatable("rsi.progress.screen.empty").getString(), detailW - 24);
            String h = PlanWorkspaceChrome.fitText(font,
                    Component.translatable("rsi.progress.screen.empty_hint").getString(), detailW - 24);
            int cx = detailX + detailW / 2;
            int cy = detailY + detailH / 2 - 10;
            g.drawString(font, t, cx - font.width(t) / 2, cy, Color.TEXT.value(), false);
            g.drawString(font, h, cx - font.width(h) / 2, cy + 14, Color.MUTED.value(), false);
            return null;
        }

        // 1. 顶部任务总览卡
        int color = resultColor(snapshot.result());
        boolean failed = snapshot.result() == CraftProgressSnapshot.Result.FAILED;
        PlanUiDraw.card(g, detailX, detailY, detailW, heroH,
                ControlCenterChrome.cardFill(false, false, failed),
                ControlCenterChrome.cardBorder(false, false, failed),
                color);

        ItemStack target = CraftProgressTracker.target(snapshot.craftId());
        PlanUiDraw.slot(g, detailX + 9, detailY + 8, 26, 26);
        if (!target.isEmpty()) InkFluidRenderer.render(g, target, detailX + 14, detailY + 13);

        int tx = detailX + 42;
        int rightEdge = detailX + detailW - 8;
        String statusStr = CraftProgressOverlay.title(snapshot.result()).getString();
        int tagLeft = ControlCenterChrome.drawTagRight(g, font, statusStr, rightEdge, detailY + 7, color);
        String targetName = target.isEmpty()
                ? Component.translatable("rsi.progress.target_unknown").getString()
                : target.getHoverName().getString();
        g.drawString(font, PlanWorkspaceChrome.fitText(font, targetName, Math.max(20, tagLeft - tx - 6)),
                tx, detailY + 9, Color.TEXT.value(), false);

        String detailStr = CraftProgressOverlay.detail(snapshot).getString();
        if (snapshot.outputProgress().known()) {
            detailStr = detailStr + " · " + CraftProgressOverlay.hudQuantity(snapshot, target);
        }
        g.drawString(font, PlanWorkspaceChrome.fitText(font, detailStr, Math.max(20, rightEdge - tx)),
                tx, detailY + 23, Color.MUTED.value(), false);

        int pct = CraftProgressOverlay.detailedProgressPercent(snapshot);
        String pctStr = pct + "%";
        int barY = detailY + 39;
        int barW = Math.max(30, rightEdge - (detailX + 9) - font.width(pctStr) - 8);
        ControlCenterChrome.drawProgressBar(g, detailX + 9, barY + 2, barW, 5, pct / 100f, color);
        g.drawString(font, pctStr, rightEdge - font.width(pctStr), barY, color, false);

        if (heroH >= 80) {
            int statY = detailY + 54;
            int gap = 5;
            int statW = Math.max(48, (detailW - 18 - gap * 2) / 3);
            int waiting = Math.max(0, snapshot.totalNodes() - snapshot.completedNodes() - snapshot.runningNodes());
            int failedNodes = countFailedNodes(snapshot);
            renderStatBox(g, detailX + 9, statY, statW,
                    Component.translatable("rsi.progress.stat.completed").getString(),
                    snapshot.completedNodes(), Color.READY.value());
            renderStatBox(g, detailX + 9 + statW + gap, statY, statW,
                    Component.translatable("rsi.progress.stat.running").getString(),
                    snapshot.runningNodes(), Color.ACCENT.value());
            renderStatBox(g, detailX + 9 + (statW + gap) * 2, statY,
                    detailW - 18 - (statW + gap) * 2,
                    Component.translatable(failedNodes > 0 ? "rsi.progress.stat.failed" : "rsi.progress.stat.waiting").getString(),
                    failedNodes > 0 ? failedNodes : waiting,
                    failedNodes > 0 ? Color.ERROR.value() : Color.WARNING.value());
        }

        // 2. 步骤搜索凹槽
        PlanUiDraw.well(g, searchX, searchY, searchW, 20);
        if (searchBox != null && searchBox.isFocused()) {
            g.renderOutline(searchX, searchY, searchW, 20, Color.ACTIVE_BORDER.value());
        }
        if (!stepQuery.isEmpty()) {
            boolean clearHover = inside(mouseX, mouseY, searchX + searchW - 16, searchY + 2, 14, 16);
            g.drawString(font, "×", searchX + searchW - 11, PlanUiDraw.textCenterY(font, searchY, 20),
                    clearHover ? Color.ERROR.value() : Color.MUTED.value(), false);
        }

        // 3. 步骤滚动列表
        PlanUiDraw.well(g, stepListX, stepListY, stepListW, stepListH);
        List<CraftProgressSnapshot.NodeProgress> nodes = filteredNodes(snapshot);
        int contentH = nodes.isEmpty() ? 0 : nodes.size() * STEP_STRIDE - STEP_GAP + 10;
        stepMaxScroll = Math.max(0, contentH - stepListH);
        stepScroll = Math.max(0, Math.min(stepScroll, stepMaxScroll));

        if (nodes.isEmpty()) {
            String msg = PlanWorkspaceChrome.fitText(font,
                    Component.translatable(snapshot.nodes().isEmpty()
                            ? "rsi.monitor.no_steps" : "rsi.monitor.no_matches").getString(),
                    stepListW - 20);
            g.drawString(font, msg, stepListX + (stepListW - font.width(msg)) / 2,
                    stepListY + stepListH / 2 - 4, Color.MUTED.value(), false);
            return null;
        }

        int scrollSpace = stepMaxScroll > 0 ? 7 : 0;
        int cardX = stepListX + 5;
        int cardW = Math.max(40, stepListW - 10 - scrollSpace);
        boolean inList = inside(mouseX, mouseY, stepListX + 1, stepListY + 1, stepListW - 2, stepListH - 2);
        CraftProgressSnapshot.NodeProgress hovered = null;

        g.enableScissor(stepListX + 1, stepListY + 1, stepListX + stepListW - 1, stepListY + stepListH - 1);
        for (int i = 0; i < nodes.size(); i++) {
            int cy = stepListY + 5 + i * STEP_STRIDE - stepScroll;
            if (cy + STEP_CARD_H < stepListY || cy > stepListY + stepListH) continue;
            CraftProgressSnapshot.NodeProgress node = nodes.get(i);
            boolean cardHover = inList && inside(mouseX, mouseY, cardX, cy, cardW, STEP_CARD_H);
            if (cardHover) hovered = node;
            renderStepCard(g, node, cardX, cy, cardW, cardHover);
        }
        g.disableScissor();

        if (stepMaxScroll > 0) {
            ControlCenterChrome.drawScrollbar(g, stepListX + stepListW - 5, stepListY + 5,
                    stepListH - 10, stepScroll, stepMaxScroll);
        }
        return hovered;
    }

    private void renderStatBox(GuiGraphics g, int x, int y, int w, String label, int value, int color) {
        PlanUiDraw.well(g, x, y, w, 26);
        String val = Integer.toString(value);
        g.drawString(font, val, x + 6, y + 4, color, false);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, label, w - 12), x + 6, y + 14, Color.MUTED.value(), false);
    }

    private void renderStepCard(GuiGraphics g, CraftProgressSnapshot.NodeProgress node,
                                int x, int y, int w, boolean hovered) {
        int color = nodeColor(node);
        boolean alert = node.state() == CraftProgressSnapshot.NodeState.FAILED;
        PlanUiDraw.card(g, x, y, w, STEP_CARD_H,
                ControlCenterChrome.cardFill(false, hovered, alert),
                ControlCenterChrome.cardBorder(false, hovered, alert),
                color);

        ItemStack output = node.displayOutput();
        PlanUiDraw.slot(g, x + 7, y + 7, 22, 22);
        if (!output.isEmpty()) InkFluidRenderer.render(g, output, x + 10, y + 10);

        int tx = x + 35;
        int rightEdge = x + w - 7;
        String stateText = CraftProgressPresentation.state(node).getString();
        int tagLeft = ControlCenterChrome.drawTagRight(g, font, stateText, rightEdge, y + 5, color);
        String name = CraftProgressPresentation.outputName(node).getString();
        g.drawString(font, PlanWorkspaceChrome.fitText(font, name, Math.max(16, tagLeft - tx - 6)),
                tx, y + 7, Color.TEXT.value(), false);

        String sub = CraftProgressPresentation.machineWithReason(node).getString();
        if (node.state() == CraftProgressSnapshot.NodeState.RUNNING && !node.draining()
                && node.machineProgress().known()) {
            sub = sub + " · " + Component.translatable("rsi.monitor.cycle.progress",
                    node.machineProgress().percent()).getString();
        }
        g.drawString(font, PlanWorkspaceChrome.fitText(font, sub, Math.max(16, rightEdge - tx)),
                tx, y + 20, Color.MUTED.value(), false);

        if (node.totalOperations() > 1
                || (node.state() == CraftProgressSnapshot.NodeState.RUNNING && node.machineProgress().known())) {
            float frac = CraftProgressOverlay.nodeProgressFraction(node);
            ControlCenterChrome.drawProgressBar(g, x + 7, y + STEP_CARD_H - 5, w - 14, 2, frac, color);
        }
    }

    private void renderRailTooltip(GuiGraphics g, CraftProgressSnapshot snapshot, int mouseX, int mouseY) {
        ItemStack target = CraftProgressTracker.target(snapshot.craftId());
        String name = target.isEmpty()
                ? Component.translatable("rsi.progress.target_unknown").getString()
                : target.getHoverName().getString();
        ChatFormatting titleColor = switch (snapshot.result()) {
            case FAILED -> ChatFormatting.RED;
            case SUCCEEDED -> ChatFormatting.GREEN;
            case WAITING -> ChatFormatting.GOLD;
            default -> ChatFormatting.AQUA;
        };
        List<Component> body = List.of(
                PlanTooltips.bodyText(CraftProgressOverlay.title(snapshot.result()).getString()
                        + " · " + CraftProgressOverlay.detailedProgressPercent(snapshot) + "%"),
                PlanTooltips.body("rsi.progress.summary",
                        snapshot.completedNodes(), snapshot.totalNodes(), snapshot.runningNodes()));
        g.renderComponentTooltip(font, PlanTooltips.of(
                PlanTooltips.titleText(titleColor, name), body,
                PlanTooltips.hint("rsi.progress.rail_select_hint")), mouseX, mouseY);
    }

    private void renderNodeTooltip(GuiGraphics g, CraftProgressSnapshot.NodeProgress node, int mouseX, int mouseY) {
        ChatFormatting titleColor = switch (node.state()) {
            case FAILED -> ChatFormatting.RED;
            case SUCCEEDED -> ChatFormatting.GREEN;
            case READY, BLOCKED -> ChatFormatting.GOLD;
            default -> ChatFormatting.AQUA;
        };
        List<Component> body = new ArrayList<>();
        body.add(PlanTooltips.bodyText(CraftProgressPresentation.state(node).getString()));
        body.add(PlanTooltips.bodyText(CraftProgressPresentation.machineWithReason(node).getString()));
        if (node.machineProgress().known()) {
            body.add(PlanTooltips.body("rsi.monitor.cycle.progress", node.machineProgress().percent()));
        }
        if (!node.technicalDetail().isBlank()) {
            body.add(PlanTooltips.bodyText(node.technicalDetail()));
        }
        Component hint = node.state() == CraftProgressSnapshot.NodeState.FAILED
                ? PlanTooltips.hint("rsi.progress.step.failed_click_hint")
                : null;
        g.renderComponentTooltip(font, PlanTooltips.of(
                PlanTooltips.titleText(titleColor, CraftProgressPresentation.outputName(node).getString()),
                body, hint), mouseX, mouseY);
    }

    private List<CraftProgressSnapshot.NodeProgress> filteredNodes(CraftProgressSnapshot snapshot) {
        List<CraftProgressSnapshot.NodeProgress> out = new ArrayList<>();
        for (CraftProgressSnapshot.NodeProgress node : snapshot.nodes()) {
            if (!matchesStepFilter(node, stepFilter)) continue;
            if (!stepQuery.isBlank()) {
                String name = CraftProgressPresentation.outputName(node).getString();
                String state = CraftProgressPresentation.state(node).getString();
                String machine = CraftProgressPresentation.machineWithReason(node).getString();
                if (!ControlCenterChrome.matchesPinyinQuery(stepQuery,
                        name, state, machine, node.recipeId(), node.modTypeId(), node.machineLabel())) {
                    continue;
                }
            }
            out.add(node);
        }
        out.sort(Comparator.comparingInt(CraftProgressScreen::nodeRank)
                .thenComparingInt(CraftProgressSnapshot.NodeProgress::nodeId));
        return out;
    }

    static boolean matchesStepFilter(CraftProgressSnapshot.NodeProgress node, StepFilter filter) {
        return switch (filter) {
            case ALL -> true;
            case ACTIVE -> node.state() == CraftProgressSnapshot.NodeState.RUNNING
                    || node.state() == CraftProgressSnapshot.NodeState.READY || node.draining();
            case ISSUE -> node.state() == CraftProgressSnapshot.NodeState.FAILED
                    || node.state() == CraftProgressSnapshot.NodeState.BLOCKED;
            case DONE -> node.state() == CraftProgressSnapshot.NodeState.SUCCEEDED
                    || node.state() == CraftProgressSnapshot.NodeState.CANCELLED;
        };
    }

    private static int countFailedNodes(CraftProgressSnapshot snapshot) {
        int count = 0;
        for (var node : snapshot.nodes()) {
            if (node.state() == CraftProgressSnapshot.NodeState.FAILED) count++;
        }
        return count;
    }

    private static int nodeRank(CraftProgressSnapshot.NodeProgress node) {
        return switch (node.state()) {
            case FAILED -> 0;
            case RUNNING -> 1;
            case READY -> 2;
            case BLOCKED -> 3;
            case SUCCEEDED -> 4;
            case CANCELLED -> 5;
            case UNKNOWN -> 6;
        };
    }

    private static int resultColor(CraftProgressSnapshot.Result result) {
        return switch (result) {
            case RUNNING -> Color.ACCENT.value();
            case WAITING -> Color.WARNING.value();
            case STOPPING -> Color.REFERENCE.value();
            case SUCCEEDED -> Color.READY.value();
            case FAILED -> Color.ERROR.value();
            case CANCELLED -> Color.MUTED.value();
        };
    }

    private static int nodeColor(CraftProgressSnapshot.NodeProgress node) {
        if (node.draining()) return Color.REFERENCE.value();
        return switch (node.state()) {
            case RUNNING -> Color.ACCENT.value();
            case FAILED -> Color.ERROR.value();
            case READY -> Color.WARNING.value();
            case BLOCKED -> Color.MUTED.value();
            case SUCCEEDED -> Color.READY.value();
            case CANCELLED, UNKNOWN -> Color.MUTED.value();
        };
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (themeButton != null && themeButton.mouseClicked(mouseX, mouseY, button)) return true;
        if (button == 0 && selectedSnapshot() != null && !stepQuery.isEmpty()
                && inside(mouseX, mouseY, searchX + searchW - 16, searchY + 2, 14, 16)) {
            if (searchBox != null) searchBox.setValue("");
            stepQuery = "";
            stepScroll = 0;
            return true;
        }
        if (button == 0 && selectedSnapshot() != null
                && inside(mouseX, mouseY, searchX, searchY, searchW, 20) && searchBox != null) {
            setFocused(searchBox);
            searchBox.setFocused(true);
            return searchBox.mouseClicked(mouseX, mouseY, button);
        }
        if (button == 0 && inside(mouseX, mouseY, railX + 1, railListTop, railW - 2, railY + railH - railListTop - 1)) {
            if (searchBox != null) searchBox.setFocused(false);
            int scrollSpace = railMaxScroll > 0 ? 6 : 0;
            int cardX = railX + 5;
            int cardW = Math.max(40, railW - 10 - scrollSpace);
            for (int i = 0; i < crafts.size(); i++) {
                int cy = railListTop + 5 + i * RAIL_STRIDE - railScroll;
                if (cy + RAIL_CARD_H < railListTop || cy > railY + railH) continue;
                if (inside(mouseX, mouseY, cardX, cy, cardW, RAIL_CARD_H)) {
                    selectedCraft = crafts.get(i).craftId();
                    stepScroll = 0;
                    updateButtonState();
                    return true;
                }
            }
        }
        if (button == 0 && selectedSnapshot() != null
                && inside(mouseX, mouseY, stepListX + 1, stepListY + 1, stepListW - 2, stepListH - 2)) {
            if (searchBox != null) searchBox.setFocused(false);
            CraftProgressSnapshot snapshot = selectedSnapshot();
            List<CraftProgressSnapshot.NodeProgress> nodes = filteredNodes(snapshot);
            int scrollSpace = stepMaxScroll > 0 ? 7 : 0;
            int cardX = stepListX + 5;
            int cardW = Math.max(40, stepListW - 10 - scrollSpace);
            for (int i = 0; i < nodes.size(); i++) {
                int cy = stepListY + 5 + i * STEP_STRIDE - stepScroll;
                if (cy + STEP_CARD_H < stepListY || cy > stepListY + stepListH) continue;
                if (inside(mouseX, mouseY, cardX, cy, cardW, STEP_CARD_H)) {
                    if (nodes.get(i).state() == CraftProgressSnapshot.NodeState.FAILED) {
                        openDiagnostics();
                    }
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (themeButton != null && themeButton.wheelScrolled(delta)) return true;
        if (delta != 0 && inside(mouseX, mouseY, railX, railY, railW, railH) && railMaxScroll > 0) {
            railScroll = Math.max(0, Math.min(railMaxScroll, railScroll - (int) Math.signum(delta) * 22));
            return true;
        }
        if (delta != 0 && inside(mouseX, mouseY, stepListX, stepListY, stepListW, stepListH) && stepMaxScroll > 0) {
            stepScroll = Math.max(0, Math.min(stepMaxScroll, stepScroll - (int) Math.signum(delta) * 22));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return themeButton != null && themeButton.isWheelOpen() || super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return themeButton != null && themeButton.isWheelOpen() || super.mouseReleased(x, y, button);
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (themeButton != null && themeButton.wheelKeyPressed(key)) return true;
        if (searchBox != null && searchBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                if (!stepQuery.isEmpty()) {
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
        if (themeButton != null && themeButton.isWheelOpen()) return true;
        if (searchBox != null && searchBox.isFocused()) return searchBox.charTyped(character, modifiers);
        return super.charTyped(character, modifiers);
    }

    private static boolean inside(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}

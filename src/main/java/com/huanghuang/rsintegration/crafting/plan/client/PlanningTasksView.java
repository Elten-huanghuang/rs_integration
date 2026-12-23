package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressOverlay;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 按需生成所选计划的视图，只有可见步骤行才访问合成图。 */
final class PlanningTasksView {
    interface Row {
        long id();
        String name();
        String recipeId();
        ItemStack icon();
        int repeatCount();
        int stepCount();
        boolean completed();
        boolean cancellable();
        String networkLabel();
        String statusLabel();
        String phaseLabel();
        long elapsedMillis();
        boolean draft();
        boolean blocked();
        Color badgeColor();
        PlanControlIcon badgeIcon();
    }

    private static final String LIST = "rsi.planning.tasks.list.";
    private static final String INSPECTOR = "rsi.plan.inspector.";
    private static final String[] TABS = {"materials", "steps", "returns"};
    private static final String[] HEADERS = {"need_stock", "batches", "returned"};
    private static final String[] EMPTY = {INSPECTOR + "no_inputs", INSPECTOR + "no_steps", "rsi.plan.workspace.no_leftovers"};
    private final Font font;
    private final PlanningTasksLayout layout;
    private final UiScroll detailScroll = new UiScroll();
    private final PlanMaterialTableModel bill = new PlanMaterialTableModel(node -> "");
    private final Map<Integer, Entry> visibleEntries = new HashMap<>();
    private PlanResponse selected;
    private String modName = "";
    private long selectedId = Long.MIN_VALUE, hoverId;
    private long hoverTime;
    private int tab;
    private int pendingOffset;
    private int selectedDetail = -1;
    private boolean ignoreInitialHover;
    private int hoverX, hoverY;
    private UiRect banner = UiRect.EMPTY, tabs = UiRect.EMPTY, details = UiRect.EMPTY, primary = UiRect.EMPTY;
    private List<Component> tips = List.of();
    private static final int DETAIL_H = 21;

    record Entry(ItemStack stack, @Nullable ResourceLocation recipe, String name, String amount, String stock,
                 Color color, Component tip) {}

    PlanningTasksView(Font font, PlanningTasksLayout layout) {
        this.font = font;
        this.layout = layout;
    }

    long selectedId() { return selectedId; }
    int section() { return tab; }
    int detailOffset() { return pendingOffset > 0 ? pendingOffset : detailScroll.offset(); }

    void restore(long id, int section, int offset) {
        select(id);
        tab = section;
        pendingOffset = offset;
        ignoreInitialHover = id != Long.MIN_VALUE;
    }

    void select(long id) {
        if (id == selectedId) return;
        selectedId = id;
        hoverId = Long.MIN_VALUE;
        tab = pendingOffset = 0;
        visibleEntries.clear();
        details = tabs = UiRect.EMPTY;
        detailScroll.reset();
    }

    void hover(@Nullable Row row, int mx, int my) {
        if (ignoreInitialHover) {
            ignoreInitialHover = false;
            hoverX = mx;
            hoverY = my;
            return;
        }
        if (mx == hoverX && my == hoverY) return;
        hoverX = mx; hoverY = my;
        long id = row == null ? Long.MIN_VALUE : row.id();
        if (hoverId != id) {
            hoverId = id;
            hoverTime = System.currentTimeMillis();
        }
    }

    boolean tooltipReady() { return System.currentTimeMillis() - hoverTime >= 420; }
    boolean shouldSelect(Row row) {
        return hoverId == row.id() && System.currentTimeMillis() - hoverTime >= 100;
    }

    void heading(GuiGraphics g, UiRect card) {
        var c = PlanningTasksLayout.Columns.of(card);
        int y = layout.list().y() - 15;
        int color = Color.MUTED.value();
        text(g, I18n.get(LIST + "target"), card.x() + 7, y, c.status() - card.x() - 10, color);
        text(g, I18n.get(LIST + "status"), c.status(), y, c.steps() - c.status() - 2, color);
        text(g, I18n.get(LIST + "steps"), c.steps(), y, c.scope() - c.steps() - 2, color);
        text(g, I18n.get(LIST + "scope"), c.scope(), y, c.action() - c.scope() - 1, color);
        text(g, I18n.get(LIST + "action"), c.action(), y, PlanningTasksLayout.ACTION_W - 4, color);
    }

    private static String qty(ItemStack stack, long amount) {
        return CompactQuantityFormat.format(amount) + (FluidTokenItem.isToken(stack) ? " mB" : "");
    }

    static long outputCount(Row row) {
        return (long) Math.max(1, row.icon().getCount()) * row.repeatCount();
    }

    private void text(GuiGraphics g, String label, int x, int y, int w, int color) {
        if (w > 0) g.drawString(font, PlanWorkspaceChrome.fitText(font, label, w), x, y, color, false);
    }

    private void target(GuiGraphics g, Row row, int x, int y, int size) {
        if (row.icon().isEmpty()) PlanControlIcon.PLANS.paint(g, x + size / 2, y + size / 2, size - 2, Color.ACCENT.value());
        else FluidTokenRenderer.render(g, row.icon(), x, y, size);
    }

    void card(GuiGraphics g, Row row, UiRect r, boolean hovered, boolean open, boolean cancel) {
        var c = PlanningTasksLayout.Columns.of(r);
        boolean picked = selectedId == row.id();
        int cy = r.y() + r.h() / 2;
        PlanSurface.card(g, r.x(), r.y(), r.w(), r.h(),
                (picked ? Color.SELECTED : hovered ? Color.HOVER : Color.SURFACE).value(),
                (picked ? Color.ACCENT : hovered ? Color.MUTED : Color.BORDER).value(), false);
        target(g, row, r.x() + 10, cy - 9, 18);
        int textW = c.status() - c.name() - 5;
        PlanSurface.strong(g, font, PlanWorkspaceChrome.fitText(font, row.name(), textW), c.name(), cy - 10, Color.TEXT.value());
        String sub = !row.completed() ? I18n.get(LIST + "elapsed", PlanningProgressOverlay.formatElapsed(row.elapsedMillis()))
                : outputCount(row) == row.repeatCount() ? I18n.get(LIST + "qty", qty(row.icon(), outputCount(row)))
                : I18n.get(LIST + "yield", CompactQuantityFormat.format(row.repeatCount()), qty(row.icon(), outputCount(row)));
        text(g, sub, c.name(), cy + 2, textW, Color.MUTED.value());
        badge(g, row, c.status(), cy, c.steps() - c.status() - 3, false);
        int stepW = c.scope() - c.steps() - 4;
        if (row.completed()) text(g, I18n.get(LIST + "step_count", row.stepCount()), c.steps(), cy - 4, stepW, Color.MUTED.value());
        else {
            text(g, row.phaseLabel(), c.steps(), cy - 7, stepW, Color.ACCENT.value());
            if (row.cancellable()) ControlCenterChrome.drawIndeterminateBar(g, c.steps(), cy + 5, stepW, 2, Color.ACCENT.value());
        }
        boolean personal = row.networkLabel().equals(I18n.get("rsi.planning.tasks.scope.personal"));
        (personal ? PlanControlIcon.PLAYER : PlanControlIcon.STORAGE).paint(g, c.scope() + 4, cy, 8, Color.MUTED.value());
        text(g, row.networkLabel(), c.scope() + 11, cy - 4, c.action() - c.scope() - 13, Color.MUTED.value());
        if (row.completed() || row.cancellable()) {
            UiRect b = PlanningTasksLayout.open(r);
            boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
            if (classic) PlanSurface.nativeButton(g, b.x(), b.y(), b.w(), b.h(), open, true);
            else PlanSurface.button(g, b.x(), b.y(), b.w(), b.h(), open ? Color.HOVER.value() : Color.SELECTED.value(), open ? Color.ACCENT.value() : Color.ACTIVE_BORDER.value());
            int ink = classic ? 0xFFFFFFFF : Color.ACCENT.value();
            String label = I18n.get(LIST + (row.completed() ? "open" : "follow"));
            g.drawString(font, PlanWorkspaceChrome.fitText(font, label, b.w() - 15), b.x() + 4, cy - 4, ink, classic);
            (row.completed() ? PlanControlIcon.CHEVRON_RIGHT : PlanControlIcon.HUD).paint(g, b.right() - 7, cy, 8, ink);
        }
        if (row.cancellable()) {
            UiRect b = PlanningTasksLayout.cancel(r);
            if (cancel) PlanSurface.button(g, b.x(), b.y(), b.w(), b.h(), Color.ERROR_SURFACE.value(), 0);
            PlanControlIcon.CLOSE.paint(g, b.x() + 9, cy, 9, cancel ? Color.ERROR.value() : Color.MUTED.value());
        }
    }

    private void badge(GuiGraphics g, Row row, int x, int cy, int maxW, boolean right) {
        int color = row.badgeColor().value();
        PlanControlIcon symbol = row.badgeIcon();
        String label = !row.completed() && row.cancellable()
                ? I18n.get("rsi.planning.tasks.filter.calculating") : row.statusLabel();
        label = PlanWorkspaceChrome.fitText(font, label, Math.max(1, maxW - 20));
        int w = font.width(label) + 20;
        if (right) x -= w;
        PlanSurface.button(g, x, cy - 7, w, 14, Color.BACKGROUND.value() | 0xFF000000, Color.BORDER.value());
        symbol.paint(g, x + 8, cy, 8, color);
        g.drawString(font, label, x + 15, cy - 4, color, false);
    }

    private void bind(@Nullable PlanResponse plan) {
        if (selected == plan) return;
        selected = plan;
        selectedDetail = -1;
        visibleEntries.clear();
        detailScroll.reset();
        modName = "";
        if (plan == null) return;
        bill.update(plan, null);
        if (!plan.targetResult().isEmpty()) {
            String ns = BuiltInRegistries.ITEM.getKey(plan.targetResult().getItem()).getNamespace();
            ModList mods = ModList.get();
            modName = mods == null ? ns : mods.getModContainerById(ns).map(m -> m.getModInfo().getDisplayName()).orElse(ns);
        }
    }

    void sidebar(GuiGraphics g, @Nullable Row row, @Nullable PlanResponse plan, int mx, int my) {
        tips = List.of();
        if (layout.side().isEmpty()) return;
        bind(plan);
        UiRect side = layout.side(), body = side.inset(layout.pad(), 0);
        int x = body.x(), w = body.w(), y = body.y() + 10;
        int inset = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC ? 3 : 1;
        g.fill(side.x(), side.y(), side.right() - inset, side.bottom(), Color.PANEL.value());
        PlanSurface.line(g, side.x(), side.y(), side.x(), side.bottom(), Color.BORDER.value());
        banner = tabs = primary = details = UiRect.EMPTY;
        if (row == null) {
            text(g, I18n.get(LIST + "none"), x, y, w, Color.MUTED.value());
            return;
        }
        String heading = PlanWorkspaceChrome.fitText(font, I18n.get(LIST + "overview"), w / 2 - 4);
        PlanSurface.strong(g, font, heading, x, y + 3, Color.TEXT.value());
        badge(g, row, body.right(), y + 7, w - font.width(heading) - 6, true);
        banner = new UiRect(x, y + 22, w, side.h() < 290 ? 36 : 45);
        PlanSurface.button(g, x, banner.y(), w, banner.h(), Color.SELECTED.value(), banner.contains(mx, my) ? Color.ACCENT.value() : Color.BORDER.value());
        ControlCenterChrome.drawCenterBanner(g, x + 1, banner.y() + 1, w - 2, banner.h() - 2);
        int mid = banner.y() + banner.h() / 2;
        target(g, row, x + 7, mid - 11, 22);
        String n = row.completed() ? " × " + qty(row.icon(), outputCount(row)) : "";
        int available = w - 40;
        String label = PlanWorkspaceChrome.fitText(font, row.name(), Math.max(10, available - font.width(n)));
        PlanSurface.strong(g, font, PlanWorkspaceChrome.fitText(font, label + n, available), x + 35, mid - 10, ControlCenterChrome.bannerTitle());
        text(g, plan == null ? row.networkLabel() : modName, x + 35, mid + 3, available, ControlCenterChrome.bannerHint());
        if (banner.contains(mx, my)) tips = List.of(Component.literal(row.name() + n), Component.literal(row.recipeId()));
        if (row.completed() || row.cancellable()) {
            primary = new UiRect(x, side.bottom() - 31, w, 22);
            PlanSurface.line(g, x, primary.y() - 8, body.right(), primary.y() - 8, Color.BORDER.value());
            int fill = Color.PRIMARY.value();
            if (primary.contains(mx, my)) fill = PlanUiDraw.blend(fill, PlanUiConfig.primaryText(), .08f);
            boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
            if (classic) PlanSurface.nativeButton(g, x, primary.y(), w, primary.h(), primary.contains(mx, my), true);
            else PlanSurface.button(g, x, primary.y(), w, primary.h(), fill, 0);
            String action = I18n.get(LIST + (!row.completed() ? "track" : row.draft() ? "draft" : "preview"));
            action = PlanWorkspaceChrome.fitText(font, action, w - 20);
            int lx = x + (w - font.width(action) - 13) / 2;
            (row.completed() ? PlanControlIcon.TREE : PlanControlIcon.HUD).paint(g, lx + 5, primary.y() + 11, 10, PlanUiConfig.primaryText());
            if (classic) g.drawString(font, action, lx + 13, primary.y() + 7, 0xFFFFFFFF, true);
            else PlanSurface.strong(g, font, action, lx + 13, primary.y() + 7, PlanUiConfig.primaryText());
        }
        if (plan == null) {
            text(g, row.statusLabel() + " · " + PlanningProgressOverlay.formatElapsed(row.elapsedMillis()), x, banner.bottom() + 10, w, Color.TEXT.value());
            text(g, row.phaseLabel(), x, banner.bottom() + 25, w, Color.ACCENT.value());
            if (row.cancellable()) ControlCenterChrome.drawIndeterminateBar(g, x, banner.bottom() + 40, w, 3, Color.ACCENT.value());
            return;
        }
        tabs = new UiRect(x, banner.bottom() + 6, w, side.h() < 290 ? 29 : 36);
        for (int i = 0; i < TABS.length; i++) {
            UiRect b = tabBounds(i);
            if (b.contains(mx, my)) PlanSurface.button(g, b.x(), b.y(), b.w(), b.h(), Color.HOVER.value(), 0);
            if (i != 0) PlanSurface.line(g, b.x(), b.y() + 7, b.x(), b.bottom() - 7, Color.BORDER.value());
            int cx = b.x() + b.w() / 2, cy = b.y() + b.h() / 2;
            String count = Integer.toString(count(i)), name = PlanWorkspaceChrome.fitText(font, I18n.get(INSPECTOR + TABS[i]), b.w() - 4);
            PlanSurface.strong(g, font, count, cx - font.width(count) / 2, cy - 10, i == tab ? Color.ACCENT.value() : Color.TEXT.value());
            g.drawString(font, name, cx - font.width(name) / 2, cy + 3, i == tab ? Color.ACCENT.value() : Color.MUTED.value(), false);
        }
        y = tabs.bottom() + 6;
        if (row.blocked() || row.draft()) {
            String note = I18n.get(LIST + (row.blocked() ? "blocked_note" : "draft_note"));
            text(g, note, x, y, w, Color.WARNING.value());
            y += 14;
        }
        PlanSurface.line(g, x, y, x + w, y, Color.BORDER.value());
        String right = PlanWorkspaceChrome.fitText(font, I18n.get(INSPECTOR + HEADERS[tab]), w * 3 / 5);
        text(g, I18n.get(INSPECTOR + (tab == 1 ? "order" : "item")), x + 2, y + 7, w - font.width(right) - 7, Color.MUTED.value());
        g.drawString(font, right, x + w - 2 - font.width(right), y + 7, Color.MUTED.value(), false);
        details = new UiRect(x, y + 19, w, Math.max(0, primary.y() - y - 29));
        detailScroll.setExtent(count(tab) * DETAIL_H, details.h());
        if (pendingOffset > 0) {
            detailScroll.setOffset(pendingOffset);
            pendingOffset = 0;
        }
        if (count(tab) == 0) {
            text(g, I18n.get(EMPTY[tab]), x + 2, details.y() + 6, w - 4, Color.MUTED.value());
            return;
        }
        int first = detailScroll.firstVisibleRow(DETAIL_H), end = detailScroll.lastVisibleRow(DETAIL_H, details.h(), count(tab));
        if (visibleEntries.size() > 96) visibleEntries.clear();
        g.enableScissor(x, details.y(), x + w, details.bottom());
        for (int i = first; i < end; i++) {
            UiRect b = new UiRect(x, details.y() + i * DETAIL_H - detailScroll.offset(), w - (detailScroll.canScroll() ? 6 : 0), DETAIL_H);
            if (selectedDetail == i) PlanSurface.button(g, b.x(), b.y(), b.w(), b.h(), Color.SELECTED.value(), Color.BORDER.value());
            renderEntry(g, entry(i), b, details.contains(mx, my) && b.contains(mx, my));
        }
        g.disableScissor();
        if (detailScroll.canScroll()) ControlCenterChrome.drawScrollbar(g, details.right() - 3, details.y(), details.h(), detailScroll.offset(), detailScroll.maxOffset());
    }

    private void renderEntry(GuiGraphics g, Entry e, UiRect b, boolean hover) {
        if (hover) {
            PlanSurface.button(g, b.x(), b.y(), b.w(), b.h(), Color.HOVER.value(), 0);
            tips = List.of(Component.literal(e.name()), e.tip());
        }
        int x = b.x(), cy = b.y() + DETAIL_H / 2;
        FluidTokenRenderer.render(g, e.stack(), x + 1, cy - 6, 12);
        int right = b.right() - 3;
        if (!e.stock().isEmpty()) {
            right -= font.width(e.stock());
            g.drawString(font, e.stock(), right, cy - 4, e.color() == Color.ERROR ? Color.ERROR.value() : Color.READY.value(), false);
            right = Math.min(right - 4, b.right() - 23) - font.width("/");
            g.drawString(font, "/", right, cy - 4, Color.MUTED.value(), false);
            right -= 4;
        }
        right -= font.width(e.amount());
        PlanSurface.strong(g, font, e.amount(), right, cy - 4, e.color().value());
        text(g, e.name(), x + 17, cy - 4, right - x - 21, Color.TEXT.value());
    }

    private int count(int which) {
        return switch (which) {
            case 0 -> bill.missing().size() + bill.stock().size();
            case 1 -> selected.steps().size();
            default -> bill.returns().size();
        };
    }

    private Entry step(int i) {
        var s = selected.steps().get(i);
        return new Entry(s.output(), s.recipeId(), s.output().getHoverName().getString(), "× " + CompactQuantityFormat.format(s.batches()),
                "", Color.ACCENT, Component.translatable(INSPECTOR + "batch_count", s.batches()));
    }

    private Entry entry(int i) {
        return visibleEntries.computeIfAbsent(i, this::project);
    }

    private Entry project(int i) {
        if (tab == 1) return step(i);
        var cell = tab == 2 ? bill.returns().get(i) : i < bill.missing().size() ? bill.missing().get(i)
                : bill.stock().get(i - bill.missing().size());
        if (tab == 2) return new Entry(cell.stack(), null, cell.name(), "× " + qty(cell.stack(), cell.production()),
                "", Color.ACCENT, Component.translatable("rsi.plan.details.leftover", cell.production()));
        boolean gap = cell.missing() > 0, gapOnly = gap && cell.needed() <= 0;
        String label = gap ? bill.incomplete() ? "tt_draft_gap" : "tt_missing" : cell.pendingRoot() ? "tt_pending_root" : "tt_stock_use";
        String amount = cell.pendingRoot() ? "… " + qty(cell.stack(), cell.needed()) : gapOnly ? qty(cell.stack(), cell.missing())
                : CompactQuantityFormat.format(cell.needed());
        String available = cell.pendingRoot() || gapOnly ? "" : cell.available() < 0 ? "—" : qty(cell.stack(), cell.available());
        return new Entry(cell.stack(), null, cell.name(), amount, available, gap ? Color.ERROR : cell.pendingRoot() ? Color.WARNING : Color.TEXT,
                Component.translatable("rsi.plan.workspace." + label, gap ? cell.missing() : cell.needed(), cell.available() < 0 ? "—" : cell.available()));
    }

    private UiRect tabBounds(int i) {
        int x = tabs.x() + tabs.w() * i / 3;
        return new UiRect(x, tabs.y(), tabs.x() + tabs.w() * (i + 1) / 3 - x, tabs.h());
    }

    List<Component> tips() { return tips; }
    boolean overOpen(double x, double y) { return primary.contains(x, y); }
    boolean wheel(double x, double y, double delta) {
        if (!details.contains(x, y)) return false;
        detailScroll.wheel(delta, DETAIL_H);
        return true;
    }
    boolean detailsContain(double x, double y) { return details.contains(x, y); }
    int detailThumbHeight() { return detailScroll.thumbHeight(details.h(), 14); }
    int detailThumbY() { return detailScroll.thumbY(details.y(), details.h(), detailThumbHeight()); }
    int detailsTop() { return details.y(); }
    int detailsBottom() { return details.bottom(); }
    int detailMaxOffset() { return detailScroll.maxOffset(); }
    int detailOffsetValue() { return detailScroll.offset(); }
    void detailScrollTo(int offset) { detailScroll.setOffset(offset); }
    void selectEntry(double x, double y) {
        if (selected == null || !details.contains(x, y)) return;
        int row = ((int) y - details.y() + detailScroll.offset()) / DETAIL_H;
        selectedDetail = row >= 0 && row < count(tab) ? row : -1;
    }
    @Nullable Entry selectedEntry() {
        return selected != null && selectedDetail >= 0 && selectedDetail < count(tab) ? entry(selectedDetail) : null;
    }

    boolean chooseTab(double x, double y) {
        if (!tabs.contains(x, y)) return false;
        for (int i = 0; i < 3; i++) if (tab != i && tabBounds(i).contains(x, y)) {
            tab = i; detailScroll.reset(); details = UiRect.EMPTY; selectedDetail = -1;
            visibleEntries.clear();
        }
        return true;
    }


}

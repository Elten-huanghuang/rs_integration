package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection.Source;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Popover host for quantity, material sources, and machine selection (UiScroll-backed). */
@OnlyIn(Dist.CLIENT)
public final class PlanPopovers {
    enum Kind { NONE, QUANTITY, SOURCES, MACHINES }

    record View(PlanWorkspaceLayout workspace, @Nullable Rect anchor, MaterialSourceSelection sources,
                boolean multipleNetworks, List<MachineCandidateView> candidates, MachineSelectionMode machineMode,
                int selectedMachine, boolean calculating, boolean canOpenMachine) {}

    record Actions(IntConsumer adjustQuantity, Consumer<Source> toggleSource, Runnable cycleStorage,
                   Runnable openMachine, BiConsumer<MachineSelectionMode, Integer> selectMachine) {}

    private static final String[] QUANTITY_LABELS = {"×1", "−10", "−5", "−1", "+1", "+5", "+10", "+64"};
    private static final int[] QUANTITY_OFFSETS = {0, -10, -5, -1, 1, 5, 10, 64};
    private static final int MACHINE_ROW_HEIGHT = 34, MACHINE_ROW_PITCH = MACHINE_ROW_HEIGHT + 3;

    private final Actions actions;
    private final UiScroll machineScroll = new UiScroll();
    private Kind open = Kind.NONE;
    private List<Component> tooltip = List.of();

    PlanPopovers(Actions actions) { this.actions = actions; }

    boolean isOpen() { return open != Kind.NONE; }
    boolean isOpen(Kind kind) { return open == kind; }
    void close() { open = Kind.NONE; }

    void toggle(Kind target, @Nullable EditBox search, @Nullable PlanTreeSearchPanel treeSearch, Runnable unfocusQty) {
        if (isOpen(target)) { close(); return; }
        open = target;
        if (search != null) search.setFocused(false);
        if (treeSearch != null) treeSearch.close();
        unfocusQty.run();
    }

    boolean keyPressed(int keyCode) {
        if (keyCode != GLFW.GLFW_KEY_ESCAPE || !isOpen()) return false;
        close(); return true;
    }

    @Nullable Rect anchor(@Nullable PlanDetailsPanel details) {
        if (details == null) return null;
        return switch (open) {
            case QUANTITY -> details.qtyPopoverAnchor();
            case SOURCES -> details.sourcesPopoverAnchor();
            case MACHINES -> details.machinesPopoverAnchor();
            case NONE -> null;
        };
    }

    List<Component> render(GuiGraphics g, View view, PlanWorkspaceChrome chrome, Font font, int mx, int my, String dest) {
        tooltip = List.of();
        Rect f = view.workspace().frame();
        renderElevated(g, 590, () -> g.fill(f.x(), f.y(), f.right(), f.bottom(), 0x36060A10));
        switch (open) {
            case QUANTITY -> renderQuantity(g, view, font, mx, my);
            case SOURCES -> renderSources(g, view, font, mx, my, chrome, dest);
            case MACHINES -> renderMachines(g, view, font, mx, my, chrome);
            case NONE -> {}
        }
        return tooltip;
    }

    boolean scroll(View view, double x, double y, double delta) {
        if (!isOpen(Kind.MACHINES)) return false;
        Rect b = machinesBounds(view);
        if (!b.contains(x, y)) return false;
        updateMachineExtent(machineListWell(b), view.candidates().size());
        machineScroll.wheel(delta, MACHINE_ROW_PITCH);
        return true;
    }

    boolean click(View view, Font font, double x, double y, int button) {
        Rect b = switch (open) {
            case QUANTITY -> quantityBounds(view);
            case SOURCES -> sourcesBounds(view);
            case MACHINES -> machinesBounds(view);
            case NONE -> null;
        };
        if (b == null) return false;
        if (!b.contains(x, y)) {
            Rect trigger = view.anchor();
            if (open == Kind.QUANTITY && trigger != null) trigger = new Rect(trigger.right() - 16, trigger.y(), 16, trigger.height());
            close();
            return trigger != null && trigger.contains(x, y);
        }
        if (button == 0) {
            switch (open) {
                case QUANTITY -> {
                    for (int i = 0; i < QUANTITY_OFFSETS.length; i++) {
                        if (quantityCellRect(b, i).contains(x, y)) { actions.adjustQuantity().accept(QUANTITY_OFFSETS[i]); close(); return true; }
                    }
                }
                case SOURCES -> {
                    for (Source s : Source.values()) if (sourceRow(b, s).contains(x, y)) { actions.toggleSource().accept(s); return true; }
                    if (view.multipleNetworks() && networkButton(b).contains(x, y)) actions.cycleStorage().run();
                }
                case MACHINES -> clickMachines(view, font, b, x, y);
                case NONE -> {}
            }
        }
        return true;
    }

    private void clickMachines(View view, Font font, Rect b, double x, double y) {
        if (machineOpenButton(b, font, Component.translatable("rsi.plan.open_machine").getString()).contains(x, y) && view.canOpenMachine()) {
            close(); actions.openMachine().run(); return;
        }
        if (view.calculating()) return;
        for (MachineSelectionMode mode : MachineSelectionMode.values()) {
            if (machineModeButton(b, mode).contains(x, y)) {
                int sel = view.selectedMachine();
                if (mode != MachineSelectionMode.AUTO && sel < 0) {
                    for (int i = 0; i < view.candidates().size(); i++) {
                        if (view.candidates().get(i).state() == MachineCandidateView.State.READY) { sel = i; break; }
                    }
                }
                actions.selectMachine().accept(mode, sel); return;
            }
        }
        Rect list = machineListWell(b);
        int top = list.y() + 3;
        if (y >= top && y < list.bottom() - 3) {
            updateMachineExtent(list, view.candidates().size());
            int idx = ((int) y - top + machineScroll.offset()) / MACHINE_ROW_PITCH;
            if (idx < view.candidates().size()) {
                var mode = view.machineMode() == MachineSelectionMode.AUTO ? MachineSelectionMode.PREFERRED : view.machineMode();
                actions.selectMachine().accept(mode, idx);
            }
        }
    }

    private void updateMachineExtent(Rect list, int count) {
        machineScroll.setExtent(count == 0 ? 0 : count * MACHINE_ROW_PITCH - 3, Math.max(1, list.height() - 6));
    }

    private static Rect sourceRow(Rect m, Source s) { return new Rect(m.x() + 6, m.y() + 23 + s.ordinal() * 21, m.width() - 12, 18); }
    private static Rect networkButton(Rect m) { return new Rect(m.x() + 6, m.y() + 91, m.width() - 12, 20); }
    private static Rect machineOpenButton(Rect pop, Font f, String t) {
        int w = Math.min(72, Math.max(46, f.width(t) + 10));
        return new Rect(pop.right() - 6 - w, pop.y() + 5, w, 18);
    }
    private static Rect machineModeButton(Rect pop, MachineSelectionMode m) {
        int idx = m.ordinal(), w = (pop.width() - 20) / 3, x = pop.x() + 8 + idx * (w + 2);
        return new Rect(x, pop.y() + 28, idx == 2 ? pop.right() - 8 - x : w, 18);
    }
    private static Rect machineListWell(Rect pop) {
        int top = pop.y() + 51;
        return new Rect(pop.x() + 6, top, pop.width() - 12, Math.max(20, pop.bottom() - 6 - top));
    }

    static int countReadyMachines(List<MachineCandidateView> list) {
        int c = 0; for (var m : list) if (m.state() == MachineCandidateView.State.READY) c++; return c;
    }
    static int countEnabledSources(MaterialSourceSelection s) {
        int c = 0; for (Source src : Source.values()) if (s.includes(src)) c++; return c;
    }

    // ── Shared Popover Geometry & Frame Chrome ──────────────────

    private static void renderElevated(GuiGraphics g, float z, Runnable draw) {
        g.flush(); g.pose().pushPose(); g.pose().translate(0, 0, z);
        try { draw.run(); } finally { g.flush(); g.pose().popPose(); }
    }

    private static Rect anchoredPopover(PlanWorkspaceLayout ws, @Nullable Rect anchor, int w, int h, int fallbackYOff, boolean allowLeftSide) {
        Rect f = ws.frame();
        if (anchor != null) {
            int x = Math.max(f.x() + 4, Math.min(f.right() - w - 4, anchor.right() - w));
            if (anchor.bottom() + 4 + h <= f.bottom() - 4) return new Rect(x, anchor.bottom() + 4, w, h);
            if (anchor.y() - 4 - h >= ws.header().bottom() + 4) return new Rect(x, anchor.y() - 4 - h, w, h);
            if (!allowLeftSide) return new Rect(x, Math.max(ws.header().bottom() + 4, anchor.y() - h - 4), w, h);
        }
        int x = allowLeftSide ? Math.max(f.x() + 4, ws.inspector().x() - w - 6)
                : Math.max(f.x() + 4, Math.min(f.right() - w - 4, ws.inspector().right() - ws.inspectorPadX() - w));
        int rawY = anchor != null ? anchor.y() - 4 : ws.inspector().y() + fallbackYOff;
        return new Rect(x, Math.max(ws.header().bottom() + 4, Math.min(f.bottom() - h - 4, rawY)), w, h);
    }

    private static void drawPopoverPanel(GuiGraphics g, PlanWorkspaceLayout ws, Rect r, @Nullable Rect anchor, boolean caretRightEdge) {
        PlanUiDraw.dropShadow(g, r.x(), r.y(), r.width(), r.height(), 3);
        PlanWorkspaceChrome.panel(g, r, Color.PANEL, Color.ACTIVE_BORDER);
        if (anchor == null) return;
        if (r.right() <= ws.inspector().x()) {
            int cy = Math.max(r.y() + 10, Math.min(r.bottom() - 10, anchor.y() + anchor.height() / 2));
            PlanUiDraw.popoverCaretRight(g, r.right() - 1, cy, Color.PANEL.value(), Color.ACTIVE_BORDER.value());
        } else {
            int cx = Math.max(r.x() + 8, Math.min(r.right() - 8, caretRightEdge ? anchor.right() - 8 : anchor.x() + anchor.width() / 2));
            boolean below = r.y() >= anchor.bottom();
            PlanUiDraw.popoverCaretVertical(g, cx, below ? r.y() : r.bottom() - 1, below, Color.PANEL.value(), Color.ACTIVE_BORDER.value());
        }
    }

    private Rect quantityBounds(View view) {
        int w = view.anchor() != null ? Math.max(168, view.anchor().width()) : 168;
        return anchoredPopover(view.workspace(), view.anchor(), w, 52, 44, false);
    }

    private Rect sourcesBounds(View view) {
        int desiredW = view.anchor() != null ? Math.max(176, view.anchor().width() + 28) : 184;
        int w = Math.min(desiredW, Math.max(140, view.workspace().frame().width() - 16));
        return anchoredPopover(view.workspace(), view.anchor(), w, view.multipleNetworks() ? 116 : 88, 92, true);
    }

    private Rect machinesBounds(View view) {
        int count = view.candidates().size();
        int h = Math.min(220, Math.max(88, 56 + (count == 0 ? 28 : count * MACHINE_ROW_PITCH + 4)));
        int desiredW = view.anchor() != null ? Math.max(216, view.anchor().width() + 40) : 224;
        int w = Math.min(desiredW, Math.max(168, view.workspace().frame().width() - 16));
        return anchoredPopover(view.workspace(), view.anchor(), w, h, 96, true);
    }

    private static Rect quantityCellRect(Rect pop, int index) {
        int col = index % 4, row = index / 4, availW = pop.width() - 19, base = availW / 4, extra = availW - base * 4;
        return new Rect(pop.x() + 5 + col * (base + 3) + Math.min(col, extra), pop.y() + 6 + row * 22, base + (col < extra ? 1 : 0), 18);
    }

    private void renderQuantity(GuiGraphics g, View view, Font font, int mx, int my) {
        Rect r = quantityBounds(view);
        renderElevated(g, 600, () -> {
            drawPopoverPanel(g, view.workspace(), r, view.anchor(), true);
            for (int i = 0; i < QUANTITY_LABELS.length; i++) {
                Rect br = quantityCellRect(r, i);
                boolean hov = br.contains(mx, my);
                PlanUiDraw.bevelButton(g, br.x(), br.y(), br.width(), br.height(),
                        hov ? Color.HOVER.value() : Color.BUTTON.value(), hov ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
                g.drawString(font, QUANTITY_LABELS[i], br.x() + (br.width() - font.width(QUANTITY_LABELS[i])) / 2,
                        PlanUiDraw.textCenterY(font, br.y(), br.height()), Color.TEXT.value(), false);
            }
        });
    }

    private void renderSources(GuiGraphics g, View view, Font font, int mx, int my, PlanWorkspaceChrome chrome, String dest) {
        Rect menu = sourcesBounds(view);
        renderElevated(g, 600, () -> {
            drawPopoverPanel(g, view.workspace(), menu, view.anchor(), false);
            chrome.label(g, I18n.get("rsi.plan.sources.label") + " (" + countEnabledSources(view.sources()) + "/3)",
                    menu.x() + 7, PlanUiDraw.textCenterY(font, menu.y() + 2, 16), menu.width() - 14, Color.ACCENT);
            g.fill(menu.x() + 6, menu.y() + 19, menu.right() - 6, menu.y() + 20, Color.BORDER.value());
            for (Source src : Source.values()) {
                boolean sel = view.sources().includes(src);
                Rect row = sourceRow(menu, src);
                boolean hov = row.contains(mx, my);
                PlanUiDraw.bevelButton(g, row.x(), row.y(), row.width(), row.height(),
                        sel ? Color.SELECTED.value() : hov ? Color.HOVER.value() : Color.BUTTON.value(),
                        sel || hov ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), sel);
                int cy = row.y() + (row.height() - 8) / 2;
                g.fill(row.x() + 5, cy, row.x() + 13, cy + 8, Color.BORDER.value());
                g.fill(row.x() + 6, cy + 1, row.x() + 12, cy + 7, Color.BACKGROUND.value());
                if (sel) {
                    g.fill(row.x() + 7, cy + 3, row.x() + 8, cy + 6, Color.ACCENT.value());
                    g.fill(row.x() + 8, cy + 2, row.x() + 11, cy + 4, Color.ACCENT.value());
                }
                String key = "rsi.plan.sources." + src.name().toLowerCase(Locale.ROOT);
                chrome.label(g, I18n.get(key), row.x() + 18, PlanUiDraw.textCenterY(font, row.y(), row.height()), row.width() - 22, Color.TEXT);
                if (hov) {
                    String desc = switch (src) {
                        case INVENTORY -> "rsi.plan.tooltip.source_inventory_desc";
                        case STORAGE_NETWORK -> "rsi.plan.tooltip.source_storage_desc";
                        case BACKPACKS -> "rsi.plan.tooltip.source_backpacks_desc";
                    };
                    tooltip = PlanTooltips.action(key, desc, "rsi.plan.tooltip.source_toggle_hint");
                }
            }
            if (view.multipleNetworks()) {
                g.fill(menu.x() + 6, menu.y() + 87, menu.right() - 6, menu.y() + 88, Color.BORDER.value());
                Rect nb = networkButton(menu);
                boolean hov = nb.contains(mx, my);
                PlanUiDraw.bevelButton(g, nb.x(), nb.y(), nb.width(), nb.height(),
                        hov ? Color.HOVER.value() : Color.SURFACE.value(), hov ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
                chrome.label(g, dest + " ↔", nb.x() + 6, PlanUiDraw.textCenterY(font, nb.y(), nb.height()), nb.width() - 12, Color.ACCENT);
                if (hov) tooltip = PlanTooltips.of(PlanTooltips.title("rsi.plan.tooltip.cycle_network_title"),
                        PlanTooltips.body("rsi.plan.tooltip.cycle_network_body", dest), PlanTooltips.hint("rsi.plan.tooltip.cycle_network"));
            }
        });
    }

    private void renderMachines(GuiGraphics g, View view, Font font, int mx, int my, PlanWorkspaceChrome chrome) {
        Rect pop = machinesBounds(view);
        renderElevated(g, 600, () -> {
            drawPopoverPanel(g, view.workspace(), pop, view.anchor(), false);
            String openText = Component.translatable("rsi.plan.open_machine").getString();
            Rect openRect = machineOpenButton(pop, font, openText);
            chrome.label(g, Component.translatable("rsi.plan.workspace.machines").getString() + " (" + countReadyMachines(view.candidates()) + "/" + view.candidates().size() + ")",
                    pop.x() + 7, PlanUiDraw.textCenterY(font, pop.y() + 5, 18), openRect.x() - pop.x() - 11, Color.TEXT);
            boolean canOpen = view.canOpenMachine();
            PlanUiDraw.bevelButton(g, openRect.x(), openRect.y(), openRect.width(), openRect.height(),
                    canOpen && openRect.contains(mx, my) ? Color.HOVER.value() : Color.BUTTON.value(),
                    canOpen ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
            String ol = chrome.fit(openText, openRect.width() - 6);
            g.drawString(font, ol, openRect.x() + (openRect.width() - font.width(ol)) / 2,
                    PlanUiDraw.textCenterY(font, openRect.y(), openRect.height()), (canOpen ? Color.ACCENT : Color.DISABLED).value(), false);
            if (openRect.contains(mx, my)) {
                tooltip = canOpen ? PlanTooltips.action("rsi.plan.tooltip.open_machine_title", "rsi.plan.tooltip.open_machine_body")
                        : PlanTooltips.of(PlanTooltips.title(ChatFormatting.GOLD, "rsi.plan.tooltip.machine_no_gui_title"),
                                PlanTooltips.body("rsi.plan.tooltip.machine_no_gui"));
            }

            PlanUiDraw.well(g, pop.x() + 6, pop.y() + 27, pop.width() - 12, 20);
            for (MachineSelectionMode mode : MachineSelectionMode.values()) {
                Rect mr = machineModeButton(pop, mode);
                boolean act = view.machineMode() == mode, hov = mr.contains(mx, my);
                if (act || hov) PlanUiDraw.bevelButton(g, mr.x(), mr.y(), mr.width(), mr.height(),
                        act ? Color.SELECTED.value() : Color.HOVER.value(), act ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), act);
                String key = "rsi.machine_candidate." + mode.name().toLowerCase(Locale.ROOT);
                String lbl = chrome.fit(Component.translatable(key).getString(), mr.width() - 4);
                g.drawString(font, lbl, mr.x() + (mr.width() - font.width(lbl)) / 2,
                        PlanUiDraw.textCenterY(font, mr.y(), mr.height()), (act ? Color.ACCENT : Color.TEXT).value(), false);
                if (hov) tooltip = PlanTooltips.action(key, key + ".tip");
            }

            Rect listWell = machineListWell(pop);
            PlanUiDraw.well(g, listWell.x(), listWell.y(), listWell.width(), listWell.height());
            int listTop = listWell.y() + 3, listBottom = listWell.bottom() - 3, listH = Math.max(1, listBottom - listTop);
            List<MachineCandidateView> cands = view.candidates();
            updateMachineExtent(listWell, cands.size());
            g.enableScissor(listWell.x() + 2, listTop, listWell.right() - 2, listBottom);
            try {
                if (cands.isEmpty()) {
                    chrome.label(g, Component.translatable("rsi.plan.workspace.no_machines").getString(), listWell.x() + 7,
                            PlanUiDraw.textCenterY(font, listTop, Math.min(24, listH)), listWell.width() - 14, Color.MUTED);
                } else {
                    int ry = listTop - machineScroll.offset(), cardW = listWell.width() - (machineScroll.canScroll() ? 11 : 8);
                    for (int i = 0; i < cands.size(); i++) {
                        MachineCandidateView m = cands.get(i);
                        if (ry + MACHINE_ROW_HEIGHT > listTop && ry < listBottom) {
                            Rect cr = new Rect(listWell.x() + 4, ry, cardW, MACHINE_ROW_HEIGHT);
                            boolean sel = view.machineMode() != MachineSelectionMode.AUTO && view.selectedMachine() == i;
                            boolean hov = cr.contains(mx, my) && my >= listTop && my < listBottom;
                            Color stCol = switch (m.state()) { case READY -> Color.READY; case TEMPORARY -> Color.WARNING; case INCOMPATIBLE -> Color.ERROR; };
                            PlanUiDraw.card(g, cr.x(), cr.y(), cr.width(), cr.height(),
                                    sel ? Color.SELECTED.value() : hov ? Color.HOVER.value() : Color.SURFACE.value(),
                                    sel ? Color.ACCENT.value() : Color.BORDER.value(), stCol.value());
                            int tx = cr.x() + 6;
                            if (!m.icon().isEmpty()) {
                                int sy = cr.y() + (MACHINE_ROW_HEIGHT - 20) / 2;
                                PlanUiDraw.slot(g, cr.x() + 5, sy, 20, 20);
                                FluidTokenRenderer.render(g, m.icon(), cr.x() + 7, sy + 2);
                                tx = cr.x() + 29;
                            }
                            String name = m.icon().isEmpty() ? Component.translatable("rsi.plan.details.machine", i + 1).getString() : m.icon().getHoverName().getString();
                            int tw = cr.width() - (tx - cr.x()) - 5;
                            chrome.label(g, name, tx, cr.y() + 4, tw, Color.TEXT);
                            chrome.label(g, m.x() + "," + m.y() + "," + m.z() + " · " + m.status().getString(), tx, cr.y() + 14, tw, stCol);
                            chrome.label(g, m.dimension(), tx, cr.y() + 24, tw, Color.MUTED);
                            if (hov) {
                                ChatFormatting sf = switch (m.state()) { case READY -> ChatFormatting.GREEN; case TEMPORARY -> ChatFormatting.GOLD; case INCOMPATIBLE -> ChatFormatting.RED; };
                                tooltip = PlanTooltips.of(PlanTooltips.titleText(sf, name),
                                        PlanTooltips.body("rsi.plan.tooltip.machine_card_body", m.x() + "," + m.y() + "," + m.z() + " (" + m.dimension() + ")", m.status()),
                                        PlanTooltips.hint("rsi.plan.tooltip.machine_card_hint"));
                            }
                        }
                        ry += MACHINE_ROW_PITCH;
                    }
                }
            } finally { g.disableScissor(); }
            UiDraw.scrollbar(g, machineScroll, listWell.right() - 4, listTop, listH, 2, 12, Color.SURFACE.value(), Color.ACCENT.value());
        });
    }
}

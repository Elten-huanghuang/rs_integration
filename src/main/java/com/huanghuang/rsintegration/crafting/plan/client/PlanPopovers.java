package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection.Source;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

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
    private static final MachineSelectionMode[] MODES = MachineSelectionMode.values();
    private static final Source[] SOURCES = Source.values();
    // 机器面板的键盘顺序为打开目标、模式页签、候选机器。
    private static final int FIRST_MACHINE = 1 + MODES.length;
    private enum MachinePart { CARD, PREFER, ONLY, OPEN }
    private static final MachinePart[] PARTS = MachinePart.values();
    private static final MachinePart[] ROW_ACTIONS = {MachinePart.PREFER, MachinePart.ONLY, MachinePart.OPEN};

    /** Translate a serialized dimension id while retaining forward compatibility with unknown ids. */
    static Component displayDimension(String raw) {
        if (raw == null || raw.isBlank()) return Component.literal("");
        ResourceLocation id = ResourceLocation.tryParse(raw);
        return id == null ? Component.literal(raw) : SharedText.dimensionName(id);
    }

    private final Actions actions;
    private final UiScroll machineScroll = new UiScroll();
    private Kind open = Kind.NONE;
    private List<Component> tooltip = List.of();
    private int cursor = -1;
    private MachinePart part = MachinePart.CARD;
    private boolean revealMachine;
    private Predicate<MachineCandidateView> supportsGui = candidate -> false;
    @Nullable private Consumer<MachineCandidateView> openCandidate;
    @Nullable private Runnable recheck;

    PlanPopovers(Actions actions) { this.actions = actions; }

    void setOpenCandidate(Predicate<MachineCandidateView> available, Consumer<MachineCandidateView> callback) {
        supportsGui = available;
        openCandidate = callback;
    }
    void setRecheck(Runnable callback) { recheck = callback; }
    Kind currentKind() { return open; }
    boolean isOpen() { return open != Kind.NONE; }
    boolean isOpen(Kind kind) { return open == kind; }
    void close() {
        open = Kind.NONE;
        machineScroll.endDrag();
        cursor = -1;
        part = MachinePart.CARD;
    }

    void toggle(Kind target, @Nullable EditBox search, @Nullable PlanTreeSearchPanel treeSearch, Runnable unfocusQty) {
        if (isOpen(target)) { close(); return; }
        close();
        open = target;
        revealMachine = target == Kind.MACHINES;
        machineScroll.reset();
        if (search != null) search.setFocused(false);
        if (treeSearch != null) treeSearch.close();
        unfocusQty.run();
    }

    boolean keyPressed(int keyCode) {
        if (keyCode != GLFW.GLFW_KEY_ESCAPE || !isOpen()) return false;
        close(); return true;
    }

    /** 确认键由弹窗处理，不能触发下层订单提交。 */
    boolean keyPressed(int key, View view) {
        if (!isOpen()) return false;
        if (keyPressed(key)) return true;
        int last = switch (open) {
            case QUANTITY -> QUANTITY_OFFSETS.length - 1;
            case SOURCES -> SOURCES.length - (view.multipleNetworks() ? 0 : 1);
            case MACHINES -> FIRST_MACHINE + view.candidates().size() - 1;
            case NONE -> -1;
        };
        boolean machines = isOpen(Kind.MACHINES);
        if (machines && key == GLFW.GLFW_KEY_F5) {
            recheck(view);
            return true;
        }
        int first = machines && !canOpenTarget(view) ? 1 : 0;
        if (cursor > last || cursor < first) cursor = -1;
        boolean row = machines && cursor >= FIRST_MACHINE;
        boolean horizontal = key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT;
        int dir = key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_UP ? -1 : 1;
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE) {
            if (cursor < 0) cursor = machines ? 1 + view.machineMode().ordinal() : first;
            else activate(view, cursor, part);
            return true;
        }
        if (key == GLFW.GLFW_KEY_HOME) cursor = first;
        else if (key == GLFW.GLFW_KEY_END) cursor = last;
        else if (machines && (key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN)) {
            int rows = Math.max(1, (machineListWell(machinesBounds(view)).height() - 6) / MACHINE_ROW_PITCH);
            int start = Math.max(cursor, FIRST_MACHINE);
            cursor = Math.min(last, Math.max(FIRST_MACHINE, start + (key == GLFW.GLFW_KEY_PAGE_UP ? -rows : rows)));
        } else if (horizontal && row) {
            int count = canOpenCandidate(view, cursor - FIRST_MACHINE) ? PARTS.length : PARTS.length - 1;
            part = PARTS[Math.floorMod(part.ordinal() + dir, count)];
        } else if (horizontal && machines && cursor >= 1) {
            cursor = 1 + Math.floorMod(cursor - 1 + dir, MODES.length);
        } else if (horizontal || key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_TAB) {
            if (cursor == -1) cursor = dir < 0 ? last : first;
            else if (machines && key == GLFW.GLFW_KEY_DOWN && cursor > 0 && !row && !view.candidates().isEmpty())
                cursor = Math.min(last, FIRST_MACHINE + Math.max(0, view.selectedMachine()));
            else if (machines && key == GLFW.GLFW_KEY_UP && cursor == FIRST_MACHINE)
                cursor = 1 + view.machineMode().ordinal();
            else {
                int step = isOpen(Kind.QUANTITY) && (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) ? 4 : 1;
                cursor = first + Math.floorMod(cursor - first + dir * step, last - first + 1);
            }
        } else return true;
        if (machines) {
            if (!row || cursor < FIRST_MACHINE) part = MachinePart.CARD;
            if (cursor >= FIRST_MACHINE) {
                Rect list = machineListWell(machinesBounds(view));
                updateMachineExtent(list, view);
                machineScroll.ensureVisible((cursor - FIRST_MACHINE) * MACHINE_ROW_PITCH, MACHINE_ROW_HEIGHT, list.height() - 6);
            }
        }
        return true;
    }

    void render(GuiGraphics g, View view, PlanWorkspaceChrome chrome, Font font, int mx, int my, String dest) {
        tooltip = List.of();
        Rect f = view.workspace().frame();
        PlanGraphics.renderLayer(g, 590, () -> g.fill(f.x(), f.y(), f.right(), f.bottom(), 0x36060A10));
        switch (open) {
            case QUANTITY -> renderQuantity(g, view, font, mx, my);
            case SOURCES -> renderSources(g, view, font, mx, my, chrome, dest);
            case MACHINES -> renderMachines(g, view, font, mx, my, chrome);
            case NONE -> {}
        }
        if (!tooltip.isEmpty()) {
            PlanGraphics.renderLayer(g, 600, () -> g.renderComponentTooltip(font, tooltip, mx, my));
        }
    }

    boolean dragScrollbar(double y, int button) {
        return button == 0 && isOpen(Kind.MACHINES) && machineScroll.drag(y);
    }

    void releaseScrollbar() { machineScroll.endDrag(); }

    boolean scroll(View view, double x, double y, double delta) {
        if (!isOpen(Kind.MACHINES)) return false;
        Rect b = machinesBounds(view);
        if (!b.contains(x, y)) return false;
        updateMachineExtent(machineListWell(b), view);
        cursor = -1;
        part = MachinePart.CARD;
        machineScroll.wheel(delta, MACHINE_ROW_PITCH);
        return true;
    }

    @Nullable Rect bounds(View view) {
        return switch (open) {
            case QUANTITY -> quantityBounds(view);
            case SOURCES -> sourcesBounds(view);
            case MACHINES -> machinesBounds(view);
            case NONE -> null;
        };
    }

    boolean click(View view, Font font, double x, double y, int button) {
        Rect b = bounds(view);
        if (b == null) return false;
        cursor = -1;
        part = MachinePart.CARD;
        if (!b.contains(x, y)) {
            Rect trigger = view.anchor();
            close();
            return (trigger != null && trigger.contains(x, y)) || view.workspace().footer().contains(x, y);
        }
        if (open == Kind.QUANTITY && (button == 0 || button == 1)) {
            for (int i = 0; i < QUANTITY_OFFSETS.length; i++) {
                if (!quantityCellRect(b, i).contains(x, y)) continue;
                if (button == 0) activate(view, i, part);
                else if (QUANTITY_OFFSETS[i] > 0) {
                    actions.adjustQuantity().accept(-QUANTITY_OFFSETS[i]);
                    close();
                }
                return true;
            }
        } else if (button == 0 && open == Kind.SOURCES) {
            for (Source s : SOURCES) {
                if (sourceRow(b, s).contains(x, y)) { activate(view, s.ordinal(), part); return true; }
            }
            if (networkButton(b).contains(x, y)) activate(view, SOURCES.length, part);
        } else if (button == 0 && open == Kind.MACHINES) {
            clickMachines(view, font, b, x, y);
        }
        return true;
    }

    private void activate(View view, int index, MachinePart target) {
        switch (open) {
            case QUANTITY -> {
                close();
                actions.adjustQuantity().accept(QUANTITY_OFFSETS[index]);
            }
            case SOURCES -> {
                if (index < SOURCES.length) actions.toggleSource().accept(SOURCES[index]);
                else if (view.multipleNetworks()) actions.cycleStorage().run();
            }
            case MACHINES -> activateMachine(view, index, target);
            case NONE -> {}
        }
    }

    private static boolean canOpenTarget(View view) {
        return view.canOpenMachine() && !view.calculating();
    }

    private boolean canOpenCandidate(View view, int index) {
        return !view.calculating() && openCandidate != null && supportsGui.test(view.candidates().get(index));
    }

    static int modeCandidate(List<MachineCandidateView> candidates, MachineSelectionMode mode, int selected) {
        if (mode == MachineSelectionMode.AUTO) return selected;
        if (selected >= 0 && selected < candidates.size()) {
            // 显式选中的机器不可用时，不能把「仅使用」悄悄切到另一台。
            return mode == MachineSelectionMode.EXCLUSIVE && !ready(candidates.get(selected)) ? -1 : selected;
        }
        for (int i = 0; i < candidates.size(); i++) {
            if (ready(candidates.get(i))) return i;
        }
        return -1;
    }

    private static boolean ready(MachineCandidateView candidate) {
        return candidate.state() == MachineCandidateView.State.READY;
    }

    private void recheck(View view) {
        if (recheck == null || view.calculating()) return;
        cursor = -1;
        part = MachinePart.CARD;
        recheck.run();
    }

    private void activateMachine(View view, int index, MachinePart target) {
        if (view.calculating()) return;
        if (index == 0) {
            if (canOpenTarget(view)) { close(); actions.openMachine().run(); }
        } else if (index < FIRST_MACHINE) {
            MachineSelectionMode mode = MODES[index - 1];
            int chosen = modeCandidate(view.candidates(), mode, view.selectedMachine());
            if (mode == MachineSelectionMode.AUTO || chosen >= 0) actions.selectMachine().accept(mode, chosen);
        } else if (index - FIRST_MACHINE < view.candidates().size()) {
            int candidate = index - FIRST_MACHINE;
            if (target == MachinePart.OPEN) {
                if (canOpenCandidate(view, candidate)) {
                    close();
                    openCandidate.accept(view.candidates().get(candidate));
                }
                return;
            }
            boolean exclusive = target == MachinePart.ONLY
                    || target == MachinePart.CARD && view.machineMode() == MachineSelectionMode.EXCLUSIVE;
            if (exclusive && !ready(view.candidates().get(candidate))) return;
            actions.selectMachine().accept(exclusive ? MachineSelectionMode.EXCLUSIVE : MachineSelectionMode.PREFERRED, candidate);
        }
    }

    private void clickMachines(View view, Font font, Rect b, double x, double y) {
        Rect openRect = machineOpenButton(b, font, Component.translatable("rsi.plan.open_machine").getString());
        if (openRect.contains(x, y)) {
            activateMachine(view, 0, part); return;
        }
        if (recheck != null && machineRecheckButton(openRect).contains(x, y)) {
            recheck(view); return;
        }
        for (MachineSelectionMode mode : MODES) {
            if (machineModeButton(b, mode).contains(x, y)) {
                activateMachine(view, mode.ordinal() + 1, part); return;
            }
        }
        Rect list = machineListWell(b);
        int top = list.y() + 3;
        if (!list.contains(x, y) || y < top || y >= list.bottom() - 3) return;
        updateMachineExtent(list, view);
        int height = list.height() - 6;
        if (machineScroll.beginDrag(new UiRect(list.right() - 7, top, 7, height),
                machineScroll.thumbHeight(height, 12), x, y)) {
            cursor = -1;
            return;
        }
        int idx = ((int) y - top + machineScroll.offset()) / MACHINE_ROW_PITCH;
        if (idx >= view.candidates().size()) return;
        Rect card = machineRow(list, idx);
        if (!card.contains(x, y)) return;
        Rect firstAction = machineAction(card, MachinePart.PREFER);
        if (x >= firstAction.x() && y >= firstAction.y()) {
            for (MachinePart target : ROW_ACTIONS) {
                if (machineAction(card, target).contains(x, y)) {
                    activateMachine(view, FIRST_MACHINE + idx, target);
                    break;
                }
            }
            return;
        }
        activateMachine(view, FIRST_MACHINE + idx, MachinePart.CARD);
    }

    private void updateMachineExtent(Rect list, View view) {
        int count = view.candidates().size();
        int visible = Math.max(1, list.height() - 6);
        machineScroll.setExtent(count == 0 ? 0 : count * MACHINE_ROW_PITCH - 3, visible);
        if (revealMachine) {
            revealMachine = false;
            if (view.machineMode() != MachineSelectionMode.AUTO && view.selectedMachine() >= 0 && view.selectedMachine() < count)
                machineScroll.ensureVisible(view.selectedMachine() * MACHINE_ROW_PITCH, MACHINE_ROW_HEIGHT, visible);
        }
    }

    private Rect machineRow(Rect list, int index) {
        return new Rect(list.x() + 4, list.y() + 3 + index * MACHINE_ROW_PITCH - machineScroll.offset(),
                list.width() - (machineScroll.canScroll() ? 11 : 8), MACHINE_ROW_HEIGHT);
    }

    private static Rect machineAction(Rect card, MachinePart target) {
        int right = card.right() - 4;
        return new Rect(right - (PARTS.length - target.ordinal()) * 40 + 2, card.bottom() - 19, 38, 16);
    }

    private static Rect sourceRow(Rect m, Source s) { return new Rect(m.x() + 6, m.y() + 23 + s.ordinal() * 21, m.width() - 12, 18); }
    private static Rect networkButton(Rect m) { return new Rect(m.x() + 6, m.y() + 91, m.width() - 12, 20); }
    private static Rect machineOpenButton(Rect pop, Font f, String t) {
        int w = Math.min(88, Math.max(46, f.width(t) + 10));
        return new Rect(pop.right() - 6 - w, pop.y() + 5, w, 18);
    }
    private static Rect machineRecheckButton(Rect openButton) {
        return new Rect(openButton.x() - 51, openButton.y(), 48, openButton.height());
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
        int c = 0; for (Source src : SOURCES) if (s.includes(src)) c++; return c;
    }

    // ── Shared Popover Geometry & Frame Chrome ──────────────────

    private static Rect anchoredPopover(PlanWorkspaceLayout ws, @Nullable Rect anchor, int w, int h) {
        Rect f = ws.frame();
        int left = f.x() + 4, right = f.right() - 4;
        int top = ws.header().bottom() + 4, bottom = f.bottom() - 4;
        w = Math.min(w, right - left);
        h = Math.min(h, bottom - top);
        if (anchor == null) return new Rect(right - w, top, w, h);
        int x = Math.max(left, Math.min(right - w, anchor.right() - w));
        if (anchor.bottom() + 4 + h <= bottom) return new Rect(x, anchor.bottom() + 4, w, h);
        if (anchor.y() - 4 - h >= top) return new Rect(x, anchor.y() - 4 - h, w, h);
        int y = Math.max(top, Math.min(bottom - h, anchor.y() + (anchor.height() - h) / 2));
        if (anchor.x() - 4 - w >= left) return new Rect(anchor.x() - 4 - w, y, w, h);
        // GUI 缩放最大时，长列表可能需要覆盖触发按钮。
        return new Rect(x, y, w, h);
    }

    private static void drawPopoverPanel(GuiGraphics g, Rect r, @Nullable Rect anchor) {
        PlanUiDraw.dropShadow(g, r.x(), r.y(), r.width(), r.height(), 3);
        PlanWorkspaceChrome.panel(g, r, Color.PANEL, Color.ACTIVE_BORDER);
        if (anchor == null) return;
        if (r.right() <= anchor.x()) {
            int cy = Math.max(r.y() + 10, Math.min(r.bottom() - 10, anchor.y() + anchor.height() / 2));
            PlanUiDraw.popoverCaretRight(g, r.right() - 1, cy, Color.PANEL.value(), Color.ACTIVE_BORDER.value());
        } else if (r.y() >= anchor.bottom() || r.bottom() <= anchor.y()) {
            int cx = Math.max(r.x() + 8, Math.min(r.right() - 8, anchor.x() + anchor.width() / 2));
            boolean below = r.y() >= anchor.bottom();
            PlanUiDraw.popoverCaretVertical(g, cx, below ? r.y() : r.bottom() - 1, below, Color.PANEL.value(), Color.ACTIVE_BORDER.value());
        }
    }

    private Rect quantityBounds(View view) {
        int w = view.anchor() != null ? Math.max(168, view.anchor().width()) : 168;
        return anchoredPopover(view.workspace(), view.anchor(), w, 52);
    }

    private Rect sourcesBounds(View view) {
        int desiredW = view.anchor() != null ? Math.max(176, view.anchor().width() + 28) : 184;
        return anchoredPopover(view.workspace(), view.anchor(), desiredW, view.multipleNetworks() ? 116 : 88);
    }

    private Rect machinesBounds(View view) {
        PlanWorkspaceLayout layout = view.workspace();
        int usable = layout.frame().bottom() - layout.header().bottom() - 8;
        int rows = Math.min(view.candidates().size(), Math.max(1, Math.min(6, (usable - 60) / MACHINE_ROW_PITCH)));
        int w = Math.min(350, Math.max(288, layout.frame().width() / 3));
        return anchoredPopover(layout, view.anchor(), w, Math.max(88, 60 + rows * MACHINE_ROW_PITCH));
    }

    private static Rect quantityCellRect(Rect pop, int index) {
        int col = index % 4, row = index / 4, availW = pop.width() - 19, base = availW / 4, extra = availW - base * 4;
        return new Rect(pop.x() + 5 + col * (base + 3) + Math.min(col, extra), pop.y() + 6 + row * 22, base + (col < extra ? 1 : 0), 18);
    }

    private void renderQuantity(GuiGraphics g, View view, Font font, int mx, int my) {
        Rect r = quantityBounds(view);
        PlanGraphics.renderLayer(g, 600, () -> {
            drawPopoverPanel(g, r, view.anchor());
            for (int i = 0; i < QUANTITY_LABELS.length; i++) {
                Rect br = quantityCellRect(r, i);
                boolean hov = br.contains(mx, my);
                PlanUiDraw.bevelButton(g, br.x(), br.y(), br.width(), br.height(),
                        hov ? Color.HOVER.value() : Color.BUTTON.value(), hov ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
                g.drawString(font, QUANTITY_LABELS[i], br.x() + (br.width() - font.width(QUANTITY_LABELS[i])) / 2,
                        PlanUiDraw.textCenterY(font, br.y(), br.height()), Color.TEXT.value(), false);
                focusRing(g, br, i);
            }
        });
    }

    private void renderSources(GuiGraphics g, View view, Font font, int mx, int my, PlanWorkspaceChrome chrome, String dest) {
        Rect menu = sourcesBounds(view);
        PlanGraphics.renderLayer(g, 600, () -> {
            drawPopoverPanel(g, menu, view.anchor());
            chrome.label(g, I18n.get("rsi.plan.sources.label") + " (" + countEnabledSources(view.sources()) + "/" + SOURCES.length + ")",
                    menu.x() + 7, PlanUiDraw.textCenterY(font, menu.y() + 2, 16), menu.width() - 14, Color.ACCENT);
            g.fill(menu.x() + 6, menu.y() + 19, menu.right() - 6, menu.y() + 20, Color.BORDER.value());
            for (Source src : SOURCES) {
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
                focusRing(g, row, src.ordinal());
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
                focusRing(g, nb, SOURCES.length);
                if (hov) tooltip = PlanTooltips.of(PlanTooltips.title("rsi.plan.tooltip.cycle_network_title"),
                        PlanTooltips.body("rsi.plan.tooltip.cycle_network_body", dest), PlanTooltips.hint("rsi.plan.tooltip.cycle_network"));
            }
        });
    }

    private void focusRing(GuiGraphics g, Rect r, int index) {
        if (index == cursor) UiDraw.outline(g, r.x(), r.y(), r.width(), r.height(), Color.ACCENT.value());
    }

    private static List<Component> openTooltip(boolean available) {
        return available ? PlanTooltips.action("rsi.plan.tooltip.open_machine_title", "rsi.plan.tooltip.open_machine_body")
                : PlanTooltips.of(PlanTooltips.title(ChatFormatting.GOLD, "rsi.plan.tooltip.machine_no_gui_title"),
                        PlanTooltips.body("rsi.plan.tooltip.machine_no_gui"));
    }

    private void renderMachines(GuiGraphics g, View view, Font font, int mx, int my, PlanWorkspaceChrome chrome) {
        Rect pop = machinesBounds(view);
        PlanGraphics.renderLayer(g, 600, () -> {
            drawPopoverPanel(g, pop, view.anchor());
            String openText = Component.translatable("rsi.plan.open_machine").getString();
            Rect openRect = machineOpenButton(pop, font, openText);
            int headingRight = openRect.x();
            if (recheck != null) {
                Rect check = machineRecheckButton(openRect);
                headingRight = check.x();
                machineButton(g, font, check, chrome.fit(I18n.get("rsi.plan.details.recheck_short"), check.width() - 4),
                        false, !view.calculating(), check.contains(mx, my));
                if (check.contains(mx, my)) tooltip = PlanTooltips.of(PlanTooltips.title("rsi.plan.tooltip.recheck_title"),
                        PlanTooltips.body("rsi.plan.tooltip.recheck"), Component.literal("F5").withStyle(PlanTooltips.HINT_STYLE));
            }
            String heading = I18n.get("rsi.plan.workspace.machines") + " (" + countReadyMachines(view.candidates()) + "/" + view.candidates().size() + ")";
            if (view.calculating()) heading = I18n.get("rsi.plan.workspace.status_recalc");
            chrome.label(g, heading, pop.x() + 7, PlanUiDraw.textCenterY(font, pop.y() + 5, 18), headingRight - pop.x() - 11, Color.TEXT);
            boolean canOpen = canOpenTarget(view);
            machineButton(g, font, openRect, chrome.fit(openText, openRect.width() - 6), false, canOpen, openRect.contains(mx, my));
            focusRing(g, openRect, 0);
            if (openRect.contains(mx, my)) tooltip = openTooltip(canOpen);

            PlanUiDraw.well(g, pop.x() + 6, pop.y() + 27, pop.width() - 12, 20);
            for (MachineSelectionMode mode : MODES) {
                Rect mr = machineModeButton(pop, mode);
                boolean active = view.machineMode() == mode, hover = mr.contains(mx, my);
                String key = "rsi.machine_candidate." + mode.name().toLowerCase(Locale.ROOT);
                boolean enabled = !view.calculating() && (mode == MachineSelectionMode.AUTO
                        || modeCandidate(view.candidates(), mode, view.selectedMachine()) >= 0);
                machineButton(g, font, mr, chrome.fit(I18n.get(key), mr.width() - 4), active, enabled, hover);
                focusRing(g, mr, mode.ordinal() + 1);
                if (hover) tooltip = PlanTooltips.action(key, key + ".tip");
            }

            Rect list = machineListWell(pop);
            PlanUiDraw.well(g, list.x(), list.y(), list.width(), list.height());
            int top = list.y() + 3, bottom = list.bottom() - 3, listH = bottom - top;
            updateMachineExtent(list, view);
            g.enableScissor(list.x() + 2, top, list.right() - 2, bottom);
            try {
                if (view.candidates().isEmpty()) {
                    chrome.label(g, I18n.get("rsi.plan.workspace.no_machines"), list.x() + 7,
                            PlanUiDraw.textCenterY(font, top, Math.min(24, listH)), list.width() - 14, Color.MUTED);
                } else {
                    int end = machineScroll.lastVisibleRow(MACHINE_ROW_PITCH, listH, view.candidates().size());
                    for (int i = machineScroll.firstVisibleRow(MACHINE_ROW_PITCH); i < end; i++)
                        renderMachine(g, view, font, chrome, i, machineRow(list, i), mx, my >= top && my < bottom ? my : -1);
                }
            } finally { g.disableScissor(); }
            UiDraw.scrollbar(g, machineScroll, list.right() - 5, top, listH, 3, 12, Color.SURFACE.value(), Color.ACCENT.value());
        });
    }

    private static void machineButton(GuiGraphics g, Font font, Rect bounds, String text, boolean selected, boolean enabled, boolean hover) {
        Color fill = selected ? Color.SELECTED : enabled && hover ? Color.HOVER : Color.BUTTON;
        Color edge = enabled && (selected || hover) ? Color.ACTIVE_BORDER : Color.BORDER;
        PlanUiDraw.bevelButton(g, bounds.x(), bounds.y(), bounds.width(), bounds.height(), fill.value(), edge.value(), selected);
        g.drawString(font, text, bounds.x() + (bounds.width() - font.width(text)) / 2,
                PlanUiDraw.textCenterY(font, bounds.y(), bounds.height()),
                (!enabled ? Color.DISABLED : selected ? Color.ACCENT : Color.TEXT).value(), false);
    }

    private void renderMachine(GuiGraphics g, View view, Font font, PlanWorkspaceChrome chrome, int index,
                               Rect card, int mx, int my) {
        MachineCandidateView candidate = view.candidates().get(index);
        boolean selected = view.machineMode() != MachineSelectionMode.AUTO && view.selectedMachine() == index;
        boolean hovered = card.contains(mx, my);
        Color state = switch (candidate.state()) {
            case READY -> Color.READY;
            case TEMPORARY -> Color.WARNING;
            case INCOMPATIBLE -> Color.ERROR;
        };
        PlanUiDraw.card(g, card.x(), card.y(), card.width(), card.height(),
                selected ? Color.SELECTED.value() : hovered ? Color.HOVER.value() : Color.SURFACE.value(),
                selected ? Color.ACCENT.value() : Color.BORDER.value(), state.value());
        if (part == MachinePart.CARD) focusRing(g, card, FIRST_MACHINE + index);
        var icon = candidate.icon();
        int tx = card.x() + 6;
        if (!icon.isEmpty()) {
            int sy = card.y() + (MACHINE_ROW_HEIGHT - 20) / 2;
            PlanUiDraw.slot(g, card.x() + 5, sy, 20, 20);
            FluidTokenRenderer.render(g, icon, card.x() + 7, sy + 2);
            tx = card.x() + 29;
        }
        String name = icon.isEmpty() ? I18n.get("rsi.plan.details.machine", index + 1) : icon.getHoverName().getString();
        String status = candidate.status().getString();
        String coords = candidate.x() + ", " + candidate.y() + ", " + candidate.z();
        int statusW = Math.min(font.width(status), card.width() / 2);
        int statusX = card.right() - statusW - 5;
        int locationW = machineAction(card, MachinePart.PREFER).x() - tx - 4;
        chrome.label(g, name, tx, card.y() + 3, statusX - tx - 4, Color.TEXT);
        chrome.label(g, status, statusX, card.y() + 3, statusW, state);
        chrome.label(g, coords, tx, card.y() + 13, locationW, Color.TEXT);
        Component dimension = displayDimension(candidate.dimension());
        chrome.label(g, dimension.getString(), tx, card.y() + 23, locationW, Color.MUTED);
        if (hovered) {
            ChatFormatting color = switch (candidate.state()) {
                case READY -> ChatFormatting.GREEN;
                case TEMPORARY -> ChatFormatting.GOLD;
                case INCOMPATIBLE -> ChatFormatting.RED;
            };
            tooltip = PlanTooltips.of(PlanTooltips.titleText(color, name),
                    PlanTooltips.body("rsi.plan.tooltip.machine_card_body",
                            coords + " (" + dimension.getString() + ")", candidate.status()),
                    PlanTooltips.hint("rsi.plan.tooltip.machine_card_hint"));
        }

        for (MachinePart target : ROW_ACTIONS) {
            Rect br = machineAction(card, target);
            boolean hover = hovered && br.contains(mx, my);
            boolean open = target == MachinePart.OPEN;
            boolean enabled = open ? canOpenCandidate(view, index)
                    : !view.calculating() && (target != MachinePart.ONLY || ready(candidate));
            boolean active = selected && !open && (target == MachinePart.ONLY) == (view.machineMode() == MachineSelectionMode.EXCLUSIVE);
            String key = switch (target) {
                case PREFER -> "rsi.machine_candidate.preferred";
                case ONLY -> "rsi.machine_candidate.exclusive";
                case OPEN -> "rsi.plan.workspace.open_short";
                default -> throw new IllegalStateException();
            };
            machineButton(g, font, br, chrome.fit(I18n.get(key), br.width() - 4), active, enabled, hover);
            if (part == target) focusRing(g, br, FIRST_MACHINE + index);
            if (hover) tooltip = open ? openTooltip(enabled) : PlanTooltips.action(key, key + ".tip");
        }
    }
}

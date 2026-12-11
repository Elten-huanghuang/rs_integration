package com.huanghuang.rsintegration.crafting.plan.client;
import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;

import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection.Source;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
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

/** 计划右栏的数量、来源与机器弹层，统一处理呈现、命中和关闭顺序。 */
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
    private static final int MACHINE_ROW_HEIGHT = 34;
    private static final int MACHINE_ROW_PITCH = MACHINE_ROW_HEIGHT + 3;

    private final Actions actions;
    private Kind open = Kind.NONE;
    private int machinesPopoverScroll;
    private List<Component> tooltip = List.of();

    PlanPopovers(Actions actions) {
        this.actions = actions;
    }

    boolean isOpen() {
        return open != Kind.NONE;
    }

    boolean isOpen(Kind kind) {
        return open == kind;
    }

    void close() {
        open = Kind.NONE;
    }

    void toggle(Kind target, @Nullable EditBox search, @Nullable PlanTreeSearchPanel treeSearch,
                Runnable unfocusQuantity) {
        if (isOpen(target)) {
            close();
            return;
        }
        open = target;
        if (search != null) search.setFocused(false);
        if (treeSearch != null) treeSearch.close();
        unfocusQuantity.run();
    }

    boolean keyPressed(int keyCode) {
        if (keyCode != GLFW.GLFW_KEY_ESCAPE || !isOpen()) return false;
        close();
        return true;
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

    List<Component> render(GuiGraphics g, View view, PlanWorkspaceChrome chrome, Font font,
                           int mouseX, int mouseY, String destination) {
        tooltip = List.of();
        renderBackdrop(g, view.workspace());
        switch (open) {
            case QUANTITY -> renderQuantity(g, view, font, mouseX, mouseY);
            case SOURCES -> renderSources(g, view, font, mouseX, mouseY, chrome, destination);
            case MACHINES -> renderMachines(g, view, font, mouseX, mouseY, chrome);
            case NONE -> { }
        }
        return tooltip;
    }

    boolean scroll(View view, double x, double y, double delta) {
        if (!isOpen(Kind.MACHINES)) return false;
        Rect bounds = machinesBounds(view);
        if (!bounds.contains(x, y)) return false;
        int maxScroll = maxMachineScroll(machineListWell(bounds), view.candidates().size());
        machinesPopoverScroll = Math.max(0, Math.min(maxScroll,
                machinesPopoverScroll - (int) (delta * MACHINE_ROW_PITCH)));
        return true;
    }

    boolean click(View view, Font font, double x, double y, int button) {
        Rect bounds = switch (open) {
            case QUANTITY -> quantityBounds(view);
            case SOURCES -> sourcesBounds(view);
            case MACHINES -> machinesBounds(view);
            case NONE -> null;
        };
        if (bounds == null) return false;
        if (!bounds.contains(x, y)) {
            Rect trigger = view.anchor();
            if (open == Kind.QUANTITY && trigger != null) {
                trigger = new Rect(trigger.right() - 16, trigger.y(), 16, trigger.height());
            }
            close();
            // 点原触发按钮只关闭；点其他位置仍交给下面的控件处理。
            return trigger != null && trigger.contains(x, y);
        }
        if (button == 0) {
            switch (open) {
                case QUANTITY -> clickQuantity(bounds, x, y);
                case SOURCES -> clickSources(view, bounds, x, y);
                case MACHINES -> clickMachines(view, font, bounds, x, y);
                case NONE -> { }
            }
        }
        return true;
    }

    private void clickQuantity(Rect bounds, double x, double y) {
        for (int i = 0; i < QUANTITY_OFFSETS.length; i++) {
            if (quantityCellRect(bounds, i).contains(x, y)) {
                actions.adjustQuantity().accept(QUANTITY_OFFSETS[i]);
                close();
                return;
            }
        }
    }

    private void clickSources(View view, Rect bounds, double x, double y) {
        for (Source source : Source.values()) {
            if (sourceRow(bounds, source).contains(x, y)) {
                actions.toggleSource().accept(source);
                return;
            }
        }
        if (view.multipleNetworks() && networkButton(bounds).contains(x, y)) actions.cycleStorage().run();
    }

    private void clickMachines(View view, Font font, Rect bounds, double x, double y) {
        String openText = Component.translatable("rsi.plan.open_machine").getString();
        if (machineOpenButton(bounds, font, openText).contains(x, y) && view.canOpenMachine()) {
            close();
            actions.openMachine().run();
            return;
        }
        if (view.calculating()) return;
        for (MachineSelectionMode mode : MachineSelectionMode.values()) {
            if (machineModeButton(bounds, mode).contains(x, y)) {
                int selected = view.selectedMachine();
                if (mode != MachineSelectionMode.AUTO && selected < 0) {
                    for (int i = 0; i < view.candidates().size(); i++) {
                        if (view.candidates().get(i).state() == MachineCandidateView.State.READY) {
                            selected = i;
                            break;
                        }
                    }
                }
                actions.selectMachine().accept(mode, selected);
                return;
            }
        }
        Rect list = machineListWell(bounds);
        int listTop = list.y() + 3;
        if (y >= listTop && y < list.bottom() - 3) {
            int scroll = Math.min(machinesPopoverScroll, maxMachineScroll(list, view.candidates().size()));
            int index = ((int) y - listTop + scroll) / MACHINE_ROW_PITCH;
            if (index < view.candidates().size()) {
                var mode = view.machineMode() == MachineSelectionMode.AUTO ? MachineSelectionMode.PREFERRED : view.machineMode();
                actions.selectMachine().accept(mode, index);
            }
        }
    }

    private static Rect sourceRow(Rect menu, Source source) {
        return new Rect(menu.x() + 6, menu.y() + 23 + source.ordinal() * 21, menu.width() - 12, 18);
    }

    private static Rect networkButton(Rect menu) {
        return new Rect(menu.x() + 6, menu.y() + 91, menu.width() - 12, 20);
    }

    private static Rect machineOpenButton(Rect pop, Font font, String text) {
        int width = Math.min(72, Math.max(46, font.width(text) + 10));
        return new Rect(pop.right() - 6 - width, pop.y() + 5, width, 18);
    }

    private static Rect machineModeButton(Rect pop, MachineSelectionMode mode) {
        int index = mode.ordinal();
        int width = (pop.width() - 20) / 3;
        int x = pop.x() + 8 + index * (width + 2);
        return new Rect(x, pop.y() + 28, index == 2 ? pop.right() - 8 - x : width, 18);
    }

    private static Rect machineListWell(Rect pop) {
        int top = pop.y() + 51;
        return new Rect(pop.x() + 6, top, pop.width() - 12, Math.max(20, pop.bottom() - 6 - top));
    }

    private static int maxMachineScroll(Rect list, int count) {
        int contentHeight = count == 0 ? 0 : count * MACHINE_ROW_PITCH - 3;
        return Math.max(0, contentHeight - Math.max(1, list.height() - 6));
    }

    static int countReadyMachines(List<MachineCandidateView> candidates) {
        int count = 0;
        for (MachineCandidateView candidate : candidates) {
            if (candidate.state() == MachineCandidateView.State.READY) count++;
        }
        return count;
    }

    static int countEnabledSources(MaterialSourceSelection sources) {
        int count = 0;
        for (Source source : Source.values()) if (sources.includes(source)) count++;
        return count;
    }

    private static Component workspaceText(String key) {
        return Component.translatable("rsi.plan.workspace." + key);
    }

    private void renderBackdrop(GuiGraphics g, PlanWorkspaceLayout workspace) {
        Rect f = workspace.frame();
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, 590);
        try {
            g.fill(f.x(), f.y(), f.right(), f.bottom(), 0x36060A10);
        } finally {
            g.flush();
            g.pose().popPose();
        }
    }

    private Rect quantityBounds(View view) {
        PlanWorkspaceLayout workspace = view.workspace();
        Rect anchor = view.anchor();
        int w = anchor != null ? Math.max(168, anchor.width()) : 168;
        int h = 52;
        int rawX = anchor != null ? anchor.right() - w : workspace.inspector().right() - workspace.inspectorPadX() - w;
        int x = Math.max(workspace.frame().x() + 4, Math.min(workspace.frame().right() - w - 4, rawX));
        int belowY = anchor != null ? anchor.bottom() + 4 : workspace.inspector().y() + 44;
        int y = (belowY + h <= workspace.frame().bottom() - 4 || anchor == null)
                ? belowY : Math.max(workspace.header().bottom() + 4, anchor.y() - h - 4);
        return new Rect(x, y, w, h);
    }

    private static Rect quantityCellRect(Rect pop, int index) {
        int padX = 5, padY = 6, gapX = 3, gapY = 4;
        int col = index % 4;
        int row = index / 4;
        int availW = pop.width() - padX * 2 - gapX * 3;
        int baseW = availW / 4;
        int extra = availW - baseW * 4;
        int bx = pop.x() + padX + col * (baseW + gapX) + Math.min(col, extra);
        int bw = baseW + (col < extra ? 1 : 0);
        int by = pop.y() + padY + row * (18 + gapY);
        return new Rect(bx, by, bw, 18);
    }

    private void renderQuantity(GuiGraphics g, View view, Font font, int mouseX, int mouseY) {
        Rect r = quantityBounds(view);
        Rect anchor = view.anchor();
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, 600);
        try {
            PlanUiDraw.dropShadow(g, r.x(), r.y(), r.width(), r.height(), 3);
            PlanWorkspaceChrome.panel(g, r, Color.PANEL, Color.ACTIVE_BORDER);
            if (anchor != null) {
                int caretX = Math.max(r.x() + 8, Math.min(r.right() - 8, anchor.right() - 8));
                boolean below = r.y() >= anchor.bottom();
                PlanUiDraw.popoverCaretVertical(g, caretX, below ? r.y() : r.bottom() - 1, below,
                        Color.PANEL.value(), Color.ACTIVE_BORDER.value());
            }
            for (int i = 0; i < QUANTITY_LABELS.length; i++) {
                Rect br = quantityCellRect(r, i);
                boolean hover = br.contains(mouseX, mouseY);
                PlanUiDraw.bevelButton(g, br.x(), br.y(), br.width(), br.height(),
                        hover ? Color.HOVER.value() : Color.BUTTON.value(),
                        hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
                g.drawString(font, QUANTITY_LABELS[i], br.x() + (br.width() - font.width(QUANTITY_LABELS[i])) / 2,
                        PlanUiDraw.textCenterY(font, br.y(), br.height()), Color.TEXT.value(), false);
            }
        } finally {
            g.flush();
            g.pose().popPose();
        }
    }

    private Rect sourcesBounds(View view) {
        PlanWorkspaceLayout workspace = view.workspace();
        Rect anchor = view.anchor();
        int desiredW = anchor != null ? Math.max(176, anchor.width() + 28) : 184;
        int w = Math.min(desiredW, Math.max(140, workspace.frame().width() - 16));
        int h = view.multipleNetworks() ? 116 : 88;
        if (anchor != null) {
            int x = Math.max(workspace.frame().x() + 4, Math.min(workspace.frame().right() - w - 4, anchor.right() - w));
            if (anchor.bottom() + 4 + h <= workspace.frame().bottom() - 4) {
                return new Rect(x, anchor.bottom() + 4, w, h);
            }
            if (anchor.y() - 4 - h >= workspace.header().bottom() + 4) {
                return new Rect(x, anchor.y() - 4 - h, w, h);
            }
        }
        int x = Math.max(workspace.frame().x() + 4, workspace.inspector().x() - w - 6);
        int rawY = anchor != null ? anchor.y() - 4 : workspace.inspector().y() + 92;
        int y = Math.max(workspace.header().bottom() + 4, Math.min(workspace.frame().bottom() - h - 4, rawY));
        return new Rect(x, y, w, h);
    }

    private void renderSources(GuiGraphics g, View view, Font font, int mouseX, int mouseY, PlanWorkspaceChrome chrome, String destination) {
        Rect menu = sourcesBounds(view);
        Rect anchor = view.anchor();
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, 600);
        try {
            PlanUiDraw.dropShadow(g, menu.x(), menu.y(), menu.width(), menu.height(), 3);
            PlanWorkspaceChrome.panel(g, menu, Color.PANEL, Color.ACTIVE_BORDER);
            if (anchor != null) {
                if (menu.right() <= view.workspace().inspector().x()) {
                    int cy = Math.max(menu.y() + 10, Math.min(menu.bottom() - 10, anchor.y() + anchor.height() / 2));
                    PlanUiDraw.popoverCaretRight(g, menu.right() - 1, cy, Color.PANEL.value(), Color.ACTIVE_BORDER.value());
                } else {
                    int cx = Math.max(menu.x() + 10, Math.min(menu.right() - 10, anchor.x() + anchor.width() / 2));
                    boolean below = menu.y() >= anchor.bottom();
                    PlanUiDraw.popoverCaretVertical(g, cx, below ? menu.y() : menu.bottom() - 1, below,
                            Color.PANEL.value(), Color.ACTIVE_BORDER.value());
                }
            }
            chrome.label(g, I18n.get("rsi.plan.sources.label") + " (" + countEnabledSources(view.sources()) + "/3)",
                    menu.x() + 7, PlanUiDraw.textCenterY(font, menu.y() + 2, 16), menu.width() - 14, Color.ACCENT);
            g.fill(menu.x() + 6, menu.y() + 19, menu.right() - 6, menu.y() + 20, Color.BORDER.value());
            for (Source source : Source.values()) {
                boolean selected = view.sources().includes(source);
                Rect row = sourceRow(menu, source);
                boolean hover = row.contains(mouseX, mouseY);
                PlanUiDraw.bevelButton(g, row.x(), row.y(), row.width(), row.height(),
                        selected ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.BUTTON.value(),
                        selected || hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), selected);
                int checkY = row.y() + (row.height() - 8) / 2;
                g.fill(row.x() + 5, checkY, row.x() + 13, checkY + 8, Color.BORDER.value());
                g.fill(row.x() + 6, checkY + 1, row.x() + 12, checkY + 7, Color.BACKGROUND.value());
                if (selected) {
                    g.fill(row.x() + 7, checkY + 3, row.x() + 8, checkY + 6, Color.ACCENT.value());
                    g.fill(row.x() + 8, checkY + 2, row.x() + 11, checkY + 4, Color.ACCENT.value());
                }
                String key = "rsi.plan.sources." + source.name().toLowerCase(Locale.ROOT);
                chrome.label(g, I18n.get(key), row.x() + 18, PlanUiDraw.textCenterY(font, row.y(), row.height()),
                        row.width() - 22, Color.TEXT);
                if (hover) {
                    String descKey = switch (source) {
                        case INVENTORY -> "rsi.plan.tooltip.source_inventory_desc";
                        case STORAGE_NETWORK -> "rsi.plan.tooltip.source_storage_desc";
                        case BACKPACKS -> "rsi.plan.tooltip.source_backpacks_desc";
                    };
                    tooltip = PlanTooltips.action(key, descKey, "rsi.plan.tooltip.source_toggle_hint");
                }
            }
            if (view.multipleNetworks()) {
                int divY = menu.y() + 87;
                g.fill(menu.x() + 6, divY, menu.right() - 6, divY + 1, Color.BORDER.value());
                Rect netBtn = networkButton(menu);
                boolean hover = netBtn.contains(mouseX, mouseY);
                PlanUiDraw.bevelButton(g, netBtn.x(), netBtn.y(), netBtn.width(), netBtn.height(),
                        hover ? Color.HOVER.value() : Color.SURFACE.value(),
                        hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
                chrome.label(g, destination + " ↔", netBtn.x() + 6,
                        PlanUiDraw.textCenterY(font, netBtn.y(), netBtn.height()), netBtn.width() - 12, Color.ACCENT);
                if (hover) {
                    tooltip = PlanTooltips.of(
                            PlanTooltips.title("rsi.plan.tooltip.cycle_network_title"),
                            PlanTooltips.body("rsi.plan.tooltip.cycle_network_body", destination),
                            PlanTooltips.hint("rsi.plan.tooltip.cycle_network"));
                }
            }
        } finally {
            g.flush();
            g.pose().popPose();
        }
    }

    private Rect machinesBounds(View view) {
        PlanWorkspaceLayout workspace = view.workspace();
        Rect anchor = view.anchor();
        int count = view.candidates().size();
        int listContentH = count == 0 ? 28 : count * MACHINE_ROW_PITCH + 4;
        int h = Math.min(220, Math.max(88, 56 + listContentH));
        int desiredW = anchor != null ? Math.max(216, anchor.width() + 40) : 224;
        int w = Math.min(desiredW, Math.max(168, workspace.frame().width() - 16));
        if (anchor != null) {
            int x = Math.max(workspace.frame().x() + 4, Math.min(workspace.frame().right() - w - 4, anchor.right() - w));
            if (anchor.bottom() + 4 + h <= workspace.frame().bottom() - 4) {
                return new Rect(x, anchor.bottom() + 4, w, h);
            }
            if (anchor.y() - 4 - h >= workspace.header().bottom() + 4) {
                return new Rect(x, anchor.y() - 4 - h, w, h);
            }
        }
        int x = Math.max(workspace.frame().x() + 4, workspace.inspector().x() - w - 6);
        int rawY = anchor != null ? anchor.y() - 6 : workspace.inspector().y() + 96;
        int y = Math.max(workspace.header().bottom() + 4, Math.min(workspace.frame().bottom() - h - 4, rawY));
        return new Rect(x, y, w, h);
    }

    private void renderMachines(GuiGraphics g, View view, Font font, int mouseX, int mouseY, PlanWorkspaceChrome chrome) {
        Rect pop = machinesBounds(view);
        Rect anchor = view.anchor();
        g.flush();
        g.pose().pushPose();
        g.pose().translate(0, 0, 600);
        try {
            PlanUiDraw.dropShadow(g, pop.x(), pop.y(), pop.width(), pop.height(), 3);
            PlanWorkspaceChrome.panel(g, pop, Color.PANEL, Color.ACTIVE_BORDER);
            if (anchor != null) {
                if (pop.right() <= view.workspace().inspector().x()) {
                    int caretY = Math.max(pop.y() + 12, Math.min(pop.bottom() - 12, anchor.y() + anchor.height() / 2));
                    PlanUiDraw.popoverCaretRight(g, pop.right() - 1, caretY, Color.PANEL.value(), Color.ACTIVE_BORDER.value());
                } else {
                    int cx = Math.max(pop.x() + 10, Math.min(pop.right() - 10, anchor.x() + anchor.width() / 2));
                    boolean below = pop.y() >= anchor.bottom();
                    PlanUiDraw.popoverCaretVertical(g, cx, below ? pop.y() : pop.bottom() - 1, below,
                            Color.PANEL.value(), Color.ACTIVE_BORDER.value());
                }
            }

            // 标题行与远程打开按钮共享 18px 基线
            int hdrY = pop.y() + 5;
            int hdrH = 18;
            boolean canOpenGui = view.canOpenMachine();
            String openText = Component.translatable("rsi.plan.open_machine").getString();
            Rect openRect = machineOpenButton(pop, font, openText);
            chrome.label(g, workspaceText("machines").getString() + " (" + countReadyMachines(view.candidates()) + "/" + view.candidates().size() + ")",
                    pop.x() + 7, PlanUiDraw.textCenterY(font, hdrY, hdrH), openRect.x() - pop.x() - 11, Color.TEXT);
            boolean openHover = canOpenGui && openRect.contains(mouseX, mouseY);
            PlanUiDraw.bevelButton(g, openRect.x(), openRect.y(), openRect.width(), openRect.height(),
                    openHover ? Color.HOVER.value() : Color.BUTTON.value(),
                    canOpenGui ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), false);
            String openLbl = chrome.fit(openText, openRect.width() - 6);
            g.drawString(font, openLbl, openRect.x() + (openRect.width() - font.width(openLbl)) / 2,
                    PlanUiDraw.textCenterY(font, openRect.y(), openRect.height()),
                    (canOpenGui ? Color.ACCENT : Color.DISABLED).value(), false);
            if (openRect.contains(mouseX, mouseY)) {
                tooltip = canOpenGui
                        ? PlanTooltips.action("rsi.plan.tooltip.open_machine_title", "rsi.plan.tooltip.open_machine_body")
                        : PlanTooltips.of(
                                PlanTooltips.title(ChatFormatting.GOLD, "rsi.plan.tooltip.machine_no_gui_title"),
                                PlanTooltips.body("rsi.plan.tooltip.machine_no_gui"));
            }

            // 路由策略 3 分段：内凹槽 + AUTO / PREFERRED / EXCLUSIVE
            int segY = pop.y() + 27;
            Rect segWell = new Rect(pop.x() + 6, segY, pop.width() - 12, 20);
            PlanUiDraw.well(g, segWell.x(), segWell.y(), segWell.width(), segWell.height());
            for (MachineSelectionMode mode : MachineSelectionMode.values()) {
                Rect mr = machineModeButton(pop, mode);
                boolean active = view.machineMode() == mode;
                boolean hover = mr.contains(mouseX, mouseY);
                if (active || hover) {
                    PlanUiDraw.bevelButton(g, mr.x(), mr.y(), mr.width(), mr.height(),
                            active ? Color.SELECTED.value() : Color.HOVER.value(),
                            active ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), active);
                }
                String modeKey = "rsi.machine_candidate." + mode.name().toLowerCase(Locale.ROOT);
                String lbl = chrome.fit(Component.translatable(modeKey).getString(), mr.width() - 4);
                g.drawString(font, lbl, mr.x() + (mr.width() - font.width(lbl)) / 2,
                        PlanUiDraw.textCenterY(font, mr.y(), mr.height()),
                        (active ? Color.ACCENT : Color.TEXT).value(), false);
                if (hover) {
                    tooltip = PlanTooltips.action(modeKey, modeKey + ".tip");
                }
            }

            // 候选机器列表（内凹容器 + 滚动条）
            Rect listWell = machineListWell(pop);
            PlanUiDraw.well(g, listWell.x(), listWell.y(), listWell.width(), listWell.height());
            int listTop = listWell.y() + 3;
            int listBottom = listWell.bottom() - 3;
            int listH = Math.max(1, listBottom - listTop);
            List<MachineCandidateView> candidates = view.candidates();
            int rowH = MACHINE_ROW_HEIGHT;
            int maxScroll = maxMachineScroll(listWell, candidates.size());
            machinesPopoverScroll = Math.min(machinesPopoverScroll, maxScroll);
            g.enableScissor(listWell.x() + 2, listTop, listWell.right() - 2, listBottom);
            try {
                if (candidates.isEmpty()) {
                    chrome.label(g, workspaceText("no_machines").getString(), listWell.x() + 7,
                            PlanUiDraw.textCenterY(font, listTop, Math.min(24, listH)), listWell.width() - 14, Color.MUTED);
                } else {
                    int ry = listTop - machinesPopoverScroll;
                    int cardW = listWell.width() - (maxScroll > 0 ? 11 : 8);
                    for (int i = 0; i < candidates.size(); i++) {
                        MachineCandidateView m = candidates.get(i);
                        if (ry + rowH > listTop && ry < listBottom) {
                            Rect cr = new Rect(listWell.x() + 4, ry, cardW, rowH);
                            boolean sel = view.machineMode() != MachineSelectionMode.AUTO && view.selectedMachine() == i;
                            boolean hover = cr.contains(mouseX, mouseY) && mouseY >= listTop && mouseY < listBottom;
                            Color stCol = switch (m.state()) {
                                case READY -> Color.READY;
                                case TEMPORARY -> Color.WARNING;
                                case INCOMPATIBLE -> Color.ERROR;
                            };
                            PlanUiDraw.card(g, cr.x(), cr.y(), cr.width(), cr.height(),
                                    sel ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.SURFACE.value(),
                                    sel ? Color.ACCENT.value() : Color.BORDER.value(), stCol.value());
                            int tx = cr.x() + 6;
                            if (!m.icon().isEmpty()) {
                                int slotY = cr.y() + (rowH - 20) / 2;
                                PlanUiDraw.slot(g, cr.x() + 5, slotY, 20, 20);
                                FluidTokenRenderer.render(g, m.icon(), cr.x() + 7, slotY + 2);
                                tx = cr.x() + 29;
                            }
                            String name = m.icon().isEmpty()
                                    ? Component.translatable("rsi.plan.details.machine", i + 1).getString()
                                    : m.icon().getHoverName().getString();
                            chrome.label(g, name, tx, cr.y() + 4, cr.width() - (tx - cr.x()) - 5, Color.TEXT);
                            chrome.label(g, m.x() + "," + m.y() + "," + m.z() + " · " + m.status().getString(),
                                    tx, cr.y() + 14, cr.width() - (tx - cr.x()) - 5, stCol);
                            chrome.label(g, m.dimension(), tx, cr.y() + 24, cr.width() - (tx - cr.x()) - 5, Color.MUTED);
                            if (hover) {
                                ChatFormatting stateFmt = switch (m.state()) {
                                    case READY -> ChatFormatting.GREEN;
                                    case TEMPORARY -> ChatFormatting.GOLD;
                                    case INCOMPATIBLE -> ChatFormatting.RED;
                                };
                                tooltip = PlanTooltips.of(
                                        PlanTooltips.titleText(stateFmt, name),
                                        PlanTooltips.body("rsi.plan.tooltip.machine_card_body",
                                                m.x() + "," + m.y() + "," + m.z() + " (" + m.dimension() + ")",
                                                m.status()),
                                        PlanTooltips.hint("rsi.plan.tooltip.machine_card_hint"));
                            }
                        }
                        ry += MACHINE_ROW_PITCH;
                    }
                }
            } finally {
                g.disableScissor();
            }
            if (maxScroll > 0 && listH > 12) {
                int trackX = listWell.right() - 4;
                int thumbH = Math.min(listH, Math.max(12, listH * listH / (listH + maxScroll)));
                int thumbY = listTop + (listH - thumbH) * machinesPopoverScroll / maxScroll;
                g.fill(trackX, listTop, trackX + 2, listBottom, Color.SURFACE.value());
                g.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, Color.ACCENT.value());
            }
        } finally {
            g.flush();
            g.pose().popPose();
        }
    }
}

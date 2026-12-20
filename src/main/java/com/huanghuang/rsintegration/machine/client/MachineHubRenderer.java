package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.machine.MachineInteractType;
import com.huanghuang.rsintegration.machine.MachineState;
import com.huanghuang.rsintegration.machine.MachineStatus;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.machine.client.data.MachineStatusCache;
import com.huanghuang.rsintegration.client.ClientTooltipGuard;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;

import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;

/** Docked, draggable terminal. Only visible cards resolve item models. */
public final class MachineHubRenderer {
    private static final int PADDING = 7, CELL_SIZE = 36, SLOT_SIZE = 33, FILTER_H = 16;
    private static final PlanControlIcon[] FILTERS = { PlanControlIcon.GRID, PlanControlIcon.DOWNLOAD,
            PlanControlIcon.CLOCK, PlanControlIcon.CIRCLE_CHECK, PlanControlIcon.STAR_FILLED };

    private static final String[] FILTER_LABELS = {"rsi.control_center.filter.all", "rsi.hub.state.has_output",
            "rsi.monitor.diagnosis.running", "rsi.common.idle", "rsi.common.favorite"};
    private static PlanGraphics batch;

    private MachineHubRenderer() {}

    public static void registerGridOverlay() {
        com.huanghuang.rsintegration.client.input.GuiNavStack.registerGridOverlayRenderer(event -> {
            if (!MachineHub.isVisible()) return;
            if (!(event.getScreen() instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> acs)) return;
            render(event.getGuiGraphics(), acs.getGuiLeft(), acs.getGuiTop(),
                    acs.getXSize(), event.getMouseX(), event.getMouseY());
        });
    }

    public static int render(GuiGraphics g, int gridX, int gridY, int gridW, int mouseX, int mouseY) {
        if (MachineHub.getAllMachines().isEmpty()) return -1;
        if (batch == null || !batch.matches(g, 1, g.guiWidth(), g.guiHeight())) {
            batch = new PlanGraphics(g, 1, g.guiWidth(), g.guiHeight());
        }
        batch.draw(g, layer -> draw(layer, gridX, gridY, gridW, mouseX, mouseY));
        return MachineHub.getHoveredIndex();
    }

    private static int draw(GuiGraphics g, int gridX, int gridY, int gridW, int mouseX, int mouseY) {
        var machines = MachineHub.getMachines();
        var allMachines = MachineHub.getAllMachines();
        if (allMachines.isEmpty()) return -1;

        var font = Minecraft.getInstance().font;
        int sw = Minecraft.getInstance().getWindow().getGuiScaledWidth();
        int sh = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        int totalW = Math.min(242, Math.max(164, Math.max(gridX, sw - gridX - gridW) - 8));
        int visibleGridH = Math.min(9, Math.max(1, (sh - 72) / CELL_SIZE)) * CELL_SIZE - 3;
        int totalH = visibleGridH + 69;
        int x = (sw - gridX - gridW >= totalW + 6 ? gridX + gridW + 4 : gridX - totalW - 4) + MachineHub.getDragOffsetX();
        int y = gridY + MachineHub.getDragOffsetY();
        if (x < 2) x = 2;
        if (x + totalW > sw - 2) x = sw - totalW - 2;
        if (y + totalH > sh - 2) y = sh - totalH - 2;
        if (y < 2) y = 2;

        if (MachineHub.isDragging()) {
            if (org.lwjgl.glfw.GLFW.glfwGetMouseButton(
                    Minecraft.getInstance().getWindow().getWindow(),
                    org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT) != org.lwjgl.glfw.GLFW.GLFW_PRESS) {
                MachineHub.endDrag();
            } else {
                MachineHub.updateDrag(mouseX, mouseY);
            }
        }
        MachineHub.setHubBounds(x, y, totalW, totalH);

        float alpha = MachineHub.getAnimProgress();
        if (alpha <= 0f) { MachineHub.setHoveredIndex(-1); return -1; }

        var pose = g.pose();
        pose.pushPose();
        pose.translate(0, 0, 400f);

        PlanSurface.frame(g, x, y, totalW, totalH, Color.PANEL.value(), Color.BORDER.value());
        PlanControlIcon.GRID.paint(g, x + 12, y + 11, 11, Color.ACCENT.value());
        int headerBottom = y + 22;
        String title = Component.translatable("rsi.hub.title", allMachines.size()).getString();
        PlanSurface.strong(g, font, font.plainSubstrByWidth(title, totalW - 44), x + 22, y + 7, Color.TEXT.value());
        int closeX = x + totalW - 20;
        int closeY = y + 3;
        int closeW = 16;
        int closeH = 16;
        MachineHub.setCloseButtonBounds(closeX, closeY, closeW, closeH);
        boolean closeHovered = mouseX >= closeX && mouseX < closeX + closeW
                && mouseY >= closeY && mouseY < closeY + closeH;
        MachineHub.setCloseButtonHovered(closeHovered);
        int closeColor = closeHovered ? Color.ERROR.value() : Color.TEXT.value();
        PlanControlIcon.CLOSE.paint(g, closeX + 8, closeY + 8, 10, closeColor);

        // ── Filter bar ──────────────────────────────
        int filterX = x + PADDING;
        int filterY = headerBottom;
        int filterW = totalW - PADDING * 2;
        PlanSurface.button(g, filterX, filterY, filterW, FILTER_H, Color.BACKGROUND.value(), Color.BORDER.value());
        int filterHover = -1;
        for (int i = 0; i < FILTERS.length; i++) {
            int left = filterX + i * filterW / 5;
            int right = filterX + (i + 1) * filterW / 5;
            boolean active = MachineHub.selected(i);
            boolean over = mouseX >= left && mouseX < right && mouseY >= y + 42 && mouseY < y + 59;
            if (over) filterHover = i;
            PlanSurface.button(g, left, y + 42, right - left - 1, 16,
                    active ? Color.SELECTED.value() : over ? Color.HOVER.value() : Color.BUTTON.value(), active ? Color.ACTIVE_BORDER.value() : Color.BORDER.value());
            FILTERS[i].paint(g, left + 8, y + 50, 10, i == 4 ? Color.WARNING.value() : active ? Color.ACCENT.value() : Color.MUTED.value());
            String count = String.valueOf(MachineHub.count(i));
            if (font.width(count) > right - left - 16) count = "+";
            g.drawString(font, count, left + 15, y + 46, Color.TEXT.value(), false);
        }

        String filterText = MachineHub.getFilterText();
        String countStr = machines.size() + "/" + allMachines.size();
        int countW = font.width(countStr);
        int filterTextMaxW = filterW - 8 - countW - 8;

        if (filterText.isEmpty()) {
            String hint = Component.translatable("rsi.hub.filter_hint").getString();
            g.drawString(font, font.plainSubstrByWidth(hint, filterTextMaxW),
                    filterX + 4, filterY + 4, Color.MUTED.value(), false);
        } else {
            String display = font.plainSubstrByWidth(filterText, filterTextMaxW)
                    + (System.currentTimeMillis() % 1000 < 500 ? "|" : " ");
            g.drawString(font, display, filterX + 4, filterY + 4, Color.TEXT.value(), false);
        }

        g.drawString(font, countStr, filterX + filterW - countW - 5, filterY + 4, Color.ACCENT.value(), false);

        // ── Machine grid ─────────────────────────────────────────────
        int gridY_ = y + 62;
        int totalRowsHeight = machines.size() * CELL_SIZE - 3;
        int maxScroll = Math.max(0, totalRowsHeight - visibleGridH);
        int scrollOffset = MachineHub.getScrollOffset();
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
        if (scrollOffset < 0) scrollOffset = 0;
        MachineHub.setScrollOffset(scrollOffset);

        int hovered = -1;
        // Clear stale hit target when the mouse leaves a machine slot.
        MachineHub.setHoveredIndex(-1);
        MachineHub.setFavoriteHoveredIndex(-1);

        List<Component> tooltip = filterHover < 0 ? null : List.of(Component.translatable(FILTER_LABELS[filterHover]));
        // A wheel step is shorter than a row. Clip only when there are partial rows.
        if (machines.isEmpty()) g.drawString(font, Component.translatable("rsi.hub.no_machines"),
                filterX + 4, gridY_ + 10, Color.MUTED.value(), false);
        boolean clip = scrollOffset % CELL_SIZE != 0;
        if (clip) g.enableScissor(x, gridY_, x + totalW, gridY_ + visibleGridH);
        try {
            for (int i = scrollOffset / CELL_SIZE; i < machines.size(); i++) {
                BindingInfo info = machines.get(i);
                int row = i;
                int sx = x + PADDING;
                int sy = gridY_ + row * CELL_SIZE - scrollOffset;

                if (sy >= gridY_ + visibleGridH) break;
                if (sy + SLOT_SIZE <= gridY_) continue;

                boolean isHovered = mouseY >= gridY_ && mouseY < gridY_ + visibleGridH
                        && mouseX >= sx && mouseX < sx + filterW
                        && mouseY >= sy && mouseY < sy + SLOT_SIZE;
                boolean favorite = MachineHub.isFavorite(info);
                int favoriteX = sx + filterW - 16;
                int favoriteY = sy + 10;
                boolean favoriteHovered = isHovered
                        && mouseX >= favoriteX - 4 && mouseX < favoriteX + 16
                        && mouseY >= favoriteY - 4 && mouseY < favoriteY + 16;

                MachineInteractType iType = MachineInteractType.fromBlockKey(info.blockKey());
                MachineStatus iStatus = MachineStatusCache.getInstance().get(info);

                if (isHovered) hovered = i;
                PlanSurface.button(g, sx, sy, filterW, SLOT_SIZE, isHovered ? Color.HOVER.value() : Color.SURFACE.value(),
                        isHovered ? Color.ACCENT.value() : Color.BORDER.value());
                int accent = switch (iStatus.state()) {
                    case HAS_OUTPUT -> Color.READY.value();
                    case WORKING -> Color.ACCENT.value();
                    case IDLE -> Color.MUTED.value();
                    default -> Color.DISABLED.value();
                };
                String name = MachineDisplayNameResolver.displayText(info);
                String pos = (info.dim() == null ? "" : info.dim().getPath()) + "  " + info.pos().toShortString();
                int textW = filterW - 49;
                PlanSurface.strong(g, font, font.plainSubstrByWidth(name, textW), sx + 27, sy + 5, Color.TEXT.value());
                g.drawString(font, font.plainSubstrByWidth(pos, textW), sx + 27, sy + 17, Color.MUTED.value(), false);
                ItemStack icon = resolveIcon(info);
                if (!icon.isEmpty()) g.renderItem(icon, sx + 5, sy + 7);
                (favorite ? PlanControlIcon.STAR_FILLED : PlanControlIcon.STAR).paint(g, favoriteX + 6,
                        favoriteY + 6, 12, favorite ? Color.WARNING.value() : favoriteHovered ? Color.TEXT.value() : Color.MUTED.value());
                if (favoriteHovered) MachineHub.setFavoriteHoveredIndex(i);
                if (iStatus.state() == MachineState.WORKING) {
                    int width = filterW - 34;
                    g.fill(sx + 27, sy + 28, sx + 27 + width, sy + 30, Color.BORDER.value());
                    g.fill(sx + 27, sy + 28, sx + 27 + Math.max(1, (int)(width * iStatus.progressFraction())), sy + 30, accent);
                } else if (iStatus.state() == MachineState.HAS_OUTPUT && !iStatus.outputItem().isEmpty()) {
                    pose.translate(0, 0, 240);
                    int count = iStatus.outputItem().getCount();
                    g.drawString(font, count > 99 ? "99+" : String.valueOf(count), sx + 6, sy + 20, accent);
                    pose.translate(0, 0, -240);
                } else if (iType == MachineInteractType.GUI) {
                    PlanControlIcon.GRID.paint(g, sx + 14, sy + 27, 8, Color.ACCENT.value());
                }

                // Tooltip
                if (isHovered) {
                    var tip = new ArrayList<Component>();
                    Component displayName = MachineDisplayNameResolver.displayName(info);
                    tip.add(displayName);
                    if (iType == MachineInteractType.QUICK) {
                        String st = switch (iStatus.state()) {
                            case HAS_OUTPUT -> "§b" + Component.translatable("rsi.hub.state.has_output").getString();
                            case WORKING   -> "§6" + Component.translatable("rsi.hub.state.working",
                                    (int)(iStatus.progressFraction() * 100)).getString();
                            case IDLE      -> "§a" + SharedText.IDLE.text().getString();
                            case UNKNOWN   -> "§7" + Component.translatable("rsi.hub.state.unknown").getString();
                        };
                        tip.add(Component.literal(st));
                    } else {
                        tip.add(Component.translatable("rsi.hub.type.gui_machine")
                                .withStyle(ChatFormatting.LIGHT_PURPLE));
                    }
                    if (info.dim() != null) {
                        tip.add(SharedText.machineLocation(info.dim() + "@" + info.pos().toShortString())
                                .copy().withStyle(ChatFormatting.GRAY));
                    }
                    if (iType == MachineInteractType.QUICK) {
                        if (iStatus.state() == MachineState.HAS_OUTPUT) {
                            tip.add(Component.translatable("rsi.hub.controls.quick_has_output")
                                    .withStyle(ChatFormatting.AQUA));
                        } else {
                            tip.add(Component.translatable("rsi.hub.controls.quick_normal")
                                    .withStyle(ChatFormatting.DARK_GRAY));
                        }
                    } else {
                        tip.add(Component.translatable("rsi.hub.controls.gui")
                                .withStyle(ChatFormatting.DARK_GRAY));
                    }
                    tip.add(Component.translatable(favorite
                                    ? "rsi.control_center.favorite.remove" : "rsi.control_center.favorite.add")
                            .withStyle(ChatFormatting.YELLOW));
                    tip.add(Component.translatable("rsi.hub.unbind")
                            .withStyle(ChatFormatting.RED));
                    tooltip = tip;
                }
            }
        } finally {
            if (clip) g.disableScissor();
        }

        // ── Scrollbar ────────────────────────────────────────────────
        if (maxScroll > 0) {
            int sbX = x + totalW - 4;
            int sbTop = gridY_;
            int sbH = visibleGridH;
            int thumbH = Math.max(16, sbH * sbH / totalRowsHeight);
            int thumbY = sbTop + (int) ((long) scrollOffset * (sbH - thumbH) / maxScroll);
            UiDraw.scrollRail(g, sbX, sbTop, 3, sbH, thumbY, thumbH, Color.BORDER.value(), Color.ACCENT.value());
        }

        if (tooltip != null) {
            pose.translate(0, 0, 260);
            ClientTooltipGuard.begin();
            try {
                g.renderTooltip(font, tooltip, Optional.empty(), mouseX, mouseY);
            } finally {
                ClientTooltipGuard.end();
            }
        }
        pose.popPose();

        if (hovered >= 0) MachineHub.setHoveredIndex(hovered);
        return hovered;
    }

    static ItemStack resolveIcon(BindingInfo info) {
        return BindingEventHandler.resolveBlockIcon(
                info.blockRegKey(), info.blockKey(), info.displayStack());
    }

}

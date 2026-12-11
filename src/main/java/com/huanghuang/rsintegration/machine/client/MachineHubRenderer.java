package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.machine.MachineInteractType;
import com.huanghuang.rsintegration.machine.MachineState;
import com.huanghuang.rsintegration.machine.MachineStatus;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.machine.client.data.MachineStatusCache;
import com.huanghuang.rsintegration.client.ClientTooltipGuard;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraftforge.fml.ModList;

/**
 * Renders the Terminal Hub overlay — a grid of machine icons displayed
 * anchored to the RS Grid screen, styled to match the RS light-gray aesthetic.
 */
public final class MachineHubRenderer {

    private static final int SLOT_SIZE = 18;
    private static final int CELL_GAP  = 5;
    private static final int CELL_SIZE = SLOT_SIZE + CELL_GAP;
    private static final int COLS = 7;
    private static final int PADDING = 8;
    private static final int TITLE_H = 14;
    private static final int FILTER_H = 14;

    // ── Style (RS Classic Light Theme) ───────────────────────────────
    private static final int PANEL_BORDER  = 0xFF373737;
    private static final int PANEL_BG      = 0xFFC6C6C6;
    private static final int HEADER_BG     = 0xFFC6C6C6;

    private static final int FILTER_BG     = 0xFF000000;
    private static final int FILTER_BORDER = 0xFF373737;
    private static final int FILTER_TEXT   = 0xFFFFFFFF;

    private static final int SLOT_BG       = 0xFF8B8B8B;
    private static final int SLOT_HOVER    = 0x80FFFFFF;

    private static final int SCROLL_TRACK  = 0xFF8B8B8B;
    private static final int SCROLL_THUMB  = 0xFF373737;

    private static final int TEXT_PRIMARY  = 0xFF404040;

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
        var machines = MachineHub.getMachines();
        var allMachines = MachineHub.getAllMachines();
        if (allMachines.isEmpty()) return -1;

        int rows = Math.max(1, (int) Math.ceil((double) machines.size() / COLS));
        int slotGridW = COLS * CELL_SIZE - CELL_GAP;
        int maxVisibleRows = 12;
        int visibleRows = Math.min(rows, maxVisibleRows);
        int visibleGridH = visibleRows * CELL_SIZE - CELL_GAP;

        var font = Minecraft.getInstance().font;
        int contentMinW = Math.max(slotGridW, 150);
        int totalW = contentMinW + PADDING * 2;
        int totalH = visibleGridH + TITLE_H + FILTER_H + PADDING * 3;

        int sw = Minecraft.getInstance().getWindow().getGuiScaledWidth();
        int sh = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        int x = gridX - totalW - 4 + MachineHub.getDragOffsetX();
        int y = gridY + 30 + MachineHub.getDragOffsetY();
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
        if (alpha <= 0f) return -1;

        var pose = g.pose();
        pose.pushPose();
        pose.translate(0, 0, 400f);

        // ── Drop shadow (2-layer, soft) ──────────────────────────────
        g.fill(x + 3, y + 3, x + totalW + 3, y + totalH + 3, 0x18000000);
        g.fill(x + 1, y + 1, x + totalW + 1, y + totalH + 1, 0x38000000);

        // ── Panel background + border ────────────────────────────────
        g.fill(x, y, x + totalW, y + totalH, PANEL_BORDER);
        g.fill(x + 1, y + 1, x + totalW - 1, y + totalH - 1, PANEL_BG);

        // ── Header ───────────────────────────────────────────────────
        int headerBottom = y + 1 + TITLE_H + PADDING * 2 - 2;
        g.fill(x + 1, y + 1, x + totalW - 1, headerBottom, HEADER_BG);

        // Title text
        String title = Component.translatable("rsi.hub.title", allMachines.size()).getString();
        int closeAreaW = 24;
        int titleMaxW = totalW - PADDING * 2 - closeAreaW - 4;
        String truncatedTitle = font.plainSubstrByWidth(title, titleMaxW);
        int titleX = x + PADDING + 2;
        int titleY = y + PADDING + 1;
        g.drawString(font, truncatedTitle, titleX, titleY, TEXT_PRIMARY);

        // Close button (X)
        String xMark = "✕";
        int xW = font.width(xMark);
        int xX = x + totalW - PADDING - xW - 4;
        int xY = y + PADDING + (TITLE_H - font.lineHeight) / 2;
        int closeX = x + totalW - 20;
        int closeY = y + 3;
        int closeW = 16;
        int closeH = 16;
        MachineHub.setCloseButtonBounds(closeX, closeY, closeW, closeH);
        boolean closeHovered = mouseX >= closeX && mouseX < closeX + closeW
                && mouseY >= closeY && mouseY < closeY + closeH;
        MachineHub.setCloseButtonHovered(closeHovered);
        int closeColor = closeHovered ? 0xFFFF3333 : TEXT_PRIMARY;
        g.drawString(font, xMark, xX, xY, closeColor);

        // ── Filter bar (RS Black Style) ──────────────────────────────
        int filterX = x + PADDING;
        int filterY = headerBottom;
        int filterW = totalW - PADDING * 2;
        g.fill(filterX, filterY, filterX + filterW, filterY + FILTER_H, FILTER_BORDER);
        g.fill(filterX + 1, filterY + 1, filterX + filterW - 1, filterY + FILTER_H - 1, FILTER_BG);

        String filterText = MachineHub.getFilterText();
        String countStr = machines.size() + "/" + allMachines.size();
        int countW = font.width(countStr);
        int filterTextMaxW = filterW - 8 - countW - 8;

        if (filterText.isEmpty()) {
            String hint = Component.translatable("rsi.hub.filter_hint").getString();
            g.drawString(font, font.plainSubstrByWidth(hint, filterTextMaxW),
                    filterX + 4, filterY + 3, 0xFF666666);
        } else {
            String display = font.plainSubstrByWidth(filterText, filterTextMaxW)
                    + (System.currentTimeMillis() % 1000 < 500 ? "|" : " ");
            g.drawString(font, display, filterX + 4, filterY + 3, FILTER_TEXT);
        }

        g.drawString(font, countStr, filterX + filterW - countW - 5, filterY + 3, 0xFF888888);

        // ── Machine grid ─────────────────────────────────────────────
        int gridY_ = filterY + FILTER_H + PADDING;
        int totalRowsHeight = rows * CELL_SIZE - CELL_GAP;
        int maxScroll = Math.max(0, totalRowsHeight - visibleGridH);
        int scrollOffset = MachineHub.getScrollOffset();
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
        if (scrollOffset < 0) scrollOffset = 0;
        MachineHub.setScrollOffset(scrollOffset);

        int hovered = -1;
        // Clear stale hit target when the mouse leaves a machine slot.
        MachineHub.setHoveredIndex(-1);
        MachineHub.setFavoriteHoveredIndex(-1);

        for (int i = 0; i < machines.size(); i++) {
            BindingInfo info = machines.get(i);
            int col = i % COLS;
            int row = i / COLS;
            int sx = x + PADDING + col * CELL_SIZE;
            int sy = gridY_ + row * CELL_SIZE - scrollOffset;

            if (sy + SLOT_SIZE <= gridY_ || sy >= gridY_ + visibleGridH) continue;

            boolean isHovered = mouseX >= sx && mouseX < sx + SLOT_SIZE
                    && mouseY >= sy && mouseY < sy + SLOT_SIZE;
            boolean favorite = isFavorite(info);
            int favoriteX = sx + 1;
            int favoriteY = sy + 1;
            boolean favoriteHovered = isHovered
                    && mouseX >= favoriteX - 1 && mouseX < favoriteX + 9
                    && mouseY >= favoriteY - 1 && mouseY < favoriteY + 9;

            MachineInteractType iType = MachineInteractType.fromBlockKey(info.blockKey());
            MachineStatus iStatus = MachineStatusCache.getInstance().get(info);

            // Slot background
            g.fill(sx, sy, sx + SLOT_SIZE, sy + SLOT_SIZE, SLOT_BG);

            // Status-derived accent
            int accentColor = switch (iStatus.state()) {
                case HAS_OUTPUT -> 0xFF3388FF;
                case WORKING   -> 0xFFFF8800;
                case IDLE      -> 0xFF11AA11;
                default        -> 0xFF999999;
            };
            if (iType == MachineInteractType.GUI) accentColor = 0xFF9944DD;
            g.fill(sx, sy, sx + 2, sy + SLOT_SIZE, accentColor);

            // Hover highlight
            if (isHovered) {
                g.fill(sx, sy, sx + SLOT_SIZE, sy + SLOT_SIZE, SLOT_HOVER);
                hovered = i;
            }

            // Icon
            ItemStack icon = resolveIcon(info);
            if (!icon.isEmpty()) {
                g.renderItem(icon, sx + 1, sy + 1);
                g.renderItemDecorations(font, icon, sx + 1, sy + 1);
            }

            g.fill(favoriteX - 1, favoriteY - 1,
                    favoriteX + 9, favoriteY + 9,
                    favorite ? 0xDD514400 : 0xCC282828);
            if (favoriteHovered) {
                g.renderOutline(favoriteX - 1, favoriteY - 1, 10, 10, 0xFFFFFFFF);
                MachineHub.setFavoriteHoveredIndex(i);
            }
            drawFavoriteStar(g, favoriteX, favoriteY,
                    favorite ? 0xFFFFD740
                            : favoriteHovered ? 0xFFFFFFFF : 0xFFB8B8B8);

            // Working progress bar
            if (iType == MachineInteractType.QUICK
                    && iStatus.state() == MachineState.WORKING
                    && iStatus.maxProgress() > 0) {
                int barW = Math.max(1, (int) ((SLOT_SIZE - 4) * iStatus.progressFraction()));
                g.fill(sx + 2, sy + SLOT_SIZE - 3, sx + 2 + barW, sy + SLOT_SIZE - 1, 0xFFFFB300);
            }

            // Output count badge
            if (iType == MachineInteractType.QUICK
                    && iStatus.state() == MachineState.HAS_OUTPUT
                    && !iStatus.outputItem().isEmpty()) {
                int cnt = iStatus.outputItem().getCount();
                String cntStr = cnt > 99 ? "…" : String.valueOf(cnt);
                int tw = font.width(cntStr);
                g.fill(sx + SLOT_SIZE - tw - 3, sy + SLOT_SIZE - 9,
                        sx + SLOT_SIZE - 1, sy + SLOT_SIZE - 1, 0xDD224488);
                g.drawString(font, cntStr, sx + SLOT_SIZE - tw - 2,
                        sy + SLOT_SIZE - 8, 0xFFFFFF);
            }

            // GUI-type indicator (gear dots)
            if (iType == MachineInteractType.GUI && !favorite && !isHovered) {
                int dx = sx + SLOT_SIZE - 6;
                int dy = sy + 1;
                for (int r = 0; r < 2; r++)
                    for (int c = 0; c < 2; c++)
                        g.fill(dx + c * 3, dy + r * 3, dx + c * 3 + 2, dy + r * 3 + 2, 0xFFCC77FF);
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
                                ? "rsi.hub.unfavorite" : "rsi.hub.favorite")
                        .withStyle(ChatFormatting.YELLOW));
                tip.add(Component.translatable("rsi.hub.unbind")
                        .withStyle(ChatFormatting.RED));
                ClientTooltipGuard.begin();
                g.renderTooltip(font, tip, Optional.empty(), mouseX, mouseY);
                ClientTooltipGuard.end();
            }
        }

        // ── Scrollbar ────────────────────────────────────────────────
        if (maxScroll > 0) {
            int sbX = x + totalW - 4;
            int sbTop = gridY_;
            int sbH = visibleGridH;
            int thumbH = Math.max(16, sbH * sbH / totalRowsHeight);
            int thumbY = sbTop + (int) ((long) scrollOffset * (sbH - thumbH) / maxScroll);
            g.fill(sbX, sbTop, sbX + 3, sbTop + sbH, SCROLL_TRACK);
            g.fill(sbX, thumbY, sbX + 3, thumbY + thumbH, SCROLL_THUMB);
        }

        pose.popPose();

        if (hovered >= 0) MachineHub.setHoveredIndex(hovered);
        return hovered;
    }

    static ItemStack resolveIcon(BindingInfo info) {
        return BindingEventHandler.resolveBlockIcon(
                info.blockRegKey(), info.blockKey(), info.displayStack());
    }

    private static boolean isFavorite(BindingInfo info) {
        if (ModList.get().isLoaded("refinedstorage")) {
            return MachineFavoritesClient.isFavorite(info);
        }
        return MachineHub.isLocalFavorite(info);
    }

    private static void drawFavoriteStar(GuiGraphics graphics, int x, int y, int color) {
        graphics.fill(x + 3, y, x + 5, y + 2, color);
        graphics.fill(x, y + 2, x + 8, y + 3, color);
        graphics.fill(x + 1, y + 3, x + 7, y + 4, color);
        graphics.fill(x + 2, y + 4, x + 6, y + 5, color);
        graphics.fill(x + 1, y + 5, x + 3, y + 6, color);
        graphics.fill(x + 5, y + 5, x + 7, y + 6, color);
        graphics.fill(x, y + 6, x + 2, y + 7, color);
        graphics.fill(x + 6, y + 6, x + 8, y + 7, color);
    }
}

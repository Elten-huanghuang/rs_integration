package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelDataModel.SlotAnim;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelLayout.*;

/**
 * Rendering utilities for the side panel.
 * All methods are {@code public static} and receive the data they need
 * as parameters — they hold no mutable state.
 */
public final class SidePanelRenderer {
    private static final Set<Item> RENDER_ERRORED_ITEMS = new HashSet<>();
    private static final String[] VIEW_KEYS = {"all", "non_craftables", "craftables"};
    private static final String[] SORT_KEYS = {"name", "count", "id", "last_modified"};
    private static final String[] SEARCH_KEYS = {"normal", "normal_auto", "jei", "jei_auto", "jei_2way", "jei_2way_auto"};
    private static final String[] GRID_KEYS = {"stretch", "small", "medium", "large"};

    private SidePanelRenderer() {}

    @SuppressWarnings("resource")
    public static PanelRenderResult renderPanel(GuiGraphics g,
                                                int panelX, int panelY,
                                                int visibleRows, int scrollRow,
                                                boolean networkAvailable, String networkName,
                                                int totalSlotCount,
                                                EditBox searchWidget,
                                                String searchText, boolean searchFocused,
                                                int viewType, boolean sortAsc,
                                                int sortMode, int searchMode, int gridSize,
                                                int mouseX, int mouseY,
                                                List<PanelStack> displayList,
                                                Function<UUID, SlotAnim> slotAnims,
                                                boolean gridDragging,
                                                Set<UUID> gridDragKeys) {
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();

        Font font = Minecraft.getInstance().font;
        int gy = panelY + HEADER_H;
        int gridH = visibleRows * SLOT_SIZE;

        // 1. Background strips (header, rows, bottom)
        g.blit(RS_GRID_TEX, panelX, panelY, 0, 0, GRID_W, HEADER_H);
        for (int row = 0; row < visibleRows; row++) {
            int v = row == 0 ? 19 : (row == visibleRows - 1 ? 55 : 37);
            g.blit(RS_GRID_TEX, panelX, gy + row * SLOT_SIZE, 0, v, GRID_W, SLOT_SIZE);
        }
        g.blit(RS_GRID_TEX, panelX, gy + gridH, 0, 73, GRID_W, BOTTOM_H);

        // 2. Header title & search bar
        renderHeaderTitle(g, font, panelX, panelY, networkAvailable, networkName, totalSlotCount);
        if (searchWidget != null) {
            searchWidget.setX(panelX + 81);
            searchWidget.setY(panelY + 7);
            searchWidget.setWidth(82);
            searchWidget.setFocused(searchFocused);
            searchWidget.render(g, mouseX, mouseY, 0);
        }

        // 3. Floating side buttons
        int hoveredSideButton = -1;
        int btnX = panelX + SIDE_BTN_FLOAT_X, sby = gy + 1;
        for (int i = 0; i < 5; i++) {
            int h = renderSideButton(g, btnX, sby + i * SIDE_BTN_PITCH, i,
                    viewType, sortAsc, sortMode, searchMode, gridSize, mouseX, mouseY);
            if (h >= 0) hoveredSideButton = h;
        }

        // 4. Fold button
        UiRect fold = new UiRect(panelX + GRID_W - 16, panelY + 2, 14, 14);
        g.blit(RS_ICONS_TEX, fold.x(), fold.y(), fold.contains(mouseX, mouseY) ? 16 : 0, 128, 14, 14, 256, 256);

        // 5. Grid items
        int hoveredSlotIndex = -1;
        int itemLeft = panelX + GRID_ITEM_X;
        for (int row = 0; row < visibleRows; row++) {
            for (int col = 0; col < COLUMNS; col++) {
                int dIdx = (scrollRow + row) * COLUMNS + col;
                if (dIdx >= displayList.size()) break;
                PanelStack ps = displayList.get(dIdx);
                ItemStack stack = ps.getStack();
                int ix = itemLeft + col * SLOT_SIZE + 1;
                int iy = gy + row * SLOT_SIZE + 1;

                boolean hovered = new UiRect(ix - 1, iy - 1, SLOT_SIZE, SLOT_SIZE).contains(mouseX, mouseY);
                if (hovered) hoveredSlotIndex = dIdx;

                if (slotAnims != null) {
                    SlotAnim anim = slotAnims.apply(ps.getId());
                    if (anim != null) {
                        float fade = Math.max(0F, 1F - (System.currentTimeMillis() - anim.started()) / (float) SlotAnim.DURATION_MS);
                        int animColor = ((int) (fade * 0x50) << 24) | (anim.delta() < 0 ? 0xFF4444 : 0x44FF44);
                        g.fill(ix - 1, iy - 1, ix + 17, iy + 17, animColor);
                    }
                }

                try {
                    g.renderItem(stack, ix, iy);
                    g.renderItemDecorations(font, stack, ix, iy, "");
                    if (ps.zeroed && !ps.craftable) {
                        renderSlotQuantity(g, font, ix, iy, "0", 0xFF5555);
                    } else if (ps.craftable) {
                        renderSlotQuantity(g, font, ix, iy, I18n.get("gui.refinedstorage.grid.craft"), 0xFFFFFF);
                    } else if (ps.getCount() > 1) {
                        renderSlotQuantity(g, font, ix, iy, formatCount(ps.getCount()), 0xFFFFFF);
                    }
                } catch (Exception t) {
                    if (RENDER_ERRORED_ITEMS.add(stack.getItem())) {
                        RsiCore.LOGGER.warn("[RSI-SidePanel] Failed render stack {} (silenced for this item)",
                                ForgeRegistries.ITEMS.getKey(stack.getItem()), t);
                    }
                }

                boolean dragHighlight = gridDragging && gridDragKeys.contains(ps.getId());
                if (dragHighlight || hovered) {
                    var pose = g.pose();
                    pose.pushPose();
                    pose.translate(0, 0, 300);
                    RenderSystem.enableBlend();
                    g.fill(ix, iy, ix + 16, iy + 16, dragHighlight ? 0x806699CC : 0x60FFFFFF);
                    pose.popPose();
                }

                String itemKey = PanelStack.searchKeyOf(stack);
                if (!itemKey.isEmpty() && BindingCache.getInstance().hasGui(itemKey)) {
                    UiRect guiIcon = new UiRect(ix + 10, iy + 10, 8, 8);
                    renderGuiIcon(g, guiIcon.x(), guiIcon.y(), guiIcon.contains(mouseX, mouseY));
                }
            }
        }

        // 6. Scrollbar
        renderScrollbar(g, panelX, panelY, visibleRows, scrollRow, (displayList.size() + COLUMNS - 1) / COLUMNS);
        return new PanelRenderResult(hoveredSideButton, hoveredSlotIndex);
    }

    /** Render the network-name / "No Network" title in the header. */
    @SuppressWarnings("resource")
    public static void renderHeaderTitle(GuiGraphics g, Font font,
                                         int panelX, int panelY,
                                         boolean networkAvailable,
                                         String networkName,
                                         int totalSlotCount) {
        String title = networkAvailable
                ? (!networkName.isEmpty() ? networkName : "Refined Storage") + " (" + totalSlotCount + ")"
                : tr("rsi.side_panel.no_network");
        g.drawString(font, font.plainSubstrByWidth(title, 73),
                panelX + GRID_ITEM_X, panelY + 7, networkAvailable ? 0xFF7BAAF7 : 0xFFFF5555);
    }

    /** Render the collapsed (title-only) bar shown when the panel is hidden. */
    @SuppressWarnings("resource")
    public static void renderCollapsedBar(GuiGraphics g,
                                          int panelX, int panelY,
                                          boolean networkAvailable,
                                          String networkName,
                                          int totalSlotCount) {
        Font font = Minecraft.getInstance().font;
        g.blit(RS_GRID_TEX, panelX, panelY, 0, 0, GRID_W, HEADER_H);
        renderHeaderTitle(g, font, panelX, panelY, networkAvailable, networkName, totalSlotCount);
        g.drawString(font, "▶", panelX + GRID_W - 16, panelY + 5, 0xFFAAAAAA);
    }

    /** Render one side button (view type, sort direction, sort mode, search mode, grid size). */
    public static int renderSideButton(GuiGraphics g,
                                       int bx, int by, int idx,
                                       int viewType, boolean sortAsc,
                                       int sortMode, int searchMode,
                                       int gridSize,
                                       int mouseX, int mouseY) {
        boolean hovered = new UiRect(bx, by, SIDE_BTN_SIZE, SIDE_BTN_SIZE).contains(mouseX, mouseY);
        var p = g.pose();
        p.pushPose();
        p.translate(0, 0, 20);
        g.blit(RS_ICONS_TEX, bx, by, 238, hovered ? 54 : 16, SIDE_BTN_SIZE, SIDE_BTN_SIZE, 256, 256);

        int u, v;
        switch (idx) {
            case 0 -> { u = viewType * 16; v = 112; }
            case 1 -> { u = sortAsc ? 0 : 16; v = 16; }
            case 2 -> {
                u = switch (sortMode) { case 0 -> 16; case 1 -> 0; case 2 -> 32; default -> 48; };
                v = (sortMode >= 0 && sortMode <= 2) ? 32 : 48;
            }
            case 3 -> { u = (searchMode % 2 == 1) ? 16 : 0; v = 96; }
            case 4 -> {
                u = switch (gridSize) { case 0 -> 112; case 1 -> 64; case 2 -> 80; default -> 96; };
                v = 64;
            }
            default -> { p.popPose(); return -1; }
        }
        g.blit(RS_ICONS_TEX, bx + 1, by + 1, u, v, 16, 16, 256, 256);
        p.popPose();
        return hovered ? idx : -1;
    }

    /** Render a small 8×8 terminal icon indicating a bound machine can be opened. */
    public static void renderGuiIcon(GuiGraphics g, int x, int y, boolean hovered) {
        int bg = hovered ? 0xFF5588BB : 0xFF445566;
        int border = hovered ? 0xFFAACCDD : 0xFF667788;
        int dot = hovered ? 0xFFCCDDEE : 0xFF8899AA;
        UiDraw.box(g, new UiRect(x, y, 8, 8), bg, border);
        g.fill(x + 2, y + 2, x + 6, y + 3, dot);
        g.fill(x + 3, y + 4, x + 4, y + 5, dot);
        g.fill(x + 5, y + 4, x + 6, y + 5, dot);
    }

    /** Render the scrollbar thumb. No-op if all rows are visible. */
    public static void renderScrollbar(GuiGraphics g,
                                       int panelX, int panelY,
                                       int visibleRows, int scrollRow,
                                       int totalRows) {
        int maxScroll = totalRows - visibleRows;
        if (maxScroll <= 0) return;
        int sy = panelY + HEADER_H + 2;
        int trackAvail = Math.max(1, visibleRows * SLOT_SIZE - 4 - 15);
        int thumbY = sy + (int) Math.round((double) trackAvail * scrollRow / maxScroll);
        g.blit(RS_ICONS_TEX, panelX + SCROLLBAR_X, thumbY, 232, 0, 12, 15, 256, 256);
    }

    /** Render the item tooltip with a storage count line appended. */
    @SuppressWarnings("resource")
    public static void renderItemTooltip(GuiGraphics g, Font font, ItemStack stack, int mx, int my) {
        Minecraft mc = Minecraft.getInstance();
        List<Component> lines = new ArrayList<>(stack.getTooltipLines(mc.player,
                mc.options.advancedItemTooltips ? TooltipFlag.Default.ADVANCED : TooltipFlag.Default.NORMAL));
        if (stack.getCount() > 0) {
            lines.add(Component.literal("§7" + Component.translatable("rsi.side_panel.total", formatCount(stack.getCount())).getString()));
        }
        g.renderComponentTooltip(font, lines, mx, my);
    }

    /** Render tooltip for a side button showing current mode. */
    public static void renderSideButtonTooltip(GuiGraphics g, Font font, int idx,
                                               int viewType, boolean sortAsc,
                                               int sortMode, int searchMode,
                                               int gridSize, int mouseX, int mouseY) {
        String key, subKey;
        switch (idx) {
            case 0 -> { key = "view_type"; subKey = pick(VIEW_KEYS, viewType, 0); }
            case 1 -> { key = "sort_dir"; subKey = sortAsc ? "asc" : "desc"; }
            case 2 -> { key = "sort_type"; subKey = pick(SORT_KEYS, sortMode, 3); }
            case 3 -> { key = "search_mode"; subKey = pick(SEARCH_KEYS, searchMode, 5); }
            case 4 -> { key = "grid_size"; subKey = pick(GRID_KEYS, gridSize, 3); }
            default -> { return; }
        }
        String base = "rsi.side_panel.btn." + key;
        List<Component> lines = new ArrayList<>(idx == 3 ? 5 : 2);
        lines.add(Component.literal(tr(base)));
        lines.add(Component.literal("§7" + tr(base + "." + subKey)));
        if (idx == 3) {
            lines.add(Component.literal(""));
            lines.add(Component.literal("§b" + tr("rsi.side_panel.search.prefix_mod")));
            lines.add(Component.literal("§b" + tr("rsi.side_panel.search.prefix_tooltip")));
        }
        g.renderComponentTooltip(font, lines, mouseX, mouseY);
    }

    /** Render a quantity/craft label on a grid slot (bottom-right aligned). */
    public static void renderSlotQuantity(GuiGraphics g, Font font, int ix, int iy, String label, int color) {
        var pose = g.pose();
        pose.pushPose();
        pose.translate(0, 0, 200);
        int textW = font.width(label);
        if (textW > 16) {
            float scale = 14.0F / textW;
            pose.scale(scale, scale, 1);
            g.drawString(font, label, (int) ((ix + 16) / scale - textW), (int) ((iy + 14) / scale - font.lineHeight), color);
        } else {
            g.drawString(font, label, ix + 17 - textW, iy + 14 - font.lineHeight + 2, color);
        }
        pose.popPose();
    }

    /** Format a count with K/M/B suffixes. */
    public static String formatCount(int count) {
        if (count >= 1_000_000_000) return (count / 1_000_000_000) + "." + ((count / 100_000_000) % 10) + "B";
        if (count >= 1_000_000) {
            return count >= 100_000_000 ? (count / 1_000_000) + "M"
                    : (count / 1_000_000) + "." + ((count / 100_000) % 10) + "M";
        }
        if (count >= 1_000) {
            return count >= 100_000 ? (count / 1_000) + "K"
                    : (count / 1_000) + "." + ((count / 100) % 10) + "K";
        }
        return String.valueOf(count);
    }

    private static String pick(String[] keys, int index, int fallback) {
        return index >= 0 && index < keys.length ? keys[index] : keys[fallback];
    }

    private static String tr(String key) { return Component.translatable(key).getString(); }

    /** Result returned by {@link #renderPanel}. */
    public static final class PanelRenderResult {
        public final int hoveredSideButton;
        public final int hoveredSlotIndex;

        public PanelRenderResult(int hoveredSideButton, int hoveredSlotIndex) {
            this.hoveredSideButton = hoveredSideButton;
            this.hoveredSlotIndex = hoveredSlotIndex;
        }
    }
}

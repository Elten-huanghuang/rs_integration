package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.client.ui.HostSkin;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.client.ui.UiDepth;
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
import net.minecraft.ChatFormatting;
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
 * 侧栏渲染工具。所有方法均为 {@code public static}，所需数据由参数传入，不持有可变状态。
 */
public final class SidePanelRenderer {
    private static final Set<Item> RENDER_ERRORED_ITEMS = new HashSet<>();
    private static final String[] VIEW_KEYS = {"all", "non_craftables", "craftables"};
    private static final Component[] FILTER_LABELS = {
            Component.translatable("rsi.side_panel.btn.view_type.all"),
            Component.translatable("rsi.side_panel.btn.view_type.non_craftables"),
            Component.translatable("rsi.side_panel.btn.view_type.craftables")
    };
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
                                                int sortMode, int searchMode, int gridSize, SidePanelLayout.Grid grid,
                                                int mouseX, int mouseY,
                                                List<PanelStack> displayList, boolean readOnlyPreview,
                                                Function<UUID, SlotAnim> slotAnims,
                                                boolean gridDragging,
                                                Set<UUID> gridDragKeys) {
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();

        Font font = Minecraft.getInstance().font;
        int columns = grid.columns(), width = grid.width();
        int gy = panelY + HEADER_H;
        int gridH = visibleRows * SLOT_SIZE;

        PlanSurface.frame(g, panelX, panelY, width, HEADER_H + gridH + BOTTOM_H,
                Color.PANEL.value(), Color.BORDER.value());
        renderHeaderTitle(g, font, panelX, panelY, width, networkAvailable, networkName, totalSlotCount, readOnlyPreview);
        UiRect search = grid.search(panelX, panelY);
        PlanSurface.button(g, search.x(), search.y(), search.w(), search.h(), Color.BACKGROUND.value(),
                searchFocused ? Color.ACCENT.value() : Color.BORDER.value());
        PlanControlIcon.SEARCH.paint(g, search.x() + 8, search.y() + 8, 10, Color.MUTED.value());
        if (searchWidget != null) {
            searchWidget.setTextColor(Color.TEXT.value());
            searchWidget.setTextColorUneditable(Color.DISABLED.value());
            searchWidget.setX(search.x() + 16);
            searchWidget.setY(search.y() + 4);
            searchWidget.setWidth(search.w() - 21);
            searchWidget.setFocused(searchFocused);
            searchWidget.render(g, mouseX, mouseY, 0);
        }
        if (!searchFocused && searchText.isEmpty()) {
            g.drawString(font, UiDraw.ellipsize(font, tr("rsi.common.search_hint") + "   @ / #", search.w() - 20), search.x() + 16,
                    search.y() + 4, Color.MUTED.value(), false);
        }
        for (int i = 0; i < 3; i++) {
            UiRect r = grid.filter(panelX, panelY, i);
            boolean active = viewType == i, hot = r.contains(mouseX, mouseY);
            if (active || hot) PlanSurface.button(g, r.x(), r.y(), r.w(), r.h(),
                    active ? Color.PRIMARY.value() : Color.HOVER.value(),
                    active ? Color.PRIMARY_BORDER.value() : Color.BORDER.value());
            if (grid.columns() <= SidePanelLayout.SMALL.columns()) {
                PlanControlIcon icon = i == 0 ? PlanControlIcon.GRID : i == 1 ? PlanControlIcon.BOX : PlanControlIcon.CRAFT;
                icon.paint(g, r.x() + r.w() / 2, r.y() + r.h() / 2, Math.min(11, r.w() - 2), active ? PlanUiConfig.primaryText() : Color.TEXT.value());
            } else {
                String label = UiDraw.ellipsize(font, FILTER_LABELS[i].getString(), r.w() - 4);
                g.drawString(font, label, r.x() + (r.w() - font.width(label)) / 2, r.y() + 4,
                        active ? PlanUiConfig.primaryText() : Color.TEXT.value(), false);
            }
        }

        int surface = Color.SURFACE.value(), border = Color.BORDER.value();
        int left = panelX + GRID_ITEM_X;
        int right = left + columns * SLOT_SIZE;
        g.fill(left, gy, right, gy + gridH, Color.BACKGROUND.value());
        for (int row = 0; row < visibleRows; row++) {
            int count = Math.min(columns, displayList.size() - (scrollRow + row) * columns);
            int y = gy + row * SLOT_SIZE;
            if (count > 0) g.fill(left, y, left + count * SLOT_SIZE, y + SLOT_SIZE, surface);
            PlanSurface.line(g, left, y, right, y, border);
        }
        PlanSurface.line(g, left, gy + gridH, right, gy + gridH, border);
        for (int col = 0; col <= columns; col++) {
            int x = left + col * SLOT_SIZE;
            PlanSurface.line(g, x, gy, x, gy + gridH, border);
        }

        // 3. 悬浮侧按钮
        int hoveredSideButton = -1;
        int btnX = panelX + SIDE_BTN_FLOAT_X, sby = panelY;
        for (int i = 0; i < 5; i++) {
            int h = renderSideButton(g, btnX, sby + i * SIDE_BTN_PITCH, i,
                    viewType, sortAsc, sortMode, searchMode, gridSize, mouseX, mouseY);
            if (h >= 0) hoveredSideButton = h;
        }

        // 4. 折叠按钮
        UiRect fold = grid.fold(panelX, panelY);
        PlanControlIcon.UP.paint(g, fold.x() + 7, fold.y() + 7, 12,
                fold.contains(mouseX, mouseY) ? Color.TEXT.value() : Color.ACCENT.value());

        // 5. 网格物品
        int text = Color.TEXT.value(), accent = Color.ACCENT.value(), error = Color.ERROR.value();
        int ready = Color.READY.value(), hover = Color.HOVER_OVERLAY.value();
        int drag = (accent & 0x00FFFFFF) | 0x80000000;
        int hoveredSlotIndex = -1;
        int itemLeft = panelX + GRID_ITEM_X;
        for (int row = 0; row < visibleRows; row++) {
            for (int col = 0; col < columns; col++) {
                int dIdx = (scrollRow + row) * columns + col;
                if (dIdx >= displayList.size()) break;
                PanelStack ps = displayList.get(dIdx);
                ItemStack stack = ps.getStackView();
                int ix = itemLeft + col * SLOT_SIZE + 1;
                int iy = gy + row * SLOT_SIZE + 1;

                boolean hovered = !readOnlyPreview && UiRect.contains(mouseX, mouseY, ix - 1, iy - 1, SLOT_SIZE, SLOT_SIZE);
                if (hovered) hoveredSlotIndex = dIdx;

                if (!readOnlyPreview && slotAnims != null) {
                    SlotAnim anim = slotAnims.apply(ps.getId());
                    if (anim != null) {
                        float fade = Math.max(0F, 1F - (System.currentTimeMillis() - anim.started()) / (float) SlotAnim.DURATION_MS);
                        int animColor = ((int) (fade * 0x50) << 24) | ((anim.delta() < 0 ? error : ready) & 0x00FFFFFF);
                        g.fill(ix - 1, iy - 1, ix + 17, iy + 17, animColor);
                    }
                }

                try {
                    g.renderItem(stack, ix, iy);
                    g.renderItemDecorations(font, stack, ix, iy, "");
                    String quantity = slotQuantity(ps);
                    if (!quantity.isEmpty()) renderSlotQuantity(g, font, ix, iy, quantity, ps.zeroed ? error : text);
                    if (ps.craftable) {
                        g.pose().pushPose();
                        try {
                            g.pose().translate(0, 0, UiDepth.ABOVE_ITEMS);
                            PlanControlIcon.CRAFT.paint(g, ix + 3, iy + 3, 7, accent);
                        } finally {
                            g.pose().popPose();
                        }
                    }
                } catch (Exception t) {
                    if (RENDER_ERRORED_ITEMS.add(stack.getItem())) {
                        RsiCore.LOGGER.warn("[RSI-SidePanel] Failed render stack {} (silenced for this item)",
                                ForgeRegistries.ITEMS.getKey(stack.getItem()), t);
                    }
                }

                if (readOnlyPreview) continue; // 预览没有可用槽位身份、悬浮动作或机器入口。
                boolean dragHighlight = gridDragging && gridDragKeys.contains(ps.getId());
                if (dragHighlight || hovered) {
                    var pose = g.pose();
                    pose.pushPose();
                    pose.translate(0, 0, UiDepth.ABOVE_ITEMS);
                    RenderSystem.enableBlend();
                    g.fill(ix, iy, ix + 16, iy + 16, dragHighlight ? drag : hover);
                    pose.popPose();
                }

                String itemKey = ps.getRegistryId();
                if (!itemKey.isEmpty() && BindingCache.getInstance().hasGui(itemKey)) {
                    UiRect guiIcon = SidePanelLayout.machineIcon(ix - 1, iy - 1);
                    renderGuiIcon(g, guiIcon.x(), guiIcon.y(), guiIcon.contains(mouseX, mouseY));
                }
            }
        }

        // 6. 滚动条
        if (!readOnlyPreview) {
            renderScrollbar(g, grid, panelX, panelY, visibleRows, scrollRow, (displayList.size() + columns - 1) / columns);
        }
        return new PanelRenderResult(hoveredSideButton, hoveredSlotIndex);
    }

    /** 渲染标题栏中的网络名称或“无网络”提示。 */
    @SuppressWarnings("resource")
    public static void renderHeaderTitle(GuiGraphics g, Font font,
                                         int panelX, int panelY, int width,
                                         boolean networkAvailable,
                                         String networkName,
                                         int totalSlotCount, boolean readOnlyPreview) {
        int expected = SyncHandler.expectedSnapshotChunks();
        boolean syncing = expected > 0 || SyncHandler.waitingForFirstSnapshot();
        int tint = syncing ? Color.ACCENT.value() : networkAvailable ? Color.READY.value() : Color.ERROR.value();
        String title = readOnlyPreview ? tr(SyncHandler.shelfGeneration() > 0 ? "rsi.side_panel.early_shelf" : "rsi.side_panel.preview") : syncing ? tr("rsi.side_panel.syncing") : networkAvailable ? networkTitle(networkName)
                : tr("rsi.side_panel.no_network");
        String count = expected > 0 ? SyncHandler.receivedSnapshotChunks() + "/" + expected
                : !syncing && networkAvailable ? formatCount(totalSlotCount) : "";
        int left = panelX + 5, right = panelX + width - 19;
        count = UiDraw.ellipsize(font, count, right - left);
        int x = right - font.width(count);
        if (x - left >= 15) {
            (readOnlyPreview && SyncHandler.shelfGeneration() == 0 ? PlanControlIcon.LOCK : PlanControlIcon.STORAGE).paint(g, left + 6, panelY + 10, 11, tint);
            left += 15;
        }
        PlanSurface.strong(g, font, UiDraw.ellipsize(font, title, x - left - 2),
                left, panelY + 6, networkAvailable ? Color.TEXT.value() : tint);
        g.drawString(font, count, x, panelY + 6, tint, false);
    }

    static String networkTitle(String name) {
        if (name.isEmpty()) return "Refined Storage";
        if (!name.startsWith("block.")) return name;
        return Component.translatableWithFallback(name, "Refined Storage").getString();
    }

    /** 渲染面板隐藏时显示的折叠标题栏。 */
    @SuppressWarnings("resource")
    public static void renderCollapsedBar(GuiGraphics g, int x, int y) {
        Font font = Minecraft.getInstance().font;
        PlanSurface.button(g, x, y, HANDLE_W, HANDLE_H, Color.PANEL.value(), Color.BORDER.value());
        PlanControlIcon.STORAGE.paint(g, x + 9, y + 9, 11, Color.ACCENT.value());
        g.drawString(font, "RS", x + 18, y + 5, Color.TEXT.value(), false);
        PlanControlIcon.CHEVRON.paint(g, x + HANDLE_W - 8, y + 9, 10, Color.ACCENT.value());
    }

    static Component compactTooltip(boolean hidden, SidePanelLayout.Grid grid, int x, int y, int mx, int my) {
        if (hidden) return UiRect.contains(mx, my, x, y, HANDLE_W, HANDLE_H)
                ? Component.translatable("rsi.side_panel.folded_hint") : null;
        if (grid.columns() <= SidePanelLayout.SMALL.columns()) {
            for (int i = 0; i < FILTER_LABELS.length; i++) {
                if (grid.filter(x, y, i).contains(mx, my)) return FILTER_LABELS[i];
            }
        }
        return null;
    }

    /** 渲染一个侧按钮（视图、排序方向、排序方式、搜索模式或网格尺寸）。 */
    public static int renderSideButton(GuiGraphics g,
                                       int bx, int by, int idx,
                                       int viewType, boolean sortAsc,
                                       int sortMode, int searchMode,
                                       int gridSize,
                                       int mouseX, int mouseY) {
        boolean hovered = new UiRect(bx, by, SIDE_BTN_SIZE, SIDE_BTN_SIZE).contains(mouseX, mouseY);
        HostSkin.button(g, bx, by, SIDE_BTN_SIZE, SIDE_BTN_SIZE, hovered, true);
        PlanControlIcon icon = switch (idx) {
            case 0 -> viewType == 2 ? PlanControlIcon.CRAFT : viewType == 1 ? PlanControlIcon.BOX : PlanControlIcon.FILTER;
            case 1 -> sortAsc ? PlanControlIcon.UP : PlanControlIcon.CHEVRON;
            case 2 -> switch (sortMode) {
                case 0 -> PlanControlIcon.LIST;
                case 1 -> PlanControlIcon.STORAGE;
                case 2 -> PlanControlIcon.CODE;
                default -> PlanControlIcon.CLOCK;
            };
            case 3 -> searchMode >= 4 ? PlanControlIcon.SWAP : searchMode >= 2 ? PlanControlIcon.NEXT : PlanControlIcon.SEARCH;
            default -> gridSize == 0 ? PlanControlIcon.EXPAND : PlanControlIcon.GRID;
        };
        int size = idx == 4 && gridSize != 0 ? 8 + gridSize * 2 : 12;
        int cx = bx + SIDE_BTN_SIZE / 2, cy = by + SIDE_BTN_SIZE / 2;
        boolean autoSearch = idx == 3 && searchMode % 2 == 1;
        icon.paint(g, cx + 1, cy + 1, size, HostSkin.ICON_SHADOW);
        icon.paint(g, cx, cy, size, autoSearch ? HostSkin.ACTIVE_ICON : HostSkin.buttonText(true));
        return hovered ? idx : -1;
    }

    /** 渲染 8×8 终端小图标，表示存在可打开的绑定机器。 */
    public static void renderGuiIcon(GuiGraphics g, int x, int y, boolean hovered) {
        int bg = hovered ? Color.HOVER.value() : Color.SELECTED.value();
        int border = hovered ? Color.ACCENT.value() : Color.ACTIVE_BORDER.value();
        var pose = g.pose();
        pose.pushPose();
        try {
            pose.translate(0, 0, UiDepth.DIALOG);
            UiDraw.box(g, new UiRect(x, y, 8, 8), bg, border);
            PlanControlIcon.MONITOR.paint(g, x + 4, y + 4, 6, Color.TEXT.value());
        } finally {
            pose.popPose();
        }
    }

    /** 渲染滚动条滑块；所有行都可见时不绘制。 */
    public static void renderScrollbar(GuiGraphics g, SidePanelLayout.Grid grid,
                                       int panelX, int panelY,
                                       int visibleRows, int scrollRow,
                                       int totalRows) {
        int maxScroll = totalRows - visibleRows;
        if (maxScroll <= 0) return;
        UiRect track = grid.scrollTrack(panelX, panelY, visibleRows);
        int thumbH = Math.min(SCROLL_THUMB_H, track.h() - 1);
        int thumbY = track.y() + (int) ((long) (track.h() - thumbH) * scrollRow / maxScroll);
        UiDraw.scrollRail(g, track.x() + 4, track.y(), 4, track.h(), thumbY, thumbH,
                Color.BORDER.value(), Color.ACCENT.value());
    }

    /** 渲染物品提示框，并追加一行存储数量。 */
    @SuppressWarnings("resource")
    public static void renderItemTooltip(GuiGraphics g, Font font, PanelStack entry, int mx, int my) {
        Minecraft mc = Minecraft.getInstance();
        List<Component> lines = new ArrayList<>(entry.getStackView().getTooltipLines(mc.player,
                mc.options.advancedItemTooltips ? TooltipFlag.Default.ADVANCED : TooltipFlag.Default.NORMAL));
        appendStorageTooltip(lines, entry);
        ItemStack stack = entry.getStackView();
        g.renderTooltip(font, lines, stack.getTooltipImage(), stack, mx, my);
    }

    static void appendStorageTooltip(List<Component> lines, PanelStack entry) {
        lines.add(Component.translatable("rsi.side_panel.total", entry.getCount()).withStyle(ChatFormatting.GRAY));
        if (entry.craftable) lines.add(Component.translatable("gui.refinedstorage.grid.craft").withStyle(ChatFormatting.GRAY));
    }

    /** 合成能力和库存数量分开显示。 */
    static String slotQuantity(PanelStack entry) {
        return entry.getCount() == 1 && !entry.craftable ? "" : formatCount(entry.getCount());
    }

    /** 渲染侧按钮提示框，显示当前模式。 */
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

    /** 在网格槽位右下角渲染数量或可合成标记。 */
    public static void renderSlotQuantity(GuiGraphics g, Font font, int ix, int iy, String label, int color) {
        var pose = g.pose();
        pose.pushPose();
        try {
            // 标签底色随主题调整，兼顾深浅不同的物品模型。
            int textW = font.width(label);
            float preferred = Minecraft.getInstance().getWindow().getGuiScale() >= 2 ? 0.8F : 1F;
            float scale = Math.min(preferred, 15F / Math.max(1, textW));
            pose.translate(ix + 16, iy + 16, 201);
            pose.scale(scale, scale, 1);
            boolean classic = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
            if (classic) color = color == Color.ERROR.value() ? 0xFFFF9999 : 0xFFFFFFFF;
            g.fill(-textW - 1, -font.lineHeight, 1, 1, classic ? 0xCC141414 : Color.TEXT_BACKDROP.value());
            pose.translate(0, 0, 1);
            g.drawString(font, label, -textW, -font.lineHeight, color, classic);
        } finally {
            pose.popPose();
        }
    }

    /** 用 K/M/B 后缀格式化数量。 */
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

    /** {@link #renderPanel} 返回的悬停结果。 */
    public static final class PanelRenderResult {
        public final int hoveredSideButton;
        public final int hoveredSlotIndex;

        public PanelRenderResult(int hoveredSideButton, int hoveredSlotIndex) {
            this.hoveredSideButton = hoveredSideButton;
            this.hoveredSlotIndex = hoveredSlotIndex;
        }
    }
}

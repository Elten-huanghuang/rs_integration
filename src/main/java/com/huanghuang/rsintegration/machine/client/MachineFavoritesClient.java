package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.widget.CreativeSideTab;
import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import com.huanghuang.rsintegration.client.ClientTooltipGuard;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;
import com.huanghuang.rsintegration.util.SharedText;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import org.lwjgl.glfw.GLFW;
import java.util.Optional;

import java.util.ArrayList;
import java.util.List;

public final class MachineFavoritesClient {
    private static final int BUTTON_SIZE = CreativeSideTab.BUTTON_SIZE;
    private static final int GAP = CreativeSideTab.BUTTON_GAP;
    // RS 菜单宽度 227 包含侧边筛选区，物品栏本身宽 176。
    private static final int INVENTORY_WIDTH = 176;
    private static final int GRID_WIDTH = 192;
    private static final int SCREEN_MARGIN = 4;
    // 物品渲染器会在当前 Pose 上再抬高一层；基础层放到 200，才能让
    // 外框和机器方块物品一起落在 RS 原生 Tooltip（约 400）下面。
    private static final float FAVORITE_Z = 200.0F;

    private static boolean initialized;

    private MachineFavoritesClient() {}

    public static void init() {
        if (initialized) return;
        initialized = true;
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST,
                MachineFavoritesClient::onRender);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGH,
                MachineFavoritesClient::onMousePressed);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST,
                MachineFavoritesClient::onMouseScrolled);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, MachineFavoritesClient::onMouseDragged);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, MachineFavoritesClient::onMouseReleased);
    }

    public static boolean isFavorite(BindingInfo info) {
        return MachinePreferenceClient.isFavorite(info);
    }

    /** Resolve synchronized favorites against the currently bound machines. */
    public static List<BindingInfo> getFavoriteMachines() {
        return MachinePreferenceClient.resolveFavorites(
                MachineTabHandler.getAllMachines());
    }

    public static UiRect hubBounds(GridScreen screen) {
        if (!MachineHub.isVisible() || screen.width <= 0 || screen.height <= 0
                || screen.getXSize() <= 0 || screen.getGrid().getGridType() == GridType.PATTERN) {
            return UiRect.EMPTY;
        }
        return MachineHub.layout(screen.width, screen.height, screen.getGuiLeft(),
                screen.getGuiTop(), screen.getXSize());
    }

    public static List<Rect2i> getJeiExtraAreas(GridScreen screen) {
        if (MachineHub.isVisible()) {
            var hub = hubBounds(screen);
            return hub.isEmpty() ? List.of() : List.of(new Rect2i(hub.x(), hub.y(), hub.w(), hub.h()));
        }
        DockLayout layout = layout(screen);
        if (layout.slots().isEmpty()) return List.of();
        int rows = (layout.slots().size() + layout.columns() - 1) / layout.columns();
        int width = layout.columns() * BUTTON_SIZE + (layout.columns() - 1) * GAP;
        int height = rows * BUTTON_SIZE + (rows - 1) * GAP;
        return List.of(new Rect2i(layout.x(), layout.y(), width, height));
    }

    private static void onRender(ScreenEvent.Render.Post event) {
        if (!(event.getScreen() instanceof GridScreen screen) || MachineHub.isVisible()) return;
        DockLayout layout = layout(screen);
        if (layout.slots().isEmpty()) return;

        GuiGraphics graphics = event.getGuiGraphics();
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, FAVORITE_Z);
        Slot hovered = null;
        try {
            for (Slot slot : layout.slots()) {
                boolean isHovered = slot.contains(event.getMouseX(), event.getMouseY());
                ItemStack icon = MachineTabRenderer.resolveIcon(slot.info());
                if (icon.isEmpty()) icon = new ItemStack(Items.BARRIER);
                // 独立列没有宿主边框，需要补画内侧边线。
                if (slot.x() > layout.x() || layout.x() >= screen.getGuiLeft() + GRID_WIDTH) {
                    graphics.fill(slot.x() + 1, slot.y(), slot.x() + 2, slot.y() + BUTTON_SIZE, 0xFF000000);
                }
                CreativeSideTab.draw(graphics, slot.x(), slot.y(), icon, false, isHovered);
                if (isHovered) hovered = slot;
            }

            if (hovered != null) renderTooltip(graphics, hovered.info(),
                    event.getMouseX(), event.getMouseY());
        } finally {
            graphics.pose().popPose();
        }
    }

    static void onMouseScrolled(ScreenEvent.MouseScrolled.Pre event) {
        if (!(event.getScreen() instanceof GridScreen screen) || !MachineHub.isVisible()) return;
        var bounds = hubBounds(screen);
        if (bounds.isEmpty()) return;
        MachineHub.setHubBounds(bounds);
        if (MachineHubInputHandler.mouseScrolled(event.getMouseX(), event.getMouseY(), event.getScrollDelta())) {
            event.setCanceled(true);
        }
    }

    private static void onMouseDragged(ScreenEvent.MouseDragged.Pre event) {
        if (!(event.getScreen() instanceof GridScreen)) return;
        if (MachineHubInputHandler.mouseDragged(event.getMouseX(), event.getMouseY(), event.getMouseButton())) {
            event.setCanceled(true);
        }
    }

    private static void onMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (!(event.getScreen() instanceof GridScreen)) return;
        if (MachineHubInputHandler.mouseReleased(event.getMouseX(), event.getMouseY(), event.getButton())) {
            event.setCanceled(true);
        }
    }

    private static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!(event.getScreen() instanceof GridScreen screen) || MachineHub.isVisible()) return;
        DockLayout layout = layout(screen);
        for (Slot slot : layout.slots()) {
            if (!slot.contains(event.getMouseX(), event.getMouseY())) continue;
            if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                MachineTabHandler.onClick(slot.info());
            }
            event.setCanceled(true);
            return;
        }
    }

    private static DockLayout layout(GridScreen screen) {
        if (!machineTabsEnabled()) return DockLayout.EMPTY;
        List<BindingInfo> bindings = getFavoriteMachines();
        if (bindings.isEmpty()) return DockLayout.EMPTY;

        int gridBottom = screen.getTopHeight() + screen.getVisibleRows() * 18;
        // 合成终端和样板终端在网格与背包之间还有控件。
        boolean plain = screen.getYPlayerInventory() == gridBottom + 16;
        // 未选中页签内侧有两个透明像素。
        int x = screen.getGuiLeft() + (plain ? INVENTORY_WIDTH - 2 : GRID_WIDTH + 2);
        int y = screen.getGuiTop() + gridBottom + 6;
        int availableWidth = screen.width - x - SCREEN_MARGIN;
        int availableRows = Math.max(0,
                (screen.height - y - SCREEN_MARGIN + GAP) / (BUTTON_SIZE + GAP));
        int columns = bindings.size() > Math.min(4, availableRows)
                && availableWidth >= BUTTON_SIZE * 2 + GAP ? 2
                : availableWidth >= BUTTON_SIZE ? 1 : 0;
        if (columns == 0) return DockLayout.EMPTY;
        int capacity = Math.min(MachineFavoritesSavedData.MAX_FAVORITES,
                availableRows * columns);
        if (capacity == 0) return DockLayout.EMPTY;

        List<Slot> slots = new ArrayList<>(Math.min(capacity, bindings.size()));
        for (int index = 0; index < bindings.size() && index < capacity; index++) {
            int col = index % columns;
            int row = index / columns;
            slots.add(new Slot(x + col * (BUTTON_SIZE + GAP),
                    y + row * (BUTTON_SIZE + GAP), bindings.get(index)));
        }
        return new DockLayout(x, y, columns, List.copyOf(slots));
    }

    private static boolean machineTabsEnabled() {
        return ClientSyncedConfig.isSynced()
                ? ClientSyncedConfig.ENABLE_MACHINE_GUI_TABS
                : RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS.get();
    }

    private static void renderTooltip(GuiGraphics graphics, BindingInfo info, int mouseX, int mouseY) {
        List<Component> lines = new ArrayList<>();
        lines.add(MachineDisplayNameResolver.displayName(info));
        lines.add(SharedText.machineLocation(info.dim() + "@" + info.pos().toShortString())
                .copy().withStyle(ChatFormatting.DARK_GRAY));
        ClientTooltipGuard.begin();
        try {
            graphics.renderTooltip(Minecraft.getInstance().font, lines,
                    Optional.empty(), mouseX, mouseY);
        } finally {
            ClientTooltipGuard.end();
        }
    }

    private record DockLayout(int x, int y, int columns, List<Slot> slots) {
        private static final DockLayout EMPTY = new DockLayout(0, 0, 0, List.of());
    }

    private record Slot(int x, int y, BindingInfo info) {
        boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + BUTTON_SIZE
                    && mouseY >= y && mouseY < y + BUTTON_SIZE;
        }
    }
}

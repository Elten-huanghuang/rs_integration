package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import net.minecraft.client.gui.screens.Screen;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelFeatureFlag;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelOperationResultPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelSyncPacket;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelDataModel;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;

import com.huanghuang.rsintegration.client.ClientTooltipGuard;
import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.machine.client.MachineHub;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderTooltipEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;

import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelDeltaPacket;

import java.util.List;

import static com.huanghuang.rsintegration.core.RsiCore.*;

@OnlyIn(Dist.CLIENT)
public final class RSSidePanelClient {

    public static final int SLOT_SIZE        = SidePanelLayout.SLOT_SIZE;
    public static final int COLUMNS          = SidePanelLayout.COLUMNS;
    public static final int GRID_W           = SidePanelLayout.GRID_W;
    public static final int HEADER_H         = SidePanelLayout.HEADER_H;
    public static final int BOTTOM_H         = SidePanelLayout.BOTTOM_H;
    public static final int GRID_ITEM_X      = SidePanelLayout.GRID_ITEM_X;
    public static final int SCROLLBAR_X      = SidePanelLayout.SCROLLBAR_X;
    public static final int SIDE_BTN_SIZE    = SidePanelLayout.SIDE_BTN_SIZE;
    public static final int SIDE_BTN_GAP     = SidePanelLayout.SIDE_BTN_GAP;
    public static final int SIDE_BTN_PITCH   = SidePanelLayout.SIDE_BTN_PITCH;
    public static final int SIDE_BTN_FLOAT_X = SidePanelLayout.SIDE_BTN_FLOAT_X;

    public static final ResourceLocation RS_GRID_TEX = SidePanelLayout.RS_GRID_TEX;
    public static final ResourceLocation RS_ICONS_TEX = SidePanelLayout.RS_ICONS_TEX;

    public static final PanelDataModel dataModel = SidePanelState.dataModel;

    private static final Registration registration = new Registration();

    private static PlanGraphics panelGraphics;

    private RSSidePanelClient() {}

    public static void clearOnLogout() {
        panelGraphics = null;
        SidePanelState.dataModel.clear();
        SidePanelState.display.clear();
        SidePanelState.panelVisible = false;
        SidePanelState.panelScreenBound = false;
        SearchController.releaseInput();
        SyncHandler.clearOnLogout();
        ClientSyncedConfig.reset();
    }

    public static void registerKeyMappings() {
        registration.registerKeys(modBus());
    }

    public static void init() {
        registration.registerListeners(modBus(), MinecraftForge.EVENT_BUS);
    }

    /** 注册与运行时开关解耦；一个客户端生命周期只挂一份按键和监听器。 */
    static final class Registration {
        private boolean keyMappingsRegistered;
        private boolean listenersRegistered;

        synchronized void registerKeys(IEventBus modBus) {
            if (keyMappingsRegistered) return;
            keyMappingsRegistered = true;
            SidePanelState.KEY_TOGGLE_PANEL = new KeyMapping(
                    "key.rsi.side_panel",
                    KeyConflictContext.UNIVERSAL,
                    InputConstants.Type.KEYSYM,
                    RSIntegrationConfig.keyCode(RSIntegrationConfig.SERVER_SPEC,
                            RSIntegrationConfig.RS_SIDE_PANEL_KEY),
                    "key.categories.rsi"
            );

            modBus.addListener(
                    (RegisterKeyMappingsEvent e) -> e.register(SidePanelState.KEY_TOGGLE_PANEL));
        }

        synchronized void registerListeners(IEventBus modBus, IEventBus bus) {
            if (listenersRegistered) return;
            registerKeys(modBus);
            bus.addListener(RSSidePanelClient::onClientTick);
            bus.addListener(EventPriority.LOWEST, RSSidePanelClient::onScreenRenderPost);
            bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenMousePressed);
            bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenMouseReleased);
            bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenMouseDragged);
            bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenMouseScrolled);
            bus.addListener(RSSidePanelClient::onScreenClosing);
            bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenKeyReleased);
            bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenKeyPressed);
            bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenCharTyped);
            bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onRenderTooltipPre);

            listenersRegistered = true;
            LOGGER.info("[RSI] SidePanel client initialized.");
        }
    }

    public static String keyOf(ItemStack stack) {
        return SidePanelState.keyOf(stack);
    }

    private static boolean acceptsInput(Screen screen) {
        return SidePanelState.isHost(screen) && RSSidePanelFeatureFlag.isEnabled();
    }

    static void onScreenClosing(ScreenEvent.Closing event) {
        if (SidePanelState.panelVisible) SearchController.releaseInput();
    }

    static void onScreenKeyReleased(ScreenEvent.KeyReleased.Pre event) {
        if (acceptsInput(event.getScreen())) SearchController.onScreenKeyReleased(event);
    }

    private static void onRenderTooltipPre(RenderTooltipEvent.Pre event) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        if (SidePanelState.panelVisible && !SidePanelState.panelHidden && !ClientTooltipGuard.isRendering()
                && SidePanelState.isHost(Minecraft.getInstance().screen)
                && SidePanelState.anyPanelContains(event.getX(), event.getY())) {
            event.setCanceled(true);
            return;
        }
        if (MachineHub.isVisible()
                && !ClientTooltipGuard.isRendering()
                && MachineHub.isWithinBounds(event.getX(), event.getY())) {
            event.setCanceled(true);
        }
    }

    /** 部分页只供无筛选的首屏绘制。不可写入搜索、JEI、绑定或收发包的权威投影。 */
    static List<PanelStack> previewForRender() {
        if (!SidePanelState.panelVisible || SidePanelState.panelHidden || SidePanelState.dataModel.networkAvailable()
                || SidePanelState.viewType != 0 || !SidePanelState.searchText.isBlank()) return List.of();
        return SyncHandler.previewRows();
    }

    @SuppressWarnings("resource")
    private static void doRenderContext(GuiGraphics g, Minecraft mc) {
        var window = mc.getWindow();
        SidePanelState.lastMouseX = (int) (mc.mouseHandler.xpos() * window.getGuiScaledWidth() / window.getScreenWidth());
        SidePanelState.lastMouseY = (int) (mc.mouseHandler.ypos() * window.getGuiScaledHeight() / window.getScreenHeight());

        if (!SidePanelState.panelHidden) {
            SidePanelState.visibleRows = SidePanelState.gridSizeToRows(window.getGuiScaledHeight());
            if (SidePanelState.dataModel.networkAvailable()) SidePanelState.clampScroll();
            SearchController.ensureWidget(mc);
        }

        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        SidePanelState.clampPanelToScreen(sw, sh);

        var pose = g.pose();
        pose.pushPose();
        pose.translate(0, 0, 400.0F);

        var preview = previewForRender();
        boolean readOnlyPreview = !preview.isEmpty();
        var displayList = SidePanelState.panelHidden ? List.<PanelStack>of() : SidePanelState.displayList();
        if (panelGraphics == null || !panelGraphics.matches(g, 1, sw, sh)) {
            panelGraphics = new PlanGraphics(g, 1, sw, sh);
        }
        panelGraphics.draw(g, layer -> {
            if (SidePanelState.panelHidden) {
                SidePanelRenderer.renderCollapsedBar(layer, SidePanelState.panelX, SidePanelState.panelY);
                SidePanelState.hoveredSideButton = -1;
                SidePanelState.hoveredSlotIndex = -1;
            } else {
                var result = SidePanelRenderer.renderPanel(layer, SidePanelState.panelX, SidePanelState.panelY,
                        SidePanelState.visibleRows, readOnlyPreview ? 0 : SidePanelState.scrollRow,
                        SidePanelState.dataModel.networkAvailable(), SidePanelState.dataModel.networkName(),
                        SidePanelState.dataModel.getTotalSlotCount(),
                        SearchController.searchWidget, SidePanelState.searchText, SearchController.searchFocused,
                        SidePanelState.viewType, SidePanelState.sortAsc, SidePanelState.sortMode,
                        SidePanelState.searchMode, SidePanelState.gridSize,
                        SidePanelState.lastMouseX, SidePanelState.lastMouseY,
                        readOnlyPreview ? preview : displayList, readOnlyPreview, SidePanelState.dataModel::animation,
                        SidePanelState.gridDragging, SidePanelState.gridDragKeys);
                SidePanelState.hoveredSideButton = result.hoveredSideButton;
                SidePanelState.hoveredSlotIndex = result.hoveredSlotIndex;
            }
        });
        pose.popPose();

        ItemStack carried = mc.player.containerMenu.getCarried();
        if (!carried.isEmpty() && SidePanelState.anyPanelContains(SidePanelState.lastMouseX, SidePanelState.lastMouseY)) {
            int cx = SidePanelState.lastMouseX - 8;
            int cy = SidePanelState.lastMouseY - 8;
            pose.pushPose();
            pose.translate(0, 0, 800.0F);
            g.renderItem(carried, cx, cy);
            g.renderItemDecorations(mc.font, carried, cx, cy,
                    carried.getCount() > 1 ? String.valueOf(carried.getCount()) : null);
            pose.popPose();
        }

        if (!SidePanelState.panelHidden && SidePanelState.hoveredSlotIndex >= 0
                && SidePanelState.hoveredSlotIndex < displayList.size()) {
            var hovered = displayList.get(SidePanelState.hoveredSlotIndex);
            ItemStack hs = hovered.getStackView();
            if (!hs.isEmpty()) {
                int col = SidePanelState.hoveredSlotIndex % SidePanelState.grid().columns();
                int row = SidePanelState.hoveredSlotIndex / SidePanelState.grid().columns() - SidePanelState.scrollRow;
                var icon = SidePanelLayout.machineIcon(SidePanelState.panelX + GRID_ITEM_X + col * SLOT_SIZE,
                        SidePanelState.panelY + HEADER_H + row * SLOT_SIZE);
                int mx = SidePanelState.lastMouseX, my = SidePanelState.lastMouseY;
                String key = hovered.getRegistryId();
                pose.pushPose();
                ClientTooltipGuard.begin();
                try {
                    pose.translate(0, 0, 900.0F);
                    if (icon.contains(mx, my) && !key.isEmpty() && BindingCache.getInstance().hasGui(key)) {
                        g.renderTooltip(mc.font, Component.translatable("rsi.side_panel.open_machine"), mx, my);
                    } else {
                        SidePanelRenderer.renderItemTooltip(g, mc.font, hovered, mx, my);
                    }
                } finally {
                    ClientTooltipGuard.end();
                    pose.popPose();
                }
            }
        }
        var hint = SidePanelRenderer.compactTooltip(SidePanelState.panelHidden, SidePanelState.grid(),
                SidePanelState.panelX, SidePanelState.panelY, SidePanelState.lastMouseX, SidePanelState.lastMouseY);
        if (readOnlyPreview && (SidePanelState.headerContains(SidePanelState.lastMouseX, SidePanelState.lastMouseY)
                || SidePanelState.grid().items(SidePanelState.panelX, SidePanelState.panelY, SidePanelState.visibleRows)
                        .contains(SidePanelState.lastMouseX, SidePanelState.lastMouseY))) {
            hint = Component.translatable("rsi.side_panel.preview_hint");
        }
        if (hint != null) {
            pose.pushPose();
            ClientTooltipGuard.begin();
            try {
                pose.translate(0, 0, 900.0F);
                g.renderTooltip(mc.font, hint, SidePanelState.lastMouseX, SidePanelState.lastMouseY);
            } finally {
                ClientTooltipGuard.end();
                pose.popPose();
            }
        }
        if (!SidePanelState.panelHidden && SidePanelState.hoveredSideButton >= 0) {
            pose.pushPose();
            pose.translate(0, 0, 900.0F);
            ClientTooltipGuard.begin();
            try {
                SidePanelRenderer.renderSideButtonTooltip(g, mc.font,
                    SidePanelState.hoveredSideButton,
                    SidePanelState.viewType, SidePanelState.sortAsc, SidePanelState.sortMode,
                    SidePanelState.searchMode, SidePanelState.gridSize,
                    SidePanelState.lastMouseX, SidePanelState.lastMouseY);
            } finally {
                ClientTooltipGuard.end();
                pose.popPose();
            }
        }
    }

    private static void onScreenRenderPost(ScreenEvent.Render.Post event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || !SidePanelState.panelVisible || mc.screen != event.getScreen()
                || !acceptsInput(event.getScreen())) return;
        doRenderContext(event.getGuiGraphics(), mc);
    }

    static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!RSSidePanelFeatureFlag.isEnabled()) {
            if (SyncHandler.isOpen() || SidePanelState.panelVisible) {
                SidePanelState.panelVisible = SidePanelState.panelScreenBound = false;
                SearchController.releaseInput();
                if (SyncHandler.isOpen() && Minecraft.getInstance().player == null) {
                    SyncHandler.closeView();
                    SyncHandler.clearOnLogout();
                } else {
                    SyncHandler.setViewActive(false);
                }
            }
            return;
        }
        SidePanelTickManager.onClientTick(event);
    }

    static void onScreenKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (acceptsInput(event.getScreen())) SearchController.onScreenKeyPressed(event);
    }

    static void onScreenCharTyped(ScreenEvent.CharacterTyped.Pre event) {
        if (acceptsInput(event.getScreen())) SearchController.onScreenCharTyped(event);
    }

    static void onScreenMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (acceptsInput(event.getScreen())) SidePanelMouseHandler.onScreenMousePressed(event);
    }

    static void onScreenMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (acceptsInput(event.getScreen())) SidePanelMouseHandler.onScreenMouseReleased(event);
    }

    static void onScreenMouseDragged(ScreenEvent.MouseDragged.Pre event) {
        if (acceptsInput(event.getScreen())) SidePanelMouseHandler.onScreenMouseDragged(event);
    }

    static void onScreenMouseScrolled(ScreenEvent.MouseScrolled.Pre event) {
        if (acceptsInput(event.getScreen())) SidePanelMouseHandler.onScreenMouseScrolled(event);
    }

    public static void onSyncReceived(RSSidePanelSyncPacket packet) {
        SyncHandler.onSyncReceived(packet);
    }

    public static void onDeltaReceived(RSSidePanelDeltaPacket.Entry entry) {
        SyncHandler.onDeltaReceived(entry);
    }

    public static void onOperationResult(RSSidePanelOperationResultPacket packet) {
        SyncHandler.onOperationResult(packet);
    }
}

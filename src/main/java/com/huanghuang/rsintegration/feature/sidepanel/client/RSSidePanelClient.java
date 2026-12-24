package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.progress.client.CraftFailureScreen;
import com.huanghuang.rsintegration.crafting.progress.client.ProgressHudSettings;
import net.minecraft.client.gui.screens.Screen;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelFeatureFlag;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelOperationResultPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelSyncPacket;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelDataModel;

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
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.client.event.RenderTooltipEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;

import java.util.Set;
import java.util.UUID;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelDeltaPacket;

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
    private static final Set<String> SIDE_PANEL_BLOCKED_SCREENS = Set.of(
            "com.huanghuang.rsintegration.crafting.plan.client.CraftingPlanScreen"
    );

    private static volatile boolean keyMappingsRegistered;
    private static long lastScreenDiagLogTime;

    private static PlanGraphics panelGraphics;

    private RSSidePanelClient() {}

    public static void clearOnLogout() {
        panelGraphics = null;
        SidePanelState.dataModel.clear();
        SidePanelState.display.clear();
        SidePanelState.gridDragging = false;
        SidePanelState.gridDragKeys.clear();
        SidePanelState.hoveredSlotIndex = -1;
        SyncHandler.clearOnLogout();
        ClientSyncedConfig.reset();
    }

    public static void registerKeyMappings() {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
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

        modBus().addListener(
                (RegisterKeyMappingsEvent e) -> e.register(SidePanelState.KEY_TOGGLE_PANEL));
    }

    public static void init() {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        SidePanelState.panelX = RSIntegrationConfig.RS_SIDE_PANEL_X.get();
        SidePanelState.panelY = RSIntegrationConfig.RS_SIDE_PANEL_Y.get();
        SidePanelState.panelHidden = RSIntegrationConfig.RS_SIDE_PANEL_HIDDEN.get();

        registerKeyMappings();

        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener(RSSidePanelClient::onClientTick);
        bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onRenderGuiPost);
        bus.addListener(EventPriority.LOWEST, RSSidePanelClient::onScreenRenderPost);
        bus.addListener(EventPriority.HIGH, RSSidePanelClient::onKeyInput);
        bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenMousePressed);
        bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenMouseReleased);
        bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenMouseDragged);
        bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenMouseScrolled);
        bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onInputMouseScrolled);
        bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenKeyPressed);
        bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onScreenCharTyped);
        bus.addListener(EventPriority.HIGHEST, RSSidePanelClient::onRenderTooltipPre);

        LOGGER.info("[RSI] SidePanel client initialized.");
    }

    public static String keyOf(ItemStack stack) {
        return SidePanelState.keyOf(stack);
    }

    private static boolean blocked(Screen screen) {
        if (screen == null) return false;
        String name = screen.getClass().getName();
        return SidePanelState.RS_SCREEN_CLASSES.contains(name) || SIDE_PANEL_BLOCKED_SCREENS.contains(name)
                || screen instanceof ProgressHudSettings
                || screen instanceof CraftFailureScreen failure && failure.isConfirming();
    }

    private static void onRenderTooltipPre(RenderTooltipEvent.Pre event) {
        if (SidePanelState.panelVisible && !SidePanelState.panelHidden && !ClientTooltipGuard.isRendering()
                && !blocked(Minecraft.getInstance().screen)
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

    @SuppressWarnings("resource")
    private static void doRenderContext(GuiGraphics g, Minecraft mc) {
        var window = mc.getWindow();
        SidePanelState.lastMouseX = (int) (mc.mouseHandler.xpos() * window.getGuiScaledWidth() / window.getScreenWidth());
        SidePanelState.lastMouseY = (int) (mc.mouseHandler.ypos() * window.getGuiScaledHeight() / window.getScreenHeight());

        SidePanelState.visibleRows = SidePanelState.gridSizeToRows(mc.getWindow().getGuiScaledHeight());
        SidePanelState.scrollRow = SidePanelInputHandler.clampScroll(
                SidePanelState.scrollRow, SidePanelState.getTotalRows(), SidePanelState.visibleRows);

        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        SidePanelState.clampPanelToScreen(sw, sh);

        SearchController.ensureWidget(mc);

        var pose = g.pose();
        pose.pushPose();
        pose.translate(0, 0, 400.0F);

        var displayList = SidePanelState.displayList();
        if (panelGraphics == null || !panelGraphics.matches(g, 1, sw, sh)) {
            panelGraphics = new PlanGraphics(g, 1, sw, sh);
        }
        panelGraphics.draw(g, layer -> {
            if (SidePanelState.panelHidden) {
                SidePanelRenderer.renderCollapsedBar(layer, SidePanelState.panelX, SidePanelState.panelY,
                        SidePanelState.dataModel.networkAvailable(), SidePanelState.dataModel.networkName(),
                        SidePanelState.dataModel.getTotalSlotCount());
                SidePanelState.hoveredSideButton = -1;
                SidePanelState.hoveredSlotIndex = -1;
            } else {
                var result = SidePanelRenderer.renderPanel(layer, SidePanelState.panelX, SidePanelState.panelY,
                        SidePanelState.visibleRows, SidePanelState.scrollRow,
                        SidePanelState.dataModel.networkAvailable(), SidePanelState.dataModel.networkName(),
                        SidePanelState.dataModel.getTotalSlotCount(),
                        SearchController.searchWidget, SidePanelState.searchText, SearchController.searchFocused,
                        SidePanelState.viewType, SidePanelState.sortAsc, SidePanelState.sortMode,
                        SidePanelState.searchMode, SidePanelState.gridSize,
                        SidePanelState.lastMouseX, SidePanelState.lastMouseY,
                        displayList, SidePanelState.dataModel::animation,
                        SidePanelState.gridDragging, SidePanelState.gridDragKeys);
                SidePanelState.hoveredSideButton = result.hoveredSideButton;
                SidePanelState.hoveredSlotIndex = result.hoveredSlotIndex;
            }
        });
        pose.popPose();

        ItemStack carried = mc.player.containerMenu.getCarried();
        if (!carried.isEmpty()) {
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
                int col = SidePanelState.hoveredSlotIndex % COLUMNS;
                int row = SidePanelState.hoveredSlotIndex / COLUMNS - SidePanelState.scrollRow;
                var icon = SidePanelLayout.machineIcon(SidePanelState.panelX + GRID_ITEM_X + col * SLOT_SIZE,
                        SidePanelState.panelY + HEADER_H + row * SLOT_SIZE);
                int mx = SidePanelState.lastMouseX, my = SidePanelState.lastMouseY;
                String key = hovered.searchKey();
                pose.pushPose();
                ClientTooltipGuard.begin();
                try {
                    pose.translate(0, 0, 900.0F);
                    if (icon.contains(mx, my) && !key.isEmpty() && BindingCache.getInstance().hasGui(key)) {
                        g.renderTooltip(mc.font, Component.translatable("rsi.side_panel.open_machine"), mx, my);
                    } else {
                        SidePanelRenderer.renderItemTooltip(g, mc.font, hs, mx, my);
                    }
                } finally {
                    ClientTooltipGuard.end();
                    pose.popPose();
                }
            }
        }
        if (!SidePanelState.panelHidden && SidePanelState.hoveredSideButton >= 0) {
            pose.pushPose();
            pose.translate(0, 0, 900.0F);
            ClientTooltipGuard.begin();
            SidePanelRenderer.renderSideButtonTooltip(g, mc.font,
                    SidePanelState.hoveredSideButton,
                    SidePanelState.viewType, SidePanelState.sortAsc, SidePanelState.sortMode,
                    SidePanelState.searchMode, SidePanelState.gridSize,
                    SidePanelState.lastMouseX, SidePanelState.lastMouseY);
            ClientTooltipGuard.end();
            pose.popPose();
        }
    }

    @SuppressWarnings("resource")
    private static void onRenderGuiPost(RenderGuiEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || !SidePanelState.panelVisible) return;
        if (mc.screen != null) return;
        doRenderContext(event.getGuiGraphics(), mc);
    }

    private static void onScreenRenderPost(ScreenEvent.Render.Post event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || !SidePanelState.panelVisible) return;
        String screenName = event.getScreen().getClass().getName();

        long now = System.currentTimeMillis();
        if (now - lastScreenDiagLogTime > 5000) {
            lastScreenDiagLogTime = now;
            LOGGER.debug("[RSI-SidePanel] Active screen: {}", screenName);
        }

        if (blocked(event.getScreen()) || blocked(mc.screen)) return;
        doRenderContext(event.getGuiGraphics(), mc);
    }

    private static void onClientTick(TickEvent.ClientTickEvent event) {
        SidePanelTickManager.onClientTick(event);
    }

    private static void onKeyInput(InputEvent.Key event) {
        SearchController.onKeyInput(event);
    }

    private static void onScreenKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!blocked(event.getScreen())) SearchController.onScreenKeyPressed(event);
    }

    private static void onScreenCharTyped(ScreenEvent.CharacterTyped.Pre event) {
        if (!blocked(event.getScreen())) SearchController.onScreenCharTyped(event);
    }

    private static void onScreenMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!blocked(event.getScreen())) SidePanelMouseHandler.onScreenMousePressed(event);
    }

    private static void onScreenMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (blocked(event.getScreen())) {
            SidePanelState.resetPointerState();
            return;
        }
        SidePanelMouseHandler.onScreenMouseReleased(event);
    }

    private static void onScreenMouseDragged(ScreenEvent.MouseDragged.Pre event) {
        if (!blocked(event.getScreen())) SidePanelMouseHandler.onScreenMouseDragged(event);
    }

    private static void onScreenMouseScrolled(ScreenEvent.MouseScrolled.Pre event) {
        if (!blocked(event.getScreen())) SidePanelMouseHandler.onScreenMouseScrolled(event);
    }

    private static void onInputMouseScrolled(InputEvent.MouseScrollingEvent event) {
        SidePanelMouseHandler.onInputMouseScrolled(event);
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
